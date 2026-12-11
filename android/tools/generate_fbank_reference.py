#!/usr/bin/env python3
"""Generate reference log-mel features for the Android feature extractor tests.

The reference repeats GigaAM's own frontend: torchaudio MelSpectrogram with
the parameters from ``v3_e2e_rnnt.yaml`` (16 kHz, 64 mel, win 320, hop 160,
n_fft 320, center=False, hann, power 2, htk, no normalisation) followed by
``log(clamp(x, 1e-9, 1e9))`` — exactly what ``gigaam/preprocess.py`` does.

Usage:
    python generate_fbank_reference.py --out <dir> [--wav <file>]...

Writes, per case, ``<name>.in.f32`` (raw float32 mono PCM) and
``<name>.mel.f32`` (raw float32, frames × 64), plus ``manifest.json`` with
shapes, SHA-256 of every file and the versions actually used.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import random
import struct
import wave
from pathlib import Path

SAMPLE_RATE = 16_000
N_MELS = 64
WIN_LENGTH = 320
HOP_LENGTH = 160
N_FFT = 320
CENTER = False


def read_wav(path: Path) -> list[float]:
    with wave.open(str(path), "rb") as handle:
        if handle.getnchannels() != 1 or handle.getsampwidth() != 2:
            raise SystemExit(f"{path}: нужен моно 16-бит")
        if handle.getframerate() != SAMPLE_RATE:
            raise SystemExit(f"{path}: нужна частота {SAMPLE_RATE}, получено {handle.getframerate()}")
        frames = handle.readframes(handle.getnframes())
    return [value / 32768.0 for value in struct.unpack(f"<{len(frames) // 2}h", frames)]


def sine(seconds: float, frequency: float, amplitude: float = 0.5) -> list[float]:
    total = int(seconds * SAMPLE_RATE)
    return [amplitude * math.sin(2 * math.pi * frequency * i / SAMPLE_RATE) for i in range(total)]


def noise(seconds: float, amplitude: float = 0.2, seed: int = 42) -> list[float]:
    rng = random.Random(seed)
    return [amplitude * (rng.random() * 2 - 1) for _ in range(int(seconds * SAMPLE_RATE))]


def mixed(seconds: float) -> list[float]:
    total = int(seconds * SAMPLE_RATE)
    out = []
    for i in range(total):
        envelope = 0.5 * (1 - math.cos(2 * math.pi * i / max(total - 1, 1)))
        out.append(envelope * (0.4 * math.sin(2 * math.pi * 100 * i / SAMPLE_RATE)
                               + 0.2 * math.sin(2 * math.pi * 3000 * i / SAMPLE_RATE)))
    return out


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--wav", action="append", default=[], type=Path)
    args = parser.parse_args()

    import numpy as np
    import torch
    import torchaudio

    args.out.mkdir(parents=True, exist_ok=True)

    cases: dict[str, list[float]] = {
        "sine440": sine(1.0, 440.0),
        "noise": noise(1.5),
        "mixed": mixed(0.7),
        "silence": [0.0] * SAMPLE_RATE,
    }
    for wav_path in args.wav:
        cases[wav_path.stem.replace(".", "_")] = read_wav(wav_path)

    featurizer = torch.nn.Sequential(
        torchaudio.transforms.MelSpectrogram(
            sample_rate=SAMPLE_RATE,
            n_mels=N_MELS,
            win_length=WIN_LENGTH,
            hop_length=HOP_LENGTH,
            n_fft=N_FFT,
            center=CENTER,
        ),
        torch.nn.Identity(),
    ).eval()

    manifest: dict[str, object] = {
        "sample_rate": SAMPLE_RATE,
        "n_mels": N_MELS,
        "win_length": WIN_LENGTH,
        "hop_length": HOP_LENGTH,
        "n_fft": N_FFT,
        "center": CENTER,
        "window": "hann, periodic, power 2",
        "mel_scale": "htk",
        "mel_norm": None,
        "postprocessing": "log(clamp(x, 1e-9, 1e9))",
        "torch": torch.__version__,
        "torchaudio": torchaudio.__version__,
        "numpy": np.__version__,
        "cases": {},
    }

    for name, samples in cases.items():
        audio = torch.tensor(samples, dtype=torch.float32).unsqueeze(0)
        with torch.no_grad():
            mel = featurizer(audio)
        # torchaudio отдаёт (mel, frames); храним (frames, mel) — порядок строк в тесте.
        logmel = (
            torch.log(torch.clamp(mel, min=1e-9, max=1e9))
            .squeeze(0)
            .transpose(0, 1)
            .numpy()
            .astype(np.float32)
        )

        in_path = args.out / f"{name}.in.f32"
        mel_path = args.out / f"{name}.mel.f32"
        np.asarray(samples, dtype=np.float32).tofile(in_path)
        logmel.tofile(mel_path)

        manifest["cases"][name] = {
            "samples": len(samples),
            "frames": int(logmel.shape[0]),
            "mel_bins": int(logmel.shape[1]),
            "in_sha256": hashlib.sha256(in_path.read_bytes()).hexdigest(),
            "mel_sha256": hashlib.sha256(mel_path.read_bytes()).hexdigest(),
            "mel_min": float(logmel.min()),
            "mel_max": float(logmel.max()),
        }
        print(f"{name}: {len(samples)} сэмплов -> {logmel.shape[0]} кадров × {logmel.shape[1]} мел")

    (args.out / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )


if __name__ == "__main__":
    main()
