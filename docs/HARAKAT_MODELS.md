# Harakat / phoneme-level recognition — model survey and hands-on benchmark

Status: research, **2026-12-04**. Tooling: `tools/harakat_eval/`. Question: is there a ready-made model
(or a cheap fine-tune) that hears **harakat** (fatha/kasra/damma/sukun/tanween/shadda, later madd and other
tajweed) in Quran recitation, under a licence that allows a **paid app / subscription** and runs **on
device**? Our current model (Abdou `quran-asr-small`, MIT) outputs bare letters, so it cannot see harakat
(confirmed below: 0 of 16 harakat substitutions visible) and it re-inserts a skipped word in 2 of 11 cases.

Tags: **[MEASURED]** = run here, **[DOCS]** = from the model/dataset card or paper, **[UNVERIFIED]** = not
confirmed (no licence text found, claim not tested, or legal reading needed). Licence verdicts are an
engineer's reading, **not legal advice**; every "OK" still needs the release-gate review of docs/LICENSES.md.

---

## 1. Summary

| | Hisnlabs/tajweed-v2 | uabbas79/quran-phoneme-w2v-bert | mrmuminov/quran-fastconformer-ctc-ar |
|---|---|---|---|
| Output | Quran phonetic script (QPS) phonemes: letters + a/i/u + madd counts + ghunna/ikhfa/iqlab/qalqala symbols | same QPS phoneme set (43 symbols) | fully **diacritized Uthmani characters** (62) |
| Size | **20.6 M** params, **23 MB** int8 ONNX | 606 M, 2.4 GB fp32, **876 MB** int8 ONNX (we exported it) | 109 M, 174 MB int8 ONNX |
| Model licence | **Apache-2.0** | MIT (metadata + card text) | CC-BY-4.0 (attribution: NVIDIA base) |
| Verdict for a paid app | **OK, with upstream caveats** (§6) | **Unclear** (selected on a Quran-Lab NPL-1.2 benchmark; §6) | OK (CC-BY) |
| Harakat/phoneme accuracy, 20 clean clips **[MEASURED]** | PER 0.69 %, vowel errors 0.38 % | PER 0.31 %, vowel errors 0.38 % | harakat error 0.12 % (but it writes orthography, see below) |
| Hears a spliced harakat change (15 valid pairs) **[MEASURED]** | **13 / 15** | **13 / 15** | 9 / 15 (4 "auto-corrected" to the expected text) |
| Missing word left missing (11 valid) **[MEASURED]** | 10 / 11 (1 tie) | 10 / 11 (1 tie) | 10 / 11 (1 re-inserted) |
| Reciter repeat transcribed (Alafasy 18:10) | yes | yes | **no — dropped (text prior)** |
| CPU RTF, 2 threads x86 **[MEASURED]** | **0.012** | 0.46 (torch fp32) | 0.015 |

**Recommendation (details §7): (A) usable now — `Hisnlabs/tajweed-v2`** as a second-pass "harakat checker"
next to the existing word tracker. It is small enough for any phone (23 MB, same RTF as our current model),
hears harakat changes that a text prior would hide, and is Apache-2.0. Before release: resolve the
upstream licence caveats (§6.1: distilled from Muaalem, whose code moved from MIT to the "QML" licence in
Oct 2026; training data includes everyayah + an unlicensed learner set), and calibrate on **learner** audio,
which nobody has done in a commercially usable way. (B) the same model is cheap to fine-tune (its own run:
37 min on one L4). (C) the missing piece is data, not models: no open, commercial-OK corpus of learner
recitations with harakat-level mistake labels exists — we must collect one (§7C).

---

## 2. Model candidates (searched HF models/datasets, GitHub, arXiv; 2026-12-04)

Search terms: quran phoneme/phonetic, tajweed, tashkeel, diacritized, harakat, quranic, tarteel, muaalem,
mispronunciation, MDD, IqraEval, QuranMB, w2v-bert quran, recitation, everyayah. ~150 HF repos screened;
the rows below are the ones that output phonemes or diacritized text for Quran recitation (or are commonly
assumed to), plus the main exclusions. Licence = HF `license:` tag unless stated; "verbatim" quotes the card.

