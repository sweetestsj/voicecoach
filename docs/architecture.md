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
  │   ├── MonotonicGeneration.kt    Thread-safe monotonic `gen++` async race guard
  │   ├── AppShellModels.kt         `AppTab` (Drive/Benchmark/Progress), `ThemeMode` (Dark/Light), `AppShellState`
  │   ├── AppShellStateMachine.kt   Gen-guarded settings load, idempotent tab/theme transitions, fail-closed parsing
  │   └── DriveSessionStateMachine.kt Gen-guarded Drive Mode lifecycle (start/pause/resume/skip/advance/complete/check-in)
  ├── pitch/      [Phase 2a] YIN pitch detector, stability, scoop/drift, RMS dB Strain Guard
  └── progress/   [Phase 3a] Today vs. 30/90d comparison, rule-based progression, spoken intro, JSON backup schema

:app (Thin Android Shell — Kotlin + Jetpack Compose Material 3, minSdk 26 / targetSdk 35 / compileSdk 35)
  ├── VoiceCoachApplication.kt  App container wiring real audio/TTS/AudioFocus/preference stores + test injection hook
  ├── MainActivity.kt           Edge-to-edge activity host synced to resolved theme + foreground Media3 service launcher
  ├── data/
  │   ├── ThemePreferenceStore.kt SharedPreferences theme persistence (lazy load, fail-closed) + `AppContainer`
  │   └── DrivePreferenceStore.kt SharedPreferences persistence for Post-Drive `lastVoiceFeel` (lazy load, fail-closed)
  ├── audio/
  │   ├── PcmAudioPlayer.kt                  `AudioTrackPcmPlayer` (`USAGE_MEDIA` / `CONTENT_TYPE_MUSIC`, A2DP stereo, `gen++` & timed fallback)
  │   ├── CoachTtsSpeaker.kt                 `AndroidCoachTtsSpeaker` (offline `TextToSpeech`, `gen++` utterance/init cancellation & timed fallback)
  │   ├── DriveAudioFocusController.kt       `AndroidDriveAudioFocusController` (duck on Maps cues, transient pause/auto-resume, permanent pause)
  │   ├── DriveRoutinePlaybackCoordinator.kt Cancellable coroutine coordinator tying `DriveSessionStateMachine` to PCM, TTS & AudioFocus
  │   └── DriveMediaSessionService.kt        Media3 `MediaSessionService` + `DriveMediaSessionPlayer` (`mediaPlayback` FGS + steering-wheel controls)
  ├── ui/
  │   ├── AppShellViewModel.kt  Gen-guarded ViewModel delegating state to `AppShellStateMachine`
  │   ├── VoiceCoachApp.kt      Anti-flash startup backdrop + 3-tab NavigationBar shell (`Drive`, `Benchmark`, `Progress`)
  │   ├── drive/
  │   │   ├── DriveViewModel.kt   Mutex + `gen++` serialized `lastVoiceFeel` store + live coordinator binding
  │   │   └── DriveModeScreen.kt  Giant glanceable Drive Mode UI, >=64dp controls, `FLAG_KEEP_SCREEN_ON` toggle & 1-Tap Check-In
  │   └── theme/                `VoiceCoachTheme` (glare-free Dark default + Warm Light), `LocalReducedMotion`
  ├── mic/        [Phase 2b] AudioRecord PCM capture, MediaRecorder AAC .m4a Voice Time Machine
  └── persistence/[Phase 3b] Room SQLite DB, SAF JSON export/import
