"""Render an observer replay JSON as a narrated, hardware-encoded H.264/AAC movie."""

import argparse
import array
import base64
from io import BytesIO
from bisect import bisect_right
from itertools import count
from decimal import Decimal
import json
import math
import os
import re
import subprocess
import sys
import tempfile
import threading
from contextlib import contextmanager
import wave
from xml.etree import ElementTree
from dataclasses import asdict, dataclass, replace
from functools import lru_cache
from pathlib import Path

from icu import Locale, RuleBasedNumberFormat, URBNFRuleSetTag
from PIL import Image, ImageDraw, ImageOps
from replay_manifest import FrameRef, frame_values, read_manifest
from replay_canvas import Camera, browser_executable, web_canvas
from replay_layout import paginate
from replay_seeing import seeing_panel
from replay_style import BLACK, MUTED, PANEL as SURFACE, PAPER, RULE, SIGNAL, WHITE, fitted, font, write
from replay_speech import HZ, audio_segments, spoken_text
from replay_media import run as media_run

MENTION = re.compile((Path(__file__).resolve().parents[1] / "src/main/resources/citation-pattern.txt").read_text().strip(), re.ASCII)
LEAD_SAMPLES = round(0.18 * HZ)

SIZE = (1280, 720)
MAP = (790, 466)
ORIGIN = (32, 147)
CENTER = (MAP[0] / 2, MAP[1] / 2)
TYPES = {
    "observation": "观测",
    "note": "笔记",
    "conclusion": "结论",
    "final": "最终结论",
    "game_end": "对局结束",
    "build_site": "设立台址",
    "equip": "更换设备",
}


def numeric(value, default=None):
    try:
        v = float(value)
        return v if math.isfinite(v) else default
    except (TypeError, ValueError):
        return default


def fmt(value, digits=1):
    n = numeric(value)
    return "—" if n is None else f"{n:,.{digits}f}"


def field(row, key):
    raw = row.get(key)
    return str(raw).strip() if raw is not None else ""


@dataclass(slots=True)
class Sky:
    step: int
    az: float
    alt: float
    radius: float
    meta: dict
    frame: FrameRef | tuple

    @property
    def stars(self):
        return (self.frame.values() if isinstance(self.frame, FrameRef) else self.frame)[0]

    @property
    def indexed(self):
        return (self.frame.values() if isinstance(self.frame, FrameRef) else self.frame)[1]


def read_sky(row, step):
    az = numeric(row.get("az"), 0) % 360
    alt = min(90, max(-90, numeric(row.get("alt"), 60)))
    radius = min(180, max(0, numeric(row.get("radius"), 30)))
    frame = row.pop("stars", [])
    if not isinstance(frame, FrameRef):
        frame = frame_values(frame)
    return Sky(step, az, alt, radius, row, frame)


def station_sky(frame, key):
    sources = frame.pop("sources")
    data = sources if isinstance(sources, FrameRef) else (sources, {})
    rows = sources.values()[0] if isinstance(sources, FrameRef) else sources
    primary = next((s for s in rows if s[0] == "body:primary" and s[2] >= 0), None)
    az, alt = (primary[1], min(primary[2], 65)) if primary else (0, 30)
    return Sky(key, az, alt, 180, {**frame["site"], "t": frame["t"], "stationView": True}, data)


class StationJourney:
    def __init__(self, record, keys):
        self.angle = record["angle"]
        self.end_phase = record["endPhase"]
        self.samples = [station_sky(s["sky"], next(keys)) for s in record["samples"]]
        self.phases = [s["phase"] for s in record["samples"]]
        self.origin = self.samples[0]
        self.destination = self.samples[self.phases.index(self.end_phase)]
        self.bearing = record["bearing"] % 360
        lat, lon = map(math.radians, station_site(self.origin.meta))
        sn, cs = math.sin(lat), math.cos(lat)
        sl, cl = math.sin(lon), math.cos(lon)
        cb, sb = math.cos(math.radians(self.bearing)), math.sin(math.radians(self.bearing))
        self.up = (cs*cl, cs*sl, sn)
        self.along = (-sn*cl*cb-sl*sb, -sn*sl*cb+cl*sb, cs*cb)
        self.axes = (1.,1.,1.)
        if track := record.get("surfaceTrack"):
            self.axes = tuple(track["shape"][k] for k in ("aKm","bKm","cKm"))
            self.up,self.along = (tuple(track[key][k] for k in "xyz") for key in ("u","v"))
        # Transport the camera with the route (also across a pole), returning it gently
        # to the geographic heading by arrival rather than flipping north in one frame.
        _, _, end_bearing = self.position(self.end_phase)
        self.end_yaw = math.remainder(end_bearing-self.bearing,360)

    def position(self, phase):
        c, s = math.cos(phase), math.sin(phase)
        x, y, z = ((a*c+b*s)/axis for a,b,axis in zip(self.up,self.along,self.axes))
        dx, dy, dz = ((b*c-a*s)*axis for a,b,axis in zip(self.up,self.along,self.axes))
        lon = math.atan2(y,x)
        lat = math.atan2(z,math.hypot(x,y))
        east = -math.sin(lon)*dx + math.cos(lon)*dy
        north = dz*math.cos(lat) - math.sin(lat)*(math.cos(lon)*dx + math.sin(lon)*dy)
        return math.degrees(lat), math.degrees(lon), math.degrees(math.atan2(east,north))

    def view(self, fraction, camera):
        if fraction<=0 or fraction>=1:
            sky = self.origin if fraction<=0 else self.destination
            return sky, sky, 1., station_site(sky.meta), camera
        phase = (self.angle*fraction) % math.tau
        i = min(len(self.phases)-2,bisect_right(self.phases,phase)-1)
        ratio = (phase-self.phases[i])/(self.phases[i+1]-self.phases[i])
        lat,lon,bearing = self.position(phase)
        az = (camera.az + bearing-self.bearing - fraction*self.end_yaw) % 360
        return self.samples[i], self.samples[i+1], ratio, (lat,lon), replace(camera,az=az)


@dataclass(slots=True)
class Focus:
    step: int
    number: str
    name: str
    az: float | None
    alt: float | None
    ref: str = ""


@dataclass(frozen=True, slots=True)
class Cue:
    offset: int
    sky: Sky
    focus: Focus


@dataclass(slots=True)
class Page:
    step: int
    index: int
    kind: str
    heading: str
    lines: list
    speech: str
    sky: Sky | None
    camera: Camera | None = None
    focus: Focus | None = None
    page_no: int = 1
    pages: int = 1
    speaker: str = "observer"
    cues: tuple[Cue, ...] = ()
    journey: StationJourney | None = None
    exposure_ms: int = 0
    board_step: int = 0
    telescope_index: int | None = None
    seeing_map: bool = False
    actor: str = ""
    previous_board_step: int = 0

    @property
    def uses_sky(self):
        return self.telescope_index is None and not self.seeing_map


