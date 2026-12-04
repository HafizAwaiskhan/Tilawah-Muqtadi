"""Shared code for the harakat / phoneme model benchmark (docs/HARAKAT_MODELS.md).

No Quran text is typed in this file. Reference text comes from data/build/quran_ref_v1.db
(ayah.text_uthmani, ayah.text_uthmani_tanzil, word.text_uthmani); phoneme references come from the
MIT `quran-transcript` phonetizer run on that DB text. Only Unicode code points of *marks* are named
here (to classify characters), never words.

Two comparison schemes, both deterministic:

1. Diacritized-character models (output = Uthmani letters + harakat):
   `clusters()` splits text into letter clusters (base letter + its combining marks) after dropping
   Quranic annotation marks (waqf signs U+06D6-U+06DC, U+06DD-U+06DE, sajdah/stop signs U+06E9-U+06EC),
   tatweel and spaces. The *harakat label* of a cluster is the set of marks it carries among
   HARAKAT = fathatan, dammatan, kasratan, fatha, damma, kasra, shadda, sukun (U+064B-U+0652).
   Every other mark (maddah, hamza above, dagger alef, small high/low signs, small waw/yeh) is a
   spelling annotation and is ignored for the label. Letters are aligned by Levenshtein on a folded
   letter key (alef/hamza-seat/ya/ta-marbuta folding as norm-skeleton-v1), then
     LER = (S + D + I) / N_ref_letters               (letter error rate)
     HER = harakat-label mismatches / matched letters  (harakat error rate)
     HER_all = (harakat mismatches + ref letters that carry harakat but were deleted/substituted)
               / ref letters that carry harakat

2. Quran-phonetic-script (QPS) models (obadx/quran-transcript alphabet):
   `qps_tokens()` turns a QPS string into tokens: consonant tokens (a geminated consonant = two
   tokens, as QPS writes it), vowel tokens 'a','i','u' (short) / 'aa','ii','uu' (any length >= 2,
   madd counts folded) and the imala vowel. Tajweed-only marks (qalqala, sakt, rawm/ishmam, tatweel)
   are dropped. Levenshtein over tokens gives
     PER = (S + D + I) / N_ref_tokens
     VER = vowel-token errors / N_ref_vowel_tokens  (a sukun<->haraka, short<->long or a/i/u error)
     CER = consonant-token errors / N_ref_consonant_tokens (incl. lost/added gemination = shadda)
"""
from __future__ import annotations

import os
import sqlite3
import subprocess
import unicodedata

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", ".."))
DB = os.path.join(REPO, "data", "build", "quran_ref_v1.db")
MODELS = os.path.join(REPO, "models", "harakat_eval")
SEGS = os.path.join(REPO, "data", "raw", "quran_com_api_v4", "segments_recitation7")
SR = 16000

# ------------------------------------------------------------------------------------------ audio


def load_audio(path: str) -> np.ndarray:
    """Any file ffmpeg reads -> 16 kHz mono float32."""
    cmd = ["ffmpeg", "-nostdin", "-loglevel", "error", "-i", path, "-f", "f32le", "-ac", "1", "-ar", str(SR), "-"]
    return np.frombuffer(subprocess.run(cmd, check=True, capture_output=True).stdout, np.float32).copy()


# ------------------------------------------------------------------------------------------ DB


def db():
    return sqlite3.connect(f"file:{DB}?mode=ro", uri=True)


def ayah_row(con, surah: int, ayah: int) -> dict:
    r = con.execute("select text_uthmani, text_uthmani_tanzil, word_count from ayah where surah=? and ayah=?",
                    (surah, ayah)).fetchone()
    words = [w for (w,) in con.execute("select text_uthmani from word where surah=? and ayah=? order by word_index",
                                       (surah, ayah))]
    return {"uthmani": r[0], "tanzil": r[1], "word_count": r[2], "words": words}


# ------------------------------------------------------------------------------------------ diacritized text

HARAKAT = {chr(c) for c in range(0x064B, 0x0653)}  # tanween x3, fatha, damma, kasra, shadda, sukun
H_NAME = {"ً": "an", "ٌ": "un", "ٍ": "in", "َ": "a", "ُ": "u", "ِ": "i",
          "ّ": "~", "ْ": "0"}