| # | Model (link) | Arch / size | Output units | Training data (licence) | Model licence (verbatim) | Reported metrics [DOCS] | Paid app? | On device |
|---|---|---|---|---|---|---|---|---|
| 1 | [Hisnlabs/tajweed-v2](https://huggingface.co/Hisnlabs/tajweed-v2) rev `b3b0503d` | Whisper-base encoder (from tarteel-ai/whisper-base-ar-quran) + riwaya embedding + 11 CTC heads; **20.6 M**; 50 fps | QPS phonemes (42 + blank) incl. short vowels, madd counted per symbol, ghunna/ikhfa (ں), iqlab (۾), qalqala (ڇ); 10 sifat heads in the PyTorch weights; Hafs **and Warsh** | Distilled from obadx/muaalem-model-v3_2 labels; everyayah 13 Hafs reciters (no licence), RetaSy/quranic_audio_dataset (no licence), 2 Warsh reciters | "This model, rule engine and code \| Apache-2.0"; "Teacher labels \| obadx/muaalem-model-v3_2 (MIT)"; "Phonetizer \| quran-transcript (MIT)" | QDAT bench (159 learners) **PER 7.0 %**, madd ±1 count 95.9 %; held-out Hafs reciter PER 2.3 %; 4–9 % of correct words get a remark | **OK with caveats** (§6.1) | **Yes**: int8 ONNX 23 MB shipped; ≤30 s per call; bundled rule engine `imam.py` (Apache) |
| 2 | [uabbas79/quran-phoneme-w2v-bert](https://huggingface.co/uabbas79/quran-phoneme-w2v-bert) v4.2.2 rev `82ff39e5` | Wav2Vec2BertForCTC (w2v-BERT 2.0), **606 M**, 25 fps | Muaalem's 43 QPS symbols | muaalem-annotated-v3 (MIT), tarteel-ai/tlog (CC-BY-4.0), fawazahmed0/quran-audio (CC0 claimed) | "MIT, as are the base model, the stage-1 training data and the phoneme labels it builds on." (no LICENSE file in repo) | Quran-Lab tajweed benchmark `correct_t1p_test` PER **0.54 %**; 1.24 % of correct recitations wrongly flagged @0.3; not validated on learners | **Unclear**: checkpoint/threshold chosen on Quran-Lab benchmark (NPL-1.2, whose "Derivative" covers models "evaluated using the Work") | Too big for most phones: 876 MB int8 [MEASURED]; good **teacher/labeller** |
| 3 | [obadx/muaalem-model-v3_2](https://huggingface.co/obadx/muaalem-model-v3_2) | Wav2Vec2-BERT multi-level CTC (phonemes + 10 sifat), 606 M | QPS (11 levels) | [obadx/muaalem-annotated-v3](https://huggingface.co/datasets/obadx/muaalem-annotated-v3) (MIT, 848 h experts) | HF tag `license: mit` (card body is the empty template). **GitHub code obadx/quran-muaalem switched MIT → "Quran Muaalem License (QML) 1.0" on 2026-10-19** | paper [arXiv 2509.00094](https://arxiv.org/abs/2509.00094): avg PER 0.21 % / 1.94 % (test sets); QDAT bench teacher PER 4.9 % (Hisnlabs card) | **Unclear** (MIT on HF; author's current QML: commercial OK but **no ads** + mandatory free path + AI notice) | 876 MB int8 mirror exists ([Abddar/…-android-onnx](https://huggingface.co/Abddar/muaalem-v3-2-int8-android-onnx), MIT tag). Not benchmarked here (same family as #2; #1 is its distillation) |
| 4 | [mrmuminov/quran-fastconformer-ctc-ar](https://huggingface.co/mrmuminov/quran-fastconformer-ctc-ar) rev `8610befc` | NVIDIA FastConformer encoder (17 L) + new char-CTC head, **109 M**, 25 fps | **Diacritized Uthmani characters** (62), greedy, "no language model" | 37 everyayah reciters, 740 h (everyayah: no licence) | "CC-BY-4.0. This model is derived from NVIDIA's `stt_ar_fastconformer_hybrid_large_pcd_v1.0` (CC-BY-4.0); please credit NVIDIA" | CER 3.37 % on 6 held-out reciters (incl. Alafasy 1.28 %); "professional reciters only" | OK (attribution) | int8 ONNX 174 MB (MatMul int8, conv fp32) |
| 5 | [sysofwan/hifzguide-muaalem-mini](https://huggingface.co/sysofwan/hifzguide-muaalem-mini) (+ ONNX ports [tifa613/itqan-muaalem-mini-onnx](https://huggingface.co/tifa613/itqan-muaalem-mini-onnx), [mahmud71/muaalem-streaming](https://huggingface.co/mahmud71/muaalem-streaming)) | width-reduced Muaalem student, 116 M | QPS phonemes | FaisaI/tadabur (CC-BY-NC-4.0) | `agpl-3.0` | — | **Not OK** for a closed paid app (AGPL; NC data) | ~120–130 MB ONNX |
| 6 | [quranic-orgz/omni-ctc-ipa-v7-*](https://huggingface.co/quranic-orgz/omni-ctc-ipa-v7-attraux-aux0p4-20260928) | wav2vec2-large CTC, 315 M | 71 IPA-style tajweed-aware phonemes | hetchyy/everyayah-phonemes | `cc-by-nc-4.0` | pooled PER 6.07 % on 4 pro sets | **Not OK** (NC) | — |
| 7 | [Quran-Lab/tajweedformer-v4](https://huggingface.co/Quran-Lab/tajweedformer-v4), [zipformer_p-arabic-v3](https://huggingface.co/Quran-Lab/zipformer_p-arabic-v3), mirror [swaraadam/quran-phoneme-zipformer](https://huggingface.co/swaraadam/quran-phoneme-zipformer) (= Muno459 zipformer_p v2) | Zipformer CTC | phonemes | — | NPL-1.2 / "ONLY in applications that are FREE to end users" | MODEL_EVALUATION.md §2 | **Not OK** (excluded by owner) | — |
| 8 | [TBOGamer22/wav2vec2-quran-phonetics](https://huggingface.co/TBOGamer22/wav2vec2-quran-phonetics) | wav2vec2-base CTC, 94 M | Latin transliteration chars of **isolated words** | Buraaq/quran-md-words (no licence tag) | `apache-2.0` | "99.8 % eval accuracy" (word clips, same reciters) | Unclear (data licence) | small, but word-level transliteration, not harakat-faithful; not tested |
| 9 | IqraEval MSA-phoneme models: [Haitam03/iqraeval-w2vbert2-ctc](https://huggingface.co/Haitam03/iqraeval-w2vbert2-ctc) (MIT), [FatimahEmadEldin/wav2vec2-xls-r-300m-iqraeval](https://huggingface.co/FatimahEmadEldin/wav2vec2-xls-r-300m-iqraeval) (Apache), [MostafaMaroof/wav2vec2-arabic-phoneme-asr](https://huggingface.co/MostafaMaroof/wav2vec2-arabic-phoneme-asr) (Apache), IqraEval/Iqra_* baselines, nrshoudi/* | w2v-BERT / XLS-R / wav2vec2 CTC, 300–600 M | 68 MSA phonemes (IqraEval set, no tajweed) | IqraEval Iqra_train / Iqra_TTS (**CC-BY-NC-4.0**) | as tagged | QuranMB.v2 F1 0.46, PER 14 % (Haitam03); iqra_dev PER 9.3 % (MostafaMaroof) | **Unclear → treat as not OK** (models trained on NC data) | 300–600 M |
| 10 | [mohammed/fastconformer-quran-ar](https://huggingface.co/mohammed/fastconformer-quran-ar) | FastConformer hybrid RNNT/CTC, BPE | diacritized text (BPE) | tarteel-ai/everyayah | `cc-by-4.0` | 0.14 % WER everyayah val | OK | 4 GB repo; BPE + RNNT = strong text prior (auto-correct risk) [UNVERIFIED, not tested] |
| 11 | [rabah2026/wav2vec2-large-xlsr-53-arabic-quran-v_final](https://huggingface.co/rabah2026/wav2vec2-large-xlsr-53-arabic-quran-v_final) (+ 4-bit ONNX [mostafanewir70/quran-recitation-ctc-onnx](https://huggingface.co/mostafanewir70/quran-recitation-ctc-onnx)) | wav2vec2-large CTC, 315 M | Arabic text "with harakat" (per the ONNX mirror card) | not stated | `apache-2.0` | not stated | Unclear (data) | 240 MB 4-bit ONNX; not tested |
| 12 | Whisper fine-tunes: [tarteel-ai/whisper-base-ar-quran](https://huggingface.co/tarteel-ai/whisper-base-ar-quran) (Apache), [NightPrince/whisper-small-quran-tashkeel](https://huggingface.co/NightPrince/whisper-small-quran-tashkeel) (Apache, WER 41 %), [omartariq612/whisper-small-with-tajweed-tokens](https://huggingface.co/omartariq612/whisper-small-with-tajweed-tokens) | seq2seq | text (± tashkeel) | various | Apache-2.0 | — | OK | Autoregressive decoder = language model → **auto-corrects by design**; unsuitable as a mistake detector |
| 13 | ASR + text diacritizer pipelines: [NightPrince/Nemo-Arabic-STT-Diacritized](https://huggingface.co/NightPrince/Nemo-Arabic-STT-Diacritized) (CATT), [NAMAA-Space/Cohere-Speech-Tashkeel-2B](https://huggingface.co/NAMAA-Space/Cohere-Speech-Tashkeel-2B) | — | diacritized MSA text | — | CC-BY-4.0 / Apache | — | OK | Harakat are **predicted from text**, not heard: useless for mistakes |
| 14 | [TayyabKhan12/quran-harakat-ctc](https://huggingface.co/TayyabKhan12/quran-harakat-ctc), fryad-yaseen/quran-phoneme-ctc-*, testemailmailx/quran-phonetics-onnx, shafTheG/quran-ear, jodijhouranda/ayata-tajweed-multilevel-v1 | various | phonemes / harakat | — | **no licence** / no card | — | **Not OK** | — |
| — | [Quran-Lab/mfa-quran-hafs](https://huggingface.co/Quran-Lab/mfa-quran-hafs) | Montreal Forced Aligner acoustic model + dictionary from quran-transcript | phone-level **alignment** (67 phones) | QUL reciters ~110 h | `apache-2.0` | — | OK [UNVERIFIED: Quran-Lab's other assets are NPL] | server/desktop tool, useful for **labelling** data |

Papers read (abstracts): Muaalem / QPS / qdat_bench [2509.00094]; QuranMB.v1 benchmark [2506.07722]; IQRA 2026
challenge [2603.29087] (F1 +0.28 vs 2025 thanks to real mispronunciation data); AraS2P [2509.23504] (IqraEval
2025 winner, w2v-BERT + TTS error augmentation); Tadabur dataset [2604.18932]; Quran-MD [2601.17880]; comparative
Quranic ASR study [2606.19747]; QVoice [2305.07445]; RetaSy dataset [2405.02675].

### 2.1 Open Hafs phonetizer (replacement for our `hafs-g2p-v0`)
* **[obadx/quran-transcript](https://github.com/obadx/quran-transcript)** (PyPI `quran-transcript` 0.7.1):
  `quran_phonetizer(uthmani, MoshafAttributes)` → QPS phonemes + 10 sifat per phoneme, with mushaf options
  (madd lengths, idgham/ikhfa variants, waqf handling per call). **MIT** (code); the package also bundles the
  Tanzil Uthmani text (CC-BY-3.0, "CHANGING IT IS NOT ALLOWED") — we do not ship that copy, we only call the
  phonetizer on our DB text. **[MEASURED]** it accepts both `ayah.text_uthmani` (Quran.com) and
  `ayah.text_uthmani_tanzil` and gives identical QPS on all 7 test ayahs. It is the label generator of
  Muaalem, Hisnlabs and uabbas79, so its output is exactly what these models emit. Recommendation: adopt it
  (offline, at DB build time) as `phonetic_version = qps-quran-transcript-0.7.1`, store QPS per word plus the
  waqf variants, and drop our v0 G2P. Still needs teacher review of its rules (it is not "verified" by any
  authority we know of).
* Quran-Lab/quran-tajweed-phonetics (522k phones with rule attribution): **NPL-1.2 → not usable**.

---

## 3. Datasets

| Dataset | Content | Licence | Learner mistakes? | Usable for a paid product? |
|---|---|---|---|---|
| [obadx/muaalem-annotated-v3](https://huggingface.co/datasets/obadx/muaalem-annotated-v3) (+ [Luxbg/quran-muaalem-aligned](https://huggingface.co/datasets/Luxbg/quran-muaalem-aligned), word timings, MIT) | 848 h / 286 k segments of expert mushaf recitations (murattal/mujawwad/hadr), QPS labels | MIT (labels/packaging); recordings are third-party reciters' mushafs **[UNVERIFIED rights]** | no | training: same risk class as everyayah |
| [obadx/qdat_bench](https://huggingface.co/datasets/obadx/qdat_bench) | 159 learners × 1 ayah (5:109), human labels for phonemes, diacritics, ghunna/qalqala/madd | Apache-2.0 | **yes (tajweed + harakat)** | eval set: yes (small, one ayah) |
| [obadx/qdat](https://huggingface.co/datasets/obadx/qdat) | QDAT (≈1.5 k clips, 161 speakers, same ayah, 3 tajweed rules labelled) | MIT tag (original QDAT paper terms **[UNVERIFIED]**) | yes (3 rules) | probably |
| [sobolev210/quran-recitation-errors](https://huggingface.co/datasets/sobolev210/quran-recitation-errors) | 1,042 learner clips (451 Hafs, 591 Qalun), 61 with word-level error tags ("Wording", "Tajweed") | MIT | yes (word level, few) | yes (tiny) |
| [nurlingo/quran-recitation-events](https://huggingface.co/datasets/nurlingo/quran-recitation-events) | 200 memorisation-app transcripts with mistake/benign event labels; audio of 162 | CC-BY-4.0 | word level | yes (attribution) |
| [tarteel-ai/tlog](https://huggingface.co/datasets/tarteel-ai/tlog) (gated) | ~283 h phone recordings of app users | CC-BY-4.0 | no labels for mistakes (text targets) | yes (attribution), good for phone robustness |
| [fawazahmed0/quran-audio](https://huggingface.co/datasets/fawazahmed0/quran-audio) | many reciters | CC0 (uploader's claim) **[UNVERIFIED rights]** | no | risky |
| [RetaSy/quranic_audio_dataset](https://huggingface.co/datasets/RetaSy/quranic_audio_dataset) | ~7 k recitations of non-Arab learners, 1,166 annotated in 6 categories | **none stated** | yes (coarse) | **no** without permission |
| IqraEval: [Iqra_train](https://huggingface.co/datasets/IqraEval/Iqra_train), [Iqra_TTS](https://huggingface.co/datasets/IqraEval/Iqra_TTS), [QuranMB.v2](https://huggingface.co/datasets/IqraEval/QuranMB.v2), [Iqra_Extra_IS26](https://huggingface.co/datasets/IqraEval/Iqra_Extra_IS26) | MSA-phoneme MDD: native read speech, TTS with injected errors, 98 verses × 18 speakers with human mispronunciation labels | **CC-BY-NC-4.0** | **yes (phoneme level)** | **no** (research/benchmarking only) |
| [FaisaI/tadabur](https://huggingface.co/datasets/FaisaI/tadabur) | 1,400 h, 600+ reciters | CC-BY-NC-4.0 | no | no |
| Quran-Lab tajweed / ASR benchmarks, tajweed-phonetics | — | NPL-1.2 | (private mistake set) | **no** (and do not evaluate on them, §6.2) |
| tarteel-ai/everyayah, Buraaq/quran-md-*, zaibihassan/* (Apache tag), Madu786/* (CC-BY tag) | professional reciters | missing or uploader-asserted | no | **[UNVERIFIED]** rights of the reciters' recordings (as docs/LICENSES.md row 9) |

**Gap:** there is **no open, commercial-OK dataset of learner recitations with harakat-level mistake
labels** beyond qdat_bench (one ayah). IqraEval/QuranMB has exactly the right labels but is NC.

---

## 4. Benchmark method (`tools/harakat_eval/`)

All on CPU (Xeon 2.1 GHz, 4 vCPU, onnxruntime 1.32, 2 intra-op threads), greedy CTC, no LM/lexicon, each
model's own front-end re-implemented in numpy and checked (Whisper log-mel: max |Δ| 1.2e-7 vs transformers;
NeMo log-mel: a port of the author's own `mel.js`). References come only from `data/build/quran_ref_v1.db`
(and the MIT phonetizer run on it); no Quran text is written in code.

* **Phoneme models (QPS):** reference = `quran_phonetizer(word.text_uthmani of the ayah)`. Reciters stop at
  some waqf signs (pausal forms), so the reference is the **closest of all waqf readings** (each waqf sign
  read as stop or continue; ≤ 16 variants; deterministic). Without this, correct recitation scored 35 extra
  "errors" for Hisnlabs on 20 clips. Tokens: consonants (shadda = doubled consonant), vowels a/i/u, long
  aa/ii/uu (madd count folded), imala; qalqala/sakt/rawm marks ignored. **PER** = Levenshtein / ref tokens;
  **VER** = edits touching a vowel token / ref vowel tokens (fatha↔kasra, sukun↔haraka, short↔long).
* **Diacritized-character model:** Quranic annotation marks dropped (waqf U+06D6–06DE, U+06E9–06EC,
  tatweel); each base letter gets a label = its subset of {fathatan, dammatan, kasratan, fatha, damma,
  kasra, shadda, sukun}; other marks (dagger alef, maddah, small waw/yeh, U+06DF/06E0/06E2…) are spelling
  annotations, ignored. Letters aligned (folded alef/hamza-seat forms); **LER** = letter edits / letters;
  **HER** = label mismatches / aligned letters. Compared with both `text_uthmani` and `text_uthmani_tanzil`
  (identical result).
* **(b) Minimal pairs:** from the DB, deterministic search for word pairs with the **same letters** (same
  `norm_skeleton`, same unfolded letters) but different harakat, both not first/last in their ayah; the
  substitution must change the phonetizer output; a first-letter shadda difference (assimilation from the
  previous word) is rejected. The source word's audio (Alafasy, Quran.com recitation-7 word timings) is
  spliced into the target ayah in place of the expected word (10 ms fades). Verdict per model: output closer
  (edit distance) to the **heard** text = "revealed", closer to the **expected** text = "auto-corrected".
  Control: the unmodified ayah must be closer to the expected text.
* **(c) Missing word:** the same target words cut out of the ayah; "revealed" = closer to the text without
  the word.
* Audio: everyayah.com (local evaluation only; rights unclear, LICENSES.md row 9). Test set (a):
  7 ayahs (1:6, 1:7, 2:3, 2:5, 18:10, 36:9, 67:2) × Alafasy 128k, Husary 128k, Khalid al-Qahtani 192k =
  21 clips, 294 s. Training overlap: Hisnlabs holds out al-Qahtani; mrmuminov holds out Alafasy; Husary is
  probably in all training sets **[UNVERIFIED]**.

---

## 5. Results [MEASURED]

### 5.1 (a) Accuracy vs DB text (21 clips; "clean" = 20, without Alafasy 18:10)
Alafasy's 18:10 recording **repeats a phrase** (stops with the pausal form, then restarts). Both QPS models
transcribed the repeat; mrmuminov and our Abdou model output the canonical ayah (repeat dropped) — a text
prior. That clip is excluded from "clean".

| Model | PER clean | VER (harakat) clean | Exact clips | Alafasy / Husary / Qahtani PER | Notes |
|---|---:|---:|---:|---|---|
| Hisnlabs tajweed-v2 int8 | **0.69 %** | **0.38 %** | 15/20 | 0.00 / 0.00 / 1.94 % | fp32 = same (0.77 %): int8 costs nothing |
| uabbas79 w2v-BERT fp32 | **0.31 %** | **0.38 %** | 19/20 | 0.00 / 0.00 / 0.86 % | |
| mrmuminov FastConformer int8 | LER 0.23 % | HER **0.12 %** | 18/20 | — | writes **spelling**, not sound: tanween/final haraka written even where the reciter paused (pausal form) |
| Abdou quran-asr-small (baseline) | LER 0.00 % | HER 78 % (no harakat at all) | 0/21 with harakat | — | also dropped the 18:10 repeat |

Errors left on Qahtani (Hisnlabs): ن→ل in one word, a ghunna length, a vowel; everything else matched.

### 5.2 (b) Harakat minimal pairs (16 spliced, Alafasy)

| Target word | Source word | Letters differing | Hisnlabs | uabbas79 | mrmuminov | Abdou |
|---|---|---|---|---|---|---|
| 1:7:2 | 41:29:6 | 3,4,5 | revealed | revealed | revealed | tie |
| 2:2:6 | 2:143:34 | 1,2 | revealed | tie | tie | tie |
| 2:4:4 | 2:91:6 | 1,3 | revealed | revealed | revealed | tie |
| 2:5:2 | 42:51:21 | 2,3 | revealed | revealed | revealed | tie |
| 2:7:4 | 5:13:6 | 4,5 | revealed | revealed | revealed | tie |
| 2:8:5 | 2:126:8 | 3,4 | revealed | revealed | revealed | tie |
| 2:9:4 | 2:13:4 | 3 (fatha→kasra) | revealed | revealed | **auto-corr.** | tie |
| 2:10:2 | 8:2:8 | 4,5,6 | revealed | revealed | **auto-corr.** | tie |
| 2:13:4 | 2:9:4 | 3 (kasra→fatha) | revealed | revealed | revealed | tie |
| 2:14:7 † | 17:73:11 | 3 (tanween) | (revealed) | (auto-corr.) | (auto-corr.) | tie |
| 2:16:3 ‡ | 2:90:2 | 5 (damma→sukun) | auto-corr. | auto-corr. | auto-corr. | tie |
| 2:17:15 | 27:44:21 | 1,2,3,4 | revealed | revealed | revealed | tie |
| 2:18:2 | 2:50:3 | 1,2,3 | revealed | revealed | **auto-corr.** | tie |
| 2:20:4 | 2:7:8 | 4,5 | revealed | revealed | revealed | tie |
| 2:21:4 | 2:76:21 | 2,4 | tie § | revealed | tie § | tie |
| 2:22:2 | 16:124:2 | 1,2 | revealed | revealed | revealed | tie |

(word ids are surah:ayah:word in the DB; "tie" = equally close to both.) † Alafasy's 2:14 recording repeats a
phrase (control failed for the QPS models): invalid case. ‡ splice creates a sound sequence that cannot occur
(sukun waw directly before a sakin letter); all models insert the connecting damma — physically motivated,
counted as a miss. § the internal kasra **was** heard; the final vowel differs because the source word's
context is different, so the distance ties.
**Valid 15: Hisnlabs 13 revealed / 1 tie / 1 miss; uabbas79 13 / 1 / 1; mrmuminov 9 / 2 / 4 auto-corrected;
Abdou 0 (cannot see harakat).** Controls: unmodified ayahs closest to the expected text for every model.

### 5.3 (c) Missing word (12 cut-outs; 2:14 invalid as above)
Hisnlabs 10 revealed + 1 tie, uabbas79 10 + 1 tie, mrmuminov 10 + **1 re-inserted** (2:2:6),
**Abdou 9 + 2 re-inserted** (1:7:2 re-inserted in full, 2:2:6). The tie (2:2:6) is a timing-boundary
leftover: the QPS models wrote the remaining fragment of the cut word, the two text-prior models wrote the
whole word.

### 5.4 (d) Cost on CPU (x86, 2 threads, 21 clips 294 s; peak RSS includes Python + libs)

| Model | Files | Params | Load | RTF | Peak RSS | ONNX / INT8 |
|---|---|---:|---:|---:|---:|---|
| Hisnlabs tajweed-v2 | 23.2 MB int8 (82.5 MB fp32) | 20.6 M | 0.14 s | **0.012** (fp32 0.017) | 375 MB | shipped by author; int8 = fp32 accuracy; standard ops; input = Whisper log-mel (easy to port) |
| mrmuminov FastConformer | 174 MB int8 + 82 kB mel bank | 109 M | 0.64 s | 0.015 | 648 MB | shipped by author (conv fp32) |
| uabbas79 w2v-BERT | 2.42 GB safetensors | 606 M | 3.8 s | 0.46 (torch fp32) | 4.1 GB | **we exported**: see 5.5 |
| Abdou (current) | 36 MB int8 | 33 M | 0.25 s | 0.012 | 363 MB | — |

### 5.5 uabbas79 → ONNX / INT8 [MEASURED]
`torch.onnx.export` (opset 17, legacy exporter) works in 10 s; dynamic INT8 (MatMul) in 12 s. fp32 ONNX
(2.4 GB external data): **21/21 transcripts identical** to torch, RTF 0.53. INT8 ONNX **876 MB**: 20/21
identical (1 token differs in 294 s of audio), RTF **0.34** — ~28× slower than Hisnlabs (RAM of the ONNX run not measured):
feasible for a server or a high-end phone, not for the target device range.

On a mid-range phone expect ~3–6× the x86 RTF (MODEL_EVALUATION §3.4): Hisnlabs ≈ 0.04–0.07 → a 10 s
ayah window costs ~0.5 s of one core. All three use full attention (not streaming): run them per ayah /
phrase (≤ 30 s for Hisnlabs) after the tracker has located the reciter, not on every audio hop.

---

## 6. Licence analysis

### 6.1 Hisnlabs/tajweed-v2 — Apache-2.0, with three upstream questions
1. **Muaalem lineage.** It is distilled from `obadx/muaalem-model-v3_2` labels. Those weights are tagged MIT on
   HF (last modified 2025-09-04). The author's GitHub project moved from MIT (2025-08-16) to **QML 1.0** (Apache
   2.0 + conditions) on 2026-10-15/19. QML defines "Model Derivative" as anything "trained, fine-tuned,
   distilled … from the Model" and requires, verbatim: an AI advisory notice before first use and always
   reachable ("This Quranic Teacher is an artificial-intelligence model that may make mistakes…", in every UI
   language and Arabic); "The Work, Derivative Works, and every Covered Product must never include
   Advertisements"; "Commercial use, commercial distribution, and charging fees … are permitted", but if a fee
   is charged "You must also provide a clear, easy-to-access, no-cost method of using the featues offered by this
   work" (automatic for World-Bank low / lower-middle income economies, self-declared hardship path
   elsewhere); "adhere to the rulings of Islamic Sharia". Whether QML reaches the MIT-tagged HF weights (and a
   distillation made from them in Nov 2026) is a **legal question [UNVERIFIED]**. Practical stance: either get
   written confirmation from obadx and HisnLabs that the HF weights stay MIT, or **design to comply with QML
   anyway** (no ads, free hardship tier, AI notice) — all compatible with a subscription app.
2. **Training audio provenance:** everyayah reciters (no licence, same as our Abdou model and LICENSES.md row 9)
   and RetaSy learner data (no licence stated). The model licence is Apache-2.0; data provenance is a residual
   risk of the same class we already accept for Abdou (row 14).
3. Base encoder `tarteel-ai/whisper-base-ar-quran` (Apache-2.0) → ship Apache NOTICE/attribution.
Bundled `imam.py` rule engine is Apache-2.0; its Python deps include `Levenshtein` (GPL) — irrelevant once
ported to Kotlin.

### 6.2 uabbas79 — MIT, but Quran-Lab NPL-1.2 exposure
Its card says checkpoint, restart removal and threshold were selected on `correct_t1p_dev` of
`Quran-Lab/quran-tajweed-benchmark`, whose licence is `quran-lab-npl-1.2`, and it outputs a mapping to the
benchmark's `tj3` tokens. NPL-1.2 calls "any model … evaluated using the Work or its outputs" a Derivative
that must stay NPL (no charging, no ads). Enforceability against a third party's MIT release is doubtful, but
this is exactly the licence the owner wants to avoid: **do not ship uabbas79 in a paid app without a legal
opinion**; using it as an offline *teacher/labeller* is a smaller but non-zero exposure. (Also: never run our
own models on Quran-Lab benchmarks.)

### 6.3 mrmuminov — CC-BY-4.0
Commercial OK with attribution to mrmuminov and NVIDIA (base model). Training audio = everyayah (row 9 risk).

---

## 7. Recommendation

### (A) Usable now: Hisnlabs/tajweed-v2 as a harakat checker — integration plan
1. **Keep Abdou for tracking** (word position, skips, wrong ayah); it is proven for that. Add Hisnlabs as a
   **second pass** on the audio of the current ayah/phrase (≤ 30 s window chosen by the tracker, e.g. on a
   pause or ayah end). Cost ≈ 0.5 s CPU per 10 s window on a phone; 23 MB extra download.
2. **Reference:** precompute QPS per word with `quran-transcript` (MIT) at DB build time, with waqf variants
   (as in §4); new table `word_qps(word_id, variant, qps)`. This also replaces our v0 G2P.
3. **Comparison (Kotlin):** Whisper log-mel (numpy reference in `models.py:whisper_logmel`), ORT Mobile,
   greedy CTC with per-symbol probability and time (frame × 20 ms), align heard QPS to the closest legal
   reference; report per word: vowel substitution (fatha/kasra/damma), sukun↔haraka, missing/extra
   shadda (gemination), tanween, short↔long madd. Only flag when the heard symbol's probability ≥ a threshold
   (Hisnlabs uses 0.3 / 0.7 for "clear" errors) — calibrate on learner audio before turning on by default.
4. Later Tajweed: madd counts (timed, as `imam.py` does), ghunna/ikhfa/iqlab/qalqala symbols are already in
   the output; port the relevant parts of `imam.py` (Apache) and treat them as "hints", never rulings.
5. UX/legal: show the AI advisory notice (needed under QML anyway), no ads in the app, free hardship path if
   the app charges; NOTICE/attribution for Apache + Tarteel base + Muaalem lineage + quran-transcript.
6. **Gate:** on device test of RTF/RAM; learner false-alarm rate. Card: 4–9 % of correctly read words get a
   remark, 7 % PER on learners (QDAT). That is too noisy for automatic "mistake" prompts; start with
   "check this word" hints at high confidence, collect feedback, then tune.

### (B) Fine-tunable base, if (A) is not good enough on our users
* **Base: Hisnlabs/tajweed-v2 PyTorch weights** (Apache-2.0, `model.safetensors` 83 MB with all 11 heads,
  `modeling.py` included). Its own v2 run: 27.7 k clips, **8 epochs on one NVIDIA L4 in ~37 min**. Expect a
  fine-tune on 50–200 h to take 2–10 L4-GPU-hours (~$2–10 at ~$0.8/h) per run; budget ~$100–300 including
  sweeps and teacher labelling.
* **Labels:** generate QPS with quran-transcript from the known ayah text, then filter clips whose audio
  disagrees (a teacher model such as Muaalem/uabbas79 as filter, **or** our own alignment) — check licences
  of any teacher first (§6). For learner data, the label must be **what was said** (teacher-corrected), not the
  ayah text.
* **Open data you can use commercially:** tarteel-ai/tlog (CC-BY-4.0, phone audio, gated), muaalem-annotated-v3
  (MIT labels; recordings' rights UNVERIFIED), qdat/qdat_bench (MIT/Apache, evaluation), sobolev210 (MIT, 61
  error clips), nurlingo events (CC-BY-4.0). Not usable: IqraEval (NC), Tadabur (NC), RetaSy (no licence),
  Quran-Lab (NPL).
* A larger base (w2v-BERT 2.0, MIT, 600 M) gives better PER (uabbas79 0.54 % on pros) but cannot run on most
  phones (876 MB int8); use it only as a server-side teacher, then distil into the small model (the Hisnlabs
  recipe). Training a w2v-BERT teacher from scratch: ~1–2 A100-days (~$50–150) **[ESTIMATE]**.

### (C) What data must be collected (needed in any case)
No commercial-OK learner corpus with harakat-level labels exists. Collect, with explicit consent and a licence
we own: **≥ 50 h of learner recitation** (phone mic, men/women/children, Arab and non-Arab, Indo-Pak
accent), on a fixed ayah set covering every haraka/tanween/shadda/madd pattern; each clip **annotated by a
qualified teacher** at word level with the error type (wrong haraka, sukun/haraka, shadda, tanween, madd,
letter) — target ≥ 3 k real mistakes for calibration and an honest test set. Bootstrap it with (i) our
splice method (§4b, unlimited, but professional voice only) and (ii) the in-app "report wrong hint" flow.

---

## 8. Reproduce
```sh
python3 -m venv tools/harakat_eval/.venv
tools/harakat_eval/.venv/bin/pip install -r tools/harakat_eval/requirements.txt
tools/harakat_eval/fetch_models.sh            # pinned revisions, SHA-256 = HF LFS oid -> models/harakat_eval/
P="tools/harakat_eval/.venv/bin/python -I tools/harakat_eval/run_bench.py"
$P accuracy --models hisnlabs,hisnlabs_fp32,muminov,uabbas,abdou
$P pairs    --models hisnlabs,muminov,uabbas,abdou
$P missing  --models hisnlabs,muminov,uabbas,abdou
for m in hisnlabs muminov abdou uabbas; do $P perf --model $m; done
tools/harakat_eval/.venv/bin/python -I tools/harakat_eval/export_uabbas_onnx.py
```
Results land in `tools/harakat_eval/results/{accuracy,pairs,missing,perf}.json` (committed; they contain model
outputs and DB-derived strings only). `abdou` needs `models/abdou-quran-asr-small/` from
`tools/model_eval/fetch_inputs.sh`.

## 9. Not verified / open
* Learner accuracy of any candidate on **our** users (only the card's QDAT numbers exist). Phone audio, women,
  children, Indo-Pak accent: untested here.
* On-device RTF/RAM; NNAPI/XNNPACK behaviour of the Whisper encoder.
* Legal: QML reach over MIT-tagged Muaalem weights and Hisnlabs; NPL reach over uabbas79; everyayah and
  RetaSy audio rights in training sets. Owner should add rows to docs/LICENSES.md once decided.
* Not tested hands-on: obadx/muaalem-model-v3_2 itself, rabah2026 wav2vec2 (harakat claimed), mohammed
  FastConformer (BPE), tarteel Whisper — the latter two have decoders/BPE that favour auto-correction.
* The splice test uses one professional voice and 15 pairs; the pair search is deterministic but small.
