#!/usr/bin/env python3
"""Hands-on benchmark of harakat / phoneme-level Quran recognisers (docs/HARAKAT_MODELS.md).

  P="tools/harakat_eval/.venv/bin/python -I tools/harakat_eval/run_bench.py"
  $P accuracy --models hisnlabs,muminov,uabbas        # (a) 7 ayahs x 3 reciters vs DB text
  $P pairs    --models hisnlabs,muminov,uabbas,abdou  # (b) harakat minimal pairs spliced from Alafasy
  $P missing  --models hisnlabs,muminov,uabbas,abdou  # (c) one word cut out: does the model "auto-correct"?
  $P perf     --model hisnlabs                        # (d) load time, RTF, peak RSS (run once per model)

Audio: everyayah.com MP3s, local evaluation only (rights unclear, docs/LICENSES.md); cached under
models/harakat_eval/audio/ (gitignored). Word timings: Quran.com recitation 7 (Alafasy) segments in data/raw.
Reference text: data/build/quran_ref_v1.db only. Results: tools/harakat_eval/results/*.json (no Quran text is
written there except model outputs and DB-derived strings needed to read the cases).
"""
from __future__ import annotations

import argparse
import gzip
import json
import os
import sys
import time
import urllib.request

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "model_eval"))
import hcore  # noqa: E402
import models as M  # noqa: E402

AUDIO = os.path.join(hcore.MODELS, "audio")
RESULTS = os.path.join(hcore.HERE, "results")
RECITERS = ["Alafasy_128kbps", "Husary_128kbps", "Khaalid_Abdullaah_al-Qahtaanee_192kbps"]
AYAHS = [(1, 6), (1, 7), (2, 3), (2, 5), (18, 10), (36, 9), (67, 2)]
# Clips whose audio is not a plain reading of the ayah text (found by listening to model agreement; see doc).
AUDIO_ISSUES = {("Alafasy_128kbps", "18:10"): "reciter repeats a phrase (pausal form, then restarts)"}
URL = "https://everyayah.com/data/{}/{:03d}{:03d}.mp3"

# Target ayahs for the splice tests (Alafasy, word timings available): short/medium ayahs from several surahs.
SPLICE_TARGETS = ([(1, a) for a in range(2, 8)] + [(2, a) for a in range(2, 61)] + [(18, a) for a in range(1, 31)]
                  + [(36, a) for a in range(1, 41)] + [(67, a) for a in range(1, 31)])
N_PAIRS, N_MISSING = 16, 12


def fetch(reciter: str, s: int, a: int) -> str:
    d = os.path.join(AUDIO, reciter)
    os.makedirs(d, exist_ok=True)
    p = os.path.join(d, f"{s:03d}{a:03d}.mp3")
    if not os.path.exists(p) or os.path.getsize(p) == 0:
        req = urllib.request.Request(URL.format(reciter, s, a), headers={"User-Agent": "harakat-eval/1.0"})
        with urllib.request.urlopen(req, timeout=60) as r, open(p + ".part", "wb") as fh:
            fh.write(r.read())
        os.replace(p + ".part", p)
    return p


_segs: dict = {}


def segments(s: int, a: int) -> dict[int, tuple[int, int]]:
    if s not in _segs:
        with gzip.open(os.path.join(hcore.SEGS, f"{s:03d}.json.gz")) as f:
            _segs[s] = {af["verse_key"]: af["segments"] for af in json.load(f)["audio_files"]}
    return {int(x[1]): (int(x[2]), int(x[3])) for x in _segs[s][f"{s}:{a}"] if len(x) == 4}


def load_models(names: str):
    return [(n, M.REGISTRY[n]()) for n in names.split(",")]


def strip_word(w: str) -> str:
    """word.text_uthmani may carry ' <waqf sign>' after the word."""
    return w.split(" ")[0]


def ref_for(kind: str, words: list[str]) -> list:
    """Candidate reference token sequences for a model kind from a list of DB word strings: one per waqf
    reading for phoneme models (hcore.qps_variants), a single one for orthographic models."""
    text = " ".join(strip_word(w) for w in words)
    if kind == "qps":
        return [hcore.qps_tokens(v) for v in hcore.qps_variants(words)]
    if kind == "diac":
        return [hcore.clusters(text)]
    from asr_core import normalize  # noqa: PLC0415 (tools/model_eval is on sys.path)
    return [list(normalize(text).replace(" ", ""))]


