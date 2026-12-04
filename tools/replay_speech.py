"""Synthesize and validate one complete narration track per replay page."""
import json
import os
import shutil
import subprocess
import sys
import wave
from contextlib import nullcontext
from dataclasses import dataclass
from pathlib import Path

from replay_audio_cache import AudioCache

HZ = 44100


def synthesis_speed(settings):
    factor = settings.get("durationFactor")
    value = factor if factor is not None else settings.get("speechSpeed", 1.0)
    if isinstance(value, bool) or not isinstance(value, (int, float)) or not 0.5 <= value <= 2:
        raise ValueError("配音倍率须在 0.5 至 2 倍之间")
    return 1.0 / factor if factor is not None else value


class ExcessiveDuration(ValueError):
    pass


@dataclass(frozen=True)
class SpeechPart:
    text: str
    path: Path

    def validate(self, factor):
        with wave.open(str(self.path), "rb") as wav:
            if (wav.getnchannels(), wav.getsampwidth(), wav.getframerate(), wav.getcomptype()) != (1, 2, HZ, "NONE"):
                raise ValueError("旁白 WAV 需要为 44100 Hz、单声道、PCM16")
            frames = wav.getnframes()
            if frames <= 0:
                raise ValueError("配音片段为空")
            # An in-progress FFmpeg WAV can advertise a placeholder length in its header.
            wav.setpos(frames - 1)
            if len(wav.readframes(1)) != 2:
                raise ValueError("配音片段尚未写全")
        seconds = frames / HZ
        maximum = max(10, 5 + 0.8 * len(self.text.strip())) * factor
        if seconds > maximum:
            raise ExcessiveDuration(f"{len(self.text.strip())} 字生成了 {seconds:.1f} 秒音频，超过 {maximum:.1f} 秒")
        return frames

    def ready(self, factor):
        try:
            self.validate(factor)
            return True
        except (OSError, EOFError, wave.Error, ValueError):
            return False


def synthesize(parts, voice, work, name, speed):
    provider, preset, endpoint = voice
    manifest = work / f"speech-{name}.json"
    manifest.write_text(json.dumps([{"text": p.text, "output": str(p.path)} for p in parts], ensure_ascii=False), encoding="utf-8")
    if provider == "melo":
        script = "narrate.py"
        args = ["--manifest", str(manifest), "--speed", str(speed)]
    else:
        script = "replay_media.py"
        args = ["tts-manifest", provider, preset, endpoint, str(speed), str(manifest)]
    subprocess.run([sys.executable, str(Path(__file__).with_name(script)), *args], check=True)


def spoken_text(text):
    text = text.replace("°", "度")
    return text if any(char.isalnum() for char in text) else "本页记录为符号，请参阅画面。"


def audio_segments(pages, work, settings, progress=None, cache_identities=None):
    speed = synthesis_speed(settings)
    factor = 1 / speed
    tracks, batches = [], {}
    narrator = settings.get("narrator") or settings
    directory = os.environ.get("ASTRO_AUDIO_CACHE_DIR")
    user = os.environ.get("ASTRO_AUDIO_CACHE_USER")
    cache = AudioCache(directory) if directory and user and cache_identities else None
    keys, first, copies, saved = {}, {}, {}, set()
    for i, page in enumerate(pages):
        role = "narrator" if page.speaker == "narrator" else "observer"
        voice = narrator if role == "narrator" else settings
        backend = (voice.get("provider", "melo"), voice.get("preset", "melo:default"), voice.get("endpoint", ""))
        text = spoken_text(page.speech)
        track = SpeechPart(text, work / f"voice-{i:05}.wav")
        tracks.append(track)
        if cache:
            key = cache.key(user, cache_identities[role], text, factor)
            if key in first:
                copies[i] = first[key]
                continue
            keys[i] = key
            first[key] = i
            if cache.restore(key, track, factor):
                saved.add(i)
                continue
        batches.setdefault(backend, []).append(i)

    def remember(i):
        if i in keys and i not in saved and tracks[i].ready(factor):
            cache.save(keys[i], tracks[i], factor)
            saved.add(i)

    try:
        with progress.audio(tracks, factor, remember) if progress else nullcontext():
            for batch, (voice, indices) in enumerate(batches.items()):
                synthesize([tracks[i] for i in indices], voice, work, batch, speed)
                retries = []
                for i in indices:
                    try:
                        tracks[i].validate(factor)
                    except ExcessiveDuration as exc:
                        print(f"配音第 {i + 1} 页异常：{exc}，整页重试", flush=True)
                        tracks[i].path.unlink()
                        retries.append(i)
                if retries:
                    synthesize([tracks[i] for i in retries], voice, work, f"{batch}-retry", speed)
                for i in retries:
                    try:
                        tracks[i].validate(factor)
                    except ExcessiveDuration as exc:
                        raise ValueError(f"第 {pages[i].step} 步、配音第 {i + 1} 页重试后时长仍异常：{exc}") from exc
            for i, source in copies.items():
                shutil.copyfile(tracks[source].path, tracks[i].path)
    finally:
        for i in keys:
            remember(i)
    return [track.path for track in tracks]
