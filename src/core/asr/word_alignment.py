"""Локальное CTC-выравнивание текста по аудио для моделей без таймкодов слов (GigaAM v4 ONNX).

Идея:
- Берёт уже распознанный текст (например, из GigaAM v4 RNN-T ONNX, чей граф
  ``rnnt_advance.onnx`` не возвращает номера кадров) и оценки ``log_probs``
  совместимой CTC-модели по кадрам (``(T, V)``).
- Выполняет точное Витерби-выравнивание (forced alignment) последовательности
  токенов по кадрам внутри речевого окна.
- Не заменяет исходный текст, пунктуацию, регистр, спикеров и основную модель
  пользователя.
- Возвращает метки ``origin="aligned"`` только для уверенно сопоставленных слов.
- При нехватке весов CTC-модели не скачивает их молча: отдаёт метаданные
  (размер, SHA-256), чтобы клиент показал их пользователю и запросил загрузку.
"""

from __future__ import annotations

import math
import time
import tracemalloc
import unicodedata
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import numpy as np

from .types import TranscriptionSegment, TranscriptionWord

_NEG_INF = -1e30
# Порог уверенности слова: средний отрыв log_prob сопоставленного токена от
# лучшего (argmax) класса на его кадрах. Если модель уверена в blank/другом
# звуке (отрыв хуже порога), слово не получает ложную метку.
DEFAULT_MAX_LOG_PROB_DEFICIT = 3.5
# Минимальный средний log_prob по кадрам слова (exp(-4.5) ≈ 0.011).
DEFAULT_MIN_MEAN_LOG_PROB = -4.5


@dataclass(frozen=True)
class AlignerModelInfo:
    """Сведения о дополнительных весах CTC для явного согласия пользователя."""

    model_id: str
    repo: str
    model_filename: str
    vocab_filename: str
    size_bytes: int
    model_sha256: str
    vocab_sha256: str
    frame_duration_sec: float = 0.04


V3_E2E_CTC_ALIGNER = AlignerModelInfo(
    model_id="v3_e2e_ctc",
    repo="istupakov/gigaam-v3-onnx",
    model_filename="v3_e2e_ctc.int8.onnx",
    vocab_filename="v3_e2e_ctc_vocab.txt",
    size_bytes=224_895_354,
    model_sha256="2e3fcb7a7b66030336fd10c2fcfb033bd1dc7e1bf238fe5cfd83b1d0cfc9d28e",
    vocab_sha256="142de7570b3de5b3035ce111a89c228e80e6085273731d944093ddf24fa539cd",
    frame_duration_sec=0.04,
)

MULTILINGUAL_CTC_ALIGNER = AlignerModelInfo(
    model_id="multilingual_ctc",
    repo="istupakov/gigaam-multilingual-ctc-onnx",
    model_filename="multilingual_ctc.int8.onnx",
    vocab_filename="multilingual_vocab.txt",
    size_bytes=224_762_597,
    model_sha256="e08e27ae5669b39f0c378fae101bbbb9a80505f74f9b66719c309bf5b894a480",
    vocab_sha256="4d130287892e1099fedfb3f93c4b4cf8a263151158801680b28977d1be4133f4",
    frame_duration_sec=0.04,
)


@dataclass(frozen=True)
class AlignmentMetrics:
    """Диагностика времени и памяти прогона CTC-выравнивания."""

    elapsed_seconds: float
    peak_memory_bytes: int
    total_words: int
    aligned_words: int
    model_id: str | None = None


def _is_punct_or_symbol(ch: str) -> bool:
    return unicodedata.category(ch).startswith(("P", "S"))


def _clean_word_for_vocab(raw_word: str, *, allow_case: bool, has_yo: bool) -> str:
    """Очистить слово для сопоставления со словарём CTC, не меняя оригинал."""
    start = 0
    end = len(raw_word)
    while start < end and _is_punct_or_symbol(raw_word[start]):
        start += 1
    while end > start and _is_punct_or_symbol(raw_word[end - 1]):
        end -= 1
    core = raw_word[start:end]
    if not allow_case:
        core = core.lower()
    if not has_yo:
        core = core.replace("ё", "е").replace("Ё", "Е")
    return core