def hyp_for(kind: str, out: str):
    if kind == "qps":
        return hcore.qps_tokens(out)
    if kind == "diac":
        return hcore.clusters(out)
    return list(out.replace(" ", ""))


def save(name, obj):
    os.makedirs(RESULTS, exist_ok=True)
    with open(os.path.join(RESULTS, name), "w") as fh:
        json.dump(obj, fh, ensure_ascii=False, indent=1)


# ---------------------------------------------------------------------------------------------- (a)

def cmd_accuracy(args):
    con = hcore.db()
    clips = []
    for rec in RECITERS:
        for s, a in AYAHS:
            clips.append((rec, s, a, hcore.load_audio(fetch(rec, s, a))))
    out = {"reciters": RECITERS, "ayahs": AYAHS, "models": {}}
    for name, m in load_models(args.models):
        m.run(clips[0][3])  # warm-up
        rows, tot = [], {}
        for rec, s, a, w in clips:
            row = hcore.ayah_row(con, s, a)
            t0 = time.perf_counter()
            hyp = m.run(w)
            dt = time.perf_counter() - t0
            if m.kind == "qps":
                ref, _ = hcore.best_variant(hcore.qps_variants(row["words"]), hyp)
                met = hcore.qps_metrics(ref, hyp)
                met["wasl_only_errors"] = hcore.qps_metrics(hcore.phonetize(row["tanzil"]), hyp)["errors"]
            else:
                met = hcore.diac_metrics(row["uthmani"], hyp)
                met2 = hcore.diac_metrics(row["tanzil"], hyp)
                met["vs_tanzil"] = {k: met2[k] for k in ("S", "D", "I", "matched", "h_mismatch")}
            met.update(reciter=rec, ayah=f"{s}:{a}", sec=len(w) / hcore.SR, infer_sec=dt, hyp=hyp)
            rows.append(met)
        if m.kind == "qps":
            agg = lambda rr: {  # noqa: E731
                "PER": sum(r["errors"] for r in rr) / sum(r["n_ref"] for r in rr),
                "VER": sum(r["vowel_err"] for r in rr) / sum(r["n_vowel"] for r in rr),
                "CER": sum(r["cons_err"] for r in rr) / sum(r["n_cons"] for r in rr),
                "exact_clips": sum(r["errors"] == 0 for r in rr), "clips": len(rr)}
        else:
            agg = lambda rr: {  # noqa: E731
                "LER": sum(r["S"] + r["D"] + r["I"] for r in rr) / sum(r["n_ref"] for r in rr),
                "HER": sum(r["h_mismatch"] for r in rr) / sum(r["matched"] for r in rr),
                "HER_all": sum(r["h_mismatch"] + r["lost_carry"] for r in rr) / sum(r["carry"] for r in rr),
                "HER_vs_tanzil": sum(r["vs_tanzil"]["h_mismatch"] for r in rr)
                / sum(r["vs_tanzil"]["matched"] for r in rr),
                "exact_clips": sum(r["S"] + r["D"] + r["I"] + r["h_mismatch"] == 0 for r in rr), "clips": len(rr)}
        clean = [r for r in rows if (r["reciter"], r["ayah"]) not in AUDIO_ISSUES]
        tot = {"all": agg(rows), "all_excl_audio_issues": agg(clean), **{rec: agg([r for r in rows if r["reciter"] == rec]) for rec in RECITERS}}
        tot["RTF"] = sum(r["infer_sec"] for r in rows) / sum(r["sec"] for r in rows)
        out["models"][name] = {"name": m.name, "kind": m.kind, "summary": tot, "clips": rows}
        print(name, json.dumps(tot, indent=None))
    save("accuracy.json", out)


# ---------------------------------------------------------------------------------------------- (b), (c)

def harakat_sig(w: str) -> tuple:
    return tuple(hcore.clusters(strip_word(w), fold=False))