```

## Build & Toolchain Stack
- **Gradle Wrapper:** Gradle 8.10.2 (`./gradlew`) targeting JDK 21 runtime / JVM 17 bytecode.
- **Version Catalog (`gradle/libs.versions.toml`):** AGP `8.7.3`, Kotlin `2.0.21`, KSP `2.0.21-1.0.27`, Compose Compiler plugin, Compose BOM `2024.12.01` (Material 3), Room `2.6.1`, Media3 `1.4.1`, Coroutines `1.9.0`, Kotlinx Serialization JSON `1.7.3`.
- **Dependency Resolution:** `settings.gradle.kts` resolves Google Maven (`google()`), Google's public Maven Central mirror (`maven-central.storage-download.googleapis.com/maven2`), and `mavenCentral()` fallback.

## Concurrency & Safety Contracts
- All async state transitions, Drive Mode step callbacks, audio/TTS utterances, and preference persistence writes carry monotonic generation counters (`MonotonicGeneration`, `gen++`, wraparound-hardened at `Long.MAX_VALUE`) so superseded operations never overwrite newer state.
- `DriveSessionStateMachine.advanceStep` validates `sessionGeneration`, `stepGeneration` (incremented on `start`, `advanceStep`, `skipNext`, `skipPrev`, `pause`, `resume`, `complete`, and `reset`), and `expectedStepIndex` atomically so stale audio callbacks cannot double-skip or trigger `skipNext` → `skipPrev` / `pause` → `resume` ABA races.
- `DriveRoutinePlaybackCoordinator` tracks `pausedByTransientFocusLoss` strictly so `AUDIOFOCUS_GAIN` auto-resumes **only** when paused by `AUDIOFOCUS_LOSS_TRANSIENT` (never overriding a manual user pause or permanent `AUDIOFOCUS_LOSS`), while `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK` smoothly attenuates both PCM and TTS output (`0.25f`).
- `AudioTrackPcmPlayer` and `AndroidCoachTtsSpeaker` fail closed without throwing in headless or unavailable-audio environments, reject invalid PCM sample rates outside `8_000..192_000 Hz` without sleeping, complete/stop superseded concurrent calls atomically under lock so they never orphan, wake cleanly on `stopImmediately()`, and synchronize track/engine lifecycles to prevent concurrent `stop()` / `release()` or `OnInitListener` initialization races.
- `DriveRoutinePlaybackCoordinator.startRoutine` validates `released || plan.steps.isEmpty()` before cancelling or stopping active playback so invalid/empty routines fail closed without interrupting an active session.
- `DriveMediaSessionService` (`foregroundServiceType="mediaPlayback"`) attaches `DriveMediaSessionPlayer` (`SimpleBasePlayer`) to `MediaSession` via `addSession(...)` in `onCreate()`, satisfies Android's foreground-service start contract synchronously in `onStartCommand(...)`, handles `COMMAND_PREPARE` and `COMMAND_RELEASE` cleanly, prefers pending in-memory `coordinator.state.value.selectedVoiceFeel` over un-flushed disk state when starting from steering-wheel `play()`, and maps Play/Pause, Next, and Previous commands directly to `DriveRoutinePlaybackCoordinator`.
- `AppShellViewModel` and `DriveViewModel` serialize preference reads and writes under per-ViewModel `Mutex` (`storageMutex`) and validate write generation inside the lock so multi-threaded `Dispatchers.IO` pools cannot reorder writes or overwrite newer user selections with stale reads; `DriveViewModel.startSession()` also gates on `isLoaded` so unadapted routines cannot start before persisted safety preferences resolve.
- Cold launch holds a dark glare-free backdrop (`!uiState.isSettingsLoaded || !driveUiState.isLoaded`, matched by XML windowBackground `#0B0F14`) until both theme and Drive safety preferences resolve, preventing light/dark startup flash and unadapted `E4` flashes before SOVT recovery loads.
- All parsers (`AppTab.fromRoute`, `ThemeMode.fromStorageKey`, `NoteMath.parseNoteName`, `VoiceFeel.fromStorageKey`), DSP synthesizers (`WarmPianoSynth`), and system motion readers (`isSystemReducedMotionEnabled`) fail closed without throwing uncaught exceptions.
- When prior `VoiceFeel` is `SLIGHT_TENSION` or `TIRED`, `DailyRoutineSequencer` trims 2 semitones off the effective top note (clamped at `lowMidi + 5`) and prioritizes SOVT recovery; submitting a check-in on `DriveModeScreen` updates `DriveUiState.isSovtRecoveryMode` and `activeEffectiveTopNote` immediately for the next session.
- Drive Mode is strictly audio-out ONLY and never declares `RECORD_AUDIO` or opens any microphone (preserving stereo Bluetooth A2DP and avoiding mono HFP call mode).

## Status
- **Phase 1a (Implemented):** Multi-module `:core` + `:app` Gradle Kotlin DSL scaffold, glare-free Dark/Warm Light theme shell, `LocalReducedMotion` awareness, 3-tab navigation shell, and GitHub Actions CI.
- **Phase 1b (Implemented):** Pure `:core` music math (`NoteMath`, `VocalRange`, `VoiceFeel`), 4-round `DailyRoutineSequencer`, deterministic `WarmPianoSynth`, and `gen++`-guarded `DriveSessionStateMachine`.
- **Phase 1c (Implemented):** Thin Android audio-out PCM (`AudioTrackPcmPlayer`), offline `TextToSpeech` (`AndroidCoachTtsSpeaker`), `AndroidDriveAudioFocusController`, `DriveRoutinePlaybackCoordinator`, Media3 `DriveMediaSessionService` (`mediaPlayback` FGS + steering-wheel controls), and eyes-free `DriveModeScreen` + `DriveViewModel` with `FLAG_KEEP_SCREEN_ON` toggle and Post-Drive 1-Tap Check-In persistence.
- **Phases 2a–4:** Tracked in GitHub Issues (`#4`–`#8`).
