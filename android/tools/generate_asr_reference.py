#!/usr/bin/env python3
"""Generate a GigaAM reference for the Android recognizer tests.

Runs the pinned ONNX exports the same way the desktop pipeline does: log-mel
features from GigaAM's frontend (center=False, 64 mels), then

- ``ctc``: (batch, 64, time) → log_probs → greedy CTC with blank removal;
- ``rnnt``: (batch, 64, time) → encoder → projected → advance → token ids.

Saves the model input features and the decoded reference (token ids and text)
so the Kotlin test can compare both, in that order — first shapes and token
count, then values.

Usage:
    python generate_asr_reference.py --kind ctc --wav <file.wav> \
        --model <ctc.onnx> --vocab <vocab.txt> --out <dir> [--name liquid_smoke]
    python generate_asr_reference.py --kind rnnt --wav <file.wav> \
        --encoder <encoder.onnx> --advance <advance.onnx> --vocab <vocab.txt> \
        --out <dir> [--name liquid_smoke_v4]
"""

from __future__ import annotations

import argparse
import json
import wave
from pathlib import Path

import numpy as np
import onnxruntime as ort
import torch
import torchaudio

SAMPLE_RATE = 16_000
N_MELS = 64
WIN_LENGTH = 320
HOP_LENGTH = 160
N_FFT = 320


def read_wav(path: Path) -> np.ndarray:
    with wave.open(str(path), "rb") as handle:
        if handle.getnchannels() != 1 or handle.getsampwidth() != 2:
            raise SystemExit(f"{path}: нужен моно PCM16")
        if handle.getframerate() != SAMPLE_RATE:
            raise SystemExit(f"{path}: нужна частота {SAMPLE_RATE}")
        frames = handle.readframes(handle.getnframes())
    return np.frombuffer(frames, dtype="<i2").astype(np.float32) / 32768.0


def features(waveform: np.ndarray) -> np.ndarray:
    audio = torch.from_numpy(waveform).unsqueeze(0)
    mel = torchaudio.transforms.MelSpectrogram(
        sample_rate=SAMPLE_RATE,
        n_mels=N_MELS,
        win_length=WIN_LENGTH,
        hop_length=HOP_LENGTH,
        n_fft=N_FFT,
        center=False,
    )(audio)
    return torch.log(torch.clamp(mel, 1e-9, 1e9)).squeeze(0).transpose(0, 1).numpy().astype(np.float32)


def load_vocab(path: Path) -> list[str]:
    vocab: list[str] = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        token, _, index = line.rpartition(" ")
        vocab.append(token)
        assert int(index) == len(vocab) - 1, f"{path}: индекс {index} не совпал с позицией"
    return vocab


def render(tokens: list[int], vocab: list[str]) -> str:
    pieces = [vocab[token] for token in tokens if 0 <= token < len(vocab)]
    return "".join(pieces).replace("▁", " ").strip()


def decode_ctc(log_probs: np.ndarray, vocab: list[str], blank: int) -> list[int]:
    ids = log_probs.argmax(axis=-1).astype(np.int64)
    collapsed: list[int] = []
    previous = -1
    for token in ids:
        if token != previous:
            collapsed.append(int(token))
        previous = int(token)
    return [token for token in collapsed if token != blank]


def run_ctc(args: argparse.Namespace, feats: np.ndarray, vocab: list[str]) -> dict:
    blank = len(vocab) - 1
    session = ort.InferenceSession(str(args.model), providers=["CPUExecutionProvider"])
    log_probs = session.run(
        ["log_probs"],
        {
            "features": np.ascontiguousarray(feats.T[None, :, :], dtype=np.float32),
            "feature_lengths": np.array([feats.shape[0]], dtype=np.int64),
        },
    )[0][0]
    tokens = decode_ctc(log_probs, vocab, blank)
    return {
        "kind": "ctc",
        "model": args.model.name,
        "blank": blank,
        "log_prob_frames": int(log_probs.shape[0]),
        "tokens": tokens,
        "text": render(tokens, vocab),
    }


def run_rnnt(args: argparse.Namespace, feats: np.ndarray, vocab: list[str]) -> dict:
    encoder = ort.InferenceSession(str(args.encoder), providers=["CPUExecutionProvider"])
    advance = ort.InferenceSession(str(args.advance), providers=["CPUExecutionProvider"])

    signal = np.ascontiguousarray(feats.T[None, :, :], dtype=np.float32)
    feed = {"audio_signal": signal, "length": np.array([feats.shape[0]], dtype=np.int64)}
    if args.language_slots > 0:
        # One-hot языка: слот 0 — автоопределение, слот i+1 — i-й язык.
        language = np.zeros((1, args.language_slots), dtype=np.float32)
        language[0, args.language_slot] = 1.0
        feed["language_vector"] = language
    encoded_len, head = encoder.run(None, feed)
    raw = advance.run(
        None,
        {
            "projected": np.ascontiguousarray(head, dtype=np.float32),
            "lengths": np.asarray(encoded_len, dtype=np.int64),
        },
    )[0]
    # tokens: [steps, heads, batch]; пунктированная голова — нулевая.
    steps = np.asarray(raw)
    tokens = [int(token) for token in steps[:, args.head, 0] if int(token) >= 0]
    return {
        "kind": "rnnt",
        "head": args.head,
        "heads": int(steps.shape[1]),
        "encoder": args.encoder.name,
        "advance": args.advance.name,
        "encoded_frames": int(np.asarray(encoded_len).reshape(-1)[0]),
        "head_shape": [int(size) for size in np.asarray(head).shape],
        "tokens": tokens,
        "text": render(tokens, vocab),
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--kind", choices=("ctc", "rnnt"), default="ctc")
    parser.add_argument("--wav", required=True, type=Path)
    parser.add_argument("--model", type=Path, help="CTC-модель")
    parser.add_argument("--encoder", type=Path, help="RNNT encoder")
    parser.add_argument("--advance", type=Path, help="RNNT advance")
    parser.add_argument("--vocab", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--name", default="liquid_smoke")
    parser.add_argument("--language-slots", type=int, default=0, help="размер one-hot языка (0 — не нужен)")
    parser.add_argument("--language-slot", type=int, default=0, help="0 — автоопределение")
    parser.add_argument("--head", type=int, default=0, help="какую голову RNN-T брать")
    args = parser.parse_args()

    waveform = read_wav(args.wav)
    feats = features(waveform)
    vocab = load_vocab(args.vocab)

    if args.kind == "ctc":
        if args.model is None:
            raise SystemExit("--model обязателен для kind=ctc")
        payload = run_ctc(args, feats, vocab)
    else:
        if args.encoder is None or args.advance is None:
            raise SystemExit("--encoder и --advance обязательны для kind=rnnt")
        payload = run_rnnt(args, feats, vocab)

    args.out.mkdir(parents=True, exist_ok=True)
    feats.tofile(args.out / f"{args.name}_features.f32")
    payload.update(
        {
            "name": args.name,
            "vocab": args.vocab.name,
            "samples": int(waveform.size),
            "frames": int(feats.shape[0]),
            "mel_bins": int(feats.shape[1]),
            "torch": torch.__version__,
            "torchaudio": torchaudio.__version__,
            "onnxruntime": ort.__version__,
        }
    )
    suffix = "rnnt" if args.kind == "rnnt" else "ctc"
    (args.out / f"{args.name}_{suffix}.json").write_text(
        json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(f"кадров признаков: {feats.shape[0]}, токенов: {len(payload['tokens'])}")
    print(f"текст: {payload['text']}")


if __name__ == "__main__":
    main()