def rule_narration(rule):
    if not rule:
        return "本局规则未记录。"
    sentences = []
    if business := rule.get("management"):
        funding = ("本局使用无限经费，按每位观测者的累计支出计分" if business.get("fundingMode") == "unlimited"
                   else f"每位观测者的初始经费为{business['budget']}")
        sentences.append(f"天文台经营模式。{funding}，每个台址建站费为{business['buildCost']}。")
    if rule.get("astrometricNoise"):
        sentences.append(f"启用定位误差，每轴参考标准差为{rule['astrometrySigmaArcsec']}角秒。")
    scope = rule.get("landingScope")
    if scope:
        area = {"solar": "太阳系内", "extra": "太阳系外", "any": "所有恒星系"}[scope["area"]]
        kind = {"any": "行星或卫星", "planet": "行星", "moon": "卫星"}[scope["target"]]
        sources = "仅限真实天体" if scope["realOnly"] else "可以包含随机生成的" + kind
        sentences.append(f"开局范围为{area}的{kind}，{sources}。")
        if scope.get("catalogueStarsOnly"):
            sentences.append("恒星均来自观测星表。")
    else:
        sentences.append("开局范围未记录。")
    flags = (
        ("revealLandingScope", "向观测者告知开局范围。", "对观测者隐藏开局范围。"),
        ("revealStartCoordinates", "公开起始经纬度。", "隐藏起始经纬度。"),
        ("timeForwardOnly", "观测时间可以保持或向前推进。", "观测时间可以前进或后退。"),
        ("allowWebSearch", "允许联网搜索。", "禁止联网搜索。"),
        ("allowDaylightObservation", "允许白天观测。", "只有所有母恒星都已落下或亮面被完全遮住时，才允许观测。" if rule.get("daylightThreshold") is None else
         f"当地直射光和反射光的总照度低于地球太阳正照的百分之{telescope_number(rule['daylightThreshold']*100)}时，才允许观测。"),
        ("photometricNoise", "启用随机测光误差。", "关闭随机测光误差。"),
    )
    movement = {"fixed": "观测站固定。", "surface": "可以按方向和地表距离移动。",
                "coordinates": "可以移动到任意经纬度。"}
    if rule.get("movementMode") in movement:
        sentences.append(movement[rule["movementMode"]])
    for key, on, off in flags:
        if key in rule:
            sentences.append(on if rule[key] else off)
    if rule.get("fluxNoisePercent") is not None:
        sentences.append(f"二等源曝光六十秒时，参考通量标准差为百分之{rule['fluxNoisePercent']:g}。")
    return "本局规则。" + "".join(sentences)


def telescope_number(value):
    return format(Decimal(str(value)).normalize(), "f")


def telescope_catalogue(management):
    installed = management.get("telescopes") or []
    survey_keys = ("surveyMaxSeconds", "surveyNoiseFactor", "surveyPerSecond")
    if not all(management.get(key) is not None for key in survey_keys):
        return installed
    portable = {"name": "便携望远镜", "apertureMm": management["surveyApertureMm"], "fieldRadiusDeg": 180,
                "price": 0, "perSecond": management["surveyPerSecond"],
                "surveyMaxSeconds": management["surveyMaxSeconds"], "surveyNoiseFactor": management["surveyNoiseFactor"]}
    return [portable, *installed]


def telescope_introduction(scopes, index):
    scope = scopes[index]
    name = " ".join(scope["name"].split())
    aperture = telescope_number(scope["apertureMm"])
    radius = telescope_number(scope["fieldRadiusDeg"])
    price = telescope_number(scope["price"])
    rate = telescope_number(scope["perSecond"])
    if "surveyMaxSeconds" in scope:
        limit = telescope_number(scope["surveyMaxSeconds"])
        noise = telescope_number(scope["surveyNoiseFactor"])
        return (f"开局自带一台{aperture}毫米口径的便携望远镜，用于勘测候选台址。仅用G波段，"
                f"查询半径最大{radius}度。单次最多曝光{limit}秒，每秒花费{rate}经费，勘测误差倍率为{noise}。")
    first = int("surveyMaxSeconds" in scopes[0])
    count, number = len(scopes)-first, index-first+1
    if count == 1:
        lead = f"本局可选一款台址望远镜，是{name}。"
    elif number == 1:
        amount = "两" if count == 2 else RuleBasedNumberFormat(URBNFRuleSetTag.SPELLOUT, Locale("zh_CN")).format(count)
        lead = f"以下为{amount}款台址望远镜。第1款是{name}。"
    elif number == count:
        lead = f"最后一款是{name}。"
    else:
        lead = f"第{number}款是{name}。"
    description = (f"{lead}口径{aperture}毫米，视场半径{radius}度。"
                   f"购置需要{price}经费，曝光每秒花费{rate}。")
    others = [other for i, other in enumerate(scopes) if i != index and "surveyMaxSeconds" not in other]
    if others and all(scope["fieldRadiusDeg"] > other["fieldRadiusDeg"] for other in others):
        description += "它是本局视场最宽的台址望远镜，适合搜索大范围天区。"
    if others and all(scope["apertureMm"] > other["apertureMm"] for other in others):
        description += "它是本局口径最大的台址望远镜，适合追踪较暗的目标。"
    return description


def seeing_introduction(surface, config):
    if surface:
        text = "以下为本局视宁度分布图。"
        if surface["maximum"] == 0:
            text += "这个天体没有大气造成的星像展宽，各地均为零角秒。"
        elif surface["minimum"] == surface["maximum"]:
            text += f"各地视宁度相同，均为{telescope_number(surface['minimum'])}角秒。"
        else:
            text += "颜色表示天顶视宁度，数值越小，星像越清晰。"
    else:
        text = "此存档未记录视宁度分布图。" if config else "本局未启用视宁度模拟。"
    if config:
        text += f"地表相关角距为{telescope_number(config['correlationDeg'])}度。"
        if surface and surface["maximum"]>surface["minimum"]:
            text += "相隔这个角距，对数视宁度的预期相关系数约为0.37。"
        text += (f"模型中位数为{telescope_number(config['medianArcsec'])}角秒，"
                 f"自然对数标准差为{telescope_number(config['logScatter'])}。")
        if config.get("escapeThresholdKms") is not None:
            text += f"逃逸速度达到每秒{telescope_number(config['escapeThresholdKms'])}千米的天体计入大气展宽。"
    return text


def opening_pages(job, sky):
    harness = " ".join(field(job, "harness").split())
    model = " ".join(field(job, "model").split())
    if harness and harness != "未记录" and model and model != "未记录":
        introduction = f"本局观测者为运行在{harness}中的{model}。"
    elif model and model != "未记录":
        introduction = f"本局观测者为{model}。"
    elif harness and harness != "未记录":
        introduction = f"本局观测者运行在{harness}中，模型名未记录。"
    else:
        introduction = "本局未记录观测者的运行框架和模型名。"
    if actors := job.get("participants"):
        names = "；".join(f"{a['agentName']}，运行在{a['harness']}中的{a['model']}" for a in actors.values())
        introduction = "本场天文台经营对抗赛的参赛者为"+names+"。"
    sections = [("观测者介绍", "欢迎收看长夜月原星观测台，" + introduction),
                ("本局规则", rule_narration(job.get("stationRule")))]
    pages = []
    for heading, text in sections:
        for block in paginate(text, font(23)):
            pages.append(Page(0, 0, "opening", heading, block.lines, block.text, sky, speaker="narrator"))
    management = (job.get("stationRule") or {}).get("management") or {}
    scopes = telescope_catalogue(management)
    for index in range(len(scopes)):
        for block in paginate(telescope_introduction(scopes, index), font(23)):
            pages.append(Page(0, 0, "opening", "望远镜介绍", block.lines, block.text, sky,
                              speaker="narrator", telescope_index=index))
    if management or (job.get("stationRule") or {}).get("seeing"):
        atmosphere = job.get("atmosphere") or {}
        cards = []
        if atmosphere.get("present") is False:
            cards.append(("大气判定","经过计算，本星球没有大气，因此不考虑视宁度"))
        else:
            if atmosphere.get("gases"):
                retained = "、".join(row["gas"]["name"] for row in atmosphere["gases"] if row["retained"])
                cards.append(("大气判定",f"根据五种气体的热逃逸计算，本星球可以保留{retained}，本局计入大气视宁度。"))
            cards.append(("视宁度分布",seeing_introduction(job.get("seeingMap"), job["stationRule"].get("seeing"))))
        for heading,text in cards:
            for block in paginate(text, font(23)):
                pages.append(Page(0, 0, "opening", heading, block.lines, block.text, sky, speaker="narrator", seeing_map=True))
    for number, page in enumerate(pages, 1):
        page.page_no, page.pages = number, len(pages)
    return pages


