#!/usr/bin/env python3
"""
Builds a realistic *mistake corpus* by splicing real Qari audio (docs/STATUS.md "Mistake corpus").

  tools/model_eval/.venv/bin/python -I tools/mistake_corpus/build_corpus.py

Inputs (downloaded / already in the repo, nothing typed by hand):
  * Alafasy per-ayah MP3s from everyayah.com (testing only, docs/LICENSES.md row 9), cached under
    models/audio/alafasy/Alafasy_128kbps/ (NOT under models/audio/everyayah/, which is the 30-clip
    e2e set).
  * Word timing segments of the same recitation (Quran.com recitation 7) from
    data/raw/quran_com_api_v4/segments_recitation7/ (docs/SOURCES.md).
  * Word ids / skeleton keys from the reference DB data/build/quran_ref_v1.db (used to pick the
    mistake word and a dissimilar substitute word; never written out as text).

Outputs (gitignored, under models/mistake_corpus/):
  <id>.pcm          16 kHz mono s16le
  <id>.words.tsv    what is actually heard: "word_id<TAB>start_ms<TAB>end_ms<TAB>role" per spoken word
                    (role: ok | wrong | repeat | correction)
  manifest_fast.tsv the correct/deletion/substitution clips again at tempo x1.25 (<id>_fast)
  manifest.tsv      one row per clip (header line first): id, variant, expect (offer|none|skip),
                    surah, ayah, word (1-based mistake word), mistake_word_id, mistake_end_ms
                    (end of the wrong word / the point where the missing word should have been),
                    near_pause (mistake word next to a waqf / ayah end), samples

Variants per target ayah (recited in context: preceding ayah(s) + target + following ayah):
  correct        unchanged                                               expect none
  deletion       mistake word cut out                                    expect offer
  substitution   mistake word replaced by a word from another ayah       expect offer
  repetition     mistake word said twice (0.3 s apart)                   expect none
  skip           rest of the target ayah skipped, next ayah follows      expect skip (reported separately)
  selfcorrect    wrong word, 0.6 s pause, then the correct word, go on   expect none
"""
from __future__ import annotations

import gzip
import json
import os
import sqlite3
import sys
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", ".."))
sys.path.insert(0, os.path.join(REPO, "tools", "model_eval"))

import numpy as np  # noqa: E402

import asr_core as core  # noqa: E402

SR = 16000
AUDIO = os.path.join(REPO, "models", "audio", "alafasy", "Alafasy_128kbps")
OUT = os.path.join(REPO, "models", "mistake_corpus")
DB = os.path.join(REPO, "data", "build", "quran_ref_v1.db")
SEGS = os.path.join(REPO, "data", "raw", "quran_com_api_v4", "segments_recitation7")
URL = "https://everyayah.com/data/Alafasy_128kbps/{:03d}{:03d}.mp3"

# Target ayahs (surah, ayah). Each is recited with >= MIN_CONTEXT_WORDS of preceding ayahs of the
# same surah and the following ayah (when the surah has one).
TARGETS = [(1, 5), (1, 7)] + [(67, a) for a in range(1, 11)] + [(112, 3), (112, 4), (2, 3), (2, 4), (2, 5)]
MIN_CONTEXT_WORDS = 6
INTER_AYAH_S = 0.7
TRAIL_S = 4.0
PAD_S = 0.6       # self-correction / skip hesitation
REPEAT_GAP_S = 0.3
FAST_TEMPO = 1.25
FAST_VARIANTS = ("correct", "deletion", "substitution")
EDGE_MS = 20      # extra audio kept around a word segment
FADE_MS = 10


def similarity(a: str, b: str) -> float:
    """Same as the engine's Similarity.normalized: 1 - levenshtein / max length."""
    if a == b:
        return 1.0
    n, m = len(a), len(b)
    if n == 0 or m == 0:
        return 0.0
    prev = list(range(m + 1))
    for i in range(1, n + 1):
        cur = [i] + [0] * m
        for j in range(1, m + 1):
            cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (a[i - 1] != b[j - 1]))
        prev = cur
    return 1.0 - prev[m] / max(n, m)


class Db:
    def __init__(self):
        self.c = sqlite3.connect(DB)
        self.count = dict(((s, a), n) for s, a, n in self.c.execute("SELECT surah, ayah, word_count FROM ayah"))

    def words(self, s, a):
        """[(word_id, key, has_stop_mark)] for an ayah, in order."""
        return [(i, k, bool(m)) for i, k, m in self.c.execute(
            "SELECT id, norm_skeleton, stop_marks FROM word WHERE surah=? AND ayah=? ORDER BY word_index", (s, a))]


_segs: dict[int, dict] = {}


def segments(s, a):
    if s not in _segs:
        with gzip.open(os.path.join(SEGS, f"{s:03d}.json.gz")) as f:
            d = json.load(f)
        _segs[s] = {af["verse_key"]: af["segments"] for af in d["audio_files"]}
    segs = [x for x in _segs[s][f"{s}:{a}"] if len(x) == 4]
    return {int(x[1]): (int(x[2]), int(x[3])) for x in segs}


