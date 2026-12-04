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
from dataclasses import dataclass, replace
from functools import lru_cache
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw, ImageFont, ImageOps
from replay_canvas import Camera, browser_executable, web_canvas
from replay_layout import paginate
from replay_speech import HZ, audio_segments, spoken_text
from replay_media import run as media_run

MENTION = re.compile((Path(__file__).resolve().parents[1] / "src/main/resources/citation-pattern.txt").read_text().strip(), re.ASCII)
LEAD_SAMPLES = round(0.18 * HZ)

SIZE = (1280, 720)
MAP = (790, 546)
ORIGIN = (34, 100)
CENTER = (MAP[0] / 2, MAP[1] / 2)
BG = "#08131c"
CARD = "#10202b"
INK = "#edf4f4"
MUTED = "#a5b9c0"
TEAL = "#6ce1c7"
GOLD = "#f6c47a"
TYPES = {
    "observation": "观测",
    "note": "笔记",
    "conclusion": "结论",
    "final": "最终结论",
    "game_end": "对局结束",
}


@lru_cache(maxsize=2)
def video_font_face(weight):
    style = "Bold" if weight == "bold" else "Regular"
    pattern = f"HarmonyOS Sans SC,Noto Sans CJK SC,sans-serif:lang=zh-cn:style={style}"
    try:
        match = subprocess.check_output(["fc-match", "-f", "%{file}\n%{index}", pattern], text=True)
    except (FileNotFoundError, subprocess.CalledProcessError):
        # Face 2 is Simplified Chinese in the Debian Noto CJK collections.
        return f"/usr/share/fonts/opentype/noto/NotoSansCJK-{style}.ttc", 2
    path, index = match.splitlines()
    return path, int(index)


@lru_cache(maxsize=64)
def font(size, weight="regular"):
    path, index = video_font_face(weight)
    return ImageFont.truetype(path, size, index=index)


def fitted(value, face, width):
    text = str(value)
    if face.getlength(text) <= width:
        return text
    lo, hi = 0, len(text)
    while lo < hi:
        m = (lo + hi + 1) // 2
        if face.getlength(text[:m] + "…") <= width:
            lo = m
        else:
            hi = m - 1
    return text[:lo] + "…"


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
    stars: list
    indexed: dict


def read_sky(row, step):
    az = numeric(row.get("az"), 0) % 360
    alt = min(90, max(-90, numeric(row.get("alt"), 60)))
    radius = min(180, max(0, numeric(row.get("radius"), 30)))
    stars, indexed = [], {}
    for star in row.pop("stars", []):
        a, h = numeric(star.get("az")), numeric(star.get("alt"))
        if a is None or h is None or not -90 <= h <= 90:
            continue
        star["az"], star["alt"] = a, h
        stars.append(star)
        for key in ("ref", "number"):
            if value := field(star, key):
                indexed[(key, value)] = star
    return Sky(step, az, alt, radius, row, stars, indexed)


def station_sky(frame, key):
    sources = frame.pop("sources")
    # Start with a wide horizon view. Face the host star when it is above the horizon.
    primary = next((s for s in sources if s[0] == "body:primary" and s[2] >= 0), None)
    az, alt = (primary[1], min(primary[2], 65)) if primary else (0, 30)
    return Sky(key, az, alt, 180, {**frame["site"], "t": frame["t"], "stationView": True}, sources, {})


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
        # Transport the camera with the route (also across a pole), returning it gently
        # to the geographic heading by arrival rather than flipping north in one frame.
        _, _, end_bearing = self.position(self.end_phase)
        self.end_yaw = math.remainder(end_bearing-self.bearing,360)

    def position(self, phase):
        c, s = math.cos(phase), math.sin(phase)
        x, y, z = (a*c + b*s for a,b in zip(self.up,self.along))
        dx, dy, dz = (b*c - a*s for a,b in zip(self.up,self.along))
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
    unmetered: int = 0


