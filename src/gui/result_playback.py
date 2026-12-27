"""Вспомогательный слой воспроизведения на странице результата.

Отделяет от ``ResultViewMixin`` разбор ``PlaybackTimeline``, статусы плеера,
фоновую конвертацию неподдерживаемых контейнеров во временный WAV через
``AudioConverter`` (без повторного ASR) и гарантированную очистку временных
файлов при смене файла, закрытии окна и завершении процесса.
"""
from __future__ import annotations

import atexit
import os
import shutil
import tempfile
import threading
from collections import Counter
from collections.abc import Mapping

from PyQt6.QtCore import QObject, pyqtSignal

from ..core.playback_timeline import PlaybackTimeline
from ..live.recorder import resolve_recording_position
from ..utils.audio_converter import AudioConverter
from ..utils.video_clip import export_video_clip

PLAYER_STATUS_TEXTS: dict[str, tuple[str, str]] = {
    "unavailable_build": (
        "Воспроизведение недоступно в этой сборке.",
        "Playback is unavailable in this build.",
    ),
    "decoder_unavailable": (
        "Декодер воспроизведения недоступен.",
        "Playback decoder is unavailable.",
    ),
    "missing_source": (
        "Исходный файл недоступен — воспроизведение отключено.",
        "The source file is unavailable — playback is disabled.",
    ),
    "video_unavailable": (
        "Не удалось показать видео. Доступен только звук.",
        "Video is unavailable. You can still play the audio.",
    ),
    "no_audio_track": (
        "В файле нет доступной звуковой дорожки.",
        "The file has no playable audio track.",
    ),
    "no_audio_recorded": (
        "Звук не сохранялся.",
        "Audio was not recorded.",
    ),
    "preparing_audio": (
        "Формат не поддерживается плеером — подготавливаем временный WAV…",
        "Format is not supported by the player — preparing temporary WAV…",
    ),
    "decode_failed": (
        "Не удалось воспроизвести файл.",
        "Could not play the file.",
    ),
    "missing_interval": (
        "Для этой реплики нет записи нужной дорожки.",
        "The requested track was not recorded for this passage.",
    ),
    "align_hint": (
        "По фрагментам. Для уточнения меток обработайте сохранённую запись как файл.",
        "By segment. Process the saved recording as a file to refine timestamps.",
    ),
}

_ACTIVE_TEMP_DIRS: set[str] = set()
_TEMP_DIRS_LOCK = threading.Lock()


def cleanup_temp_dir(path: str | None) -> None:
    """Безопасно удалить временный каталог воспроизведения."""
    if not path:
        return
    with _TEMP_DIRS_LOCK:
        _ACTIVE_TEMP_DIRS.discard(path)
    shutil.rmtree(path, ignore_errors=True)


def _cleanup_all_active_temp_dirs() -> None:
    with _TEMP_DIRS_LOCK:
        paths = list(_ACTIVE_TEMP_DIRS)
        _ACTIVE_TEMP_DIRS.clear()
    for path in paths:
        shutil.rmtree(path, ignore_errors=True)


atexit.register(_cleanup_all_active_temp_dirs)


def resolve_result_timeline(record: Mapping | None) -> PlaybackTimeline | None:
    """Извлечь ``PlaybackTimeline`` из записи результата (``timeline`` или ``utterances``)."""
    if not isinstance(record, Mapping):
        return None
    raw_timeline = record.get("timeline")
    if isinstance(raw_timeline, PlaybackTimeline):
        return raw_timeline if raw_timeline.segments else None
    if isinstance(raw_timeline, list) and raw_timeline:
        timeline = PlaybackTimeline.from_segments_list(raw_timeline)
        return timeline if timeline.segments else None
    raw_utterances = record.get("utterances")
    if isinstance(raw_utterances, list) and raw_utterances:
        timeline = PlaybackTimeline.from_utterances(raw_utterances)
        return timeline if timeline.segments else None
    return None


def json_safe_default(obj: object) -> object:
    if isinstance(obj, PlaybackTimeline):
        return obj.to_segments_list()
    return str(obj)


def picker_labels(records: list[dict]) -> list[str]:
    """Подписи выпадающего списка файлов с уточнением папки при одинаковых именах."""
    bases = [os.path.basename(record["file_path"]) for record in records]
    counts = Counter(bases)
    labels: list[str] = []
    for record, base in zip(records, bases, strict=True):
        if counts[base] > 1:
            parent = os.path.basename(os.path.dirname(record["file_path"]))
            labels.append(f"{parent}/{base}" if parent else base)
        else:
            labels.append(base)
    return labels