def find_pairs(con, n: int):
    """Deterministic: for target words (not first/last of a SPLICE_TARGETS ayah, 3+ letters) find a source word
    elsewhere with the same norm_skeleton but a different harakat signature (and the same letter count), also
    not first/last in its ayah, whose substitution changes the phonetizer output of the target ayah.
    The two words must have the same *unfolded* letters (only harakat differ), a shadda difference on the first
    letter is rejected (that shadda comes from assimilation with the previous word in the source ayah, so it is
    not in the spliced audio), and each heard word is used once.
    Pairs whose harakat difference lies only on the final letter come last (case endings)."""
    targets = []
    for s, a in SPLICE_TARGETS:
        rows = con.execute("select word_index, text_uthmani, norm_skeleton from word where surah=? and ayah=? "
                           "order by word_index", (s, a)).fetchall()
        for wi, txt, sk in rows[1:-1]:
            if len(sk) >= 3:
                targets.append((s, a, wi, txt, sk, len(rows)))
    found, used_ayah, used_src = [], set(), set()
    for internal_only in (True, False):
        for s, a, wi, txt, sk, nw in targets:
            if (s, a) in used_ayah or len(found) >= n:
                continue
            seg_t = segments(s, a)
            if wi not in seg_t:
                continue
            sig_t = harakat_sig(txt)
            cands = con.execute(
                "select w.surah, w.ayah, w.word_index, w.text_uthmani, a.word_count from word w join ayah a "
                "on a.surah=w.surah and a.ayah=w.ayah where w.norm_skeleton=? order by w.id", (sk,)).fetchall()
            for s2, a2, wi2, txt2, nw2 in cands:
                if (s2, a2) == (s, a) or wi2 in (1, nw2):
                    continue
                sig_s = harakat_sig(txt2)
                if sig_s == sig_t or [c[0] for c in sig_s] != [c[0] for c in sig_t] or strip_word(txt2) in used_src:
                    continue
                if sig_s[0][1].replace("~", "") == sig_t[0][1].replace("~", "") and sig_s[0][1] != sig_t[0][1]:
                    continue
                diff = [i for i, (x, y) in enumerate(zip(sig_t, sig_s)) if x[1] != y[1]]
                if internal_only and diff == [len(sig_t) - 1]:
                    continue
                seg_s = segments(s2, a2).get(wi2)
                if not seg_s or not (250 <= seg_s[1] - seg_s[0] <= 1500):
                    continue
                words_t = hcore.ayah_row(con, s, a)["words"]
                heard = words_t[: wi - 1] + [txt2] + words_t[wi:]
                if ref_for("qps", words_t) == ref_for("qps", heard):
                    continue
                found.append({"target": [s, a, wi], "source": [s2, a2, wi2], "expected_word": strip_word(txt),
                              "heard_word": strip_word(txt2), "diff_letters": diff,
                              "final_letter_only": diff == [len(sig_t) - 1]})
                used_ayah.add((s, a))
                used_src.add(strip_word(txt2))
                break
    return found


def splice(s, a, wi, replacement: np.ndarray | None) -> np.ndarray:
    """Alafasy ayah with word wi replaced by `replacement` (None = cut out). 10 ms fades at every joint."""
    wave = hcore.load_audio(fetch("Alafasy_128kbps", s, a))
    seg = segments(s, a)
    lo, hi = seg[wi][0] * hcore.SR // 1000, seg[wi][1] * hcore.SR // 1000
    parts = [wave[:lo]] + ([replacement] if replacement is not None else []) + [wave[hi:]]
    f = 160
    ramp = np.linspace(0, 1, f, dtype=np.float32)
    out = []
    for i, p in enumerate(parts):
        p = p.copy()
        if len(p) > 2 * f:
            if i > 0:
                p[:f] *= ramp
            if i < len(parts) - 1:
                p[-f:] *= ramp[::-1]
        out.append(p)
    return np.concatenate(out)


