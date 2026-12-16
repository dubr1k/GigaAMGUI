#!/usr/bin/env python3
"""Generate a GigaAM reference for the Android recognizer tests.

Runs the pinned ONNX exports the same way the desktop pipeline does: log-mel
features from GigaAM's frontend (center=False, 64 mels), then

- ``ctc``: (batch, 64, time) → log_probs → greedy CTC with blank removal;
- ``rnnt``: (batch, 64, time) → encoder → projected → advance → token ids.
- ``v3-rnnt``: split encoder/decoder/joint; use the same ORT version as the Android build.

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
import hashlib
import json
import platform
import wave
from importlib.metadata import version
from pathlib import Path

import numpy as np
import onnxruntime as ort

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
    import torch
    import torchaudio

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

def run_v3_rnnt(args: argparse.Namespace, feats: np.ndarray, vocab: list[str]) -> dict:
    def session(path: Path) -> ort.InferenceSession:
        return ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])

    encoder, decoder, joint = map(session, (args.encoder, args.decoder, args.joint))
    encoded, length = encoder.run(["encoded", "encoded_len"], {
        "audio_signal": np.ascontiguousarray(feats.T[None]),
        "length": np.array([len(feats)], dtype=np.int64),
    })
    blank = len(vocab) - 1
    frames = int(np.asarray(length).item())
    last = blank
    h = c = np.zeros((1, 1, 320), dtype=np.float32)
    tokens = []
    for frame in np.asarray(encoded)[0].T[:frames]:
        for _ in range(3):  # max_tokens_per_step in the export's config.json
            pred, h1, c1 = decoder.run(["dec", "h", "c"], {
                "x": np.array([[last]], dtype=np.int64), "h.1": h, "c.1": c,
            })
            (scores,) = joint.run(["joint"], {"enc": frame[None, :, None], "dec": np.asarray(pred).transpose(0, 2, 1)})
            token = int(np.asarray(scores).argmax())
            if token == blank:
                break
            tokens.append(token)
            last, h, c = token, h1, c1
    return {
        "kind": "rnnt", "encoder": args.encoder.name, "decoder": args.decoder.name, "joint": args.joint.name,
        "blank": blank, "max_tokens_per_step": 3, "encoded_frames": frames,
        "tokens": tokens, "text": render(tokens, vocab),
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--kind", choices=("ctc", "rnnt", "v3-rnnt"), default="ctc")
    parser.add_argument("--wav", required=True, type=Path)
    parser.add_argument("--features", type=Path, help="использовать сохранённый вход модели (float32 LE)")
    parser.add_argument("--model", type=Path, help="CTC-модель")
    parser.add_argument("--encoder", type=Path, help="RNNT encoder")
    parser.add_argument("--advance", type=Path, help="RNNT advance")
    parser.add_argument("--decoder", type=Path, help="v3 RNN-T predictor")
    parser.add_argument("--joint", type=Path, help="v3 RNN-T joint")
    parser.add_argument("--vocab", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--name", default="liquid_smoke")
    parser.add_argument("--language-slots", type=int, default=0, help="размер one-hot языка (0 — не нужен)")
    parser.add_argument("--language-slot", type=int, default=0, help="0 — автоопределение")
    parser.add_argument("--head", type=int, default=0, help="какую голову RNN-T брать")
    args = parser.parse_args()

    waveform = read_wav(args.wav)
    if args.features:
        feats = np.fromfile(args.features, dtype="<f4").reshape(-1, N_MELS)
        if not len(feats) or not np.isfinite(feats).all():
            raise SystemExit("Некорректные входные признаки")
    else:
        feats = features(waveform)
    vocab = load_vocab(args.vocab)

    if args.kind == "ctc":
        if args.model is None:
            raise SystemExit("--model обязателен для kind=ctc")
        payload = run_ctc(args, feats, vocab)
    elif args.kind == "v3-rnnt":
        if not (args.encoder and args.decoder and args.joint):
            raise SystemExit("--encoder, --decoder и --joint обязательны для kind=v3-rnnt")
        payload = run_v3_rnnt(args, feats, vocab)
    else:
        if args.encoder is None or args.advance is None:
            raise SystemExit("--encoder и --advance обязательны для kind=rnnt")
        payload = run_rnnt(args, feats, vocab)

    args.out.mkdir(parents=True, exist_ok=True)
    if args.features:
        # Меняется только платформа исполнения ONNX, вход побитово общий.
        payload.update(
            features=args.features.name, features_sha256=hashlib.sha256(args.features.read_bytes()).hexdigest(),
            system=platform.system(), architecture=platform.machine(),
        )
    else:
        feats.tofile(args.out / f"{args.name}_features.f32")
        payload.update(torch=version("torch"), torchaudio=version("torchaudio"))
    payload.update(
        {
            "name": args.name,
            "vocab": args.vocab.name,
            "samples": int(waveform.size),
            "frames": int(feats.shape[0]),
            "mel_bins": int(feats.shape[1]),
            "onnxruntime": ort.__version__,
        }
    )
    suffix = {"ctc": "ctc", "rnnt": "rnnt", "v3-rnnt": "v3_rnnt"}[args.kind]
    (args.out / f"{args.name}_{suffix}.json").write_text(
        json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(f"кадров признаков: {feats.shape[0]}, токенов: {len(payload['tokens'])}")
    print(f"текст: {payload['text']}")


if __name__ == "__main__":
    main()