def _candidate_tracks(manifest: Mapping, preferred_source: str | None = None) -> list[str]:
    if preferred_source:
        # A microphone recording cannot stand in for missing system audio (or vice versa).
        return [preferred_source] if preferred_source == "mix" else [preferred_source, "mix"]
    names: list[str] = []
    for fallback in ("mix", "mic", "system"):
        if fallback in manifest and fallback not in names:
            names.append(fallback)
    for other in sorted(manifest):
        if other not in names:
            names.append(other)
    return names


def resolve_live_playback_target(
    manifest: Mapping | None,
    position_ms: int,
    *,
    preferred_source: str | None = None,
) -> tuple[str, int, str] | None:
    """Найти `(path, local_offset_ms, track_name)` в многочастном манифесте Live."""
    if not isinstance(manifest, Mapping) or not manifest:
        return None
    for track_name in _candidate_tracks(manifest, preferred_source):
        track = manifest.get(track_name)
        hit = resolve_recording_position(track if isinstance(track, dict) else None, position_ms)
        if hit is not None:
            return hit[0], hit[1], track_name
    return None


def live_session_position_ms(
    manifest: Mapping | None,
    track_name: str | None,
    part_path: str | None,
    local_offset_ms: int,
) -> int:
    """Обратное отображение позиции внутри файла части в время сессии (мс)."""
    local_ms = max(0, int(local_offset_ms))
    if not isinstance(manifest, Mapping) or not track_name or not part_path:
        return local_ms
    track = manifest.get(track_name)
    if not isinstance(track, Mapping):
        return local_ms
    rate = int(track.get("rate") or 0)
    segments = track.get("segments") or []
    for seg in segments:
        if str(seg.get("path") or "") != str(part_path):
            continue
        spans = seg.get("spans") or []
        if rate > 0 and spans:
            target_frame = int(round(local_ms * rate / 1000.0))
            for span in spans:
                f_start = int(span["file_start_frame"])
                f_end = f_start + int(span["frames"])
                if f_start <= target_frame <= f_end:
                    session_sample = int(span["session_start_sample"]) + (target_frame - f_start)
                    return int(round(session_sample * 1000.0 / rate))
            last = spans[-1]
            return int(round(int(last["session_end_sample"]) * 1000.0 / rate))
        return int(seg.get("start_ms", 0)) + local_ms
    return local_ms


def manifest_duration_ms(manifest: Mapping | None) -> int:
    """Полная длительность записанной Live-сессии по манифесту (мс)."""
    if not isinstance(manifest, Mapping) or not manifest:
        return 0
    best = 0
    for track in manifest.values():
        if not isinstance(track, Mapping):
            continue
        rate = int(track.get("rate") or 0)
        for seg in track.get("segments") or []:
            spans = seg.get("spans") or []
            if rate > 0 and spans:
                end_ms = int(round(int(spans[-1]["session_end_sample"]) * 1000.0 / rate))
                best = max(best, end_ms)
            else:
                best = max(best, int(seg.get("end_ms", 0)))
    return best