def rule_narration(rule):
    if not rule:
        return "本局规则未记录。"
    sentences = []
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
        ("allowDaylightObservation", "允许白天观测。", "只有所有母恒星都已落下或亮面被完全遮住时，才允许观测。"),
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
    sections = [("观测者介绍", "欢迎收看长夜月原星观测台，" + introduction),
                ("本局规则", rule_narration(job.get("stationRule")))]
    pages = []
    for heading, text in sections:
        for block in paginate(text, font(23)):
            pages.append(Page(0, 0, "opening", heading, block.lines, block.text, sky, speaker="narrator"))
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
    exposure_ms = unmetered = 0
    for index, row in enumerate(entries, 1):
        step = int(row.get("step", index))
        kind = field(row, "type")
        before_sky = last_sky
        before_exposure = exposure_ms, unmetered
        previous_step = last_sky.step if last_sky and last_sky.step > 0 else None
        journey = None
        movement = None
        if kind == "observation":
            if row.get("exposureSeconds") is None:
                unmetered += 1
            else:
                # Accepted exposures are stored in seconds to millisecond precision.
                exposure_ms += int(Decimal(str(row["exposureSeconds"])) * 1000)
            movement = movement_narration(previous_site, row)
            if movement and row.get("journey"):
                journey = StationJourney(row.pop("journey"), keys)
            previous_site = station_site(row)
            last_sky = read_sky(row, step)
            skies[step] = last_sky
        pages = step_pages(row, step, index, kind, last_sky, skies, previous_step, movement)
        for page in pages:
            if page.speaker == "narrator":
                page.journey = journey
                page.sky = journey.destination if journey else before_sky
                page.exposure_ms, page.unmetered = before_exposure
            else:
                page.exposure_ms, page.unmetered = exposure_ms, unmetered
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


def movement_narration(previous, row):
    move = row.get("move") or {}
    bearing, distance = numeric(move.get("bearingDeg")), numeric(move.get("distanceKm"))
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
        return f"观测者将观测站向{direction}方向移动了{spoken_number(distance)}千米。"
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
            targets[(source_step, number)] = (sky, focus)
    return targets


def step_pages(row, step, index, kind, last_sky, skies, previous_step=None, movement=None):
    pages = []
    title = TYPES.get(kind, "记录")
    targets = cited_targets(row, last_sky, skies)

    def add_pages(heading, body):
        body = body.replace("\r\n", "\n").replace("\r", "\n")
        mentions = []
        for match in MENTION.finditer(body):
            group = next(i for i in (2, 3, 4) if match[i] is not None)
            source_step = int(match[1]) if match[1] else previous_step
            target = targets.get((source_step, str(int(match[group]))))
            if target:
                mentions.append((match.start(group), target))
        cursor = 0
        for number, block in enumerate(paginate(body, font(23))):
            text = block.text.strip()
            start = body.index(text, cursor)
            cursor = start + len(text)
            prefix = heading + "。" if number == 0 else ""
            if not pages:
                prefix = f"第{step}步，{title}。" + prefix
            cues = tuple(Cue(len(prefix) + pos - start, *target) for pos, target in mentions if start <= pos < cursor)
            pages.append(Page(step, index, kind, heading, block.lines, prefix + text, last_sky, cues=cues))

    for key, heading in (("thought", "思路"), ("reason", "理由"), ("text", title + "内容")):
        if content := field(row, key):
            add_pages(heading, content)
    if not pages:
        content = (f"方位角 {fmt(last_sky.az)}°，高度角 {fmt(last_sky.alt)}°，查询半径 {fmt(last_sky.radius)}°。"
                   if kind == "observation" else "这一步没有文字记录。")
        add_pages(title, content)
    if movement:
        pages[:0] = [Page(step, index, kind, "观测站移动", block.lines, block.text, last_sky, speaker="narrator")
                     for block in paginate(movement, font(23))]
    for n, page in enumerate(pages, 1):
        page.page_no, page.pages = n, len(pages)
    return pages


def sky_image(canvas, sky, camera, focus, opening=False, previous=None, amount=1.0):
    im = canvas.image(sky, camera, previous.sky if previous else None, amount)
    if amount == 0 and previous:
        sky, opening = previous.sky, previous.kind == "opening"
    if not sky:
        ImageDraw.Draw(im).text(CENTER, "长夜月 · 原星观测台" if opening else "尚无观测星表",
                                font=font(23), fill=MUTED, anchor="mm")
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
        draw.ellipse((x - 13, y - 13, x + 13, y + 13), outline=GOLD, width=2)
        for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            draw.line(
                (x + dx * 15, y + dy * 15, x + dx * 23, y + dy * 23), fill=GOLD, width=2
            )
        if amount == 1:
            text = (f"#{focus.number} " if focus.number else "") + focus.name
            face = font(17, "bold")
            text = fitted(text, face, 205)
            label_x = x + 26 if x + 26 + face.getlength(text) <= MAP[0] - 6 else x - 26 - face.getlength(text)
            draw.text(
                (label_x, y - 8),
                text,
                font=font(17, "bold"),
                fill=GOLD,
                anchor="lt",
                stroke_width=2,
                stroke_fill="#0c1b28",
            )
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


