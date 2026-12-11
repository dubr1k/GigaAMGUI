#!/usr/bin/env python3
"""Generate WAV fixtures and reference data for the Android media decoder tests.

Cases cover what the pipeline actually meets: mono 16 kHz PCM16 (the target
format), stereo 44.1 kHz PCM16 (phone recordings), float32 48 kHz (audio
editors), 24-bit PCM, a truncated header and an unsupported codec (A-law).

Reference resampling uses ``torchaudio.functional.resample`` with the same
mono mixdown the decoder performs. Bit-exact equality is not expected — the
test measures signal-to-noise ratio.

Usage:
    python generate_media_reference.py --out <dir>
"""

from __future__ import annotations

import argparse
import math
import struct
import wave
from pathlib import Path

import numpy as np
import torch
import torchaudio


def sine(seconds: float, frequency: float, rate: int, amplitude: float = 0.4) -> np.ndarray:
    count = int(seconds * rate)
    t = np.arange(count) / rate
    return (amplitude * np.sin(2 * math.pi * frequency * t)).astype(np.float32)


def write_pcm16(path: Path, data: np.ndarray, rate: int, channels: int = 1) -> np.ndarray:
    """Write PCM16 and return the exact integers, so references match the decoder."""
    ints = (np.clip(data, -1, 1) * 32767).astype("<i2")
    with wave.open(str(path), "wb") as handle:
        handle.setnchannels(channels)
        handle.setsampwidth(2)
        handle.setframerate(rate)
        handle.writeframes(ints.tobytes())
    return ints


def write_wav_raw(path: Path, pcm_bytes: bytes, rate: int, channels: int, bits: int, fmt: int) -> None:
    """WAV with an explicit format code, for float32 and 24-bit fixtures."""
    block_align = channels * bits // 8
    byte_rate = rate * block_align
    header = b"RIFF" + struct.pack(
        "<I", 36 + len(pcm_bytes)
    ) + b"WAVEfmt " + struct.pack(
        "<IHHIIHH", 16, fmt, channels, rate, byte_rate, block_align, bits
    ) + b"data" + struct.pack("<I", len(pcm_bytes))
    path.write_bytes(header + pcm_bytes)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    out = args.out
    out.mkdir(parents=True, exist_ok=True)

    manifest: dict[str, object] = {
        "torch": torch.__version__,
        "torchaudio": torchaudio.__version__,
        "numpy": np.__version__,
        "cases": {},
    }

    # 1. Целевой формат: моно 16 кГц PCM16.
    mono16 = sine(1.2, 440.0, 16000) + 0.05 * np.random.default_rng(1).standard_normal(19200).astype(np.float32)
    ints16 = write_pcm16(out / "mono16k_pcm16.wav", mono16, 16000)
    (ints16.astype(np.float32) / 32768.0).tofile(out / "mono16k_pcm16.f32")

    # 2. Стерео 44,1 кГц: разные тона в каналах, как в диктофоне телефона.
    rate_stereo = 44100
    left = sine(1.0, 300.0, rate_stereo, 0.5)
    right = sine(1.0, 900.0, rate_stereo, 0.25)
    stereo = np.stack([left, right], axis=1)
    stereo_ints = write_pcm16(out / "stereo44k_pcm16.wav", stereo, rate_stereo, channels=2)
    mono_from_stereo = (stereo_ints.astype(np.float32) / 32768.0).mean(axis=1)
    mono_from_stereo.tofile(out / "stereo44k_mono.f32")
    torch_mono = torch.from_numpy(mono_from_stereo)
    resampled = torchaudio.functional.resample(torch_mono, rate_stereo, 16000).numpy().astype(np.float32)
    resampled.tofile(out / "stereo44k_resampled16k.f32")

    # 3. Float32 48 кГц: типичный экспорт из редактора.
    rate_float = 48000
    mono48 = sine(0.8, 1000.0, rate_float, 0.3).astype(np.float32)
    write_wav_raw(out / "mono48k_float32.wav", mono48.astype("<f4").tobytes(), rate_float, 1, 32, 3)
    mono48.tofile(out / "mono48k_float32.f32")

    # 4. 24-битный PCM 16 кГц.
    mono24 = sine(0.5, 220.0, 16000, 0.6).astype(np.float32)
    ints = np.clip(mono24 * 8388607, -8388608, 8388607).astype("<i4")
    pcm24 = b"".join(int(value).to_bytes(3, "little", signed=True) for value in ints)
    write_wav_raw(out / "mono16k_pcm24.wav", pcm24, 16000, 1, 24, 1)
    (np.clip(ints / 8388608.0, -1, 1)).astype(np.float32).tofile(out / "mono16k_pcm24.f32")

    # 5. Обрезанный заголовок — декодер обязан выдать понятную ошибку.
    (out / "truncated.wav").write_bytes((out / "mono16k_pcm16.wav").read_bytes()[:20])

    # 6. Неподдерживаемый кодек: A-law (формат 6).
    alaw = (np.zeros(1600, dtype=np.int16)).tobytes()
    write_wav_raw(out / "alaw.wav", alaw, 8000, 1, 8, 6)

    for reference in sorted(out.glob("*.f32")):
        name = reference.stem
        data = np.fromfile(reference, dtype="<f4")
        manifest["cases"][name] = {"samples": int(data.size)}  # type: ignore[index]

    (out / "manifest.json").write_text(
        __import__("json").dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    for name, info in manifest["cases"].items():  # type: ignore[union-attr]
        print(f"{name}: {info['samples']} сэмплов")


if __name__ == "__main__":
    main()