def build_live_result_record(result, *, asr_sample_rate: int = 16_000) -> dict | None:
    """Собрать запись результата для ResultView из ``SessionResult`` Live-сессии."""
    session_dir = result.session_dir
    final_events = list(getattr(result, "final_events", None) or [])
    exports = [str(p) for p in (getattr(result, "exports", None) or [])]
    if not final_events and not exports:
        return None
    manifest = dict(getattr(result, "recording_manifest", None) or {})
    recording_files = dict(getattr(result, "recording_files", None) or {})
    audio_recorded = bool(recording_files or manifest)

    utterances = [
        {
            "transcription": ev.text,
            "boundaries": (ev.sample_start / asr_sample_rate, ev.sample_end / asr_sample_rate),
            **({"speaker": ev.speaker} if ev.speaker else {}),
            **({"language": ev.language} if ev.language else {}),
            **({"words": list(ev.words)} if ev.words else {}),
        }
        for ev in final_events
    ]
    timeline = PlaybackTimeline.from_utterances(utterances) if utterances else None
    segment_sources = {idx: ev.source.value for idx, ev in enumerate(final_events)}

    first_audio = None
    if audio_recorded:
        hit = resolve_live_playback_target(manifest, 0)
        if hit is not None:
            first_audio = hit[0]
        else:
            for track_name in ("mix", "mic", "system"):
                paths = recording_files.get(track_name)
                if paths:
                    first_audio = str(paths[0])
                    break
            if first_audio is None:
                for paths in recording_files.values():
                    if paths:
                        first_audio = str(paths[0])
                        break

    duration_ms = max(
        manifest_duration_ms(manifest),
        max((seg.end_ms for seg in timeline.segments), default=0) if timeline is not None else 0,
    )
    file_path = first_audio or str(session_dir / f"{session_dir.name}.live")
    file_size = os.path.getsize(first_audio) if first_audio and os.path.isfile(first_audio) else 0

    record: dict = {
        "file_path": file_path,
        "success": True,
        "file_size": file_size,
        "media_duration": duration_ms / 1000.0,
        "saved_files": exports,
        "diarization": {},
        "is_live": True,
        "audio_recorded": audio_recorded,
        "recording_manifest": manifest,
        "segment_sources": segment_sources,
        "can_align_words": bool(audio_recorded and utterances and timeline is not None and not timeline.has_word_timestamps),
    }
    if timeline is not None and timeline.segments:
        record["timeline"] = timeline.to_segments_list()
    return record


def is_playing_state(state: object) -> bool:
    name = getattr(state, "name", None)
    if isinstance(name, str):
        return name == "PlayingState"
    return str(state).endswith("PlayingState")


def is_player_error(error: object) -> bool:
    if error is None or error == 0:
        return False
    name = getattr(error, "name", None)
    if isinstance(name, str):
        return name != "NoError"
    return not str(error).endswith("NoError")


def is_invalid_media_status(status: object) -> bool:
    name = getattr(status, "name", None)
    if isinstance(name, str):
        return name == "InvalidMedia"
    return str(status).endswith("InvalidMedia")


class ResultMediaBridge(QObject):
    """Фоновые операции с медиа; интерфейс обновляет только поток Qt."""

    fallback_ready = pyqtSignal(int, object, object, object)  # gen, wav_path, temp_dir, error
    clip_exported = pyqtSignal(object, str)

    def start_clip_export(self, source, dest, start, end, cancel_event: threading.Event) -> None:
        def _worker() -> None:
            saved = None
            error = ""
            try:
                saved = export_video_clip(source, dest, start, end, cancel_check=cancel_event.is_set)
            except (ValueError, OSError, RuntimeError) as exc:
                error = str(exc)
            try:
                self.clip_exported.emit(saved, error)
            except RuntimeError:
                # После подтверждения выхода окно могло уже закрыться.
                return

        # При выходе дождёмся остановки ffmpeg и удаления временного файла.
        threading.Thread(target=_worker, name="result-mp4-export", daemon=False).start()

    def start_wav_fallback(
        self,
        source_path: str,
        *,
        generation: int,
        duration: float,
        cancel_event: threading.Event,
    ) -> threading.Thread:
        """Конвертировать исходник во временный WAV в фоновом потоке (без ASR)."""

        def _worker() -> None:
            temp_dir: str | None = None
            wav_path: str | None = None
            error_text: str | None = None
            try:
                temp_dir = tempfile.mkdtemp(prefix="gigaam_playback_")
                with _TEMP_DIRS_LOCK:
                    _ACTIVE_TEMP_DIRS.add(temp_dir)
                converter = AudioConverter(logger=lambda _msg: None)
                wav_path = converter.convert_to_wav(
                    source_path,
                    temp_dir,
                    media_duration=duration,
                    cancel_check=cancel_event.is_set,
                )
                error_text = converter.last_error
            except Exception as exc:  # noqa: BLE001 — фоновая задача не должна падать молча
                error_text = str(exc)
                wav_path = None
            if cancel_event.is_set():
                cleanup_temp_dir(temp_dir)
                return
            try:
                self.fallback_ready.emit(generation, wav_path, temp_dir, error_text)
            except RuntimeError:
                # Окно уже уничтожено во время конвертации.
                cleanup_temp_dir(temp_dir)

        thread = threading.Thread(target=_worker, daemon=True)
        thread.start()
        return thread