ANNOTATION_DROP = ({chr(c) for c in range(0x06D6, 0x06DF)} | {chr(c) for c in range(0x06E9, 0x06ED)}
                   | {"ـ", "‏", "‎", "​", "﻿", " ", " "})
# letter folding for alignment only (same spirit as norm-skeleton-v1 N2-N6)
FOLD = {"ٱ": "ا", "أ": "ا", "إ": "ا", "آ": "ا", "ٲ": "ا",
        "ٳ": "ا", "ؤ": "و", "ئ": "ي", "ى": "ي", "ی": "ي",
        "ة": "ه", "ہ": "ه", "ک": "ك"}


def is_mark(ch: str) -> bool:
    return unicodedata.category(ch) in ("Mn", "Me") or ch in ("ۥ", "ۦ")  # small waw/yeh = annotation


def clusters(text: str, fold: bool = True) -> list[tuple[str, str]]:
    """[(letter key, harakat label)] for every base letter, annotation marks removed; letter key folded
    (alef forms, hamza seats, ya/ta-marbuta forms) unless fold=False."""
    out: list[list] = []
    for ch in text:
        if ch in ANNOTATION_DROP or unicodedata.category(ch) in ("Cf", "Co", "Nd", "Zs", "Po"):
            continue
        if is_mark(ch):
            if out:
                out[-1][1].add(ch)
            continue
        out.append([FOLD.get(ch, ch) if fold else ch, set()])
    return [(k, "".join(sorted(H_NAME[m] for m in marks if m in HARAKAT))) for k, marks in out]


def align(ref: list, hyp: list, key=lambda t: t):
    """Levenshtein alignment; returns list of (op, ref_index|None, hyp_index|None), op in M,S,D,I."""
    n, m = len(ref), len(hyp)
    rk, hk = [key(t) for t in ref], [key(t) for t in hyp]
    d = np.zeros((n + 1, m + 1), np.int32)
    d[:, 0] = np.arange(n + 1)
    d[0, :] = np.arange(m + 1)
    for i in range(1, n + 1):
        for j in range(1, m + 1):
            d[i, j] = min(d[i - 1, j] + 1, d[i, j - 1] + 1, d[i - 1, j - 1] + (rk[i - 1] != hk[j - 1]))
    ops, i, j = [], n, m
    while i > 0 or j > 0:
        if i > 0 and j > 0 and d[i, j] == d[i - 1, j - 1] + (rk[i - 1] != hk[j - 1]):
            ops.append(("M" if rk[i - 1] == hk[j - 1] else "S", i - 1, j - 1)); i -= 1; j -= 1
        elif i > 0 and d[i, j] == d[i - 1, j] + 1:
            ops.append(("D", i - 1, None)); i -= 1
        else:
            ops.append(("I", None, j - 1)); j -= 1
    return ops[::-1]


def edit_distance(a: list, b: list) -> int:
    prev = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        cur = [i]
        for j, y in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (x != y)))
        prev = cur
    return prev[-1]


def diac_metrics(ref_text: str, hyp_text: str) -> dict:
    r, h = clusters(ref_text), clusters(hyp_text)
    ops = align(r, h, key=lambda t: t[0])
    s = sum(o == "S" for o, _, _ in ops); dl = sum(o == "D" for o, _, _ in ops); ins = sum(o == "I" for o, _, _ in ops)
    matched = [(r[i], h[j]) for o, i, j in ops if o == "M"]
    hmis = [(a[1], b[1]) for a, b in matched if a[1] != b[1]]
    carry = sum(1 for t in r if t[1])
    lost = sum(1 for o, i, _ in ops if o in ("S", "D") and r[i][1])
    return {"n_ref": len(r), "S": s, "D": dl, "I": ins, "matched": len(matched), "h_mismatch": len(hmis),
            "carry": carry, "lost_carry": lost, "confusions": hmis}


# ------------------------------------------------------------------------------------------ QPS

QPS_SHORT = {"َ": "a", "ُ": "u", "ِ": "i", "۪": "e"}  # fatha damma kasra, imala mark
QPS_MADD = {"ا": "a", "ۥ": "u", "ۦ": "i"}  # alif, small waw, small yeh (madd letters)
QPS_DROP = {"ڇ", "ۜ", "ؙ", "ـ", " "}  # qalqala, sakt, rawm/ishmam mark, tatweel, space
QPS_MAP = {"ٲ": "ء"}  # tasheel hamza -> hamza


