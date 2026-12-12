"""Read replay metadata sequentially and keep at most three decoded star frames resident."""
from collections import OrderedDict
import base64
from dataclasses import dataclass
import json
import math


def frame_values(rows, station=False):
    if station:
        return rows, {}
    stars, indexed = [], {}
    for row in rows:
        try:
            az, alt = float(row["az"]), float(row["alt"])
        except (KeyError, TypeError, ValueError):
            continue
        if not math.isfinite(az) or not -90 <= alt <= 90:
            continue
        row["az"], row["alt"] = az, alt
        stars.append(row)
        for key in ("ref", "number"):
            value = row.get(key)
            if value is not None and str(value).strip():
                indexed[key, str(value).strip()] = row
    return stars, indexed


@dataclass(frozen=True)
class ImageRef:
    stream: object
    offset: int
    length: int

    def read(self):
        self.stream.seek(self.offset)
        return self.stream.read(self.length)


@dataclass(frozen=True)
class FrameRef:
    store: object
    offset: int
    length: int
    station: bool

    def values(self):
        return self.store.load(self)


class FrameStore:
    def __init__(self, stream):
        self.stream = stream
        self.cache = OrderedDict()

    def save(self, rows, station):
        data = json.dumps(rows, ensure_ascii=True, separators=(",", ":")).encode("ascii")
        offset = self.stream.seek(0, 2)
        self.stream.write(data)
        return FrameRef(self, offset, len(data), station)

    def load(self, frame):
        if frame.offset not in self.cache:
            if len(self.cache) >= 3:
                self.cache.popitem(last=False)
            self.stream.seek(frame.offset)
            rows = json.loads(self.stream.read(frame.length))
            self.cache[frame.offset] = frame_values(rows, frame.station)
        self.cache.move_to_end(frame.offset)
        return self.cache[frame.offset]


class JsonStream:
    """Delegate values to the stdlib JSON decoder, traversing only the outer manifest containers."""
    def __init__(self, source):
        self.source = source
        self.buffer = ""
        self.offset = 0
        self.eof = False
        self.decoder = json.JSONDecoder()

    def fill(self, size=65536):
        chunk = self.source.read(size)
        self.buffer = self.buffer[self.offset:] + chunk
        self.offset = 0
        self.eof = not chunk

    def peek(self):
        while True:
            while self.offset < len(self.buffer):
                char = self.buffer[self.offset]
                if char not in " \t\r\n":
                    return char
                self.offset += 1
            if self.eof:
                return ""
            self.fill()

    def take(self, char):
        if self.peek() != char:
            raise ValueError(f"无效的回放 JSON，预期 {char}")
        self.offset += 1

    def value(self):
        self.peek()
        while True:
            try:
                value, end = self.decoder.raw_decode(self.buffer, self.offset)
                if self.eof or (end < len(self.buffer) and self.buffer[end] in ",:]} \t\r\n"):
                    self.offset = end
                    return value
            except json.JSONDecodeError:
                if self.eof:
                    raise
            if self.eof:
                raise ValueError("无效的回放 JSON 值")
            self.fill(max(65536, len(self.buffer) - self.offset))

    def array(self, item):
        self.take("[")
        values = []
        if self.peek() != "]":
            while True:
                values.append(item())
                if self.peek() == "]":
                    break
                self.take(",")
        self.take("]")
        return values

    def object(self, readers):
        self.take("{")
        result = {}
        if self.peek() != "}":
            while True:
                key = self.value()
                if not isinstance(key, str):
                    raise ValueError("回放 JSON 字段名应为字符串")
                self.take(":")
                result[key] = readers.get(key, self.value)()
                if self.peek() == "}":
                    break
                self.take(",")
        self.take("}")
        return result


def read_manifest(source, storage):
    stream = JsonStream(source)
    store = FrameStore(storage)

    def station():
        if stream.peek() == "n":
            return stream.value()
        return stream.object({"sources": lambda: store.save(stream.value(), True)})

    def sample():
        return stream.object({"sky": station})

    def journey():
        if stream.peek() == "n":
            return stream.value()
        return stream.object({"samples": lambda: stream.array(sample)})

    def image():
        info = stream.value()
        if info is not None:
            data = base64.b64decode(info.pop("png"), validate=True)
            offset = storage.seek(0, 2)
            storage.write(data)
            info["png"] = ImageRef(storage, offset, len(data))
        return info

    def step():
        return stream.object({"stars": lambda: store.save(stream.value(), False), "journey": journey, "image": image})

    job = stream.object({"openingSky": station, "steps": lambda: stream.array(step)})
    if stream.peek():
        raise ValueError("回放 JSON 末尾包含多余内容")
    return job
