# Pomodorough for Android

<p align="center">
  Native Jetpack Compose client for the local-first Pomodorough timer.
</p>

<p align="center">
  <a href="https://pomodorough.egigoka.me">Web app</a> |
  <a href="https://github.com/Pomodoro-Everywhere/pomodorough-server">Server</a> |
  <a href="https://pomodorough.egigoka.me/openapi.yaml">API specification</a>
</p>

Pomodorough for Android keeps focus timers, breaks, tasks, duration preferences,
and history available without an account or network connection. Optional Google
sign-in adds encrypted, local-first synchronization with the rest of the
Pomodorough client family.

## Highlights

- Native Material 3 interface built with Jetpack Compose
- Focus, short-break, and long-break timers with optional automatic breaks
- Durable Room queues for timer commands, tasks, and duration changes
- Per-focus task assignment with deterministic identities and daily totals
- Optimistic local replay over canonical server state
- Google sign-in through Android Credential Manager
- Keystore-encrypted access and rotating refresh tokens
- OkHttp Server-Sent Event stream for low-latency revision updates
- AlarmManager completion alarms and native notifications
- Room schema export and tested migrations
- Offline-first operation without an account

## Requirements

- Android Studio with JDK 21
- Android SDK Platform 36
- Android SDK Build Tools 36.0.0
- Android 8.0 (API 26) or newer on the target device

The application compiles against and targets API 36. Android 15 and Android 16
are included in the required release-device test matrix.

## Getting started

Build a debug APK:

```sh
./gradlew :app:assembleDebug
```

Install it on a connected emulator or device:

```sh
./gradlew :app:installDebug
```

Generated APKs are written below `app/build/outputs/apk/`.

## Configuration

Production values are configured by default. Override them with Gradle
properties when targeting another deployment:

```sh
./gradlew :app:assembleDebug \
  -PPOMODOROUGH_API_BASE_URL=https://example.com/api/v1 \
  -PPOMODOROUGH_GOOGLE_SERVER_CLIENT_ID=example.apps.googleusercontent.com
```

| Property | Purpose |
| --- | --- |
| `POMODOROUGH_API_BASE_URL` | Base URL for authenticated API requests and the revision stream |
| `POMODOROUGH_GOOGLE_SERVER_CLIENT_ID` | OAuth audience requested through Credential Manager |
| `POMODOROUGH_SENTRY_DSN` | Sentry DSN for crash reporting and Session Replay; empty (default) disables Sentry |

The API base URL should include the `/api/v1` path and omit a trailing slash.

## Crash reporting

Release builds bake the Sentry DSN in at build time via `POMODOROUGH_SENTRY_DSN`
(empty by default, which disables Sentry). When a DSN is present, crash
reporting and Session Replay start automatically on launch.

- Reporting is **on by default** and can be turned off per device in the
  Network tab under **Crash reports**. The choice is stored in the
  `pomodorough_crash_reporting` SharedPreferences file (`crash_reporting_enabled`,
  default `true`) and is read before `SentryAndroid.init`, so opting out
  disables all Sentry uploads.
- Every event and breadcrumb passes through a scrubber that strips emails,
  `Authorization`/`Bearer` credentials, `token` query and JSON values, and full
  `pomodorough1…` room invites, and truncates long IDs to first-8/last-4.
  Session Replay masks all text and images.
- Never put a real DSN in `gradle.properties`. Pass it per build with
  `-PPOMODOROUGH_SENTRY_DSN=...`, the `POMODOROUGH_SENTRY_DSN` environment
  variable, or private `~/.gradle/gradle.properties`.
- Tagged releases take the DSN from the `SENTRY_DSN` repository secret.
  `release.yml` passes it by name to the called `ci.yml`, which declares it
  under `workflow_call`. Before publication the release job runs
  `scripts/verify_release_sentry_dsn.py`: when the secret is configured, the
  APK and the AAB must each hold a DSN-shaped string, or the release stops.
  The check prints counts only, never the DSN.

## Architecture

| Package | Responsibility |
| --- | --- |
| `ui/` | Compose screens, theme, lifecycle collection, and view-model orchestration |
| `data/local/` | Room entities, migrations, canonical snapshots, settings, and pending queues |
| `data/api/` | JSON API and OkHttp revision stream |
| `data/auth/` | Nonce-bound Google exchange, serialized refresh, and encrypted token storage |
| `domain/TimerReducer.kt` | Deterministic timer command replay |
| `domain/TaskReducer.kt` | Deterministic task projection and identity normalization |
| `data/TimerRepository.kt` | Durable actions, sync serialization, retries, reconciliation, and alarms |

## Synchronization model

Every timer, task, or duration operation is committed to Room before the UI
reflects it. Synchronization submits immutable pending operations and the last
known server revision. Exact acknowledgements remove submitted entries; any
newer local work is replayed over the canonical response.

After authentication, the client reads the account bootstrap before sending any
queued operation. First-account sign-in preserves unowned local history and
automatically keeps whichever side has history; when both sides do, the user can
keep local, keep remote, or merge. The chosen CAS request is stored in Room so a
network failure or process restart retries the same request ID and payload.

Hybrid logical clocks preserve deterministic ordering across offline devices.
The SSE stream only announces revisions, while the HTTP sync endpoint remains
authoritative. Refresh calls are globally serialized because reusing a rotated
refresh token invalidates its session family.

## Google sign-in

Credential Manager requests an ID token for
`POMODOROUGH_GOOGLE_SERVER_CLIENT_ID`. Google Cloud must also contain an Android
OAuth client for package `me.egigoka.pomodorough` and each signing certificate
used by distributed builds.

