# VoiceCoach

100% offline-first native Android (Kotlin + Jetpack Compose) daily vocal gym and objective Progress Coach.

## Modes
- **Drive Mode (Daily Default — Eyes-Free, Audio-Out Only):** 12–15 min structured 4-round vocal routine over car Bluetooth A2DP with warm on-device PCM piano synthesis, offline `TextToSpeech` coaching cues, Media3 `MediaSessionService` foreground playback, `AudioFocus` duck/pause handling, and steering-wheel controls. Never accesses the microphone.
- **Parked / Home Benchmark & Progress Mode (Mic Enabled):** Initial range calibration, 2-minute repeatable Weekly Benchmark Check (YIN pitch accuracy, hold stability, onset scoop/drift, RMS dB Strain Guard, `.m4a` Voice Time Machine clip), Today vs. 30/90-day Progress Coach Dashboard, A/B audio comparison, and Storage Access Framework JSON backup export/import.

## Build & Test
Requires JDK 17+ (CI uses JDK 21) and Android SDK (`compileSdk = 35`, `minSdk = 26`).

```bash
# Run pure core unit tests (<1 ms/test, zero android.* dependencies)
./gradlew :core:test

# Run Android ViewModel, Room SQLite, Media3, Compose UI & E2E verification suite
./gradlew :app:testDebugUnitTest

# Assemble debug & minified sideloadable release APKs
./gradlew :app:assembleDebug :app:assembleRelease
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
