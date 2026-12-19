"""Bounded, source-native session recording."""

from __future__ import annotations

from collections.abc import Callable
from pathlib import Path
from typing import Any

import numpy as np
import soundfile as sf

from .types import CaptureSource, PcmChunk

FLAC_MAX_CHANNELS = 8
"""libsndfile's ceiling for FLAC.

Above it the writer fails with a bare "Format not recognised" that names the
format rather than the channel count, so a backend reporting an implausible
channel count (PulseAudio aggregates advertise 32 — issue #48) costs the whole
recording and misdirects the diagnosis. Extra channels are dropped instead.
"""


class RecorderCloseError(OSError):
    """Some tracks could not be finalized; ``recordings`` still names every file.

    One writer failing to flush used to end the close loop, leaving every later
    FLAC unfinalized and the session without its recordings list.
    """

    def __init__(self, failures: list[str], recordings: dict[CaptureSource, Path]) -> None:
        super().__init__("; ".join(failures))
        self.recordings = recordings


class SessionRecorder:
    def __init__(
        self,
        session_dir: Path,
        record_sources: bool | set[CaptureSource] = True,
        record_mix: bool = True,
        writer_factory: Callable[..., Any] = sf.SoundFile,
        *,
        max_block_frames: int = 48_000,
        segment_max_bytes: int = 256 * 1024 * 1024,
        segment_max_duration_seconds: int = 30 * 60,
    ) -> None:
        if max_block_frames <= 0:
            raise ValueError("max_block_frames must be positive")
        if segment_max_bytes <= 0 or segment_max_duration_seconds <= 0:
            raise ValueError("segment limits must be positive")
        self._session_dir = Path(session_dir)
        self._record_sources = record_sources
        self._record_mix = record_mix
        self._writer_factory = writer_factory
        self._max_block_frames = max_block_frames
        self._segment_max_bytes = segment_max_bytes
        self._segment_max_duration_seconds = segment_max_duration_seconds
        self._writers: dict[CaptureSource | str, Any] = {}
        self._paths: dict[CaptureSource | str, list[Path]] = {}
        self._segment_frames: dict[CaptureSource | str, int] = {}
        self._total_frames: dict[CaptureSource | str, int] = {}
        self._total_bytes: dict[CaptureSource | str, int] = {}
        self._formats: dict[CaptureSource | str, tuple[int, int]] = {}
        self._segments: dict[CaptureSource | str, list[dict[str, int | str]]] = {}
        self._segment_spans: dict[CaptureSource | str, list[list[dict[str, int]]]] = {}

    def write(self, chunk: PcmChunk) -> None:
        if self._record_sources is True or (
            isinstance(self._record_sources, set) and chunk.source in self._record_sources
        ):
            self._write(chunk.source, chunk)

    def write_mix(self, chunk: PcmChunk) -> None:
        if self._record_mix:
            self._write("mix", chunk)

    def close(self) -> dict[CaptureSource, Path]:
        failures: list[str] = []
        # Каждый writer закрывается сам по себе: FLAC без закрытия остаётся
        # без заголовка, и одна ошибка не должна стоить остальных дорожек.
        for track, writer in list(self._writers.items()):
            try:
                writer.close()
            except Exception as exc:
                name = track.value if isinstance(track, CaptureSource) else track
                failures.append(f"{name}: {type(exc).__name__}: {exc}")
        self._writers.clear()
        recordings = {
            source: paths[0]
            for source, paths in self._paths.items()
            if isinstance(source, CaptureSource) and paths
        }
        if failures:
            raise RecorderCloseError(failures, recordings)
        return recordings

    def recording_files(self) -> dict[str, list[Path]]:
        """Every segment of every track ("mic", "system", "mix"), in order.

        A track rolls over to `<name>-002.flac` after `segment_max_bytes` —
        about 15.5 min of 48 kHz stereo — so the first file alone is not the
        recording.
        """
        return {
            track.value if isinstance(track, CaptureSource) else track: list(paths)
            for track, paths in self._paths.items()
            if paths
        }

    def artifacts(self) -> dict[str, dict[str, Any]]:
        return {
            source.value if isinstance(source, CaptureSource) else source: {
                "paths": [str(path) for path in paths],
                "codec": "FLAC PCM_24",
                "rate": self._formats[source][0],
                "channels": self._formats[source][1],
                "frames": self._total_frames[source],
                "bytes": self._total_bytes[source],
                "segments": self._segments[source],
            }
            for source, paths in self._paths.items()
        }

    def playback_manifest(self) -> dict[str, dict[str, Any]]:
        """Подробная карта частей и session-sample диапазонов для плеера Live."""
        manifest: dict[str, dict[str, Any]] = {}
        for source, paths in self._paths.items():
            key = source.value if isinstance(source, CaptureSource) else source
            rate, channels = self._formats[source]
            segs = self._segments[source]
            spans_per_seg = self._segment_spans.get(source, [])
            detailed = []
            for idx, seg in enumerate(segs):
                spans = spans_per_seg[idx] if idx < len(spans_per_seg) else []
                start_ms = int(round(spans[0]["session_start_sample"] * 1000.0 / rate)) if spans else 0
                end_ms = int(round(spans[-1]["session_end_sample"] * 1000.0 / rate)) if spans else 0
                detailed.append({
                    "path": seg["path"],
                    "frames": seg["frames"],
                    "bytes": seg["bytes"],
                    "start_ms": start_ms,
                    "end_ms": end_ms,
                    "spans": list(spans),
                })
            manifest[key] = {
                "paths": [str(p) for p in paths],
                "rate": rate,
                "channels": channels,
                "frames": self._total_frames[source],
                "segments": detailed,
            }
        return manifest

    def _write(self, track: CaptureSource | str, chunk: PcmChunk) -> None:
        if len(chunk.frames) > self._max_block_frames:
            raise ValueError("recording block exceeds frame limit")
        chunk = self._clamp_channels(chunk)
        format_info = self._formats.get(track)
        if format_info is not None and format_info != (chunk.sample_rate, chunk.channels):
            raise ValueError("recording track format changed")
        self._formats.setdefault(track, (chunk.sample_rate, chunk.channels))
        frame_bytes = chunk.channels * 3
        remaining = len(chunk.frames)
        start = 0
        while remaining:
            writer = self._writers.get(track)
            if writer is None or self._segment_frames[track] >= self._segment_limit_frames(chunk):
                if writer is not None:
                    writer.close()
                self._open_segment(track, chunk)
                writer = self._writers[track]
            writable = min(remaining, self._segment_limit_frames(chunk) - self._segment_frames[track])
            file_start_frame = self._segment_frames[track]
            session_start_sample = chunk.sample_offset + start
            session_end_sample = session_start_sample + writable
            writer.write(chunk.frames[start:start + writable])
            self._segment_frames[track] += writable
            self._total_frames[track] += writable
            self._total_bytes[track] += writable * frame_bytes
            seg_info = self._segments[track][-1]
            seg_info["frames"] += writable
            seg_info["bytes"] += writable * frame_bytes
            spans = self._segment_spans[track][-1]
            if (
                spans
                and spans[-1]["session_end_sample"] == session_start_sample
                and spans[-1]["file_start_frame"] + spans[-1]["frames"] == file_start_frame
            ):
                spans[-1]["session_end_sample"] = session_end_sample
                spans[-1]["frames"] += writable
            else:
                spans.append({
                    "session_start_sample": session_start_sample,
                    "session_end_sample": session_end_sample,
                    "file_start_frame": file_start_frame,
                    "frames": writable,
                })
            start += writable
            remaining -= writable

    @staticmethod
    def _clamp_channels(chunk: PcmChunk) -> PcmChunk:
        if chunk.channels <= FLAC_MAX_CHANNELS:
            return chunk
        return PcmChunk(
            chunk.source,
            chunk.sample_rate,
            FLAC_MAX_CHANNELS,
            chunk.sample_offset,
            np.ascontiguousarray(chunk.frames[:, :FLAC_MAX_CHANNELS]),
            chunk.timestamp_ns,
        )

    def _open_segment(self, track: CaptureSource | str, chunk: PcmChunk) -> None:
        self._session_dir.mkdir(parents=True, exist_ok=True)
        paths = self._paths.setdefault(track, [])
        name = track.value if isinstance(track, CaptureSource) else track
        suffix = "" if not paths else f"-{len(paths) + 1:03d}"
        path = self._session_dir / f"{name}{suffix}.flac"
        self._writers[track] = self._writer_factory(
            path,
            mode="w",
            samplerate=chunk.sample_rate,
            channels=chunk.channels,
            format="FLAC",
            subtype="PCM_24",
        )
        paths.append(path)
        self._segments.setdefault(track, []).append({"path": str(path), "frames": 0, "bytes": 0})
        self._segment_spans.setdefault(track, []).append([])
        self._segment_frames[track] = 0
        self._total_frames.setdefault(track, 0)
        self._total_bytes.setdefault(track, 0)

    def _segment_limit_frames(self, chunk: PcmChunk) -> int:
        bytes_limit = self._segment_max_bytes // (chunk.channels * 3)
        duration_limit = chunk.sample_rate * self._segment_max_duration_seconds
        return max(1, min(bytes_limit, duration_limit))


