# VoiceCoach

100% offline-first native Android (Kotlin + Jetpack Compose) daily vocal gym and objective Progress Coach.

## Modes
- **Drive Mode (Daily Default — Eyes-Free, Audio-Out Only):** 12–15 min structured 4-round vocal routine over car Bluetooth A2DP with warm on-device PCM piano synthesis, offline `TextToSpeech` coaching cues, Media3 `MediaSessionService` foreground playback, `AudioFocus` duck/pause handling, and steering-wheel controls.
- **Parked / Home Benchmark & Progress Mode (Mic Enabled):** Initial range calibration, 2-minute repeatable Weekly Benchmark Check (YIN pitch accuracy, hold stability, onset scoop/drift, RMS dB Strain Guard, `.m4a` Voice Time Machine clip), Today vs. 30/90-day Progress Coach Dashboard, A/B audio comparison, and Storage Access Framework JSON backup export/import.

## Documentation
- [Architecture](docs/architecture.md)
- [Testing](docs/TESTING.md)
- [Engineering Principles](AGENTS.md)
