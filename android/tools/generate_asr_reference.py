#!/usr/bin/env python3
"""Generate a GigaAM CTC reference for the Android recognizer test.

Runs the pinned INT8 ONNX export the same way the desktop pipeline does:
log-mel features from GigaAM's frontend, transposed to (batch, 64, time),
greedy CTC decoding with repeat collapsing and blank removal.

Saves the model input features and the decoded reference (token ids and text)
so the Kotlin test can compare both, in that order — first shapes and token
count, then values.

Usage:
    python generate_asr_reference.py --wav <file.wav> --model <ctc.onnx> \
        --vocab <vocab.txt> --out <dir> [--name liquid_smoke]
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
BLANK = 256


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
        assert int(index) == len(vocab) - 1
    return vocab


def decode(log_probs: np.ndarray, vocab: list[str]) -> tuple[list[int], str]:
    ids = log_probs.argmax(axis=-1).astype(np.int64)
    collapsed: list[int] = []
    previous = -1
    for token in ids:
        if token != previous:
            collapsed.append(int(token))
        previous = int(token)
    tokens = [token for token in collapsed if token != BLANK]
    pieces = [vocab[token] for token in tokens]
    text = "".join(pieces).replace("▁", " ").strip()
    return tokens, text


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--wav", required=True, type=Path)
    parser.add_argument("--model", required=True, type=Path)
    parser.add_argument("--vocab", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--name", default="liquid_smoke")
    args = parser.parse_args()

    waveform = read_wav(args.wav)
    feats = features(waveform)
    vocab = load_vocab(args.vocab)

    session = ort.InferenceSession(str(args.model), providers=["CPUExecutionProvider"])
    log_probs = session.run(
        ["log_probs"],
        {
            "features": feats.T[None, :, :].astype(np.float32),
            "feature_lengths": np.array([feats.shape[0]], dtype=np.int64),
        },
    )[0][0]

    tokens, text = decode(log_probs, vocab)

    # Контрольный прогон библиотекой, на которой работает десктоп.
    text_onnx_asr = ""
    try:
        import onnx_asr  # noqa: PLC0415

        library = onnx_asr.load_model(
            "gigaam-v3-e2e-ctc", path=str(args.model.parent), quantization="int8"
        )
        text_onnx_asr = library.recognize(str(args.wav))
    except Exception as error:  # noqa: BLE001
        print(f"onnx-asr недоступен для сверки: {error}")

    args.out.mkdir(parents=True, exist_ok=True)
    feats.tofile(args.out / f"{args.name}_features.f32")
    payload = {
        "name": args.name,
        "model": args.model.name,
        "samples": int(waveform.size),
        "frames": int(feats.shape[0]),
        "mel_bins": int(feats.shape[1]),
        "log_prob_frames": int(log_probs.shape[0]),
        "blank": BLANK,
        "tokens": tokens,
        "text": text,
        "text_onnx_asr": text_onnx_asr,
        "torch": torch.__version__,
        "torchaudio": torchaudio.__version__,
        "onnxruntime": ort.__version__,
    }
    (args.out / f"{args.name}_ctc.json").write_text(
        json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(f"кадров признаков: {feats.shape[0]}, токенов: {len(tokens)}")
    print(f"текст: {text}")
    if text_onnx_asr:
        print(f"onnx-asr: {text_onnx_asr}")


if __name__ == "__main__":
    main()
