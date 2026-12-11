#!/usr/bin/env python3
"""Generate VAD reference data for the Android port.

Repeats exactly what the desktop pipeline does: onnx-asr's Silero VAD
(hop 512, context 64, threshold 0.5, neg_threshold 0.35, min_speech 250 ms,
min_silence 100 ms, speech_pad 30 ms, max_speech 20 s), then the project's
``merge_speech_regions`` on top of it.

The Android test compares, in order: frame probabilities, VAD segments in
seconds, and final merged regions. The model file itself is not stored in the
repository; the script prints where to put it for the Kotlin test.

Usage:
    python generate_vad_reference.py --wav <file.wav> --model <silero.onnx> --out <dir>
"""

from __future__ import annotations

import argparse
import json
import struct
import sys
import wave
from pathlib import Path

import numpy as np
import onnxruntime as ort

REPO_ROOT = Path(__file__).resolve().parents[2]

HOP_SIZE = 512
CONTEXT_SIZE = 64
SAMPLE_RATE = 16_000
THRESHOLD = 0.5
NEG_THRESHOLD = 0.35


def read_wav(path: Path) -> np.ndarray:
    with wave.open(str(path), "rb") as handle:
        if handle.getnchannels() != 1 or handle.getsampwidth() != 2:
            raise SystemExit(f"{path}: нужен моно PCM16")
        if handle.getframerate() != SAMPLE_RATE:
            raise SystemExit(f"{path}: нужна частота {SAMPLE_RATE}")
        frames = handle.readframes(handle.getnframes())
    return np.frombuffer(frames, dtype="<i2").astype(np.float32) / 32768.0


def frame_probabilities(waveform: np.ndarray, session: ort.InferenceSession) -> np.ndarray:
    """Silero framing from onnx-asr: 64 context samples + 512 hop samples."""
    state = np.zeros((2, 1, 128), dtype=np.float32)
    frames = np.lib.stride_tricks.sliding_window_view(waveform, CONTEXT_SIZE + HOP_SIZE)[
        HOP_SIZE - CONTEXT_SIZE :: HOP_SIZE
    ]

    def run(frame: np.ndarray) -> float:
        nonlocal state
        output, state = session.run(
            ["output", "stateN"],
            {"input": frame[None, :].astype(np.float32).copy(), "state": state, "sr": np.array(SAMPLE_RATE, dtype=np.int64)},
        )
        return float(output[0, 0])

    probabilities = [run(np.pad(waveform[:HOP_SIZE], (CONTEXT_SIZE, 0)))]
    for frame in frames:
        probabilities.append(run(frame.astype(np.float32)))
    tail = waveform.size % HOP_SIZE
    if tail:
        chunk = waveform[-tail - CONTEXT_SIZE :]
        probabilities.append(run(np.pad(chunk, (0, HOP_SIZE - tail))))
    return np.asarray(probabilities, dtype=np.float32)


def find_segments(probabilities: np.ndarray) -> list[tuple[int, int]]:
    state = 0
    start = 0
    segments: list[tuple[int, int]] = []
    for index, probability in enumerate(list(probabilities) + [0.0]):
        if state == 0 and probability >= THRESHOLD:
            state = 1
            start = index * HOP_SIZE
        elif state == 1 and probability < NEG_THRESHOLD:
            state = 0
            segments.append((start, index * HOP_SIZE))
    return segments


def merge_segments(
    segments: list[tuple[int, int]],
    waveform_len: int,
    *,
    min_speech_duration_ms: float = 250,
    max_speech_duration_s: float = 20,
    min_silence_duration_ms: float = 100,
    speech_pad_ms: float = 30,
) -> list[tuple[int, int]]:
    speech_pad = int(speech_pad_ms * SAMPLE_RATE // 1000)
    min_speech_duration = int(min_speech_duration_ms * SAMPLE_RATE // 1000) - 2 * speech_pad
    max_speech_duration = int(max_speech_duration_s * SAMPLE_RATE) - 2 * speech_pad
    min_silence_duration = int(min_silence_duration_ms * SAMPLE_RATE // 1000) + 2 * speech_pad

    infinity = 10**15
    current_start, current_end = -infinity, -infinity
    result: list[tuple[int, int]] = []
    for start, end in list(segments) + [(waveform_len, waveform_len), (infinity, infinity)]:
        if start - current_end < min_silence_duration and end - current_start < max_speech_duration:
            current_end = end
        else:
            if (
                current_start < waveform_len
                and current_end > current_start
                and current_end - current_start > min_speech_duration
            ):
                result.append(
                    (max(current_start - speech_pad, 0), min(current_end + speech_pad, waveform_len))
                )
            while end - start > max_speech_duration:
                result.append((max(start - speech_pad, 0), start + max_speech_duration + speech_pad))
                start += max_speech_duration
            current_start, current_end = start, end
    return result


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--wav", required=True, type=Path)
    parser.add_argument("--model", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--name", default="single", help="имя набора в выходных файлах")
    parser.add_argument(
        "--copies",
        type=int,
        default=1,
        help="сколько раз повторить запись через паузу (проверка нескольких сегментов)",
    )
    parser.add_argument("--silence-seconds", type=float, default=0.8)
    args = parser.parse_args()

    waveform = read_wav(args.wav)
    if args.copies > 1:
        pause = np.zeros(int(args.silence_seconds * SAMPLE_RATE), dtype=np.float32)
        waveform = np.concatenate(
            [np.concatenate([waveform, pause]) for _ in range(args.copies - 1)] + [waveform]
        )
    session = ort.InferenceSession(str(args.model), providers=["CPUExecutionProvider"])
    probabilities = frame_probabilities(waveform, session)
    segments = find_segments(probabilities)
    merged = merge_segments(segments, waveform.size)

    sys.path.insert(0, str(REPO_ROOT))
    from src.core.asr.vad import merge_speech_regions  # noqa: PLC0415

    duration = waveform.size / SAMPLE_RATE
    regions = merge_speech_regions(
        [(start / SAMPLE_RATE, end / SAMPLE_RATE) for start, end in merged],
        audio_duration=duration,
    )

    args.out.mkdir(parents=True, exist_ok=True)
    payload = {
        "name": args.name,
        "sample_rate": SAMPLE_RATE,
        "hop_size": HOP_SIZE,
        "context_size": CONTEXT_SIZE,
        "threshold": THRESHOLD,
        "neg_threshold": NEG_THRESHOLD,
        "wav": {
            "source": args.wav.name,
            "samples": int(waveform.size),
            "duration": duration,
        },
        "probabilities": [round(float(value), 6) for value in probabilities],
        "segments": [[start, end] for start, end in segments],
        "merged": [[start, end] for start, end in merged],
        "regions": [[round(start, 6), round(end, 6)] for start, end in regions],
    }
    (args.out / f"{args.name}_reference.json").write_text(
        json.dumps(payload, indent=2) + "\n", encoding="utf-8"
    )
    waveform.astype(np.float32).tofile(args.out / f"{args.name}_input.f32")
    print(f"кадров: {probabilities.size}, сегментов: {len(segments)}, после слияния: {len(merged)}, регионов: {len(regions)}")


if __name__ == "__main__":
    main()
