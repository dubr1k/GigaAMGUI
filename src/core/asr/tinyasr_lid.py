"""Независимая проверка языка по аудио с компактным TinyLID."""

from __future__ import annotations

import ctypes as c
import os
import sys
from pathlib import Path
from threading import RLock

import numpy as np

from ...utils.tinyasr_assets import ensure_language_model

LIBRARIES = {"darwin": "libtinylid.dylib", "win32": "tinylid.dll", "linux": "libtinylid.so"}
LANGUAGES = ("ru", "en", "uk")
MIN_CONFIDENCE = 0.65


class TinyLanguageIdentifier:
    def __init__(self, logger=None):
        self._lock = RLock()
        base = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parents[3] / "build" / "tinyasr"))
        path = Path(os.environ.get("GIGAAM_TINYLID_LIBRARY") or base / "native" / LIBRARIES[sys.platform])
        self._lib = c.CDLL(str(path))
        p, s, n, u, i = c.c_void_p, c.c_char_p, c.c_size_t, c.c_uint32, c.c_int
        for name, (result, *arguments) in {
            "load": (p, s, n), "free": (None, p), "num_languages": (u, p),
            "language": (s, p, u), "predict": (i, p, p, n, u, i, p),
        }.items():
            function = getattr(self._lib, "tinylid_" + name)
            function.restype, function.argtypes = result, arguments
        data = ensure_language_model(logger).read_bytes()
        self._model = self._lib.tinylid_load(data, len(data))
        if not self._model:
            raise RuntimeError("TinyLID could not load the language model")
        self._languages = [self._lib.tinylid_language(self._model, i).decode()
                           for i in range(self._lib.tinylid_num_languages(self._model))]
        if not set(LANGUAGES).issubset(self._languages):
            self.close()
            raise RuntimeError("TinyLID model does not support RU/EN/UK")

    def identify(self, audio):
        pcm = np.ascontiguousarray(audio, dtype=np.float32)
        if len(pcm) < 8000:
            return None
        scores = np.zeros(len(self._languages), dtype=np.float32)
        # Объект нативной модели нельзя освобождать, пока другой поток
        # распознавания ещё использует его (например, при остановке Live).
        with self._lock:
            if not self._model:
                raise RuntimeError("TinyLID model is closed")
            if self._lib.tinylid_predict(self._model, pcm.ctypes.data, len(pcm), 16000, 0, scores.ctypes.data):
                raise RuntimeError("TinyLID language inference failed")
        index = int(scores.argmax())
        language = self._languages[index]
        return language if language in LANGUAGES and scores[index] >= MIN_CONFIDENCE else None

    def __del__(self):
        if getattr(self, "_model", None):
            self.close()

    def close(self):
        with self._lock:
            if self._model:
                self._lib.tinylid_free(self._model)
                self._model = None
