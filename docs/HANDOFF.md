# Handoff — where we stopped and the agreed next plan

Last updated: 2026-12-04. Read this first when resuming. Details live in the other docs listed below.

## Project
- App: **Quran Companion** (package `com.qurancompanion`), repo **HafizAwaiskhan/Tilawah-Muqtadi** (`main`).
- Owner builds and runs it from **Android Studio** on Windows (`D:\Tilawah-Muqtadi\Tilawah-Muqtadi`): Git → Pull, then Run ▶.
- Cloud sessions cannot reach the owner's phone; to drive the phone, the owner must share the folder via the Claude desktop app → Settings → Claude Code → Remote Control, or run Claude Code locally.
- Original spec: `docs/PHASE0_PLAN.md` (plan) + the owner's spec file (summarised there). Never generate or edit Quran text with an LLM.

## What exists (all on `main`, tests green, not yet validated on a real device)
| Module | What | Doc |
|---|---|---|
| `data/`, `tools/reference/` | Verified reference DB `data/build/quran_ref_v1.db` (114 / 6,236 / 77,429 words; Indo-Pak + Uthmani + skeleton + v0 phonetic) | REFERENCE_DB_SCHEMA.md, SOURCES.md |
| `engine/` | Pure-Kotlin position tracking, alignment, mistakes, self-correction, pauses, Lukma, state machine; tuning in `engine/session/Tuning.kt` | ENGINE.md |
| `asr/` | Kotlin port of **Abdou/quran-asr-small** (MIT, words without harakat), streaming, VAD | ASR.md, MODEL_EVALUATION.md |
| `app/` | Compose app: onboarding, Home, Recitation, Quran reader, History, Settings, mic foreground service, model download, Alafasy test audio, mistake → Lukma (full ayah default, confirm first), vibration / tone / mark-word toggles, flagged words list, New session, debug panel + opt-in diagnostic recording | ANDROID.md, STATUS.md |
| `tools/mistake_corpus/` | Spliced Alafasy mistake corpus + JVM harness (`MistakeCorpusTest`) | STATUS.md |
| `tools/harakat_eval/` | Survey + benchmark of harakat-aware models | HARAKAT_MODELS.md |

## Owner's real-phone feedback (open problem)
- Tracking follows only "sometimes"; skipped word, wrong word and harakat mistakes produce **no alert**.
- Root limits: Abdou cannot hear harakat (outputs letters without vowels) and tends to "auto-correct" wrong/missing words.
- Corpus after the last fix: deletions 9/17, substitutions 5/17, 0 false alerts, latency ≈ 7 s. Not good enough.
- Still needed from the owner: a screenshot of Settings → Developer → "Show recognition details", and a diagnostic WAV
  (`Android/data/com.qurancompanion/files/diagnostics/`) replayable with
  `./gradlew :asr:test --tests '*MistakeCorpusTest.diagnosticWav' -PqcWav=<path>`.

## Decisions so far
- Owner wants to **monetize** → Quran-Lab TajweedFormer is excluded (NPL-1.2 forbids any charging/ads, permanently).
- Lukma Qari: **Mishary Rashid Alafasy** (testing only; distribution permission still needed).
- Lukma on confirmed mistake plays the **full ayah** by default, after the user confirms.

## AGREED NEXT PLAN (start here)
Model found: **Hisnlabs/tajweed-v2** — Apache-2.0, 20.6M params / 23 MB int8, phoneme output; heard 13/15 spliced harakat changes; 0.69 % phoneme errors on correct recitation; very fast (RTF 0.012). See `docs/HARAKAT_MODELS.md`.

1. **Keep Abdou for position tracking.**
2. **Add Hisnlabs as a second pass** per ayah/phrase (≤ 30 s): run it on the audio of the confirmed span, compare its phonemes with the expected phonemes, flag only high-confidence differences:
   - harakat / consonant substitution → harakat/pronunciation mistake;
   - expected word with no matching phonemes → missed word (should fix skipped-word detection, since Hisnlabs does not auto-correct).
   Feed results into the existing FeedbackPolicy → vibration/tone → Lukma.
3. **Replace the v0 G2P** with `quran-transcript` (MIT) phonetizer to build expected phonemes at DB build time (new `word.phonetic_qt` column or similar; deterministic, from the verified text).
4. Kotlin/ONNX port of Hisnlabs in `:asr` (or a new module), model download with SHA-256 like Abdou.
5. Extend the mistake corpus with harakat minimal pairs (already built in tools/harakat_eval) and validate: 0 false alerts on correct/repeat/self-correction, detection rates, latency.
6. Calibrate on the owner's diagnostic recordings, then real learners.
7. Later: opt-in "help improve" data collection + teacher annotation screen → fine-tune Hisnlabs (≈ $100–300 GPU) for learner voices.

## Licensing to-dos (owner)
- Legal read of **QML 1.0** (muaalem upstream of Hisnlabs: may ban ads, require a free path for those who can't pay, AI notice). A paid app without ads is likely OK.
- Quran.com Indo-Pak word text terms; Alafasy audio permission; a licensed Indo-Pak (Nastaleeq) font.
- Add Hisnlabs / quran-transcript rows to `docs/LICENSES.md`.

## Working notes for the next session
- Environment: Android SDK at `/opt/android-sdk` (re-install per docs/ANDROID.md in a fresh container); model files under `models/` are gitignored — re-fetch with `tools/model_eval/fetch_inputs.sh` and the harakat_eval scripts.
- ONNX Runtime must stay **≥ 1.25** (1.22–1.24 give wrong output for Abdou int8).
- Full gate: `./gradlew :engine:test :asr:test :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`.
- Work was done with parallel background agents, each owning separate paths and committing only its own files.
