# Quran Companion (Tilawah-Muqtadi)

Start every session by reading `docs/HANDOFF.md` (current state + agreed next plan), then `docs/STATUS.md`.

Rules:
- Never generate, type or modify Quran text with an LLM; all Quran text comes from the verified reference DB / downloaded sources.
- Conservative feedback: avoid false alerts above all; Lukma plays only after user confirmation.
- No raw audio stored except the opt-in, debug-only diagnostic recording.
- Keep ONNX Runtime ≥ 1.25.
- Full check before committing: `./gradlew :engine:test :asr:test :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`.
