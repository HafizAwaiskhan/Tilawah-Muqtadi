# Project status — 2026-12-04

**Nothing has been run on a real Android device or an emulator yet** (this cloud machine has no
`/dev/kvm` and no device). Every "Done" below means: implemented and covered by JVM tests or a
measurement on x86 — not "verified on a phone". Spec phases: docs/PHASE0_PLAN.md §8; MVP scope §9.

Build/test gate (all green at this commit):
`./gradlew :engine:test :asr:test :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:lintDebug`
→ engine 96, asr 23, app 64 tests, 0 failures (asr `diagnosticWav` skips unless `-PqcWav` is
given; with `models/`, `data/build/` and the mistake corpus present — the real-audio/real-DB/corpus
tests skip without them); lint 0 errors. (This round ran the gate without `:app:assembleRelease`.)

APK (release unsigned, R8 on): **67.3 MB** (was 146.6 MB); debug 121.3 MB (incl. the 1 MB debug-only
Alafasy timing asset). Content:
ORT native arm64 27.4 MB + armv7 19.5 MB, reference DB 18.0 MB, dex 2.8 MB. The 36 MB model is
downloaded, not bundled. An App Bundle with ABI splits would bring a per-device download to ≈ 45 MB.

## Mistake corpus — "no vibration on a mistake" (2026-12-04)

Owner report: a mistake gave no vibration / no ayah offer on the spot, and correct recitation was
only "sometimes" highlighted. Reproduced on a **spliced real-audio corpus**
(`tools/mistake_corpus/build_corpus.py`: everyayah Alafasy per-ayah MP3s cut at the QUL word
segments; 100 clips over 1:5, 1:7, 67:1–10, 112:3–4, 2:3–5; variants correct / deletion /
substitution (a word from another ayah) / repetition / skip (rest of the ayah) / self-correction;
outputs gitignored in `models/mistake_corpus/`). `:asr MistakeCorpusTest` streams every clip in
100 ms chunks through `AbdouRecognizer` → app `EnergyVad` → `RecitationSessionController`
exactly as the app does and logs every stable word, tracker update, candidate, policy decision
(with suppression reason), offer and latency (`models/mistake_corpus/logs/<id>.log`). `:app
MistakeCorpusReplayTest` replays those token streams through `RecitationSessionManager`: every
surfaced mistake vibrates and shows the "Check this ayah?" card; none on the other clips.

**Root causes**
1. *Recognizer lost words at pauses.* A 6 s window spanning "ayah end + pause + next ayah" made the
   model defer the ayah-final letters to the window edge: the final word was dropped and the next
   ayah's start was missed → tracking 85 %, and mistakes near ayah ends never reached the engine.
   Fix: pause segmentation in `AbdouRecognizer` (utterance closed after 400 ms of quiet).
2. *VAD noise floor crept up to the voice level* in continuous speech (false speech-end edges).
   Fix: minimum-statistics floor, rising only slowly while speaking (`AudioIoTest`).
3. *A wrong word was dropped as "unstable"*: the model decodes a non-Quranic word inconsistently
   between windows, so it never agreed and was discarded. Fix: rescue (commit, confidence × 0.85).
4. *Threshold 0.85 too high* for Abdou's confidences; *self-correction hold 3 s + 3 words / 8 s*
   on top of 2–4 s ASR lag → cue 7–12 s late or never. Fix: 0.75, 1.5 s + 2 words / 4 s
   (`engine/session/Tuning.kt`, all alert constants in one place).
5. *Missed-word timing rule miscalibrated* for CTC token gaps (real deletions scored × 0.3).
   Fix: relative to the speaker's own typical gap; isolation/ambiguity factors instead.
6. App path (cue → vibration → offer card, audio gate during the card) was **correct**.

**Results** (clean corpus; cue = vibration + offer card for the mistake word ± 2):

| | before | after |
|---|---|---|
| deletion detected | 5/17 | **9/17** |
| substitution detected | 3/17 | **5/17** |
| skip detected | 0/15 | 0/15 (by design: a skip is a reposition) |
| false cues correct / repetition / self-correction | 0 / 0 / **2** | **0 / 0 / 0** |
| cue latency after the mistake, p50 / p90 | ≈ 12 s / – | **6.9 s / 9.1 s** |
| tracking (correct words confirmed), correct clips | 85 % | **97.1 %** |
| 30-clip e2e feedback / FalseAlertTest | 0 / 0 | 0 / 0 |

Robustness (correct-clip tracking; deletion, substitution detected):

