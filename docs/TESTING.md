# VoiceCoach Testing Strategy

## Three-Tier Coverage Bar
1. **Tier 1 — Fast Pure Unit Tests (`:core:test`):** Deterministic `<1 ms` JVM tests covering music/cents math, drill sequencing, PCM synthesis invariants, YIN pitch detection, Strain Guard, progression rules, state-machine `gen++` race guards, and JSON backup migration/fail-closed parsing.
2. **Tier 2 — Integration / Wiring Tests (`:app:testDebugUnitTest`):** ViewModel + Room (in-memory SQLite) + Robolectric wiring tests verifying anti-flash startup, Media3/AudioFocus state transitions, post-drive check-in adaptation, and SAF backup round-trips.
3. **Tier 3 — Real-Runtime Verification:** Real synthesized PCM buffers piped directly into the real YIN detector (no mocked DSP), real Room migrations, and real APK assembly (`assembleDebug` / `assembleRelease`).

## CI Determinism
- No wall-clock sleeps or timing-dependent assertions; injectable clocks and deterministic test fixtures only.
- Every bug discovered during Adversarial QA or runtime verification gets a dedicated regression test before merge.

## Running Tests
Commands will be populated in Phase 1a once the Gradle wrapper is scaffolded.
