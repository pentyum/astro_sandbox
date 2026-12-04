import json
import os
import tempfile
import time
import unittest
import wave
from pathlib import Path
from unittest.mock import patch

from render_replay import RenderProgress
from replay_speech import SpeechPart


class RenderProgressTest(unittest.TestCase):
    def test_audio_counts_complete_segments_and_reports_later_stages(self):
        with tempfile.TemporaryDirectory() as temp:
            work = Path(temp)
            status = work / "progress.json"
            with patch.dict(os.environ, ASTRO_VIDEO_PROGRESS_FILE=str(status)):
                reporter = RenderProgress(2)
                pages = [SpeechPart("第一段", work / "voice-00000.wav"),
                         SpeechPart("第二段", work / "voice-00001.wav")]
                with reporter.audio(pages, 1):
                    self.assertEqual(json.loads(status.read_text()), {"stage": "audio", "completed": 0, "total": 2})
                    with wave.open(str(work / "voice-00000.wav"), "wb") as wav:
                        wav.setparams((1, 2, 44100, 0, "NONE", ""))
                        wav.writeframes(bytes(2048))
                    (work / "voice-00001.wav").write_bytes((work / "voice-00000.wav").read_bytes()[:60])
                    until = time.monotonic() + 5
                    while json.loads(status.read_text())["completed"] == 0 and time.monotonic() < until:
                        time.sleep(0.05)
                    self.assertEqual(json.loads(status.read_text())["completed"], 1)
                reporter.report("video", 1)
                self.assertEqual(json.loads(status.read_text()), {"stage": "video", "completed": 1, "total": 2})
                reporter.report("mux", 0)
                self.assertEqual(json.loads(status.read_text())["stage"], "mux")
