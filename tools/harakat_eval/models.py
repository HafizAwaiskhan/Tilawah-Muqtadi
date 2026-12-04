"""Thin CPU wrappers for the shortlisted models (pinned revisions in fetch_models.sh).

Each wrapper: `.kind` ('qps' = Quran phonetic script, 'diac' = diacritized Uthmani characters),
`.run(wave16k_float32) -> str` (greedy CTC, no LM, no lexicon) and `.last_lp` (log-probs of the last call).
"""
from __future__ import annotations

import json
import os

import numpy as np

from hcore import MODELS, SR

THREADS = int(os.environ.get("HE_THREADS", "2"))


def _ort(path):
    import onnxruntime as ort
    so = ort.SessionOptions()
    so.intra_op_num_threads = THREADS
    so.inter_op_num_threads = 1
    return ort.InferenceSession(path, so, providers=["CPUExecutionProvider"])


def _greedy(lp: np.ndarray, blank: int, symbols) -> str:
    ids = lp.argmax(-1)
    out, prev = [], -1
    for i in ids:
        if i != prev and i != blank:
            out.append(symbols[int(i)])
        prev = i
    return "".join(out)


# ------------------------------------------------------------------ Hisnlabs/tajweed-v2 (Apache-2.0)

def whisper_logmel(audio: np.ndarray) -> np.ndarray:
    """Whisper 80-bin log-mel at the clip's own length (no 30 s padding), as faster-whisper's FeatureExtractor
    (padding=0): STFT n_fft 400 / hop 160 / periodic Hann, centre reflect padding, power, Slaney mel 0-8 kHz,
    log10 clamp 1e-10, floor at max-8, (x+4)/4, last STFT frame dropped."""
    import librosa
    n_fft, hop = 400, 160
    win = np.hanning(n_fft + 1)[:-1].astype(np.float64)
    x = np.pad(audio.astype(np.float64), (n_fft // 2, n_fft // 2), mode="reflect")
    frames = 1 + (len(x) - n_fft) // hop
    idx = np.arange(n_fft)[None, :] + hop * np.arange(frames)[:, None]
    spec = np.abs(np.fft.rfft(x[idx] * win, n=n_fft, axis=1)) ** 2  # [frames, 201]
    spec = spec[:-1].T
    fb = librosa.filters.mel(sr=SR, n_fft=n_fft, n_mels=80, fmin=0.0, fmax=8000.0, htk=False, norm="slaney")
    mel = fb @ spec
    log = np.log10(np.maximum(mel, 1e-10))
    log = np.maximum(log, log.max() - 8.0)
    return ((log + 4.0) / 4.0).astype(np.float32)


class Hisnlabs:
    name, kind = "Hisnlabs/tajweed-v2 (int8)", "qps"
    LEAD = int(SR * 0.4)  # inference.py pads 0.4 s of silence each side (training clips had silence)

    def __init__(self, variant="int8"):
        d = os.path.join(MODELS, "hisnlabs_tajweed_v2")
        self.meta = json.load(open(os.path.join(d, "config.json")))
        self.sess = _ort(os.path.join(d, "onnx", f"model-{variant}.onnx"))
        self.symbols = [""] + self.meta["phonemes"]
        self.name = f"Hisnlabs/tajweed-v2 ({variant})"
        self.files = [os.path.join(d, "onnx", f"model-{variant}.onnx")]

    def run(self, wave: np.ndarray) -> str:
        z = np.zeros(self.LEAD, np.float32)
        mel = whisper_logmel(np.concatenate([z, wave, z]))
        mel = mel[:, : min(3000, mel.shape[1] // 2 * 2)]
        self.last_lp = self.sess.run(None, {"mel": mel[None], "riwaya": np.array([0], np.int64)})[0][0]
        return _greedy(self.last_lp, 0, self.symbols)


# ------------------------------------------------------------------ mrmuminov/quran-fastconformer-ctc-ar (CC-BY-4.0)

def nemo_logmel(wave: np.ndarray, fb: np.ndarray):
    """Port of the model author's static/mel.js (= NeMo AudioToMelSpectrogramPreprocessor, dither off)."""
    n_fft, win_len, hop = 512, 400, 160
    x = wave.astype(np.float64)
    e = np.empty_like(x)
    e[0] = x[0]
    e[1:] = x[1:] - 0.97 * x[:-1]
    length = len(x) // hop
    frames = length + 1
    win = 0.5 - 0.5 * np.cos(2 * np.pi * np.arange(win_len) / (win_len - 1))
    pad = np.pad(e, (n_fft // 2, n_fft // 2 + n_fft))
    off = (n_fft - win_len) // 2
    idx = np.arange(win_len)[None, :] + off + hop * np.arange(frames)[:, None]
    buf = np.zeros((frames, n_fft))
    buf[:, off: off + win_len] = pad[idx] * win
    power = np.abs(np.fft.rfft(buf, n=n_fft, axis=1)) ** 2
    logmel = np.log(power @ fb.T + 2.0 ** -24).T  # [80, frames]
    v = logmel[:, :length]
    mean = v.mean(1, keepdims=True)
    std = np.sqrt(((v - mean) ** 2).sum(1, keepdims=True) / (length - 1)) + 1e-5
    feats = np.zeros_like(logmel)
    feats[:, :length] = (v - mean) / std
    return feats.astype(np.float32), length


class Muminov:
    name, kind = "mrmuminov/quran-fastconformer-ctc-ar (int8)", "diac"

    def __init__(self):
        d = os.path.join(MODELS, "mrmuminov_fastconformer")
        self.vocab = json.load(open(os.path.join(d, "vocab.json")))
        self.fb = np.fromfile(os.path.join(d, "onnx", "fb.bin"), np.float32).reshape(80, 257).astype(np.float64)
        self.sess = _ort(os.path.join(d, "onnx", "model_int8.onnx"))
        self.files = [os.path.join(d, "onnx", "model_int8.onnx"), os.path.join(d, "onnx", "fb.bin")]

    def run(self, wave: np.ndarray) -> str:
        feats, length = nemo_logmel(wave, self.fb)
        lp, olen = self.sess.run(None, {"features": feats[None], "lengths": np.array([length], np.int64)})
        self.last_lp = lp[0][: int(olen[0])]
        return _greedy(self.last_lp, len(self.vocab), self.vocab)


# ------------------------------------------------------------------ uabbas79/quran-phoneme-w2v-bert (MIT)

def w2vbert_features(wave: np.ndarray):
    """Same as the model's inference.py v4 features(): Kaldi fbank (snip_edges) + per-bin normalisation with the
    variance floored at the median bin, stacked by 2 -> [1, T/2, 160]."""
    import torch
    import torchaudio
    f = torchaudio.compliance.kaldi.fbank(torch.as_tensor(wave, dtype=torch.float32)[None] * 32768.0, num_mel_bins=80,
                                          frame_length=25.0, frame_shift=10.0, dither=0.0,
                                          preemphasis_coefficient=0.97, remove_dc_offset=True, window_type="povey",
                                          round_to_power_of_two=True, low_freq=20.0, high_freq=0.0, use_energy=False,
                                          snip_edges=True, sample_frequency=SR)
    var = f.var(0, keepdim=True, unbiased=True)
    var = var.clamp(min=float(var.median()))
    f = (f - f.mean(0, keepdim=True)) / torch.sqrt(var + 1e-7)
    T = len(f) + len(f) % 2
    feats = torch.ones(1, T, 80)
    feats[0, : len(f)] = f
    mask = torch.zeros(1, T, dtype=torch.long)
    mask[0, : len(f)] = 1
    return feats.reshape(1, T // 2, 160), mask[:, 1::2]


class Uabbas:
    name, kind = "uabbas79/quran-phoneme-w2v-bert (fp32, torch)", "qps"

    def __init__(self, onnx_path: str | None = None):
        d = os.path.join(MODELS, "uabbas79_w2vbert")
        v = json.load(open(os.path.join(d, "vocab.json")))["phonemes"]
        self.symbols = [""] * (max(v.values()) + 1)
        for k, i in v.items():
            self.symbols[i] = "" if k == "[PAD]" else k
        self.onnx = onnx_path
        if onnx_path:
            self.sess = _ort(onnx_path)
            self.name = f"uabbas79/quran-phoneme-w2v-bert ({os.path.basename(onnx_path)})"
            self.files = [onnx_path]
        else:
            import torch
            from transformers import Wav2Vec2BertForCTC
            torch.set_num_threads(THREADS)
            self.model = Wav2Vec2BertForCTC.from_pretrained(d).eval()
            self.files = [os.path.join(d, "model.safetensors")]

    def run(self, wave: np.ndarray) -> str:
        feats, mask = w2vbert_features(wave)
        if self.onnx:
            lp = self.sess.run(None, {"input_features": feats.numpy(), "attention_mask": mask.numpy()})[0][0]
        else:
            import torch
            with torch.inference_mode():
                lp = torch.log_softmax(self.model(input_features=feats, attention_mask=mask).logits, -1)[0].numpy()
        self.last_lp = lp
        return _greedy(lp, 0, self.symbols)


# ------------------------------------------------------------------ baseline: Abdou/quran-asr-small (MIT, no harakat)

class Abdou:
    name, kind = "Abdou/quran-asr-small (int8, current app model)", "skel"

    def __init__(self):
        import sys
        from hcore import REPO
        sys.path.insert(0, os.path.join(REPO, "tools", "model_eval"))
        import asr_core
        self.core = asr_core
        d = os.path.join(REPO, "models", "abdou-quran-asr-small")
        self.asr = asr_core.QuranAsr(os.path.join(d, "model.int8.onnx"), os.path.join(d, "tokens.txt"), THREADS)
        self.files = [os.path.join(d, "model.int8.onnx")]

    def run(self, wave: np.ndarray) -> str:
        return self.asr.transcribe(wave).text


REGISTRY = {"abdou": Abdou,"hisnlabs": Hisnlabs, "hisnlabs_fp32": lambda: Hisnlabs("fp32"), "muminov": Muminov, "uabbas": Uabbas}
