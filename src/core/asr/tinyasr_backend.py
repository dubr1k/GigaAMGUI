"""Локальное распознавание TinyASR INT4 с таймкодами и выбором языка."""

from __future__ import annotations

import math

import soundfile as sf

from ...utils.cancellation import raise_if_cancelled
from ...utils.tinyasr_assets import missing_resources, model_dir
from .models import TINYASR_MODEL, tinyasr_language
from .tinyasr_lid import TinyLanguageIdentifier
from .tinyasr_native import NativeTinyASR
from .types import BackendCapabilities, normalize_window_audio

SAMPLE_RATE = 16_000
WINDOW_SECONDS = 60
CONTEXT_SECONDS = 2


def segments_from_words(words, language, offset, start, end):
    kept = []
    for word in words:
        left = float(word["start"]) + offset
        right = float(word["end"]) + offset
        if not (math.isfinite(left) and math.isfinite(right) and left <= right):
            raise ValueError("TinyASR returned invalid timestamps")
        if start <= (left + right) / 2 < end and str(word["text"]).strip():
            kept.append({"text": word["text"], "start": max(start, left), "end": min(end, right)})
    if not kept:
        return None
    return {
        "transcription": " ".join(word["text"] for word in kept),
        "boundaries": (kept[0]["start"], kept[-1]["end"]),
        "words": kept,
        "language": language,
    }


class TinyASRBackend:
    name = "tinyasr"
    device = "cpu"
    model_revision = TINYASR_MODEL
    repo_id = "dkaraush/tinyasr"

    def __init__(self):
        self.language = "auto"
        self.model = None
        self.error = None
        self._lid = None

    def capabilities(self):
        return BackendCapabilities(backend=self.name, model=TINYASR_MODEL, device=self.device,
                                   segmentation_mode="tinyasr_vad", quantization="int4")

    def missing_resources(self):
        return missing_resources(self.language)

    def _bundled_download_root(self):
        # После загрузки показываем фактический каталог основного файла весов.
        return str(getattr(self.model, "asset_root", None) or model_dir())

    def load(self, logger=None):
        if self.is_loaded():
            return True
        try:
            self.model = NativeTinyASR(logger, language=self.language)
            self._lid = TinyLanguageIdentifier(logger)
            self.error = None
            return True
        except Exception as exc:
            self.unload()
            self.error = str(exc)
            if logger:
                logger(f"TinyASR: {exc}")
            return False

    def unload(self):
        if self._lid is not None:
            self._lid.close()
            self._lid = None
        if self.model is not None:
            self.model.close()
            self.model = None

    def is_loaded(self):
        return self.model is not None

    def _decode(self, pcm, language, offset, start, end, cancel_check=None):
        if self.model is None:
            raise RuntimeError("TinyASR model not loaded")
        for detected, words in self.model.decode(pcm, language, cancel_check):
            segment = segments_from_words(words, detected, offset, start, end)
            if segment:
                yield segment

    def _identify_segment(self, pcm, segment, offset):
        left, right = segment["boundaries"]
        # Короткие фразы дают нестабильный LID; включаем ближайший акустический контекст.
        center = (left + right) / 2
        if right - left < 2.0:
            left, right = center - 2.0, center + 2.0
        start = max(0, round((left - offset) * SAMPLE_RATE))
        end = min(len(pcm), round((right - offset) * SAMPLE_RATE))
        return self._lid.identify(pcm[start:end])

    def _decode_auto(self, pcm, offset, start, end, cancel_check=None):
        raise_if_cancelled(cancel_check)
        initial = self._lid.identify(pcm) if self._lid is not None else None
        decoded = list(self._decode(pcm, initial or "ru", offset, start, end, cancel_check))
        if not decoded or self._lid is None:
            return decoded
        estimates = []
        for segment in decoded:
            raise_if_cancelled(cancel_check)
            estimates.append(self._identify_segment(pcm, segment, offset))
        confident = {value for value in estimates if value is not None}
        if len(confident) == 1:
            language = next(iter(confident))
            # Если LID не уверен, его сосед не должен менять язык этого фрагмента.
            # Полное окно исправляем только когда все фрагменты согласны, либо
            # нативный декодер уже согласен там, где LID воздержался.
            agrees = all((estimate or segment["language"]) == language
                         for segment, estimate in zip(decoded, estimates, strict=True))
            if agrees and any(segment["language"] != language for segment in decoded):
                # Единый язык всего окна: повторная расшифровка с полным контекстом.
                recovered = list(self._decode(pcm, language, offset, start, end, cancel_check))
                if recovered:
                    return recovered
            if agrees:
                return decoded
        # Разноязычное окно: правим только уверенно переопределённый фрагмент.
        result = []
        for segment, language in zip(decoded, estimates, strict=True):
            if language is None or language == segment["language"]:
                result.append(segment)
                continue
            left, right = segment["boundaries"]
            clip_start = max(0, round((left - offset - .5) * SAMPLE_RATE))
            clip_end = min(len(pcm), round((right - offset + .5) * SAMPLE_RATE))
            previous_end = result[-1]["boundaries"][1] if result else start
            replacement = list(self._decode(pcm[clip_start:clip_end], language, offset + clip_start / SAMPLE_RATE,
                                            max(previous_end, left - .5), right, cancel_check))
            result.extend(replacement or [segment])
        return result

    def _recognize(self, pcm, language, offset, start, end, cancel_check=None):
        if language == "auto":
            return self._decode_auto(pcm, offset, start, end, cancel_check)
        return list(self._decode(pcm, language, offset, start, end, cancel_check))

    def correct_live(self, pcm, language):
        """Финальная проверка языка реплики по её аудио, пока оно ещё в кольцевом буфере Live."""
        detected = self._lid.identify(pcm) if self._lid is not None else None
        if not detected or detected == language:
            return None
        corrected = list(self._decode(pcm, detected, 0, 0, len(pcm) / SAMPLE_RATE))
        if not corrected:
            return None
        return detected, " ".join(segment["transcription"] for segment in corrected)

    def transcribe_window(self, audio, sample_rate, offset_samples, *, language=None):
        pcm = normalize_window_audio(audio, sample_rate)
        offset = offset_samples / sample_rate
        return self._recognize(pcm, tinyasr_language(language), offset, offset, offset + len(pcm) / SAMPLE_RATE)

    def transcribe_longform(self, audio_path, progress_callback=None, logger=None, cancel_check=None, *, language=None):
        selected = tinyasr_language(language)
        segments = []
        with sf.SoundFile(audio_path) as source:
            rate = source.samplerate
            total = len(source)
            stride = WINDOW_SECONDS * rate
            context = CONTEXT_SECONDS * rate
            for start in range(0, total, stride):
                raise_if_cancelled(cancel_check)
                end = min(total, start + stride)
                left = max(0, start - context)
                right = min(total, end + context)
                source.seek(left)
                audio = source.read(right - left, dtype="float32", always_2d=True)
                pcm = normalize_window_audio(audio, rate)
                segments.extend(self._recognize(pcm, selected, left / rate, start / rate, end / rate, cancel_check))
                raise_if_cancelled(cancel_check)
                if progress_callback:
                    progress_callback(end / total, end / rate, total / rate)
        raise_if_cancelled(cancel_check)
        return segments
