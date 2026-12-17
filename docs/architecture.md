# VoiceCoach Architecture

## Design Philosophy: Pure Core, Thin Shell
VoiceCoach enforces a strict module boundary between deterministic domain logic and Android platform I/O:

```
:core (Pure Kotlin/JVM — zero android.* imports, <1 ms tests)
  ├── music/      MIDI/Hz/cents math, range & passaggio estimation, 4-round drill sequencer
  ├── synth/      Deterministic PCM warm electric-piano synthesizer
  ├── pitch/      YIN pitch detector, stability, scoop/drift, RMS dB Strain Guard
  ├── progress/   Today vs. 30/90d comparison, rule-based progression, spoken intro, JSON backup schema
  └── state/      Monotonic gen++ guarded state machines (Drive session, Benchmark flow)

:app (Thin Android Shell — Kotlin + Jetpack Compose Material 3, minSdk 26 / targetSdk 35)
  ├── audio/      AudioTrack PCM output, offline TextToSpeech, Media3 MediaSessionService & AudioFocus
  ├── mic/        AudioRecord PCM capture, MediaRecorder AAC .m4a Voice Time Machine
  ├── data/       Room SQLite DB, anti-flash settings loader, SAF JSON export/import
  └── ui/         Glare-free dark/light themes, Drive Mode screen, Benchmark & Pitch Ribbon, Progress Dashboard
```

## Concurrency & Safety Contracts
- All async state transitions carry monotonic generation counters (`gen++`) so superseded operations never overwrite newer state.
- All parsers, DSP math, and backup deserializers fail closed without throwing uncaught exceptions.
- Drive Mode never opens the microphone (preserving stereo Bluetooth A2DP and avoiding mono HFP call mode).

## Status
- Repository bootstrapped; Phase 1–4 implementation tracked via GitHub Issues.
