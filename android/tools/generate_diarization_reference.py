#!/usr/bin/env python3
"""Собрать эталон диаризации для тестов Android.

Повторяет путь настольной версии, но независимо от её классов:
1) сегментация pyannote powerset в окнах 10 с с перекрытием 5 с;
2) эмбеддинги WeSpeaker по вырезанной активной речи (kaldi-fbank 80,
   вычитание среднего по кадрам, L2-нормировка);
3) агломеративная кластеризация с cannot-link по окну.

Сохраняет вероятности сегментации, эмбеддинги, маски валидности, метки
кластеров и итоговые отрезки — чтобы Kotlin-тест сравнивал числа, а не
только «получилось два спикера».

Usage:
    python generate_diarization_reference.py --wav <file.wav> \
        --segmentation <segmentation.onnx> --embedding <embedding.onnx> \
        --out core/diarization/src/test/resources/diarization [--name liquid_smoke]
"""

from __future__ import annotations

import argparse
import json
import wave
from pathlib import Path

import numpy as np
import onnxruntime as ort

SAMPLE_RATE = 16_000
WINDOW_SECONDS = 10.0
OVERLAP_SECONDS = 5.0
FRAME_STRIDE = 270
THRESHOLD = 0.5
MIN_SPEECH_SECONDS = 0.5
CLUSTER_THRESHOLD = 0.6
LOCAL_SPEAKERS = 3

N_FFT = 512
WIN_LENGTH = 400
HOP_LENGTH = 160
MEL_BINS = 80
PREEMPHASIS = 0.97


def read_wav(path: Path) -> np.ndarray:
    with wave.open(str(path), "rb") as handle:
        if handle.getnchannels() != 1 or handle.getsampwidth() != 2:
            raise SystemExit(f"{path}: нужен моно PCM16")
        frames = handle.readframes(handle.getnframes())
    return np.frombuffer(frames, dtype="<i2").astype(np.float32) / 32768.0


def load_mel_bank() -> np.ndarray:
    """Мел-матрица wespeaker из пакета onnx-asr — та же, что в ресурсах модуля."""
    import importlib.resources as resources  # noqa: PLC0415

    path = resources.files("onnx_asr.preprocessors").joinpath("data").joinpath("fbanks.npz")
    with resources.as_file(path) as file, np.load(file) as data:
        return data["wespeaker"].astype(np.float32)


def kaldi_features(samples: np.ndarray, mel_bank: np.ndarray) -> np.ndarray:
    frames = 1 + (samples.size - WIN_LENGTH) // HOP_LENGTH
    window = np.hamming(WIN_LENGTH).astype(np.float32)
    out = np.empty((frames, MEL_BINS), dtype=np.float32)
    for index in range(frames):
        chunk = samples[index * HOP_LENGTH : index * HOP_LENGTH + WIN_LENGTH].copy()
        chunk -= chunk.mean()
        emphasised = np.empty_like(chunk)
        emphasised[0] = chunk[0]
        emphasised[1:] = chunk[1:] - PREEMPHASIS * chunk[:-1]
        spectrum = np.abs(np.fft.rfft(emphasised * window, N_FFT)).astype(np.float32) ** 2
        mel = spectrum @ mel_bank
        out[index] = np.log(np.maximum(mel, np.finfo(np.float32).eps))
    return out


def segment(samples: np.ndarray, session: ort.InferenceSession) -> tuple[np.ndarray, np.ndarray, float]:
    window_size = int(WINDOW_SECONDS * SAMPLE_RATE)
    step = int((WINDOW_SECONDS - OVERLAP_SECONDS) * SAMPLE_RATE)
    stop = max(1, samples.size - int(OVERLAP_SECONDS * SAMPLE_RATE))
    starts = list(range(0, stop, step)) or [0]

    windows = []
    for start in starts:
        audio = samples[start : start + window_size]
        if audio.size < window_size:
            audio = np.pad(audio, (0, window_size - audio.size))
        logits = session.run(["logits"], {"input_values": audio[None, None, :].astype(np.float32)})[0][0]
        probabilities = np.exp(logits)
        speakers = np.empty((probabilities.shape[0], LOCAL_SPEAKERS), dtype=np.float32)
        speakers[:, 0] = probabilities[:, 1] + probabilities[:, 4] + probabilities[:, 5]
        speakers[:, 1] = probabilities[:, 2] + probabilities[:, 4] + probabilities[:, 6]
        speakers[:, 2] = probabilities[:, 3] + probabilities[:, 5] + probabilities[:, 6]
        windows.append(speakers)

    frame_step = FRAME_STRIDE / SAMPLE_RATE
    return np.stack(windows), np.asarray(starts, dtype=np.float64) / SAMPLE_RATE, frame_step


