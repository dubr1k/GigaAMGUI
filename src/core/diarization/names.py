"""Имена backend-ов диаризации без импорта тяжёлых зависимостей."""

from __future__ import annotations

DIARIZATION_BACKENDS = ("pyannote-community", "pyannote-3.1", "sortformer", "onnx")
_DIARIZATION_BACKEND_ALIASES = {
    # Existing settings and API clients used "pyannote" for the old model.
    "pyannote": "pyannote-community",
    "pyannote-community": "pyannote-community",
    "pyannote-3.1": "pyannote-3.1",
    "sortformer": "sortformer",
    "nvidia": "sortformer",
    "onnx": "onnx",
}


def normalize_diarization_backend(backend: str | None) -> str:
    """Возвращает каноническое имя backend диаризации."""
    normalized = str(backend or "pyannote-community").strip().lower()
    try:
        return _DIARIZATION_BACKEND_ALIASES[normalized]
    except KeyError as exc:
        supported = ", ".join(DIARIZATION_BACKENDS)
        raise ValueError(
            f"Неизвестный backend диаризации: {backend!r}. Доступно: {supported}"
        ) from exc
