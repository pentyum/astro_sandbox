import os
import subprocess
import unittest
from pathlib import Path
from unittest.mock import patch

from replay_encoder import select_hardware_encoder


class HardwareEncoderTest(unittest.TestCase):
    @patch.dict(os.environ, {"ASTRO_VIDEO_ENCODER": "auto"})
    def test_tries_next_device_and_then_nvenc_when_vaapi_cannot_encode(self):
        devices = [Path("/dev/dri/renderD128"), Path("/dev/dri/renderD129")]
        attempts = []

        def probe(command, **kwargs):
            codec = command[command.index("-c:v") + 1]
            device = command[command.index("-vaapi_device") + 1] if "-vaapi_device" in command else None
            attempts.append((codec, device))
            return subprocess.CompletedProcess(command, 0 if codec == "h264_nvenc" else 1, stderr=b"device unavailable")

        with patch.object(Path, "glob", return_value=devices), patch("replay_encoder.subprocess.run", side_effect=probe):
            self.assertEqual(select_hardware_encoder(30).codec, "h264_nvenc")
        self.assertEqual(attempts, [("h264_vaapi", str(d)) for d in devices] + [("h264_nvenc", None)])

    @patch.dict(os.environ, {"ASTRO_VIDEO_ENCODER": "h264_vaapi"})
    def test_reports_device_failure_when_requested_encoder_is_unusable(self):
        with patch.object(Path, "glob", return_value=[Path("/dev/dri/renderD129")]), patch(
            "replay_encoder.subprocess.run", return_value=subprocess.CompletedProcess([], 1, stderr=b"permission denied")
        ) as probe:
            with self.assertRaisesRegex(RuntimeError, "renderD129.*permission denied"):
                select_hardware_encoder(30)
            probe.assert_called_once()