| condition | tracking | deletion | substitution | false cues |
|---|---|---|---|---|
| clean | 97.1 % | 9/17 | 5/17 | 0 |
| tempo × 1.25 | 98.3 % | 8/17 | 5/17 | 0 |
| −20 dB | 95.8 % | 8/17 | 5/17 | 0 |
| −30 dB | 92.7 % | 5/17 | 3/17 | 0 |
| room noise, SNR 15 dB | 95.6 % | 9/17 | 4/17 | 0 |
| phone band 300–3400 Hz | 97.1 % | 9/17 | 5/17 | 0 |
| "learner" (phone band + noise 20 dB + −25 dB) | 96.9 % | 8/17 | 5/17 | 0 |

**Not reached**: the 80 % detection target and ≤ 4 s latency. Misses are mostly a wrong word that
the model's built-in Quran language model "corrects" to the expected word, or decodes as garbled
letters with low confidence (0.2–0.5); lowering the threshold further produced false alerts in
`FalseAlertTest`. Latency floor ≈ 2.5 s ASR stability + ~3 following words for the tracker to
commit + 1.5 s self-correction window (1.0 s breaks the spec's "X, two words, restart" pattern).
Wrong harakat are invisible (model has none) and do not disturb tracking.

**Audio-path audit (code + JVM tests)**: VOICE_RECOGNITION, mono, PCM16 (native little-endian
`ShortArray` reads, no byte handling); 16 kHz requested first, else 48 / 44.1 kHz + resampler
(new; previously init simply failed); 20 ms reads, buffer ≥ 8 reads; scaling /32768 in the
recognizer; captureTimeMs per chunk; recognizer on one engine thread, ORT 2 intra-op threads;
frames are delivered while the offer card is shown (gate closes only for pause / hint playback /
interruption) and the utterance is flushed when it closes. AEC is enabled when available (not
verified on a device whether it attenuates the voice). Speech at −30 dBFS is detected by the VAD.

**Debug aids (debug builds)**: Settings → Developer → *Show recognition details* (panel on the
Recitation screen: last 8 stable words, state, tracking confidence, confirmed position, mic level,
last candidate mistake with confidence and suppression reason; same lines in logcat tag
`QC-Debug`). *Save a diagnostic recording* (off by default, notice on screen while recording,
switches itself off after one session): the recognizer's 16 kHz input → WAV in
`Android/data/com.qurancompanion/files/diagnostics/`; *Delete diagnostic recordings* removes them.
Copy with Android Studio → Device Explorer → `/sdcard/Android/data/com.qurancompanion/files/diagnostics/`
→ Save As (or `adb pull`), then replay:
`./gradlew :asr:test --tests '*MistakeCorpusTest.diagnosticWav' -PqcWav=/path/session-….wav`
(prints the full decision log, also written to `<wav>.log`).

## Phases

| Phase | Status | Evidence / what is missing |
|---|---|---|
| 0 Audit | **Done** | Licences/sources (LICENSES.md, SOURCES.md), model evaluation on 30 everyayah clips (MODEL_EVALUATION.md). Learner / Indo-Pak recordings not collected. |
| 1 Foundation | **Done (JVM) / Partial** | Hilt, navigation, onboarding, settings, Room (v2 + migration), reference DB loader, Quran reader, model download manager, **testing-only** Alafasy audio download (`QariAudioTest`). Missing: licensed Qari audio, licensed Nastaleeq font. |
| 2 Recognition PoC | **Partial** | `:asr` port verified against Python (30/30 identical transcripts) and bound in `:app` (`AbdouRecognitionEngine`). Missing: **on-device** latency / RAM / battery / CPU measurement (x86 numbers only: 50 ms CPU per audio second); position-found rate on learner audio. |
| 3 Tracking | **Partial** | Engine tracking/repeat/skip/jump/re-search tested on synthetic + real-DB streaming e2e (asr `EndToEndTest`: 20/30 clips exact position, rest correctly ambiguous). Not measured on real recitation through the app. |
| 4 Mistakes | **Partial** | Word-level missing/extra/repeat/wrong/order + self-correction + FeedbackPolicy, tested synthetically; 0 false feedback on 30 correct professional recitations. No teacher-annotated learner corpus → precision per category unknown. No harakat/tajweed (model has none). |
| 5 Smart Lukma | **Partial** | PauseDetector, offer → confirm → hint → resume, playback guard; **Lukma on a confirmed mistake** (full ayah by default, re-recite from the ayah start): engine `MistakeLukmaTest`, app `MistakeFlowManagerTest`, `SimulatedPipelineTest`. Real hints now possible with the **testing-only** Alafasy audio (download or stream) — never heard on a phone yet. Release still blocked on licensed audio. |
| 6 Background | **Partial (untested)** | FGS (microphone), notification controls, focus/call/unplug handling, Room recovery are implemented. Exit gate (30-min locked session on ≥ 3 devices) not attempted. |
| 7 History & Practice | **Partial** | History list/delete/keep-history toggle, **session details with flagged words** (tap → ayah), Stop summary with flagged words, "New session", bookmarks, Memorization mode setting. Memorization practice UX minimal. |
| 8 Validation & Release | **Not started** | No annotated corpus, no device matrix, no accessibility pass, licences not all cleared (see below). |

## MVP acceptance items

| Item | Status | How tested / blocker |
|---|---|---|
| Resources init (text, model, readiness) | **Done (JVM)** | Reference DB loaded once (`EngineReferenceTest`, ~350 ms JVM); model download verified by SHA-256 (`ModelDownloadManagerTest`: ok / mismatch / interrupted + Range resume / server ignoring Range / version mismatch; shipped hashes checked against `models/`). Home shows Quran text / tracking / model / Qari rows. Real network download from Hugging Face on a phone not tried. |
| Automatic position detection | **Partial** | Engine `GlobalPositionSearchTest`, `ScaleTest` (77,429 words); asr e2e on real audio: lock 3–12 s after start. Learner audio untested. |
| Continuous word tracking | **Partial** | `QuranPositionTrackerTest`, asr streaming e2e; stable words lag 1.5–4.4 s (full-attention model). |
| Indo-Pak display | **Partial / Blocked** | `WordDisplayRule` picks `text_indopak` where verified (`WordDisplayRuleTest`); rendered with the system font — **no licensed Nastaleeq font**; Quran.com Indo-Pak text licence UNVERIFIED. |
| Current-word highlight | **Partial** | Candidate/confirmed word highlighted in `AyahWords`; never seen on a screen. |
| Repeat / go back | **Done (JVM)** | `repeatingCurrentAyahIsNotAMistake`, `recitingPreviousAyahRepositions`, `repeatOfCurrentAyahIsRepeatNotMistake`. |
| Self-correction | **Done (JVM)** | `selfCorrectionRestartGivesNoFeedback`, `discardedWhenWordIsReRecited`. |
| Validated mistakes only | **Partial** | Conservative policy; `FalseAlertTest` (0 false alerts with realistic noise) + 0/30 on real correct recitations. No learner validation. |
| Smart assistance with confirmation | **Done (JVM)** | Offer → user confirms; `longSilenceNeverAutoPlays`, `breathingPauseGivesNoLukma`, `waqfPause…`; smart assistance off = no offers. |
| Hints + resume | **Partial (testing audio)** | Flow tested with fake audio (`SimulatedPipelineTest`, `MistakeFlowManagerTest`: full-ayah / word clip, offline notice, resume at ayah start). Alafasy test audio (everyayah, **not licensed**) downloadable per surah / whole Quran or streamed; word timings in debug builds only. Licensed audio still needed for release. |
| Locked-screen listening | **Not verified** | Microphone FGS implemented; needs devices (Android 14+ rules). |
| Interruptions (call, focus, unplug) | **Partial (untested)** | Implemented + manager JVM tests with fake signals; no real call/BT test. |
| Recovery (process death) | **Partial** | Snapshot persistence + Home "Resume session" (`RecitationSessionManagerTest`); `am kill` on device not tried. |
| Offline after download | **Done (JVM)** | Model loads from `filesDir/models/abdou-v1/`; recognition and tracking need no network. Not tried in airplane mode on a device. |
| No raw audio stored | **Done (by design, code review)** | `AudioCapture` → in-memory frames → recognizer ring buffer (6–7 s); Room stores positions/durations only; backup disabled. Single exception: the debug-only, opt-in, one-session diagnostic recording (`DiagnosticRecordingTest`: nothing written when off; turns itself off). |
| History | **Done (JVM)** | `HistoryAndSettingsViewModelTest`; delete all / keep-history off. |
| Limitations documented | **Done** | ASR.md "Limitations", ENGINE.md, this file. Not yet shown in-app. |
| Licences | **Partial** | Model MIT + attribution in Settings (Offline downloads + About); Tanzil attribution in About. Quran.com text, fonts, Qari audio, word timings UNVERIFIED/High (LICENSES.md); the Alafasy audio/timings are a labelled testing-only exception. |

## Real-device test checklist

1. Install debug APK on ≥ 3 devices (one low-end armv7/arm64, Android 10, 14, 15/16).
2. Onboarding → Download model on Wi-Fi: progress, pause/resume, airplane mode mid-download → "Resume
   download" continues (Range), kill app mid-download → restart resumes; verify Home shows "Ready".
3. Settings → Remove model → Home shows "Not installed", a session runs in manual mode (word tap).
4. Model load time and RSS after load (`adb shell dumpsys meminfo com.qurancompanion`), target ≤ 250 MB.
5. Recite 5–10 min from memory (several reciters incl. learners, Indo-Pak style): position lock
   time, word-highlight lag, false feedback count, dropped words; CPU per audio second (Perfetto /
   `top`), whether the `abdou-asr` worker keeps up (no queue growth), battery %/hour (target < 8–10).
6. Pause / Resume / Stop mid-word: the last words before the tap are committed.
7. Lukma button and auto-offer (≥ 5 s silence mid-ayah, none at waqf/breath).
7a. **Owner test of this round** (debug APK, Alafasy test audio):
    1. Settings → Offline downloads → Alafasy card: download surah 1 and 67; check progress, "On this
       phone" count, Home "Qari audio" row. Airplane mode mid-download → error; retry continues.
    2. Settings: "On mistake, play" = Full ayah; vibration on; soft tone off; mark flagged words on.
    3. Start a session in 67, recite, deliberately say a wrong word and carry on 3–4 words: after
       a few seconds a gentle vibration + "Check this ayah?" card; nothing plays until you tap.
       Tap "Play the ayah": whole ayah plays, the app does not move; then re-recite from the ayah
       start and check tracking follows.
    4. Same with "Continue" (offer goes, tracking continues) and with an immediate self-correction
       (no card). Switch to "Correct word only" and repeat (only the word plays).
    5. Flagged word is underlined red; tap it → expected word + "Play the ayah".
    6. Soft tone on, earbuds connected: the beep is in the earbuds and is not recognised as a word.
    7. Lock the screen while reciting: vibration still comes on a mistake/offer.
    8. Pause hint in a surah that is not downloaded: online → streams; airplane mode → gentle notice.
    9. Stop → summary lists the flagged words; tap → Quran screen at that ayah. History → session →
       same list; delete the session → it is gone.
   10. "New session" from Home and from the Recitation screen while reciting/paused: confirm dialog,
       old session in History, new one locates automatically, notification stays.
   11. Update over the previous APK with existing history → history still there (Room 1 → 2).
7b. **Owner test of the mistake-cue fix** (debug APK): Settings → Developer → turn on *Show
    recognition details* and *Save a diagnostic recording*. Recite 67:1–5 at your normal pace:
    (a) correctly; (b) skip one word mid-ayah and carry on; (c) say a wrong word and carry on;
    (d) a wrong harakah. Expect: highlight follows within ~2–3 s; for (b)/(c) vibration + card
    about 5–9 s after the mistake in roughly half the attempts; never for (a)/(d) or a repeat.
    Watch the panel's "last candidate" line when a cue does not come (it names the reason), then
    send the WAV from `Android/data/com.qurancompanion/files/diagnostics/` (Device Explorer) and
    the `QC-Debug` logcat.
8. Screen locked 30+ min in a pocket; notification actions while locked; POST_NOTIFICATIONS denied.
9. Incoming/outgoing call, VoIP, another media app, wired + BT headset unplug, BT HFP mic.
10. `adb shell am kill com.qurancompanion` while reciting → Home "Resume session".
11. Arabic word rendering / line breaking (system font), RTL, TalkBack, large font scale.
12. First-run DB copy time (18 MB) on a low-end device.
13. Release build (R8): launch, download, recognize — confirms keep rules (ONNX Runtime JNI, Room, Hilt).

## Decisions needed from the owner

1. **Monetization** (ads / subscriptions / paid / free): with Abdou MIT anything is allowed; the
   Quran-Lab model would forbid it. Also decides how strict licence clearance must be.
2. **Quran.com Indo-Pak text terms**: obtain written permission from Quran Foundation to bundle
   the word-by-word Indo-Pak text offline, or pick another licensed source (LICENSES.md rows 3–5).
3. **Qari audio permission**: which Qari for hints, and written permission from the rights holder
   (everyayah / quranicaudio / QUL are all UNVERIFIED). The Alafasy download added now is for the
   owner's personal testing only and must be removed or licensed before any distribution.
4. **Nastaleeq font licence**: KFGQPC / QUL Indopak / Digital Khatt — confirm embedding rights.
5. **Indo-Pak test recordings**: 30–50 learner recordings (phone mic, Indo-Pak style), ideally
   teacher-annotated with mistakes, to tune thresholds and measure false alerts.
6. Model hosting: the app downloads from Hugging Face at a pinned revision; mirror on our own host
   (same SHA-256) if HF availability or terms are a concern. Target devices for the test matrix.