def exposure_caption(page):
    if page.unmetered and not page.exposure_ms:
        return f"累计曝光  未记录（{page.unmetered} 次观测）"
    known = "累计曝光  " + observation_time(page.exposure_ms / 1000)
    return known + (f"（另有 {page.unmetered} 次未计时）" if page.unmetered else "")


ICON_DIR = Path(__file__).resolve().parents[1] / "src/main/resources/static/vendor/model-icons"


@lru_cache(maxsize=64)
def model_icon(family, model):
    key = "zai" if family == "glm" else family
    if not key:
        # Older standalone manifests only contain the reported model name.
        name = model.lower()
        key = next((k for k in ("openai", "claude", "qwen", "gemini", "gemma", "deepseek", "doubao", "kimi",
                                "meta", "mimo", "stepfun", "minimax", "hunyuan", "mistral", "grok") if k in name), "")
        if not key and ("gpt" in name or "codex" in name):
            key = "openai"
        if not key and "glm" in name:
            key = "zai"
    badge = Image.new("RGBA", (48, 48))
    draw = ImageDraw.Draw(badge)
    draw.rounded_rectangle((0, 0, 47, 47), radius=9, fill="#172530")
    if key.isascii() and key.isalpha() and (ICON_DIR / (key + ".png")).is_file():
        with Image.open(ICON_DIR / (key + ".png")) as image:
            logo = image.convert("RGBA").resize((38, 38), Image.Resampling.LANCZOS)
        badge.alpha_composite(logo, (5, 5))
    else:
        initials = "".join(c for c in model.split("/")[-1] if c.isalnum())[:2].upper() or "?"
        draw.text((24, 23), initials, font=font(19, "bold"), fill=INK, anchor="mm")
    return badge


PANEL = (844, 100, 402, 546)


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
    clip = Image.new("L",layer.size)
    ImageDraw.Draw(clip).rounded_rectangle((1,1,width-1,height-1),radius=9,fill=round(255*.30))
    layer.putalpha(ImageChops.multiply(clip, layer.getchannel("A")))
    return layer


