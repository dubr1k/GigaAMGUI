"""Потоковый планировщик TinyASR: отдельная нативная сессия на источник."""

from __future__ import annotations

import queue
import threading
from contextlib import ExitStack
from uuid import uuid4

import numpy as np

from .asr import IDLE_FINAL_SECONDS
from .types import TranscriptEvent

RATE = 16_000
_FLUSH = object()
_STOP = object()


class TinyASRScheduler:
    def __init__(self, open_stream, source, selected_language, on_final, on_partial, on_error, *, correct=None):
        self._open_stream = open_stream
        self._source = source
        self._selected_language = selected_language
        self._on_final = on_final
        self._on_partial = on_partial
        self._on_error = on_error
        self._correct = correct
        self._queue = queue.Queue()
        self._closed = threading.Event()
        self._aborted = threading.Event()
        self._lock = threading.Lock()
        self._pending_samples = 0
        self._worker = threading.Thread(target=self._run, name=f"tinyasr-{source.value}", daemon=True)
        self._worker.start()

    def submit(self, chunk):
        if chunk.sample_rate != RATE or chunk.channels != 1 or chunk.source != self._source:
            raise ValueError("TinyASR Live requires source mono PCM at 16 kHz")
        with self._lock:
            if self._closed.is_set():
                raise RuntimeError("TinyASR scheduler is closed")
            if self._pending_samples + len(chunk.frames) > RATE * 120:
                self._aborted.set()
                self._queue.put(_STOP)
                raise RuntimeError("TinyASR Live could not keep up with the source")
            self._pending_samples += len(chunk.frames)
            self._queue.put(chunk)

    def flush(self):
        self._queue.put(_FLUSH)

    def close(self, timeout=None):
        with self._lock:
            if not self._closed.is_set():
                self._closed.set()
                self._queue.put(_STOP)
        self._worker.join(timeout)
        return not self._worker.is_alive()

    def abort(self):
        self._aborted.set()
        self.close(timeout=0)

    def _run(self):
        stream = None
        offset = expected = 0
        language = self._selected_language
        event_id = uuid4().hex
        revision = 0
        history = np.zeros(0, dtype=np.float32)
        history_start = previous_end = 0

        def publish(events):
            nonlocal language, event_id, revision, previous_end
            for event in events:
                if self._aborted.is_set():
                    return
                kind = event["type"]
                if kind == "language":
                    language = event["lang"]
                    continue
                if kind not in {"partial", "commit"}:
                    continue
                final = kind == "commit"
                words = event["words"] if final else event["open"] + event["tail"]
                if not words:
                    continue
                start = max(offset, offset + round(words[0]["start"] * RATE))
                end = max(start, min(expected, offset + round(words[-1]["end"] * RATE)))
                revision += 1
                text = " ".join(word["text"] for word in words)
                final_language = language
                replaced_by_correct = False
                if final and self._selected_language == "auto" and self._correct and start >= history_start:
                    left = max(0, max(previous_end, start - RATE // 2) - history_start)
                    right = min(len(history), end - history_start)
                    if right > left:
                        corrected = self._correct(history[left:right], language)
                        if corrected is not None:
                            final_language, text = corrected
                            start = history_start + left
                            replaced_by_correct = True
                if self._aborted.is_set():
                    return
                if final:
                    previous_end = end
                final_words: tuple[dict, ...] = ()
                if final and not replaced_by_correct:
                    base_sec = offset / RATE
                    final_words = tuple(
                        {
                            "text": str(word["text"]),
                            "start": round(max(0.0, base_sec + float(word["start"])), 6),
                            "end": round(max(0.0, base_sec + float(word["end"])), 6),
                        }
                        for word in words
                        if str(word.get("text", "")).strip()
                    )
                entry = TranscriptEvent(
                    event_id,
                    revision,
                    self._source,
                    start,
                    end,
                    round(start * 1e9 / RATE),
                    text,
                    "final" if final else "partial",
                    language=final_language if final_language != "auto" else None,
                    words=final_words,
                )
                if final:
                    self._on_final(entry)
                    event_id, revision = uuid4().hex, 0
                else:
                    self._on_partial(entry)

        try:
            with ExitStack() as stack:
                while not self._aborted.is_set():
                    try:
                        chunk = self._queue.get(timeout=IDLE_FINAL_SECONDS if stream is not None else None)
                    except queue.Empty:
                        # WASAPI loopback может не присылать тишину. Завершаем
                        # реплику по wall clock, не добавляя фиктивное аудио.
                        chunk = _FLUSH
                    if chunk is _FLUSH or chunk is _STOP:
                        if stream is not None:
                            publish(stream.finish())
                            stack.close()
                            stream = None
                        if chunk is _STOP:
                            return
                        continue
                    with self._lock:
                        self._pending_samples -= len(chunk.frames)
                    if stream is not None and chunk.sample_offset != expected:
                        publish(stream.finish())
                        stack.close()
                        stream = None
                    if stream is None:
                        stream = stack.enter_context(self._open_stream())
                        offset = chunk.sample_offset
                        history = np.zeros(0, dtype=np.float32)
                        history_start = offset
                        language = self._selected_language
                        if language == "auto":
                            language = getattr(stream, "language", "auto")
                    expected = chunk.sample_offset + len(chunk.frames)
                    if self._correct and self._selected_language == "auto":
                        history = np.concatenate((history, chunk.frames[:, 0]))
                        if len(history) > RATE * 40:
                            history = history[-RATE * 40:]
                        history_start = expected - len(history)
                    publish(stream.push(chunk.frames[:, 0]))
        except Exception as exc:
            if not self._aborted.is_set():
                self._on_error(exc)
        finally:
            self._closed.set()