def embeddings_for(
    samples: np.ndarray,
    probabilities: np.ndarray,
    starts: np.ndarray,
    frame_step: float,
    session: ort.InferenceSession,
    mel_bank: np.ndarray,
) -> tuple[np.ndarray, np.ndarray, dict]:
    windows = probabilities.shape[0]
    rows = windows * LOCAL_SPEAKERS
    valid = np.zeros(rows, dtype=np.bool_)
    vectors = np.zeros((rows, 256), dtype=np.float32)
    frame_samples = max(1, int(round(frame_step * SAMPLE_RATE)))
    min_samples = int(round(MIN_SPEECH_SECONDS * SAMPLE_RATE))
    captured: dict = {}

    for row in range(rows):
        window, speaker = divmod(row, LOCAL_SPEAKERS)
        mask = probabilities[window, :, speaker] >= THRESHOLD
        if mask.sum() * frame_step < MIN_SPEECH_SECONDS:
            continue
        start = int(round(starts[window] * SAMPLE_RATE))
        expanded = np.repeat(mask, frame_samples)
        end = min(samples.size, start + expanded.size)
        if end <= start:
            continue
        chunk = samples[start:end][expanded[: end - start]]
        if chunk.size < min_samples:
            continue

        features = kaldi_features(np.ascontiguousarray(chunk), mel_bank)
        if "chunk" not in captured:
            captured["chunk"] = chunk.copy()
            captured["features"] = features.copy()
        features -= features.mean(axis=0, keepdims=True)
        raw = session.run(["embs"], {"feats": features[None, :, :]})[0][0]
        norm = np.linalg.norm(raw)
        vectors[row] = raw / max(norm, np.finfo(np.float32).eps)
        valid[row] = True

    return vectors, valid, captured


def cluster(vectors: np.ndarray, valid: np.ndarray) -> np.ndarray:
    labels = np.full(valid.size, -1, dtype=np.int64)
    rows = np.flatnonzero(valid)
    if rows.size == 0:
        return labels

    count = rows.size
    sums = vectors[rows].copy()
    centroids = sums / np.maximum(np.linalg.norm(sums, axis=1, keepdims=True), np.finfo(np.float32).eps)
    windows = np.repeat(np.arange(count), 1)
    window_of_row = rows // LOCAL_SPEAKERS

    distances = (1.0 - centroids @ centroids.T).astype(np.float32)
    distances[window_of_row[:, None] == window_of_row[None, :]] = np.inf

    masks = [1 << int(window_of_row[row]) for row in range(count)]
    members = [[row] for row in range(count)]
    active = np.ones(count, dtype=np.bool_)
    nearest = np.argmin(distances, axis=1)
    nearest_distance = distances[np.arange(count), nearest]
    remaining = count

    while remaining > 1:
        candidates = np.where(active, nearest_distance, np.inf)
        left = int(np.argmin(candidates))
        best = float(candidates[left])
        if not np.isfinite(best):
            break
        if best > CLUSTER_THRESHOLD:
            break
        right = int(nearest[left])

        sums[left] += sums[right]
        centroids[left] = sums[left] / max(float(np.linalg.norm(sums[left])), np.finfo(np.float32).eps)
        masks[left] |= masks[right]
        members[left].extend(members[right])
        active[right] = False
        remaining -= 1

        distances[right, :] = np.inf
        distances[:, right] = np.inf
        row = (1.0 - centroids @ centroids[left]).astype(np.float32)
        blocked = np.array([(masks[left] & mask) != 0 for mask in masks], dtype=np.bool_)
        row[blocked | ~active] = np.inf
        row[left] = np.inf
        distances[left, :] = row
        distances[:, left] = row

        stale = np.flatnonzero(active & ((nearest == left) | (nearest == right)))
        for index in (*stale.tolist(), left):
            nearest[index] = int(np.argmin(distances[index]))
            nearest_distance[index] = distances[index, nearest[index]]

    clusters = [members[index] for index in np.flatnonzero(active)]
    clusters.sort(key=min)
    for label, member_rows in enumerate(clusters):
        labels[rows[member_rows]] = label
    return labels


