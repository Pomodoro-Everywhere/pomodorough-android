#!/usr/bin/env python3
"""Fail a release whose packaged artifacts lack the configured Sentry DSN.

The release build bakes the DSN into BuildConfig. A workflow that loses the
secret on the way still builds and publishes, and the app then never starts
Sentry. This check fails when the secret is configured but a release artifact
holds no DSN-shaped string (https://<key>@<host>/<project id>).

The check receives only whether the secret is configured, never the secret.
It prints counts only; matched text is never printed.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path
from zipfile import BadZipFile, ZipFile

DSN_SHAPE = re.compile(
    rb"https://[0-9a-f]{16,64}(?::[0-9a-f]{16,64})?@[A-Za-z0-9.-]+(?::[0-9]{1,5})?"
    rb"(?:/[A-Za-z0-9._-]+)*/[0-9]+"
)


def count_dsn_shaped_strings(artifact: Path) -> tuple[int, int]:
    """Return the DSN-shaped string count and the member count of one archive."""
    with ZipFile(artifact) as archive:
        members = archive.infolist()
        found = sum(len(DSN_SHAPE.findall(archive.read(member))) for member in members)
    return found, len(members)


def artifacts_without_dsn(artifacts: list[Path]) -> list[Path]:
    missing = []
    for artifact in artifacts:
        found, members = count_dsn_shaped_strings(artifact)
        print(f"{artifact.name}: DSN-shaped strings: {found} in {members} archive members")
        if found == 0:
            missing.append(artifact)
    return missing


def parse_arguments(arguments: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    # Only the exact words pass: an empty or mistyped workflow expression must
    # stop the release instead of reading as "not configured".
    parser.add_argument("--sentry-dsn-configured", required=True, choices=("true", "false"))
    parser.add_argument("artifacts", type=Path, nargs="+")
    return parser.parse_args(arguments)


def main(arguments: list[str]) -> int:
    args = parse_arguments(arguments)
    print(f"Sentry DSN secret configured: {args.sentry_dsn_configured}")
    try:
        missing = artifacts_without_dsn(args.artifacts)
    except (OSError, BadZipFile) as error:
        print(f"Cannot read release artifact: {error}", file=sys.stderr)
        return 1
    if args.sentry_dsn_configured == "false":
        print("Sentry DSN check passed: the secret is not configured, so this release ships without Sentry")
        return 0
    if missing:
        names = ", ".join(artifact.name for artifact in missing)
        print(
            f"Sentry DSN secret is configured but no DSN-shaped string is in: {names}. "
            "The released app would never start Sentry. Check that release.yml passes "
            "SENTRY_DSN to ci.yml and that ci.yml declares it under workflow_call.",
            file=sys.stderr,
        )
        return 1
    print("Sentry DSN check passed: every release artifact carries a DSN-shaped string")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
