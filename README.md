# VoiceCoach

100% offline-first native Android (Kotlin + Jetpack Compose) daily vocal gym & objective Progress Coach, paired with a self-hosted `/voicecoach`-prefixed **Web Companion & APK Download Server** (`docker compose up -d`) designed for path-based Tailscale Funnel access.

## Modes
- **Drive Mode (Daily Default — Eyes-Free, Audio-Out Only):** 12–15 min structured 4-round vocal routine with warm electric-piano synthesis (on-device PCM on Android / Web Audio API in browser), offline `TextToSpeech` / `speechSynthesis` coaching cues, Media3 `MediaSessionService` / `navigator.mediaSession` steering-wheel controls, and Post-Drive 1-Tap Check-In (`Felt Free`, `Slight Tension`, `Tired`). Never accesses the microphone.
- **Parked / Home Benchmark & Progress Mode (Mic Enabled):** Initial range calibration (*passaggio* estimation), 4-stage Weekly Benchmark Check (YIN pitch accuracy, hold stability, onset scoop/flat drift, RMS dB Strain Guard, `.m4a` Voice Time Machine on Android), Today vs. 30/90-day Progress Coach Dashboard, Rule-Based Progression (`±35¢ → ±20¢ → ±12¢`, `Lv 1 → Lv 5`, `+1` semitone nudge, `-2` semitone SOVT recovery), and Android-compatible `VoiceCoachBackupV2` JSON export/import.

## Self-Hosted Web Companion & Tailscale Funnel (Mac mini / Linux Server)
Runs on `node:22-alpine` as a non-root container bound strictly to loopback (`127.0.0.1:${VOICECOACH_PORT:-8765}`) and prefixed at `/voicecoach` so you can publish it via Tailscale Funnel path routing even when all 3 root Funnel ports are already in use:

```bash
# 1. Clone into ~/projects on your Mac mini (or Linux host)
mkdir -p ~/projects && cd ~/projects
git clone https://github.com/sweetestsj/voicecoach.git
cd voicecoach

# 2. (Optional) Build the sideloadable Android Release APK so the Web UI can serve it
# On Linux hosts, pass HOST_UID/HOST_GID (or pre-create app/build/outputs/apk/release)
docker compose run --rm build

# 3. Start ONLY the VoiceCoach Web Companion + APK server in the background
docker compose up -d

# 4. Verify locally before exposing
curl -fsS http://127.0.0.1:8765/voicecoach/healthz

# 5. Publish via Tailscale Funnel under /voicecoach
tailscale funnel --bg --set-path=/voicecoach http://127.0.0.1:8765/voicecoach
```

- **Environment overrides:**
  - `VOICECOACH_PORT` (default `8765`): host loopback port mapped to container `:8765`.
  - `VOICECOACH_BASE_PATH` (default `/voicecoach`): URL prefix; the server handles both `${BASE_PATH}/*` and stripped `/*` paths cleanly (and `302`-redirects `/voicecoach` → `/voicecoach/` so all relative `./` assets resolve correctly).
  - `VOICECOACH_GIT_SHA` (default `dev`): passed as Docker build arg `GIT_SHA` and baked into the image `ENV VOICECOACH_GIT_SHA` (not overridden at runtime by `docker-compose.yml`, so bare `docker compose up -d` preserves the built SHA), exposed as `gitSha` on `/voicecoach/healthz` and `/voicecoach/api/status` for deterministic post-merge live-site verification (e.g. `{"ok":true,"basePath":"/voicecoach","gitSha":"<sha>"}`).
- **Mac mini LaunchAgent Auto-Deploy (60s poll, Colima-safe):**
  ```bash
  # Install (or idempotently refresh) the com.voicecoach.autodeploy LaunchAgent
  cd ~/projects/voicecoach && git pull && bash scripts/install-mac-autodeploy.sh

  # Inspect logs
  tail -f ~/Library/Logs/voicecoach-autodeploy.log

  # Uninstall cleanly
  bash scripts/install-mac-autodeploy.sh --uninstall
  ```
  - Runs `scripts/mac-auto-deploy.sh` at load and every `60s` with a `launchd`-safe `PATH` (`/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin`), exits `0` quietly if the repo/Docker daemon isn't ready yet or `HEAD == origin/main`, guards against overlapping ticks with an atomic lock directory (`/tmp/voicecoach-autodeploy.lock`), and on new commits runs `git pull --ff-only origin main`, exports `VOICECOACH_GIT_SHA=<deployed-sha>`, and runs `docker compose up -d --build --force-recreate`.
  - Configurable overrides: `VOICECOACH_REPO_DIR` (`$HOME/projects/voicecoach`), `VOICECOACH_BRANCH` (`main`), `VOICECOACH_LOCK_DIR`, `VOICECOACH_DOCKER_BIN`, `VOICECOACH_LAUNCHD_LABEL` (`com.voicecoach.autodeploy`), `VOICECOACH_PLIST_PATH`, `VOICECOACH_LOG_PATH`, `VOICECOACH_LAUNCHCTL`.
- **Web Companion unit, auto-deploy & HTTP server tests:**
  ```bash
  # Direct Node 22 run
  node --test web/test/*.test.mjs

  # Inside Docker (without local Node)
  docker compose run --rm web-test
  ```

## Android Build & Test
Requires JDK 17+ (CI uses JDK 21) and Android SDK (`compileSdk = 35`, `minSdk = 26`), or use Docker Compose for zero-local-SDK reproducible runs.

