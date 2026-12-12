"""Align audio samples, frames, and site movements."""

import array
import math
import sys
import wave
from dataclasses import dataclass
from replay_speech import HZ


LEAD_SAMPLES = round(0.18 * HZ)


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
            seconds = max((samples+lead)/HZ+.33, 4 if page.kind == "image" else 2.2, sum(len(s) for s in page.lines)/15)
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
