"""Одноразовый MP4 из явно отправленной локальной записи. Без ASR и хранения медиа."""
from __future__ import annotations

import asyncio
import tempfile
from contextlib import ExitStack, suppress
from pathlib import Path
from threading import BoundedSemaphore, Event
from time import monotonic

import aiofiles
from fastapi import HTTPException, Request
from fastapi.responses import FileResponse
from starlette.requests import ClientDisconnect

from src.utils.video_clip import export_video_clip
from web.state import state
from web.task_registry import registry

MAX_CLIP_MS = 10 * 60 * 1000
_MAX_OUTPUT = 256 * 1024 * 1024
_TIMEOUT = 300
# Не ставим гигабайтные запросы в очередь и не занимаем слоты транскрибации.
_slot = BoundedSemaphore(1)


class _TemporaryClip(FileResponse):
    """Освобождаем каталог и слот и при разрыве соединения во время скачивания."""

    def __init__(self, path: Path, resources: ExitStack):
        super().__init__(path, media_type='video/mp4', filename='clip.mp4',
                         headers={'Cache-Control': 'private, no-store', 'X-Content-Type-Options': 'nosniff'})
        self._resources = resources.pop_all()

    async def __call__(self, scope, receive, send):
        with self._resources:
            await super().__call__(scope, receive, send)


async def _receive_source(request: Request, path: Path) -> None:
    size = 0
    async with aiofiles.open(path, 'xb') as output:
        async for chunk in request.stream():
            size += len(chunk)
            if size > state.max_file_size:
                raise HTTPException(413, 'Файл слишком большой')
            if chunk:
                await output.write(chunk)
    if not size:
        raise HTTPException(400, 'Не передан исходный файл')


async def _encode(request: Request, task: dict, source: Path, start_ms: int, end_ms: int) -> Path:
    stop = Event()
    deadline = monotonic() + _TIMEOUT
    destination = source.with_name('clip.mp4')
    worker = asyncio.create_task(asyncio.to_thread(
        export_video_clip, source, destination, start_ms, end_ms, cancel_check=stop.is_set,
    ))
    try:
        while not worker.done():
            await asyncio.wait((worker,), timeout=0.25)
            if await request.is_disconnected():
                raise ClientDisconnect()
            if registry.tasks.get(task['task_id']) is not task:
                raise HTTPException(404, 'Задача не найдена')
            if monotonic() > deadline:
                raise asyncio.TimeoutError
            # Промежуточный MP4 и его каталог могут исчезнуть при атомарном rename.
            if not worker.done():
                with suppress(FileNotFoundError):
                    if any(path.stat().st_size > _MAX_OUTPUT for path in source.parent.rglob('*.mp4')):
                        raise HTTPException(413, 'Фрагмент слишком большой')
        clip = worker.result()
        if clip.stat().st_size > _MAX_OUTPUT:
            raise HTTPException(413, 'Фрагмент слишком большой')
        return clip
    finally:
        # Не убираем файлы из-под работающего ffmpeg, включая отмену ASGI-запроса.
        stop.set()
        with suppress(ValueError, OSError, RuntimeError):
            await asyncio.shield(worker)


async def clip_response(request: Request, task: dict, start_ms: int, end_ms: int) -> FileResponse:
    if request.headers.get('content-type') != 'application/octet-stream':
        raise HTTPException(415, 'Ожидается исходная запись')
    duration = task.get('media_duration') or 0
    if (not 0 <= start_ms < end_ms or end_ms - start_ms > MAX_CLIP_MS
            or (duration > 0 and end_ms > round(duration * 1000) + 1000)):
        raise HTTPException(400, 'Недопустимый интервал')
    with ExitStack() as resources:
        if not _slot.acquire(blocking=False):
            raise HTTPException(429, 'Сервер уже сохраняет фрагмент')
        resources.callback(_slot.release)
        try:
            directory = resources.enter_context(tempfile.TemporaryDirectory(dir=state.upload_dir, prefix='.clip-'))
            source = Path(directory) / 'source'
            await asyncio.wait_for(_receive_source(request, source), timeout=_TIMEOUT)
            if registry.tasks.get(task['task_id']) is not task:
                raise HTTPException(404, 'Задача не найдена')
            clip = await _encode(request, task, source, start_ms, end_ms)
            source.unlink()
            return _TemporaryClip(clip, resources)
        except asyncio.TimeoutError as exc:
            raise HTTPException(504, 'Время экспорта истекло') from exc
        except ClientDisconnect as exc:
            raise HTTPException(400, 'Передача прервана') from exc
        except (ValueError, RuntimeError, OSError) as exc:
            # stderr ffmpeg может содержать пути сервера и данные из входного файла.
            raise HTTPException(422, 'Не удалось сохранить видеофрагмент') from exc
