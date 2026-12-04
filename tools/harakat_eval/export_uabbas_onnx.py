#!/usr/bin/env python3
"""(d) ONNX / INT8 feasibility for the 606 M uabbas79/quran-phoneme-w2v-bert (Wav2Vec2BertForCTC).

  tools/harakat_eval/.venv/bin/python -I tools/harakat_eval/export_uabbas_onnx.py

Writes models/harakat_eval/uabbas79_w2vbert/onnx/{model_fp32.onnx(+data), model_int8.onnx} (gitignored), then
checks that greedy outputs of fp32 / int8 ONNX equal the torch model on the 21 accuracy clips.
"""
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import hcore  # noqa: E402
import models as M  # noqa: E402
from run_bench import AYAHS, RECITERS, fetch  # noqa: E402


def main():
    import torch
    from onnxruntime.quantization import QuantType, quantize_dynamic
    from transformers import Wav2Vec2BertForCTC

    d = os.path.join(hcore.MODELS, "uabbas79_w2vbert")
    out = os.path.join(d, "onnx")
    os.makedirs(out, exist_ok=True)
    fp32, int8 = os.path.join(out, "model_fp32.onnx"), os.path.join(out, "model_int8.onnx")
    if not os.path.exists(int8):
        model = Wav2Vec2BertForCTC.from_pretrained(d).eval()
        feats, mask = M.w2vbert_features(hcore.load_audio(fetch(RECITERS[0], *AYAHS[0])))
        t0 = time.time()
        torch.onnx.export(model, (feats, mask), fp32, input_names=["input_features", "attention_mask"],
                          output_names=["logits"], opset_version=17, dynamo=False,
                          dynamic_axes={"input_features": {1: "frames"}, "attention_mask": {1: "frames"},
                                        "logits": {1: "frames"}})
        print("export", round(time.time() - t0, 1), "s")
        t0 = time.time()
        quantize_dynamic(fp32, int8, weight_type=QuantType.QInt8, op_types_to_quantize=["MatMul"])
        print("quantize", round(time.time() - t0, 1), "s")
    i8 = os.path.getsize(int8)  # fp32 = graph file + external-data tensors (every other file in the dir)
    sizes = {"model_int8.onnx": i8, "model_fp32 (with external data)": sum(
        os.path.getsize(os.path.join(out, x)) for x in os.listdir(out)) - i8}
    print("sizes MB", {k: round(v / 1e6) for k, v in sizes.items()})
    clips = [hcore.load_audio(fetch(r, s, a)) for r in RECITERS for s, a in AYAHS]
    ref = M.Uabbas()
    base = [ref.run(w) for w in clips]
    del ref
    for path in (fp32, int8):
        m = M.Uabbas(onnx_path=path)
        m.run(clips[0])
        t, sec, same, dist = 0.0, 0.0, 0, 0
        for w, b in zip(clips, base):
            t0 = time.perf_counter()
            h = m.run(w)
            t += time.perf_counter() - t0
            sec += len(w) / hcore.SR
            same += h == b
            dist += hcore.edit_distance(hcore.qps_tokens(b), hcore.qps_tokens(h))
        print(os.path.basename(path), f"identical {same}/{len(clips)}, token edits vs torch {dist}, RTF {t / sec:.3f}")


if __name__ == "__main__":
    main()