_audio: dict = {}


def audio(s, a) -> np.ndarray:
    if (s, a) not in _audio:
        os.makedirs(AUDIO, exist_ok=True)
        p = os.path.join(AUDIO, f"{s:03d}{a:03d}.mp3")
        if not os.path.exists(p) or os.path.getsize(p) == 0:
            req = urllib.request.Request(URL.format(s, a), headers={"User-Agent": "mistake-corpus/1.0"})
            with urllib.request.urlopen(req, timeout=60) as r, open(p + ".part", "wb") as fh:
                fh.write(r.read())
            os.replace(p + ".part", p)
        _audio[(s, a)] = core.load_audio(p)
    return _audio[(s, a)]


class Builder:
    """Concatenates pieces; records where each spoken word lands in the output."""

    def __init__(self, seed: int):
        self.parts: list[np.ndarray] = []
        self.n = 0
        self.words: list[tuple[int, int, int, str]] = []
        self.rng = np.random.default_rng(seed)

    def ms(self) -> int:
        return self.n * 1000 // SR

    def silence(self, sec: float):
        # Low noise rather than digital zeros (a phone microphone is never exactly silent).
        x = self.rng.normal(0.0, 6e-4, int(sec * SR)).astype(np.float32)
        self.parts.append(x)
        self.n += len(x)

    def clip(self, x: np.ndarray):
        x = x.copy()
        f = min(len(x) // 2, FADE_MS * SR // 1000)
        if f > 0:
            ramp = np.linspace(0.0, 1.0, f, dtype=np.float32)
            x[:f] *= ramp
            x[-f:] *= ramp[::-1]
        self.parts.append(x)
        self.n += len(x)

    def word(self, s, a, w, word_id, role="ok"):
        """One word cut exactly at its segment (no edge: nothing of the neighbours leaks in)."""
        seg = segments(s, a)[w]
        wave = audio(s, a)
        lo = max(0, seg[0] * SR // 1000)
        hi = min(len(wave), seg[1] * SR // 1000)
        start = self.ms()
        self.clip(wave[lo:hi])
        self.words.append((word_id, start, self.ms(), role))

    def span(self, s, a, ws: list[int], ids: dict[int, int]):
        """Consecutive words of one ayah as one continuous cut (natural co-articulation). The cut gets
        EDGE_MS of extra audio only where it borders silence (ayah start / end), never next to a word
        that is cut away, so nothing of a deleted / replaced word leaks in."""
        if not ws:
            return
        seg = segments(s, a)
        wave = audio(s, a)
        n_words = max(seg)
        e0 = EDGE_MS if ws[0] == 1 else 0
        e1 = EDGE_MS if ws[-1] == n_words else 0
        lo = max(0, (seg[ws[0]][0] - e0) * SR // 1000)
        hi = min(len(wave), (seg[ws[-1]][1] + e1) * SR // 1000)
        base = self.ms() - (seg[ws[0]][0] - e0)
        self.clip(wave[lo:hi])
        for w in ws:
            self.words.append((ids[w], base + seg[w][0], base + seg[w][1], "ok"))

    def pcm(self) -> np.ndarray:
        x = np.concatenate(self.parts)
        return np.clip(np.round(x * 32768.0), -32768, 32767).astype("<i2")


def write_clip(cid, pcm, words):
    pcm.tofile(os.path.join(OUT, cid + ".pcm"))
    with open(os.path.join(OUT, cid + ".words.tsv"), "w") as fh:
        for (i, st, en, r) in words:
            fh.write(f"{i}\t{st}\t{en}\t{r}\n")


def pick_word(words) -> int:
    """1-based mistake word: middle of the ayah, not the first/last, preferring >= 3 letters."""
    n = len(words)
    cands = list(range(2, n)) or [min(2, n)]
    mid = (n + 1) / 2
    return min(cands, key=lambda k: (len(words[k - 1][1]) < 3, abs(k - mid)))


def main():
    db = Db()
    os.makedirs(OUT, exist_ok=True)
    # Donor pool for substitutions: every word of every target ayah (same reciter, real audio).
    pool = []
    for s, a in TARGETS:
        seg = segments(s, a)
        for w, (wid, key, _) in enumerate(db.words(s, a), start=1):
            if w in seg and 250 <= seg[w][1] - seg[w][0] <= 1200:
                pool.append((s, a, w, wid, key))

    rows = []
    fast_rows = []
    for ti, (s, a) in enumerate(TARGETS):
        tw = db.words(s, a)
        k = pick_word(tw)
        wid, key, _ = tw[k - 1]
        n = len(tw)
        ids = {w: tw[w - 1][0] for w in range(1, n + 1)}
        # near a pause point: the mistake word or its predecessor ends at a waqf / ayah end
        near_pause = tw[k - 1][2] or tw[k - 2][2] or k == n
        # context
        before = []
        b = a - 1
        while b >= 1 and sum(db.count[(s, x)] for x in before) < MIN_CONTEXT_WORDS:
            before.insert(0, b)
            b -= 1
        after = a + 1 if (s, a + 1) in db.count else None
        neighbours = {tw[j][1] for j in range(max(0, k - 3), min(n, k + 2))}
        donors = [d for d in pool if (d[0], d[1]) != (s, a)
                  and abs(len(d[4]) - len(key)) <= 2
                  and max(similarity(d[4], x) for x in neighbours) < 0.4]
        donor = donors[(ti * 7) % len(donors)]

        def ayah(bld, ss, aa):
            ww = db.words(ss, aa)
            bld.span(ss, aa, list(range(1, len(ww) + 1)), {w: ww[w - 1][0] for w in range(1, len(ww) + 1)})

        def context_before(bld):
            for x in before:
                ayah(bld, s, x)
                bld.silence(INTER_AYAH_S)

        def tail(bld):
            if after is not None:
                bld.silence(INTER_AYAH_S)
                ayah(bld, s, after)
            bld.silence(TRAIL_S)

        variants = ["correct", "deletion", "substitution", "repetition", "selfcorrect"] + (["skip"] if after else [])
        for v in variants:
            bld = Builder(seed=ti * 100 + len(v))
            bld.silence(0.5)
            context_before(bld)
            mistake_ms = -1
            if v == "correct":
                bld.span(s, a, list(range(1, n + 1)), ids)
                mistake_ms = next(st for (i, st, en, r) in bld.words if i == wid)
                tail(bld)
            elif v == "deletion":
                bld.span(s, a, list(range(1, k)), ids)
                mistake_ms = bld.ms()
                bld.span(s, a, list(range(k + 1, n + 1)), ids)
                tail(bld)
            elif v == "substitution":
                bld.span(s, a, list(range(1, k)), ids)
                bld.word(donor[0], donor[1], donor[2], donor[3], "wrong")
                mistake_ms = bld.words[-1][2]
                bld.span(s, a, list(range(k + 1, n + 1)), ids)
                tail(bld)
            elif v == "repetition":
                bld.span(s, a, list(range(1, k + 1)), ids)
                bld.silence(REPEAT_GAP_S)
                bld.word(s, a, k, wid, "repeat")
                mistake_ms = bld.words[-1][2]
                bld.span(s, a, list(range(k + 1, n + 1)), ids)
                tail(bld)
            elif v == "selfcorrect":
                bld.span(s, a, list(range(1, k)), ids)
                bld.word(donor[0], donor[1], donor[2], donor[3], "wrong")
                mistake_ms = bld.words[-1][2]
                bld.silence(PAD_S)
                bld.word(s, a, k, wid, "correction")
                bld.span(s, a, list(range(k + 1, n + 1)), ids)
                tail(bld)
            elif v == "skip":
                bld.span(s, a, list(range(1, k)), ids)
                bld.silence(PAD_S)
                mistake_ms = bld.ms()
                ayah(bld, s, after)
                bld.silence(TRAIL_S)
            expect = {"deletion": "offer", "substitution": "offer", "skip": "skip"}.get(v, "none")
            cid = f"{s:03d}{a:03d}_{v}"
            pcm = bld.pcm()
            write_clip(cid, pcm, bld.words)
            rows.append([cid, v, expect, s, a, k, wid, mistake_ms, int(near_pause), len(pcm)])
            if v in FAST_VARIANTS:
                # Faster delivery (hadr): same clip, tempo x FAST_TEMPO, pitch unchanged; times scaled.
                fast = core.tempo(pcm.astype(np.float32) / 32768.0, FAST_TEMPO)
                fpcm = np.clip(np.round(fast * 32768.0), -32768, 32767).astype("<i2")
                sw = [(i, int(st / FAST_TEMPO), int(en / FAST_TEMPO), r) for (i, st, en, r) in bld.words]
                write_clip(cid + "_fast", fpcm, sw)
                fast_rows.append([cid + "_fast", v, expect, s, a, k, wid, int(mistake_ms / FAST_TEMPO), int(near_pause), len(fpcm)])
            print(cid, f"{len(pcm) / SR:.1f}s", "word", k, "of", n, "donor", donor[:3] if v in ("substitution", "selfcorrect") else "")
    for name, rs in (("manifest.tsv", rows), ("manifest_fast.tsv", fast_rows)):
        with open(os.path.join(OUT, name), "w") as fh:
            fh.write("id\tvariant\texpect\tsurah\tayah\tword\tmistake_word_id\tmistake_end_ms\tnear_pause\tsamples\n")
            for r in rs:
                fh.write("\t".join(str(x) for x in r) + "\n")
    print(len(rows), "clips ->", OUT)


if __name__ == "__main__":
    main()
