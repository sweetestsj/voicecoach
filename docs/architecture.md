# VoiceCoach Architecture

## Design Philosophy: Pure Core, Thin Shell
VoiceCoach enforces a strict module boundary between deterministic domain logic and Android platform I/O:

```
:core (Pure Kotlin/JVM — zero android.* imports, JVM 17 target, <1 ms tests)
  ├── CoreVersion.kt           Module metadata & schema version constants
  ├── music/
  │   ├── NoteMath.kt               MIDI ↔ Hz (`A4 = 440.0 Hz`), signed cents error, nearest note, fail-closed `Locale.ROOT` parser
  │   ├── VocalRange.kt             Sanitized vocal range (`A2..E4` default), ~67% *passaggio* estimation, 2-semitone safety trim
  │   ├── VoiceFeel.kt              Post-Drive check-in ratings (`FELT_FREE`, `SLIGHT_TENSION`, `TIRED`)
  │   └── DailyRoutineSequencer.kt  Deterministic 4-round 12–15 min vocal gym + Lv 3–5 Eyes-Free Ear Checks + SOVT recovery
  ├── synth/
  │   └── WarmPianoSynth.kt         Deterministic anti-click, zero-clipping 16-bit PCM electric-piano & chime synthesizer
  ├── state/
  │   ├── MonotonicGeneration.kt       Thread-safe monotonic `gen++` async race guard
  │   ├── AppShellModels.kt            `AppTab` (Drive/Benchmark/Progress), `ThemeMode` (Dark/Light), `AppShellState`
  │   ├── AppShellStateMachine.kt      Gen-guarded settings load, idempotent tab/theme transitions, fail-closed parsing
  │   ├── DriveSessionStateMachine.kt  Gen-guarded Drive Mode lifecycle (start/pause/resume/skip/advance/complete/check-in)
  │   └── BenchmarkCheckStateMachine.kt Dual `sessionGeneration` + `stageGeneration` 4-stage Benchmark Check lifecycle
  ├── pitch/
  │   ├── YinPitchDetector.kt          Pure YIN detector (CMND + threshold + parabolic interpolation, `E2..C6`, fail-closed)
  │   ├── ScaleAccuracyAnalyzer.kt     5-tone scale average/per-note cents error analyzer
  │   ├── SustainedHoldAnalyzer.kt     5s hold `% on-pitch stability`, onset scoop & late flat drift analyzer
  │   └── StrainGuardAnalyzer.kt       Clean Top Note RMS dB Strain Guard (`+8.0 dB` default ceiling)
  ├── progress/
  │   ├── ProgressModels.kt           `@Serializable DailySessionRecord`, `BenchmarkHistoryRecord`, `ComparisonWindow`
  │   ├── ProgressComparisonEngine.kt Deterministic Today vs. 30d/90d/All-Time deltas, UTC streaks, & A/B clip pairs
  │   ├── ProgressionEngine.kt        Rule-based tolerance (`±35→20→12¢`), Lv 1–5 unlock, +1 semitone nudge, SOVT trim
  │   ├── SpokenCoachIntroGenerator.kt Crisp <=35-word ~10s spoken intro summarizing 30d delta & today's top note
  │   └── VoiceCoachBackupCodec.kt    Versioned JSON backup (`schemaVersion = 2`), V1 migration, strictly fail-closed parser

:app (Thin Android Shell — Kotlin + Jetpack Compose Material 3, minSdk 26 / targetSdk 35 / compileSdk 35)
  ├── VoiceCoachApplication.kt  App container wiring Room DB, repository, audio/TTS/AudioFocus/mic/clip/TimeMachine player + test hook
  ├── MainActivity.kt           Edge-to-edge activity host, parked-only `RECORD_AUDIO` launcher, SAF backup launchers, Media3 FGS launcher
  ├── data/
  │   ├── ThemePreferenceStore.kt        SharedPreferences theme persistence (lazy load, fail-closed) + `AppContainer`
  │   ├── DrivePreferenceStore.kt        SharedPreferences persistence for Post-Drive `lastVoiceFeel` (lazy load, fail-closed)
  │   ├── VocalProfilePreferenceStore.kt SharedPreferences bridge for calibrated `VocalRange`, `BenchmarkSummary`, & `.m4a` clip path
  │   └── db/
  │       ├── VoiceCoachEntities.kt      Room `@Entity` models (`VocalProfileEntity`, `DailySessionEntity`, `BenchmarkEntity`)
  │       ├── VoiceCoachDao.kt           Reactive `Flow` queries + `@Transaction` atomic `replaceAllFromBackup(...)`
  │       ├── VoiceCoachDatabase.kt      Room SQLite DB (`voicecoach.db`, `version = 1`)
  │       └── VoiceCoachRepository.kt    `Mutex`-serialized legacy migration, progression updates, & fail-closed JSON export/import
  ├── audio/
  │   ├── PcmAudioPlayer.kt                  `AudioTrackPcmPlayer` (`USAGE_MEDIA` / `CONTENT_TYPE_MUSIC`, A2DP stereo, `gen++` & timed fallback)
  │   ├── CoachTtsSpeaker.kt                 `AndroidCoachTtsSpeaker` (offline `TextToSpeech`, `gen++` utterance/init cancellation & timed fallback)
  │   ├── DriveAudioFocusController.kt       `AndroidDriveAudioFocusController` (duck on Maps cues, transient pause/auto-resume, permanent pause)
  │   ├── DriveRoutinePlaybackCoordinator.kt Cancellable coroutine coordinator tying `DriveSessionStateMachine` to PCM, TTS & AudioFocus
  │   ├── DriveMediaSessionService.kt        Media3 `MediaSessionService` + `DriveMediaSessionPlayer` (`mediaPlayback` FGS + steering-wheel controls)
  │   └── VoiceTimeMachinePlayer.kt          `MediaPlayerVoiceTimeMachinePlayer` confined strictly to `filesDir`, `Mutex` + `gen++` A/B race safe
  ├── mic/
  │   ├── MicPitchSource.kt         `AudioRecordMicPitchSource` (`VOICE_RECOGNITION`/`MIC`, 16-bit mono `44100 Hz`, `gen++`, parked-only)
  │   └── VoiceClipRecorder.kt      `MediaRecorderClipRecorder` (`MPEG_4`/`AAC` `44100 Hz` `96 kbps` `.m4a`, `Mutex`+`gen++`, delete-on-cancel)
  ├── ui/
  │   ├── AppShellViewModel.kt  Gen-guarded ViewModel delegating state to `AppShellStateMachine` & syncing `VoiceCoachRepository`
  │   ├── VoiceCoachApp.kt      Anti-flash startup backdrop + 3-tab NavigationBar shell (`Drive`, `Benchmark`, `Progress`)
  │   ├── drive/
  │   │   ├── DriveViewModel.kt   `VoiceCoachRepository` + `ProgressionEngine` + `SpokenCoachIntroGenerator` + check-in persistence
  │   │   └── DriveModeScreen.kt  Giant glanceable Drive Mode UI, >=64dp controls, `FLAG_KEEP_SCREEN_ON` toggle & 1-Tap Check-In
  │   ├── benchmark/
  │   │   ├── BenchmarkViewModel.kt  Parked Range Calibration & 4-stage Weekly Benchmark coordinator persisting to Room (`Mutex` + `gen++`)
  │   │   ├── PitchRibbonCanvas.kt   Viewport-clamped Compose `Canvas` live pitch ribbon honoring `LocalReducedMotion`
  │   │   └── BenchmarkScreen.kt     Permission-aware Range Calibration & Weekly Benchmark UI with `ON_STOP`/dispose mic release
  │   ├── progress/
  │   │   ├── ProgressViewModel.kt       Reactive `ProgressComparisonEngine`, `ProgressionEngine`, A/B playback & SAF backup ViewModel
  │   │   └── ProgressDashboardScreen.kt Window selector (`30d/90d/All-Time`), delta cards, A/B Voice Time Machine & SAF export/import UI
  │   └── theme/                `VoiceCoachTheme` (glare-free Dark default + Warm Light), `LocalReducedMotion`

web/ (Self-Hosted Web Companion & APK Server — Zero-Dependency Node 22 + Pure ES Modules)
  ├── src/core/             (Pure ES modules — zero DOM/network/storage/Node imports, <1 ms tests)
  │   ├── generation.mjs    MonotonicGeneration (`gen++`, wraparound-safe) async race guard
  │   ├── music.mjs         MIDI ↔ Hz, cents, fail-closed note parser, range & *passaggio*, 4-round routine sequencer
  │   ├── pitch.mjs         Pure YIN detector, AC RMS dB, ScaleAccuracy, SustainedHold & StrainGuard analyzers
  │   └── progress.mjs      30/90d/All-Time comparison, Progression Engine, Spoken Intro & Android-compatible `VoiceCoachBackupV2`
  ├── public/               (Thin offline-capable Browser Shell — zero external CDNs, strictly relative `./` URLs)
  │   ├── index.html        Anti-flash inline theme script + Drive / Benchmark / Progress 3-tab shell
  │   ├── styles.css        Glare-free Dark default + Warm Light palette, `prefers-reduced-motion`, >=68px Drive buttons
  │   └── app.js            Web Audio warm piano + `speechSynthesis` + `mediaSession` Drive Mode; Parked `getUserMedia` YIN Ribbon; Backup & APK card
  ├── server.mjs            Zero-dependency Node 22 HTTP server (`createVoiceCoachServer`) supporting `${BASE_PATH}/*` and `/*` plus sanitized `gitSha`
  └── test/                 `node --test` suites (`core.test.mjs`, `server.test.mjs`, `autodeploy.test.mjs`)

scripts/ (Mac mini LaunchAgent Auto-Deploy Tooling — Bash, Colima-safe)
  ├── mac-auto-deploy.sh         60s `launchd` poller (minimal-PATH export, graceful skip when repo/Docker absent, atomic lock dir, `git pull --ff-only`, `VOICECOACH_GIT_SHA` stamp, `docker compose up -d --build --force-recreate`)
  └── install-mac-autodeploy.sh  Idempotent macOS `launchd` installer (`RunAtLoad`, `StartInterval=60`, XML escaping, atomic plist write, `bootout`/`bootstrap`, `--uninstall`)
```

## Build & Toolchain Stack
- **Gradle Wrapper:** Gradle 8.10.2 (`./gradlew`) targeting JDK 21 runtime / JVM 17 bytecode.
- **Version Catalog (`gradle/libs.versions.toml`):** AGP `8.7.3`, Kotlin `2.0.21`, KSP `2.0.21-1.0.27`, Compose Compiler plugin, Compose BOM `2024.12.01` (Material 3), Room `2.6.1`, Media3 `1.4.1`, Coroutines `1.9.0`, Kotlinx Serialization JSON `1.7.3`.
- **Dependency Resolution:** `settings.gradle.kts` resolves Google Maven (`google()`), Google's public Maven Central mirror (`maven-central.storage-download.googleapis.com/maven2`), and `mavenCentral()` fallback.
- **Release R8 & Sideload Signing (`app/build.gradle.kts`, `app/proguard-rules.pro`):** Enables `isMinifyEnabled = true` and `isShrinkResources = true` with keep rules for `kotlinx.serialization` serializers, Room entities/DAOs/DB impls, and Media3 `MediaSessionService`; signs with personal release keystore (`VOICECOACH_KEYSTORE_*` env vars or untracked `keystore.properties`) when supplied or falls back cleanly to debug signing for immediate personal `adb install` sideloading.
- **Docker & Compose Stack (`Dockerfile`, `Dockerfile.web`, `.dockerignore`, `docker-compose.yml`):**
  - `voicecoach` (default service on `docker compose up -d`): Built from `Dockerfile.web` (`node:22-alpine`, non-root `node` user) as a native multi-arch image (`arm64` on Apple Silicon, `amd64` on x86_64), bound strictly to loopback (`127.0.0.1:${VOICECOACH_PORT:-8765}:8765`, Colima-safe) with `BASE_PATH=${VOICECOACH_BASE_PATH:-/voicecoach}`, `GIT_SHA`/`VOICECOACH_GIT_SHA` build marker (default `dev`, sanitized fail-closed by `sanitizeGitSha` and returned in `/healthz` and `/api/status`), read-only mount `./app/build/outputs/apk/release:/apk:ro`, and healthcheck hitting `http://127.0.0.1:8765/voicecoach/healthz`.
  - `web-test` (`profiles: ["tools"]`): Runs `node --test /app/test/*.test.mjs` inside the native multi-arch `Dockerfile.web` image.
  - `test`, `build`, `verify` (`profiles: ["android"]`): Ephemeral Gradle/Android SDK 35 task containers (`FROM --platform=linux/amd64 eclipse-temurin:21-jdk-jammy`, `platform: linux/amd64` under `x-android-base`) pinned to `linux/amd64` so AGP's `linux/amd64`-only `aapt2` binary runs reliably on Apple Silicon (`arm64`) Macs as well as x86_64 Linux, with named Gradle/Android caches (`voicecoach-gradle-cache`, `voicecoach-android-cache`) and `HOST_UID`/`HOST_GID` ownership mapping so `docker compose up -d` starts only `voicecoach` while `docker compose run --rm test|build|verify` (or `docker compose run --rm --build build` when refreshing an existing local image) work directly without `--profile`.
- **CI (`.github/workflows/ci.yml`):** Validates `docker compose config -q`, runs `node --test web/test/*.test.mjs` under Node.js 22, and runs `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease --stacktrace` under JDK 21 on every PR and push to `main`.

## Concurrency & Safety Contracts
- All async state transitions, Drive Mode step callbacks, audio/TTS utterances, and preference persistence writes carry monotonic generation counters (`MonotonicGeneration`, `gen++`, wraparound-hardened at `Long.MAX_VALUE` in Kotlin and `Number.MAX_SAFE_INTEGER` in JS) so superseded operations never overwrite newer state.
- `DriveSessionStateMachine.advanceStep` validates `sessionGeneration`, `stepGeneration` (incremented on `start`, `advanceStep`, `skipNext`, `skipPrev`, `pause`, `resume`, `complete`, and `reset`), and `expectedStepIndex` atomically so stale audio callbacks cannot double-skip or trigger `skipNext` → `skipPrev` / `pause` → `resume` ABA races.
- `DriveRoutinePlaybackCoordinator` tracks `pausedByTransientFocusLoss` strictly so `AUDIOFOCUS_GAIN` auto-resumes **only** when paused by `AUDIOFOCUS_LOSS_TRANSIENT` (never overriding a manual user pause or permanent `AUDIOFOCUS_LOSS`), while `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK` smoothly attenuates both PCM and TTS output (`0.25f`).
- `AudioTrackPcmPlayer` and `AndroidCoachTtsSpeaker` fail closed without throwing in headless or unavailable-audio environments, reject invalid PCM sample rates outside `8_000..192_000 Hz` without sleeping, complete/stop superseded concurrent calls atomically under lock so they never orphan, wake cleanly on `stopImmediately()`, and synchronize track/engine lifecycles to prevent concurrent `stop()` / `release()` or `OnInitListener` initialization races.
- `DriveRoutinePlaybackCoordinator.startRoutine` validates `released || plan.steps.isEmpty()` before cancelling or stopping active playback so invalid/empty routines fail closed without interrupting an active session.
- `DriveMediaSessionService` (`foregroundServiceType="mediaPlayback"`) attaches `DriveMediaSessionPlayer` (`SimpleBasePlayer`) to `MediaSession` via `addSession(...)` in `onCreate()`, satisfies Android's foreground-service start contract synchronously in `onStartCommand(...)`, handles `COMMAND_PREPARE` and `COMMAND_RELEASE` cleanly, prefers pending in-memory `coordinator.state.value.selectedVoiceFeel` over un-flushed disk state when starting from steering-wheel `play()`, and maps Play/Pause, Next, and Previous commands directly to `DriveRoutinePlaybackCoordinator`.
- `AppShellViewModel` and `DriveViewModel` serialize preference reads and writes under per-ViewModel `Mutex` (`storageMutex`) and validate write generation inside the lock so multi-threaded `Dispatchers.IO` pools cannot reorder writes or overwrite newer user selections with stale reads; `DriveViewModel.startSession()` also gates on `isLoaded` so unadapted routines cannot start before persisted safety preferences resolve.
- Cold launch holds a dark glare-free backdrop (`!uiState.isSettingsLoaded || !driveUiState.isLoaded || !benchmarkUiState.isLoaded || !progressUiState.isLoaded`, matched by XML windowBackground `#0B0F14`) until Room initialization/migration and all stores resolve, preventing light/dark flashes and uncalibrated `A2..E4` flashes.
- All parsers (`AppTab.fromRoute`, `ThemeMode.fromStorageKey`, `NoteMath.parseNoteName`, `VoiceFeel.fromStorageKey`), DSP synthesizers (`WarmPianoSynth`), `PitchRibbonCanvas`, `LiveNoteReadout`, and system motion readers (`isSystemReducedMotionEnabled`) guard `.isFinite()` and fail closed without throwing uncaught exceptions or rendering `NaN` geometry/text.
- When prior `VoiceFeel` is `SLIGHT_TENSION` or `TIRED`, `DailyRoutineSequencer` trims 2 semitones off the effective top note (clamped at `lowMidi + 5`) and prioritizes SOVT recovery; submitting a check-in on `DriveModeScreen` updates `DriveUiState.isSovtRecoveryMode` and `activeEffectiveTopNote` immediately for the next session.
- `BenchmarkCheckStateMachine` enforces independent `sessionGeneration` and `stageGeneration` (`MonotonicGeneration`) tokens on `setTargetMidi`, `ingestFrame`, and `advanceStage` while clearing stage buffers on `cancel()`/`reset()`, preventing delayed mic frames from leaking across stages or cancel/restart ABA cycles.
- `YinPitchDetector` and all pitch metric analyzers (`ScaleAccuracyAnalyzer`, `SustainedHoldAnalyzer`, `StrainGuardAnalyzer`) operate purely on Kotlin primitive arrays/collections with zero `android.*` dependencies and fail closed without throwing on silence, constant DC bias, below-noise-floor RMS, `NaN`/`Infinity` samples, empty/short buffers, or invalid sample rates (`!in 8_000..192_000`).
- Drive Mode is strictly audio-out ONLY and **never** opens `AudioRecord` / `MediaRecorder` on Android or `getUserMedia` in the Web Companion (preserving stereo Bluetooth A2DP and avoiding mono HFP call mode). Mic capture is gated solely to Parked Benchmark Mode, immediately releasing streams on cancel, completion, tab switch, `ON_STOP`/`pagehide`, or `visibilitychange` (including if permission resolves after leaving).
- Stage 4 of the Weekly Benchmark Check stops `AudioRecordMicPitchSource` cleanly **before** opening `MediaRecorderClipRecorder`, uses an idempotent `isFinalizingStage4` guard against double-tapping Finish, and preserves live ribbon state while allowing fail-closed benchmark completion if recording fails; `BenchmarkViewModel.lockLowNote()` clears `latestFrame` and `pitchTrace` before `CAPTURING_HIGH` so low-note frames cannot bleed into high-note calibration.
- `DriveViewModel` and `DriveMediaSessionService` synchronize calibrated `VocalRange`, `ProgressionEngine` decisions (`Lv. 1..5`, tolerance tier, +1 semitone nudge, SOVT trim), and `SpokenCoachIntroGenerator` scripts from `VoiceCoachRepository` without blocking startup or flashing uncalibrated defaults.
- `RoomVoiceCoachRepository` serializes one-time legacy SharedPreferences migration, session/benchmark writes, and `VoiceCoachBackupCodec` exports/imports under `repoMutex`, keeps `calibratedLowMidi`/`calibratedHighMidi` as the authoritative user baseline (never mutating it on `recordDailySession` so `ProgressionEngine` never double-nudges), executes `@Transaction replaceAllFromBackup(...)` only after `VoiceCoachBackupCodec.decode(...)` succeeds while syncing/clearing legacy SharedPreferences bridges and ViewModels (`keepScreenOn`, cleared ranges/benchmarks), and confines `MediaPlayerVoiceTimeMachinePlayer` A/B playback strictly inside `appContext.filesDir` under `Mutex` + `MonotonicGeneration` (`gen++`, including `stopImmediateNonBlocking()` token checks) with automatic `ON_STOP`/tab-leave release.
- `ProgressComparisonEngine`, `ProgressionEngine`, `SpokenCoachIntroGenerator`, and `VoiceCoachBackupCodec` (both Kotlin `:core` and ES module `web/src/core/progress.mjs`) are 100% deterministic with injected `nowEpochMs` (zero wall-clock calls), strictly bounded payload/record caps, V1 legacy schema migration, and fail-closed JSON decoding that never throws on malformed, non-finite, oversized, or unsupported future-version inputs.
- **Web HTTP Server Security & Tailscale Funnel Prefix (`web/server.mjs`):**
  - Supports both `${BASE_PATH}/*` (default `/voicecoach/*`) and stripped `/*` paths so `tailscale funnel --bg --set-path=/voicecoach http://127.0.0.1:8765/voicecoach` works regardless of whether the proxy strips or preserves the path prefix, and `302`-redirects `/voicecoach` → `/voicecoach/` so strictly relative `./` URLs resolve inside `/voicecoach/`.
  - Confines static serving strictly to `web/public` and `web/src/core` via `path.resolve` + `fs.realpath` canonical prefix validation; rejects traversal (`..`, `%2e%2e`, NUL bytes, backslashes, dotfiles) with `403`, restricts HTTP methods strictly to `GET` and `HEAD` (`405`), and streams the optional R8 release APK from `APK_PATH` with `application/vnd.android.package-archive`.

## Status
- **Phase 1a (Implemented):** Multi-module `:core` + `:app` Gradle Kotlin DSL scaffold, glare-free Dark/Warm Light theme shell, `LocalReducedMotion` awareness, 3-tab navigation shell, and GitHub Actions CI.
- **Phase 1b (Implemented):** Pure `:core` music math (`NoteMath`, `VocalRange`, `VoiceFeel`), 4-round `DailyRoutineSequencer`, deterministic `WarmPianoSynth`, and `gen++`-guarded `DriveSessionStateMachine`.
- **Phase 1c (Implemented):** Thin Android audio-out PCM (`AudioTrackPcmPlayer`), offline `TextToSpeech` (`AndroidCoachTtsSpeaker`), `AndroidDriveAudioFocusController`, `DriveRoutinePlaybackCoordinator`, Media3 `DriveMediaSessionService` (`mediaPlayback` FGS + steering-wheel controls), and eyes-free `DriveModeScreen` + `DriveViewModel` with `FLAG_KEEP_SCREEN_ON` toggle and Post-Drive 1-Tap Check-In persistence.
- **Phase 2a (Implemented):** Pure `:core` `YinPitchDetector` (`E2..C6`), `ScaleAccuracyAnalyzer`, `SustainedHoldAnalyzer` (stability %, onset scoop, flat drift), `StrainGuardAnalyzer` (RMS dB Clean Top Note guard), and dual-gen-guarded `BenchmarkCheckStateMachine`.
- **Phase 2b (Implemented):** Parked `AudioRecordMicPitchSource`, `MediaRecorderClipRecorder` (AAC `.m4a`), `VocalProfilePreferenceStore`, `BenchmarkViewModel` (Range Calibration + 4-stage Benchmark Check), viewport-clamped `PitchRibbonCanvas`, and permission/lifecycle-guarded `BenchmarkScreen`.
- **Phase 3a (Implemented):** Pure `:core` `ProgressComparisonEngine` (30d/90d/All-Time deltas, UTC day streak, A/B clips), `ProgressionEngine` (`±35→20→12¢`, Lv 1–5, +1 semitone nudge, SOVT trim), `SpokenCoachIntroGenerator`, and `VoiceCoachBackupCodec` (V2 + V1 migration + fail-closed validation).
- **Phase 3b (Implemented):** Room SQLite persistence (`VoiceCoachDatabase` / `VoiceCoachDao` / `RoomVoiceCoachRepository`), one-time legacy SharedPreferences migration, atomic `@Transaction` SAF JSON backup export/import, `MediaPlayerVoiceTimeMachinePlayer` A/B playback, `ProgressViewModel`, `ProgressDashboardScreen`, and live `ProgressionEngine` + `SpokenCoachIntroGenerator` wiring in Drive Mode.
- **Phase 4 (Implemented):** Full multi-day end-to-end real-runtime integration suite (`VoiceCoachEndToEndIntegrationTest`), R8-shrunk sideloadable Release APK (`:app:assembleRelease` + `apksigner verify` + CI gate), reproducible Docker Compose `test`/`build`/`verify` workflows, and complete build/sideloading documentation.
- **Phase 5 (Implemented — Issue #19):** Self-hosted `/voicecoach`-prefixed Web Companion (`web/src/core/` pure ES modules + `web/public/` zero-CDN responsive shell + `web/server.mjs` zero-dependency Node 22 HTTP & APK server), `Dockerfile.web`, default `docker compose up -d` service for Tailscale Funnel `--set-path=/voicecoach`, and `node --test` CI integration.
- **Phase 5b (Implemented — Issue #23):** Mac mini `launchd` LaunchAgent auto-deploy scripts (`scripts/mac-auto-deploy.sh`, `scripts/install-mac-autodeploy.sh`), `GIT_SHA` / `VOICECOACH_GIT_SHA` live-verification marker across `Dockerfile.web`, `docker-compose.yml`, and `web/server.mjs` (`/healthz` & `/api/status`), automated shell/git/launchd tests (`web/test/autodeploy.test.mjs`), and standing Auto-Deploy + Auto-Merge + Live-Verification Discipline in `AGENTS.md`.
