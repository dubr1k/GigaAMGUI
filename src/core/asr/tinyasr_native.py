"""C ABI TinyASR: владеем моделями и освобождаем сессии раньше весов."""

from __future__ import annotations

import ctypes as c
import json
import os
import sys
from contextlib import contextmanager
from pathlib import Path
from threading import RLock

import numpy as np

from ...utils.cancellation import raise_if_cancelled
from ...utils.tinyasr_assets import ABI, ensure_assets
from .models import tinyasr_decoder_language, tinyasr_language

LIBRARY_NAMES = {"darwin": "libtinyasr.dylib", "win32": "tinyasr.dll", "linux": "libtinyasr.so"}


def library_path() -> Path:
    if override := os.environ.get("GIGAAM_TINYASR_LIBRARY"):
        return Path(override)
    name = LIBRARY_NAMES[sys.platform]
    if getattr(sys, "_MEIPASS", None):
        return Path(sys._MEIPASS) / "native" / name
    return Path(__file__).resolve().parents[3] / "build" / "tinyasr" / "native" / name


class NativeTinyASR:
    def __init__(self, logger=None, language="auto"):
        path = library_path()
        if not path.is_file():
            raise RuntimeError(f"TinyASR native library missing: {path}")
        self._lib = c.CDLL(str(path))
        self._lock = RLock()
        self._models = None
        self._sessions = 0
        self._closing = False
        self._bind()
        if self._lib.tinyasr_version() != ABI:
            raise RuntimeError(f"TinyASR: expected C API version {ABI}")
        paths = ensure_assets(logger, language=language)
        self.asset_root = paths[0].parent
        asr, vad = (path.read_bytes() for path in paths)
        error = c.create_string_buffer(1024)
        self._models = self._lib.tinyasr_load(asr, len(asr), vad, len(vad), error, len(error))
        if not self._models:
            raise RuntimeError(error.value.decode("utf-8", errors="replace"))
        self._lib.tinyasr_set_threads(self._models, min(4, os.cpu_count() or 1))
        languages = {self._lib.tinyasr_lang(self._models, i).decode()
                     for i in range(self._lib.tinyasr_lang_count(self._models))}
        expected = {"en", "ru", "uk"} if language == "auto" else {tinyasr_decoder_language(language).decode()}
        if not expected.issubset(languages):
            self.close()
            raise RuntimeError(f"TinyASR: unexpected model languages {languages}")

    def _bind(self):
        p, s, n, u, i = c.c_void_p, c.c_char_p, c.c_size_t, c.c_uint32, c.c_int
        signatures = {
            "version": (u,), "load": (p, s, n, s, n, p, n), "free": (None, p),
            "set_threads": (None, p, u), "lang_count": (u, p), "lang": (s, p, u),
            "file_new": (p, p, s, u, p, n), "file_push": (None, p, p, n),
            "file_finish": (None, p), "file_next": (s, p), "file_lang": (s, p),
            "file_free": (None, p),
            "session_new": (p, p, s, p, u, i, p, n), "session_push": (s, p, p, n),
            "session_finish": (s, p), "session_free": (None, p), "session_lang": (s, p),
        }
        for name, (result, *args) in signatures.items():
            function = getattr(self._lib, "tinyasr_" + name)
            function.restype = result
            function.argtypes = args

    def __del__(self):
        if getattr(self, "_models", None):
            self.close()

    def close(self):
        with self._lock:
            self._closing = True
            self._free_if_unused()

    def _free_if_unused(self):
        if self._closing and self._models and not self._sessions:
            self._lib.tinyasr_free(self._models)
            self._models = None

    def decode(self, audio, language, cancel_check=None):
        raise_if_cancelled(cancel_check)
        pcm = np.ascontiguousarray(audio, dtype=np.float32)
        with self._lock:
            raise_if_cancelled(cancel_check)
            if not self._models or self._closing:
                raise RuntimeError("TinyASR model is closed")
            error = c.create_string_buffer(1024)
            handle = self._lib.tinyasr_file_new(self._models, tinyasr_decoder_language(language), 4, error, len(error))
            if not handle:
                raise RuntimeError(error.value.decode(errors="replace") or "TinyASR could not create file decoder")
            self._sessions += 1
        # Разные декодеры могут работать параллельно на общей неизменяемой модели.
        # Учитываем и файловые, и потоковые handle при закрытии весов.
        try:
            pos = 0
            while True:
                raise_if_cancelled(cancel_check)
                finished = pos >= len(pcm)
                if finished:
                    self._lib.tinyasr_file_finish(handle)
                else:
                    block = pcm[pos:pos + 16000]
                    self._lib.tinyasr_file_push(handle, block.ctypes.data, len(block))
                    pos += len(block)
                while True:
                    raise_if_cancelled(cancel_check)
                    payload = self._lib.tinyasr_file_next(handle)
                    if payload is None:
                        break
                    raise_if_cancelled(cancel_check)
                    yield tinyasr_language(self._lib.tinyasr_file_lang(handle).decode()), json.loads(payload)
                if finished:
                    break
        finally:
            with self._lock:
                self._lib.tinyasr_file_free(handle)
                self._sessions -= 1
                self._free_if_unused()

    @contextmanager
    def streaming(self, language):
        with self._lock:
            if not self._models or self._closing:
                raise RuntimeError("TinyASR model is closed")
            # До первого фрагмента речи нет данных для TinyLID. В авто-режиме
            # язык каждой завершённой реплики проверяет correct_live.
            error = c.create_string_buffer(1024)
            handle = self._lib.tinyasr_session_new(
                self._models, tinyasr_decoder_language(language), None, 4, 0, error, len(error))
            if not handle:
                raise RuntimeError(error.value.decode(errors="replace") or "TinyASR could not create streaming decoder")
            self._sessions += 1
        stream = NativeStream(self._lib, handle)
        try:
            yield stream
        finally:
            with self._lock:
                stream._close()
                self._sessions -= 1
                self._free_if_unused()


class NativeStream:
    def __init__(self, library, handle):
        self._lib = library
        self._handle = handle
        self._lock = RLock()

    def _close(self):
        with self._lock:
            if self._handle:
                self._lib.tinyasr_session_free(self._handle)
                self._handle = None

    def _require_handle(self):
        if not self._handle:
            raise RuntimeError("TinyASR streaming decoder is closed")
        return self._handle

    @property
    def language(self):
        with self._lock:
            return tinyasr_language(self._lib.tinyasr_session_lang(self._require_handle()).decode())

    def push(self, audio):
        pcm = np.ascontiguousarray(audio, dtype=np.float32)
        with self._lock:
            return json.loads(self._lib.tinyasr_session_push(self._require_handle(), pcm.ctypes.data, len(pcm)) or b"[]")

    def finish(self):
        with self._lock:
            return json.loads(self._lib.tinyasr_session_finish(self._require_handle()) or b"[]")
