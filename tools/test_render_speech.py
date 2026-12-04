import json
import wave
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from render_replay import storyboard
from replay_speech import HZ, audio_segments


def make_wav(path, sample=b"\x01\x00", count=240):
    with wave.open(str(path), "wb") as wav:
        wav.setparams((1, 2, HZ, 0, "NONE", ""))
        wav.writeframes(sample * count)


def synthesize_fixture(command, check=True):
    path = command[-1] if command[2] == "tts-manifest" else command[3]
    for item in json.loads(Path(path).read_text()):
        make_wav(item["output"])


class ReplayVoicesTest(unittest.TestCase):
    def test_opening_uses_recorded_identity_and_keeps_step_numbers(self):
        harness = "巡天框架" * 35
        model = "巡天模型" * 35
        pages, steps = storyboard({"model": model, "harness": harness, "steps": [
            {"step": 1, "type": "note", "text": "观测者的记录。"},
            {"step": 2, "type": "final", "text": "完成观测。"},
        ]})
        opening = [p for p in pages if p.heading == "观测者介绍"]
        self.assertGreater(len(opening), 1)
        self.assertEqual("".join(p.speech for p in opening), f"欢迎收看长夜月原星观测台，本局观测者为运行在{harness}中的{model}。")
        self.assertEqual(pages[:len(opening)], opening)
        rules = pages[len(opening)]
        self.assertEqual((rules.heading, rules.speech, rules.speaker), ("本局规则", "本局规则未记录。", "narrator"))
        self.assertEqual([p.step for p in pages[len(opening) + 1:]], [1, 2])
        self.assertEqual(steps, 2)

    def test_duration_factor_controls_both_roles_and_old_manifests_keep_their_speed(self):
        pages, _ = storyboard({"steps": [{"type": "note", "text": "观测记录。"}]})
        voices = {"provider": "melo", "narrator": {"provider": "qwen3-tts", "preset": "qwen3:旁白"}}
        cases = [({}, 1), ({"durationFactor": 2}, 0.5), ({"durationFactor": 0.5}, 2),
                 ({"speechSpeed": 1.25}, 1.25), ({"speechSpeed": 2, "durationFactor": 2}, 0.5)]
        with tempfile.TemporaryDirectory() as temp:
            for timing, expected_speed in cases:
                with self.subTest(timing=timing), patch("replay_speech.subprocess.run", side_effect=synthesize_fixture) as synth:
                    audio_segments(pages, Path(temp), {**voices, **timing})
                    remote, local = [call.args[0] for call in synth.call_args_list]
                    self.assertEqual(remote[2], "tts-manifest")
                    self.assertEqual(float(remote[-2]), expected_speed)
                    self.assertEqual(local[-2], "--speed")
                    self.assertEqual(float(local[-1]), expected_speed)

    def test_one_provider_can_use_distinct_presets_without_reordering_audio(self):
        pages, _ = storyboard({"steps": [{"step": 7, "type": "note", "text": "完成观测。"}]})
        voice = {"provider": "qwen3-tts", "endpoint": "http://example.test", "preset": "qwen3:观测者"}
        with tempfile.TemporaryDirectory() as temp, patch("replay_speech.subprocess.run", side_effect=synthesize_fixture) as synth:
            paths = audio_segments(pages, Path(temp), {**voice, "narrator": {**voice, "preset": "qwen3:旁白"}})
            self.assertEqual([c.args[0][4] for c in synth.call_args_list], ["qwen3:旁白", "qwen3:观测者"])
            entries = [entry for c in synth.call_args_list for entry in json.loads(Path(c.args[0][-1]).read_text())]
            self.assertEqual([entry["text"] for entry in entries], [page.speech for page in pages])
            self.assertEqual([Path(entry["output"]) for entry in entries], paths)
            synth.reset_mock()
            audio_segments(pages, Path(temp), voice)
            self.assertEqual(synth.call_count, 1)

    def test_long_page_is_one_request_with_its_punctuation_intact(self):
        text = "本次测量值为 123.456，记录对应恒星 HD-123456 的视向速度。" * 6
        self.assertGreater(len(text), 200)
        pages = [SimpleNamespace(step=18, speaker="observer", speech=text)]
        with tempfile.TemporaryDirectory() as temp, patch("replay_speech.subprocess.run", side_effect=synthesize_fixture) as synth:
            outputs = audio_segments(pages, Path(temp), {"provider": "qwen3-tts"})
            synth.assert_called_once()
            entries = json.loads(Path(synth.call_args.args[0][-1]).read_text())
            self.assertEqual(entries, [{"text": text, "output": str(outputs[0])}])

    def test_duration_outlier_retries_the_same_whole_page_with_the_same_voice(self):
        text = "继续跟踪近距反射天体的方位、角直径与视向速度。" * 3
        pages = [SimpleNamespace(step=18, speaker="observer", speech=s) for s in ("正常页。", text)]
        attempts = []

        def synth(command, check=True):
            entries = json.loads(Path(command[-1]).read_text())
            attempts.append((command[2:-1], entries))
            for entry in entries:
                retry_needed = len(attempts) == 1 and entry["text"] == text
                make_wav(entry["output"], count=HZ * 70 if retry_needed else 240)

        with tempfile.TemporaryDirectory() as temp, patch("replay_speech.subprocess.run", side_effect=synth):
            outputs = audio_segments(pages, Path(temp), {"provider": "qwen3-tts", "preset": "qwen3:观测者"})
            first, retry = attempts
            self.assertEqual(first[0], retry[0])
            self.assertEqual([item["text"] for item in first[1]], ["正常页。", text])
            self.assertEqual(retry[1], [first[1][1]])
            with wave.open(str(outputs[1])) as wav:
                self.assertEqual(wav.getnframes(), 240)

    def test_persistent_outlier_is_not_published_or_truncated(self):
        pages, _ = storyboard({"steps":[{"step":7,"type":"note","text":"复核。"}]})
        def excessive(command, check=True):
            for entry in json.loads(Path(command[-1]).read_text()):
                make_wav(entry["output"], count=HZ * 60)
        with tempfile.TemporaryDirectory() as temp, patch("replay_speech.subprocess.run", side_effect=excessive) as synth:
            with self.assertRaisesRegex(ValueError,"重试后时长仍异常"):
                audio_segments(pages[-1:], Path(temp), {"provider":"qwen3-tts"})
            self.assertEqual(synth.call_count,2)
