from __future__ import annotations

import json
import os
import sqlite3
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable

from .model import PhotoFacets, RecognizedSubject, facet_search_terms, facets_as_dict


SCHEMA = """
PRAGMA foreign_keys = ON;
PRAGMA journal_mode = WAL;

CREATE TABLE IF NOT EXISTS photo_assets (
    id TEXT PRIMARY KEY CHECK(length(id) = 64),
    media_type TEXT NOT NULL,
    byte_size INTEGER NOT NULL CHECK(byte_size >= 0),
    discovered_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS photo_locations (
    path TEXT PRIMARY KEY,
    photo_id TEXT NOT NULL REFERENCES photo_assets(id),
    root_path TEXT NOT NULL,
    present INTEGER NOT NULL CHECK(present IN (0, 1)),
    modified_nanoseconds INTEGER NOT NULL,
    last_seen_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS photo_locations_photo_id
    ON photo_locations(photo_id);
CREATE INDEX IF NOT EXISTS photo_locations_root_present
    ON photo_locations(root_path, present);

CREATE TABLE IF NOT EXISTS photo_annotations (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    photo_id TEXT NOT NULL REFERENCES photo_assets(id),
    caption TEXT NOT NULL,
    tags_json TEXT NOT NULL,
    facets_json TEXT NOT NULL,
    visible_text TEXT NOT NULL,
    recognized_subjects_json TEXT NOT NULL DEFAULT '[]',
    model_provider TEXT NOT NULL,
    model_name TEXT NOT NULL,
    prompt_version TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS photo_annotations_photo_latest
    ON photo_annotations(photo_id, id DESC);
CREATE INDEX IF NOT EXISTS photo_annotations_provenance
    ON photo_annotations(photo_id, model_provider, model_name, prompt_version);

CREATE VIRTUAL TABLE IF NOT EXISTS photo_search USING fts5(
    photo_id UNINDEXED,
    caption,
    tags,
    visible_text,
    tokenize = 'unicode61 remove_diacritics 2'
);
"""


@dataclass(frozen=True)
class SearchResult:
    photo_id: str
    path: str
    caption: str
    tags: tuple[str, ...]
    facets: dict[str, object]
    visible_text: str
    recognized_subjects: tuple[dict[str, str], ...]
    model_provider: str
    model_name: str
    prompt_version: str
    annotated_at: str


def default_db_path() -> Path:
    return Path(os.getenv("APM_DB") or "~/.apm/apm.sqlite3").expanduser()


def connect(db_path: Path | str) -> sqlite3.Connection:
    path = Path(db_path).expanduser()
    path.parent.mkdir(parents=True, exist_ok=True)
    connection = sqlite3.connect(path)
    connection.row_factory = sqlite3.Row
    connection.execute("PRAGMA foreign_keys = ON")
    return connection


def initialize(connection: sqlite3.Connection) -> None:
    connection.executescript(SCHEMA)
    columns = {row["name"] for row in connection.execute("PRAGMA table_info(photo_annotations)")}
    if "facets_json" not in columns:
        default = json.dumps(facets_as_dict(PhotoFacets()), ensure_ascii=False)
        connection.execute(
            "ALTER TABLE photo_annotations "
            f"ADD COLUMN facets_json TEXT NOT NULL DEFAULT '{default}'"
        )
    if "recognized_subjects_json" not in columns:
        connection.execute(
            "ALTER TABLE photo_annotations "
            "ADD COLUMN recognized_subjects_json TEXT NOT NULL DEFAULT '[]'"
        )
    connection.commit()


def insert_annotation(
    connection: sqlite3.Connection,
    *,
    photo_id: str,
    caption: str,
    tags: Iterable[str],
    facets: PhotoFacets,
    visible_text: str,
    model_provider: str,
    model_name: str,
    prompt_version: str,
    created_at: str,
    recognized_subjects: Iterable[RecognizedSubject] = (),
) -> int:
    normalized_tags = list(tags)
    serialized_subjects = [
        {"name": subject.name, "kind": subject.kind} for subject in recognized_subjects
    ]
    index_terms = [
        *normalized_tags,
        *facet_search_terms(facets),
        *(subject["name"] for subject in serialized_subjects),
    ]
    with connection:
        cursor = connection.execute(
            """
            INSERT INTO photo_annotations (
                photo_id, caption, tags_json, facets_json, visible_text, recognized_subjects_json,
                model_provider, model_name, prompt_version, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                photo_id, caption, json.dumps(normalized_tags, ensure_ascii=False),
                json.dumps(facets_as_dict(facets), ensure_ascii=False), visible_text,
                json.dumps(serialized_subjects, ensure_ascii=False),
                model_provider, model_name, prompt_version, created_at,
            ),
        )
        annotation_id = int(cursor.lastrowid)
        # FTS5 photo_id is unindexed. Avoid scanning it on every first annotation.
        if connection.execute(
            "SELECT 1 FROM photo_annotations WHERE photo_id = ? AND id < ? LIMIT 1",
            (photo_id, annotation_id),
        ).fetchone():
            connection.execute("DELETE FROM photo_search WHERE photo_id = ?", (photo_id,))
        connection.execute(
            "INSERT INTO photo_search(photo_id, caption, tags, visible_text) VALUES (?, ?, ?, ?)",
            (photo_id, caption, " ".join(index_terms), visible_text),
        )
    return annotation_id


def search(connection: sqlite3.Connection, query: str, limit: int = 20) -> list[SearchResult]:
    normalized_query = query.strip()
    if not normalized_query:
        raise ValueError("搜索词不能为空")
    if limit < 1:
        raise ValueError("limit 必须大于 0")

    escaped = normalized_query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
    tokens = (token.replace('"', '""') for token in normalized_query.split())
    fts = " AND ".join(f'"{token}"' for token in tokens)
    # Seek once per asset using (photo_id, id DESC), then expand only matching, live paths.
    rows = connection.execute(
        r"""
        SELECT a.*, l.path
        FROM photo_assets p
        JOIN photo_annotations a ON a.id = (
            SELECT id FROM photo_annotations WHERE photo_id = p.id ORDER BY id DESC LIMIT 1
        )
        CROSS JOIN photo_locations l ON l.photo_id = a.photo_id AND l.present = 1
        WHERE (
            a.caption LIKE ?1 ESCAPE '\'
            OR a.tags_json LIKE ?1 ESCAPE '\'
            OR a.facets_json LIKE ?1 ESCAPE '\'
            OR a.visible_text LIKE ?1 ESCAPE '\'
            OR a.recognized_subjects_json LIKE ?1 ESCAPE '\'
            OR a.photo_id IN (SELECT photo_id FROM photo_search WHERE photo_search MATCH ?2)
        )
        ORDER BY a.id DESC, l.path
        LIMIT ?3
        """,
        (f"%{escaped}%", fts, limit),
    )
    return [
        SearchResult(
            photo_id=row["photo_id"],
            path=row["path"],
            caption=row["caption"],
            tags=tuple(json.loads(row["tags_json"])),
            facets=json.loads(row["facets_json"]),
            visible_text=row["visible_text"],
            recognized_subjects=tuple(json.loads(row["recognized_subjects_json"])),
            model_provider=row["model_provider"],
            model_name=row["model_name"],
            prompt_version=row["prompt_version"],
            annotated_at=row["created_at"],
        )
        for row in rows
    ]
