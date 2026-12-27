"""Вырезать выделенную часть локального видео без повторной транскрибации."""
from __future__ import annotations

import os
import tempfile
from pathlib import Path

from .audio_converter import _find_ffmpeg, run_ffmpeg_with_progress
from .cancellation import CancelCheck, raise_if_cancelled

# Do not let an uploaded playlist or concatenation file make FFmpeg open
# network URLs or build the output from unrelated files on the server.
_LOCAL_VIDEO_INPUT = (
    '-protocol_whitelist', 'file',
    '-format_whitelist', 'mov,mp4,m4a,3gp,3g2,mj2,matroska,webm,avi,asf,flv,mpeg,mpegts,ogg',
)


def remux_playback_video(source: str, directory: str) -> str | None:
    """Сохранить H.264 из несовместимого контейнера без перекодирования кадров.

    AVPlayer может не открыть сам MKV, хотя поддерживает обе дорожки.
    Для несовместимого кодека или записи без видео остаётся обычный путь WAV.
    """
    with tempfile.NamedTemporaryFile(dir=directory, suffix='.mp4', delete=False) as handle:
        target = Path(handle.name)
    keep = False
    try:
        # avc1 forces the muxer to reject other codecs instead of silently
        # creating a movie that QuickTime would play without an image.
        result = run_ffmpeg_with_progress([
            _find_ffmpeg(), '-nostdin', '-hide_banner', '-loglevel', 'error', '-nostats',
            '-abort_on', 'empty_output_stream', '-progress', 'pipe:1', *_LOCAL_VIDEO_INPUT,
            '-i', source, '-map', '0:V:0', '-map', '0:a:0', '-map_chapters', '-1',
            '-c:v', 'copy', '-tag:v', 'avc1', '-c:a', 'aac', '-y', str(target),
        ])
        if result.returncode or result.stalled or not target.stat().st_size:
            return None
        keep = True
        return str(target)
    finally:
        if not keep:
            target.unlink(missing_ok=True)


def export_video_clip(
    source: str | Path,
    destination: str | Path,
    start_ms: int,
    end_ms: int,
    *,
    cancel_check: CancelCheck | None = None,
) -> Path:
    """Синхронно сохранить [start_ms, end_ms). Вызывать за пределами UI/event loop.

    Заменять выбранный файл можно только после успешной записи. При отмене,
    отсутствии видеодорожки или ошибке кодека старый файл остаётся на месте.
    """
    if not (isinstance(start_ms, int) and isinstance(end_ms, int) and 0 <= start_ms < end_ms):
        raise ValueError("Invalid clip time range")
    src = Path(source).absolute()
    dest = Path(destination)
    if dest.suffix.lower() != '.mp4':
        raise ValueError("Select an MP4 destination")
    if not src.is_file():
        raise FileNotFoundError("Source recording is unavailable")
    if dest.exists() and dest.samefile(src):
        raise ValueError("The clip cannot replace the original recording")
    raise_if_cancelled(cancel_check)
    duration = (end_ms - start_ms) / 1000
    with tempfile.TemporaryDirectory(prefix='.gigaam-clip-', dir=dest.parent) as tmp:
        output = Path(tmp).absolute() / 'clip.mp4'
        # Перекодируем только выделение: -c copy мог бы начать с предыдущего
        # ключевого кадра. V (не v) исключает обложки и миниатюры аудиофайлов.
        command = [
            _find_ffmpeg(), '-nostdin', '-hide_banner', '-loglevel', 'error', '-nostats',
            '-abort_on', 'empty_output_stream', '-progress', 'pipe:1',
            *_LOCAL_VIDEO_INPUT,
            '-ss', f'{start_ms / 1000:.3f}', '-i', str(src), '-t', f'{duration:.3f}',
            '-map', '0:V:0', '-map', '0:a:0', '-map_metadata', '-1', '-map_chapters', '-1',
            '-vf', 'pad=ceil(iw/2)*2:ceil(ih/2)*2', '-pix_fmt', 'yuv420p',
            '-c:v', 'libx264', '-preset', 'veryfast', '-c:a', 'aac', '-movflags', '+faststart',
            str(output),
        ]
        run = run_ffmpeg_with_progress(command, duration=duration, cancel_check=cancel_check)
        raise_if_cancelled(cancel_check)
        if run.stalled:
            raise RuntimeError('FFmpeg stopped responding during video export')
        if run.returncode != 0 or not output.is_file() or not output.stat().st_size:
            raise RuntimeError(run.stderr.strip()[-1000:] or 'FFmpeg could not export the video clip')
        os.replace(output, dest)
    return dest