def overlay(page, job, steps, serial, total, sky_canvas, site=None):
    sx, sy, sw, sh = PANEL
    im = Image.new("RGB", SIZE, BG)
    draw = ImageDraw.Draw(im)
    title = field(job, "worldTitle") or "天文观测回放"
    draw.rectangle((34, 25, 40, 73), fill=TEAL)
    names = [field(job, "agentName"), field(job, "stationName")]
    has_identity = bool(field(job, "harness") or field(job, "model"))
    versions = []
    for label, key in (("当前版本", "renderVersion"), ("对局版本", "gameVersion")):
        value = field(job, key) or "未记录"
        versions.append(label + " " + ("v" if value[0].isdigit() else "") + value)
    eyebrow = "   ·   ".join(["长夜月 · 原星观测台", *versions])
    draw.text(
        (54, 13), fitted(eyebrow, font(16), 690), font=font(16), fill=TEAL, anchor="lt"
    )
    draw.text(
        (53, 35),
        fitted(title, font(25, "bold"), 690),
        font=font(25, "bold"),
        fill=INK,
        anchor="lt",
    )
    subtitle = "天球观测回放"
    if has_identity:
        subtitle = "   /   ".join([subtitle, *(v for v in names if v)])
    draw.text((54, 65), fitted(subtitle, font(14), 690), font=font(14), fill=MUTED, anchor="lt")
    if has_identity:
        badge = model_icon(field(job, "modelFamily"), field(job, "model"))
        im.paste(badge, (sx, 22), badge)
        label_x, value_x = sx + 58, sx + 128
        value_width = sx + sw - value_x
        for label, key, y in (("Harness", "harness", 24), ("模型", "model", 51)):
            value = " ".join(field(job, key).splitlines()) or "未登记"
            draw.text((label_x, y + 1), label, font=font(15), fill=MUTED, anchor="lt")
            face = next(
                (
                    font(size)
                    for size in (18, 17, 16)
                    if font(size).getlength(value) <= value_width
                ),
                font(15),
            )
            caption = fitted(value, face, value_width)
            if caption != value:
                suffix = value[-10:]
                caption = fitted(value, face, value_width - face.getlength(suffix)) + suffix
            draw.text((value_x, y), caption, font=face, fill=INK, anchor="lt")
    else:
        who = "  /  ".join(v for v in names if v)
        draw.text(
            (1246, 53),
            fitted(who, font(19), 430),
            font=font(19),
            fill=MUTED,
            anchor="rm",
        )
    draw.line((34, 83, 1246, 83), fill="#29404a")
    im.paste(sky_canvas, ORIGIN)
    x0, y0 = ORIGIN
    draw.rectangle((x0, y0, x0 + MAP[0] - 1, y0 + MAP[1] - 1), outline="#2b4351")
    left_label = (
        f"第 {page.sky.step} 步天球  ·  引用第 {page.focus.step} 步 #{page.focus.number}"
        if page.focus
        else "观测站移动" if page.journey
        else "起始站点星空" if page.sky and page.sky.step == 0
        else f"天球  ·  第 {page.sky.step} 步观测"
        if page.sky
        else "天球"
    )
    tag_w = font(16, "bold").getlength(left_label) + 26
    draw.rounded_rectangle(
        (x0 + 14, y0 + 13, x0 + 14 + tag_w, y0 + 44), radius=4, fill="#12242f"
    )
    draw.text(
        (x0 + 27, y0 + 21),
        left_label,
        font=font(16, "bold"),
        fill=GOLD if page.focus else TEAL,
        anchor="lt",
    )
    timing = []
    if page.sky:
        timing.append(("模拟时刻  " if page.sky.meta.get("stationView") else "观测时刻  ") + observation_time(page.sky.meta.get("t")))
    timing.append(exposure_caption(page))
    for line, caption in enumerate(timing):
        draw.text((x0 + MAP[0] - 15, y0 + 20 + line * 23), caption, font=font(14), fill=INK,
                  anchor="rt", stroke_width=2, stroke_fill="#101e29")
    if page.sky and not page.sky.meta.get("stationView"):
        coord = f"方位角 {fmt(page.sky.az, 2)}°    高度角 {fmt(page.sky.alt, 2)}°    查询半径 {fmt(page.sky.radius, 2)}°"
        draw.rectangle(
            (x0 + 1, y0 + MAP[1] - 36, x0 + MAP[0] - 2, y0 + MAP[1] - 2), fill="#10232e"
        )
        draw.text(
            (x0 + 14, y0 + MAP[1] - 25),
            coord,
            font=font(15),
            fill="#c2e0dc",
            anchor="lt",
        )
    opening = page.kind == "opening"
    draw.rounded_rectangle(
        (sx, sy, sx + sw, sy + sh), radius=9, fill=CARD, outline="#29404a"
    )
    portrait = job.get("portraitLayer")
    if page.speaker == "observer" and portrait is not None:
        im.paste(portrait, (sx,sy), portrait)
    draw.text(
        (sx + 28, sy + 27),
        "开场" if opening else f"第 {page.step} 步",
        font=font(17, "bold"),
        fill=TEAL,
        anchor="lt",
    )
    draw.text(
        (sx + sw - 26, sy + 29),
        "旁白" if page.speaker == "narrator" else TYPES.get(page.kind, "记录"),
        font=font(17),
        fill=MUTED,
        anchor="rt",
    )
    draw.text(
        (sx + 28, sy + 75), page.heading, font=font(31, "bold"), fill=INK, anchor="lt"
    )
    draw.line((sx + 28, sy + 133, sx + sw - 28, sy + 133), fill="#34505b", width=1)
    for i, line in enumerate(page.lines):
        if line:
            draw.text(
                (sx + 28, sy + 157 + 36 * i), line, font=font(23), fill=INK, anchor="lt"
            )
    if page.sky:
        lat, lon = site if site is not None else (page.sky.meta.get("lat"),page.sky.meta.get("lon"))
        loc = f"站点纬度 {fmt(lat, 2)}°   经度 {fmt(lon, 2)}°"
        draw.text((sx + 28, sy + sh - 69), loc, font=font(15), fill=MUTED, anchor="lt")
    draw.text(
        (sx + 28, sy + sh - 35),
        f"{page.page_no} / {page.pages} 页",
        font=font(14),
        fill=MUTED,
        anchor="lt",
    )
    draw.text(
        (34, 672),
        f"回放共 {steps} 步" if opening else f"回放进度   {page.index} / {steps} 步",
        font=font(16),
        fill=MUTED,
        anchor="lt",
    )
    draw.rounded_rectangle((235, 680, 1246, 684), radius=2, fill="#233b44")
    end = 235 + max(2, round(1011 * (serial + 1) / total))
    draw.rounded_rectangle((235, 680, end, 684), radius=2, fill=TEAL)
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


