from __future__ import annotations

import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock

from apm.db import connect, initialize, search
from apm.model import (
    Annotation, ChatCompletionsClient, CountedObject, ModelError, PhotoFacets,
    PresentedPeople, RecognizedSubject, annotation_schema, facets_as_dict, validate_annotation,
)
from apm.scanner import scan_library
from apm.service import tag_photos


class APMTest(unittest.TestCase):
    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.connection = connect(self.root / "apm.sqlite3")
        self.addCleanup(self.connection.close)
        initialize(self.connection)
        self.facets = PhotoFacets(
            daylight="天黑", sky=("晚霞",), objects=(CountedObject("狗", 2, ("棕色",)),),
            people=(PresentedPeople("女性呈现", 1),), actions=("散步",), scenes=("海边",),
        )
        self.client = Mock(provider="ollama", model="test-vl:1b", prompt_version="test-prompt-v1")
        self.client.annotate.return_value = Annotation(
            "海边的橙色日落", ("海边", "日落", "橙色"), "SUMMER", self.facets,
            recognized_subjects=(RecognizedSubject("旺财", "宠物"),),
        )

    def scan(self, *names: str):
        for name in names:
            path = self.root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(b"fake-image-content")
        return scan_library(self.connection, self.root)

    def scalar(self, sql: str):
        return self.connection.execute(sql).fetchone()[0]

    def payload(self) -> dict:
        return {"caption": "两只狗", "tags": ["狗"], "visible_text": "", "facets": facets_as_dict(self.facets)}

    def test_scan_deduplicates_content_and_never_changes_originals(self) -> None:
        report = self.scan("a.jpg", "nested/b.png")
        self.assertEqual(report.files_seen, 2)
        self.assertEqual(report.new_assets, 1)
        self.assertEqual(self.scalar("SELECT COUNT(*) FROM photo_assets"), 1)
        self.assertEqual(self.scalar("SELECT COUNT(*) FROM photo_locations"), 2)
        for name in ("a.jpg", "nested/b.png"):
            self.assertEqual((self.root / name).read_bytes(), b"fake-image-content")

    def test_tag_and_search_chinese_metadata(self) -> None:
        self.scan("sunset.jpg")
        self.assertEqual(tag_photos(self.connection, self.client).annotated, 1)
        photo = self.root / "sunset.jpg"
        for query in ("海边", "SUMMER", "两只狗", "女人", "旺财", "日落 女人"):
            with self.subTest(query=query):
                results = search(self.connection, query)
                self.assertEqual(len(results), 1)
                self.assertEqual(results[0].path, str(photo.resolve()))
                self.assertEqual(results[0].model_name, self.client.model)
                self.assertEqual(results[0].recognized_subjects[0]["kind"], "宠物")
        self.assertEqual(photo.read_bytes(), b"fake-image-content")

    def test_same_model_and_prompt_is_skipped_without_force(self) -> None:
        self.scan("photo.jpg")
        self.assertEqual(tag_photos(self.connection, self.client).annotated, 1)
        self.assertEqual(tag_photos(self.connection, self.client).selected, 0)
        self.client.annotate.return_value = Annotation("森林", (), "", PhotoFacets())
        self.assertEqual(tag_photos(self.connection, self.client, force=True).annotated, 1)
        self.assertEqual(self.scalar("SELECT COUNT(*) FROM photo_annotations"), 2)
        self.assertEqual(self.scalar("SELECT COUNT(*) FROM photo_search"), 1)
        self.assertEqual(search(self.connection, "日落"), [])
        self.assertEqual(search(self.connection, "两只狗"), [])
        self.assertEqual(search(self.connection, "森林")[0].caption, "森林")

    def test_search_limit_applies_to_ordered_present_paths_and_literal_characters(self) -> None:
        self.scan("b.jpg", "a.jpg")
        (self.root / "c.jpg").write_bytes(b"different photo")
        self.scan()
        self.assertEqual(tag_photos(self.connection, self.client, limit=1).selected, 1)
        self.assertEqual(tag_photos(self.connection, self.client).selected, 1)
        expected = self.connection.execute("""
            SELECT path FROM photo_annotations JOIN photo_locations USING (photo_id)
            ORDER BY photo_annotations.id DESC, path
        """).fetchall()
        for limit in (1, 2, 3):
            actual = [r.path for r in search(self.connection, "日落", limit)]
            self.assertEqual(actual, [r["path"] for r in expected[:limit]])
        for literal in ("%", "_", "\\"):
            self.assertEqual(search(self.connection, literal), [])

    def test_search_ignores_history_and_unannotated_assets(self) -> None:
        self.scan("photo.jpg")
        for version in range(25):
            self.client.annotate.return_value = Annotation(f"caption {version}", (), "", PhotoFacets())
            tag_photos(self.connection, self.client, force=True)
        (self.root / "new.jpg").write_bytes(b"new")
        self.scan()
        self.assertEqual(search(self.connection, "caption 20"), [])
        self.assertEqual([row.caption for row in search(self.connection, "caption")], ["caption 24"])

    def test_invalid_annotation_commits_nothing(self) -> None:
        self.scan("photo.jpg")
        self.client.annotate.side_effect = ModelError("invalid structured output")
        report = tag_photos(self.connection, self.client)
        self.assertEqual(report.annotated, 0)
        self.assertEqual(len(report.errors), 1)
        self.assertEqual(self.scalar("SELECT COUNT(*) FROM photo_annotations"), 0)
        self.assertEqual(self.scalar("SELECT COUNT(*) FROM photo_search"), 0)

    def test_rescan_marks_missing_path_and_search_hides_it(self) -> None:
        self.scan("photo.jpg")
        tag_photos(self.connection, self.client)
        (self.root / "photo.jpg").unlink()
        self.scan()
        self.assertEqual(search(self.connection, "日落"), [])
        self.assertEqual(self.scalar("SELECT present FROM photo_locations"), 0)

    def test_annotation_validation_rejects_schema_drift(self) -> None:
        with self.assertRaises(ModelError):
            validate_annotation({**self.payload(), "confidence": 0.9})

    def test_annotation_validation_rejects_zero_object_count(self) -> None:
        for key in ("objects", "people"):
            for count in (0, True, 1000):
                value = self.payload()
                value["facets"][key][0]["count"] = count
                with self.subTest(key=key, count=count), self.assertRaisesRegex(ModelError, "正整数"):
                    validate_annotation(value)

    def test_remote_model_endpoint_requires_explicit_permission(self) -> None:
        for url in ("http://192.0.2.2/v1", "https://models.local/v1"):
            with self.subTest(url=url), self.assertRaisesRegex(ValueError, "--allow-remote"):
                ChatCompletionsClient(model="vision", base_url=url)
            client = ChatCompletionsClient(model="vision", base_url=url, allow_remote=True)
            self.assertEqual(client.base_url, url)

    def test_schema_has_no_identity_recognition(self) -> None:
        schema = annotation_schema()
        self.assertNotIn("recognized_subjects", schema["properties"])
        self.assertEqual(set(schema["required"]), {"caption", "tags", "visible_text", "facets"})


if __name__ == "__main__":
    unittest.main()
