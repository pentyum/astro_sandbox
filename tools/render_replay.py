"""Render an observer replay JSON as a narrated, hardware-encoded H.264/AAC movie."""

import argparse
import array
import json
import math
import os
import subprocess
import sys
import tempfile
import wave
from xml.etree import ElementTree
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

SIZE = (1280, 720)
MAP = (790, 546)
ORIGIN = (34, 100)
CENTER = (MAP[0] / 2, MAP[1] / 2)
HZ = 44100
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


def wrap(text, width, face):
    """Preserve all content, including manual breaks and long unbroken strings."""
    lines = []
    for paragraph in text.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
        if not paragraph:
            lines.append("")
        while paragraph:
            lo, hi = 1, min(180, len(paragraph))
            while lo < hi:
                m = (lo + hi + 1) // 2
                if face.getlength(paragraph[:m]) <= width:
                    lo = m
                else:
                    hi = m - 1
            cut = lo
            if (
                cut < len(paragraph)
                and paragraph[cut].isascii()
                and paragraph[cut - 1].isalnum()
            ):
                last_space = paragraph.rfind(" ", max(0, cut // 2), cut)
                if last_space >= 0:
                    cut = last_space + 1
            if (
                1 < cut < len(paragraph)
                and paragraph[cut] in "，。；：、！？）】》”：；,.!?;)]"
            ):
                cut -= 1
            lines.append(paragraph[:cut])
            paragraph = paragraph[cut:]
    return lines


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


def basis(az, alt):
    a, h = math.radians(az), math.radians(alt)
    sa, ca, sh, ch = math.sin(a), math.cos(a), math.sin(h), math.cos(h)
    return ((ch * sa, ch * ca, sh), (ca, -sa, 0), (-sh * sa, -sh * ca, ch))


def direction(az, alt):
    return basis(az, alt)[0]


@dataclass(slots=True)
class Star:
    az: float
    alt: float
    vec: tuple
    mag: float
    name: str
    number: str
    ref: str


@dataclass(slots=True)
class Sky:
    step: int
    az: float
    alt: float
    radius: float
    meta: dict
    stars: list
    indexed: dict
    ring: list
    cone: tuple


def read_sky(row, step):
    az = numeric(row.get("az"), 0) % 360
    alt = min(90, max(-90, numeric(row.get("alt"), 60)))
    radius = min(180, max(0, numeric(row.get("radius"), 30)))
    stars, indexed = [], {}
    for raw in row.pop("stars", []):
        a, h = numeric(raw.get("az")), numeric(raw.get("alt"))
        if a is None or h is None or not -90 <= h <= 90:
            continue
        s = Star(
            a % 360,
            h,
            direction(a, h),
            numeric(raw.get("mag"), 6),
            field(raw, "name"),
            field(raw, "number"),
            field(raw, "ref"),
        )
        stars.append(s)
        if s.ref:
            indexed[("ref", s.ref)] = s
        if s.number:
            indexed[("number", s.number)] = s
    c, e, u = basis(az, alt)
    rad = math.radians(radius)
    ring = []
    if 0 < radius < 179.999:
        for i in range(181):
            p = i * math.tau / 180
            ring.append(
                tuple(
                    math.cos(rad) * c[k]
                    + math.sin(rad) * (math.cos(p) * e[k] + math.sin(p) * u[k])
                    for k in range(3)
                )
            )
    return Sky(
        step,
        az,
        alt,
        radius,
        row,
        sorted(stars, key=lambda s: s.mag),
        indexed,
        ring,
        (c, math.cos(rad)),
    )


@dataclass(frozen=True, slots=True)
class Camera:
    az: float
    alt: float
    span: float  # angular radius of the viewport's inscribed circle, degrees

    def blend(self, other, f):
        da = (other.az - self.az + 180) % 360 - 180
        return Camera(
            (self.az + da * f) % 360,
            self.alt + (other.alt - self.alt) * f,
            math.exp(math.log(self.span) * (1 - f) + math.log(other.span) * f),
        )


def sky_camera(sky):
    if sky is None:
        return Camera(0, 90, 104)
    if sky.radius >= 90:
        return Camera(sky.az, 90, 105)
    return Camera(sky.az, sky.alt, min(110, max(3, sky.radius * 1.25)))


@dataclass(slots=True)
class Focus:
    step: int
    number: str
    name: str
    az: float | None
    alt: float | None
    time: object


@dataclass(slots=True)
class Page:
    step: int
    index: int
    kind: str
    heading: str
    lines: list
    speech: str
    sky: Sky | None
    camera: Camera
    focus: Focus | None
    page_no: int = 1
    pages: int = 1
    speaker: str = "observer"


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
    lines = wrap("欢迎收看长夜月原星观测台，" + introduction, 346, font(23))
    count = math.ceil(len(lines) / 8)
    pages = []
    for number in range(count):
        block = lines[8 * number : 8 * (number + 1)]
        pages.append(Page(0, 0, "opening", "观测者介绍", block, "".join(block), sky,
                          sky_camera(sky), None, number + 1, count, speaker="narrator"))
    return pages


def storyboard(job):
    entries = job.get("steps") or []
    if not entries:
        raise ValueError("没有可渲染的回放步骤")
    if not isinstance(entries, list):
        raise TypeError("steps 必须是数组")
    skies = {}
    result = []
    last_sky = None
    for index, row in enumerate(entries, 1):
        step = int(row.get("step", index))
        kind = field(row, "type")
        if kind == "observation":
            last_sky = read_sky(row, step)
            skies[step] = last_sky
        result.extend(step_pages(row, step, index, kind, last_sky, skies))
    return opening_pages(job, result[0].sky if result else None) + result, len(entries)


def step_pages(row, step, index, kind, last_sky, skies):
    pages = []
    title = TYPES.get(kind, "记录")

    def add_pages(heading, body, sky, camera, focus=None):
        lines = wrap(body, 346, font(23))
        for offset in range(0, len(lines), 8):
            block = lines[offset : offset + 8]
            # Recombining lines preserves English words and chemical/source identifiers.
            spoken = "".join(block).strip() or heading
            if offset == 0:
                spoken = heading + "。" + spoken
            if not pages:
                spoken = f"第{step}步，{title}。" + spoken
            pages.append(
                Page(step, index, kind, heading, block, spoken, sky, camera, focus)
            )

    fields = (("thought", "思路"), ("reason", "理由"), ("text", title + "内容"))
    for key, heading in fields:
        content = field(row, key)
        if content:
            add_pages(heading, content, last_sky, sky_camera(last_sky))
    if not pages and (kind == "observation" or not row.get("references")):
        if kind == "observation":
            content = (
                f"方位角 {fmt(last_sky.az)}°，高度角 {fmt(last_sky.alt)}°，"
                f"查询半径 {fmt(last_sky.radius)}°。"
            )
        else:
            content = "这一步没有文字记录。"
        add_pages(title, content, last_sky, sky_camera(last_sky))
    for raw in row.get("references") or []:
        source_step = int(raw.get("step") or (last_sky.step if last_sky else step))
        source = skies.get(source_step)
        number, ref = field(raw, "number"), field(raw, "ref")
        star = (
            (source.indexed.get(("ref", ref)) or source.indexed.get(("number", number)))
            if source
            else None
        )
        a = numeric(raw.get("az"), star.az if star else None)
        h = numeric(raw.get("alt"), star.alt if star else None)
        name = field(raw, "name") or (star.name if star else "") or ref or "未命名天体"
        number = number or (star.number if star else "")
        focus = Focus(
            source_step,
            number,
            name,
            a,
            h,
            raw.get("t", source.meta.get("t") if source else None),
        )
        description = (
            f"第 {source_step} 步"
            + (f"的 {number} 号天体" if number else "的天体")
            + f"\n{name}"
        )
        camera = sky_camera(source)
        if a is not None and h is not None:
            camera = Camera(a % 360, h, max(4, min(18, camera.span * 0.55)))
            description += f"\n方位角 {fmt(a, 2)}°\n高度角 {fmt(h, 2)}°"
        else:
            description += "\n该条引用缺少坐标。"
        add_pages("引用回看", description, source, camera, focus)
    for n, page in enumerate(pages, 1):
        page.page_no, page.pages = n, len(pages)
    return pages


class Projection:
    def __init__(self, camera):
        self.forward, self.right, self.up = basis(camera.az, camera.alt)
        self.scale = (min(MAP) / 2) / math.radians(camera.span)
        self.threshold = math.cos(
            min(math.pi - 0.0001, math.hypot(*CENTER) / self.scale + 0.09)
        )

    def point(self, vector):
        x, y, z = vector
        a, b, c = self.forward
        co = x * a + y * b + z * c
        if co < self.threshold:
            return None
        co = min(1, max(-1, co))
        ang = math.acos(co)
        if ang > math.pi - 1e-6:
            return None
        factor = self.scale * ang / math.sin(ang) if ang > 1e-6 else self.scale
        a, b, _ = self.right
        px = CENTER[0] + (x * a + y * b) * factor
        a, b, c = self.up
        py = CENTER[1] - (x * a + y * b + z * c) * factor
        if -24 <= px < MAP[0] + 24 and -24 <= py < MAP[1] + 24:
            return round(px), round(py)
        return None

    def curve(self, draw, vertices, color, width=1):
        coords = []
        for v in vertices:
            p = self.point(v)
            if p is None or (coords and math.dist(p, coords[-1]) > 120):
                if len(coords) >= 2:
                    draw.line(coords, fill=color, width=width)
                coords = []
            if p is not None:
                coords.append(p)
        if len(coords) >= 2:
            draw.line(coords, fill=color, width=width)


GRID = [(h == 0, [direction(a, h) for a in range(0, 361, 2)]) for h in range(0, 90, 15)]
GRID += [(False, [direction(a, h) for h in range(0, 91, 2)]) for a in range(0, 360, 30)]


@lru_cache(maxsize=1)
def background():
    im = Image.new("RGB", MAP, "#0b1b29")
    draw = ImageDraw.Draw(im)
    for y in range(MAP[1]):
        f = y / MAP[1]
        col = tuple(round(a + f * (b - a)) for a, b in zip((8, 17, 31), (17, 34, 45)))
        draw.line((0, y, MAP[0], y), fill=col)
    return im


def overlaps(box, occupied):
    l, t, r, b = box
    return any(l < x2 and r > x1 and t < y2 and b > y1 for x1, y1, x2, y2 in occupied)


def sky_image(sky, camera, focus, labels=True, opening=False):
    im = background().copy()
    draw = ImageDraw.Draw(im)
    proj = Projection(camera)
    for horizon, curve in GRID:
        proj.curve(
            draw, curve, "#577779" if horizon else "#1d3542", 2 if horizon else 1
        )
    if sky is None and focus is None:
        draw.text(CENTER, "长夜月 · 原星观测台" if opening else "尚无观测星表", font=font(23), fill=MUTED, anchor="mm")
        return im
    for a, text in ((0, "北"), (90, "东"), (180, "南"), (270, "西")):
        p = proj.point(direction(a, 0))
        if p and 15 < p[0] < MAP[0] - 20 and 30 < p[1] < MAP[1] - 45:
            draw.text((p[0], p[1] + 8), text, anchor="mt", fill=MUTED, font=font(14))
    candidates = []
    if sky:
        c, cutoff = sky.cone
        for s in sky.stars:
            if s.alt < 0:
                continue
            p = proj.point(s.vec)
            if p is None:
                continue
            x, y = p
            inside = sum(u * v for u, v in zip(s.vec, c)) >= cutoff - 1e-12
            radius = round(max(0.45, min(5.3, 0.65 + 0.38 * (5.5 - s.mag))))
            shade = round(min(247, max(96, 210 - 12 * s.mag)) * (1 if inside else 0.76))
            color = (shade, min(255, shade + 8), min(255, shade + 15))
            if radius:
                draw.ellipse(
                    (x - radius, y - radius, x + radius, y + radius), fill=color
                )
            else:
                draw.point(p, fill=color)
            if labels and s.name and len(candidates) < 65 and (inside or s.mag < 1.5):
                candidates.append((s, x, y))
        proj.curve(draw, sky.ring, "#4da290", 2)
        p = proj.point(sky.cone[0])
        if p and focus is None:
            x, y = p
            for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                draw.line(
                    (x + dx * 5, y + dy * 5, x + dx * 15, y + dy * 15),
                    fill=TEAL,
                    width=1,
                )
    focus_xy = (
        proj.point(direction(focus.az, focus.alt))
        if focus and focus.az is not None and focus.alt is not None
        else None
    )
    occupied = [(0, 0, MAP[0], 46), (0, MAP[1] - 48, MAP[0], MAP[1])]
    if focus_xy:
        x, y = focus_xy
        occupied.append((x - 24, y - 28, x + 195, y + 34))
    count = 0
    for s, x, y in candidates:
        caption = (f"#{s.number} " if s.number else "") + s.name
        caption = fitted(caption, font(15), 157)
        length = round(font(15).getlength(caption))
        for dx, dy in ((8, -20), (8, 8), (-length - 8, -20), (-length - 8, 8)):
            box = (x + dx - 2, y + dy - 2, x + dx + length + 3, y + dy + 18)
            if (
                box[0] < 7
                or box[2] > MAP[0] - 7
                or box[1] < 4
                or box[3] > MAP[1] - 4
                or overlaps(box, occupied)
            ):
                continue
            draw.text(
                (x + dx, y + dy),
                caption,
                font=font(15),
                fill="#bdd4d6",
                anchor="lt",
                stroke_width=1,
                stroke_fill="#0c1b28",
            )
            occupied.append(box)
            count += 1
            break
        if count >= 6:
            break
    if focus_xy:
        x, y = focus_xy
        draw.ellipse((x - 13, y - 13, x + 13, y + 13), outline=GOLD, width=2)
        for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            draw.line(
                (x + dx * 15, y + dy * 15, x + dx * 23, y + dy * 23), fill=GOLD, width=2
            )
        if labels:
            text = (f"#{focus.number} " if focus.number else "") + focus.name
            draw.text(
                (x + 26, y - 8),
                fitted(text, font(17, "bold"), 205),
                font=font(17, "bold"),
                fill=GOLD,
                anchor="lt",
                stroke_width=2,
                stroke_fill="#0c1b28",
            )
    return im


def overlay(page, job, steps, serial, total, sky_canvas):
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
        for label, key, y in (("Harness", "harness", 24), ("模型", "model", 51)):
            value = " ".join(field(job, key).splitlines()) or "未登记"
            draw.text((773, y + 1), label, font=font(15), fill=MUTED, anchor="lt")
            face = next(
                (
                    font(size)
                    for size in (18, 17, 16)
                    if font(size).getlength(value) <= 370
                ),
                font(15),
            )
            caption = fitted(value, face, 370)
            if caption != value:
                suffix = value[-10:]
                caption = fitted(value, face, 370 - face.getlength(suffix)) + suffix
            draw.text((857, y), caption, font=face, fill=INK, anchor="lt")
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
        f"引用位置  ·  第 {page.focus.step} 步"
        if page.focus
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
    if page.sky:
        time_value = (
            page.focus.time
            if page.focus and page.focus.time is not None
            else page.sky.meta.get("t")
        )
        top = f"观测时刻  {fmt(time_value, 2)} s"
        draw.text(
            (x0 + MAP[0] - 15, y0 + 23),
            top,
            font=font(14),
            fill=INK,
            anchor="rt",
            stroke_width=2,
            stroke_fill="#101e29",
        )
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
    opening = page.speaker == "narrator"
    sx, sy, sw, sh = 844, 100, 402, 546
    draw.rounded_rectangle(
        (sx, sy, sx + sw, sy + sh), radius=9, fill=CARD, outline="#29404a"
    )
    draw.text(
        (sx + 28, sy + 27),
        "开场" if opening else f"第 {page.step} 步",
        font=font(17, "bold"),
        fill=TEAL,
        anchor="lt",
    )
    draw.text(
        (sx + sw - 26, sy + 29),
        "旁白" if opening else TYPES.get(page.kind, "记录"),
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
        loc = f"站点纬度 {fmt(page.sky.meta.get('lat'), 2)}°   经度 {fmt(page.sky.meta.get('lon'), 2)}°"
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


def synthesis_speed(settings):
    # Both media CLI commands take speed; old replay manifests already stored it.
    factor = settings.get("durationFactor")
    value = factor if factor is not None else settings.get("speechSpeed", 1.0)
    if isinstance(value, bool) or not isinstance(value, (int, float)) or not 0.5 <= value <= 2:
        raise ValueError("配音倍率须在 0.5 至 2 倍之间")
    return 1.0 / factor if factor is not None else value


def audio_segments(pages, work, settings):
    batches = {}
    outputs = []
    narrator = settings.get("narrator") or settings
    for i, page in enumerate(pages):
        voice = narrator if page.speaker == "narrator" else settings
        provider = voice.get("provider", "melo")
        key = (provider, voice.get("preset", "melo:default"), voice.get("endpoint", ""))
        path = work / f"voice-{i:05}.wav"
        outputs.append(path)
        text = page.speech.replace("°", "度") if any(ch.isalnum() for ch in page.speech) else "本页记录为符号，请参阅画面。"
        batches.setdefault(key, []).append({"text": text, "output": str(path)})

    speed = str(synthesis_speed(settings))
    for i, ((provider, preset, endpoint), manifest) in enumerate(batches.items()):
        out = work / f"speech-{i}.json"
        out.write_text(json.dumps(manifest, ensure_ascii=False), encoding="utf-8")
        if provider == "melo":
            script = Path(__file__).with_name("narrate.py")
            args = ["--manifest", str(out), "--speed", speed]
        else:
            script = Path(__file__).with_name("replay_media.py")
            args = ["tts-manifest", provider, preset, endpoint, speed, str(out)]
        subprocess.run([sys.executable, str(script), *args], check=True)
    return outputs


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
    lead = round(0.18 * HZ)
    seconds = max(
        (len(samples) + lead) / HZ + 0.33, 2.2, sum(len(s) for s in page.lines) / 15
    )
    duration_samples = math.ceil(seconds * fps) * (HZ // fps)
    if duration_samples < lead + len(samples):
        raise ValueError("旁白时间轴对齐失败")
    destination.write(bytes(lead * 2))
    destination.write(data)
    destination.write(bytes((duration_samples - lead - len(samples)) * 2))
    return duration_samples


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


def video_clip(work, page, previous, job, steps, serial, total, frames, fps, transition_seconds, encoder):
    path = work / f"scene-{serial:05}.mp4"
    move = previous is not None and (
        previous.camera != page.camera
        or previous.sky is not page.sky
        or previous.focus != page.focus
    )
    shift = min(frames - 1, round(transition_seconds * fps)) if move else 0
    cmd = encoder.command(fps, frames, frames - shift - 1) + [str(path)]
    with tempfile.TemporaryFile() as errors:
        proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=errors)
        try:
            for k in range(shift + 1):
                f = k / shift if shift else 1
                smooth = f * f * (3 - 2 * f)
                camera = (
                    previous.camera.blend(page.camera, smooth) if shift else page.camera
                )
                cur = sky_image(
                    page.sky, camera, page.focus, labels=(not shift or k == shift), opening=page.speaker == "narrator"
                )
                if (
                    shift
                    and (previous.sky is not page.sky or previous.focus != page.focus)
                    and k < shift
                ):
                    old = sky_image(previous.sky, camera, previous.focus, labels=False, opening=previous.speaker == "narrator")
                    cur = Image.blend(old, cur, smooth)
                frame = overlay(page, job, steps, serial, total, cur)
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
    pages, steps = storyboard(job)
    if not pages:
        raise ValueError("没有可渲染的回放内容")
    output_file.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".replay-", dir=output_file.parent) as temp:
        work = Path(temp).resolve()
        encoder = select_hardware_encoder(fps)
        print(f"H.264 硬件编码：{encoder}，{fps} fps", flush=True)
        voices = audio_segments(pages, work, settings)
        clips = []
        with (work / "track.pcm").open("wb") as track:
            previous = None
            for i, (page, voice) in enumerate(zip(pages, voices)):
                # The movie and concatenated PCM track use the same exact integer frame clock.
                size = append_audio(voice, track, page, fps)
                frames = size // (HZ // fps)
                path = video_clip(
                    work, page, previous, job, steps, i, len(pages), frames, fps, transition_seconds, encoder
                )
                clips.append("file '" + path.name + "'")
                previous = page
                label = "开场旁白" if page.speaker == "narrator" else f"第 {page.step} 步"
                print(f"片段 {i + 1}/{len(pages)}：{label}", flush=True)
        playlist = work / "scenes.ffconcat"
        playlist.write_text(
            "ffconcat version 1.0\n" + "\n".join(clips) + "\n", encoding="utf-8"
        )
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
