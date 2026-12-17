# VoiceCoach Testing Strategy

## Three-Tier Coverage Bar
1. **Tier 1 — Fast Pure Unit Tests (`:core:test`):** Deterministic `<1 ms` JVM tests (JUnit 4 + Coroutines Test) covering pure contracts, `NoteMath`, `VocalRange`/`VoiceFeel`, 4-round `DailyRoutineSequencer`, deterministic `WarmPianoSynth` PCM invariants, `DriveSessionStateMachine` & `MonotonicGeneration` (`gen++`) race guards, fail-closed parsing, anti-flash state machine gating, and zero `android.*` classpath isolation.
2. **Tier 2 — Integration / Wiring Tests (`:app:testDebugUnitTest`):** ViewModel + Robolectric 4.13 + Compose UI Test JUnit4 wiring tests verifying anti-flash startup backdrop, 3-tab navigation (`Drive` / `Benchmark` / `Progress`), theme persistence round-trips, `Settings.Global.ANIMATOR_DURATION_SCALE` reduced-motion propagation, and `Mutex` + `gen++` multi-threaded persistence/reload race protection.
3. **Tier 3 — Real-Runtime Verification:** Real `MainActivity` + `VoiceCoachApplication` `Dispatchers.IO` launch verification and full APK assembly (`:app:assembleDebug`); future phases add real synthesized PCM piped into real YIN detector, real Room SQLite migrations, and release APK builds.

## Current Test Inventory (Phase 1b: 51 Passing Tests)
- **`:core:test` — 38 tests**
  - `CoreVersionTest` (2 tests): schema metadata contract and zero `android.*` runtime dependencies.
  - `MonotonicGenerationTest` (4 tests): monotonic tokens, negative initial clamping, stale/unissued rejection, `Long.MAX_VALUE` wraparound hardening.
  - `AppShellModelsTest` (3 tests): `AppTab.fromRoute`, `ThemeMode.fromStorageKey` fail-closed parsing, `ThemeMode.toggled()`.
  - `AppShellStateMachineTest` (6 tests): default state, anti-flash readiness, stale load rejection, duplicate token rejection, user toggle superseding pending load, idempotent transitions, fail-closed key handling.
  - `NoteMathTest` (5 tests): MIDI ↔ Hz symmetry across `0..127`, signed cents math, nearest-note matching, Turkish locale safety (`Locale.ROOT`), fail-closed invalid Hz/MIDI/note strings.
  - `VocalRangeAndFeelTest` (4 tests): default `A2..E4` range & *passaggio* estimation, fail-closed invalid/inverted range sanitization, 2-semitone tension/fatigue trim & 5-semitone minimum span clamping, `VoiceFeel` parsing.
  - `DailyRoutineSequencerTest` (4 tests): deterministic 4-round structure + 10s intro, 12–15 min BPM budget compliance, Lv 1–2 vs. Lv 3–5 Eyes-Free Ear Check gating, adaptive SOVT recovery & strict range bounds.
  - `WarmPianoSynthTest` (4 tests): bit-identical PCM determinism, anti-click zero endpoints, zero clipping, Goertzel DFT fundamental frequency accuracy, chimes/silence/sequence rendering, fail-closed invalid inputs & `NaN`/`Infinity` clamping.
  - `DriveSessionStateMachineTest` (6 tests): full lifecycle (`start` → `pause`/`resume` → `advanceStep` → `COMPLETED` → `submitVoiceFeel`), `skipNext`/`skipPrev` bounds, `sessionGeneration` + `stepGeneration` stale callback rejection, `skipNext` → `skipPrev` ABA regression, `pause` → `resume` stale playback regression, and empty-plan fail-closed handling.
- **`:app:testDebugUnitTest` — 13 tests**
  - `AppShellViewModelTest` (7 tests): deterministic `StandardTestDispatcher` anti-flash hold, fail-closed read error, user toggle vs. pending load race, idempotency & persistence, 2-thread IO pool out-of-order write race regression, `reloadPersistedTheme()` vs. in-flight write race regression, and toggle during stalled reload regression.
  - `MotionReducedAwarenessTest` (2 tests): Robolectric `Settings.Global.ANIMATOR_DURATION_SCALE` threshold (`<= 0f`) and `NaN` fail-closed handling.
  - `VoiceCoachShellRobolectricTest` (4 tests): `MainActivity` launch & 3-tab navigation, theme toggle + `SharedPreferences` + `Reduced Motion` chip propagation, production `Dispatchers.IO` container startup, and deterministic `StandardTestDispatcher` anti-flash backdrop check.

## CI Determinism
- No wall-clock sleeps or timing-dependent assertions; injectable dispatchers (`StandardTestDispatcher` / `UnconfinedTestDispatcher`) and deterministic `CountDownLatch` coordination fixtures only.
- Robolectric 4.13 targets SDK 34 (`app/src/test/resources/robolectric.properties`) while `compileSdk` / `targetSdk` remain 35, and fetches `android-all-instrumented` from Google's Maven Central mirror (`robolectric.dependency.repo.url`).
- Every bug discovered during Adversarial QA or runtime verification gets a dedicated regression test before merge.

## Running Tests & Builds
Run the full local and CI verification suite from the repo root:
```bash
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug --stacktrace
```

Individual module tasks:
```bash
./gradlew :core:test
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

CI runs `.github/workflows/ci.yml` on every `push` to `main` and every `pull_request` targeting `main` using JDK 21 (`temurin`) and `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug --stacktrace`.
