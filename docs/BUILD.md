# Building DroidDive

DroidDive (package `dev.droiddive.android`; formerly Skydive for Android) is a single-module (`:app`) Kotlin + Jetpack Compose Gradle project
(package `dev.droiddive.android`, `minSdk 26`, `compileSdk`/`targetSdk 37` / platform
`android-37.1`, build-tools `37.0.0`).

Toolchain versions are pinned in `gradle/libs.versions.toml`,
`gradle/wrapper/gradle-wrapper.properties` and `gradle.properties`:

| Component | Version |
| --- | --- |
| Gradle wrapper | 9.9.4 |
| Android Gradle Plugin | 9.5.3 |
| Kotlin | 2.5.0 |
| Compose BOM | 2026.12.00 |
| JDK for Gradle | 21 recommended (17+ works; bytecode target is 17) |

Do not edit build files from docs/scripts; the lead owns `settings.gradle.kts`,
`build.gradle.kts`, `app/build.gradle.kts`, `gradle.properties` and the version catalog.

## Prerequisites

- **JDK 17 or newer** — JDK 21 is recommended and is the CI version.
- **Android SDK** with:
  - `platform-tools` (`adb`)
  - `platforms;android-37.1`
  - `build-tools;37.0.0`
  - `cmdline-tools;latest` (only needed to install packages via `sdkmanager`)
- **Bash** (for `tools/*.sh`; macOS/Linux or Git Bash/WSL on Windows).

### This sandbox

- JDK 21 lives at `/usr/lib/jvm/java-21-openjdk-amd64`.
- Android SDK lives at `/opt/android-sdk`, and `local.properties` already contains
  `sdk.dir=/opt/android-sdk`.
- `dl.google.com` is blocked/unreliable here, so `settings.gradle.kts` lists
  `maven.aliyun.com` mirrors (`/repository/google`, `/repository/public`,
  `/repository/gradle-plugin`) before `google()` / `mavenCentral()`. On a normal
  network this still works, just with mirror-first lookups.

### GitHub Actions runner

CI uses standard hosted Android tooling (`actions/setup-java@v4` Temurin 21,
`android-actions/setup-android@v3`, SDK at `/usr/local/lib/android/sdk`) and installs
`platform-tools`, `platforms;android-37.1`, `build-tools;37.0.0` via `sdkmanager`.
Mirrors in `settings.gradle.kts` are harmless there. GitHub Actions skips them and uses only the official repositories.

### Environment variables

`tools/verify.sh` and `tools/build_apk.sh` auto-detect the sandbox defaults when unset:

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64       # optional; defaults if present
export ANDROID_HOME=/opt/android-sdk                       # optional; defaults if present
export ANDROID_SDK_ROOT="$ANDROID_HOME"
```

Alternatively keep `local.properties` (`sdk.dir=/path/to/android-sdk`, git-ignored).
If you need `sdkmanager` on your PATH:

```bash
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"
```

## Build, test and lint

### One-shot verification

```bash
tools/verify.sh
```

Runs `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --stacktrace`,
then prints the debug APK path, size and SHA-256. This mirrors the CI `build` job.

### Manual Gradle commands

```bash
# Unit tests (plain JVM JUnit4)
./gradlew :app:testDebugUnitTest --stacktrace

# Android lint (warnings only; abortOnError = false in app/build.gradle.kts)
./gradlew :app:lintDebug --stacktrace

# Debug APK (applicationId dev.droiddive.android.debug)
./gradlew :app:assembleDebug --stacktrace

# Release APK (unsigned unless the signing variables below are set)
./gradlew :app:assembleRelease --stacktrace

# Everything CI runs
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --stacktrace
```

Gradle notes: `org.gradle.configuration-cache=true`, `org.gradle.caching=true`,
`org.gradle.parallel=true`, `org.gradle.jvmargs=-Xmx3g` in `gradle.properties`.
Do not run multiple Gradle builds concurrently on the 6 GB sandbox — one daemon is
already heavy; the lead owns the build/test loop.

### Building distribution APKs

```bash
# Debug only -> dist/droiddive-debug.apk + .sha256
tools/build_apk.sh

