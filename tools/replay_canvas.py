"""Draw archive skies with the web application's Canvas module in a private headless browser."""
import base64
from collections import OrderedDict
from contextlib import contextmanager, suppress
from dataclasses import asdict, dataclass
from io import BytesIO
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess

from PIL import Image
from replay_style import SAIRA


MODULE = Path(__file__).resolve().parents[1] / "src/main/resources/static/sky-canvas.js"


@dataclass(frozen=True, slots=True)
class Camera:
    az: float
    alt: float
    fov: float  # same horizontal field of view as the interactive viewer

    def blend(self, other, amount):
        delta = (other.az - self.az + 180) % 360 - 180
        return Camera((self.az + delta * amount) % 360,
                      self.alt + (other.alt - self.alt) * amount,
                      self.fov + (other.fov - self.fov) * amount)


def browser_executable():
    requested = os.environ.get("ASTRO_VIDEO_BROWSER")
    for name in ([requested] if requested else ["chromium", "google-chrome", "microsoft-edge", "chromium-browser"]):
        if executable := shutil.which(name):
            return executable
    raise RuntimeError("视频天球需要 Chromium、Chrome 或 Edge，可用 ASTRO_VIDEO_BROWSER 指定可执行文件")


class Canvas:
    def __init__(self, connection, size):
        self.connection = connection
        self.width, self.height = size
        self.pending = bytearray()
        self.request_id = 0
        self.session = None
        self.loaded = OrderedDict()
        self.cameras = {}
        target = self.command("Target.createTarget", {"url": "about:blank"})["targetId"]
        self.session = self.command("Target.attachToTarget", {"targetId": target, "flatten": True})["sessionId"]
        module = Path(os.environ.get("ASTRO_SKY_MODULE", MODULE))
        motion = Path(__file__).with_name("replay_motion.mjs")
        imports = [json.dumps("data:text/javascript;base64," + base64.b64encode(p.read_bytes()).decode("ascii"))
                   for p in (module, motion)]
        font_url = json.dumps("data:font/ttf;base64," + base64.b64encode(SAIRA.read_bytes()).decode("ascii"))
        expression = (f"Promise.all([import({imports[0]}),import({imports[1]})])"
                      f".then(([api,motion])=>motion.createReplayCanvas(api,{self.width},{self.height},{font_url}))")
        self.handle = self.result(self.command("Runtime.evaluate", {"expression": expression, "awaitPromise": True}))["objectId"]

    def load_globe(self, film, size):
        script = Path(os.environ.get("ASTRO_SKY_MODULE", MODULE)).with_name("site-globe.js").read_text(encoding="utf-8")
        self.result(self.command("Runtime.evaluate", {"expression": script}))
        self.result(self.command("Runtime.callFunctionOn", {
            "objectId": self.handle,
            "functionDeclaration": "function(film,n){this.globe=SiteGlobe.movie(n);this.globe.load(film);this.globes=(...args)=>this.globe.frames(...args)}",
            "arguments": [{"value": film}, {"value": size}]
        }))

    def globe_frames(self, step, start, frames, fps, moving=False, position=None, clock=None, spin_offset=0):
        for offset in range(0, frames, 12):
            count=min(12,frames-offset)
            sites=[position(offset+i) for i in range(count)] if position else None
            images = self.call("globes", step, start+offset, count, fps, moving, sites, clock, spin_offset)
            for data in images:
                with Image.open(BytesIO(base64.b64decode(data))) as image:
                    yield image.convert("RGBA")

    def command(self, method, params):
        # One synchronous request at a time. Chromium's private debugging pipe uses NUL-framed JSON.
        self.request_id += 1
        message = {"id": self.request_id, "method": method, "params": params}
        if self.session:
            message["sessionId"] = self.session
        self.connection.sendall(json.dumps(message, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode() + b"\0")
        while True:
            end = self.pending.find(0)
            while end < 0:
                chunk = self.connection.recv(65536)
                if not chunk:
                    raise RuntimeError("视频天球浏览器连接已关闭")
                offset = len(self.pending)
                self.pending.extend(chunk)
                end = self.pending.find(0, offset)
            reply = json.loads(self.pending[:end])
            del self.pending[:end + 1]
            if reply.get("id") == self.request_id:
                if "error" in reply:
                    raise RuntimeError(f"视频天球 {method} 失败：{reply['error']['message']}")
                return reply["result"]

    @staticmethod
    def result(reply):
        if error := reply.get("exceptionDetails"):
            raise RuntimeError(error.get("exception", {}).get("description") or error["text"])
        return reply["result"]

    def call(self, method, *args):
        reply = self.command("Runtime.callFunctionOn", {
            "objectId": self.handle, "functionDeclaration": f"function(...args){{return this.{method}(...args)}}",
            "arguments": [{"value": arg} for arg in args], "returnByValue": True,
        })
        return self.result(reply).get("value")

    @staticmethod
    def cone(sky):
        if not sky:
            return None
        field = {"az": sky.az, "alt": sky.alt, "radius": sky.radius}
        if sky.meta.get("fieldWidthDeg") is not None:
            field["fieldWidthDeg"] = sky.meta["fieldWidthDeg"]
        return field

    def camera(self, sky):
        key = sky.step if sky else None
        if key not in self.cameras:
            self.cameras[key] = Camera(**self.call("camera", self.cone(sky)))
        return self.cameras[key]

    def project(self, camera, focus):
        return self.call("project", asdict(camera), focus.az, focus.alt)

    def moving_marker(self, camera, previous_sky, sky, origin, target, amount):
        return self.call("movingMarker", asdict(camera), previous_sky.step if previous_sky else None,
                         sky.step if sky else None, asdict(origin) if origin else None,
                         asdict(target) if target else None, amount)

    def load_sky(self, sky):
        key = sky.step if sky else None
        if sky and key not in self.loaded:
            # Keep both sides of a crossfade resident without retaining every observation in Chromium.
            if len(self.loaded) == 2:
                old, _ = self.loaded.popitem(last=False)
                self.call("drop", old)
            site = [sky.meta["lat"], sky.meta["lon"]] if sky.meta.get("stationView") else None
            self.call("load", key, self.cone(sky), site)
            for i in range(0, len(sky.stars), 1024):
                self.call("append", key, sky.stars[i:i + 1024])
            self.loaded[key] = True
        if sky:
            self.loaded.move_to_end(key)
        return key

    def image(self, sky, camera, previous_sky=None, amount=1.0):
        return self.frame(sky, camera, previous_sky, amount)[0]

    def frame(self, sky, camera, previous_sky=None, amount=1.0, target_name=None):
        old_key = self.load_sky(previous_sky) if amount < 1 else None
        key = self.load_sky(sky)
        frame = self.call("frame", key, asdict(camera), old_key, amount, target_name)
        return self.decode(frame["image"]), frame["targetLabel"]

    def station_image(self, left, right, camera, amount, site):
        if left is right:
            return self.image(left, camera)
        old_key, key = self.load_sky(left), self.load_sky(right)
        return self.decode(self.call("stationFrame", old_key, key, asdict(camera), amount, site))

    @staticmethod
    def decode(data):
        with Image.open(BytesIO(base64.b64decode(data))) as image:
            return image.convert("RGB")


@contextmanager
def web_canvas(work, size, executable=None):
    # Map the private socket to Chromium's pipe descriptors 3 and 4. No web server,
    # browser login, or debugging port is needed to render the frozen archive.
    flags = ["--headless", "--disable-gpu", "--disable-background-networking", "--disable-extensions",
             "--no-first-run", "--no-default-browser-check", "--remote-debugging-pipe",
             f"--user-data-dir={work / 'browser-profile'}", "about:blank"]
    command = ["sh", "-c", 'exec 3<&0 4>&1 </dev/null >/dev/null; exec "$@"', "replay",
               executable or browser_executable(), *flags]
    parent, child = socket.socketpair()
    with parent, child:
        parent.settimeout(45)
        process = subprocess.Popen(command, stdin=child, stdout=child, stderr=subprocess.DEVNULL)
        child.close()
        try:
            yield Canvas(parent, size)
        finally:
            # Let Chromium finish writing its temporary profile before the job removes it.
            with suppress(OSError):
                parent.settimeout(1)
                parent.sendall(b'{"id":0,"method":"Browser.close"}\0')
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.terminate()
                try:
                    process.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
