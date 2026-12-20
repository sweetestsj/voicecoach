# VoiceCoach Testing Strategy

## Three-Tier Coverage Bar
1. **Tier 1 — Fast Pure Unit Tests (`:core:test`):** Deterministic `<1 ms` JVM tests (JUnit 4 + Coroutines Test) covering pure contracts, `NoteMath`, `VocalRange`/`VoiceFeel`, 4-round `DailyRoutineSequencer`, deterministic `WarmPianoSynth` PCM invariants, `YinPitchDetector` fail-closed guards, `ScaleAccuracyAnalyzer`/`SustainedHoldAnalyzer`/`StrainGuardAnalyzer`, `ProgressComparisonEngine`/`ProgressionEngine`/`SpokenCoachIntroGenerator`/`VoiceCoachBackupCodec`, `DriveSessionStateMachine`/`BenchmarkCheckStateMachine` & `MonotonicGeneration` (`gen++`) race guards, fail-closed parsing, and anti-flash state machine gating with zero `android.*` classpath dependencies.
2. **Tier 2 — Integration / Wiring Tests (`:app:testDebugUnitTest`):** ViewModel + Coordinator + Robolectric 4.13 + Compose UI Test JUnit4 wiring tests verifying anti-flash startup backdrop, 3-tab navigation (`Drive` / `Benchmark` / `Progress`), theme & `lastVoiceFeel` persistence round-trips, `Settings.Global.ANIMATOR_DURATION_SCALE` reduced-motion propagation, `DriveRoutinePlaybackCoordinator` step progression/cancellation/AudioFocus handling, `Mutex` + `gen++` multi-threaded persistence/reload race protection, oversized >=64dp Drive controls, `FLAG_KEEP_SCREEN_ON` window lifecycle, Post-Drive 1-Tap Check-In adaptive recovery, Progress Dashboard delta/window/A-B playback/SAF backup wiring, and live `ProgressionEngine` + `SpokenCoachIntroGenerator` integration.
3. **Tier 3 — Real-Runtime Verification:** Real `WarmPianoSynth` PCM & simulated scoop/drift/dB-spike vocal waveforms piped directly into real `YinPitchDetector` → metric analyzers → `BenchmarkCheckStateMachine`, real Room SQLite `Room.inMemoryDatabaseBuilder` migrations + `@Transaction` backup export/import verification, real `MainActivity` + `VoiceCoachApplication` `Dispatchers.IO` launch verification, real Media3 `DriveMediaSessionService` + `MediaSession` + `AndroidDriveAudioFocusController` + `AudioManager` verification (`Manifest` permission invariants + foreground service notification + `prepare()`/`release()`), full multi-day E2E integration (`VoiceCoachEndToEndIntegrationTest`), and full debug + R8-shrunk release APK verification (`:app:assembleDebug`, `:app:assembleRelease`, and `apksigner verify`).