def append_audio(voice, destination, page, fps):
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
    lead = LEAD_SAMPLES
    seconds = max(
        (len(samples) + lead) / HZ + 0.33, 2.2, sum(len(s) for s in page.lines) / 15
    )
    duration_samples = math.ceil(seconds * fps) * (HZ // fps)
    if duration_samples < lead + len(samples):
        raise ValueError("旁白时间轴对齐失败")
    destination.write(bytes(lead * 2))
    destination.write(data)
    destination.write(bytes((duration_samples - lead - len(samples)) * 2))
    return duration_samples, len(samples)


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
               part=0, speech_samples=None):
    path = work / f"scene-{serial:05}-{part:03}.mp4"
    shift = min(transition_frames, frames - 1) if different_view(previous, page) else 0
    if page.journey:
        start = math.ceil(LEAD_SAMPLES * fps / HZ)
        shift = min(frames-1, math.ceil((LEAD_SAMPLES + speech_samples) * fps / HZ))
    cmd = encoder.command(fps, frames, frames - shift - 1) + [str(path)]
    with tempfile.TemporaryFile() as errors:
        proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=errors)
        try:
            for k in range(shift + 1):
                if page.journey:
                    progress = max(0,(k-start)/max(1,shift-start))
                    u = progress*progress*(3-2*progress)
                    left,right,mix,site,camera = page.journey.view(u,page.camera)
                    if k < start and previous:
                        cur = canvas.image(left,camera,previous.sky,k/start)
                    else:
                        cur = canvas.station_image(left,right,camera,mix,site)
                    frame = overlay(page,job,steps,serial,total,cur,site)
                    proc.stdin.write(frame.tobytes())
                    continue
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
    job = json.loads(input_file.read_text(encoding="utf-8-sig"))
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
    pages, steps = storyboard(job)
    if not pages:
        raise ValueError("没有可渲染的回放内容")
    output_file.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".replay-", dir=output_file.parent) as temp:
        work = Path(temp).resolve()
        browser = browser_executable()
        encoder = select_hardware_encoder(fps)
        print(f"H.264 硬件编码：{encoder}，{fps} fps", flush=True)
        progress = RenderProgress(len(pages))
        voices = audio_segments(pages, work, settings, progress, job.get("speechCacheIdentities"))
        cue_times = speech_cue_times(pages, voices, work)
        progress.report("video", 0)
        clips = []
        with web_canvas(work, MAP, browser) as canvas, (work / "track.pcm").open("wb") as track:
            previous = None
            for i, (page, voice) in enumerate(zip(pages, voices)):
                # The movie and concatenated PCM track use the same exact integer frame clock.
                size, speech_samples = append_audio(voice, track, page, fps)
                frames = size // (HZ // fps)
                if page.journey:
                    camera = previous.camera if previous else canvas.camera(page.journey.origin)
                    shots = [(frames, 0, replace(page, camera=camera))]
                else:
                    shots = page_shots(page, previous, cue_times.get(i, ()), frames, fps, canvas,
                                       round(transition_seconds * fps))
                for part, (length, transition, state) in enumerate(shots):
                    path = video_clip(canvas, work, state, previous, job, steps, i, len(pages), length, fps,
                                      transition, encoder, part, speech_samples)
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
