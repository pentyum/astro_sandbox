import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from render_replay import audio_segments, storyboard


class ReplayVoicesTest(unittest.TestCase):
    def test_opening_uses_recorded_identity_and_keeps_step_numbers(self):
        harness = "巡天框架" * 35
        model = "巡天模型" * 35
        pages, steps = storyboard({"model": model, "harness": harness, "steps": [
            {"step": 1, "type": "note", "text": "观测者的记录。"},
            {"step": 2, "type": "final", "text": "完成观测。"},
        ]})
        opening = [p for p in pages if p.speaker == "narrator"]
        self.assertGreater(len(opening), 1)
        self.assertEqual("".join(p.speech for p in opening), f"欢迎收看长夜月原星观测台，本局观测者为运行在{harness}中的{model}。")
        self.assertEqual(pages[:len(opening)], opening)
        self.assertEqual([p.step for p in pages[len(opening):]], [1, 2])
        self.assertEqual(steps, 2)

    def test_one_provider_can_use_distinct_presets_without_reordering_audio(self):
        pages, _ = storyboard({"steps": [{"step": 7, "type": "note", "text": "完成观测。"}]})
        voice = {"provider": "qwen3-tts", "endpoint": "http://example.test", "preset": "qwen3:观测者"}
        with tempfile.TemporaryDirectory() as temp, patch("render_replay.subprocess.run") as synth:
            paths = audio_segments(pages, Path(temp), {**voice, "narrator": {**voice, "preset": "qwen3:旁白"}})
            self.assertEqual([c.args[0][4] for c in synth.call_args_list], ["qwen3:旁白", "qwen3:观测者"])
            entries = [entry for c in synth.call_args_list for entry in json.loads(Path(c.args[0][-1]).read_text())]
            self.assertEqual([entry["text"] for entry in entries], [page.speech for page in pages])
            self.assertEqual([Path(entry["output"]) for entry in entries], paths)
            synth.reset_mock()
            audio_segments(pages, Path(temp), voice)
            self.assertEqual(synth.call_count, 1)
