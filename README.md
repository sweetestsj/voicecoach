# VoiceCoach

100% offline-first native Android (Kotlin + Jetpack Compose) daily vocal gym and objective Progress Coach.

## Modes
- **Drive Mode (Daily Default — Eyes-Free, Audio-Out Only):** 12–15 min structured 4-round vocal routine over car Bluetooth A2DP with warm on-device PCM piano synthesis, offline `TextToSpeech` coaching cues, Media3 `MediaSessionService` foreground playback, `AudioFocus` duck/pause handling, and steering-wheel controls. Never accesses the microphone.
- **Parked / Home Benchmark & Progress Mode (Mic Enabled):** Initial range calibration, 2-minute repeatable Weekly Benchmark Check (YIN pitch accuracy, hold stability, onset scoop/drift, RMS dB Strain Guard, `.m4a` Voice Time Machine clip), Today vs. 30/90-day Progress Coach Dashboard, A/B audio comparison, and Storage Access Framework JSON backup export/import.

## Build & Test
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

### Docker Compose (Reproducible Testing & Release APK Builds)
Because VoiceCoach is a 100% offline native Android app with no backend service, `docker-compose.yml` scopes Compose exclusively to ephemeral, reproducible test and APK build tasks using Temurin JDK 21 + Android SDK 35 (`platforms;android-35`, `build-tools;35.0.0`) with named Gradle/Android cache volumes:

```bash
# Validate Compose configuration
docker compose config -q

# Run pure core + Android Robolectric/Room/Media3/Compose unit tests
docker compose run --rm test

# Assemble debug & minified release APKs into app/build/outputs/apk/
docker compose run --rm build

# Run full tests, assemble debug & release APKs, and verify signature via apksigner
docker compose run --rm verify
```

- **Linux Host File Ownership (Non-1000 UIDs):** Containers default to `1000:1000` (`${HOST_UID:-1000}:${HOST_GID:-1000}`) so `app/build/` and `.gradle/` are never root-owned. If your Linux UID/GID is not `1000` (e.g., `1001`), pass your host IDs:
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
