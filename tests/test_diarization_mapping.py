"""Тесты чистой логики диаризации без загрузки моделей (Phase 4.1)."""

import numpy as np
import pytest

from src.core.asr.chunking import normalize_chunk_words, plan_audio_chunks
from src.core.asr.vad import merge_speech_regions
from src.utils.diarization import (
    DiarizationManager,
    SortformerDiarizationManager,
    SpeakerSegment,
)


def _mgr():
    # Пайплайн ленивый — инстанс без токена безопасен для проверки маппинга
    return DiarizationManager(hf_token="hf_dummy", device="cpu")


def _sortformer_mgr():
    # NeMo импортируется только при обращении к pipeline — маппинг проверяем без него
    return SortformerDiarizationManager(device="cpu")


# Оба backend-а наследуют один слой сопоставления, поэтому поведение проверяем на обоих
_MANAGER_FACTORIES = pytest.mark.parametrize(
    "make_manager",
    [_mgr, _sortformer_mgr],
    ids=["pyannote", "sortformer"],
)


def test_rename_speakers_in_order_of_appearance():
    mgr = _mgr()
    segs = [
        SpeakerSegment(0.0, 1.0, "SPEAKER_01"),
        SpeakerSegment(1.0, 2.0, "SPEAKER_00"),
        SpeakerSegment(2.0, 3.0, "SPEAKER_01"),
    ]
    renamed = mgr._rename_speakers(segs)
    # SPEAKER_01 появился первым -> Спикер №1
    assert renamed[0].speaker == "Спикер №1"
    assert renamed[1].speaker == "Спикер №2"
    assert renamed[2].speaker == "Спикер №1"


def test_find_speaker_at_time():
    mgr = _mgr()
    segs = [SpeakerSegment(0.0, 2.0, "A"), SpeakerSegment(2.0, 4.0, "B")]
    assert mgr._find_speaker_at_time(1.0, segs) == "A"
    assert mgr._find_speaker_at_time(3.0, segs) == "B"
    assert mgr._find_speaker_at_time(10.0, segs) is None


def test_map_speakers_to_transcription_uses_midpoint():
    mgr = _mgr()
    speaker_segs = [SpeakerSegment(0.0, 5.0, "A"), SpeakerSegment(5.0, 10.0, "B")]
    trans = [
        {"transcription": "привет", "boundaries": (0.0, 4.0)},   # midpoint 2.0 -> A
        {"transcription": "пока", "boundaries": (6.0, 9.0)},     # midpoint 7.5 -> B
    ]
    mapped = mgr.map_speakers_to_transcription(trans, speaker_segs)
    assert mapped[0]["speaker"] == "A"
    assert mapped[1]["speaker"] == "B"


def test_map_speakers_unknown_when_no_overlap():
    mgr = _mgr()
    speaker_segs = [SpeakerSegment(0.0, 1.0, "A")]
    trans = [{"transcription": "x", "boundaries": (50.0, 60.0)}]
    mapped = mgr.map_speakers_to_transcription(trans, speaker_segs)
    assert mapped[0]["speaker"] == "Неизвестный спикер"


def test_map_speakers_splits_word_timed_segment_at_speaker_changes():
    mgr = _mgr()
    speaker_segs = [
        SpeakerSegment(0.0, 1.8, "A"),
        SpeakerSegment(1.8, 4.0, "B"),
        SpeakerSegment(4.0, 6.0, "A"),
    ]
    trans = [{
        "transcription": "Алло. Здравствуйте! Да, слушаю.",
        "boundaries": (0.0, 6.0),
        "words": [
            {"text": "Алло.", "start": 0.2, "end": 1.0},
            {"text": "Здравствуйте!", "start": 2.0, "end": 3.4},
            {"text": "Да,", "start": 4.2, "end": 4.6},
            {"text": "слушаю.", "start": 4.7, "end": 5.5},
        ],
    }]

    mapped = mgr.map_speakers_to_transcription(trans, speaker_segs)

    assert mapped == [
        {
            "transcription": "Алло.",
            "boundaries": (0.2, 1.0),
            "speaker": "A",
            "words": [{"text": "Алло.", "start": 0.2, "end": 1.0}],
        },
        {
            "transcription": "Здравствуйте!",
            "boundaries": (2.0, 3.4),
            "speaker": "B",
            "words": [{"text": "Здравствуйте!", "start": 2.0, "end": 3.4}],
        },
        {
            "transcription": "Да, слушаю.",
            "boundaries": (4.2, 5.5),
            "speaker": "A",
            "words": [
                {"text": "Да,", "start": 4.2, "end": 4.6},
                {"text": "слушаю.", "start": 4.7, "end": 5.5},
            ],
        },
    ]


