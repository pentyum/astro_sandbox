import hashlib
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from uuid import uuid4
from zipfile import ZipFile, ZIP_DEFLATED

import audit_zip


class AuditZipTest(unittest.TestCase):
    def test_evidence_pins_archive_and_failed_review_removes_workspace(self):
        with tempfile.TemporaryDirectory() as work, patch.object(audit_zip, "ROOT", Path(work)):
            root = Path(work)
            uid = str(uuid4())
            archive = root / (uid + ".zip")
            with ZipFile(archive, "w", ZIP_DEFLATED) as z:
                z.writestr("分析/input.json", "[]")
            evidence = {"sources": [{"run": uid, "status": "available", "sha256": hashlib.sha256(archive.read_bytes()).hexdigest()}]}
            marker = root / "workspace.txt"
            check = ("from pathlib import Path; import sys,os; "
                     "assert 'ASTRO_DB_PASSWORD' not in os.environ; "
                     "assert (Path(sys.argv[1])/'分析/input.json').read_text() == '[]'; "
                     "Path(sys.argv[2]).write_text(str(Path.cwd())); sys.exit(3)")
            with patch.dict("os.environ", ASTRO_DB_PASSWORD="fixture"):
                self.assertEqual(3, audit_zip.review(evidence, [sys.executable, "-c", check, uid, str(marker)]))
            self.assertFalse(Path(marker.read_text()).exists())
            with ZipFile(archive, "w") as z:
                z.writestr("data.json", "{}")
            with self.assertRaisesRegex(ValueError, "已更新"):
                audit_zip.review(evidence, [sys.executable, "-c", "pass"])

    def test_package_validation_rejects_client_state_and_checks_expanded_limit(self):
        with tempfile.TemporaryDirectory() as work:
            archive = Path(work) / "test.zip"
            for name in ("nested/.astro-run.json", ".git/config", ".env"):
                with ZipFile(archive, "w") as z:
                    z.writestr(name, "fixture")
                with archive.open("rb") as f, self.assertRaisesRegex(ValueError, "凭据"):
                    audit_zip.read_archive(f)
            with ZipFile(archive, "w") as z:
                z.writestr("data.csv", "ab")
            with patch.object(audit_zip, "EXPANDED_LIMIT", 1), archive.open("rb") as f:
                with self.assertRaisesRegex(ValueError, "展开上限"):
                    audit_zip.read_archive(f)
