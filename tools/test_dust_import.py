import json
from pathlib import Path
import tempfile
import unittest
import sys
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import finish_extinction_import as dust


class DustImportTest(unittest.TestCase):
    def test_metadata_alone_cannot_suppress_missing_or_short_file_repair(self):
        with tempfile.TemporaryDirectory() as folder:
            stage = Path(folder)
            runtime = stage / "extinction/runtime"
            generation = runtime / "version"
            generation.mkdir(parents=True)
            (runtime / "current").symlink_to(generation.name)
            (generation / "metadata.json").write_text(json.dumps({"published_md5_verified": True}))
            with (generation / "inner.f32").open("wb") as stream:
                stream.truncate(145**3 * 4)
            self.assertFalse(dust.complete(runtime))
            compiler = Mock()
            with patch.object(dust, "STAGE", stage), patch.object(dust, "fetch"), patch.dict(
                    sys.modules, prepare_dust_grids=compiler):
                dust.main()
                compiler.build.assert_called_once()
            outer = generation / "outer.f32"
            outer.write_bytes(b"short")
            self.assertFalse(dust.complete(runtime))
            with outer.open("wb") as stream:
                stream.truncate(251**3 * 4)
            self.assertTrue(dust.complete(runtime))
