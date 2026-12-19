"""Опциональный локальный аудиоплеер на стороне worker (для TUI).

Воспроизводит только зарегистрированные результаты текущей пачки по ID
(`file_index` / `result_id`) и позиции в миллисекундах. Поддерживает
несколько бэкендов вывода (sounddevice, ffplay, macOS afplay) с аккуратной
очисткой при паузе, смене файла и выходе worker.
"""

from __future__ import annotations

import shutil
import subprocess
import sys
import tempfile
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Protocol

from src.utils.audio_converter import AudioConverter


class AudioOutputBackend(Protocol):
    """Низкоуровневый бэкенд вывода звука для тестируемости без железа."""

    def start(self, audio_path: Path, position_ms: int, rate: float = 1.0) -> None: ...
    def stop(self) -> None: ...
    def is_playing(self) -> bool: ...
    def position_ms(self) -> int: ...


@dataclass(frozen=True)
class RegisteredPlaybackSource:
    file_index: int
    source_path: str
    duration_ms: int = 0
    playable_path: str | None = None


class SubprocessAudioBackend:
    """Портативный бэкенд на базе ffplay (или afplay на macOS для WAV/M4A/MP3)."""

    def __init__(self, *, ffplay_path: str | None = None, afplay_path: str | None = None) -> None:
        self._ffplay = ffplay_path if ffplay_path is not None else shutil.which("ffplay")
        self._afplay = (
            afplay_path
            if afplay_path is not None
            else (shutil.which("afplay") if sys.platform == "darwin" else None)
        )
        self._proc: subprocess.Popen[bytes] | None = None
        self._started_at: float = 0.0
        self._start_pos_ms: int = 0
        self._rate: float = 1.0
        self._lock = threading.Lock()
        self._temp_dir: tempfile.TemporaryDirectory[str] | None = None

    @property
    def available(self) -> bool:
        return bool(self._ffplay or self._afplay)

    def start(self, audio_path: Path, position_ms: int, rate: float = 1.0) -> None:
        self.stop()
        safe_pos = max(0, int(position_ms))
        safe_rate = max(0.5, min(2.0, float(rate)))

        with self._lock:
            cmd = self._build_command(audio_path, safe_pos, safe_rate)
            self._proc = subprocess.Popen(
                cmd,
                stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
            self._start_pos_ms = safe_pos
            self._rate = safe_rate
            self._started_at = time.monotonic()

    def _build_command(self, audio_path: Path, position_ms: int, rate: float) -> list[str]:
        start_sec = f"{position_ms / 1000.0:.3f}"
        if self._ffplay:
            cmd = [
                self._ffplay,
                "-nodisp",
                "-autoexit",
                "-loglevel",
                "quiet",
                "-ss",
                start_sec,
            ]
            if abs(rate - 1.0) > 0.02:
                cmd.extend(["-af", f"atempo={rate:.2f}"])
            cmd.append(str(audio_path))
            return cmd

        if self._afplay:
            # afplay не поддерживает -ss напрямую: при перемотке > 0 вырезаем хвост
            # через ffmpeg во временный WAV, если ffmpeg доступен.
            target = audio_path
            if position_ms > 0:
                ffmpeg = shutil.which("ffmpeg")
                if ffmpeg:
                    if self._temp_dir is None:
                        self._temp_dir = tempfile.TemporaryDirectory(prefix="gigaam_tui_play_")
                    sliced = Path(self._temp_dir.name) / f"slice_{position_ms}.wav"
                    subprocess.run(
                        [
                            ffmpeg,
                            "-y",
                            "-ss",
                            start_sec,
                            "-i",
                            str(audio_path),
                            "-ac",
                            "1",
                            "-ar",
                            "16000",
                            str(sliced),
                        ],
                        check=True,
                        stdout=subprocess.DEVNULL,
                        stderr=subprocess.DEVNULL,
                    )
                    target = sliced
            cmd = [self._afplay]
            if abs(rate - 1.0) > 0.02:
                cmd.extend(["-r", f"{rate:.2f}"])
            cmd.append(str(target))
            return cmd

        raise RuntimeError("Локальный аудиовыход недоступен (не найден ffplay/afplay)")

    def stop(self) -> None:
        with self._lock:
            proc = self._proc
            self._proc = None
            if proc is not None and proc.poll() is None:
                try:
                    proc.terminate()
                    proc.wait(timeout=1.5)
                except Exception:
                    try:
                        proc.kill()
                    except Exception:
                        pass
            if self._temp_dir is not None:
                try:
                    self._temp_dir.cleanup()
                except Exception:
                    pass
                self._temp_dir = None

    def is_playing(self) -> bool:
        with self._lock:
            return self._proc is not None and self._proc.poll() is None

    def position_ms(self) -> int:
        with self._lock:
            if self._proc is None:
                return self._start_pos_ms
            elapsed_ms = int(round((time.monotonic() - self._started_at) * 1000.0 * self._rate))
            return max(0, self._start_pos_ms + elapsed_ms)


class PlaybackWorkerService:
    """Управление воспроизведением результатов по ID для JSONL worker."""

    def __init__(
        self,
        emit: Callable[..., None],
        *,
        backend_factory: Callable[[], AudioOutputBackend] | None = None,
        poll_interval_seconds: float = 0.2,
    ) -> None:
        self._emit = emit
        self._backend_factory = backend_factory or SubprocessAudioBackend
        self._backend: AudioOutputBackend | None = None
        self._poll_interval = max(0.05, float(poll_interval_seconds))
        self._sources: dict[int, RegisteredPlaybackSource] = {}
        self._aliases: dict[str, int] = {}
        self._active_file_index: int | None = None
        self._position_ms: int = 0
        self._rate: float = 1.0
        self._state: str = "stopped"
        self._lock = threading.RLock()
        self._poll_stop = threading.Event()
        self._poll_thread: threading.Thread | None = None
        self._temp_dir: tempfile.TemporaryDirectory[str] | None = None

    def clear_sources(self) -> None:
        self.stop(emit_state=False)
        with self._lock:
            self._sources.clear()
            self._aliases.clear()
            self._cleanup_temp()

    def register_source(
        self,
        file_index: int,
        source_path: str,
        *,
        duration_ms: int = 0,
        saved_files: list[str] | tuple[str, ...] = (),
    ) -> None:
        with self._lock:
            idx = int(file_index)
            src = str(source_path)
            self._sources[idx] = RegisteredPlaybackSource(
                file_index=idx,
                source_path=src,
                duration_ms=max(0, int(duration_ms)),
            )
            self._aliases[str(idx)] = idx
            if src:
                self._aliases[src] = idx
                self._aliases[str(Path(src).resolve(strict=False))] = idx
            for saved in saved_files:
                if saved:
                    self._aliases[str(saved)] = idx
                    self._aliases[str(Path(str(saved)).resolve(strict=False))] = idx

    def _resolve_file_index(self, command: dict[str, Any]) -> int | None:
        raw_index = command.get("file_index")
        if raw_index is not None and not isinstance(raw_index, bool):
            try:
                return int(raw_index)
            except (TypeError, ValueError):
                return None
        file_id = command.get("file_id", command.get("result_id"))
        if file_id is not None:
            if not isinstance(file_id, bool) and isinstance(file_id, int):
                return file_id
            if isinstance(file_id, str) and file_id.strip():
                key = file_id.strip()
                if key in self._aliases:
                    return self._aliases[key]
                resolved = str(Path(key).resolve(strict=False))
                if resolved in self._aliases:
                    return self._aliases[resolved]
        return self._active_file_index

    def play(self, command: dict[str, Any]) -> None:
        with self._lock:
            file_index = self._resolve_file_index(command)
        if file_index is None:
            self._error("playback_play", "file_index or file_id is required")
            return
        try:
            position_ms = max(0, int(command.get("position_ms", self._position_ms)))
            rate = float(command.get("rate", self._rate))
        except (TypeError, ValueError):
            self._error("playback_play", "Invalid playback_play arguments")
            return

        with self._lock:
            source = self._sources.get(file_index)
            if source is None:
                self._error("playback_play", f"Unknown result file_index: {file_index}")
                return
            audio_path = Path(source.playable_path or source.source_path)
            if not audio_path.is_file():
                self._error("playback_play", f"Source audio file is unavailable: {audio_path.name}")
                return
            audio_path = self._ensure_playable(source, audio_path)

            self._stop_poller()
            backend = self._ensure_backend()
            try:
                backend.start(audio_path, position_ms, rate=rate)
            except Exception as exc:
                self._state = "stopped"
                self._error("playback_play", f"Audio playback unavailable: {exc}")
                return

            self._active_file_index = file_index
            self._position_ms = position_ms
            self._rate = rate
            self._state = "playing"
            self._emit_state()
            self._start_poller()

    def pause(self) -> None:
        with self._lock:
            if self._state != "playing":
                self._emit_state()
                return
            self._stop_poller()
            if self._backend is not None:
                self._position_ms = self._backend.position_ms()
                self._backend.stop()
            self._state = "paused"
            self._emit_state()

    def seek(self, command: dict[str, Any]) -> None:
        try:
            position_ms = max(0, int(command.get("position_ms", 0)))
        except (TypeError, ValueError):
            self._error("playback_seek", "Invalid playback_seek position_ms")
            return
        with self._lock:
            file_index = self._resolve_file_index(command)
            if file_index is None or file_index not in self._sources:
                self._error("playback_seek", f"Unknown result file_index: {file_index}")
                return
            was_playing = self._state == "playing"
            self._active_file_index = file_index
            self._position_ms = position_ms
        if was_playing:
            self.play({"file_index": file_index, "position_ms": position_ms, "rate": self._rate})
        else:
            with self._lock:
                self._emit_state()

    def stop(self, *, emit_state: bool = True) -> None:
        with self._lock:
            self._stop_poller()
            if self._backend is not None:
                try:
                    self._backend.stop()
                except Exception:
                    pass
            self._position_ms = 0
            self._state = "stopped"
            if emit_state:
                self._emit_state()

    def close(self) -> None:
        self.stop(emit_state=False)
        with self._lock:
            self._cleanup_temp()

    def _ensure_backend(self) -> AudioOutputBackend:
        if self._backend is None:
            self._backend = self._backend_factory()
        return self._backend

    def _ensure_playable(self, source: RegisteredPlaybackSource, path: Path) -> Path:
        if path.suffix.lower() in {".wav", ".mp3", ".m4a", ".aac", ".flac", ".ogg", ".opus"}:
            return path
        if self._temp_dir is None:
            self._temp_dir = tempfile.TemporaryDirectory(prefix="gigaam_playback_")
        out_wav = Path(self._temp_dir.name) / f"result_{source.file_index}.wav"
        if not out_wav.is_file():
            converter = AudioConverter(lambda _msg: None)
            converted = converter.convert_to_wav(str(path), str(out_wav))
            if not converted or not out_wav.is_file():
                return path
        return out_wav

    def _cleanup_temp(self) -> None:
        if self._temp_dir is not None:
            try:
                self._temp_dir.cleanup()
            except Exception:
                pass
            self._temp_dir = None

    def _start_poller(self) -> None:
        self._poll_stop = threading.Event()
        stop_ev = self._poll_stop

        def loop() -> None:
            while not stop_ev.wait(self._poll_interval):
                with self._lock:
                    if self._state != "playing" or self._backend is None:
                        return
                    if not self._backend.is_playing():
                        self._position_ms = self._backend.position_ms()
                        self._state = "stopped"
                        self._emit_state()
                        return
                    self._position_ms = self._backend.position_ms()
                    self._emit_state()

        self._poll_thread = threading.Thread(target=loop, name="worker-playback-poll", daemon=True)
        self._poll_thread.start()

    def _stop_poller(self) -> None:
        self._poll_stop.set()
        thread = self._poll_thread
        self._poll_thread = None
        if thread is not None and thread is not threading.current_thread():
            thread.join(timeout=0.5)

    def _emit_state(self) -> None:
        self._emit(
            "playback_state",
            file_index=self._active_file_index,
            position_ms=self._position_ms,
            state=self._state,
            rate=self._rate,
        )

    def _error(self, command: str, message: str) -> None:
        self._emit("error", command=command, message=message)
