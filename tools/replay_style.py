"""Palette and shared text metrics for the 720p archive film."""
from functools import lru_cache
from pathlib import Path
import re
import subprocess

from PIL import Image, ImageDraw, ImageFont

PAPER = "#181A1B"
PANEL = "#242728"
RULE = "#45494A"
WHITE = "#F1F2EE"
MUTED = "#B2B7B6"
SIGNAL = "#F2F739"
BLACK = "#171918"

SAIRA = Path(__file__).with_name("fonts") / "Saira.ttf"
# Saira supplies Latin text, numerals and their punctuation. Keep CJK punctuation
# full-width and let the Chinese face shape the surrounding non-Latin scripts.
RUNS = re.compile(r"[ -~\u00a0-\u024f\u0300-\u036f]+|[^ -~\u00a0-\u024f\u0300-\u036f]+")
LATIN = re.compile(r"[ -~\u00a0-\u024f\u0300-\u036f]")


@lru_cache(maxsize=2)
def chinese_face(bold):
    style = "Bold" if bold else "Regular"
    pattern = f"HarmonyOS Sans SC,Noto Sans CJK SC,sans-serif:lang=zh-cn:style={style}"
    try:
        result = subprocess.check_output(["fc-match", "-f", "%{file}\n%{index}", pattern], text=True)
    except (FileNotFoundError, subprocess.CalledProcessError):
        return f"/usr/share/fonts/opentype/noto/NotoSansCJK-{style}.ttc", 2
    path, index = result.splitlines()
    return path, int(index)


class FilmFont:
    def __init__(self, size, weight):
        bold = weight != "regular"
        path, index = chinese_face(bold)
        self.chinese = ImageFont.truetype(path, size, index=index)
        self.latin = ImageFont.truetype(str(SAIRA), size)
        self.latin.set_variation_by_axes([700 if bold else 450, 125 if weight == "label" else 112])
        self.tracking = size * .12 if weight == "label" else 0

    def runs(self, text):
        for match in RUNS.finditer(text):
            run = match[0]
            if LATIN.match(run):
                if self.tracking:
                    for char in run:
                        yield self.latin, char
                else:
                    yield self.latin, run
            else:
                yield self.chinese, run

    @lru_cache(maxsize=8192)
    def getlength(self, text):
        # The same advances drive line breaks, field truncation and actual glyph positions.
        return max(0, sum(face.getlength(run, features=["tnum"]) + self.tracking for face, run in self.runs(text)) - self.tracking)

    @lru_cache(maxsize=1536)
    def mask(self, text):
        x, spans = 0, []
        for face, run in self.runs(text):
            spans.append((round(x), face, run))
            x += face.getlength(run, features=["tnum"]) + self.tracking
        boxes = [(x+l,t,x+r,b) for x, face, run in spans for l,t,r,b in [face.getbbox(run, anchor="ls", features=["tnum"])]]
        left, top = min(b[0] for b in boxes), min(b[1] for b in boxes)
        width, height = max(b[2] for b in boxes)-left, max(b[3] for b in boxes)-top
        mask = Image.new("L", (max(1, width), max(1, height)))
        draw = ImageDraw.Draw(mask)
        for x, face, run in spans:
            draw.text((x-left, -top), run, font=face, fill=255, anchor="ls", features=["tnum"])
        return mask, left, top


@lru_cache(maxsize=64)
def font(size, weight="regular"):
    return FilmFont(size, weight)


def fitted(value, face, width):
    if face.getlength(value) <= width:
        return value
    lo, hi = 0, len(value)
    while lo < hi:
        mid = (lo+hi+1)//2
        if face.getlength(value[:mid] + "…") <= width:
            lo = mid
        else:
            hi = mid-1
    return value[:lo] + "…"


def write(draw, x, baseline, text, size, color=WHITE, weight="regular", *, width=None, align="left"):
    face = font(size, weight)
    text = str(text)
    if width is not None:
        text = fitted(text, face, width)
    if not text:
        return
    if align != "left":
        x -= face.getlength(text) / (2 if align == "center" else 1)
    mask, left, top = face.mask(text)
    draw.bitmap((round(x+left), baseline+top), mask, fill=color)


SIZE = (1280, 720)
