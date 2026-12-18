#!/usr/bin/env python3
"""Offline structural regression checks for the supplied SketchBook 3.7.5 DB fixtures."""
from pathlib import Path
import sqlite3
import sys

ROOT = Path(__file__).resolve().parents[2]
ORIGINAL = ROOT / "brushes_original.sqlite3"
PATCHED = ROOT / "brushes_Z1_test.sqlite3"
REQUIRED = {"Brush", "BrushFactoryDefaults", "BrushSet", "Brush_BrushSet_Map", "BrushFavorites"}


def open_db(path):
    db = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
    result = db.execute("PRAGMA integrity_check").fetchone()[0]
    assert result == "ok", f"{path.name}: integrity_check={result}"
    tables = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    assert REQUIRED <= tables, f"{path.name}: missing tables {REQUIRED - tables}"
    return db


def main():
    assert ORIGINAL.is_file() and PATCHED.is_file(), (
        "Place brushes_original.sqlite3 and brushes_Z1_test.sqlite3 beside the project folder "
        "in /mnt/data before running this local fixture test."
    )
    base, test = open_db(ORIGINAL), open_db(PATCHED)
    try:
        counts = {t: base.execute(f"SELECT COUNT(*) FROM `{t}`").fetchone()[0] for t in REQUIRED}
        expected = {"Brush": 172, "BrushFactoryDefaults": 172, "BrushSet": 8, "Brush_BrushSet_Map": 172}
        for table, count in expected.items():
            assert counts[table] == count, f"Original fixture {table}: expected {count}, got {counts[table]}"
        uuid_base = {r[0] for r in base.execute("SELECT uuid FROM Brush")}
        uuid_test = {r[0] for r in test.execute("SELECT uuid FROM Brush")}
        added = uuid_test - uuid_base
        assert len(added) == 1, f"Expected exactly one added Z1 brush, got {len(added)}"
        uuid = next(iter(added))
        row = test.execute("SELECT internalName, textureType, length(thumbnail), length(thumbnail2x) FROM Brush WHERE uuid=?", (uuid,)).fetchone()
        assert row == ("Z1", 1, 1247, 4256), f"Unexpected Z1 active row: {row}"
        factory = test.execute("SELECT internalName, textureType, length(texture) FROM BrushFactoryDefaults WHERE uuid=?", (uuid,)).fetchone()
        assert factory == ("Z1", 1, 87555), f"Unexpected Z1 factory row: {factory}"
        map_count = test.execute("SELECT COUNT(*) FROM Brush_BrushSet_Map WHERE brushUUID=?", (uuid,)).fetchone()[0]
        assert map_count == 1, f"Expected one brush-set mapping, got {map_count}"
        print("PASS: original DB integrity/schema/counts verified")
        print(f"PASS: Z1 fixture adds UUID {uuid} with matching active/factory rows and one set mapping")
        print("NOTE: This verifies supplied fixture files only; it does not prove SketchBook loads Z1 on a tablet.")
    finally:
        base.close(); test.close()

if __name__ == "__main__":
    main()