## Current Test Inventory (Phase 4: 109 Passing Tests)
- **`:core:test` — 58 tests**
  - `CoreVersionTest` (2 tests): schema metadata contract and zero `android.*` runtime dependencies.
  - `MonotonicGenerationTest` (4 tests): monotonic tokens, negative initial clamping, stale/unissued rejection, `Long.MAX_VALUE` wraparound hardening.
  - `AppShellModelsTest` (3 tests): `AppTab.fromRoute`, `ThemeMode.fromStorageKey` fail-closed parsing, `ThemeMode.toggled()`.
  - `AppShellStateMachineTest` (6 tests): default state, anti-flash readiness, stale load rejection, duplicate token rejection, user toggle superseding pending load, idempotent transitions, fail-closed key handling.
  - `NoteMathTest` (5 tests): MIDI ↔ Hz symmetry across `0..127`, signed cents math, nearest-note matching, Turkish locale safety (`Locale.ROOT`), fail-closed invalid Hz/MIDI/note strings.
  - `VocalRangeAndFeelTest` (4 tests): default `A2..E4` range & *passaggio* estimation, fail-closed invalid/inverted range sanitization, 2-semitone tension/fatigue trim & 5-semitone minimum span clamping, `VoiceFeel` parsing.
  - `DailyRoutineSequencerTest` (4 tests): deterministic 4-round structure + 10s intro, 12–15 min BPM budget compliance, Lv 1–2 vs. Lv 3–5 Eyes-Free Ear Check gating, adaptive SOVT recovery & strict range bounds.
  - `WarmPianoSynthTest` (4 tests): bit-identical PCM determinism, anti-click zero endpoints, zero clipping, Goertzel DFT fundamental frequency accuracy, chimes/silence/sequence rendering, fail-closed invalid inputs & `NaN`/`Infinity` clamping.
  - `DriveSessionStateMachineTest` (6 tests): full lifecycle (`start` → `pause`/`resume` → `advanceStep` → `COMPLETED` → `submitVoiceFeel`), `skipNext`/`skipPrev` bounds, `sessionGeneration` + `stepGeneration` stale callback rejection, `skipNext` → `skipPrev` ABA regression, `pause` → `resume` stale playback regression, and empty-plan fail-closed handling.
  - `YinPitchDetectorTest` (3 tests): real `WarmPianoSynth` PCM detection across `E2..C6` within `±3 cents`, multi-sample-rate (`16k`/`44.1k`/`48k`) `FloatArray`/`ShortArray` detection, and fail-closed handling of silence, DC offset, below-noise-floor RMS, `NaN`/`Infinity`, empty/short buffers, white noise, and invalid sample rates.
  - `PitchMetricsAnalyzersTest` (3 tests): `ScaleAccuracyAnalyzer` real-PCM 5-tone scale & fail-closed checks, `SustainedHoldAnalyzer` stability % + simulated onset scoop + simulated late flat drift on real synthesized PCM, and `StrainGuardAnalyzer` `+12 dB` strain spike rejection & strain ceiling verification.
  - `BenchmarkCheckStateMachineTest` (2 tests): full 4-stage real-PCM `YinPitchDetector` → `BenchmarkSummary` pipeline with injected deterministic clock, plus `sessionGeneration`/`stageGeneration` stale-frame rejection, cancel/restart ABA race protection, fail-closed unvoiced summary, and JSON serialization round-trip.
  - `ProgressComparisonEngineTest` (3 tests): 0/1/many benchmark handling, 30d/90d/All-Time closest-baseline selection, pitch/stability/range deltas, Free-Voice rate, UTC day streak calculation, and A/B clip pairing.
  - `ProgressionEngineTest` (3 tests): stepwise tolerance tightening (`±35¢ → ±20¢ → ±12¢`), Lv. 1 → Lv. 5 monotonic unlocks, +1 semitone nudge strictly after `>= 3` consecutive `FELT_FREE` sessions, and 2-semitone SOVT recovery override.
  - `SpokenCoachIntroGeneratorTest` (1 test): deterministic `<= 35`-word ~10-second spoken scripts across 30-day delta, fresh user baseline, and SOVT recovery modes.
  - `VoiceCoachBackupCodecTest` (5 tests): canonical V2 round-trip, V1 legacy field migration, strict `clipRelativePath` allowlist (rejecting `/data/`, `\`, `C:\`, `file://`, NUL, `..`), `decode(encode(dirtyBackup))` sanitization symmetry, and fail-closed rejection of empty, malformed, wrong-type, `NaN`, oversized, and future-version (`99`) payloads.
- **`:app:testDebugUnitTest` — 51 tests**
  - `AppShellViewModelTest` (7 tests): deterministic `StandardTestDispatcher` anti-flash hold, fail-closed read error, user toggle vs. pending load race, idempotency & persistence, 2-thread IO pool out-of-order write race regression, `reloadPersistedTheme()` vs. in-flight write race regression, and toggle during stalled reload regression.
  - `MotionReducedAwarenessTest` (2 tests): Robolectric `Settings.Global.ANIMATOR_DURATION_SCALE` threshold (`<= 0f`) and `NaN` fail-closed handling.
  - `VoiceCoachShellRobolectricTest` (4 tests): `MainActivity` launch & 3-tab navigation, theme toggle + `SharedPreferences` + `Reduced Motion` chip propagation, production `Dispatchers.IO` container startup, and deterministic `StandardTestDispatcher` anti-flash backdrop check.
  - `DriveRoutinePlaybackCoordinatorTest` (6 tests): full multi-step routine completion + focus abandonment, empty-plan fail-closed & skip boundary clamping, active-session non-interruption on empty-plan regression, `pause`/`skipNext`/`skipPrev` job cancellation & `skipNext` → `skipPrev` ABA token rejection, AudioFocus duck (`0.25f`) / transient pause & auto-resume / manual-pause suppression / permanent focus loss, and TTS timed fallback progression.
  - `DriveAudioFocusAndMedia3RobolectricTest` (6 tests): manifest `RECORD_AUDIO` declaration + Drive Mode zero-mic isolation (`MicPitchSource`/`VoiceClipRecorder` never opened), `AndroidDriveAudioFocusController` duck/transient/gain/permanent dispatch, Media3 `DriveMediaSessionService` steering-wheel Play/Pause/Next/Prev/Prepare/Release & foreground notification lifecycle honoring persisted `VoiceFeel`, pending in-memory `VoiceFeel` recovery on Media3 `play()` before disk flush regression, fail-closed PCM/TTS headless `stopImmediately()` waking, and concurrent `speak()`/`playPcm()` superseding + invalid `sampleRateHz` fail-closed regression.
  - `DriveModeScreenAndViewModelTest` (4 tests): end-to-end `MainActivity` Drive Mode UI flow (giant `E4` target, >=64dp Start/Pause/Prev/Next/Check-In buttons, Media3 FGS launch intent, `FLAG_KEEP_SCREEN_ON` window toggle + tab-dispose cleanup, Post-Drive Check-In persistence & immediate SOVT recovery badge/`D4` trim), `DriveViewModel` async startup/fail-closed/duplicate guard, slow `DrivePreferenceStore` anti-flash & safety-trim bypass regression, and 2-thread IO pool check-in write/reload race regressions.
  - `BenchmarkViewModelTest` (8 tests): real `WarmPianoSynth` PCM → `YinPitchDetector` 4-stage Benchmark flow + `mic_stop` before `clip_start` HAL ordering + `.m4a` persistence, Range Calibration (`G2..G4`) sync into `DriveViewModel` + narrow-span fail-closed guard, rapid cancel/tab-leave cleanup + fail-closed denied `AudioRecordMicPitchSource` / `MediaRecorderClipRecorder`, 2-thread IO calibration vs. reload race protection, `SharedPreferencesVocalProfilePreferenceStore` round-trip & corrupted-JSON fail-closed verification, in-flight Stage 4 `startRecording()` cancel cleanup + Session #1 vs. Session #2 race regression, Stage 4 Finish double-tap idempotency regression, and `lockLowNote()` stale `latestFrame` clearing regression.
  - `BenchmarkScreenRobolectricTest` (4 tests): denied mic permission prompt + Drive Mode zero-mic isolation, granted permission live `PitchRibbonCanvas` (`LocalReducedMotion`) + 4-stage Weekly Benchmark → summary card UI flow, tab-leave immediate mic/clip release, slow `VocalProfilePreferenceStore` anti-flash & calibration/benchmark bypass regression, and `PitchRibbonCanvas` / `LiveNoteReadout` / `BenchmarkSummaryCard` `NaN`/`Infinity` fail-closed UI regression.
  - `VoiceCoachRepositoryRoomTest` (3 tests): real `Room.inMemoryDatabaseBuilder` SQLite one-time legacy migration, progression recalculation, atomic `@Transaction` backup export/wipe/import round-trip, fail-closed corrupt JSON preserving existing rows intact, double-nudge prevention across Room/`DriveViewModel`/`ProgressViewModel` after 3 `FELT_FREE` sessions, and `MediaPlayerVoiceTimeMachinePlayer` strict `filesDir` confinement.
  - `ProgressViewModelTest` (4 tests): `DAYS_30`/`DAYS_90`/`ALL_TIME` window switching, rapid A/B clip toggle `gen++` stale-completion rejection, `onScreenStopOrLeave()` stop, SAF backup export/import banners, live `DriveViewModel` `ProgressionEngine` + `SpokenCoachIntroGenerator` integration, backup restore syncing `keepScreenOn` to `DriveViewModel` & resetting cleared range/benchmarks in `BenchmarkViewModel`, and `stopImmediateNonBlocking()` generation race regression.
  - `ProgressDashboardRobolectricTest` (2 tests): Room-backed delta cards, window tabs, A/B Voice Time Machine playback + tab-leave stop, SAF backup buttons, and slow Room startup anti-flash hold + disabled empty A/B buttons.
  - `VoiceCoachEndToEndIntegrationTest` (1 test): complete 5-step multi-day E2E journey across real `Room.inMemoryDatabaseBuilder` SQLite, Range Calibration (`G2..G4`) → zero-mic Drive Mode Media3 steering-wheel & `AudioFocus` handling, 3 `FELT_FREE` sessions (`+1` semitone nudge `G#4` + 10s Spoken Coach Intro), `TIRED` `-2` semitone SOVT recovery (`F4`), real `WarmPianoSynth` PCM → `YinPitchDetector` 4-stage Benchmark + Strain Guard + A/B Time Machine playback, and full JSON backup export → wipe → atomic restore fidelity.
- **`web/test/*.test.mjs` — 23 tests (Node 22 `node --test`)**
  - `core.test.mjs` (10 tests): pure ES module unit tests for `MonotonicGeneration`, `BenchmarkFlowGuard` (`Start -> Cancel -> Start` & cross-mode async `getUserMedia` race regression), MIDI/Hz/cents/note parsing & fail-closed boundaries, `sanitizeVocalRange` & *passaggio*, 4-round `buildDailyRoutine` (Lv 3–5 Ear Checks + SOVT recovery), real synthesized waveforms piped into real YIN `detectPitch`, `ScaleAccuracy`/`SustainedHold`/`StrainGuard` analyzers, `ProgressComparisonEngine` + `ProgressionEngine` + `SpokenCoachIntroGenerator`, Android-compatible `VoiceCoachBackupV2` codec + V1 migration + fail-closed invalid JSON, and pure-core static isolation check (zero DOM/network/storage/Node imports).
  - `server.test.mjs` (5 tests): `sanitizeBasePath`, `sanitizeGitSha` (fail-closed to `"dev"`), `VOICECOACH_GIT_SHA` env & option exposure on `/voicecoach/healthz`, `/healthz`, and `/voicecoach/api/status`, real ephemeral port `0` HTTP tests covering `/voicecoach` `302` → `/voicecoach/`, `/voicecoach/` & `/` HTML relative assets, `/voicecoach/src/core/music.mjs` `text/javascript` MIME, Release APK streaming & 404 when absent, `405` method guard, root `BASE_PATH=""`, and strict path-traversal rejection (`/%2e%2e/server.mjs`, `/voicecoach/../../../etc/passwd`, NUL byte).
  - `autodeploy.test.mjs` (8 tests): executable bit & `bash -n` syntax checks on `scripts/mac-auto-deploy.sh` and `scripts/install-mac-autodeploy.sh`, `launchd` `PATH` export & `docker-compose.yml` loopback/`GIT_SHA` invariants (including regression check that `environment:` does not clobber image-baked `VOICECOACH_GIT_SHA`), graceful exit `0` when repo is missing/non-git or `docker info` fails, quiet no-op when `HEAD == origin/main` & non-destructive active lock handling, real bare git remote fast-forward + `VOICECOACH_GIT_SHA` stamping + `docker compose up -d --build --force-recreate` via fake `docker` shim, relative `VOICECOACH_LOCK_DIR` cleanup regression, refspec injection (`+main:pwned-ref`, `main:other`, `--evil`, `HEAD`, `a..b`) fail-closed regression, idempotent LaunchAgent plist install (`RunAtLoad`, `StartInterval 60`, `bootout`/`bootstrap`) + `--uninstall` + fail-closed invalid args/missing script checks, and Bash 5.2+ `patsub_replacement` regression escaping all 5 XML chars (`& < > " '`) validated with `python3` `plistlib`.

## CI Determinism
- No wall-clock sleeps or timing-dependent assertions; injectable dispatchers (`StandardTestDispatcher` / `UnconfinedTestDispatcher`) and deterministic `CountDownLatch` coordination fixtures only.
- Robolectric 4.13 targets SDK 34 (`app/src/test/resources/robolectric.properties`) while `compileSdk` / `targetSdk` remain 35, and fetches `android-all-instrumented` from Google's Maven Central mirror (`robolectric.dependency.repo.url`).
- Every bug discovered during Adversarial QA or runtime verification gets a dedicated regression test before merge.

## Running Tests & Builds
Run the full local and CI verification suite from the repo root:
```bash
node --test web/test/*.test.mjs
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease --stacktrace
```

Individual module tasks:
```bash
node --test web/test/*.test.mjs
./gradlew :core:test
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

### Reproducible Docker Compose Runs & Live Web Service Verification
`docker-compose.yml` provides the default `voicecoach` Web Companion service, `web-test` (`profiles: ["tools"]`), and ephemeral Android SDK 35 tasks (`test`, `build`, `verify` under `profiles: ["android"]`):

```bash
# Validate docker-compose.yml syntax cleanly
docker compose config -q

# Run Web Companion pure core & HTTP server tests inside Docker
docker compose run --rm web-test

# Start ONLY the /voicecoach Web Companion container and verify live HTTP routes + gitSha build marker
VOICECOACH_GIT_SHA=testsha123 docker compose up -d --build
curl -fsS --retry 10 --retry-all-errors --retry-delay 1 http://127.0.0.1:8765/voicecoach/healthz
curl -fsS http://127.0.0.1:8765/voicecoach/api/status
curl -fsS -I http://127.0.0.1:8765/voicecoach
curl -fsS http://127.0.0.1:8765/voicecoach/ | head -n 5
docker compose down

# Run all 109 Android Tier 1–3 tests inside Docker
HOST_UID=$(id -u) HOST_GID=$(id -g) docker compose run --rm test

# Assemble debug & minified release APKs to host app/build/outputs/apk/
# (Use --build when updating an existing local voicecoach-android image)
HOST_UID=$(id -u) HOST_GID=$(id -g) docker compose run --rm --build build

# Full Android verification: 109 tests + debug/release APKs + apksigner verify
HOST_UID=$(id -u) HOST_GID=$(id -g) docker compose run --rm verify
```

Notes:
- Android task containers (`test`, `build`, `verify`) are pinned to `platform: linux/amd64` (`Dockerfile` + `x-android-base`) because AGP's Linux `aapt2` binary is `linux/amd64`-only; this enables Apple Silicon (`arm64`) Macs to build and test via Rosetta/QEMU while keeping `voicecoach` and `web-test` native multi-arch (`arm64` on Apple Silicon). Run `docker compose run --rm --build build` if updating an existing local image.
- `HOST_UID=$(id -u) HOST_GID=$(id -g)` is recommended on Linux hosts whose user ID differs from `1000` (defaults to `1000:1000`) so `app/build/` and `.gradle/` outputs remain owned by your host user.
- Optional `VOICECOACH_KEYSTORE_FILE`, `VOICECOACH_KEYSTORE_PASSWORD`, `VOICECOACH_KEY_ALIAS`, and `VOICECOACH_KEY_PASSWORD` default to empty (falling back to debug signing) and can be passed at runtime alongside a read-only keystore volume mount.

CI runs `.github/workflows/ci.yml` on every `push` to `main` and every `pull_request` targeting `main`, validating `docker compose config -q`, running `node --test web/test/*.test.mjs` under Node.js 22, and running `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease --stacktrace` under JDK 21 (`temurin`).
