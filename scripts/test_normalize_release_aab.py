from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

from normalize_release_aab import METADATA_PATH, normalize


def _write_aab(path: Path, metadata: object) -> None:
    with ZipFile(path, "w") as archive:
        archive.writestr(METADATA_PATH, json.dumps(metadata))
        archive.writestr("base/dex/classes.dex", b"dex")


class NormalizeReleaseAabTest(unittest.TestCase):
    def test_zeroes_legacy_compilation_build_time(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            aab = Path(directory) / "app-release.aab"
            _write_aab(aab, {"version": "8.9.0", "compilation": {"buildTimeNs": 987654321}})
            normalize(aab)
            with ZipFile(aab, "r") as archive:
                parsed = json.loads(archive.read(METADATA_PATH))
            self.assertEqual(parsed["compilation"]["buildTimeNs"], 0)

    def test_accepts_r8_95_metadata_without_compilation_block(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            aab = Path(directory) / "app-release.aab"
            original = {"version": "9.5.29", "dexFiles": [{"sizeInBytes": 123}]}
            _write_aab(aab, original)
            before = aab.read_bytes()
            normalize(aab)
            self.assertEqual(aab.read_bytes(), before)

    def test_rejects_malformed_r8_metadata(self) -> None:
        cases = [
            {"version": "8.9.0", "compilation": {"buildTimeNs": "not-an-int"}},
            {"version": "8.9.0", "compilation": {}},
            {"dexFiles": []},
            [],
        ]
        for payload in cases:
            with tempfile.TemporaryDirectory() as directory:
                aab = Path(directory) / "app-release.aab"
                _write_aab(aab, payload)
                with self.assertRaises(SystemExit):
                    normalize(aab)


if __name__ == "__main__":
    unittest.main()
