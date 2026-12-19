"""Преобразование token timestamps ONNX/MLX ASR в слова приложения."""

from __future__ import annotations

import math
import unicodedata
from collections.abc import Sequence

from .types import TranscriptionWord

_LAST_TOKEN_DURATION_SECONDS = 0.04
# Максимальный разрыв после последнего токена слова, до которого конец слова
# допустимо оценивать началом следующего. При паузе > 0.5 с слово не должно
# растягиваться через тишину (задача 2).
_MAX_INTER_WORD_PAUSE_SECONDS = 0.50
_CAPPED_WORD_TAIL_SECONDS = 0.25
# Максимальный интервал между отдельным разделителем SentencePiece «▁» и
# первым буквенным токеном слова (характерно для Multilingual v2 RNN-T).
_MAX_STANDALONE_SP_BOUNDARY_GAP = 0.40


def _is_punctuation(piece: str) -> bool:
    return bool(piece) and all(
        char.isspace() or unicodedata.category(char).startswith(("P", "S"))
        for char in piece
    )


def tokens_to_words(
    tokens: Sequence[str] | None,
    timestamps: Sequence[float] | None,
    *,
    duration: float,
    emission_lag_seconds: float = 0.0,
) -> list[TranscriptionWord] | None:
    """Собрать слова из SentencePiece/CTC-токенов и времён их эмиссии.

    Особенности:
    - Отдельный токен ``▁`` (U+2581), который Multilingual v2 выдаёт на границе
      начала слова за 120–200 мс до первого подслова, используется как начало
      следующего слова (если разрыв ≤ 0.40 с), чтобы не обрезать первый слог.
    - Обычный ASCII-пробел ``" "`` в символьном CTC остаётся разделителем конца
      предыдущего слова и не сдвигает начало следующего.
    - При ``emission_lag_seconds > 0`` компенсируется измеренная задержка
      эмиссии Zapformer RNN-T для слов без отдельного предшествующего ``▁``.
    - При известной паузе > 0.50 с между словами конец слова ограничивается,
      чтобы подсветка не «висела» на тишине.
    """

    if tokens is None or timestamps is None or len(tokens) != len(timestamps):
        return None

    safe_duration = float(duration)
    if not math.isfinite(safe_duration) or safe_duration < 0.0:
        return None
    lag = max(0.0, float(emission_lag_seconds)) if math.isfinite(emission_lag_seconds) else 0.0

    grouped: list[dict[str, str | float]] = []
    previous_timestamp = 0.0
    pending_word_boundary = False
    pending_sp_boundary_ts: float | None = None

    for raw_token, raw_timestamp in zip(tokens, timestamps, strict=True):
        token = str(raw_token)
        if not token:
            continue

        timestamp = float(raw_timestamp)
        if not math.isfinite(timestamp):
            return None
        timestamp = min(safe_duration, max(0.0, timestamp, previous_timestamp))
        previous_timestamp = timestamp

        starts_word = pending_word_boundary or token.startswith((" ", "▁"))
        piece = token.lstrip(" ▁") if starts_word else token
        if not piece:
            if token.isspace() or "▁" in token:
                pending_word_boundary = True
                if "▁" in token:
                    pending_sp_boundary_ts = timestamp
            continue

        has_sp_boundary_ts = (
            pending_word_boundary
            and pending_sp_boundary_ts is not None
            and 0.0 <= timestamp - pending_sp_boundary_ts <= _MAX_STANDALONE_SP_BOUNDARY_GAP
        )
        word_start_ts = pending_sp_boundary_ts if has_sp_boundary_ts else max(0.0, timestamp - lag)
        if grouped:
            # Не допускаем перекрытия с началом предыдущего слова после компенсации лага.
            word_start_ts = max(float(grouped[-1]["start"]), word_start_ts)
        pending_word_boundary = False
        pending_sp_boundary_ts = None

        if _is_punctuation(piece) and grouped:
            grouped[-1]["text"] = f"{grouped[-1]['text']}{piece}"
            grouped[-1]["last"] = timestamp
            continue

        if starts_word or not grouped:
            grouped.append({"text": piece, "start": word_start_ts, "last": timestamp})
        else:
            grouped[-1]["text"] = f"{grouped[-1]['text']}{piece}"
            grouped[-1]["last"] = timestamp

    words: list[TranscriptionWord] = []
    prev_end = 0.0
    for index, item in enumerate(grouped):
        start = max(prev_end, float(item["start"]))
        last = max(start, float(item["last"]))
        if index + 1 < len(grouped):
            next_start = max(start, float(grouped[index + 1]["start"]))
            if next_start - last > _MAX_INTER_WORD_PAUSE_SECONDS:
                end = min(next_start, last + _CAPPED_WORD_TAIL_SECONDS)
            else:
                end = next_start
        else:
            end = min(
                safe_duration,
                max(start, last + _LAST_TOKEN_DURATION_SECONDS),
            )
        end = max(start, end)
        prev_end = end
        words.append(
            {
                "text": str(item["text"]),
                "start": round(start, 9),
                "end": round(end, 9),
            }
        )
    return words
