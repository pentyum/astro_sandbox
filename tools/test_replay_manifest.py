import io
import json
import tempfile
import unittest
from replay_manifest import FrameRef, read_manifest
from replay_storyboard import read_sky, station_sky


class ManifestTests(unittest.TestCase):
    def test_reads_observations_and_journey_frames_on_demand(self):
        station = {"site": {"lat": 0, "lon": 2}, "t": 9, "sources": [["body:primary", 11, 25]]}
        text = '引号 " 和换行\n' * 9000
        rows = [{"step": i, "text": text, "journey": {"samples": [{"phase": 0, "sky": station}]},
                 "stars": [{"ref": "star:1", "az": i, "alt": 2, "number": "1.1"}]} for i in range(1, 7)]
        source = io.StringIO(json.dumps({"openingSky": station, "steps": rows}, ensure_ascii=False))
        with tempfile.TemporaryFile() as store:
            job = read_manifest(source, store)
            first = job["steps"][0]["stars"]
            self.assertIsInstance(first, FrameRef)
            for step in job["steps"]:
                sky = read_sky(step, step["step"])
                self.assertEqual(step["step"], sky.indexed["number", "1.1"]["az"])
                station_frame = station_sky(step["journey"]["samples"][0]["sky"], -1)
                self.assertEqual(25, station_frame.alt)
                self.assertEqual(text, step["text"])
            self.assertLessEqual(len(first.store.cache), 3)
            self.assertEqual(1, first.values()[0][0]["az"])
