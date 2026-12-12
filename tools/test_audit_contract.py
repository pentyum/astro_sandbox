"""Exercise the real export projection against Java's migrated views with a read-only query."""
import argparse
import os
from pathlib import Path
import unittest
from uuid import uuid4

from prepare_audit_runs import db_reader, select


@unittest.skipUnless(os.environ.get("ASTRO_DB_TESTS") == "1", "requires the MySQL schema")
class ExportContractTest(unittest.TestCase):
    def test_current_projection_compiles_on_the_migrated_schema(self):
        read = db_reader(Path.cwd())
        args = argparse.Namespace(game=None, models=None, runs=[str(uuid4()), str(uuid4())])
        # Missing IDs should reach cohort validation, not fail in the SQL view.
        with self.assertRaisesRegex(ValueError, "匹配 0 条"):
            select(args, read)

    def test_incremental_metrics_agree_with_saved_steps(self):
        read = db_reader(Path.cwd())
        self.assertEqual(["0"], read("""
            SELECT COUNT(*) FROM observatory_metric_check c
            LEFT JOIN observatory_exposure_metric m ON m.run_id=c.run_id
            WHERE m.run_id IS NULL OR NOT (m.totalSpent <=> c.totalSpent)
               OR NOT (m.totalExposureSeconds <=> c.totalExposureSeconds)
               OR NOT (m.elapsedObservationSeconds <=> c.elapsedObservationSeconds)
        """))