@_MANAGER_FACTORIES
def test_malformed_word_text_preserves_original_segment_for_fallback(make_manager):
    mgr = make_manager()
    speaker_segs = [SpeakerSegment(0.0, 2.0, "A")]
    trans = [{
        "transcription": "Правильный текст.",
        "boundaries": (0.0, 2.0),
        "words": [
            {"text": None, "start": 0.0, "end": 1.0},
            {"text": "текст.", "start": 1.0, "end": 2.0},
        ],
    }]

    mapped = mgr.map_speakers_to_transcription(trans, speaker_segs)

    assert mapped == [{
        "transcription": "Правильный текст.",
        "boundaries": (0.0, 2.0),
        "speaker": "A",
    }]


@_MANAGER_FACTORIES
def test_adjacent_same_speaker_chunks_merge_only_when_they_touch(make_manager):
    mgr = make_manager()
    speaker_segs = [SpeakerSegment(0.0, 4.0, "A")]
    trans = [
        {
            "transcription": "первый",
            "boundaries": (0.0, 1.0),
            "words": [{"text": "первый", "start": 0.0, "end": 1.0}],
        },
        {
            "transcription": "второй",
            "boundaries": (1.0, 2.0),
            "words": [{"text": "второй", "start": 1.0, "end": 2.0}],
        },
        {
            "transcription": "после паузы",
            "boundaries": (2.2, 3.0),
            "words": [{"text": "после паузы", "start": 2.2, "end": 3.0}],
        },
    ]

    mapped = mgr.map_speakers_to_transcription(trans, speaker_segs)

    assert mapped == [
        {
            "transcription": "первый второй",
            "boundaries": (0.0, 2.0),
            "speaker": "A",
            "words": [
                {"text": "первый", "start": 0.0, "end": 1.0},
                {"text": "второй", "start": 1.0, "end": 2.0},
            ],
        },
        {
            "transcription": "после паузы",
            "boundaries": (2.2, 3.0),
            "speaker": "A",
            "words": [{"text": "после паузы", "start": 2.2, "end": 3.0}],
        },
    ]


@_MANAGER_FACTORIES
def test_overlapping_asr_chunk_timelines_fail_before_formatting(make_manager):
    mgr = make_manager()
    speaker_segs = [SpeakerSegment(0.0, 3.0, "A")]
    trans = [
        {
            "transcription": "первый",
            "boundaries": (0.0, 1.2),
            "words": [{"text": "первый", "start": 0.0, "end": 1.2}],
        },
        {
            "transcription": "второй",
            "boundaries": (1.0, 2.0),
            "words": [{"text": "второй", "start": 1.0, "end": 2.0}],
        },
    ]

    with pytest.raises(ValueError, match="overlap"):
        mgr.map_speakers_to_transcription(trans, speaker_segs)