Inspect local signing fingerprints with:

```sh
./gradlew signingReport
```

The server's `GOOGLE_NATIVE_CLIENT_IDS` must accept every possible token `aud`
and `azp` value. The production web client ID is:

```text
614768274539-5jrk37jie6415babe51ae4qiupif0m7v.apps.googleusercontent.com
```

## Testing

Run JVM tests, lint, and both build variants:

```sh
./gradlew \
  :app:testDebugUnitTest \
  :app:lintDebug \
  :app:assembleDebug \
  :app:assembleRelease
```

Run Room migration, persistence, Compose, and repository integration tests on
an emulator or connected device. The locale test fails closed unless the
runner names the app locale it expects, so pass the device locale:

```sh
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.expectedLocale=en-US
```

Before tagging a release, boot exactly one API 36 emulator or connect one API
36 device, then run the complete local release gate:

```sh
bash .github/scripts/run-local-release-gate.sh
```

The local gate runs unit tests, lint, debug and release builds, then all
instrumented tests independently at 1.0x and 2.0x font scale. Hosted CI runs the
complete suite in English and the focused RTL/accessibility suite in `ar-XB`,
each at both font scales on API 35 and 36 Google APIs emulators. Its direct
instrumentation runner rejects incomplete or unexpectedly sized test runs.

Hosted jobs use the checked-in `.github/scripts/run-android-emulator.py`
lifecycle with a fresh Google APIs AVD, the `pixel_6` profile, four CPU cores,
and 4096 MiB RAM. It starts ADB before launch and dismisses the keyguard through
WindowManager rather than injecting a key into a launcher that may not yet have
focus. Boot completion alone does not admit tests: existing readiness checks
still reject retained ANRs, failed device observations, and unhealthy windows.
Startup command output and emulator logs are retained even on failure. Packaged
release startup evidence uses `release-emulator-results/`, separate from the
smoke runner's recreated `release-smoke-results/` directory.

To exercise release packaging and every ABI probe without publishing a release,
manually run the CI workflow with `upload-release-bundle=true`. A passing
source build alone does not certify the connected or packaged-release gates.

## Release builds

Release builds enable code shrinking and resource optimization but are unsigned
by default. Production-keystore signing is intentionally excluded from the current
tag workflow. It performs two clean release builds and requires byte-identical
APK/AAB payloads, publishes clearly named `release-unsigned` artifacts, checks
that no production signature was introduced, and generates checksums, SBOMs,
and provenance attestations. Before comparing the bundles, CI normalizes only
R8's diagnostic `buildTimeNs` metadata field; executable and resource payloads
are compared unchanged.

Release-smoke jobs copy the exact unsigned APK, apply a one-use runner-temporary
CI test identity, clean-install it on a fresh emulator, launch `MainActivity`,
and complete a real two-endpoint Iroh bind/handshake using the minified target.
The matrix executes x86 on API 30, x86_64 on API 36, and both armeabi-v7a and
arm64-v8a through Android 11 Google APIs native-bridge translation. These ARM
cells execute the packaged ARM libraries; they are not native ARM hardware tests.
Installation and instrumentation explicitly select each ABI, then verify the
installed ABI, process bitness, and native-library directory before handshaking.
Each cell retains its ABI, installed-package report, instrumentation result, and
device logs. That ephemeral signed copy and key are never published.
Published artifacts cannot be installed or sent to Play until an authorized release
applies the appropriate production/upload signature.

For a future credentialed local build, set all four values below through
environment variables or private Gradle properties in
`~/.gradle/gradle.properties`:

```text
POMODOROUGH_RELEASE_STORE_FILE=/absolute/path/to/release.jks
POMODOROUGH_RELEASE_STORE_PASSWORD=...
POMODOROUGH_RELEASE_KEY_ALIAS=...
POMODOROUGH_RELEASE_KEY_PASSWORD=...
```

Never store signing credentials or keystores in this repository. A partial
configuration fails during Gradle setup rather than silently choosing an
unexpected identity. Before any future signed distribution, verify both
signatures explicitly:

```sh
./gradlew :app:bundleRelease :app:assembleRelease
jarsigner -verify -verbose -certs app/build/outputs/bundle/release/app-release.aab
apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
```

Keep Room schema JSON files under `app/schemas/` with every release so migration
tests can validate upgrade paths.

## Audio provenance

`app/src/main/res/raw/completion_chime.wav` (mono 16-bit PCM at 48 kHz) plays the
Westminster Quarters melody, which is in the public domain. The generator or
tool that produced this particular recording is unknown: `unknown-recording —
replace with first-party synth`. Until a first-party synthesized chime lands,
keep this file and do not re-encode it without updating this note.

## Shared experience contract

Navigation, timer-state language, account safety, completion guarantees,
accessibility, and localization semantics are defined in the
[cross-client experience contract](https://github.com/Pomodoro-Everywhere/pomodorough-server/blob/master/docs/client-experience-contract.md).

## Pomodorough projects

- [Server (Web/PWA and sync)](https://github.com/Pomodoro-Everywhere/pomodorough-server)
- [Apple](https://github.com/Pomodoro-Everywhere/pomodorough-apple)
- [Android (this project)](https://github.com/Pomodoro-Everywhere/pomodorough-android)
- [Desktop](https://github.com/Pomodoro-Everywhere/pomodorough-desktop)

## License

Pomodorough for Android is licensed under the GNU General Public License v3.0
or later. See [LICENSE](LICENSE). Iroh and JNA native dependency notices ship
with the app and are recorded in [IROH_THIRD_PARTY_LICENSES.md](IROH_THIRD_PARTY_LICENSES.md).