def storyboard(job):
    entries = job.get("steps") or []
    if not entries:
        raise ValueError("没有可渲染的回放步骤")
    if not isinstance(entries, list):
        raise TypeError("steps 必须是数组")
    skies = {}
    result = []
    initial = station_sky(job["openingSky"], 0) if job.get("openingSky") else None
    keys = count(-1, -1)
    last_sky = initial
    previous_site = station_site(job.get("stationRule") or {})
    exposure_ms = 0
    actor_skies, actor_sites, actor_exposures, actor_board = {}, {}, {}, {}
    shared_start = previous_site
    for index, row in enumerate(entries, 1):
        actor = row.get("runId", "")
        last_sky = actor_skies.get(actor, initial)
        previous_site = actor_sites.get(actor, shared_start)
        exposure_ms = actor_exposures.get(actor, 0)
        step = int(row.get("step", index))
        kind = field(row, "type")
        before_sky = last_sky
        before_exposure = exposure_ms
        journey = None
        movement = None
        if kind == "observation":
            exposure_ms += int(Decimal(str(row["exposureSeconds"])) * 1000)
            if (row.get("charge") or {}).get("activity") not in ("exposure","rented_exposure"):
                player = job["participants"][actor]["playerNumber"] if job.get("participants") else None
                movement = movement_narration(previous_site, row, player)
                if movement and row.get("journey"):
                    journey = StationJourney(row.pop("journey"), keys)
                previous_site = station_site(row)
            last_sky = read_sky(row, step)
            skies[step] = last_sky
        actor_skies[actor],actor_sites[actor],actor_exposures[actor] = last_sky,previous_site,exposure_ms
        film = job.get("siteFilm")
        dispatch = operation_narration(film["moments"][index], row) if film else None
        pages = step_pages(row, step, index, kind, last_sky, skies, movement, dispatch)
        for page in pages:
            page.previous_board_step = actor_board.get(actor,0)
            page.actor = actor
            if row.get("isNarration"):
                page.speaker = "narrator"
            moving = page.heading == "观测站移动" and page.speaker == "narrator"
            page.board_step = index
            if moving:
                page.journey = journey
                page.sky = journey.destination if journey else before_sky
                page.exposure_ms = before_exposure
            else:
                page.exposure_ms = exposure_ms
        actor_board[actor]=index
        result.extend(pages)
    return opening_pages(job, initial) + result, len(entries)


def station_site(row):
    lat, lon = numeric(row.get("lat")), numeric(row.get("lon"))
    return (lat, math.remainder(lon, 360)) if lat is not None and lon is not None else None


def spoken_number(value):
    # Keep small nonzero moves audible, without reading floating-point artifacts.
    n = Decimal(format(value, ".8g")).normalize()
    if n and abs(n.adjusted()) > 10:
        exponent = n.adjusted()
        power = ("负" if exponent < 0 else "") + str(abs(exponent))
        return f"{n.scaleb(-exponent):f}乘以十的{power}次方"
    return format(n, "f")


