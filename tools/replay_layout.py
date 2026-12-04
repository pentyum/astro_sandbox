"""Paginate replay text in the rendered font, using Chinese sentence and word boundaries."""
from bisect import bisect_right
from dataclasses import dataclass
import re

from icu import BreakIterator, Locale


@dataclass
class TextPage:
    text: str
    lines: list[str]


# Keep designations and numeric expressions together even when ICU permits a break at a hyphen.
TOKEN = re.compile(r"[A-Za-z0-9_]+(?:[-.#/+:−][A-Za-z0-9_]+|,(?=[0-9])[0-9]+)*")
CLAUSE = re.compile(r"[；;，,、：:—]+[”’」』）)》】]*[^\S\n]*")


def paginate(text, face, width=346, max_lines=8):
    if max_lines < 1 or width <= 0:
        raise ValueError("分页尺寸必须大于零")
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    # ICU indexes UTF-16 code units; Pillow and Python slices index Unicode code points.
    offsets = {0: 0}
    units = 0
    for i, char in enumerate(text, 1):
        units += 2 if ord(char) > 0xffff else 1
        offsets[units] = i
    locale = Locale("zh_CN")

    def breaks(iterator):
        iterator.setText(text)
        return [offsets[end] for end in iterator]

    glyphs = breaks(BreakIterator.createCharacterInstance(locale))
    legal = set(breaks(BreakIterator.createLineInstance(locale)))
    for token in TOKEN.finditer(text):
        legal.difference_update(range(token.start() + 1, token.end()))
    words = sorted(legal.intersection(breaks(BreakIterator.createWordInstance(locale))))
    clauses = sorted(legal.intersection(m.end() for m in CLAUSE.finditer(text)))
    sentences = sorted(legal.intersection(breaks(BreakIterator.createSentenceInstance(locale))))
    line_breaks = sorted(legal)

    def last_break(start, limit, choices):
        for positions in choices:
            i = bisect_right(positions, limit)
            if i and positions[i - 1] > start:
                return positions[i - 1]
        return limit

    def line_end(start, eol):
        if start == eol:
            return eol
        first = bisect_right(glyphs, start)
        stop = bisect_right(glyphs, eol)
        # Bound font measurement to roughly one line, including for very long unbroken input.
        hi = min(first + 32, stop)
        while hi < stop and face.getlength(text[start:glyphs[hi - 1]]) <= width:
            hi = min(first + 2 * (hi - first), stop)
        fit = bisect_right(glyphs, width, first, hi, key=lambda end: face.getlength(text[start:end]))
        limit = glyphs[max(first, fit - 1)]
        return eol if limit == eol else last_break(start, limit, (words, line_breaks))

    pages = []
    start = 0
    while start < len(text):
        rows = []
        pos = start
        while pos < len(text) and len(rows) < max_lines:
            newline = text.find("\n", pos)
            end = line_end(pos, len(text) if newline < 0 else newline)
            rows.append((pos, end))
            pos = end + 1 if end == newline else end
        cut = pos if pos == len(text) else last_break(start, pos, (sentences, clauses, words, line_breaks))
        body = text[start:cut]
        if body.strip():
            lines = [text[a:min(b, cut)] for a, b in rows if a < cut]
            pages.append(TextPage(body, lines))
        start = cut
    return pages
