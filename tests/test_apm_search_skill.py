from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import unittest
from contextlib import closing
from pathlib import Path

from apm.db import connect, initialize, insert_annotation
from apm.model import CountedObject, PhotoFacets, RecognizedSubject
from apm.scanner import scan_library, utc_now


class APMSearchSkillTest(unittest.TestCase):
    def test_skill_executes_bounded_read_only_intersection(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "night-dog.jpg").write_bytes(b"skill-test-photo")
            database = root / "apm #1.sqlite3"
            with closing(connect(database)) as connection:
                initialize(connection)
                scan_library(connection, root)
                insert_annotation(
                    connection,
                    photo_id=connection.execute("SELECT id FROM photo_assets").fetchone()[0],
                    caption="夜晚的公园里有旺财", tags=("夜晚", "公园"), visible_text="",
                    facets=PhotoFacets(daylight="天黑", objects=(CountedObject("狗", 1, ()),),
                                       actions=("散步",), scenes=("公园",)),
                    model_provider="ollama", model_name="test-vl",
                    prompt_version="photo-annotation-zh-v3", created_at=utc_now(),
                    recognized_subjects=(RecognizedSubject("旺财", "宠物"),),
                )
            original = database.read_bytes()
            script = Path(__file__).parents[1] / "skills/apm-search/scripts/search.py"
            completed = subprocess.run(
                [sys.executable, str(script), "--db", str(database),
                 "--query", "天黑", "--query", "旺财", "--query", " 旺财 ", "--match", "all"],
                check=True, capture_output=True, text=True,
            )
            payload = json.loads(completed.stdout)
            self.assertTrue(payload["ok"])
            self.assertEqual(payload["count"], 1)
            self.assertEqual([item["query"] for item in payload["invocations"]], ["天黑", "旺财"])
            self.assertEqual(payload["results"][0]["recognized_subjects"][0]["name"], "旺财")
            self.assertEqual(database.read_bytes(), original)


if __name__ == "__main__":
    unittest.main()
