"""Эталонная модель временной шкалы стенограммы для всех клиентов.

Вход: ``utterances`` из ``src/core/processor.py`` (секунды, неизменяемые).
Выход: список ``PlaybackSegment`` и ``PlaybackWord`` в миллисекундах с
полуоткрытыми интервалами ``[startMs, endMs)`` и UTF-16 диапазонами
``[fromUtf16, toUtf16)`` относительно исходного текста фрагмента.
"""

from __future__ import annotations

import bisect
import json
import math
import unicodedata
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from typing import Any, Literal

WordOrigin = Literal["asr", "aligned"]
TargetLevel = Literal["word", "segment"]

_VALID_ORIGINS: frozenset[str] = frozenset({"asr", "aligned"})
# Допуск округления (мс) между границами слова и границами родительского сегмента.
_SEGMENT_ENVELOPE_TOLERANCE_MS = 50
# Предел размера одной порции timeline_chunk в байтах UTF-8 (задача 7).
DEFAULT_TIMELINE_CHUNK_BYTES = 512 * 1024


def utf16_len(text: str) -> int:
    """Длина строки в кодовых единицах UTF-16 (совпадает с Kotlin/Swift/JS/Qt)."""
    return len(text.encode("utf-16-le")) // 2


def _codepoint_to_utf16_table(text: str) -> list[int]:
    """Таблица: индекс символа Python (0..len(text)) -> смещение в UTF-16."""
    table = [0] * (len(text) + 1)
    offset = 0
    for idx, ch in enumerate(text):
        offset += 2 if ord(ch) > 0xFFFF else 1
        table[idx + 1] = offset
    return table


def _is_edge_punct(ch: str) -> bool:
    return ch.isspace() or unicodedata.category(ch).startswith(("P", "S"))


def _strip_edge_punct(token: str) -> str:
    start = 0
    end = len(token)
    while start < end and _is_edge_punct(token[start]):
        start += 1
    while end > start and _is_edge_punct(token[end - 1]):
        end -= 1
    return token[start:end]


def _sec_to_ms(value: Any) -> int | None:
    try:
        seconds = float(value)
    except (TypeError, ValueError):
        return None
    if not math.isfinite(seconds) or seconds < 0.0:
        return None
    return int(round(seconds * 1000.0))


@dataclass(frozen=True)
class PlaybackWord:
    """Слово с полуоткрытым временем [start_ms, end_ms) и UTF-16 диапазоном."""

    start_ms: int
    end_ms: int
    from_utf16: int
    to_utf16: int
    origin: WordOrigin = "asr"

    def to_dict(self) -> dict[str, Any]:
        return {
            "startMs": self.start_ms,
            "endMs": self.end_ms,
            "fromUtf16": self.from_utf16,
            "toUtf16": self.to_utf16,
            "origin": self.origin,
        }

    @classmethod
    def from_dict(cls, raw: Mapping[str, Any]) -> PlaybackWord:
        origin = str(raw.get("origin", "asr"))
        if origin not in _VALID_ORIGINS:
            origin = "asr"
        return cls(
            start_ms=int(raw["startMs"]),
            end_ms=int(raw["endMs"]),
            from_utf16=int(raw["fromUtf16"]),
            to_utf16=int(raw["toUtf16"]),
            origin=origin,  # type: ignore[arg-type]
        )


@dataclass(frozen=True)
class PlaybackSegment:
    """Фрагмент стенограммы в миллисекундах без изменения исходного текста."""

    id: int
    start_ms: int
    end_ms: int
    text: str
    speaker: str | None = None
    words: tuple[PlaybackWord, ...] = ()
    language: str | None = None

    @property
    def has_word_timestamps(self) -> bool:
        return bool(self.words)

    def to_dict(self) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "id": self.id,
            "startMs": self.start_ms,
            "endMs": self.end_ms,
            "text": self.text,
            "words": [w.to_dict() for w in self.words],
        }
        if self.speaker is not None:
            payload["speaker"] = self.speaker
        if self.language is not None:
            payload["language"] = self.language
        return payload

    @classmethod
    def from_dict(cls, raw: Mapping[str, Any]) -> PlaybackSegment:
        speaker = raw.get("speaker")
        language = raw.get("language")
        raw_words = raw.get("words") or ()
        return cls(
            id=int(raw["id"]),
            start_ms=int(raw["startMs"]),
            end_ms=int(raw["endMs"]),
            text=str(raw["text"]),
            speaker=str(speaker) if speaker is not None else None,
            words=tuple(PlaybackWord.from_dict(w) for w in raw_words),
            language=str(language) if language is not None else None,
        )


