from pathlib import Path
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
import textwrap
import unittest
from zipfile import ZipFile


RELEASE_WORKFLOW = Path(__file__).parents[1] / ".github" / "workflows" / "release.yml"
CI_WORKFLOW = RELEASE_WORKFLOW.with_name("ci.yml")
DSN_CHECK_SCRIPT = Path(__file__).with_name("verify_release_sentry_dsn.py")
DSN_CHECK_STEP = "      - name: Verify Sentry DSN in release artifacts\n"
# Built at run time so no DSN-shaped literal is stored in the repository.
FAKE_DSN = ("https://" + "0123456789abcdef" * 2 + "@o0.ingest.example.invalid/42").encode()
SECRET_READ = re.compile(r"\bsecrets\.([A-Za-z_][A-Za-z0-9_]*)")
VERIFY_CALL = "\n          verify_release_assets\n"
ASSETS = (
    "pomodorough-v1.2.3-release-unsigned.apk",
    "pomodorough-v1.2.3-release-unsigned.aab",
    "pomodorough-android.spdx.json",
    "SHA256SUMS.txt",
)
FAKE_GH = r'''
import os
from pathlib import Path
import shutil
import sys
import time

root = Path(os.environ["RUNNER_TEMP"])
args = sys.argv[1:]
with (root / "commands").open("a") as output:
    output.write(" ".join(args) + "\n")
if args[:2] == ["release", "view"]:
    if "isDraft" in args:
        if os.environ["RELEASE_STATE"] == "missing":
            sys.exit(1)
        print(os.environ["RELEASE_STATE"])
    elif "assets" in args:
        if os.environ["RELEASE_STATE"] != "missing":
            for asset in sorted((root / "remote").iterdir()):
                if asset.is_file():
                    print(asset.name)
elif args[:2] == ["release", "download"]:
    destination = Path(args[args.index("--dir") + 1])
    destination.mkdir(parents=True, exist_ok=True)
    for asset in (root / "remote").iterdir():
        if asset.is_file():
            shutil.copy(asset, destination / asset.name)
elif args[:2] == ["release", "delete-asset"]:
    tag = args[2]
    asset = args[3]
    assert tag == os.environ.get("GITHUB_REF_NAME", tag)
    assert args[4:] == ["--repo", "test/android", "--yes"]
    (root / "remote" / asset).unlink(missing_ok=True)
elif args[:2] == ["release", "upload"]:
    tag = args[2]
    assert tag == os.environ.get("GITHUB_REF_NAME", tag)
    repo_index = args.index("--repo")
    assert args[repo_index:] == ["--repo", "test/android"]
    for pattern in args[3:repo_index]:
        source = Path(pattern)
        if not source.is_absolute():
            source = Path.cwd() / pattern
        if any(char in pattern for char in "*?[]"):
            candidates = sorted(source.parent.glob(source.name))
        else:
            candidates = [source]
        for candidate in candidates:
            shutil.copy(candidate, root / "remote" / candidate.name)
elif args[:2] == ["attestation", "verify"]:
    asset = args[2]
    assert args[3:] == ["--repo", "test/android"]
    (root / (asset + ".started")).touch()
    deadline = time.monotonic() + 10
    while len(list(root.glob("*.started"))) < 4:
        if time.monotonic() > deadline:
            sys.exit("Attestation checks did not overlap")
        time.sleep(0.01)
    failed = asset in os.environ.get("FAIL_ASSET", "").split(",")
    if not failed:
        time.sleep(0.1)
    (root / (asset + ".finished")).touch()
    if failed:
        sys.exit(int(os.environ.get("FAIL_CODE", "1")))
elif args[:2] == ["release", "edit"]:
    assert len(list(root.glob("*.finished"))) == 4, "Published before checks finished"
    (root / "published").touch()
elif args[:2] == ["api", "--method"]:
    print("Release notes")
elif args[:2] == ["release", "create"]:
    pass
else:
    sys.exit("Unexpected gh command: " + repr(args))
'''
FAKE_GH_QUEUED = r'''
import os
from pathlib import Path
import sys
import time

root = Path(os.environ["RUNNER_TEMP"])
args = sys.argv[1:]
with (root / "commands").open("a") as output:
    output.write(" ".join(args) + "\n")
assert args[:2] == ["attestation", "verify"]
asset = args[2]
assert args[3:] == ["--repo", "test/android"]
(root / (asset + ".started")).touch()
deadline = time.monotonic() + 10
while len(list(root.glob("*.started"))) < 4:
    if time.monotonic() > deadline:
        sys.exit("Queued attestation checks did not overlap")
    time.sleep(0.01)
failed = asset in os.environ.get("FAIL_ASSET", "").split(",")
if not failed:
    time.sleep(0.2)
(root / (asset + ".finished")).touch()
if failed:
    sys.exit(int(os.environ.get("FAIL_CODE", "1")))
'''