def turns_from(
    probabilities: np.ndarray,
    starts: np.ndarray,
    frame_step: float,
    labels: np.ndarray,
    duration: float,
) -> list[dict]:
    turns: list[dict] = []
    for window in range(probabilities.shape[0]):
        for speaker in range(LOCAL_SPEAKERS):
            label = int(labels[window * LOCAL_SPEAKERS + speaker])
            if label < 0:
                continue
            mask = probabilities[window, :, speaker] >= THRESHOLD
            index = 0
            while index < mask.size:
                if not mask[index]:
                    index += 1
                    continue
                start_index = index
                while index < mask.size and mask[index]:
                    index += 1
                start = starts[window] + start_index * frame_step
                end = starts[window] + index * frame_step
                if end - start >= 0.25:
                    turns.append({"start": min(start, duration), "end": end, "speaker": label})
    turns.sort(key=lambda turn: (turn["start"], turn["speaker"]))
    return turns


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--wav", required=True, type=Path)
    parser.add_argument("--segmentation", required=True, type=Path)
    parser.add_argument("--embedding", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--name", default="liquid_smoke")
    args = parser.parse_args()

    samples = read_wav(args.wav)
    mel_bank = load_mel_bank()
    segmentation_session = ort.InferenceSession(str(args.segmentation), providers=["CPUExecutionProvider"])
    embedding_session = ort.InferenceSession(str(args.embedding), providers=["CPUExecutionProvider"])

    probabilities, starts, frame_step = segment(samples, segmentation_session)
    vectors, valid, captured = embeddings_for(
        samples, probabilities, starts, frame_step, embedding_session, mel_bank
    )
    first_chunk = captured.get("chunk")
    first_features = captured.get("features")
    labels = cluster(vectors, valid)
    turns = turns_from(probabilities, starts, frame_step, labels, samples.size / SAMPLE_RATE)

    args.out.mkdir(parents=True, exist_ok=True)
    probabilities.astype(np.float32).tofile(args.out / f"{args.name}_segmentation.f32")
    vectors.tofile(args.out / f"{args.name}_embeddings.f32")
    np.packbits(valid).tofile(args.out / f"{args.name}_valid.bin")
    if first_chunk is not None:
        first_chunk.astype(np.float32).tofile(args.out / f"{args.name}_chunk.f32")
        first_features.astype(np.float32).tofile(args.out / f"{args.name}_features.f32")

    payload = {
        "name": args.name,
        "samples": int(samples.size),
        "windows": int(probabilities.shape[0]),
        "frames": int(probabilities.shape[1]),
        "local_speakers": LOCAL_SPEAKERS,
        "frame_step": frame_step,
        "window_starts": [float(value) for value in starts],
        "embedding_dim": int(vectors.shape[1]),
        "valid_rows": [int(index) for index in np.flatnonzero(valid)],
        "labels": [int(value) for value in labels],
        "cluster_threshold": CLUSTER_THRESHOLD,
        "chunk_samples": int(first_chunk.size) if first_chunk is not None else 0,
        "feature_frames": int(first_features.shape[0]) if first_features is not None else 0,
        "feature_bins": MEL_BINS,
        "turns": turns,
        "speakers": int(max(labels.max() + 1, 0)) if labels.size else 0,
    }
    (args.out / f"{args.name}_diarization.json").write_text(
        json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(f"окон: {probabilities.shape[0]}, кадров: {probabilities.shape[1]}")
    print(f"валидных строк: {int(valid.sum())}, спикеров: {payload['speakers']}, отрезков: {len(turns)}")
    for turn in turns[:8]:
        print(f"  {turn['start']:.2f}–{turn['end']:.2f} спикер {turn['speaker']}")


if __name__ == "__main__":
    main()