@dataclass(frozen=True)
class PlaybackTarget:
    """Результат разрешения клика/курсора в позицию воспроизведения."""

    start_ms: int
    level: TargetLevel
    segment_id: int
    word_index: int | None = None

    @property
    def startMs(self) -> int:  # noqa: N802 — совместимость с camelCase из плана
        return self.start_ms

    def to_dict(self) -> dict[str, Any]:
        return {
            "startMs": self.start_ms,
            "level": self.level,
            "segmentId": self.segment_id,
            "wordIndex": self.word_index,
        }


def _find_word_span(text: str, needle: str, cursor: int) -> tuple[int, int] | None:
    """Найти очередное вхождение ``needle`` в ``text`` начиная с ``cursor``.

    Сначала ищет точное совпадение, затем — регистронезависимое, затем —
    совпадение ядра слова без крайних знаков пунктуации. Возвращает пару
    индексов code points ``(start, end)`` или None.
    """
    if not needle:
        return None

    # 1. Точное вхождение после cursor.
    pos = text.find(needle, cursor)
    if pos != -1:
        return pos, pos + len(needle)

    # 2. Регистронезависимое вхождение.
    lower_text = text.lower()
    lower_needle = needle.lower()
    pos = lower_text.find(lower_needle, cursor)
    if pos != -1:
        return pos, pos + len(needle)

    # 3. Ядро слова без краевой пунктуации (например, «Да,» в «Да» или наоборот).
    core = _strip_edge_punct(lower_needle)
    if not core:
        return None
    pos = lower_text.find(core, cursor)
    if pos != -1:
        return pos, pos + len(core)
    return None


def _build_segment_words(
    text: str,
    raw_words: Any,
    *,
    seg_start_ms: int,
    seg_end_ms: int,
    default_origin: WordOrigin,
) -> tuple[PlaybackWord, ...]:
    """Валидировать метки слов и привязать их к UTF-16 диапазонам ``text``.

    Любое нарушение монотонности, отрицательная/нулевая длительность, выход за
    пределы фрагмента или невозможность последовательно найти слово переводят
    фрагмент в честный режим «По фрагментам» (пустой кортеж).
    """
    if not isinstance(raw_words, list) or not raw_words:
        return ()

    u16_table = _codepoint_to_utf16_table(text)
    words: list[PlaybackWord] = []
    prev_end_ms = -1
    cursor = 0

    for item in raw_words:
        if not isinstance(item, Mapping):
            return ()
        word_text = item.get("text")
        if not isinstance(word_text, str) or not word_text.strip():
            return ()
        word_text = word_text.strip()

        start_ms = _sec_to_ms(item.get("start"))
        end_ms = _sec_to_ms(item.get("end"))
        if start_ms is None or end_ms is None:
            return ()
        if end_ms <= start_ms:
            return ()
        if start_ms < prev_end_ms:
            return ()
        if start_ms < seg_start_ms - _SEGMENT_ENVELOPE_TOLERANCE_MS:
            return ()
        if seg_end_ms > seg_start_ms and end_ms > seg_end_ms + _SEGMENT_ENVELOPE_TOLERANCE_MS:
            return ()

        span = _find_word_span(text, word_text, cursor)
        if span is None:
            return ()
        cp_start, cp_end = span
        from_u16 = u16_table[cp_start]
        to_u16 = u16_table[cp_end]
        if to_u16 <= from_u16:
            return ()

        origin_raw = item.get("origin", default_origin)
        origin: WordOrigin = (
            origin_raw if origin_raw in _VALID_ORIGINS else default_origin  # type: ignore[assignment]
        )

        words.append(
            PlaybackWord(
                start_ms=start_ms,
                end_ms=end_ms,
                from_utf16=from_u16,
                to_utf16=to_u16,
                origin=origin,
            )
        )
        prev_end_ms = end_ms
        cursor = cp_end

    return tuple(words)