def _tokenize_word_for_ctc(
    word: str,
    token_to_id: Mapping[str, int],
    *,
    is_bpe: bool,
    max_piece_len: int,
) -> list[int]:
    """Разбить слово на токены словаря CTC жадным longest-match."""
    if not word:
        return []
    target = f"▁{word}" if is_bpe else word
    ids: list[int] = []
    pos = 0
    length = len(target)
    while pos < length:
        matched_id: int | None = None
        matched_len = 0
        upper = min(length, pos + max_piece_len)
        for end in range(upper, pos, -1):
            piece = target[pos:end]
            token_id = token_to_id.get(piece)
            if token_id is not None:
                matched_id = token_id
                matched_len = end - pos
                break
        if matched_id is None:
            # Если ведущий маркер ▁ не нашёлся вместе с префиксом — попробуем без него.
            if is_bpe and pos == 0 and target[0] == "▁":
                pos = 1
                continue
            # Пропускаем внутреннюю пунктуацию (дефис, апостроф), если её нет в словаре.
            if _is_punct_or_symbol(target[pos]):
                pos += 1
                continue
            # Непредставимый символ (например, цифра в буквенном словаре): слово не выравниваем.
            return []
        ids.append(matched_id)
        pos += matched_len
    return ids


def parse_ctc_vocab(content: str) -> tuple[list[str], int]:
    """Разобрать файл словаря формата ``токен индекс`` и вернуть ``(vocab, blank_id)``."""
    pairs: list[tuple[str, int]] = []
    for line in content.splitlines():
        if not line.strip():
            continue
        sep = line.rfind(" ")
        if sep <= 0:
            raise ValueError(f"Invalid CTC vocabulary line: {line!r}")
        token = line[:sep]
        index = int(line[sep + 1 :])
        pairs.append((token, index))
    if not pairs:
        raise ValueError("Empty CTC vocabulary")
    pairs.sort(key=lambda item: item[1])
    for expected, (_, actual) in enumerate(pairs):
        if actual != expected:
            raise ValueError(f"Non-contiguous CTC vocabulary index: expected {expected}, got {actual}")
    vocab = [tok for tok, _ in pairs]
    blank_id = len(vocab) - 1
    return vocab, blank_id