def qps_tokens(s: str) -> list[str]:
    out: list[str] = []
    i, n = 0, len(s)
    while i < n:
        c = QPS_MAP.get(s[i], s[i])
        if c in QPS_DROP:
            i += 1
            continue
        if c in QPS_SHORT:
            v = QPS_SHORT[c]
            j = i + 1
            while j < n and s[j] in QPS_DROP:
                j += 1
            k = j
            while k < n and s[k] in QPS_MADD:
                k += 1
            out.append(v + v if k > j and v != "e" else v)
            i = max(k, i + 1)
            continue
        if c in QPS_MADD:  # bare madd letters (no preceding short vowel written)
            j = i
            while j < n and s[j] == s[i]:
                j += 1
            out.append(QPS_MADD[c] * 2)
            i = j
            continue
        out.append(c)
        i += 1
    return out


def is_vowel_tok(t: str) -> bool:
    return t in ("a", "i", "u", "e", "aa", "ii", "uu")


def qps_metrics(ref: str, hyp: str) -> dict:
    r, h = qps_tokens(ref), qps_tokens(hyp)
    ops = align(r, h)
    ev = ec = 0
    for o, i, j in ops:
        if o == "M":
            continue
        t = r[i] if i is not None else h[j]
        if is_vowel_tok(t) or (o == "S" and is_vowel_tok(h[j])):
            ev += 1
        else:
            ec += 1
    nv = sum(is_vowel_tok(t) for t in r)
    return {"n_ref": len(r), "n_vowel": nv, "n_cons": len(r) - nv, "errors": sum(o != "M" for o, _, _ in ops),
            "vowel_err": ev, "cons_err": ec}


_PHON = None


def phonetize(uthmani_tanzil: str) -> str:
    """QPS of a Tanzil-Uthmani string (pause/sajda/hizb marks removed) with the MIT quran-transcript phonetizer.
    Hafs, madd lengths left at the package default; madd counts are folded by qps_tokens anyway."""
    global _PHON
    import quran_transcript as qt
    if _PHON is None:
        _PHON = qt
    text = "".join(ch for ch in uthmani_tanzil if ch not in {chr(c) for c in range(0x06D6, 0x06DD)}
                   and ch not in ("۞", "۩"))
    text = " ".join(text.split())
    return qt.quran_phonetizer(text, qt.default_moshaf, remove_spaces=True).phonemes


WAQF_SIGNS = {chr(c) for c in range(0x06D6, 0x06DD)}


def qps_variants(words: list[str], max_marks: int = 4) -> list[str]:
    """QPS references of one ayah for every way of reading its waqf signs: continue (wasl) or stop there.
    Reciters stop at some waqf signs (pausal form: tanween fath -> long a, final haraka dropped, no idgham across
    the stop), so a single wasl reference would count correct recitation as errors. `words` are DB word strings
    (word.text_uthmani, which may end with ' <waqf sign>'). Each stretch is phonetized on its own and the QPS
    strings are concatenated. Deterministic; at most 2**max_marks variants (later marks are read as wasl)."""
    base = [w.split(" ")[0] for w in words]
    marks = [i for i, w in enumerate(words[:-1]) if any(ch in WAQF_SIGNS for ch in w)][:max_marks]
    out = []
    for mask in range(1 << len(marks)):
        stops = {marks[k] for k in range(len(marks)) if mask >> k & 1}
        parts, cur = [], []
        for i, w in enumerate(base):
            cur.append(w)
            if i in stops:
                parts.append(cur)
                cur = []
        if cur:
            parts.append(cur)
        q = "".join(phonetize(" ".join(p)) for p in parts)
        if q not in out:
            out.append(q)
    return out


def best_variant(variants: list[str], hyp: str) -> tuple[str, int]:
    h = qps_tokens(hyp)
    scored = [(edit_distance(qps_tokens(v), h), k) for k, v in enumerate(variants)]
    d, k = min(scored)
    return variants[k], d


def peak_rss_mb() -> float:
    import resource
    return resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024.0