def resolve_recording_position(
    track_manifest: dict[str, Any] | None,
    position_ms: int,
) -> tuple[str, int] | None:
    """Сопоставить позицию сессии (мс) с файлом части и позицией внутри неё (мс).

    Учитывает фактические границы частей (включая разделение по размеру и по
    длительности), нативную частоту дорожки и разрывы захвата (capture gaps).
    Если позиция попадает в незаписанный разрыв или звук не сохранялся,
    возвращает ``None``.
    """
    if not track_manifest or position_ms < 0:
        return None
    rate = int(track_manifest.get("rate") or 0)
    segments = track_manifest.get("segments") or []
    if rate <= 0 or not segments:
        return None

    target_sample = int(round(position_ms * rate / 1000.0))
    for segment in segments:
        path = str(segment.get("path") or "")
        if not path:
            continue
        spans = segment.get("spans") or []
        for span in spans:
            s_start = int(span["session_start_sample"])
            s_end = int(span["session_end_sample"])
            if s_start <= target_sample < s_end:
                file_frame = int(span["file_start_frame"]) + (target_sample - s_start)
                offset_ms = int(round(file_frame * 1000.0 / rate))
                return path, offset_ms
        # Fallback для старых артефактов без подробных spans: используем последовательное смещение.
        if not spans:
            seg_start_ms = int(segment.get("start_ms", 0))
            seg_end_ms = int(segment.get("end_ms", 0))
            if seg_start_ms <= position_ms < seg_end_ms:
                return path, position_ms - seg_start_ms
    return None


def join_segments(paths: list[Path], destination: Path, *, block_frames: int = 480_000) -> Path:
    """Concatenate one track's segments into a single file, block by block.

    Diarization labels speakers per file; diarizing segments one by one would
    give the same person a new label in every segment.
    """
    with sf.SoundFile(str(paths[0])) as first:
        rate, channels = first.samplerate, first.channels
    with sf.SoundFile(
        str(destination), mode="w", samplerate=rate, channels=channels, format="FLAC", subtype="PCM_16",
    ) as output:
        for path in paths:
            with sf.SoundFile(str(path)) as part:
                for block in part.blocks(blocksize=block_frames, dtype="float32", always_2d=True):
                    output.write(block)
    return destination