def align_ctc_log_probs(
    *,
    text: str,
    log_probs: np.ndarray,
    vocab: Sequence[str],
    blank_id: int,
    frame_duration_sec: float = 0.04,
    window_start_sec: float = 0.0,
    window_duration_sec: float | None = None,
    min_mean_log_prob: float = DEFAULT_MIN_MEAN_LOG_PROB,
    max_log_prob_deficit: float = DEFAULT_MAX_LOG_PROB_DEFICIT,
) -> list[dict[str, Any]]:
    """Выровнять слова исходного ``text`` по кадрам CTC ``log_probs`` (T, V).

    Возвращает список словарей ``{"text", "start", "end", "origin": "aligned"}``
    только для уверенно сопоставленных слов, не изменяя ``text`` и пунктуацию.
    Слова без представимых в словаре токенов (например, цифры или чужой алфавит)
    пропускаются через wildcard-состояние и не ломают соседние слова.
    """
    if not text or not text.strip():
        return []
    probs = np.asarray(log_probs, dtype=np.float32)
    if probs.ndim != 2 or probs.shape[0] == 0 or probs.shape[1] != len(vocab):
        return []
    if not (0 <= blank_id < len(vocab)):
        raise ValueError(f"Invalid blank_id={blank_id} for vocab size {len(vocab)}")
    if frame_duration_sec <= 0.0 or not math.isfinite(frame_duration_sec):
        raise ValueError("frame_duration_sec must be positive and finite")

    raw_words = text.split()
    if not raw_words:
        return []

    token_to_id: dict[str, int] = {}
    is_bpe = False
    has_upper = False
    has_yo = False
    max_piece_len = 1
    for idx, piece in enumerate(vocab):
        if idx == blank_id:
            continue
        token_to_id[piece] = idx
        if piece.startswith("▁"):
            is_bpe = True
        if any(ch.isupper() for ch in piece):
            has_upper = True
        if "ё" in piece or "Ё" in piece:
            has_yo = True
        if len(piece) > max_piece_len:
            max_piece_len = len(piece)

    space_id = token_to_id.get(" ") if not is_bpe else None

    # Строим расширенную последовательность состояний Витерби:
    # положительное значение >= 0 — реальный токен словаря (blank_id или токен слова),
    # -1 — wildcard (любой класс) для непредставимого в словаре слова.
    # Для каждого исходного слова запоминаем диапазон индексов в списке состояний.
    states: list[int] = [blank_id]
    word_state_ranges: list[tuple[int, int, str] | None] = []
    alignable_word_count = 0

    for raw_word in raw_words:
        cleaned = _clean_word_for_vocab(raw_word, allow_case=has_upper, has_yo=has_yo)
        tok_ids = _tokenize_word_for_ctc(
            cleaned,
            token_to_id,
            is_bpe=is_bpe,
            max_piece_len=max_piece_len,
        )
        if not tok_ids:
            # Wildcard-состояние позволяет «проглотить» неизвестное слово в аудио.
            states.append(-1)
            states.append(blank_id)
            word_state_ranges.append(None)
            continue

        if space_id is not None and alignable_word_count > 0:
            # В символьных CTC-моделях между словами возможен пробел или blank;
            # делаем его опциональным через blank (не требуем обязательного пробела).
            pass

        alignable_word_count += 1
        first_state = len(states)
        for tid in tok_ids:
            states.append(tid)
            states.append(blank_id)
        last_state = len(states) - 2  # индекс последнего непустого токена этого слова
        word_state_ranges.append((first_state, last_state, raw_word))

    if alignable_word_count == 0:
        return []

    num_frames, _ = probs.shape
    num_states = len(states)
    # Проверяем минимальное число кадров, необходимых для прохождения всех токенов.
    # Между двумя одинаковыми подряд идущими токенами нужен хотя бы 1 blank-кадр.
    min_frames_needed = 0
    prev_tok: int | None = None
    for s in range(1, num_states, 2):
        tok = states[s]
        if tok == -1:
            continue
        if prev_tok is not None and tok == prev_tok:
            min_frames_needed += 2
        else:
            min_frames_needed += 1
        prev_tok = tok
    if num_frames < max(1, min_frames_needed):
        return []

    # Предвычисляем лучший балл на каждом кадре (для оценки дефицита и wildcard).
    frame_best = np.max(probs, axis=1)
    # Эмиссия wildcard: небольшой штраф ниже лучшего токена, чтобы wildcard не «съедал»
    # уверенные соседние слова.
    wildcard_emit = frame_best - 1.5

    # Предвычисляем матрицу эмиссий (T, S) векторно.
    state_arr = np.asarray(states, dtype=np.int64)
    emissions = np.empty((num_frames, num_states), dtype=np.float32)
    normal_mask = state_arr >= 0
    emissions[:, normal_mask] = probs[:, state_arr[normal_mask]]
    if not np.all(normal_mask):
        emissions[:, ~normal_mask] = wildcard_emit[:, None]

    # Разрешён ли прямой переход s-2 -> s (пропуск blank между разными токенами)?
    # Для wildcard (states[s] == -1) или после wildcard — тоже разрешаем пропуск.
    can_skip = np.zeros(num_states, dtype=bool)
    for s in range(2, num_states):
        if s % 2 == 1:  # нечётные состояния — токены / wildcard
            if states[s] == -1 or states[s - 2] == -1 or states[s] != states[s - 2]:
                can_skip[s] = True
        elif states[s - 1] == -1:
            # Можно перепрыгнуть сам wildcard, если неизвестное слово длится 0 кадров.
            can_skip[s] = True

    # Витерби DP с хранением обратных указателей (0 = stay, 1 = s-1, 2 = s-2).
    dp = np.full(num_states, _NEG_INF, dtype=np.float64)
    dp[0] = float(emissions[0, 0])
    if num_states > 1:
        dp[1] = float(emissions[0, 1])
    backptr = np.zeros((num_frames, num_states), dtype=np.int8)

    s_indices = np.arange(num_states)
    prev1_idx = np.maximum(0, s_indices - 1)
    prev2_idx = np.maximum(0, s_indices - 2)
    has_prev1 = s_indices >= 1
    has_prev2 = can_skip

    for t in range(1, num_frames):
        stay = dp
        step1 = np.where(has_prev1, dp[prev1_idx], _NEG_INF)
        step2 = np.where(has_prev2, dp[prev2_idx], _NEG_INF)

        best = stay.copy()
        choice = np.zeros(num_states, dtype=np.int8)

        better1 = step1 > best
        best = np.where(better1, step1, best)
        choice = np.where(better1, 1, choice)

        better2 = step2 > best
        best = np.where(better2, step2, best)
        choice = np.where(better2, 2, choice)

        dp = best + emissions[t]
        backptr[t] = choice

    # Финиш в последнем токене или завершающем blank.
    if dp[num_states - 1] >= dp[num_states - 2]:
        curr_state = num_states - 1
    else:
        curr_state = num_states - 2
    if dp[curr_state] <= _NEG_INF / 2:
        return []

    path = np.empty(num_frames, dtype=np.int32)
    for t in range(num_frames - 1, -1, -1):
        path[t] = curr_state
        step = int(backptr[t, curr_state])
        curr_state -= step

    # Собираем границы кадров для каждого состояния (нечётные состояния = токены).
    state_first_frame: dict[int, int] = {}
    state_last_frame: dict[int, int] = {}
    state_scores: dict[int, list[float]] = {}
    state_deficits: dict[int, list[float]] = {}

    for t in range(num_frames):
        s = int(path[t])
        if s % 2 == 1 and states[s] >= 0:
            if s not in state_first_frame:
                state_first_frame[s] = t
                state_scores[s] = []
                state_deficits[s] = []
            state_last_frame[s] = t
            sc = float(emissions[t, s])
            state_scores[s].append(sc)
            state_deficits[s].append(float(frame_best[t]) - sc)

    max_rel_end = (
        float(window_duration_sec)
        if window_duration_sec is not None and math.isfinite(window_duration_sec)
        else num_frames * frame_duration_sec
    )

    aligned: list[dict[str, Any]] = []
    prev_end_abs = window_start_sec
    for spec in word_state_ranges:
        if spec is None:
            continue
        first_s, last_s, raw_word = spec
        token_states = list(range(first_s, last_s + 1, 2))
        if not all(s in state_first_frame for s in token_states):
            continue

        start_frame = state_first_frame[token_states[0]]
        end_frame = state_last_frame[token_states[-1]]
        if end_frame < start_frame:
            continue

        word_scores = [sc for s in token_states for sc in state_scores[s]]
        word_deficits = [df for s in token_states for df in state_deficits[s]]
        mean_score = sum(word_scores) / len(word_scores)
        mean_deficit = sum(word_deficits) / len(word_deficits)
        if mean_score < min_mean_log_prob or mean_deficit > max_log_prob_deficit:
            continue

        rel_start = start_frame * frame_duration_sec
        rel_end = min(max_rel_end, (end_frame + 1) * frame_duration_sec)
        abs_start = max(prev_end_abs, window_start_sec + rel_start)
        abs_end = max(abs_start + 0.01, window_start_sec + rel_end)
        if window_duration_sec is not None:
            abs_end = min(window_start_sec + max_rel_end, abs_end)
        if abs_end <= abs_start:
            continue

        aligned.append(
            {
                "text": raw_word,
                "start": round(abs_start, 6),
                "end": round(abs_end, 6),
                "origin": "aligned",
            }
        )
        prev_end_abs = abs_end

    return aligned


