"""Select and verify one hardware encoder for the entire movie."""

import os
import subprocess
from dataclasses import dataclass
from pathlib import Path
from replay_style import SIZE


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
