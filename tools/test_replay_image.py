import base64
from io import BytesIO, StringIO
import json
import tempfile
import unittest
import wave
from pathlib import Path

from PIL import Image
from replay_manifest import ImageRef, read_manifest
from replay_overlay import overlay
from replay_storyboard import storyboard
from replay_style import font
from replay_timeline import HZ, audio_timeline


def exposure(step, actor, level):
    buffer = BytesIO()
    frame = Image.new("L", (720, 720), level)
    frame.putpixel((0, 719), 0)
    frame.save(buffer, format="PNG")
    return dict(step=step, type="observation", thought="检查视场", reason="测量通量", runId=actor,
                runStep=1, agentName=actor, az=15, alt=45, band="BP", exposureSeconds=0.125,
                fieldWidthDeg=1.5, stars=[], image=dict(size=2048, saturatedPixels=1,
                blackJy=0.1, whiteJy=10, png=base64.b64encode(buffer.getvalue()).decode()))


class ReplayImageTests(unittest.TestCase):
    def test_one_photo_per_exposure_after_observer_text_with_independent_pvp_frames(self):
        actors = {name: dict(agentName=name, model="test", harness="test", playerNumber=i)
                  for i, name in enumerate(("A", "B"), 1)}
        raw = dict(stationRule={"observationMode": "image"}, participants=actors,
                   steps=[exposure(1, "A", 255), exposure(2, "B", 100),
                          dict(step=3, runId="A", type="note", text="记录")])
        with tempfile.TemporaryFile() as storage:
            job = read_manifest(StringIO(json.dumps(raw)), storage)
            pages, steps = storyboard(job)
            self.assertEqual(3, steps)
            self.assertIn("通量越高，画面越亮", "".join(p.speech for p in pages if not p.step))
            intro, = [p for p in pages if p.heading == "图像观测原理"]
            self.assertEqual(("opening", "narrator", 0, 0), (intro.kind, intro.speaker, intro.step, intro.exposure_ms))
            self.assertFalse(intro.uses_sky)
            self.assertEqual("A", intro.image_row["runId"])
            example = overlay(intro, job, steps, pages.index(intro), len(pages), None)
            self.assertEqual((255,)*3, example.getpixel((719, 0)))
            self.assertEqual((0,)*3, example.getpixel((0, 719)))
            photos = [p for p in pages if p.kind == "image"]
            self.assertEqual([(1, "A"), (2, "B")], [(p.step, p.actor) for p in photos])
            for page, level in zip(photos, [255, 100], strict=True):
                self.assertIsInstance(page.sky.meta["image"]["png"], ImageRef)
                self.assertEqual("理由", pages[pages.index(page)-1].heading)
                self.assertFalse(page.uses_sky)
                self.assertEqual("narrator", page.speaker)
                self.assertIn("0.125秒", page.speech)
                self.assertEqual(125, page.exposure_ms)
                film = overlay(page, job, steps, pages.index(page), len(pages), None)
                self.assertEqual((1280, 720), film.size)
                self.assertEqual((level,)*3, film.getpixel((719, 0)))
                self.assertEqual((0,)*3, film.getpixel((0, 719)))
                self.assertEqual((0,)*3, film.getpixel((760, 555)))
                self.assertEqual((128,)*3, film.getpixel((1000, 555)))
                self.assertEqual((255,)*3, film.getpixel((1240, 555)))
            self.assertEqual(125, pages[-1].exposure_ms)

    def test_empty_photo_and_audio_hold_and_catalogue_compatibility(self):
        row = exposure(1, "A", 0)
        for key in ("runId", "runStep"):
            del row[key]
        row["image"].update(whiteJy=0, blackJy=0)
        with tempfile.TemporaryFile() as storage, tempfile.TemporaryDirectory() as work:
            job = read_manifest(StringIO(json.dumps({"steps": [row]})), storage)
            pages, _ = storyboard(job)
            page = pages[-1]
            self.assertEqual("image", page.kind)
            film = overlay(page, job, 1, len(pages)-1, len(pages), None)
            self.assertIsNone(film.crop((0, 0, 720, 720)).getbbox())
            voice = Path(work)/"voice.wav"
            for seconds in (1, 5):
                with wave.open(str(voice), "wb") as out:
                    out.setparams((1, 2, HZ, 0, "NONE", "not compressed"))
                    out.writeframes(b"\x01\x00"*(HZ*seconds))
                slot = audio_timeline([page], [voice], 30, .85)[0]
                self.assertGreaterEqual(slot.frames, 30*max(seconds, 4))
        del row["image"]
        for rule in ({}, {"observationMode": "catalog"}, {"observationMode": "image"}):
            pages, _ = storyboard({"stationRule": rule, "steps": [row]})
            self.assertNotIn("通量越高", "".join(p.speech for p in pages))
            self.assertEqual(rule.get("observationMode") == "image", any(p.heading == "图像观测原理" for p in pages))
            self.assertEqual(["思路", "理由"], [p.heading for p in pages if p.step])

    def test_short_intro_follows_actual_noise_settings_with_or_without_a_first_frame(self):
        for enabled, percent in ((True, 1), (True, 0), (False, 1)):
            rule = dict(observationMode="image", photometricNoise=enabled, fluxNoisePercent=percent)
            for row in (exposure(1, "A", 0), dict(step=1, type="final", text="结束")):
                pages, _ = storyboard(dict(stationRule=rule, steps=[row]))
                intro, = [p for p in pages if p.heading == "图像观测原理"]
                for term in ("单波段图像", "自行找星和测光", "扩散", "过曝", "反照率", "相位", "扁率"):
                    self.assertIn(term, intro.speech)
                self.assertEqual(enabled and percent > 0, "读出噪声" in intro.speech)
                self.assertEqual("image" in row, "对数灰度" in intro.speech)
                width, height = (480, 6) if "image" in row else (346, 8)
                self.assertLessEqual(len(intro.lines), height)
                self.assertTrue(all(font(23).getlength(line) <= width for line in intro.lines))
                self.assertTrue(intro.speech.startswith("".join(intro.lines)))