# Debug + release (requires signing env vars, see below)
tools/build_apk.sh --release
```

`dist/` is the distribution output directory (final release packaging/integration is
owned by the release worker; see `docs/RELEASE_NOTES.md` and `docs/QA_REPORT.md` when
published). Checksums are stored as `dist/<apk>.sha256`.

## Install and run on a device

Enable USB debugging, connect the phone, then:

```bash
adb devices

# Debug build — applicationId is dev.droiddive.android.debug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.droiddive.android.debug/dev.droiddive.android.MainActivity

# Useful checks
adb shell pidof dev.droiddive.android.debug
adb logcat --pid="$(adb shell pidof dev.droiddive.android.debug | tr -d '\r')"
adb uninstall dev.droiddive.android.debug
```

Notes:
- The debug variant has `applicationIdSuffix = ".debug"` and `versionNameSuffix = "-debug"`;
  the launcher activity class is still `dev.droiddive.android.MainActivity`.
- The release variant (`dev.droiddive.android`) must be uninstalled before installing the
  debug variant on the same device, and vice versa.
- A real API key is required at runtime; never bake keys into the APK, repo or CI.

## Continuous integration (`.github/workflows/ci.yml`)

Workflow name `CI`; runs on pushes to `main`, all pull requests and manual
`workflow_dispatch`. Concurrency cancels superseded pull-request runs. Workflow
permissions are `contents: read`.

### `build` job (required, `ubuntu-latest`)

1. `actions/checkout@v4`
2. `actions/setup-java@v4` — Temurin JDK 21
3. `android-actions/setup-android@v3` — installs `cmdline-tools`
4. Install SDK packages with `sdkmanager` (PATH fallback covers both
   `$ANDROID_SDK_ROOT/cmdline-tools/latest/bin` and
   `$ANDROID_HOME/cmdline-tools/latest/bin`): accepts licenses, installs
   `platform-tools`, `platforms;android-37.1`, `build-tools;37.0.0`; exports
   `ANDROID_HOME` / `ANDROID_SDK_ROOT` (`/usr/local/lib/android/sdk`) and adds
   `sdkmanager`'s dir to `GITHUB_PATH`.
5. `gradle/actions/setup-gradle@v4`
6. `chmod +x ./gradlew`
7. `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --stacktrace`
8. Uploads `test-reports` artifact (`if: always()`): `app/build/reports/tests`,
   `app/build/test-results`.
9. Uploads `droiddive-debug-apk` artifact: `app/build/outputs/apk/debug/app-debug.apk`.
10. Prints the APK SHA-256 (also written to the job step summary).

### `emulator-tests` job

Runs on every pull request and on `main`, on Android 11 (API 30) and Android 15 (API 35). The tests in
`app/src/androidTest` press Start talking in the real app and let it operate **Dive Lab**, a small app in the
test APK, through the real accessibility service, screen capture and floating bar. Results are read from
Dive Lab's screen, not from what DroidDive reports.

- Gemini and the task model are replaced by local servers with fixed answers (`FakeGemini`,
  `FakeTaskModel`), so the job needs no key and a failure points at the app. It does **not** measure how
  good the real models are.
- On API 35 it also runs `EvalReferenceTest`, which checks the tasks and the scoring of the
  [evals](EVALS.md) with scripted solutions. The evals themselves have their own workflow.
- Not covered: speech and sound, phones of other makers, and other Android versions.
- There are no automatic retries. A test that fails only sometimes has to be fixed.
- For a failed test, the `emulator-test-reports-*` artifact has a picture, the controls, the requests to
  the models and the device log.

To run them on your own computer, start an emulator (not an "ATD" image, which has no system UI), then
`./gradlew :app:connectedDebugAndroidTest`. **Never use your own phone:** the tests delete the debug
app's settings and keys and change permissions.

## Artifact and report paths

| Output | Path |
| --- | --- |
| Debug APK | `app/build/outputs/apk/debug/app-debug.apk` |
| Release APK (unsigned unless signed) | `app/build/outputs/apk/release/app-release-unsigned.apk` or `app-release.apk` |
| Unit test HTML report | `app/build/reports/tests/testDebugUnitTest/index.html` |
| Unit test XML results | `app/build/test-results/testDebugUnitTest/` |
| Lint report | `app/build/reports/lint-results-debug.html` |
| Distribution copies | `dist/droiddive-debug.apk`, `dist/droiddive-release.apk` + `.sha256` |

## Publishing a release

Push a version tag that points at a commit on `main`:

```bash
git switch main && git pull
git tag v0.1.0-alpha.4
git push origin v0.1.0-alpha.4
```

`.github/workflows/release.yml` then runs the unit tests and lint, builds the signed release APK and
publishes a GitHub release with the APK and its checksum. A failed step publishes nothing.

- The version name is the tag without the `v`. The version code is 100 plus the workflow's run number.
- Tags containing `preview`, `beta` or `rc` become pre-releases. Other tags become "Latest".
- To check the build and signing without publishing, start the "Release" workflow by hand from `main`.
- The release app (`dev.droiddive.android`) installs next to the debug app
  (`dev.droiddive.android.debug`). They do not share settings, so keep only one of them.

## Release signing

`app/build.gradle.kts` reads the key from environment variables. Never commit keystores or passwords
(`*.jks`, `*.keystore`, `keystore.properties` and `.env*` are git-ignored).

| Variable | Meaning |
| --- | --- |
| `ANDROID_KEYSTORE_FILE` | Path to the release keystore |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Key alias |
| `ANDROID_KEY_PASSWORD` | Key password |

On GitHub these come from the `release` environment, which only `main` and `v*` tags can use. There the
keystore itself is stored as `ANDROID_KEYSTORE_BASE64`. Keep a backup of the keystore and its password:
GitHub does not show secrets again, and without the key, new versions cannot update an installed app.

## Troubleshooting

- **SDK not found / `SDK location not found`**: ensure `ANDROID_HOME` (and
  `ANDROID_SDK_ROOT`) points at the SDK, or create `local.properties` with
  `sdk.dir=/opt/android-sdk` (sandbox) or your local path. Verify required packages:
  `ls "$ANDROID_HOME/platforms" "$ANDROID_HOME/build-tools"`.
- **Missing `platforms;android-37.1` / license errors**: accept licenses and install:
  `yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses` then
  `sdkmanager --install "platform-tools" "platforms;android-37.1" "build-tools;37.0.0"`.
- **Maven mirror issues** (`maven.aliyun.com` returning errors, stale/partial metadata,
  or artifacts missing on the mirror): clear the affected Gradle cache entries or run
  with `--refresh-dependencies`. `settings.gradle.kts` lists `google()` and
  `mavenCentral()` after the mirrors, but Gradle keeps the first repository that has
  metadata; a corrupted mirror entry can stick. Delete
  `~/.gradle/caches/modules-2/files-2.1/<group>` (or `~/.gradle/caches/modules-2/metadata-*`)
  and retry. In the sandbox, `dl.google.com` is blocked, so removing the mirrors will
  not work here; on normal networks the fallbacks are used.
- **Configuration cache problems** (stale task graph, serialization errors after build
  file edits): retry with `--no-configuration-cache` or
  `./gradlew --stop && ./gradlew ... --no-configuration-cache`; remove
  `.gradle/configuration-cache` if needed.
- **Daemon OOM / `Java heap space` / Gradle killed**: the sandbox has ~6 GB RAM and
  `gradle.properties` sets `-Xmx3g`. Stop stray daemons (`./gradlew --stop`), avoid
  concurrent builds, and lower memory if needed:
  `./gradlew ... -Dorg.gradle.jvmargs="-Xmx2g -Dfile.encoding=UTF-8" --no-daemon`.
- **Kotlin daemon crashes / metaspace errors**: `./gradlew --stop` and rebuild;
  optionally run with `-Dkotlin.compiler.execution.strategy=in-process` for a
  low-memory machine.
- **`./gradlew: Permission denied`**: `chmod +x gradlew`.
- **Lint fails CI**: `lint { abortOnError = false }` is set, so lint findings are
  warnings; inspect `app/build/reports/lint-results-debug.html` if the task itself errors.
- **CI SDK install fails**: open the `Install Android SDK packages` log; the workflow
  prints the detected `sdkmanager` path and lists any `sdkmanager` found under
  `ANDROID_SDK_ROOT` on failure.
- **Emulator tests fail**: open the `emulator-test-reports-*` artifact of the run; see `emulator-tests`
  above.