### Local Gradle
```bash
# Run pure core unit tests (<1 ms/test, zero android.* dependencies)
./gradlew :core:test

# Run Android ViewModel, Room SQLite, Media3, Compose UI & E2E verification suite
./gradlew :app:testDebugUnitTest

# Assemble debug & minified sideloadable release APKs
./gradlew :app:assembleDebug :app:assembleRelease
```

### Docker Compose (Reproducible Android Testing & Release APK Builds)
Android task services (`test`, `build`, `verify`) belong to `profiles: ["android"]` so `docker compose up -d` starts **only** the `voicecoach` web service while `docker compose run --rm <task>` continues working without `--profile`.

- **Platform architecture (`arm64` Apple Silicon vs. `amd64`):** The Android build/test image (`Dockerfile` + `x-android-base` in `docker-compose.yml`) is pinned to `platform: linux/amd64` because AGP's Linux `aapt2` binary is `linux/amd64`-only (running seamlessly via Rosetta/QEMU on Apple Silicon Macs), while the `voicecoach` web service (`Dockerfile.web`) remains native multi-arch (`arm64` on Apple Silicon). If you already built an older local `voicecoach-android:latest` image, pass `--build` once (`docker compose run --rm --build build`) to rebuild it as `linux/amd64`.

```bash
# Validate Compose configuration
docker compose config -q

# Run pure core + Android Robolectric/Room/Media3/Compose unit tests
docker compose run --rm test

# Assemble debug & minified release APKs into app/build/outputs/apk/
# (Add --build if updating an existing local voicecoach-android image)
docker compose run --rm --build build

# Run full tests, assemble debug & release APKs, and verify signature via apksigner
docker compose run --rm verify
```

- **Linux Host File Ownership (Non-1000 UIDs):** Android containers default to `1000:1000` (`${HOST_UID:-1000}:${HOST_GID:-1000}`) so `app/build/` and `.gradle/` are never root-owned. On Linux, if `app/build/outputs/apk/release` does not exist yet, run `mkdir -p app/build/outputs/apk/release` (or run `docker compose run --rm build`) before `docker compose up -d` so Docker does not create a root-owned directory. If your Linux UID/GID is not `1000`, pass your host IDs:
  ```bash
  HOST_UID=$(id -u) HOST_GID=$(id -g) docker compose run --rm test
  HOST_UID=$(id -u) HOST_GID=$(id -g) docker compose run --rm verify
  ```
- **Optional Release Keystore Passthrough:** `.dockerignore` excludes all keystores, secrets, and `local.properties` from the Docker build context. When unset, `VOICECOACH_KEYSTORE_*` defaults to empty (debug-signed release fallback). To sign with your personal keystore inside Docker without baking secrets into the image, mount it read-only and pass env vars at runtime:
  ```bash
  HOST_UID=$(id -u) HOST_GID=$(id -g) \
  VOICECOACH_KEYSTORE_FILE=/keystore/release.jks \
  VOICECOACH_KEYSTORE_PASSWORD=... \
  VOICECOACH_KEY_ALIAS=voicecoach \
  VOICECOACH_KEY_PASSWORD=... \
  docker compose run --rm -v ~/voicecoach-release.jks:/keystore/release.jks:ro build
  ```

## Signing & Sideloading (`adb install`)
The `release` build enables R8 code shrinking (`isMinifyEnabled = true`) and resource shrinking (`isShrinkResources = true`) with rules in [`app/proguard-rules.pro`](app/proguard-rules.pro).

### Option A: Quick Sideload (Debug-Signed Fallback)
If no custom keystore is configured, `:app:assembleRelease` falls back cleanly to your local debug signing key so you can build and sideload immediately:

```bash
./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

### Option B: Personal Release Keystore (Never Commit Keystores)
1. Generate a personal keystore outside git (or in an ignored path):
   ```bash
   keytool -genkey -v -keystore ~/voicecoach-release.jks \
     -keyalg RSA -keysize 2048 -validity 10000 -alias voicecoach
   ```
2. Provide credentials either via environment variables **or** an untracked `keystore.properties` at the repo root (both `*.jks`/`*.keystore` and `keystore.properties` are git-ignored):
   ```properties
   # keystore.properties (untracked)
   storeFile=/home/you/voicecoach-release.jks
   storePassword=YOUR_STORE_PASSWORD
   keyAlias=voicecoach
   keyPassword=YOUR_KEY_PASSWORD
   ```
   Or via environment variables:
   ```bash
   export VOICECOACH_KEYSTORE_FILE=/home/you/voicecoach-release.jks
   export VOICECOACH_KEYSTORE_PASSWORD=YOUR_STORE_PASSWORD
   export VOICECOACH_KEY_ALIAS=voicecoach
   export VOICECOACH_KEY_PASSWORD=YOUR_KEY_PASSWORD
   ```
3. Build, verify signature, and sideload:
   ```bash
   ./gradlew :app:assembleRelease
   /opt/android-sdk/build-tools/35.0.0/apksigner verify --print-certs \
     app/build/outputs/apk/release/app-release.apk
   adb install -r app/build/outputs/apk/release/app-release.apk
   ```

## Documentation
- [Architecture](docs/architecture.md)
- [Testing](docs/TESTING.md)
- [Engineering Principles](AGENTS.md)
