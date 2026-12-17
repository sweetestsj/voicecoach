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
```

## Build & Toolchain Stack
- **Gradle Wrapper:** Gradle 8.10.2 (`./gradlew`) targeting JDK 21 runtime / JVM 17 bytecode.
- **Version Catalog (`gradle/libs.versions.toml`):** AGP `8.7.3`, Kotlin `2.0.21`, KSP `2.0.21-1.0.27`, Compose Compiler plugin, Compose BOM `2024.12.01` (Material 3), Room `2.6.1`, Media3 `1.4.1`, Coroutines `1.9.0`, Kotlinx Serialization JSON `1.7.3`.
- **Dependency Resolution:** `settings.gradle.kts` resolves Google Maven (`google()`), Google's public Maven Central mirror (`maven-central.storage-download.googleapis.com/maven2`), and `mavenCentral()` fallback.
- **Release R8 & Sideload Signing (`app/build.gradle.kts`, `app/proguard-rules.pro`):** Enables `isMinifyEnabled = true` and `isShrinkResources = true` with keep rules for `kotlinx.serialization` serializers, Room entities/DAOs/DB impls, and Media3 `MediaSessionService`; signs with personal release keystore (`VOICECOACH_KEYSTORE_*` env vars or untracked `keystore.properties`) when supplied or falls back cleanly to debug signing for immediate personal `adb install` sideloading.
- **Docker & Compose Reproducible Toolchain (`Dockerfile`, `.dockerignore`, `docker-compose.yml`):** Because VoiceCoach is a 100% offline native Android app (no backend service), `docker-compose.yml` defines ephemeral task services (`test`, `build`, `verify`) anchored on `x-android-base` (`eclipse-temurin:21-jdk-jammy` + Android SDK `cmdline-tools` `11076708`, `platform-tools`, `platforms;android-35`, `build-tools;34.0.0` for AGP 8.7.3 default, and `build-tools;35.0.0`). It mounts `.:/workspace` with `user: "${HOST_UID:-1000}:${HOST_GID:-1000}"` and writable `/home/gradle` + named volumes (`voicecoach-gradle-cache`, `voicecoach-android-cache`) so Linux hosts avoid root-owned build outputs, passes optional `VOICECOACH_KEYSTORE_*` env vars (defaulting to empty), and excludes `.git`, `.gradle`, `build/`, `local.properties`, `keystore.properties`, and `*.jks`/`*.keystore`/`*.p12`/`*.pem` from the Docker build context via `.dockerignore`.
- **CI (`.github/workflows/ci.yml`):** Validates `docker compose config -q` and runs `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease --stacktrace` on every PR and push to `main`.

## Concurrency & Safety Contracts
- All async state transitions, Drive Mode step callbacks, audio/TTS utterances, and preference persistence writes carry monotonic generation counters (`MonotonicGeneration`, `gen++`, wraparound-hardened at `Long.MAX_VALUE`) so superseded operations never overwrite newer state.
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
- Drive Mode is strictly audio-out ONLY and **never** opens `AudioRecord` or `MediaRecorder` (preserving stereo Bluetooth A2DP and avoiding mono HFP call mode). `RECORD_AUDIO` is requested solely from Parked Benchmark Mode, and `BenchmarkScreen` (`DisposableEffect` + `Lifecycle.Event.ON_STOP`) / `BenchmarkViewModel.onCleared()` immediately release `AudioRecord` and serialize clip cancellation via `clipLifecycleMutex` + `NonCancellable` + `activeRecordingToken` so cancelling mid-`startRecording()` never leaks a `MediaRecorder` and stale Session #1 cleanup never deletes Session #2's active recording.
- Stage 4 of the Weekly Benchmark Check stops `AudioRecordMicPitchSource` cleanly **before** opening `MediaRecorderClipRecorder`, uses an idempotent `isFinalizingStage4` guard against double-tapping Finish, and preserves live ribbon state while allowing fail-closed benchmark completion if recording fails; `BenchmarkViewModel.lockLowNote()` clears `latestFrame` and `pitchTrace` before `CAPTURING_HIGH` so low-note frames cannot bleed into high-note calibration.
- `DriveViewModel` and `DriveMediaSessionService` synchronize calibrated `VocalRange`, `ProgressionEngine` decisions (`Lv. 1..5`, tolerance tier, +1 semitone nudge, SOVT trim), and `SpokenCoachIntroGenerator` scripts from `VoiceCoachRepository` without blocking startup or flashing uncalibrated defaults.
- `RoomVoiceCoachRepository` serializes one-time legacy SharedPreferences migration, session/benchmark writes, and `VoiceCoachBackupCodec` exports/imports under `repoMutex`, keeps `calibratedLowMidi`/`calibratedHighMidi` as the authoritative user baseline (never mutating it on `recordDailySession` so `ProgressionEngine` never double-nudges), executes `@Transaction replaceAllFromBackup(...)` only after `VoiceCoachBackupCodec.decode(...)` succeeds while syncing/clearing legacy SharedPreferences bridges and ViewModels (`keepScreenOn`, cleared ranges/benchmarks), and confines `MediaPlayerVoiceTimeMachinePlayer` A/B playback strictly inside `appContext.filesDir` under `Mutex` + `MonotonicGeneration` (`gen++`, including `stopImmediateNonBlocking()` token checks) with automatic `ON_STOP`/tab-leave release.

- `ProgressComparisonEngine`, `ProgressionEngine`, `SpokenCoachIntroGenerator`, and `VoiceCoachBackupCodec` are 100% deterministic with injected `nowEpochMs` (zero wall-clock calls), strictly bounded payload/record caps, V1 legacy schema migration, and fail-closed JSON decoding (`BackupDecodeResult.Failure`) that never throws on malformed, non-finite, oversized, or unsupported future-version inputs.

## Status
- **Phase 1a (Implemented):** Multi-module `:core` + `:app` Gradle Kotlin DSL scaffold, glare-free Dark/Warm Light theme shell, `LocalReducedMotion` awareness, 3-tab navigation shell, and GitHub Actions CI.
- **Phase 1b (Implemented):** Pure `:core` music math (`NoteMath`, `VocalRange`, `VoiceFeel`), 4-round `DailyRoutineSequencer`, deterministic `WarmPianoSynth`, and `gen++`-guarded `DriveSessionStateMachine`.
- **Phase 1c (Implemented):** Thin Android audio-out PCM (`AudioTrackPcmPlayer`), offline `TextToSpeech` (`AndroidCoachTtsSpeaker`), `AndroidDriveAudioFocusController`, `DriveRoutinePlaybackCoordinator`, Media3 `DriveMediaSessionService` (`mediaPlayback` FGS + steering-wheel controls), and eyes-free `DriveModeScreen` + `DriveViewModel` with `FLAG_KEEP_SCREEN_ON` toggle and Post-Drive 1-Tap Check-In persistence.
- **Phase 2a (Implemented):** Pure `:core` `YinPitchDetector` (`E2..C6`), `ScaleAccuracyAnalyzer`, `SustainedHoldAnalyzer` (stability %, onset scoop, flat drift), `StrainGuardAnalyzer` (RMS dB Clean Top Note guard), and dual-gen-guarded `BenchmarkCheckStateMachine`.
- **Phase 2b (Implemented):** Parked `AudioRecordMicPitchSource`, `MediaRecorderClipRecorder` (AAC `.m4a`), `VocalProfilePreferenceStore`, `BenchmarkViewModel` (Range Calibration + 4-stage Benchmark Check), viewport-clamped `PitchRibbonCanvas`, and permission/lifecycle-guarded `BenchmarkScreen`.
- **Phase 3a (Implemented):** Pure `:core` `ProgressComparisonEngine` (30d/90d/All-Time deltas, UTC day streak, A/B clips), `ProgressionEngine` (`±35→20→12¢`, Lv 1–5, +1 semitone nudge, SOVT trim), `SpokenCoachIntroGenerator`, and `VoiceCoachBackupCodec` (V2 + V1 migration + fail-closed validation).
- **Phase 3b (Implemented):** Room SQLite persistence (`VoiceCoachDatabase` / `VoiceCoachDao` / `RoomVoiceCoachRepository`), one-time legacy SharedPreferences migration, atomic `@Transaction` SAF JSON backup export/import, `MediaPlayerVoiceTimeMachinePlayer` A/B playback, `ProgressViewModel`, `ProgressDashboardScreen`, and live `ProgressionEngine` + `SpokenCoachIntroGenerator` wiring in Drive Mode.
- **Phase 4 (Implemented):** Full multi-day end-to-end real-runtime integration suite (`VoiceCoachEndToEndIntegrationTest`), R8-shrunk sideloadable Release APK (`:app:assembleRelease` + `apksigner verify` + CI gate), reproducible Docker Compose `test`/`build`/`verify` workflows, and complete build/sideloading documentation.
