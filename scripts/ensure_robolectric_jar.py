#!/usr/bin/env python3
"""Ensure the pinned Robolectric Android 15 jar is cached and SHA-512 verified."""

from __future__ import annotations

import hashlib
import os
from pathlib import Path
import time
import urllib.error
import urllib.request

ARTIFACT_DIR = (
    Path.home()
    / ".m2"
    / "repository"
    / "org"
    / "robolectric"
    / "android-all-instrumented"
    / "15-robolectric-12650502-i7"
)
JAR_NAME = "android-all-instrumented-15-robolectric-12650502-i7.jar"
URLS = (
    "https://maven-central.storage-download.googleapis.com/maven2/org/robolectric/"
    f"android-all-instrumented/15-robolectric-12650502-i7/{JAR_NAME}",
    "https://repo1.maven.org/maven2/org/robolectric/android-all-instrumented/"
    f"15-robolectric-12650502-i7/{JAR_NAME}",
)
EXPECTED_SHA512 = (
    "87bdd0341838f5f630e1ff412ab29cb2f06e0f8cb7751f14679d11b4ee608487"
    "3001f8f6a8581ae6e139fa7c9a654b632412827430f984ebecc3c2588674f7e7"
)


def sha512_file(path: Path) -> str:
    digest = hashlib.sha512()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def download_verified(target: Path, attempts: int = 6) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    staging = target.with_suffix(".jar.tmp")
    last_error: Exception | None = None
    for attempt in range(1, attempts + 1):
        url = URLS[(attempt - 1) % len(URLS)]
        try:
            with urllib.request.urlopen(url, timeout=120) as response, staging.open("wb") as out:
                while chunk := response.read(1 << 20):
                    out.write(chunk)
            actual = sha512_file(staging)
            if actual != EXPECTED_SHA512:
                raise RuntimeError(f"SHA-512 mismatch from {url}: got {actual}, want {EXPECTED_SHA512}")
            os.replace(staging, target)
            return
        except (urllib.error.URLError, TimeoutError, RuntimeError) as error:
            last_error = error
            staging.unlink(missing_ok=True)
            if attempt < attempts:
                time.sleep(min(30, 5 * attempt))
    raise SystemExit(f"Failed to download Robolectric jar after {attempts} attempts: {last_error}")


def main() -> None:
    jar = ARTIFACT_DIR / JAR_NAME
    if jar.is_file() and sha512_file(jar) == EXPECTED_SHA512:
        print(f"Robolectric jar already verified: {jar}")
        return
    download_verified(jar)
    print(f"Downloaded and verified Robolectric jar: {jar}")


if __name__ == "__main__":
    main()