class CtcWordAligner:
    """Локальный ONNX CTC-выравниватель для окон речи без меток слов (например, v4 ONNX).

    Не скачивает дополнительные веса автоматически: если веса отсутствуют,
    ``is_available()`` вернёт ``False``, а ``model_info`` сообщит размер для
    явного запроса у пользователя.
    """

    def __init__(
        self,
        model_path: str | Path,
        vocab_path: str | Path,
        *,
        frame_duration_sec: float = 0.04,
        providers: list[Any] | None = None,
        model_info: AlignerModelInfo | None = None,
    ) -> None:
        self.model_path = Path(model_path)
        self.vocab_path = Path(vocab_path)
        self.frame_duration_sec = frame_duration_sec
        self.providers = providers or ["CPUExecutionProvider"]
        self.model_info = model_info
        self._session: Any | None = None
        self._vocab: list[str] | None = None
        self._blank_id: int = -1
        self._preprocessor: Any | None = None

    def is_available(self) -> bool:
        return self.model_path.is_file() and self.vocab_path.is_file()

    def load(self) -> bool:
        if self._session is not None:
            return True
        if not self.is_available():
            return False
        import onnxruntime as ort  # noqa: PLC0415
        from onnx_asr.preprocessors.numpy_preprocessor import (  # noqa: PLC0415
            GigaamPreprocessorNumpy,
        )

        vocab, blank_id = parse_ctc_vocab(self.vocab_path.read_text(encoding="utf-8"))
        options = ort.SessionOptions()
        options.intra_op_num_threads = 2
        self._session = ort.InferenceSession(
            str(self.model_path), sess_options=options, providers=self.providers
        )
        self._vocab = vocab
        self._blank_id = blank_id
        self._preprocessor = GigaamPreprocessorNumpy("gigaam_v3")
        return True

    def unload(self) -> None:
        self._session = None
        self._preprocessor = None

    def compute_log_probs(self, waveform_16k: np.ndarray) -> np.ndarray:
        """Прогнать CTC-энкодер по окну моно 16 кГц и получить ``log_probs (T, V)``."""
        if self._session is None and not self.load():
            raise FileNotFoundError(
                f"CTC aligner weights are not installed: {self.model_path} / {self.vocab_path}"
            )
        audio = np.asarray(waveform_16k, dtype=np.float32).reshape(-1)
        if len(audio) == 0:
            return np.zeros((0, len(self._vocab or ())), dtype=np.float32)
        features, lengths = self._preprocessor(
            audio[None, :], np.array([len(audio)], dtype=np.int64)
        )
        input_names = [inp.name for inp in self._session.get_inputs()]
        feed = {
            input_names[0]: features.astype(np.float32, copy=False),
            input_names[1]: lengths.astype(np.int64, copy=False),
        }
        outputs = self._session.run(None, feed)
        logits = np.asarray(outputs[0], dtype=np.float32)
        if logits.ndim == 3:
            logits = logits[0]
        # Стабильный log-softmax, если выход ещё не нормирован.
        max_val = np.max(logits, axis=-1, keepdims=True)
        shifted = logits - max_val
        log_sum_exp = np.log(np.sum(np.exp(shifted), axis=-1, keepdims=True))
        return shifted - log_sum_exp

    def align_window(
        self,
        text: str,
        waveform_16k: np.ndarray,
        *,
        window_start_sec: float = 0.0,
    ) -> list[TranscriptionWord]:
        """Выровнять одно речевое окно без изменения исходного текста."""
        if not text or not text.strip():
            return []
        audio = np.asarray(waveform_16k, dtype=np.float32).reshape(-1)
        if len(audio) == 0:
            return []
        log_probs = self.compute_log_probs(audio)
        assert self._vocab is not None
        aligned = align_ctc_log_probs(
            text=text,
            log_probs=log_probs,
            vocab=self._vocab,
            blank_id=self._blank_id,
            frame_duration_sec=self.frame_duration_sec,
            window_start_sec=window_start_sec,
            window_duration_sec=len(audio) / 16_000.0,
        )
        return aligned  # type: ignore[return-value]

    def align_utterances(
        self,
        utterances: Sequence[TranscriptionSegment],
        audio_16k: np.ndarray,
        *,
        unload_primary: Callable[[], None] | None = None,
    ) -> tuple[list[TranscriptionSegment], AlignmentMetrics]:
        """Выровнять сегменты без слов (или все сегменты без меток) с замером памяти и времени.

        На слабых устройствах ``unload_primary`` освобождает основную модель до
        загрузки CTC-весов. Исходный текст, пунктуация и спикеры сохраняются.
        """
        if unload_primary is not None:
            unload_primary()

        started = time.perf_counter()
        tracemalloc.start()
        try:
            self.load()
            total_words = 0
            aligned_words = 0
            updated: list[TranscriptionSegment] = []
            samples = np.asarray(audio_16k, dtype=np.float32).reshape(-1)
            n_samples = len(samples)

            for utt in utterances:
                seg: dict[str, Any] = dict(utt)
                text = str(seg.get("transcription", "") or "")
                raw_word_count = len(text.split())
                total_words += raw_word_count

                existing = seg.get("words")
                if existing:
                    aligned_words += len(existing)
                    updated.append(seg)  # type: ignore[arg-type]
                    continue

                start_sec, end_sec = seg.get("boundaries", (0.0, 0.0))
                s_idx = max(0, int(round(float(start_sec) * 16_000)))
                e_idx = min(n_samples, int(round(float(end_sec) * 16_000)))
                if e_idx > s_idx and text.strip():
                    words = self.align_window(
                        text,
                        samples[s_idx:e_idx],
                        window_start_sec=s_idx / 16_000.0,
                    )
                    if words:
                        seg["words"] = words
                        aligned_words += len(words)
                updated.append(seg)  # type: ignore[arg-type]

            _curr, peak = tracemalloc.get_traced_memory()
        finally:
            tracemalloc.stop()

        elapsed = time.perf_counter() - started
        metrics = AlignmentMetrics(
            elapsed_seconds=elapsed,
            peak_memory_bytes=peak,
            total_words=total_words,
            aligned_words=aligned_words,
            model_id=self.model_info.model_id if self.model_info else None,
        )
        return updated, metrics
