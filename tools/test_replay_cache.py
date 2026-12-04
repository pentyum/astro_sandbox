import os
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from replay_audio_cache import AudioCache
from replay_speech import audio_segments, SpeechPart
from test_render_speech import make_wav, synthesize_fixture


class ReplayCacheTest(unittest.TestCase):
    def test_hits_follow_actual_text_voice_user_and_timing(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            env = {"ASTRO_AUDIO_CACHE_DIR": str(root / "cache"), "ASTRO_AUDIO_CACHE_USER": "2"}
            with patch.dict(os.environ, env), patch("replay_speech.subprocess.run", side_effect=synthesize_fixture) as engine:
                pages = [SimpleNamespace(speech="测试°", speaker="observer", step=1)] * 2
                identities = {"observer":"asset1", "narrator":"asset2"}
                def render(n, factor=1):
                    work = root / str(n)
                    work.mkdir()
                    outputs = audio_segments(pages, work, {"durationFactor":factor}, cache_identities=identities)
                    self.assertEqual(outputs[0].read_bytes(), outputs[1].read_bytes())
                render(1)
                self.assertEqual(AudioCache(root/"cache").stats()["entries"], 1)
                render(2)
                self.assertEqual(engine.call_count, 1)
                identities["observer"]="replacement reference"
                render(3)
                render(4, 1.5)
                os.environ["ASTRO_AUDIO_CACHE_USER"]="3"
                render(5, 1.5)
                self.assertEqual(engine.call_count, 4)

    def test_clear_during_generation_preserves_work_and_releases_space(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            cache = AudioCache(root/"cache")
            track = SpeechPart("第一段", root/"work.wav")
            make_wav(track.path, count=44100)
            cache.save("first", track, 1)
            before = cache.stats()
            self.assertEqual(before["audioBytes"], track.path.stat().st_size)
            cleared = AudioCache(root/"cache").stats(clear=True)
            self.assertEqual(cleared["entries"], 0)
            self.assertLess(cleared["diskBytes"], before["diskBytes"])
            cache.save("late", track, 1)
            self.assertEqual(cache.stats()["audioBytes"], 0)
            self.assertTrue(track.ready(1))
            fresh = AudioCache(root/"cache")
            fresh.save("new",track,1)
            self.assertEqual(fresh.stats()["entries"],1)

    def test_invalid_silent_and_excessively_long_files_are_not_cached(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cache = AudioCache(root/"cache")
            track = SpeechPart("短句", root/"voice.wav")
            for sample, frames in ((bytes(2), 480), (b"\x01\x00", 44100*15)):
                make_wav(track.path, sample=sample, count=frames)
                cache.save("bad", track, 1)
            track.path.write_bytes(b"partial")
            cache.save("bad", track, 1)
            self.assertEqual(cache.stats()["entries"], 0)