@_MANAGER_FACTORIES
def test_word_in_speaker_pause_snaps_to_nearest_speaker(make_manager):
    """Regression issue #27: однофреймовое слово в паузе не должно рвать реплику.

    GigaAM RNNT отдаёт однотокенному слову ровно один энкодерный фрейм (~0.08 с).
    Такое слово целиком проваливается в паузу между сегментами диаризации и
    раньше получало «Неизвестный спикер», разрывая монолог одного человека.
    """
    mgr = make_manager()
    speaker_segs = [
        SpeakerSegment(240.0, 248.10, "Спикер №4"),
        SpeakerSegment(248.30, 261.0, "Спикер №4"),
    ]
    trans = [{
        "transcription": "Но фестиваль был нужен вам, людям.",
        "boundaries": (248.15, 249.2),
        "words": [
            {"text": "Но", "start": 248.15, "end": 248.23},
            {"text": "фестиваль", "start": 248.40, "end": 248.90},
            {"text": "был", "start": 249.0, "end": 249.2},
        ],
    }]

    mapped = mgr.map_speakers_to_transcription(trans, speaker_segs)

    assert mapped == [{
        "transcription": "Но фестиваль был",
        "boundaries": (248.15, 249.2),
        "speaker": "Спикер №4",
        "words": [
            {"text": "Но", "start": 248.15, "end": 248.23},
            {"text": "фестиваль", "start": 248.4, "end": 248.9},
            {"text": "был", "start": 249.0, "end": 249.2},
        ],
    }]


@_MANAGER_FACTORIES
def test_word_far_from_any_speech_stays_unknown(make_manager):
    """Снап работает только рядом с речью — иначе «Неизвестный спикер» осмыслен."""
    mgr = make_manager()
    speaker_segs = [SpeakerSegment(0.0, 1.0, "A")]
    trans = [{
        "transcription": "что-то",
        "boundaries": (50.0, 50.5),
        "words": [{"text": "что-то", "start": 50.0, "end": 50.5}],
    }]

    mapped = mgr.map_speakers_to_transcription(trans, speaker_segs)

    assert mapped[0]["speaker"] == "Неизвестный спикер"


@_MANAGER_FACTORIES
def test_single_short_word_does_not_flip_speaker_between_same_neighbours(make_manager):
    """Микро-реплика в 80 мс между двумя репликами одного спикера — артефакт.

    Слово может задеть краем чужой сегмент; смена говорящего на одно короткое
    слово внутри монолога физически неправдоподобна и поглощается соседями.
    """
    mgr = make_manager()
    speaker_segs = [
        SpeakerSegment(0.0, 2.0, "A"),
        SpeakerSegment(2.0, 2.10, "B"),
        SpeakerSegment(2.10, 6.0, "A"),
    ]
    trans = [{
        "transcription": "мы говорим и показываем",
        "boundaries": (0.5, 5.0),
        "words": [
            {"text": "мы", "start": 0.5, "end": 1.0},
            {"text": "говорим", "start": 1.2, "end": 1.9},
            {"text": "и", "start": 2.02, "end": 2.08},
            {"text": "показываем", "start": 3.0, "end": 4.0},
        ],
    }]

    mapped = mgr.map_speakers_to_transcription(trans, speaker_segs)

    assert mapped == [{
        "transcription": "мы говорим и показываем",
        "boundaries": (0.5, 4.0),
        "speaker": "A",
        "words": [
            {"text": "мы", "start": 0.5, "end": 1.0},
            {"text": "говорим", "start": 1.2, "end": 1.9},
            {"text": "и", "start": 2.02, "end": 2.08},
            {"text": "показываем", "start": 3.0, "end": 4.0},
        ],
    }]


@_MANAGER_FACTORIES
def test_real_speaker_turn_survives_smoothing(make_manager):
    """Сглаживание не должно съедать настоящую смену говорящего."""
    mgr = make_manager()
    speaker_segs = [
        SpeakerSegment(0.0, 2.0, "A"),
        SpeakerSegment(2.0, 4.0, "B"),
        SpeakerSegment(4.0, 6.0, "A"),
    ]
    trans = [{
        "transcription": "вопрос ответ развёрнутый продолжение",
        "boundaries": (0.5, 5.0),
        "words": [
            {"text": "вопрос", "start": 0.5, "end": 1.5},
            {"text": "ответ", "start": 2.2, "end": 2.9},
            {"text": "развёрнутый", "start": 3.0, "end": 3.8},
            {"text": "продолжение", "start": 4.2, "end": 5.0},
        ],
    }]

    mapped = mgr.map_speakers_to_transcription(trans, speaker_segs)

    assert [seg["speaker"] for seg in mapped] == ["A", "B", "A"]


