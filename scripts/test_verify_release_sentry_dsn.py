#!/usr/bin/env python3
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from verify_release_sentry_dsn import count_dsn_shaped_strings, main

# Built at run time so no DSN-shaped literal is stored in the repository.
FAKE_DSN = ("https://" + "0123456789abcdef" * 2 + "@o0.ingest.example.invalid/42").encode()
LOOKALIKES = (
    b"https://pomodorough.egigoka.me/api/v1",
    b"https://user@example.invalid/42",
    b"https://0123456789abcde@example.invalid/42",
    b"https://" + b"0123456789abcdef" * 2 + b"@example.invalid/project",
    b"http://" + b"0123456789abcdef" * 2 + b"@example.invalid/42",
)


class ReleaseSentryDsnTests(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def archive(self, name: str, members: dict[str, bytes]) -> Path:
        path = self.root / name
        with ZipFile(path, "w", compression=ZIP_DEFLATED) as target:
            for member, payload in members.items():
                target.writestr(member, payload)
        return path

    def check(self, configured: str, *artifacts: Path) -> tuple[int, str]:
        output = io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            try:
                code = main(["--sentry-dsn-configured", configured, *map(str, artifacts)])
            except SystemExit as exit_request:
                code = exit_request.code
        return code, output.getvalue()

    def test_counts_dsn_inside_compressed_members_only_by_shape(self) -> None:
        carrying = self.archive("carrying.apk", {
            "classes.dex": b"\0" * 64 + FAKE_DSN + b"\0" * 64,
            "resources.arsc": b"\0".join(LOOKALIKES),
        })
        lookalikes = self.archive("lookalikes.apk", {"classes.dex": b"\0".join(LOOKALIKES)})

        self.assertEqual(count_dsn_shaped_strings(carrying), (1, 2))
        self.assertEqual(count_dsn_shaped_strings(lookalikes), (0, 1))

    def test_configured_secret_passes_when_every_artifact_carries_dsn(self) -> None:
        apk = self.archive("release.apk", {"classes.dex": FAKE_DSN})
        aab = self.archive("release.aab", {"base/dex/classes.dex": FAKE_DSN})

        code, output = self.check("true", apk, aab)

        self.assertEqual(code, 0, output)
        self.assertIn("release.apk: DSN-shaped strings: 1 in 1 archive members", output)
        self.assertIn("release.aab: DSN-shaped strings: 1 in 1 archive members", output)
        self.assertNotIn(FAKE_DSN.decode(), output)
        self.assertNotIn("0123456789abcdef", output)

    def test_configured_secret_fails_when_any_artifact_lacks_dsn(self) -> None:
        carrying = self.archive("carrying.apk", {"classes.dex": FAKE_DSN})
        empty = self.archive("empty.aab", {"base/dex/classes.dex": b"\0".join(LOOKALIKES)})

        for artifacts in ((empty,), (carrying, empty), (empty, carrying)):
            with self.subTest(artifacts=[artifact.name for artifact in artifacts]):
                code, output = self.check("true", *artifacts)
                self.assertEqual(code, 1, output)
                self.assertIn("no DSN-shaped string is in: empty.aab.", output)
                self.assertNotIn("0123456789abcdef", output)

    def test_unconfigured_secret_reports_and_passes(self) -> None:
        empty = self.archive("empty.apk", {"classes.dex": b"dex"})

        code, output = self.check("false", empty)

        self.assertEqual(code, 0, output)
        self.assertIn("Sentry DSN secret configured: false", output)
        self.assertIn("empty.apk: DSN-shaped strings: 0 in 1 archive members", output)
        self.assertIn("the secret is not configured", output)

    def test_unknown_configuration_value_fails_closed(self) -> None:
        carrying = self.archive("carrying.apk", {"classes.dex": FAKE_DSN})

        for configured in ("", "True", "1", "yes"):
            with self.subTest(configured=configured):
                code, _ = self.check(configured, carrying)
                self.assertNotIn(code, (0, None))

    def test_unreadable_artifact_fails_even_without_configured_secret(self) -> None:
        not_an_archive = self.root / "broken.apk"
        not_an_archive.write_bytes(FAKE_DSN)

        for artifact in (not_an_archive, self.root / "missing.apk"):
            for configured in ("true", "false"):
                with self.subTest(artifact=artifact.name, configured=configured):
                    code, output = self.check(configured, artifact)
                    self.assertEqual(code, 1, output)
                    self.assertIn("Cannot read release artifact", output)
                    self.assertNotIn("0123456789abcdef", output)


if __name__ == "__main__":
    unittest.main()
