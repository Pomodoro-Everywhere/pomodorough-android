from __future__ import annotations

import hashlib
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).parents[1]
CI_WORKFLOW = ROOT / ".github" / "workflows" / "ci.yml"
RELEASE_WORKFLOW = ROOT / ".github" / "workflows" / "release.yml"
BUILD_FILE = ROOT / "app" / "build.gradle.kts"
PROGUARD_FILE = ROOT / "app" / "proguard-rules.pro"
SMOKE_SCRIPT = ROOT / ".github" / "scripts" / "smoke-packaged-release.sh"
INSTRUMENTED_SCRIPT = ROOT / ".github" / "scripts" / "run-instrumented-tests.sh"
RELEASE_IROH_SOURCE = ROOT / "app" / "src" / "androidTest" / "java" / "me" / "egigoka" / "pomodorough" / "releaseiroh" / "ReleaseIrohSmokeInstrumentation.java"
PROVENANCE_SCRIPT = ROOT / "scripts" / "verify_shared_core_provenance.py"
CRASH_REPORTING_CONSENT_SOURCE = ROOT / "app" / "src" / "main" / "java" / "me" / "egigoka" / "pomodorough" / "crash" / "CrashReportingConsent.kt"
EMULATOR_RUNNER_SCRIPT = ROOT / ".github" / "scripts" / "run-android-emulator.py"
CORE_PINS = ROOT / "app" / "src" / "main" / "assets" / "shared_core.properties"
CORE_WASM = ROOT / "app" / "src" / "main" / "assets" / "pomodorough_core.wasm"
VALID_WASM = b"\0asm\x01\0\0\0"
DIFFERENT_VALID_WASM = VALID_WASM + b"\0\x01\0"


DEPENDENCY_LOCK = ROOT / "app" / "gradle.lockfile"