def movement_narration(previous, row, player=None):
    move = row.get("move") or {}
    bearing, distance = numeric(move.get("bearingDeg")), numeric(move.get("distanceKm"))
    subject = f"{player}号" if player is not None else "观测者将观测站"
    if move:
        if bearing is None or distance is None or distance <= 0:
            return None
        bearing %= 360
        if bearing % 45 == 0:
            direction = ("正北", "东北", "正东", "东南", "正南", "西南", "正西", "西北")[int(bearing // 45)]
        else:
            meridian = "北" if bearing < 90 or bearing > 270 else "南"
            side = "东" if bearing < 180 else "西"
            angle = min(bearing, abs(bearing - 180), 360 - bearing)
            direction = meridian + "偏" + side + spoken_number(angle) + "度"
        return f"{subject}向{direction}方向移动了{spoken_number(distance)}千米。"
    if player is not None:
        return None  # PvP movement is a directed surface distance; remote exposures never move a player.
    target = station_site(row)
    if target is None or previous is None:
        return None
    lat, lon = target
    if abs(lat - previous[0]) <= 1e-9 and (abs(lat) == 90 or abs(math.remainder(lon - previous[1], 360)) <= 1e-9):
        return None
    latitude = ("北纬" if lat >= 0 else "南纬") + spoken_number(abs(lat)) + "度"
    longitude = ("东经" if lon >= 0 else "西经") + spoken_number(abs(lon)) + "度"
    return f"观测者将观测站移动到了{latitude}，{longitude}。"


def cited_targets(row, last_sky, skies):
    targets = {}
    for raw in row.get("references") or []:
        source_step, number, ref = raw.get("step"), field(raw, "number"), field(raw, "ref")
        source = skies.get(source_step)
        if source is None or not number:
            continue
        # An object can receive a different number in every exposure. Only its identity
        # carries across frames. Use its archived position if absent from the current sky.
        current = last_sky.indexed.get(("ref", ref)) if last_sky and ref else None
        if current and current["alt"] >= 0:
            sky, a, h, name = last_sky, current["az"], current["alt"], field(current, "name")
        else:
            star = source.indexed.get(("ref", ref)) or source.indexed.get(("number", number))
            sky, a, h = source, numeric(raw.get("az"), star["az"] if star else None), numeric(raw.get("alt"), star["alt"] if star else None)
            name = field(star, "name") if star else ""
        if a is not None and h is not None:
            focus = Focus(source_step, number, field(raw, "name") or name or ref or "未命名天体", a, h, ref)
            for mention in raw["mentions"]:
                targets[mention] = (sky, focus)
    return targets


def operation_narration(moment, row):
    activity = moment["activity"]
    if activity not in ("build_site", "equip", "exposure", "rented_exposure", "survey"):
        return None
    site = row.get("siteLabel") or (f"第{moment['siteId']}号台址" if moment.get("siteId") else "")
    if row.get("siteLabel"):
        number, separator, name = site.partition(":")
        if separator and number.isdecimal():
            site = f"{number}号玩家的{name}"
    instrument = moment.get("instrument") or ""
    if activity == "build_site":
        source = (row.get("charge") or {}).get("surveyStep")
        location = f"在第{source}步勘测的位置" if source is not None else "在勘测点"
        text = f"观测者{location}建立了{site}，安装{instrument}。"
    elif activity == "equip":
        text = f"观测者为{site}换装了{instrument}。"
    else:
        duration = spoken_number(row["exposureSeconds"])
        text = (f"观测者调度{site}的{instrument}进行{row.get('band') or 'G'}波段曝光，时长{duration}秒。"
                if activity in ("exposure","rented_exposure") else f"观测者使用便携仪器勘测，曝光{duration}秒。")
    if moment.get("cost") is not None:
        text += f"本次支出{moment['cost']}。"
    return text


def step_pages(row, step, index, kind, last_sky, skies, movement=None, dispatch=None):
    pages = []
    title = TYPES.get(kind, "对局事件" if row.get("clock") is not None else "记录")
    targets = cited_targets(row, last_sky, skies)

    def add_pages(heading, body):
        body = body.replace("\r\n", "\n").replace("\r", "\n")
        mentions = []
        for match in MENTION.finditer(body):
            group = next(i for i in (2, 3, 4) if match[i] is not None)
            target = targets.get(match[0])
            if target:
                mentions.append((match.start(group), match.end(group), target))
        cursor = 0
        for number, block in enumerate(paginate(body, font(23))):
            text = block.text.strip()
            start = body.index(text, cursor)
            cursor = start + len(text)
            prefix = heading + "。" if number == 0 else ""
            if not pages:
                loc = f"{row['agentName']}，第{row['runStep']}步" if row.get("runStep") else f"第{step}步"
                prefix = loc+"，"+title+"。" + prefix
            speech, cues, pos = prefix, [], start
            for begin, end, target in mentions:
                if not start <= begin < cursor:
                    continue
                speech += body[pos:begin]
                # Narrate the resolved ID; subtitles retain the observer's literal wording.
                speech = re.sub(r"[#＃第]\s*$", "", speech)
                round_id, ordinal = target[1].number.split(".")
                spoken = f"第{round_id}轮第{ordinal}" + ("" if body[end:].lstrip().startswith("号") else "号")
                cues.append(Cue(len(speech), *target))
                speech += spoken
                pos = end
            pages.append(Page(step, index, kind, heading, block.lines, speech + body[pos:cursor], last_sky, cues=tuple(cues)))

    for key, heading in (("thought", "思路"), ("reason", "理由"), ("text", title + "内容")):
        if content := field(row, key):
            add_pages(heading, content)
    if not pages:
        content = (f"方位角 {fmt(last_sky.az)}°，高度角 {fmt(last_sky.alt)}°，查询半径 {fmt(last_sky.radius)}°。"
                   if kind == "observation" else "这一步没有文字记录。")
        add_pages(title, content)
    if dispatch:
        pages[:0] = [Page(step, index, kind, "台址调度", block.lines, block.text, last_sky, speaker="narrator")
                     for block in paginate(dispatch, font(23))]
    if movement:
        pages[:0] = [Page(step, index, kind, "观测站移动", block.lines, block.text, last_sky, speaker="narrator")
                     for block in paginate(movement, font(23))]
    for n, page in enumerate(pages, 1):
        page.page_no, page.pages = n, len(pages)
    return pages


def sky_image(canvas, sky, camera, focus, opening=False, previous=None, amount=1.0):
    im, target_label = canvas.frame(sky, camera, previous.sky if previous else None, amount,
                                   focus.name if focus and amount == 1 else None)
    if amount == 0 and previous:
        sky, opening = previous.sky, previous.kind == "opening"
    if not sky:
        write(ImageDraw.Draw(im), CENTER[0], round(CENTER[1])+8,
              "长夜月 / 原星观测台" if opening else "尚无观测星表", 23, MUTED, align="center")
    opacity = 1.0
    if previous and amount < 1 and (previous.focus or focus):
        focus_xy = canvas.moving_marker(camera, previous.sky, sky, previous.focus, focus, amount)
        if previous.focus is None:
            opacity = amount
        elif focus is None:
            opacity = 1 - amount
    else:
        focus_xy = canvas.project(camera, focus) if focus else None
    if focus_xy:
        background = im.copy() if opacity < 1 else None
        draw = ImageDraw.Draw(im)
        x, y = focus_xy[:2]
        draw.ellipse((x - 13, y - 13, x + 13, y + 13), outline=SIGNAL, width=2)
        for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            draw.line(
                (x + dx * 15, y + dy * 15, x + dx * 23, y + dy * 23), fill=SIGNAL, width=2
            )
        if amount == 1:
            text = (f"#{focus.number} " if focus.number else "") + target_label
            face = font(17, "bold")
            # The catalog abbreviation and observation number must both stay readable.
            if target_label == focus.name:
                text = fitted(text, face, 205)
            width = math.ceil(face.getlength(text)) + 16
            label_x = round(x + 23 if x + 23 + width <= MAP[0] - 4 else x - 23 - width)
            label_x = max(2, min(MAP[0]-width-2, label_x))
            top = max(2, min(MAP[1]-28, round(y)-13))
            draw.rectangle((label_x, top, label_x+width, top+25), fill=SIGNAL)
            write(draw, label_x+8, top+19, text, 17, BLACK, "bold")
        if background is not None:
            im = Image.blend(background, im, opacity)
    return im


def observation_time(seconds):
    value = numeric(seconds)
    if value is None:
        return "—"
    sign = "−" if value < 0 else ""
    if 0 < abs(value) < .001:
        return sign + "不足 1 毫秒"
    millis = math.floor(abs(value) * 1000 + .5)
    if 0 < millis < 1000:
        return f"{sign}{millis} 毫秒"
    days, rest = divmod(millis, 86400000)
    hours, rest = divmod(rest, 3600000)
    minutes, rest = divmod(rest, 60000)
    parts = [f"{n} {label}" for n, label in [(days, "天"), (hours, "小时"), (minutes, "分钟")] if n]
    if rest or not parts:
        parts.append(f"{format(rest / 1000, '.3f').rstrip('0').rstrip('.')} 秒")
    return sign + " ".join(parts)


def schedule_time(seconds):
    value = numeric(seconds)
    if value is None:
        return "—"
    whole = int(value)
    hours, rest = divmod(abs(whole), 3600)
    minutes, seconds = divmod(rest, 60)
    sign = "−" if whole < 0 else ""
    return f"{sign}{hours:02d}:{minutes:02d}:{seconds:02d}"


def exposure_caption(page):
    return "累计曝光  " + observation_time(page.exposure_ms / 1000)


ICON_DIR = Path(__file__).resolve().parents[1] / "src/main/resources/static/vendor/model-icons"


@lru_cache(maxsize=64)
def model_icon(family, model, player_number=None):
    key = "zai" if family == "glm" else family
    badge = Image.new("RGBA", (48, 48))
    draw = ImageDraw.Draw(badge)
    draw.rectangle((0, 0, 47, 47), fill=SURFACE)
    if key and key.isascii() and key.isalpha() and (ICON_DIR / (key + ".png")).is_file():
        with Image.open(ICON_DIR / (key + ".png")) as image:
            logo = image.convert("RGBA").resize((38, 38), Image.Resampling.LANCZOS)
        badge.alpha_composite(logo, (5, 5))
    else:
        initials = "".join(c for c in model.split("/")[-1] if c.isalnum())[:2].upper() or "?"
        write(draw, 24, 30, initials, 19, WHITE, "bold", align="center")
    if player_number is not None:
        label = str(player_number)
        face = font(15,"bold")
        width = max(18, math.ceil(face.getlength(label)) + 7)
        left = max(0,48-width)
        draw.rounded_rectangle((left,28,47,47),radius=4,fill=SIGNAL,outline=BLACK,width=1)
        write(draw,(left+47)/2,43,label,15,BLACK,"bold",align="center")
    return badge


PANEL = (842, 100, 406, 541)


def portrait_layer(encoded):
    if not encoded:
        return None
    _, _, width, height = PANEL
    with Image.open(BytesIO(base64.b64decode(encoded, validate=True))) as source:
        if source.width * source.height > 20_000_000:
            raise ValueError("模型立绘超过 2000 万像素")
        cropped = source.convert("RGBA").crop((0, 0, source.width, max(1, round(source.height * .75))))
    art = ImageOps.contain(cropped, (round(width * .70), height), Image.Resampling.LANCZOS)
    layer = Image.new("RGBA", (width,height))
    layer.paste(art, (width-art.width, height-art.height))
    layer.putalpha(layer.getchannel("A").point(lambda alpha: round(alpha * .30)))
    return layer


@lru_cache(maxsize=1)
def observatory_mark():
    # A monochrome crescent and a single star for the observatory masthead.
    mark = Image.new("RGBA", (192, 192))
    draw = ImageDraw.Draw(mark)
    draw.ellipse((5, 19, 161, 177), fill=WHITE)
    draw.ellipse((43, -7, 175, 145), fill=(0, 0, 0, 0))
    draw.polygon([(145, 12), (152, 38), (177, 45), (152, 52),
                  (145, 78), (138, 52), (113, 45), (138, 38)], fill=WHITE)
    return mark.resize((48, 48), Image.Resampling.LANCZOS)


def version_string(job, key):
    version = field(job, key)
    return ("v" + version if version[:1].isdigit() else version) or "未记录"


def fit_field(draw, x, baseline, value, width, size, *, keep_suffix=False):
    """Leave room for the end of model identifiers and keep dense telemetry legible."""
    value = " ".join(value.split())
    while size > 15 and font(size).getlength(value) > width:
        size -= 1
    face = font(size)
    if keep_suffix and face.getlength(value) > width:
        suffix = value[-10:]
        value = fitted(value[:-10], face, width-face.getlength(suffix)) + suffix
    write(draw, x, baseline, value, size, width=width)


GLOBE_SIZE = 204
GLOBE_ORIGIN = (602, 157)
ACTIVITIES = {"rented_exposure":"租入曝光","survey":"便携勘测", "exposure":"台址曝光", "build_site":"建立台址", "equip":"更换设备",
              "opening":"开局", "movement":"观测站移动", **{k:v for k,v in TYPES.items() if k not in ("build_site","equip")}}


def business_panel(im, sky_canvas, film, moment, page, rule):
    draw = ImageDraw.Draw(im)
    draw.rectangle((32,147,821,640),fill=SURFACE)
    im.paste(sky_canvas.resize((550,324),Image.Resampling.LANCZOS),(32,155))
    draw.line((590,151,590,480),fill=RULE)
    count_sites = sum(s["builtAt"] <= moment["step"] for s in film["sites"])
    write(draw,610,390,"观测站位置" if film.get("classic") else "台址分布",22,WHITE,"bold")
    position = f"{fmt(moment.get('lat'),2)}° / {fmt(moment.get('lon'),2)}°"
    write(draw,610,418,position if film.get("classic") else f"已建 {count_sites} 座",17,MUTED)
    write(draw,610,445,"金线 / 照度昼夜分界" if rule.get("daylightThreshold") is not None else "金线 / 几何晨昏线",14,MUTED)
    write(draw,610,470,"黄点 / 本步　空心 / 背面" if film.get("classic") else "菱形 / 玩家　圆点 / 台址",14,MUTED)
    draw.line((44,492,810,492),fill=RULE)
    action = ACTIVITIES.get(moment["activity"],"记录")
    if moment.get("siteId") or moment.get("pointLabel"):
        station=next((s for s in film["sites"] if s["id"]==moment.get("siteId")),{})
        label=station.get("label") or moment.get("pointLabel") or f"#{moment['siteId']}"
        action += f"　{label}　{moment['instrument']}"
    fit_field(draw,46,547,action,545,27)
    if moment["activity"] == "opening":
        movement = {"surface":"按方位和地表距离移动", "coordinates":"按经纬度移动", "fixed":"固定站点"}
        notes = [movement.get(rule.get("movementMode")), "起点经纬度公开" if rule.get("revealStartCoordinates") else "起点经纬度隐藏",
                 "时间只可持平或前进" if rule.get("timeForwardOnly") else "可调整观测时间"]
        write(draw,46,600,"　·　".join(filter(None,notes)),16,MUTED,width=750)
    elif moment["activity"] in ("survey","exposure","observation","rented_exposure") and page.sky:
        sky=page.sky
        write(draw,46,600,f"{field(sky.meta,'band')} 波段　 方位 {fmt(sky.az)}°　高度 {fmt(sky.alt)}°　视场半径 {fmt(sky.radius)}°",16,MUTED,width=540)
    if moment["step"] and moment.get("seeing") is not None:
        write(draw,610,545,"台址视宁度",16,MUTED)
        fit_field(draw,610,600,f"{moment['seeing']:.3g}″",180,24)


def sky_panel(im, draw, page, job, sky_canvas):
    x0,y0 = ORIGIN
    _,sy,_,height = PANEL
    bottom = sy + height
    # Instrument viewport. Place readouts in the rails outside the sky projection.
    draw.rectangle((x0, sy, x0+MAP[0]-1, y0-1), fill=SURFACE)
    write(draw, x0+14, sy+28, "// SKY", 13, MUTED, "label")
    title = field(job, "worldTitle") or "观测天球"
    station = field(job, "stationName")
    sky_title = title if not station or station == title else title + " / " + station
    if page.focus:
        frame = f"引用第 {page.focus.step} 步 #{page.focus.number}"
    elif page.journey:
        frame = "观测站移动"
    elif page.sky and page.sky.step == 0:
        frame = "起始站点"
    elif page.sky:
        frame = f"第 {page.sky.step} 步天球"
    else:
        frame = "等待观测"
    frame = fitted(frame, font(15), 236)
    frame_width = font(15).getlength(frame)
    write(draw, x0+88, sy+30, sky_title, 21, WHITE, "bold", width=MAP[0]-117-frame_width)
    write(draw, x0+MAP[0]-14, sy+29, frame, 15, MUTED, align="right")
    im.paste(sky_canvas, ORIGIN)
    rail = y0 + MAP[1]
    draw.rectangle((x0, rail, x0+MAP[0]-1, bottom-1), fill=SURFACE)
    draw.line((x0, rail, x0+MAP[0]-1, rail), fill=RULE)
    if page.sky and not page.sky.meta.get("stationView"):
        band = field(page.sky.meta, "band")
        if band:
            write(draw, x0+560, rail+20, "波段", 14, MUTED)
            write(draw, x0+609, rail+20, band, 16)
        for n, (label, value) in enumerate((("方位角",page.sky.az), ("高度角",page.sky.alt), ("查询半径",page.sky.radius))):
            x = x0+14+n*182
            write(draw, x, rail+20, label, 14, MUTED)
            write(draw, x+67, rail+20, fmt(value,2)+"°", 16)
    elif page.sky:
        write(draw, x0+14, rail+20, "地平坐标系", 14, MUTED)


TELESCOPES_PER_SCREEN = 5


def telescope_panel(draw, scopes, active):
    left, right, top = ORIGIN[0], ORIGIN[0]+MAP[0], PANEL[1]
    bottom = top+PANEL[3]
    draw.rectangle((left,top,right-1,bottom-1),fill=SURFACE)
    first = active // TELESCOPES_PER_SCREEN * TELESCOPES_PER_SCREEN
    stop = min(first+TELESCOPES_PER_SCREEN,len(scopes))
    write(draw,left+18,top+44,"本局望远镜",30,WHITE,"bold")
    write(draw,right-18,top+41,f"{active+1:02d} / {len(scopes):02d}",20,MUTED,"label",align="right")
    # Column ends are shared by the headers and right-aligned numeric values.
    columns = ((418,"口径 / mm","apertureMm"),(538,"视场半径 / °","fieldRadiusDeg"),
               (665,"购置经费","price"),(802,"经费 / 秒","perSecond"))
    write(draw,left+20,top+92,"设备名称 / 代号",16,MUTED)
    for x,title,_ in columns:
        write(draw,x,top+92,title,16,MUTED,align="right")
    draw.line((left+14,top+105,right-14,top+105), fill=RULE)
    for i in range(first,stop):
        scope=scopes[i]
        y=top+112+(i-first)*76
        if i==active:
            draw.rectangle((left+8,y,right-8,y+72),fill="#35382a")
            draw.rectangle((left+8,y,left+12,y+72),fill=SIGNAL)
        ink=SIGNAL if i==active else WHITE
        write(draw,left+22,y+32," ".join(scope["name"].split()),23,ink,"bold",width=247)
        portable = "surveyMaxSeconds" in scope
        detail = "开局自带 · G 波段" if portable else scope["id"]
        write(draw,left+23,y+55,detail,15,MUTED,width=247)
        for x,_,key in columns:
            value=telescope_number(scope[key])
            size=22 if font(22).getlength(value)<=108 else 16
            write(draw,x,y+45,value,size,ink,width=112,align="right")
        draw.line((left+15,y+75,right-15,y+75),fill=RULE)
    current = scopes[active]
    if "surveyMaxSeconds" in current:
        limit = telescope_number(current["surveyMaxSeconds"])
        noise = telescope_number(current["surveyNoiseFactor"])
        note = f"便携勘测  ·  单次曝光上限 {limit} 秒  ·  误差倍率 {noise} 倍  ·  视场列为最大查询半径"
    else:
        note = "建站另计台址费，换机按新设备的购置价计费。"
    write(draw,left+18,bottom-16,note,15,MUTED)


def overlay(page, job, steps, serial, total, sky_canvas, site=None):
    im = Image.new("RGB", SIZE, PAPER)
    draw = ImageDraw.Draw(im)
    x0, y0 = ORIGIN
    sx, sy, sw, sh = PANEL
    right, bottom = sx+sw, sy+sh
    opening = page.kind == "opening"
    narrator = page.speaker == "narrator"

    # Masthead. Both version stamps and the observer identity stay above the film.
    mark = observatory_mark()
    im.paste(mark, (x0,26), mark)
    write(draw, x0+63, 31, "// PROTOSTAR OBSERVATORY", 13, MUTED, "label")
    write(draw, x0+63, 72, "长夜月 / 原星观测台", 34, WHITE, "bold")
    for x, label, key in ((504, "当前版本", "renderVersion"), (662, "对局版本", "gameVersion")):
        draw.line((x, 29, x, 73), fill=RULE)
        write(draw, x+13, 41, label, 14, MUTED)
        fit_field(draw, x+13, 70, version_string(job, key), 133, 23)
    actor = (job.get("participants") or {}).get(page.actor,job)
    model, harness = field(actor, "model"), field(actor, "harness")
    badge = model_icon(field(actor, "modelFamily"), model, actor.get("playerNumber"))
    im.paste(badge, (sx, 25), badge)
    for y, label, value in ((30, "观测者", field(actor, "agentName")), (52, "MODEL", model), (74, "HARNESS", harness)):
        write(draw, sx+62, y, label, 13, MUTED, "label")
        fit_field(draw, sx+150, y+1, value or "未登记", sw-150, 18, keep_suffix=True)
    draw.line((x0, 87, right, 87), fill=RULE)

    film = job.get("siteFilm")
    moment = film["moments"][page.board_step] if film else None
    if not page.uses_sky:
        management = job["stationRule"].get("management") or {}
        if page.seeing_map:
            assessment=job.get("atmosphere") if page.heading=="大气判定" else None
            seeing_panel(im,draw,job.get("seeingMap"),job["stationRule"].get("seeing"),assessment)
        else:
            telescope_panel(draw,telescope_catalogue(management),page.telescope_index)
        if moment is None:
            moment = {"t":0,"spent":0,"balance":management.get("budget")}
    else:
        sky_panel(im,draw,page,job,sky_canvas)
    if film and page.uses_sky:
        if page.speaker=="narrator" and page.heading=="观测站移动":
            before=film["moments"][page.previous_board_step]
            moment={**moment,"activity":"movement","cost":None,"spent":before["spent"],"balance":before.get("balance"),
                    "lat":None,"lon":None,"seeing":None}
        if site is not None:
            moment={**moment,"lat":site[0],"lon":site[1]}
        business_panel(im, sky_canvas, film, moment, page, job.get("stationRule") or {})

    # The transcript is set on a shared baseline with the original portrait treatment.
    draw.rectangle((sx, sy, right-1, bottom-1), fill=SURFACE)
    if not narrator and (portrait := actor.get("portraitLayer")) is not None:
        im.paste(portrait, (sx,sy), portrait)
    inner = sx+25
    write(draw, inner, sy+29, "// NARRATION" if narrator else "// OBSERVER LOG", 13, MUTED, "label")
    stamp = "开场" if opening else f"{page.step:02d}"
    stamp_size = 23 if opening else 32
    stamp_w = math.ceil(font(stamp_size, "bold").getlength(stamp))+20
    write(draw, right-25, sy+29, "INTRO" if opening else "STEP", 13, MUTED, "label", align="right")
    draw.rectangle((right-25-stamp_w, sy+40, right-25, sy+82), fill=SIGNAL)
    write(draw, right-25-stamp_w/2, sy+71, stamp, stamp_size, BLACK, "bold", align="center")
    write(draw, inner, sy+86, page.heading, 34, WHITE, "bold", width=sw-65-stamp_w)
    role = ("旁白 · "+field(actor,"agentName") if page.actor else "旁白") if narrator else " / ".join(filter(None,(field(actor,"agentName"), TYPES.get(page.kind,"记录"))))
    write(draw, inner, sy+118, role, 16, MUTED, width=sw-50)
    draw.line((inner, sy+137, right-25, sy+137), fill=RULE)
    for i, line in enumerate(page.lines):
        write(draw, inner, sy+178+i*36, line, 23)
    draw.line((inner, bottom-77, right-25, bottom-77), fill=RULE)
    if page.uses_sky and page.sky and not (opening and moment and not (job.get("stationRule") or {}).get("revealStartCoordinates")):
        lat, lon = site if site is not None else (page.sky.meta.get("lat"), page.sky.meta.get("lon"))
        if moment and moment.get("lat") is not None and site is None:
            lat,lon=moment["lat"],moment["lon"]
        loc = f"纬度 {fmt(lat,2)}°   /   经度 {fmt(lon,2)}°"
        write(draw, inner, bottom-48, loc, 15)
    write(draw, inner, bottom-18, "记录页", 14, MUTED)
    write(draw, right-24, bottom-17, f"{page.page_no:02d} / {page.pages:02d}", 18, WHITE, "bold", align="right")

    # Footer metrics. Match the two upper columns and measure long historical values.
    draw.line((x0, 655, right, 655), fill=RULE)
    if moment and not (film or {}).get("classic"):
        metrics = ((x0,232,"调度时刻",schedule_time(moment["t"])),
                   (280,153,"本步费用",str(moment["cost"]) if moment.get("cost") is not None else "—"),
                   (456,158,"累计支出",str(moment["spent"])),
                   (640,166,"剩余经费",str(moment["balance"]) if moment.get("balance") is not None else "无限"))
    else:
        clock = "模拟时刻" if page.sky and page.sky.meta.get("stationView") else "观测时刻"
        metrics = ((x0,386,clock,observation_time(page.sky.meta.get("t")) if page.sky else "—"),
                   (440,386,"累计曝光",exposure_caption(page).removeprefix("累计曝光  ")))
    for x,width,label,value in metrics:
        write(draw,x,675,label,14,MUTED)
        fit_field(draw,x,702,value,width,23)
    write(draw, sx, 677, "回放进度", 15, MUTED)
    write(draw, right, 677, f"{page.index:02d} / {steps:02d} 步", 17, WHITE, "bold", align="right")
    draw.rectangle((sx, 692, right-1, 699), fill=SURFACE)
    for x in range(sx, right-8, 7):
        draw.line((x, 699, x+7, 692), fill=RULE)
    progress = round(sw * (serial+1) / total)
    if progress:
        draw.rectangle((sx, 692, sx+progress-1, 699), fill=SIGNAL)
    return im


class RenderProgress:
    def __init__(self, total):
        value = os.environ.get("ASTRO_VIDEO_PROGRESS_FILE")
        self.path = Path(value) if value else None
        self.total = total

    def report(self, stage, completed):
        if self.path is None:
            return
        temporary = self.path.with_suffix(".tmp")
        temporary.write_text(json.dumps({"stage": stage, "completed": completed, "total": self.total}), encoding="utf-8")
        os.replace(temporary, self.path)

    @contextmanager
    def audio(self, pages, duration_factor, on_ready=None):
        if self.path is None:
            yield
            return
        self.report("audio", 0)
        stopped = threading.Event()

        def monitor():
            pending = set(range(len(pages)))
            while pending and not stopped.wait(1):
                finished = {i for i in pending if pages[i].ready(duration_factor)}
                if finished:
                    if on_ready:
                        for index in finished:
                            on_ready(index)
                    pending.difference_update(finished)
                    self.report("audio", self.total - len(pending))

        thread = threading.Thread(target=monitor, daemon=True)
        thread.start()
        try:
            yield
        finally:
            stopped.set()
            thread.join()


@dataclass(frozen=True, slots=True)
class MovementClock:
    first: int
    depart: int
    arrive: int
    last: int

    def progress(self, frame):
        t = max(0, min(1, (frame-self.depart)/(self.arrive-self.depart)))
        return t*t*(3-2*t)


@dataclass(slots=True)
class AudioSlot:
    first: int
    frames: int
    lead_samples: int
    voice_samples: int
    spin_offset: int
    movement: MovementClock | None = None


def audio_timeline(pages, voices, fps, transition_seconds):
    """Align movement with the actual WAV and reserve silent frames for both camera turns."""
    samples_per_frame = HZ // fps
    turn_frames = max(2, round(max(.9, transition_seconds)*fps))
    slots = []
    first_frame = spin_offset = 0
    for i, (page, voice) in enumerate(zip(pages, voices, strict=True)):
        with wave.open(str(voice), "rb") as wav:
            samples = wav.getnframes()
        if page.journey:
            first_page = i == 0 or pages[i-1].journey is not page.journey
            last_page = i+1 == len(pages) or pages[i+1].journey is not page.journey
            if first_page:
                group = i
            lead = turn_frames*samples_per_frame if first_page else 0
            spoken_frames = math.ceil((lead+samples)/samples_per_frame)
            frames = spoken_frames + (turn_frames+1 if last_page else 0)
        else:
            lead = LEAD_SAMPLES
            seconds = max((samples+lead)/HZ+.33, 2.2, sum(len(s) for s in page.lines)/15)
            frames = math.ceil(seconds*fps)
        slots.append(AudioSlot(first_frame,frames,lead,samples,spin_offset))
        if page.journey and last_page:
            first = slots[group].first
            clock = MovementClock(first,first+turn_frames,first_frame+spoken_frames,first_frame+frames-1)
            for slot in slots[group:]:
                slot.movement = clock
            spin_offset += clock.last-clock.first
        first_frame += frames
    return slots


def append_audio(voice, destination, slot, fps):
    with wave.open(str(voice), "rb") as wav:
        if (
            wav.getnchannels(),
            wav.getsampwidth(),
            wav.getframerate(),
            wav.getcomptype(),
        ) != (1, 2, HZ, "NONE"):
            raise ValueError("旁白 WAV 需要为 44100 Hz、单声道、PCM16")
        data = wav.readframes(wav.getnframes())
    if not data or len(data) % 2:
        raise ValueError("旁白 WAV 无音频数据")
    samples = array.array("h")
    samples.frombytes(data)
    if sys.byteorder != "little":
        samples.byteswap()
    if not any(samples):
        raise ValueError("旁白 WAV 为静音")
    duration_samples = slot.frames * (HZ // fps)
    if len(samples) != slot.voice_samples or duration_samples < slot.lead_samples + len(samples):
        raise ValueError("旁白时间轴对齐失败")
    destination.write(bytes(slot.lead_samples * 2))
    destination.write(data)
    destination.write(bytes((duration_samples - slot.lead_samples - len(samples)) * 2))


@dataclass(frozen=True, slots=True)
class HardwareEncoder:
    codec: str
    device: Path | None = None

    def command(self, fps, frames, pad_frames):
        filters = [f"tpad=stop_mode=clone:stop={pad_frames}", "format=nv12"]
        device_args = []
        if self.codec == "h264_vaapi":
            device_args = ["-vaapi_device", str(self.device)]
            filters.append("hwupload")
            quality = ["-qp", "22"]
        else:
            quality = ["-preset", "p4", "-rc", "vbr", "-cq", "22", "-b:v", "0"]
        return [
            "ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-y", *device_args,
            "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{SIZE[0]}x{SIZE[1]}",
            "-r", str(fps), "-i", "pipe:0", "-an", "-vf", ",".join(filters),
            "-frames:v", str(frames), "-c:v", self.codec, *quality,
            "-profile:v", "high", "-bf", "0", "-g", str(fps * 6),
        ]

    def __str__(self):
        return f"{self.codec} ({self.device})" if self.device else self.codec


def select_hardware_encoder(fps):
    requested = os.environ.get("ASTRO_VIDEO_ENCODER", "auto")
    if requested not in {"auto", "h264_vaapi", "h264_nvenc"}:
        raise ValueError("ASTRO_VIDEO_ENCODER 可选 auto、h264_vaapi 或 h264_nvenc")
    candidates = []
    if requested in {"auto", "h264_vaapi"}:
        candidates.extend(HardwareEncoder("h264_vaapi", device) for device in sorted(Path("/dev/dri").glob("renderD*")))
    if requested in {"auto", "h264_nvenc"}:
        candidates.append(HardwareEncoder("h264_nvenc"))

    # Exercise the real frame size, pixel conversion and padding before starting TTS.
    frame = bytes(SIZE[0] * SIZE[1] * 3)
    errors = []
    for encoder in candidates:
        try:
            result = subprocess.run(encoder.command(fps, 2, 1) + ["-f", "null", "-"],
                                    input=frame, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, timeout=15)
        except subprocess.TimeoutExpired:
            errors.append(f"{encoder}: 探测超时")
            continue
        if result.returncode == 0:
            return encoder
        errors.append(f"{encoder}: {result.stderr.decode(errors='replace').strip()}")
    reason = "\n".join(errors) or "找不到 VA-API 渲染设备 /dev/dri/renderD*"
    raise RuntimeError("没有可用的 H.264 硬件编码器：\n" + reason)


def speech_cue_times(pages, voices, work):
    indices = [i for i, page in enumerate(pages) if page.cues]
    if not indices:
        return {}
    manifest, output = work / "speech-cues.json", work / "cue-times.json"
    rows = [{"wav": str(voices[i]), "text": spoken_text(pages[i].speech),
             "offsets": [cue.offset for cue in pages[i].cues]} for i in indices]
    manifest.write_text(json.dumps(rows, ensure_ascii=False), encoding="utf-8")
    media_run("speech-cues", manifest, output)
    results = json.loads(output.read_text())
    return {i: result["seconds"] for i, result in zip(indices, results, strict=True)}


def page_intervals(page, seconds, frames, fps, canvas, initial_camera=None):
    # Keep the observer's field of view. Pan only if the target or reticle
    # would be clipped by the viewport, title, or coordinate strip.
    state = replace(page, camera=initial_camera or canvas.camera(page.sky))
    start = 0
    count = len(page.cues)
    if count >= frames:
        raise ValueError("引用数超过此页可用的视频帧数")
    for i, (cue, t) in enumerate(zip(page.cues, seconds, strict=True)):
        frame = max(start + 1, min(frames - count + i, math.ceil((t + LEAD_SAMPLES / HZ) * fps - 1e-9)))
        yield start, frame, state
        camera = state.camera
        focus = cue.focus
        point = canvas.project(camera, focus)
        if not point or not (30 <= point[0] <= MAP[0] - 30 and 73 <= point[1] <= MAP[1] - 63):
            camera = Camera(focus.az, focus.alt, camera.fov)
        state = replace(page, camera=camera, sky=cue.sky, focus=focus)
        start = frame
    yield start, frames, state


def different_view(source, target):
    return source is not None and (source.sky is not target.sky or source.camera != target.camera
                                   or source.focus != target.focus)


def page_shots(page, previous, seconds, frames, fps, canvas, transition_frames):
    # Each cue is an arrival deadline on the existing audio clock. Allocate the pan
    # before that frame and hold the final view until the next pan starts.
    initial = previous.camera if previous and previous.sky is page.sky else None
    intervals = list(page_intervals(page, seconds, frames, fps, canvas, initial))
    first = intervals[0][2]
    next_cue = intervals[1][0] if len(intervals) > 1 else None
    entering = different_view(previous, first)
    if entering and next_cue is not None and next_cue <= transition_frames:
        # With an early citation, move straight from the last frame to the target.
        # Stopping at the default centre on the way would consume the available frames.
        anchors = [(start, view) for start, _, view in intervals[1:]]
    else:
        room = (next_cue - 1) // 2 if next_cue is not None else frames - 1
        arrival = min(transition_frames, room) if entering else 0
        anchors = [(arrival, first)] + [(start, view) for start, _, view in intervals[1:]]

    starts = [0]
    for (last, last_view), (arrival, _) in zip(anchors, anchors[1:]):
        # Keep each spoken label readable during rapid enumerations while still
        # reaching every subsequent target on its cue.
        hold = max(1, min(round(.20 * fps), (arrival - last) // 3)) if last_view.focus else 1
        starts.append(max(last + hold, arrival - transition_frames))
    for (arrival, view), start, end in zip(anchors, starts, starts[1:] + [frames], strict=True):
        yield end - start, arrival - start, view


def video_clip(canvas, work, page, previous, job, steps, serial, total, frames, fps, transition_frames, encoder,
               part=0, movement=None, start_frame=0, spin_offset=0):
    path = work / f"scene-{serial:05}-{part:03}.mp4"
    shift = min(transition_frames, frames - 1) if different_view(previous, page) else 0
    film = job.get("siteFilm") if page.uses_sky else None
    def position(frame):
        return page.journey.view(movement.progress(start_frame+frame),page.camera)[3]
    # The globe and sky use the same absolute frame clock, including across caption pages and CDP batches.
    globes = canvas.globe_frames(page.board_step,start_frame,frames,fps,bool(movement),
            position if movement and not film.get("journeys") else None,asdict(movement) if movement else None,spin_offset) if film else None
    if not page.uses_sky:
        shift = 0
    cmd = encoder.command(fps, frames, 0 if film or movement else frames - shift - 1) + [str(path)]
    with tempfile.TemporaryFile() as errors:
        proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=errors)
        try:
            for k in range(frames if film or movement else shift + 1):
                if not page.uses_sky:
                    frame = overlay(page,job,steps,serial,total,None)
                elif movement and (k==0 or start_frame+k<=movement.arrive):
                    current=start_frame+k
                    left,right,mix,site,camera = page.journey.view(movement.progress(current),page.camera)
                    if current < movement.depart and previous:
                        cur = canvas.image(left,camera,previous.sky,(current-movement.first)/(movement.depart-movement.first))
                    else:
                        cur = canvas.station_image(left,right,camera,mix,site)
                    frame = overlay(page,job,steps,serial,total,cur,site)
                elif k <= shift:
                    # The final frame of the preceding clip is already at fraction zero.
                    f = (k + 1) / (shift + 1)
                    smooth = f * f * (3 - 2 * f)
                    camera = (
                        previous.camera.blend(page.camera, smooth) if k < shift else page.camera
                    )
                    cur = sky_image(canvas, page.sky, camera, page.focus, page.kind == "opening", previous, smooth)
                    # Announce the new lock only once the camera has reached it.
                    shown = replace(page, focus=None) if page.focus and k < shift else page
                    frame = overlay(shown, job, steps, serial, total, cur)
                if film:
                    globe=next(globes)
                    x,y=GLOBE_ORIGIN
                    frame.paste(SURFACE,(x,y,x+GLOBE_SIZE,y+GLOBE_SIZE))
                    frame.paste(globe,GLOBE_ORIGIN,globe)
                proc.stdin.write(frame.tobytes())
            proc.stdin.close()
            if proc.wait():
                raise RuntimeError("ffmpeg 视频编码失败")
        except BaseException:
            if proc.poll() is None:
                proc.kill()
            proc.wait()
            errors.seek(0)
            detail = errors.read(2048).decode(errors="replace")
            if detail:
                print(detail, file=sys.stderr)
            raise
    return path


def render(input_file, output_file, fps):
    output_file.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryFile(dir=output_file.parent) as storage:
        with input_file.open(encoding="utf-8-sig") as source:
            job = read_manifest(source, storage)
        render_job(job, output_file, fps)


def render_job(job, output_file, fps):
    settings = job.get("settings") or {}
    fps = settings.get("fps", 30) if fps is None else fps
    if not isinstance(fps, int) or fps <= 0 or HZ % fps:
        raise ValueError("帧速率须为能整除 44100 的正整数")
    transition_seconds = settings.get("transitionSeconds", 0.85)
    if not 0.25 <= transition_seconds <= 2:
        raise ValueError("无效的转场时长")
    if not field(job, "renderVersion"):
        # Standalone renders can also read manifests written before version stamping.
        pom = Path(__file__).resolve().parents[1] / "pom.xml"
        job["renderVersion"] = ElementTree.parse(pom).findtext("{*}version") if pom.is_file() else None
    job["portraitLayer"] = portrait_layer(job.pop("observerPortrait", None))
    for actor in (job.get("participants") or {}).values():
        actor["portraitLayer"] = portrait_layer(actor.pop("observerPortrait",None))
    pages, steps = storyboard(job)
    if not pages:
        raise ValueError("没有可渲染的回放内容")
    with tempfile.TemporaryDirectory(prefix=".replay-", dir=output_file.parent) as temp:
        work = Path(temp).resolve()
        browser = browser_executable()
        encoder = select_hardware_encoder(fps)
        print(f"H.264 硬件编码：{encoder}，{fps} fps", flush=True)
        progress = RenderProgress(len(pages))
        voices = audio_segments(pages, work, settings, progress, job.get("speechCacheIdentities"))
        timeline = audio_timeline(pages,voices,fps,transition_seconds)
        cue_times = speech_cue_times(pages, voices, work)
        progress.report("video", 0)
        clips = []
        with web_canvas(work, MAP, browser) as canvas, (work / "track.pcm").open("wb") as track:
            if job.get("siteFilm"):
                canvas.load_globe({**job["siteFilm"], "daylightMaps":job.get("daylightMaps",{})},GLOBE_SIZE)
            previous = None
            for i, (page, voice, slot) in enumerate(zip(pages, voices, timeline, strict=True)):
                # The movie and concatenated PCM track use the same exact integer frame clock.
                append_audio(voice, track, slot, fps)
                frames, movie_frame = slot.frames, slot.first
                if page.journey:
                    camera = previous.camera if previous else canvas.camera(page.journey.origin)
                    shots = [(frames, 0, replace(page, camera=camera))]
                else:
                    shots = page_shots(page, previous, cue_times.get(i, ()), frames, fps, canvas,
                                       round(transition_seconds * fps))
                for part, (length, transition, state) in enumerate(shots):
                    path = video_clip(canvas, work, state, previous, job, steps, i, len(pages), length, fps,
                                      transition, encoder, part, slot.movement, movie_frame, slot.spin_offset)
                    movie_frame += length
                    clips.extend([f"file '{path.name}'", f"duration {length / fps:.9f}"])
                    previous = state
                progress.report("video", i + 1)
                label = "开场旁白" if page.kind == "opening" else f"第 {page.step} 步"
                print(f"片段 {i + 1}/{len(pages)}：{label}", flush=True)
        playlist = work / "scenes.ffconcat"
        playlist.write_text(
            "ffconcat version 1.0\n" + "\n".join(clips) + "\n", encoding="utf-8"
        )
        progress.report("mux", 0)
        movie = work / "movie.mp4"
        subprocess.run([sys.executable, str(Path(__file__).with_name("replay_media.py")),
                        "mux", str(playlist), str(work / "track.pcm"), str(HZ), str(movie)], check=True)
        os.replace(movie, output_file)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("summary", nargs="?", type=Path)
    cli.add_argument("movie", nargs="?", type=Path)
    cli.add_argument("--input", dest="input_file", type=Path)
    cli.add_argument("--output", dest="output_file", type=Path)
    cli.add_argument(
        "--fps", type=int, choices=(12, 15, 18, 20, 21, 25, 28, 30)
    )
    args = cli.parse_args()
    source = args.input_file or args.summary
    dest = args.output_file or args.movie
    if source is None or dest is None:
        cli.error("请指定输入 JSON 和输出 MP4 路径")
    if source.resolve() == dest.resolve():
        cli.error("输入和输出路径必须不同")
    render(source, dest, args.fps)


if __name__ == "__main__":
    main()
