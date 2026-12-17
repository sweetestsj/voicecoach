# VoiceCoach — Engineering & Operating Principles

## 1. Core Engineering & Architecture Principles
- **Pure core, thin shell:** Keep all domain logic, music math, PCM synthesis, YIN pitch detection, scoring, state machines, progression rules, and JSON backup transforms in `:core` (pure Kotlin/JVM, zero `android.*` imports, `<1 ms` execution, exhaustively testable). Keep `:app` as a thin Android/Compose/Media3/Room shell.
- **Instant deterministic baseline, async enhancement:** Deliver immediate deterministic results first (`0 ms`, zero blocking I/O); treat audio/mic/TTS/DB operations as cancellable, non-blocking flows with graceful fallbacks.
- **Concurrency & race safety:** Guard every async flow with monotonic generation counters (`gen++`)—including cache-hit fast paths—so stale or superseded coroutines/promises can never overwrite or clear newer state.
- **Idempotent UI & clean layering:** Avoid redundant Compose recompositions/writes on unchanged state (immutable state snapshots + equality checks); keep overlays non-blocking, respect reduced-motion preferences, and keep layouts readable and clamped to the viewport.
- **Anti-flash startup & live sync:** Guard async-loaded settings/profile state so defaults never flash before storage resolves; migrate legacy persisted values cleanly for backwards compatibility.
- **Preserve defaults & contracts:** Never change user-facing defaults or break existing behavior unless explicitly requested. Fail closed on invalid/untrusted inputs—never throw from parsers, DSP helpers, or backup importers.

## 2. Testing & Quality Bar
- **Three-tier test coverage:** Every feature/fix ships with (1) fast pure unit tests (`:core:test`), (2) integration/E2E wiring tests (`:app:testDebugUnitTest`), and (3) real-runtime verification (real synthesized PCM fed into real YIN detector, real Room SQLite in-memory DB, real Media3/AudioFocus state verification).
- **CI determinism:** Zero fragile timing or wall-clock speed assertions; inject clocks/schedulers so tests pass deterministically locally and in CI.
- **Regression lock-in:** Every bug found in QA or production gets a dedicated regression test reproducing the exact failure before merging.
- **Docs in the same PR:** Keep `docs/architecture.md` and `docs/TESTING.md` updated in the same PR as every code change.

## 3. Workflow, Roles & Model Routing
- **GitHub as shared state:** Track work in GitHub Issues (`status:ready` → `status:in-progress` → `status:in-review` → `status:done`). Never push directly to `main`; use focused feature branches (`issue-<n>-<slug>`) and non-draft PRs with `Closes #<n>`.
- **Role separation + Adversarial QA:** Separate **Dev**, **Reviewer**, **Adversarial QA**, and **Merger**. Both `reviewer:approved` and `qa:approved` must be applied on the PR before merge.
- **Gemini-only model routing:**
  - `pro` for Dev and Adversarial QA on core logic, algorithms, state machines, and concurrency-sensitive PRs.
  - `flash` for Reviewer (all PRs), Merger, and pure UI/polish PRs.

## 4. Merge Governance (Human-on-the-Loop by Default)
- **Default:** `merger` (`flash`) automatically squash-merges each PR and deletes its branch **only** after verifying all 5 gates: (1) `OPEN` & non-draft, (2) `reviewer:approved` AND `qa:approved`, (3) zero `:changes` labels, (4) mergeable, (5) all required CI checks green. Then marks linked issue `status:done` and syncs local `main`.
- **Opt-in Human-in-the-loop:** If the user says "hold for review" or "don't auto-merge", skip `merger` and present the approved, green-CI PR.