class CIWorkflowTests(unittest.TestCase):
    def test_chicory_dependencies_are_locked(self) -> None:
        lock = DEPENDENCY_LOCK.read_text(encoding="utf-8")
        self.assertIn("com.dylibso.chicory:runtime:1.7.5", lock)
        self.assertIn("com.dylibso.chicory:wasm:1.7.5", lock)
        compiler_lines = [line for line in lock.splitlines() if line.startswith("com.dylibso.chicory:compiler:1.7.5=")]
        self.assertEqual(len(compiler_lines), 1)
        self.assertNotIn("releaseRuntimeClasspath", compiler_lines[0])
        self.assertNotIn("debugRuntimeClasspath", compiler_lines[0])

    def test_pinned_shared_core_is_rebuilt_and_contract_verified(self) -> None:
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")

        pins = dict(
            line.split("=", 1)
            for line in CORE_PINS.read_text(encoding="utf-8").splitlines()
        )
        self.assertEqual(
            hashlib.sha256(CORE_WASM.read_bytes()).hexdigest(), pins["CORE_SHA256"]
        )
        self.assertIn(f'CORE_COMMIT: "{pins["CORE_COMMIT"]}"', workflow)
        self.assertIn(f'CORE_SHA256: "{pins["CORE_SHA256"]}"', workflow)
        self.assertIn("repository: Pomodoro-Everywhere/pomodorough-core", workflow)
        self.assertIn("ref: ${{ env.CORE_COMMIT }}", workflow)
        self.assertIn(
            "cargo +1.97.1 build --release --target wasm32-unknown-unknown --locked",
            workflow,
        )
        self.assertIn("canonicalize_wasm_artifact.py", workflow)
        self.assertIn("verify_wasm_artifact.py", workflow)
        self.assertIn('--sha256 "$CORE_SHA256"', workflow)
        self.assertIn("scripts/verify_shared_core_provenance.py", workflow)
        self.assertIn('"$rebuilt"', workflow)
        self.assertIn(
            'grep -Fx "CORE_COMMIT=$CORE_COMMIT" app/src/main/assets/shared_core.properties',
            workflow,
        )
        self.assertIn(
            'grep -Fx "CORE_SHA256=$CORE_SHA256" app/src/main/assets/shared_core.properties',
            workflow,
        )

    def test_provenance_rejects_different_valid_wasm(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            rebuilt = root / "rebuilt.wasm"
            embedded = root / "embedded.wasm"
            rebuilt.write_bytes(VALID_WASM)
            embedded.write_bytes(DIFFERENT_VALID_WASM)
            result = subprocess.run(
                [
                    sys.executable,
                    str(PROVENANCE_SCRIPT),
                    "--sha256",
                    hashlib.sha256(VALID_WASM).hexdigest(),
                    str(rebuilt),
                    str(embedded),
                ],
                capture_output=True,
                check=False,
                text=True,
            )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("differs from rebuild", result.stderr)


    def test_release_packages_contain_exact_shared_core(self) -> None:
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")
        self.assertIn("Verify shared core in unsigned release APK", workflow)
        self.assertIn("unzip -p \"$release_apk\" assets/pomodorough_core.wasm", workflow)
        self.assertIn("unzip -p \"$release_aab\" base/assets/pomodorough_core.wasm", workflow)
        self.assertIn('test "$packaged_core_sha" = "$CORE_SHA256"', workflow)

    def test_connected_matrix_covers_english_and_rtl_at_both_font_scales(self) -> None:
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")
        connected_job = workflow.split("  connected:", 1)[1].split(
            "\n  release-smoke:", 1
        )[0]

        self.assertEqual(connected_job.count('locale: "en-US"'), 16)
        self.assertEqual(connected_job.count('locale: "ar-XB"'), 4)
        self.assertIn('test-class: ""', connected_job)
        self.assertEqual(
            connected_job.count(
                "test-class: me.egigoka.pomodorough.ui.PomodoroughRtlAccessibilityTest"
            ),
            4,
        )
        self.assertIn("${{ matrix.locale }}", connected_job)
        self.assertIn("TEST_LOCALE=${{ matrix.locale }}", connected_job)
        self.assertIn("TEST_CLASS=${{ matrix.test-class }}", connected_job)
        self.assertIn(
            'TEST_LOCALE=${{ matrix.locale }} TEST_CLASS=${{ matrix.test-class }} '
            'TEST_SHARD_COUNT=${{ matrix.shard-count }} TEST_SHARD_INDICES="${{ matrix.shard-indices }}" '
            '.github/scripts/run-instrumented-tests.sh',
            connected_job,
        )
        self.assertIn("locale-${{ matrix.locale }}", connected_job)
        self.assertIn("  verify-connected-inventory:\n", workflow)
        self.assertIn("expected_total = 437", workflow)

    def test_instrumented_runner_applies_and_verifies_requested_app_locale(self) -> None:
        script = INSTRUMENTED_SCRIPT.read_text(encoding="utf-8")

        self.assertIn('test_locale="${TEST_LOCALE:-en-US}"', script)
        self.assertIn('test_class="${TEST_CLASS:-}"', script)
        self.assertIn(
            'instrumentation_timeout_seconds="${INSTRUMENTATION_TIMEOUT_SECONDS:-1500}"',
            script,
        )
        self.assertIn(
            'cmd locale set-app-locales "$package_name" --user 0 --locales "$test_locale"',
            script,
        )
        self.assertIn("cmd locale get-app-locales", script)
        self.assertIn(
            'expected_locale_line="Locales for $package_name for user 0 are [$test_locale]"',
            script,
        )
        self.assertIn('test "$locale_output" = "$expected_locale_line"', script)
        self.assertIn('if [[ -n "$test_class" ]]; then', script)
        self.assertIn('-e expectedLocale "$test_locale"', script)
        self.assertIn('-e class "$test_class"', script)
        self.assertIn('shard_count="${TEST_SHARD_COUNT:-8}"', script)
        self.assertIn('-e numShards "$shard_count" -e shardIndex "$shard_index"', script)
        self.assertIn('instrumentation-shard-$shard_index.txt', script)
        self.assertIn('completed_tests=$((completed_tests + completed))', script)
        self.assertIn('announced_tests=$((announced_tests + announced))', script)
        self.assertIn('shard_status=0', script)
        self.assertIn('if [[ $runner_status -eq 0 && $shard_status -ne 0 ]]', script)
        self.assertNotIn('|| { runner_status=$?; break; }', script)
        self.assertIn('if ! tee -a "$runner_output" < "$output_file"; then', script)
        self.assertIn('Instrumentation completed $completed_tests/$announced_tests tests across', script)
        self.assertIn("'^INSTRUMENTATION_STATUS_CODE: -[12]$|^FAILURES!!!$'", script)
        self.assertNotIn('run_instrumentation_with_startup_retry', script)
        self.assertNotIn('final_pid=', script)
        self.assertIn('bounded_force_stop() {', script)
        self.assertIn('kill -KILL "$instrumentation_pid"', script)
        self.assertLess(
            script.index('kill "$instrumentation_pid"'),
            script.index('bounded_force_stop "$package_name"'),
        )
        self.assertNotIn('"${instrumentation_args[@]}"', script)
        self.assertIn("PomodoroughRtlAccessibilityTest", workflow := CI_WORKFLOW.read_text(encoding="utf-8"))
        self.assertIn("TEST_CLASS=${{ matrix.test-class }}", workflow)

    def test_connected_reuses_verify_apks_before_emulator(self) -> None:
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")
        verify = workflow.split("  verify:", 1)[1].split("\n  connected:", 1)[0]
        connected = workflow.split("  connected:", 1)[1].split("\n  release-smoke:", 1)[0]
        command = "./gradlew --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest"
        # Build-once: verify builds, connected downloads. No per-cell rebuild.
        self.assertEqual(verify.count(command), 1)
        self.assertEqual(connected.count(command), 0)
        self.assertNotIn(":app:assembleDebug", connected)
        self.assertIn("- name: Upload debug test APKs for connected matrix", verify)
        self.assertIn("name: debug-test-apks", verify)
        self.assertIn("- name: Download debug test APKs", connected)
        self.assertIn("name: debug-test-apks", connected)
        self.assertIn("- name: Restore debug test APKs to Gradle outputs", connected)
        self.assertIn("app/build/outputs/apk/debug/app-debug.apk", connected)
        self.assertIn("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk", connected)
        self.assertLess(
            connected.index("- name: Download debug test APKs"),
            connected.index("- name: Run connected tests"),
        )
        self.assertLess(
            connected.index("- name: Restore debug test APKs to Gradle outputs"),
            connected.index("- name: Run connected tests"),
        )
        self.assertIn("\n    needs: verify\n", connected)
        self.assertIn("python3 -m unittest scripts/test_android_readiness.py -v", workflow)
        self.assertIn("python3 .github/scripts/run-android-emulator.py", connected)
        self.assertIn("--api-level ${{ matrix.api-level }} --architecture x86_64", connected)
        self.assertIn("scripts/test_android_emulator_lifecycle.py -v", workflow)
        self.assertNotIn("ReactiveCircus/android-emulator-runner@", connected)
        self.assertIn("fail-fast: false", connected)

    def test_verify_assembly_uses_fresh_gradle_process(self) -> None:
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")
        verify = workflow.split("  verify:", 1)[1].split("\n  connected:", 1)[0]
        verify_lint = workflow.split("  verify-lint:", 1)[1].split("\n  verify-unit:", 1)[0]
        verify_unit = workflow.split("  verify-unit:", 1)[1].split("\n  package-release:", 1)[0]
        assembly = verify.split("- name: Assemble debug and test APKs", 1)[1].split(
            "- name: Assemble unsigned release APK", 1
        )[0]

        self.assertEqual(verify_lint.count("./gradlew --no-daemon --stacktrace"), 1)
        self.assertIn("variant: [Debug, Release]", verify_lint)
        self.assertIn(":app:lint${{ matrix.variant }}", verify_lint)
        self.assertNotIn(":app:assembleDebug", verify_lint)
        self.assertIn("variant: [Debug, Release]", verify_unit)
        self.assertIn("shard: [1, 2, 3]", verify_unit)
        self.assertIn("-PunitTestShard=${{ matrix.shard }}/3", verify_unit)
        self.assertIn("-Dorg.gradle.vfs.watch=false", verify_unit)
        self.assertIn("path: pomodorough-core-source", verify_unit)
        self.assertIn(":app:test${{ matrix.variant }}UnitTest", verify_unit)
        self.assertEqual(assembly.count("./gradlew --no-daemon --stacktrace"), 1)
        self.assertIn(":app:assembleDebug :app:assembleDebugAndroidTest", assembly)
        self.assertNotIn(":app:lint", assembly)
        self.assertNotIn("UnitTest", assembly)
        # Build-once contract: verify stages and uploads APKs for connected.
        self.assertIn("mkdir -p debug-test-apks", assembly)
        self.assertIn("cp app/build/outputs/apk/debug/*.apk debug-test-apks/", assembly)
        self.assertIn("cp app/build/outputs/apk/androidTest/debug/*.apk debug-test-apks/", assembly)
        self.assertIn("- name: Upload debug test APKs for connected matrix", assembly)
        self.assertIn("name: debug-test-apks", assembly)
        self.assertIn("path: debug-test-apks/", assembly)
        self.assertIn("if-no-files-found: error", assembly)

    def test_runner_gates_active_windows_without_dismissing_or_clearing_evidence(self) -> None:
        script = INSTRUMENTED_SCRIPT.read_text(encoding="utf-8")
        self.assertLess(script.index("trap cleanup EXIT"), script.index('original_font_scale="$(device_command'))
        self.assertLess(script.index("adb logcat -b all -v threadtime"), script.index("require_android_health boot"))
        self.assertIn("require_android_health boot HOME --startup", script)
        self.assertIn("require_android_health configured HOME\n", script)
        self.assertNotIn("require_android_health configured HOME --startup", script)
        self.assertIn("require_android_health launched me.egigoka.pomodorough/.MainActivity", script)
        self.assertIn('require_android_health "$phase-home" HOME', script)
        self.assertLess(script.index('prepare_instrumentation "$output_file"'),
                        script.index('execute_instrumentation "$output_file"'))
        self.assertLess(script.index("    collect_failure_diagnostics\n"),
                        script.index("  restore_font_scale || restore_status=$?"))
        self.assertLess(script.index('tee -a "$runner_output"'),
                        script.index('echo "Instrumentation runner failed'))
        for prohibited in ("logcat -c", "logcat -b events -c", "input keyevent", "input tap",
                           "pm disable", "wait_for_android_idle", "previous_anr_count"):
            self.assertNotIn(prohibited, script)

    def test_instrumentation_count_matches_source_inventory(self) -> None:
        script = INSTRUMENTED_SCRIPT.read_text(encoding="utf-8")
        default = re.search(r'expected_test_count="\$\{EXPECTED_TEST_COUNT:-(\d+)\}"', script)
        self.assertIsNotNone(default)
        inventory = []
        for source_set in ("androidTest", "sharedTest"):
            for path in sorted((ROOT / "app/src" / source_set / "java").rglob("*")):
                if path.suffix not in (".kt", ".java"):
                    continue
                source = path.read_text(encoding="utf-8")
                annotations = re.findall(r"^\s*@Test\b", source, re.MULTILINE)
                # Current suite uses JUnit4 Kotlin methods. Fail if a new annotation
                # shape needs inventory support instead of silently undercounting it.
                methods = re.findall(
                    r"^\s*@Test(?:\([^\n]*\))?\s*\n\s*fun\s+(\w+)\(",
                    source, re.MULTILINE,
                )
                self.assertEqual(len(annotations), len(methods), str(path))
                inventory.extend((path.relative_to(ROOT), method) for method in methods)
        self.assertTrue(inventory)
        self.assertEqual(len(inventory), len(set(inventory)))
        self.assertEqual(393, len(inventory), "Source @Test method inventory")
        # Execution count, not source count: R49 parameterized suites contribute
        # 2 x 12 + 1 x 12 + 1 x 12 = 48 executions (+44 beyond source).
        execution_count = len(inventory) + 44
        self.assertEqual(437, execution_count, "Update exact instrumentation inventory contract")
        self.assertEqual(int(default[1]), execution_count, "Update runner's explicit inventory guard")

    def test_instrumentation_count_guard_fails_closed(self) -> None:
        script = INSTRUMENTED_SCRIPT.read_text(encoding="utf-8")
        default = re.search(r'expected_test_count="\$\{EXPECTED_TEST_COUNT:-(\d+)\}"', script)
        expected = int(default[1])
        guard = script[script.index('echo "Instrumentation completed '):]
        cases = (
            (expected, expected, 0, "", True),
            (expected - 1, expected - 1, 0, "", False),
            (expected + 1, expected + 1, 0, "", False),
            (0, 0, 0, "", False),
            (expected - 1, expected, 0, "", False),
            (expected, expected, 1, "", False),
            (5, 5, 0, "FocusedTest", True),
            (4, 5, 0, "FocusedTest", False),
            (5, 5, 1, "FocusedTest", False),
        )
        for completed, announced, status, test_class, passes in cases:
            with self.subTest(completed=completed, announced=announced, status=status, test_class=test_class):
                setup = (
                    f"completed_tests={completed}; announced_tests={announced}; "
                    f"runner_status={status}; expected_test_count={expected}; test_class='{test_class}'\n"
                )
                result = subprocess.run(
                    ["bash", "-euo", "pipefail", "-c", setup + guard],
                    capture_output=True, text=True, check=False,
                )
                self.assertEqual(result.returncode == 0, passes, result.stdout + result.stderr)

    def test_release_smoke_overlaps_connected_matrix(self) -> None:
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")
        release_job = workflow.split("  release-smoke:", 1)[1].split(
            "\n  dependency-review:", 1
        )[0]

        self.assertIn("\n    needs: package-release\n", release_job)
        self.assertNotIn("needs: [verify, connected]", release_job)
        self.assertNotIn("needs: [package-release, connected]", release_job)
        # Overlap is intentional: release feedback must not wait on the
        # connected matrix, at the accepted cost of burning smoke minutes
        # when connected fails. Assert the rationale so nobody reverts.
        self.assertIn("Accepted cost:", release_job)
        self.assertIn("release-smoke emulator minutes", release_job)
        self.assertIn("never waits on the connected matrix", release_job)
        self.assertIn("do not add", release_job.lower())
        release_workflow = RELEASE_WORKFLOW.read_text(encoding="utf-8")
        self.assertIn("\n    needs: ci\n", release_workflow)

    def test_release_runtime_matrix_executes_every_packaged_abi(self) -> None:
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")
        release_job = workflow.split("  release-smoke:", 1)[1].split(
            "\n  dependency-review:", 1
        )[0]
        cells = re.findall(
            r"- api-level: (\d+)\s+architecture: (\S+)\s+runtime-abi: (\S+)",
            release_job,
        )
        self.assertCountEqual(cells, [
            ("30", "x86", "x86"), ("36", "x86_64", "x86_64"),
            ("30", "x86", "armeabi-v7a"), ("30", "x86_64", "arm64-v8a"),
        ])
        self.assertIn("python3 .github/scripts/run-android-emulator.py", release_job)
        self.assertIn("workflow_dispatch:", workflow)
        self.assertIn("without publishing", workflow)
        self.assertIn("if: inputs.upload-release-bundle", release_job)

    def test_release_bundle_contains_release_targeted_instrumentation(self) -> None:
        build = BUILD_FILE.read_text(encoding="utf-8")
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")

        self.assertIn('testBuildType = providers.gradleProperty("pomodorough.testBuildType")', build)
        self.assertIn("ReleaseIrohSmokeInstrumentation", build)
        self.assertIn('JAVA_VERSION: "21"', workflow)
        release_source = RELEASE_IROH_SOURCE.read_text(encoding="utf-8")
        self.assertIn("BuildersKt.runBlocking", release_source)
        self.assertNotIn("class BlockingContinuation", release_source)
        self.assertIn("builder.applyMinimal();", release_source)
        self.assertNotIn("builder.applyN0();", release_source)
        self.assertNotIn("androidx.test", release_source)
        proguard = PROGUARD_FILE.read_text(encoding="utf-8")
        self.assertIn("-keepattributes Signature,*Annotation*", proguard)
        self.assertIn("-keep class com.sun.jna.** { *; }", proguard)
        self.assertIn("-keepclassmembers class computer.iroh.EndpointBuilder", proguard)
        self.assertIn("public <init>();", proguard)
        self.assertIn("-keepclassmembers,allowobfuscation class computer.iroh.Endpoint", proguard)
        self.assertIn("public java.lang.Object bind(kotlin.coroutines.Continuation);", proguard)
        self.assertIn("public java.lang.Object connect(computer.iroh.EndpointAddr, byte[], kotlin.coroutines.Continuation);", proguard)
        self.assertNotIn("-keep class computer.iroh.EndpointBuilder", proguard)
        self.assertIn("-keep @com.sun.jna.Structure$FieldOrder class * { *; }", proguard)
        self.assertIn("-keepclassmembers class * extends com.sun.jna.Structure", proguard)
        self.assertIn("<fields>;", proguard)
        self.assertIn("public <init>();", proguard)
        self.assertIn("-keep interface * extends com.sun.jna.Library { *; }", proguard)
        self.assertIn("-keep interface * extends com.sun.jna.Callback { *; }", proguard)
        self.assertIn("-keep class * implements com.sun.jna.Callback { *; }", proguard)
        self.assertIn("-dontwarn java.awt.**", proguard)
        self.assertIn("-keep,allowoptimization class kotlinx.coroutines.BuildersKt", proguard)
        self.assertIn("public static java.lang.Object runBlocking(", proguard)
        self.assertNotIn("kotlinx.coroutines.**", proguard)
        self.assertNotIn("-keep class computer.iroh.**", proguard)
        self.assertIn('if (requestedTestBuildType == "release")', build)
        self.assertIn('else "androidx.test.runner.AndroidJUnitRunner"', build)
        self.assertIn('testProguardFiles("android-test-proguard-rules.pro")', build)
        self.assertIn("-Ppomodorough.testBuildType=release", workflow)
        self.assertIn(":app:assembleReleaseAndroidTest", workflow)
        self.assertIn("app-release-androidTest.apk", workflow)
        self.assertIn("me.egigoka.pomodorough.data.iroh.IrohReplicationService", workflow)
        self.assertIn("me.egigoka.pomodorough.data.iroh.IrohEndpointLifecycle", workflow)
        for binding_class in (
            "computer.iroh.EndpointBuilder",
            "computer.iroh.Endpoint",
            "computer.iroh.EndpointAddr",
            "computer.iroh.Incoming",
            "computer.iroh.Accepting",
            "computer.iroh.Connection",
        ):
            self.assertIn(binding_class, workflow)
        self.assertIn('grep -F "$source_class -> "', workflow)
        self.assertIn("apkanalyzer dex packages --defined-only", workflow)
        self.assertIn('test "$obfuscated_class" != "$source_class"', workflow)
        self.assertIn('grep -E "^C[[:space:]].*[[:space:]]${obfuscated_class}$"', workflow)
        self.assertIn("Release test APK defines production class", workflow)
        self.assertIn("mkdir -p dist release-test", workflow)
        self.assertIn('cp "$release_test_apk" "release-test/', workflow)
        self.assertNotIn('cp "$release_test_apk" "dist/', workflow)
        self.assertIn("name: pomodorough-android-release-test-${{ github.ref_name }}", workflow)
        self.assertIn("path: release-test/", workflow)

    def test_release_smoke_runs_real_iroh_handshake_from_minified_target(self) -> None:
        script = SMOKE_SCRIPT.read_text(encoding="utf-8")

        self.assertIn("release_test_apks=(release-test/*-release-androidTest.apk)", script)
        self.assertIn("sha256sum -c SHA256SUMS.txt", script)
        self.assertIn('runtime_abi="$(select_release_runtime_abi)"', script)
        self.assertIn('adb install --no-incremental --abi "$runtime_abi" "$smoke_apk"', script)
        self.assertIn('adb install --no-incremental --abi "$runtime_abi" "$smoke_test_apk"', script)
        self.assertIn('verify_installed_release_abi "$runtime_abi"', script)
        self.assertIn('--abi "$runtime_abi" -e expectedAbi "$runtime_abi"', script)
        self.assertIn('INSTRUMENTATION_STATUS: runtimeAbi=$runtime_abi', script)
        release_source = RELEASE_IROH_SOURCE.read_text(encoding="utf-8")
        self.assertLess(release_source.index("verifyRuntimeAbi();"),
                        release_source.index("completeEndpointHandshake();"))
        self.assertIn("Process.is64Bit() == expected64Bit", release_source)
        self.assertIn('nativeDirectory.endsWith("/" + libraryArchitecture)', release_source)
        self.assertIn('grep -Fx "lib/$runtime_abi/libiroh_ffi.so"', script)
        self.assertIn('unzip -Z1 "$unsigned_apk" > "$native_entries"', script)
        self.assertNotIn('unzip -Z1 "$unsigned_apk" | grep -Fxq', script)
        self.assertIn("for abi in arm64-v8a armeabi-v7a x86 x86_64", script)
        self.assertIn("lib/$abi/libiroh_ffi.so", script)
        self.assertIn("test \"$app_signer\" = \"$test_signer\"", script)
        self.assertIn('adb pull "$installed_path" "$installed_apk"', script)
        self.assertIn('cmp "$smoke_apk" "$installed_apk"', script)
        self.assertIn(
            "me.egigoka.pomodorough.test/"
            "me.egigoka.pomodorough.releaseiroh.ReleaseIrohSmokeInstrumentation",
            script,
        )
        self.assertNotIn("AndroidJUnitRunner", script)
        self.assertIn("ReleaseIrohSmokeInstrumentation", script)
        self.assertIn("INSTRUMENTATION_STATUS: numtests=1", script)
        self.assertIn("INSTRUMENTATION_CODE: -1", script)
        self.assertIn("trap retain_release_smoke_diagnostics EXIT", script)
        self.assertNotIn('exit "$status"', script)
        self.assertIn('runner_temp="${RUNNER_TEMP:-${TMPDIR:-/tmp}}"', script)
        self.assertIn('results_dir="release-smoke-results"', script)
        self.assertIn("adb logcat -d", script)

    def test_release_smoke_turns_crash_reporting_off_before_any_app_process(self) -> None:
        # R55-L04: the app process gets no CI environment from `am start` or
        # `am instrument`, so the smoke must set the emulator-only property first.
        script = SMOKE_SCRIPT.read_text(encoding="utf-8")
        consent = CRASH_REPORTING_CONSENT_SOURCE.read_text(encoding="utf-8")
        set_property = "adb shell setprop debug.pomodorough.crash_reporting off\n"
        read_back = (
            "test \"$(adb shell getprop debug.pomodorough.crash_reporting | tr -d '\\r')\" = off\n"
        )

        self.assertIn('const val CRASH_REPORTING_PROPERTY = "debug.pomodorough.crash_reporting"', consent)
        self.assertIn('const val CRASH_REPORTING_OFF = "off"', consent)
        self.assertEqual(1, script.count(set_property))
        self.assertEqual(1, script.count(read_back))
        self.assertLess(script.index(set_property), script.index(read_back))
        first_app_step = min(script.index("adb install "), script.index("adb shell am start"),
                             script.index("adb shell am instrument"))
        self.assertLess(script.index(read_back), first_app_step)

    def test_emulator_runner_invokes_checked_in_release_smoke_script_once(self) -> None:
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")
        release_job = workflow.split("  release-smoke:", 1)[1].split(
            "\n  dependency-review:", 1
        )[0]
        smoke = release_job.split(
            "      - name: Ephemerally sign, clean-install, and launch packaged APK", 1
        )[1]

        self.assertIn("- name: Check out repository", release_job)
        self.assertIn("strategy:", release_job)
        self.assertIn("architecture: x86", release_job)
        self.assertIn("architecture: x86_64", release_job)
        self.assertIn("--api-level ${{ matrix.api-level }}", release_job)
        self.assertIn("--architecture ${{ matrix.architecture }}", release_job)
        self.assertIn("-- env RUNTIME_ABI=${{ matrix.runtime-abi }} bash .github/scripts/smoke-packaged-release.sh", smoke)
        self.assertNotIn("script: |", smoke)
        self.assertIn("name: release-smoke-api-${{ matrix.api-level }}-${{ matrix.runtime-abi }}", release_job)
        self.assertIn("path: |\n            release-smoke-results/\n            release-emulator-results/", release_job)
        self.assertIn("if: always()", release_job)

        emulator_runner_count = workflow.count("python3 .github/scripts/run-android-emulator.py")
        self.assertEqual(2, emulator_runner_count)
        self.assertNotIn("ReactiveCircus/android-emulator-runner@", workflow)
        # All Gradle/emulator jobs pin cmdline-tools and packages so refreshed
        # runner images never fail installing an obsolete default tools package.
        sdk_setup_count = workflow.count("          cmdline-tools-version: '14742923'")
        self.assertEqual(emulator_runner_count + 4, sdk_setup_count)
        self.assertEqual(sdk_setup_count, workflow.count("          packages: platform-tools"))

        script = SMOKE_SCRIPT.read_text(encoding="utf-8")
        self.assertTrue(script.startswith("#!/usr/bin/env bash\nset -euo pipefail\n"))
        self.assertIn("release_apks=(dist/*-release-unsigned.apk)", script)
        self.assertIn('adb install --no-incremental --abi "$runtime_abi" "$smoke_apk"', script)
        self.assertEqual(2, script.count("adb install --no-incremental "))
        self.assertIn("grep -Fq 'Status: ok'", script)

    def test_rust_target_cache_is_exact_key_only(self) -> None:
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")
        toolchain = workflow.split(
            "- name: Cache Rust toolchain and cargo registry", 1
        )[1].split("- name: Cache shared core build output", 1)[0]
        target = workflow.split("- name: Cache shared core build output", 1)[1].split(
            "- name: Rebuild and verify pinned shared core", 1
        )[0]

        self.assertIn("~/.cargo/registry", toolchain)
        self.assertIn("~/.rustup/toolchains/1.97.1-x86_64-unknown-linux-gnu", toolchain)
        self.assertNotIn("pomodorough-core-source/target", toolchain)
        self.assertIn("key: rust-toolchain-1.97.1-${{ runner.os }}-${{ env.CORE_COMMIT }}", toolchain)
        self.assertIn("restore-keys:", toolchain)

        self.assertIn("pomodorough-core-source/target", target)
        self.assertIn("key: rust-core-target-1.97.1-${{ runner.os }}-${{ env.CORE_COMMIT }}", target)
        self.assertNotIn("restore-keys:", target)
        self.assertNotIn("~/.cargo/registry", target)

    def test_sdk_cache_keys_carry_image_revision_and_verify_after_restore(self) -> None:
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")
        verify = workflow.split("  verify:", 1)[1].split("\n  connected:", 1)[0]

        self.assertIn('ANDROID_CACHE_REVISION: "1"', workflow)
        self.assertIn(
            "key: android-sdk-verify-${{ runner.os }}-img${{ env.ANDROID_CACHE_REVISION }}-"
            "api${{ env.ANDROID_API_LEVEL }}-tools${{ env.ANDROID_BUILD_TOOLS_VERSION }}",
            verify,
        )
        self.assertIn(
            "/usr/local/lib/android/sdk/platforms/android-${{ env.ANDROID_API_LEVEL }}",
            verify,
        )
        self.assertIn(
            "/usr/local/lib/android/sdk/build-tools/${{ env.ANDROID_BUILD_TOOLS_VERSION }}",
            verify,
        )
        self.assertIn(
            'sdkmanager "platforms;android-${ANDROID_API_LEVEL}" "build-tools;${ANDROID_BUILD_TOOLS_VERSION}"',
            verify,
        )
        self.assertLess(
            verify.index("Install Android platform and build tools"),
            verify.index("Verify Android SDK packages after cache restore"),
        )
        verification = verify.split("Verify Android SDK packages after cache restore", 1)[1]
        self.assertIn("sdkmanager --list_installed", verification)
        self.assertIn('grep -F "platforms;android-${ANDROID_API_LEVEL}"', verification)
        self.assertIn('grep -F "build-tools;${ANDROID_BUILD_TOOLS_VERSION}"', verification)
        for key in (
            "android-emulator-${{ runner.os }}-img${{ env.ANDROID_CACHE_REVISION }}-",
            "android-smoke-${{ runner.os }}-img${{ env.ANDROID_CACHE_REVISION }}-",
        ):
            self.assertIn(key, workflow)

    def test_cache_steps_embed_current_versions_and_match_consumers(self) -> None:
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")
        runner = EMULATOR_RUNNER_SCRIPT.read_text(encoding="utf-8")
        runner_build_tools = re.search(r'^BUILD_TOOLS = "([^"]+)"$', runner, re.MULTILINE)
        self.assertIsNotNone(runner_build_tools)
        self.assertEqual(runner_build_tools[1], "37.0.0")

        self.assertIn("rustup toolchain install 1.97.1 --profile minimal", workflow)
        self.assertIn("cargo +1.97.1 build --release", workflow)
        for key in (
            "rust-toolchain-1.97.1-${{ runner.os }}-${{ env.CORE_COMMIT }}",
            "rust-core-target-1.97.1-${{ runner.os }}-${{ env.CORE_COMMIT }}",
        ):
            self.assertIn(key, workflow)

        connected = workflow.split("  connected:", 1)[1].split("\n  release-smoke:", 1)[0]
        self.assertIn("/usr/local/lib/android/sdk/cmdline-tools/14742923", connected)
        self.assertIn("/usr/local/lib/android/sdk/build-tools/37.0.0", connected)
        self.assertIn("android-emulator-${{ runner.os }}-img", connected)
        self.assertIn("-x86_64-build37.0.0-cmd14742923", connected)
        self.assertIn('sudo chown -R "$(id -u):$(id -g)" /usr/local/lib/android/sdk', connected)
        self.assertEqual(connected.count("uses: actions/cache@"), 1)
        self.assertEqual(connected.count("uses: actions/cache/restore@"), 1)
        release_job = workflow.split("  release-smoke:", 1)[1].split(
            "\n  dependency-review:", 1
        )[0]
        self.assertIn("/usr/local/lib/android/sdk/cmdline-tools/14742923", release_job)
        self.assertIn("/usr/local/lib/android/sdk/build-tools/37.0.0", release_job)
        self.assertIn("/usr/local/lib/android/sdk/build-tools/${{ env.ANDROID_BUILD_TOOLS_VERSION }}", release_job)
        self.assertIn("-build37.0.0-tools${{ env.ANDROID_BUILD_TOOLS_VERSION }}-cmd14742923", release_job)
        self.assertIn('sudo chown -R "$(id -u):$(id -g)" /usr/local/lib/android/sdk', release_job)
        self.assertEqual(release_job.count("uses: actions/cache@"), 1)
        self.assertEqual(release_job.count("uses: actions/cache/restore@"), 1)

    def test_gradle_cache_writers_and_duplicate_lint_vital_are_bounded(self) -> None:
        workflow = CI_WORKFLOW.read_text(encoding="utf-8")
        verify = workflow.split("  verify:", 1)[1].split("\n  connected:", 1)[0]
        verify_lint = workflow.split("  verify-lint:", 1)[1].split("\n  verify-unit:", 1)[0]
        verify_unit = workflow.split("  verify-unit:", 1)[1].split("\n  package-release:", 1)[0]
        package_release = workflow.split("  package-release:", 1)[1].split("\n  verify-connected-inventory:", 1)[0]

        self.assertIn("gradle-home-cache-cleanup: true", verify)
        self.assertIn("cache-read-only: true", verify_lint)
        self.assertIn("cache-read-only: ${{ matrix.variant != 'Debug' || matrix.shard != 1 }}", verify_unit)
        self.assertIn("gradle-home-cache-cleanup: true", verify_unit)
        self.assertIn("Restore Android SDK packages cache", verify_unit)
        self.assertEqual(verify_unit.count("uses: actions/cache/restore@"), 3)
        self.assertEqual(verify_unit.count("uses: actions/cache@"), 2)
        self.assertIn("cache-read-only: true", package_release)
        self.assertIn(":app:assembleRelease -x lintVitalRelease", verify)
        self.assertEqual(package_release.count("-x lintVitalRelease"), 2)

    def test_heavy_unit_test_shard_list_matches_real_sources(self) -> None:
        build = BUILD_FILE.read_text(encoding="utf-8")
        section = build.split("val heavyClassRanks = listOf(", 1)[1].split(").withIndex()", 1)[0]
        paths = re.findall(r'"([^"]+)"', section)
        self.assertTrue(paths)
        self.assertEqual(len(paths), len(set(paths)), "duplicate class in heavyClassRanks")
        test_root = ROOT / "app" / "src" / "test" / "java"
        for class_path in paths:
            self.assertTrue((test_root / f"{class_path}.kt").is_file(), f"missing test source for {class_path}")

    def test_material_icons_extended_is_not_bundled(self) -> None:
        build = BUILD_FILE.read_text(encoding="utf-8")
        lock = DEPENDENCY_LOCK.read_text(encoding="utf-8")
        self.assertNotIn("material-icons-extended", build)
        self.assertNotIn("material-icons-extended", lock)

    def test_desktop_native_libraries_are_excluded_from_android_packaging(self) -> None:
        build = BUILD_FILE.read_text(encoding="utf-8")
        for pattern in ('"win32-*/**"', '"darwin-*/**"', '"linux-*/**"'):
            self.assertIn(pattern, build)

    def test_chicory_aot_core_ships_in_the_app(self) -> None:
        build = BUILD_FILE.read_text(encoding="utf-8")
        aot_script = ROOT / "scripts" / "CompileSharedCoreAot.java"
        provider = (
            ROOT / "app" / "src" / "androidTest" / "java" / "me" / "egigoka" / "pomodorough"
            / "core" / "AotSharedCoreMachineFactoryProvider.kt"
        )
        service = (
            ROOT / "app" / "src" / "androidTest" / "resources" / "META-INF" / "services"
            / "me.egigoka.pomodorough.core.SharedCoreMachineFactoryProvider"
        )
        self.assertTrue(aot_script.is_file())
        self.assertTrue(provider.is_file())
        self.assertEqual(
            service.read_text(encoding="utf-8").strip(),
            "me.egigoka.pomodorough.core.AotSharedCoreMachineFactoryProvider",
        )
        self.assertIn("compileSharedCoreAot", build)
        self.assertIn("    implementation(files(compileSharedCoreAot.flatMap { it.outputJar }))", build)
        self.assertNotIn("androidTestImplementation(files(compileSharedCoreAot", build)
        shared_core = ROOT / "app" / "src" / "main" / "java" / "me" / "egigoka" / "pomodorough" / "core" / "SharedCore.kt"
        self.assertIn("Function(::PomodoroughCoreMachine)", shared_core.read_text(encoding="utf-8"))
        self.assertIn("if (!isReleaseSmokeTestBuild)", build)

    def test_release_android_test_excludes_debug_kotlin_suite_and_ui_dependencies(self) -> None:
        build = BUILD_FILE.read_text(encoding="utf-8")
        self.assertIn('getByName("androidTest").kotlin.directories.clear()', build)
        self.assertIn('getByName("androidTest").resources.directories.clear()', build)
        self.assertIn('it.name == "compileReleaseAndroidTestKotlin"', build)
        self.assertIn('it.name == "kspReleaseAndroidTestKotlin"', build)


if __name__ == "__main__":
    unittest.main()