def word_audio(s, a, wi) -> np.ndarray:
    wave = hcore.load_audio(fetch("Alafasy_128kbps", s, a))
    lo, hi = segments(s, a)[wi]
    return wave[lo * hcore.SR // 1000: hi * hcore.SR // 1000]


def verdict(m, hyp: str, ref_expected_words, ref_heard_words) -> dict:
    h = hyp_for(m.kind, hyp)
    d_exp = min(hcore.edit_distance(r, h) for r in ref_for(m.kind, ref_expected_words))
    d_heard = min(hcore.edit_distance(r, h) for r in ref_for(m.kind, ref_heard_words))
    v = "heard" if d_heard < d_exp else ("expected" if d_exp < d_heard else "tie")
    return {"d_expected": d_exp, "d_heard": d_heard, "verdict": v, "hyp": hyp}


def cmd_pairs(args):
    con = hcore.db()
    pairs = find_pairs(con, N_PAIRS)
    ms = load_models(args.models)
    for p in pairs:
        s, a, wi = p["target"]
        words_t = hcore.ayah_row(con, s, a)["words"]
        heard = words_t[: wi - 1] + [hcore.ayah_row(con, *p["source"][:2])["words"][p["source"][2] - 1]] + words_t[wi:]
        wave = splice(s, a, wi, word_audio(*p["source"]))
        p["results"] = {}
        for name, m in ms:
            p["results"][name] = verdict(m, m.run(wave), words_t, heard)
            # control: the unmodified ayah must come out closer to the expected text
            p["results"][name]["control"] = verdict(m, m.run(hcore.load_audio(fetch("Alafasy_128kbps", s, a))),
                                                    words_t, heard)["verdict"]
        print(p["target"], p["source"], {n: (r["verdict"], r["d_expected"], r["d_heard"], r["control"])
                                         for n, r in p["results"].items()})
    summ = {n: {k: sum(p["results"][n]["verdict"] == k for p in pairs) for k in ("heard", "expected", "tie")}
            | {"control_ok": sum(p["results"][n]["control"] == "expected" for p in pairs)} for n, _ in ms}
    print(json.dumps(summ))
    save("pairs.json", {"summary": summ, "pairs": pairs})


def cmd_missing(args):
    con = hcore.db()
    cases = [p["target"] for p in find_pairs(con, N_MISSING)]  # same deterministic mid-ayah words
    ms = load_models(args.models)
    out = []
    for s, a, wi in cases:
        words_t = hcore.ayah_row(con, s, a)["words"]
        without = words_t[: wi - 1] + words_t[wi:]
        wave = splice(s, a, wi, None)
        r = {"target": [s, a, wi], "missing_word": strip_word(words_t[wi - 1]), "results": {}}
        for name, m in ms:
            # "heard" = the ayah without the word; "expected" = the full ayah (auto-correction)
            r["results"][name] = verdict(m, m.run(wave), words_t, without)
        print(r["target"], {n: (x["verdict"], x["d_expected"], x["d_heard"]) for n, x in r["results"].items()})
        out.append(r)
    summ = {n: {k: sum(c["results"][n]["verdict"] == k for c in out) for k in ("heard", "expected", "tie")}
            for n, _ in ms}
    print(json.dumps(summ))
    save("missing.json", {"summary": summ, "cases": out})


# ---------------------------------------------------------------------------------------------- (d)

def cmd_perf(args):
    import resource  # noqa: F401
    rss0 = hcore.peak_rss_mb()
    t0 = time.perf_counter()
    m = M.REGISTRY[args.model]()
    load = time.perf_counter() - t0
    rss_load = hcore.peak_rss_mb()
    clips = [hcore.load_audio(fetch(rec, s, a)) for rec in RECITERS for s, a in AYAHS]
    m.run(clips[0])
    t, sec = 0.0, 0.0
    for w in clips:
        t1 = time.perf_counter()
        m.run(w)
        t += time.perf_counter() - t1
        sec += len(w) / hcore.SR
    res = {"model": m.name, "threads": M.THREADS, "load_sec": load, "rss_before_mb": rss0, "rss_after_load_mb": rss_load,
           "peak_rss_mb": hcore.peak_rss_mb(), "audio_sec": sec, "RTF": t / sec, "longest_clip_sec": max(len(w) for w in clips) / hcore.SR,
           "files": {os.path.relpath(f, hcore.REPO): os.path.getsize(f) for f in m.files}}
    print(json.dumps(res))
    path = os.path.join(RESULTS, "perf.json")
    allp = json.load(open(path)) if os.path.exists(path) else {}
    allp[f"{args.model}@{M.THREADS}t"] = res
    save("perf.json", allp)


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    for c in ("accuracy", "pairs", "missing"):
        p = sub.add_parser(c)
        p.add_argument("--models", default="hisnlabs,muminov,uabbas")
    p = sub.add_parser("perf")
    p.add_argument("--model", required=True)
    a = ap.parse_args()
    {"accuracy": cmd_accuracy, "pairs": cmd_pairs, "missing": cmd_missing, "perf": cmd_perf}[a.cmd](a)


if __name__ == "__main__":
    main()