@_MANAGER_FACTORIES
def test_issue_46_padded_vad_regions_do_not_break_diarization(make_manager):
    """Речь длиннее 20 с: ONNX VAD отдаёт перекрытые области (issue #46)."""

    sample_rate = 100
    audio = np.zeros(60 * sample_rate, dtype=np.float32)
    # Так silero из onnx-asr режет непрерывную речь: куски по 20 с, каждый
    # расширен на speech_pad=30 мс в обе стороны, поэтому стыки перекрыты.
    regions = merge_speech_regions(
        [(0.0, 19.97), (19.91, 39.91), (39.85, 59.85)],
        audio_duration=59.85,
    )
    chunks = plan_audio_chunks(
        audio,
        regions,
        sample_rate=sample_rate,
        max_chunk_seconds=20.0,
    )

    segments = []
    for index, chunk in enumerate(chunks):
        # Непрерывная речь: слова заполняют окно до самой правой границы
        raw_words = []
        position = chunk.start_sec
        while position < chunk.end_sec:
            raw_words.append({
                "text": f"слово{index}_{len(raw_words)}",
                "start": position,
                "end": min(position + 0.4, chunk.end_sec),
            })
            position += 0.4
        words = normalize_chunk_words(
            raw_words,
            start_sec=chunk.start_sec,
            end_sec=chunk.end_sec,
        )
        segments.append({
            "transcription": " ".join(word["text"] for word in words),
            "boundaries": (chunk.start_sec, chunk.end_sec),
            "words": words,
        })

    mapped = make_manager().map_speakers_to_transcription(
        segments,
        [SpeakerSegment(0.0, 60.0, "SPEAKER_00")],
    )

    assert mapped
    previous_end = 0.0
    for turn in mapped:
        start, end = turn["boundaries"]
        assert start >= previous_end
        previous_end = end


@_MANAGER_FACTORIES
def test_touching_timed_and_untimed_turns_do_not_drop_known_word_timestamps(make_manager):
    """Слияние соседних реплик одного спикера не должно стирать известные метки слов."""
    from src.core.playback_timeline import PlaybackTimeline

    mgr = make_manager()
    speaker_segs = [SpeakerSegment(0.0, 5.0, "A")]
    trans = [
        {
            "transcription": "Да, да",
            "boundaries": (0.3, 1.15),
            "words": [
                {"text": "Да,", "start": 0.3, "end": 0.51},
                {"text": "да", "start": 0.95, "end": 1.15},
            ],
        },
        {
            "transcription": "в пять",
            "boundaries": (1.15, 2.55),
        },
        {
            "transcription": "точно",
            "boundaries": (2.55, 3.1),
            "words": [
                {"text": "точно", "start": 2.55, "end": 3.1},
            ],
        },
    ]

    mapped = mgr.map_speakers_to_transcription(trans, speaker_segs)

    assert len(mapped) == 3
    assert mapped[0]["words"] == [
        {"text": "Да,", "start": 0.3, "end": 0.51},
        {"text": "да", "start": 0.95, "end": 1.15},
    ]
    assert "words" not in mapped[1]
    assert mapped[2]["words"] == [{"text": "точно", "start": 2.55, "end": 3.1}]

    timeline = PlaybackTimeline.from_utterances(mapped)
    assert timeline.target(0, 1).start_ms == 950
    assert timeline.target(0, 1).level == "word"
    assert timeline.target(1, None).start_ms == 1150
    assert timeline.target(1, None).level == "segment"
    assert timeline.target(2, 0).start_ms == 2550
    assert timeline.target(2, 0).level == "word"

