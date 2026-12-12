"""Turn journal steps into narrated pages, movement, and citation cues."""

import math
import re
from bisect import bisect_right
from dataclasses import dataclass, replace
from decimal import Decimal
from icu import Locale, RuleBasedNumberFormat, URBNFRuleSetTag
from itertools import count
from pathlib import Path
from replay_canvas import Camera
from replay_layout import paginate
from replay_manifest import FrameRef, frame_values
from replay_style import font


MENTION = re.compile((Path(__file__).resolve().parents[1] / "src/main/resources/citation-pattern.txt").read_text().strip(), re.ASCII)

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
    def field_extent(self):
        if self.meta.get("fieldWidthDeg") is not None:
            return "方形边长", self.meta["fieldWidthDeg"]
        return "查询半径", self.radius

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
    image_row: dict | None = None

    @property
    def uses_sky(self):
        return self.image_row is None and self.telescope_index is None and not self.seeing_map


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
        sources = "仅限真实天体" if scope["realOnly"] or scope["area"] == "solar" else "可以包含随机生成的" + kind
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
    portable = {"name": "便携望远镜", "apertureMm": management["surveyApertureMm"],
                "price": 0, "perSecond": management["surveyPerSecond"],
                "surveyMaxSeconds": management["surveyMaxSeconds"], "surveyNoiseFactor": management["surveyNoiseFactor"]}
    if (width := management.get("surveyFieldWidthDeg")) is not None:
        portable["fieldWidthDeg"] = width
    else:
        portable["fieldRadiusDeg"] = 180
    return [portable, *installed]


def telescope_introduction(scopes, index):
    scope = scopes[index]
    name = " ".join(scope["name"].split())
    aperture = telescope_number(scope["apertureMm"])
    width = scope.get("fieldWidthDeg")
    extent = (f"方形视场边长{telescope_number(width)}度" if width is not None
              else f"视场半径{telescope_number(scope['fieldRadiusDeg'])}度")
    price = telescope_number(scope["price"])
    rate = telescope_number(scope["perSecond"])
    if "surveyMaxSeconds" in scope:
        limit = telescope_number(scope["surveyMaxSeconds"])
        noise = telescope_number(scope["surveyNoiseFactor"])
        return (f"开局自带一台{aperture}毫米口径的便携望远镜，用于勘测候选台址。仅用G波段，"
                f"{extent}。单次最多曝光{limit}秒，每秒花费{rate}经费，勘测误差倍率为{noise}。")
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
    description = (f"{lead}口径{aperture}毫米，{extent}。"
                   f"购置需要{price}经费，曝光每秒花费{rate}。")
    others = [other for i, other in enumerate(scopes) if i != index and "surveyMaxSeconds" not in other]
    def span(item):
        return item["fieldWidthDeg"] if "fieldWidthDeg" in item else 2*item["fieldRadiusDeg"]
    if others and all(span(scope) > span(other) for other in others):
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


def image_introduction(rule, sky, example):
    lines = ["图像模式下，每次只提供一张单波段图像。", "观测者需自行找星和测光。", "星点会扩散，亮星可能过曝。"]
    if rule.get("photometricNoise") and (rule.get("fluxNoisePercent") or 0) > 0:
        lines.append("光子噪声和读出噪声可能淹没暗星。")
    lines.extend(["反照率和相位影响行星和卫星的亮度，", "扁率和视角影响它们的轮廓。"])
    speech = "".join(lines)
    if example:
        speech += "回放采用对数灰度，通量越高，画面越亮。"
    else:
        lines = paginate(speech, font(23))[0].lines
    return Page(0, 0, "opening", "图像观测原理", lines, speech, sky, speaker="narrator", image_row=example)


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
    rule = job.get("stationRule") or {}
    sections = [("观测者介绍", "欢迎收看长夜月原星观测台，" + introduction),
                ("本局规则", rule_narration(rule))]
    pages = []
    for heading, text in sections:
        for block in paginate(text, font(23)):
            pages.append(Page(0, 0, "opening", heading, block.lines, block.text, sky, speaker="narrator"))
    if rule.get("observationMode") == "image":
        example = next((row for row in job.get("steps", ()) if row.get("image") is not None), None)
        pages.append(image_introduction(rule, sky, example))
    management = rule.get("management") or {}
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
        content = (f"方位角 {fmt(last_sky.az)}°，高度角 {fmt(last_sky.alt)}°，{last_sky.field_extent[0]} {fmt(last_sky.field_extent[1])}°。"
                   if kind == "observation" else "这一步没有文字记录。")
        add_pages(title, content)
    if dispatch:
        pages[:0] = [Page(step, index, kind, "台址调度", block.lines, block.text, last_sky, speaker="narrator")
                     for block in paginate(dispatch, font(23))]
    if movement:
        pages[:0] = [Page(step, index, kind, "观测站移动", block.lines, block.text, last_sky, speaker="narrator")
                     for block in paginate(movement, font(23))]
    if kind == "observation" and row.get("image") is not None:
        speech = f"{row['band']} 波段，曝光{telescope_number(row['exposureSeconds'])}秒。"
        pages.append(Page(step, index, "image", "观测图像", [], speech, last_sky, speaker="narrator", image_row=row))
    for n, page in enumerate(pages, 1):
        page.page_no, page.pages = n, len(pages)
    return pages