class PlaybackTimeline:
    """Индексированная временная шкала стенограммы (O(log N) поиск по времени)."""

    def __init__(self, segments: Sequence[PlaybackSegment]) -> None:
        self.segments: tuple[PlaybackSegment, ...] = tuple(segments)
        self._by_id: dict[int, PlaybackSegment] = {seg.id: seg for seg in self.segments}
        # Отсортированный индекс сегментов по start_ms для быстрого поиска после перемотки.
        self._sorted_segments: tuple[PlaybackSegment, ...] = tuple(
            sorted(self.segments, key=lambda s: (s.start_ms, s.end_ms, s.id))
        )
        self._seg_starts: tuple[int, ...] = tuple(s.start_ms for s in self._sorted_segments)
        self._seg_max_end_prefix: tuple[int, ...] = self._compute_max_end_prefix(
            self._sorted_segments
        )
        self._word_starts_by_seg: dict[int, tuple[int, ...]] = {
            seg.id: tuple(w.start_ms for w in seg.words) for seg in self.segments if seg.words
        }

    @staticmethod
    def _compute_max_end_prefix(segments: tuple[PlaybackSegment, ...]) -> tuple[int, ...]:
        out: list[int] = []
        running = -1
        for seg in segments:
            if seg.end_ms > running:
                running = seg.end_ms
            out.append(running)
        return tuple(out)

    def __eq__(self, other: object) -> bool:
        if not isinstance(other, PlaybackTimeline):
            return NotImplemented
        return self.segments == other.segments

    @property
    def has_word_timestamps(self) -> bool:
        """Есть ли хотя бы один фрагмент с подтверждёнными метками слов."""
        return any(seg.has_word_timestamps for seg in self.segments)

    @property
    def all_word_timestamps(self) -> bool:
        """Все ли непустые фрагменты имеют метки слов."""
        return bool(self.segments) and all(seg.has_word_timestamps for seg in self.segments)

    @classmethod
    def from_utterances(
        cls,
        utterances: Sequence[Mapping[str, Any]],
        *,
        default_origin: WordOrigin = "asr",
    ) -> PlaybackTimeline:
        """Построить шкалу из ``utterances`` без мутации исходных данных."""
        segments: list[PlaybackSegment] = []
        for idx, utt in enumerate(utterances):
            text = str(utt.get("transcription", utt.get("text", "")) or "")
            boundaries = utt.get("boundaries")
            if isinstance(boundaries, (list, tuple)) and len(boundaries) >= 2:
                start_ms = _sec_to_ms(boundaries[0])
                end_ms = _sec_to_ms(boundaries[1])
            else:
                start_ms = _sec_to_ms(utt.get("start"))
                end_ms = _sec_to_ms(utt.get("end"))

            if start_ms is None:
                start_ms = 0
            if end_ms is None or end_ms < start_ms:
                end_ms = start_ms

            speaker_raw = utt.get("speaker")
            speaker = str(speaker_raw) if speaker_raw is not None and str(speaker_raw) else None
            language_raw = utt.get("language")
            language = str(language_raw) if language_raw is not None and str(language_raw) else None

            words = _build_segment_words(
                text,
                utt.get("words"),
                seg_start_ms=start_ms,
                seg_end_ms=end_ms,
                default_origin=default_origin,
            )

            segments.append(
                PlaybackSegment(
                    id=idx,
                    start_ms=start_ms,
                    end_ms=end_ms,
                    text=text,
                    speaker=speaker,
                    words=words,
                    language=language,
                )
            )
        return cls(segments)

    @classmethod
    def from_segments_list(cls, items: Sequence[Mapping[str, Any]]) -> PlaybackTimeline:
        return cls([PlaybackSegment.from_dict(item) for item in items])

    @classmethod
    def from_chunked_segments(cls, items: Sequence[Mapping[str, Any]]) -> PlaybackTimeline:
        """Собрать шкалу из порций ``chunk_segments`` (включая разбитые большие фрагменты)."""
        order: list[int] = []
        grouped: dict[int, dict[str, Any]] = {}
        for item in items:
            seg_id = int(item["id"])
            if seg_id not in grouped:
                order.append(seg_id)
                grouped[seg_id] = {
                    "id": seg_id,
                    "startMs": int(item["startMs"]),
                    "endMs": int(item["endMs"]),
                    "text": str(item["text"]),
                    "speaker": item.get("speaker"),
                    "language": item.get("language"),
                    "words": list(item.get("words") or ()),
                }
            else:
                grouped[seg_id]["words"].extend(item.get("words") or ())
        return cls([PlaybackSegment.from_dict(grouped[seg_id]) for seg_id in order])

    def to_segments_list(self) -> list[dict[str, Any]]:
        return [seg.to_dict() for seg in self.segments]

    def chunk_segments(
        self,
        *,
        max_utf8_bytes: int = DEFAULT_TIMELINE_CHUNK_BYTES,
    ) -> list[list[dict[str, Any]]]:
        """Разбить сегменты на порции размером до ``max_utf8_bytes`` байт UTF-8.

        Если один фрагмент сам превышает предел из-за большого числа слов, он
        делится на последовательные куски с тем же ``id`` и диапазоном слов.
        """
        if max_utf8_bytes < 128:
            raise ValueError("max_utf8_bytes must be at least 128")

        chunks: list[list[dict[str, Any]]] = []
        current: list[dict[str, Any]] = []
        current_bytes = 2  # "[]"

        def _json_size(obj: Any) -> int:
            return len(json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))

        for seg in self.segments:
            seg_dict = seg.to_dict()
            seg_size = _json_size(seg_dict)
            if seg_size + 2 <= max_utf8_bytes:
                extra = seg_size + (1 if current else 0)
                if current and current_bytes + extra > max_utf8_bytes:
                    chunks.append(current)
                    current = []
                    current_bytes = 2
                current.append(seg_dict)
                current_bytes += seg_size + (1 if len(current) > 1 else 0)
                continue

            # Большой фрагмент с множеством слов: разбиваем по диапазонам слов с сохранением id.
            if current:
                chunks.append(current)
                current = []
                current_bytes = 2

            base = dict(seg_dict)
            base["words"] = []
            words_list = seg_dict["words"]
            if not words_list:
                chunks.append([seg_dict])
                continue

            word_offset = 0
            while word_offset < len(words_list):
                part = dict(base)
                part["words"] = []
                part_size = _json_size(part) + 2
                first_in_part = True
                while word_offset < len(words_list):
                    w = words_list[word_offset]
                    w_size = _json_size(w) + (0 if first_in_part else 1)
                    if not first_in_part and part_size + w_size > max_utf8_bytes:
                        break
                    part["words"].append(w)
                    part_size += w_size
                    first_in_part = False
                    word_offset += 1
                chunks.append([part])

        if current:
            chunks.append(current)
        return chunks

    def segment(self, segment_id: int) -> PlaybackSegment | None:
        return self._by_id.get(segment_id)

    def target(self, segment_id: int, word_index: int | None = None) -> PlaybackTarget | None:
        """Разрешить (segmentId, wordIndex?) -> {startMs, level}."""
        seg = self._by_id.get(segment_id)
        if seg is None:
            return None
        if word_index is not None and 0 <= word_index < len(seg.words):
            return PlaybackTarget(
                start_ms=seg.words[word_index].start_ms,
                level="word",
                segment_id=seg.id,
                word_index=word_index,
            )
        return PlaybackTarget(
            start_ms=seg.start_ms,
            level="segment",
            segment_id=seg.id,
            word_index=None,
        )

    def word_index_at_utf16(self, segment_id: int, utf16_offset: int) -> int | None:
        """Найти индекс слова по UTF-16 смещению внутри ``segment.text``."""
        seg = self._by_id.get(segment_id)
        if seg is None or not seg.words or utf16_offset < 0:
            return None
        # Бинарный поиск по from_utf16 (слова упорядочены по позиции в тексте).
        lo = 0
        hi = len(seg.words) - 1
        while lo <= hi:
            mid = (lo + hi) // 2
            w = seg.words[mid]
            if utf16_offset < w.from_utf16:
                hi = mid - 1
            elif utf16_offset >= w.to_utf16:
                lo = mid + 1
            else:
                return mid
        return None

    def target_at_utf16(self, segment_id: int, utf16_offset: int) -> PlaybackTarget | None:
        """Разрешить клик по UTF-16 смещению внутри текста фрагмента."""
        seg = self._by_id.get(segment_id)
        if seg is None:
            return None
        word_idx = self.word_index_at_utf16(segment_id, utf16_offset)
        return self.target(segment_id, word_idx)

    def active(self, position_ms: int) -> tuple[int, int | None] | None:
        """Найти активный (segmentId, wordIndex?) для ``position_ms``.

        Интервалы полуоткрытые: ``startMs <= positionMs < endMs``.
        Если у сегмента есть метки слов, но ``position_ms`` попадает в известную
        паузу между словами (или до первого / после последнего слова), возвращается
        ``None`` — подсветка не переносится через тишину.
        """
        if not self._sorted_segments or position_ms < 0:
            return None

        # Все сегменты с start_ms <= position_ms лежат до индекса idx (не включительно).
        idx = bisect.bisect_right(self._seg_starts, position_ms) - 1
        if idx < 0:
            return None

        # Сканируем назад, пока max_end префикса > position_ms (обычно 1 шаг).
        candidate_segment_only: PlaybackSegment | None = None
        while idx >= 0 and self._seg_max_end_prefix[idx] > position_ms:
            seg = self._sorted_segments[idx]
            if seg.start_ms <= position_ms < seg.end_ms:
                if seg.words:
                    starts = self._word_starts_by_seg[seg.id]
                    w_idx = bisect.bisect_right(starts, position_ms) - 1
                    if w_idx >= 0:
                        word = seg.words[w_idx]
                        if word.start_ms <= position_ms < word.end_ms:
                            return (seg.id, w_idx)
                    # Известная пауза внутри размеченного сегмента — подсветки нет.
                elif candidate_segment_only is None:
                    candidate_segment_only = seg
            idx -= 1

        if candidate_segment_only is not None:
            return (candidate_segment_only.id, None)
        return None