class ReleaseExecutionTests(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.remote = self.root / "remote"
        self.remote.mkdir()
        self.dist = self.root / "dist"
        self.dist.mkdir()
        for asset in ASSETS[:-1]:
            (self.remote / asset).write_text(asset, encoding="utf-8")
        self.write_manifest()
        for asset in ASSETS:
            (self.dist / asset).write_bytes((self.remote / asset).read_bytes())
        gh = self.root / "gh"
        gh.write_text(f"#!{sys.executable}\n" + FAKE_GH, encoding="utf-8")
        gh.chmod(0o755)
        workflow = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        publication = workflow.split("      - name: Publish GitHub release", 1)[1]
        self.script = textwrap.dedent(publication.split("        run: |\n", 1)[1])
        self.env = dict(os.environ, PATH=f"{self.root}:{os.environ['PATH']}",
                        RUNNER_TEMP=str(self.root), GITHUB_REF_NAME="v1.2.3",
                        GITHUB_REPOSITORY="test/android", RELEASE_STATE="draft")

    def write_manifest(self, assets: tuple[str, ...] = ASSETS[:-1]) -> None:
        manifest = "".join(
            f"{hashlib.sha256((self.remote / asset).read_bytes()).hexdigest()}  {asset}\n"
            for asset in assets
        )
        (self.remote / "SHA256SUMS.txt").write_text(manifest, encoding="utf-8")

    def write_dist_manifest(self, assets: tuple[str, ...] = ASSETS[:-1]) -> None:
        manifest = "".join(
            f"{hashlib.sha256((self.dist / asset).read_bytes()).hexdigest()}  {asset}\n"
            for asset in assets
        )
        (self.dist / "SHA256SUMS.txt").write_text(manifest, encoding="utf-8")

    def run_publication(self, **environment: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["bash", "-c", self.script], cwd=self.root,
            env=self.env | environment, capture_output=True, text=True, timeout=20,
        )

    def test_all_checks_overlap_and_finish_before_publication(self) -> None:
        result = self.run_publication()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((self.root / "published").exists())
        self.assertEqual(len(list(self.root.glob("*.finished"))), 4)
        commands = (self.root / "commands").read_text(encoding="utf-8").splitlines()
        self.assertCountEqual(
            [command for command in commands if command.startswith("attestation verify")],
            [f"attestation verify {asset} --repo test/android" for asset in ASSETS],
        )

    def test_multiple_failures_still_wait_for_successful_peers(self) -> None:
        result = self.run_publication(FAIL_ASSET=",".join(ASSETS[:2]), FAIL_CODE="255")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.root / "published").exists())
        self.assertEqual(len(list(self.root.glob("*.finished"))), 4)

    def test_each_failed_check_blocks_publication_and_waits_for_peers(self) -> None:
        for asset in ASSETS:
            for code in ("1", "255"):
                with self.subTest(asset=asset, code=code):
                    for marker in self.root.glob("*.started"):
                        marker.unlink()
                    for marker in self.root.glob("*.finished"):
                        marker.unlink()
                    result = self.run_publication(FAIL_ASSET=asset, FAIL_CODE=code)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertFalse((self.root / "published").exists())
                    self.assertEqual(len(list(self.root.glob("*.finished"))), 4)

    def test_255_normalization_waits_for_queued_input(self) -> None:
        # A36: 4 assets with -P 4 never queue, so a 255 abort of queued
        # input is unproven. Run 5 assets through -P 4 with one 255
        # failure; normalization (|| exit 1) must let the queued check run.
        workflow = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        self.assertIn("|| exit 1", workflow)
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            gh = root / "gh"
            gh.write_text(f"#!{sys.executable}\n" + FAKE_GH_QUEUED, encoding="utf-8")
            gh.chmod(0o755)
            assets = ("queued-a.apk", "queued-b.aab", "queued-c.json",
                      "queued-d.txt", "queued-e.txt")
            script = (
                "printf '%s\\0' " + " ".join(assets) +
                " | xargs -0 -n 1 -P 4 bash -c "
                "'gh attestation verify \"$1\" --repo \"$GITHUB_REPOSITORY\" || exit 1' _"
            )
            env = dict(os.environ, PATH=f"{root}:{os.environ['PATH']}",
                       RUNNER_TEMP=str(root), GITHUB_REPOSITORY="test/android",
                       FAIL_ASSET=assets[0], FAIL_CODE="255")
            result = subprocess.run(
                ["bash", "-c", script], cwd=root,
                env=env, capture_output=True, text=True, timeout=20,
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(len(list(root.glob("*.started"))), 5)
            self.assertEqual(len(list(root.glob("*.finished"))), 5)

    def test_draft_with_stale_assets_is_replaced_by_dist_payload(self) -> None:
        # A38: seed a fake draft with stale assets plus a real dist/
        # payload; assert per-asset delete plus upload args, and that the
        # stale inventory is gone after publication.
        for asset in list(self.remote.iterdir()):
            asset.unlink()
        for asset in list(self.dist.iterdir()):
            asset.unlink()
        stale = ("stale-old.apk", "legacy-notes.txt")
        for asset in stale:
            (self.remote / asset).write_text("stale", encoding="utf-8")
        for asset in ASSETS[:-1]:
            (self.dist / asset).write_text(asset, encoding="utf-8")
        self.write_dist_manifest()
        result = self.run_publication()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((self.root / "published").exists())
        commands = (self.root / "commands").read_text(encoding="utf-8").splitlines()
        for asset in stale:
            self.assertIn(
                f"release delete-asset v1.2.3 {asset} --repo test/android --yes",
                commands,
            )
        upload = next(line for line in commands if line.startswith("release upload "))
        self.assertTrue(upload.startswith("release upload v1.2.3 "), upload)
        self.assertTrue(upload.endswith(" --repo test/android"), upload)
        for asset in ASSETS:
            self.assertIn(f"dist/{asset}", upload)
        self.assertCountEqual(
            sorted(asset.name for asset in self.remote.iterdir()),
            sorted(ASSETS),
        )
        for asset in ASSETS:
            self.assertEqual(
                (self.remote / asset).read_bytes(),
                (self.dist / asset).read_bytes(),
            )

    def test_already_published_release_only_verifies(self) -> None:
        result = self.run_publication(RELEASE_STATE="published")
        self.assertEqual(result.returncode, 0, result.stderr)
        commands = (self.root / "commands").read_text(encoding="utf-8")
        for mutation in ("release create", "release upload", "release edit"):
            self.assertNotIn(mutation, commands)
        self.assertEqual(len(list(self.root.glob("*.finished"))), 4)

    def test_missing_release_is_created_as_draft_then_verified(self) -> None:
        result = self.run_publication(RELEASE_STATE="missing")
        self.assertEqual(result.returncode, 0, result.stderr)
        commands = (self.root / "commands").read_text(encoding="utf-8")
        creation = next(line for line in commands.splitlines() if "release create" in line)
        self.assertIn("--draft", creation)
        self.assertTrue((self.root / "published").exists())

    def test_already_published_attestation_failure_is_not_success(self) -> None:
        result = self.run_publication(RELEASE_STATE="published", FAIL_ASSET=ASSETS[-1])
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(len(list(self.root.glob("*.finished"))), 4)

    def assert_rejected_before_attestation(self) -> None:
        result = self.run_publication()
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(list(self.root.glob("*.started")))
        self.assertFalse((self.root / "published").exists())

    def test_checksum_corruption_blocks_publication(self) -> None:
        (self.dist / ASSETS[0]).write_text("corrupt", encoding="utf-8")
        self.assert_rejected_before_attestation()

    def test_unexpected_inventory_blocks_publication(self) -> None:
        (self.dist / "unexpected.txt").touch()
        self.assert_rejected_before_attestation()

    def test_missing_inventory_blocks_publication(self) -> None:
        (self.dist / ASSETS[0]).unlink()
        self.assert_rejected_before_attestation()

    def test_incomplete_manifest_blocks_publication(self) -> None:
        self.write_dist_manifest(ASSETS[:1])
        self.assert_rejected_before_attestation()

    def test_duplicate_manifest_entry_blocks_publication(self) -> None:
        self.write_dist_manifest(ASSETS[:-1] + ASSETS[:1])
        self.assert_rejected_before_attestation()


def verifies_draft_before_publication(workflow: str) -> bool:
    publication = workflow.split("      - name: Publish GitHub release", 1)[1]
    upload_index = publication.rfind("          gh release upload")
    verify_index = publication.find(VERIFY_CALL, upload_index)
    publish_index = publication.find("\n          gh release edit ", upload_index)

    return 0 <= upload_index < verify_index < publish_index


class ReleaseWorkflowTests(unittest.TestCase):
    def test_release_validation_executes_publication_tests(self) -> None:
        workflow = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        validation = workflow.split("  validate-release:", 1)[1].split("\n  ci:", 1)[0]
        self.assertIn("python3 -m unittest scripts/test_release_workflow.py -v", validation)
        self.assertIn("\n    needs: validate-release\n", workflow)
        self.assertIn("\n    needs: ci\n", workflow)

    def test_attestation_concurrency_is_bounded(self) -> None:
        workflow = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        self.assertIn('printf \'%s\\0\' "${expected_release_assets[@]}"', workflow)
        self.assertIn("xargs -0 -n 1 -P 4 bash -c", workflow)
        # A36: normalize exit 255 so xargs does not stop queued checks.
        self.assertIn("|| exit 1", workflow)

    def test_release_is_verified_before_publication(self) -> None:
        workflow = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        self.assertTrue(verifies_draft_before_publication(workflow))

    def test_already_published_verification_cannot_mask_missing_draft_verification(self) -> None:
        workflow = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        prefix, separator, suffix = workflow.rpartition(VERIFY_CALL)
        self.assertEqual(separator, VERIFY_CALL)

        mutated = prefix + "\n" + suffix
        self.assertFalse(verifies_draft_before_publication(mutated))


def job_blocks(workflow: str) -> dict[str, str]:
    jobs = re.split(r"(?m)^(?=\S)", workflow.split("\njobs:\n", 1)[1])[0]
    return {
        match[1]: match[2]
        for match in re.finditer(r"(?ms)^  ([\w-]+):\n(.*?)(?=^  [\w-]+:|\Z)", jobs)
    }


def nested_keys(block: str, indent: str, key: str) -> set[str]:
    match = re.search(rf"(?m)^{indent}{key}:\n((?:{indent}  .*\n|[ \t]*\n)*)", block)
    if match is None:
        return set()
    return set(re.findall(rf"(?m)^{indent}  ([\w-]+):", match[1]))


def secret_passing_defects(workflows: dict[str, str]) -> list[str]:
    """List secrets a called workflow reads but does not declare, or a caller does not pass.

    A workflow started through workflow_call sees a secret only when it
    declares the secret and the calling job passes it by name. `secrets:
    inherit` counts as not passed: it would hand every repository secret to
    the called workflow.
    """
    defects = []
    for name, workflow in workflows.items():
        call = re.search(r"(?ms)^  workflow_call:\n(.*?)(?=^ {0,2}\S|\Z)", workflow)
        if call is None:
            continue
        reads = set(SECRET_READ.findall(workflow)) - {"GITHUB_TOKEN"}
        declared = nested_keys(call[1], "    ", "secrets")
        defects += [f"{name} reads secrets.{secret} without declaring it under workflow_call"
                    for secret in sorted(reads - declared)]
        for caller, caller_workflow in workflows.items():
            for job, block in job_blocks(caller_workflow).items():
                if f"    uses: ./.github/workflows/{name}\n" not in block:
                    continue
                passed = nested_keys(block, "    ", "secrets")
                defects += [f"{caller} job {job} does not pass {secret} to {name}"
                            for secret in sorted(reads - passed)]
    return defects


def release_workflows() -> dict[str, str]:
    return {
        path.name: path.read_text(encoding="utf-8")
        for path in sorted(RELEASE_WORKFLOW.parent.glob("*.y*ml"))
    }


class ReleaseSecretPassingTests(unittest.TestCase):
    PASSED = "    secrets:\n      SENTRY_DSN: ${{ secrets.SENTRY_DSN }}\n"
    DECLARED = "    secrets:\n      SENTRY_DSN:\n"

    def test_release_passes_sentry_dsn_to_called_ci(self) -> None:
        release = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        callers = [block for block in job_blocks(release).values()
                   if "    uses: ./.github/workflows/ci.yml\n" in block]
        self.assertEqual(len(callers), 1)
        self.assertIn(self.PASSED, callers[0])
        self.assertNotIn("secrets: inherit", release)

    def test_called_ci_declares_optional_sentry_dsn_and_bakes_it_into_tagged_builds(self) -> None:
        ci = CI_WORKFLOW.read_text(encoding="utf-8")
        call = ci.split("  workflow_call:\n", 1)[1].split("\npermissions:", 1)[0]
        declaration = call.split(self.DECLARED, 1)
        self.assertEqual(len(declaration), 2, "ci.yml must declare SENTRY_DSN under workflow_call")
        # Optional: a repository without the secret still releases, without Sentry.
        self.assertIn("        required: false\n", declaration[1])
        self.assertIn(
            "          POMODOROUGH_SENTRY_DSN: ${{ startsWith(github.ref, 'refs/tags/v')"
            " && secrets.SENTRY_DSN || '' }}\n",
            job_blocks(ci)["package-release"],
        )

    def test_every_called_workflow_secret_is_declared_and_passed(self) -> None:
        workflows = release_workflows()
        # Guard against a vacuous pass: the scan must see the DSN read.
        self.assertIn("SENTRY_DSN", SECRET_READ.findall(workflows["ci.yml"]))
        self.assertEqual(secret_passing_defects(workflows), [])

    def test_lost_secret_declaration_or_pass_is_detected(self) -> None:
        workflows = release_workflows()
        release, ci = workflows["release.yml"], workflows["ci.yml"]
        not_passed = ["release.yml job ci does not pass SENTRY_DSN to ci.yml"]
        mutations = (
            ("release.yml", release.replace(self.PASSED, ""), not_passed),
            ("release.yml", release.replace(self.PASSED, "    secrets: inherit\n"), not_passed),
            ("ci.yml", ci.replace(self.DECLARED, "    secrets:\n      OTHER:\n"),
             ["ci.yml reads secrets.SENTRY_DSN without declaring it under workflow_call"]),
        )
        for name, mutated, expected in mutations:
            with self.subTest(name=name, expected=expected):
                self.assertNotEqual(mutated, workflows[name])
                self.assertEqual(secret_passing_defects(workflows | {name: mutated}), expected)


def sentry_dsn_check_step(workflow: str) -> str:
    release = job_blocks(workflow)["release"]
    return release.split(DSN_CHECK_STEP, 1)[1].split("\n      - name:", 1)[0]


class ReleaseSentryDsnCheckTests(unittest.TestCase):
    def test_check_runs_on_built_artifacts_before_attestation_and_publication(self) -> None:
        release = job_blocks(RELEASE_WORKFLOW.read_text(encoding="utf-8"))["release"]
        self.assertIn("    needs: ci\n", release)
        self.assertEqual(release.count(DSN_CHECK_STEP), 1)
        order = [release.index(step) for step in (
            "      - name: Check out repository for SBOM\n",
            "      - name: Download release bundle\n",
            DSN_CHECK_STEP,
            "      - name: Attest artifact provenance\n",
            "      - name: Publish GitHub release\n",
        )]
        self.assertEqual(order, sorted(order))

    def test_check_cannot_be_skipped_and_never_holds_the_dsn(self) -> None:
        workflow = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        release = job_blocks(workflow)["release"]
        self.assertIn(DSN_CHECK_STEP, release)
        step = sentry_dsn_check_step(workflow)
        self.assertNotRegex(release, r"(?m)^    (?:if|continue-on-error):")
        self.assertNotRegex(step, r"(?m)^        (?:if|continue-on-error):")
        self.assertNotIn("|| true", step)
        # The publishing job learns only whether the secret exists. It reads
        # that itself, so a ci job that stops passing the secret is caught.
        self.assertNotIn("${{ secrets.SENTRY_DSN }}", release)
        self.assertIn("          SENTRY_DSN_CONFIGURED: ${{ secrets.SENTRY_DSN != '' }}\n", step)
        self.assertIn('--sentry-dsn-configured "$SENTRY_DSN_CONFIGURED"', step)
        for extension in ("apk", "aab"):
            self.assertIn(
                f'"dist/pomodorough-${{GITHUB_REF_NAME}}-release-unsigned.{extension}"', step
            )


class ReleaseSentryDsnCheckExecutionTests(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        (self.root / "dist").mkdir()
        (self.root / "scripts").mkdir()
        shutil.copy(DSN_CHECK_SCRIPT, self.root / "scripts")
        python = self.root / "python3"
        python.write_text(f'#!/bin/sh\nexec "{sys.executable}" "$@"\n', encoding="utf-8")
        python.chmod(0o755)
        workflow = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        self.assertIn(DSN_CHECK_STEP, workflow)
        step = sentry_dsn_check_step(workflow)
        self.script = textwrap.dedent(step.split("        run: |\n", 1)[1])

    def package(self, apk_payload: bytes, aab_payload: bytes) -> None:
        members = (("apk", "classes.dex", apk_payload), ("aab", "base/dex/classes.dex", aab_payload))
        for extension, member, payload in members:
            artifact = self.root / "dist" / f"pomodorough-v1.2.3-release-unsigned.{extension}"
            with ZipFile(artifact, "w") as archive:
                archive.writestr(member, payload)

    def run_check(self, configured: str) -> subprocess.CompletedProcess[str]:
        env = dict(os.environ, PATH=f"{self.root}:{os.environ['PATH']}",
                   GITHUB_REF_NAME="v1.2.3", SENTRY_DSN_CONFIGURED=configured)
        return subprocess.run(["bash", "-c", self.script], cwd=self.root, env=env,
                              capture_output=True, text=True, timeout=20)

    def test_configured_secret_with_dsn_in_both_artifacts_passes_without_printing_it(self) -> None:
        self.package(FAKE_DSN, FAKE_DSN)
        result = self.run_check("true")
        self.assertEqual(result.returncode, 0, result.stderr)
        for extension in ("apk", "aab"):
            self.assertIn(
                f"pomodorough-v1.2.3-release-unsigned.{extension}: DSN-shaped strings: 1 in 1",
                result.stdout,
            )
        self.assertNotIn("0123456789abcdef", result.stdout + result.stderr)

    def test_configured_secret_blocks_release_when_an_artifact_lacks_dsn(self) -> None:
        for apk_payload, aab_payload in ((b"dex", b"dex"), (FAKE_DSN, b"dex"), (b"dex", FAKE_DSN)):
            with self.subTest(apk=apk_payload == FAKE_DSN, aab=aab_payload == FAKE_DSN):
                self.package(apk_payload, aab_payload)
                result = self.run_check("true")
                self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                self.assertIn("no DSN-shaped string is in:", result.stderr)

    def test_unconfigured_secret_says_so_and_passes(self) -> None:
        self.package(b"dex", b"dex")
        result = self.run_check("false")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("the secret is not configured", result.stdout)

    def test_missing_artifact_or_unknown_configuration_blocks_release(self) -> None:
        self.package(FAKE_DSN, FAKE_DSN)
        self.assertNotEqual(self.run_check("").returncode, 0)
        (self.root / "dist" / "pomodorough-v1.2.3-release-unsigned.aab").unlink()
        for configured in ("true", "false"):
            with self.subTest(configured=configured):
                self.assertNotEqual(self.run_check(configured).returncode, 0)


if __name__ == "__main__":
    unittest.main()
