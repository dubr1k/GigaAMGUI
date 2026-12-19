from __future__ import annotations

import copy
import json
from pathlib import Path

import numpy as np
import pytest

from src.core.asr.word_alignment import align_ctc_log_probs
from src.core.playback_timeline import (
    PlaybackTimeline,
    utf16_len,
)

FIXTURE_PATH = Path(__file__).parent / "fixtures" / "transcript_playback.json"


def _load_fixture() -> dict:
    return json.loads(FIXTURE_PATH.read_text(encoding="utf-8"))


def test_second_occurrence_and_silence():
    data = _load_fixture()
    case = data["cases"]["repeated_word_and_silence"]
    raw = copy.deepcopy(case["utterances"])
    timeline = PlaybackTimeline.from_utterances(raw)

    # Исходные utterances не мутируются и остаются в секундах.
    assert raw == case["utterances"]
    assert timeline.to_segments_list() == case["expectedSegments"]

    # Базовая матрица проверок из плана: индексы с 0, конец исключён.
    target = timeline.target(0, 1)
    assert target is not None
    assert target.start_ms == 950
    assert target.level == "word"
    assert timeline.active(950) == (0, 1)
    assert timeline.active(1150) is None
    assert timeline.active(1800) is None

    for check in case["targetChecks"]:
        resolved = timeline.target(check["segmentId"], check["wordIndex"])
        assert resolved is not None
        assert resolved.start_ms == check["expectedStartMs"]
        assert resolved.level == check["expectedLevel"]

    for check in case["activeChecks"]:
        expected = tuple(check["expected"]) if check["expected"] is not None else None
        assert timeline.active(check["positionMs"]) == expected

    # Нажатие по UTF-16 позиции различает первое и второе вхождение «да».
    first_target = timeline.target_at_utf16(0, 0)
    second_target = timeline.target_at_utf16(0, 4)
    assert first_target is not None and first_target.start_ms == 300
    assert second_target is not None and second_target.start_ms == 950
    # Попадание в пробел между словами не запускает чужое слово (fallback к фрагменту).
    space_target = timeline.target_at_utf16(0, 3)
    assert space_target is not None and space_target.level == "segment"


def test_emoji_prefix_non_bmp_utf16_offsets():
    data = _load_fixture()
    case = data["cases"]["emoji_prefix_non_bmp"]
    timeline = PlaybackTimeline.from_utterances(case["utterances"])

    assert utf16_len("🎙 ") == 3
    assert timeline.to_segments_list() == case["expectedSegments"]

    # Слово «да,» начинается с 7-й единицы UTF-16 (не 6-й по code points!).
    seg = timeline.segments[0]
    assert seg.words[1].from_utf16 == 7
    assert seg.words[1].to_utf16 == 10
    hit = timeline.target_at_utf16(0, 7)
    assert hit is not None
    assert hit.start_ms == 950
    assert hit.level == "word"
    assert timeline.active(950) == (0, 1)
    assert timeline.active(1150) is None
    assert timeline.active(1800) is None


def test_multiple_speakers_exclude_speaker_names_from_spans():
    data = _load_fixture()
    case = data["cases"]["multiple_speakers"]
    timeline = PlaybackTimeline.from_utterances(case["utterances"])

    assert timeline.to_segments_list() == case["expectedSegments"]
    assert timeline.segments[0].speaker == "Спикер №1"
    assert timeline.segments[1].speaker == "Спикер №2"
    assert timeline.segments[1].words[0].from_utf16 == 0
    for check in case["activeChecks"]:
        expected = tuple(check["expected"]) if check["expected"] is not None else None
        assert timeline.active(check["positionMs"]) == expected


def test_segment_only_and_invalid_word_boundaries_degrade_gracefully():
    data = _load_fixture()

    no_words = data["cases"]["no_words_segment_only"]
    tl_no_words = PlaybackTimeline.from_utterances(no_words["utterances"])
    assert tl_no_words.has_word_timestamps is False
    assert tl_no_words.to_segments_list() == no_words["expectedSegments"]
    for check in no_words["targetChecks"]:
        t = tl_no_words.target(check["segmentId"], check["wordIndex"])
        assert t is not None
        assert t.start_ms == check["expectedStartMs"]
        assert t.level == check["expectedLevel"]
    for check in no_words["activeChecks"]:
        expected = tuple(check["expected"]) if check["expected"] is not None else None
        assert tl_no_words.active(check["positionMs"]) == expected

    broken = data["cases"]["invalid_word_boundaries"]
    tl_broken = PlaybackTimeline.from_utterances(broken["utterances"])
    assert tl_broken.to_segments_list() == broken["expectedSegments"]
    assert tl_broken.segments[0].words == ()
    assert len(tl_broken.segments[1].words) == 2
    for check in broken["targetChecks"]:
        t = tl_broken.target(check["segmentId"], check["wordIndex"])
        assert t is not None
        assert t.start_ms == check["expectedStartMs"]
        assert t.level == check["expectedLevel"]
    for check in broken["activeChecks"]:
        expected = tuple(check["expected"]) if check["expected"] is not None else None
        assert tl_broken.active(check["positionMs"]) == expected


def test_aligned_origin_and_duplicate_filenames_and_chunking():
    data = _load_fixture()
    aligned = data["cases"]["aligned_origin"]
    tl_aligned = PlaybackTimeline.from_utterances(aligned["utterances"])
    assert tl_aligned.to_segments_list() == aligned["expectedSegments"]
    assert all(w.origin == "aligned" for w in tl_aligned.segments[0].words)

    dup = data["cases"]["duplicate_filenames"]
    timelines = {
        item["fileId"]: PlaybackTimeline.from_utterances(item["utterances"])
        for item in dup["files"]
    }
    assert timelines["file-a"].target(0, 1).start_ms == 950
    assert timelines["file-b"].target(0, 1).start_ms == 1420

    # Проверка сериализации и разбиения на чанки ≤ max_utf8_bytes.
    chunks = tl_aligned.chunk_segments(max_utf8_bytes=220)
    assert len(chunks) >= 2
    for payload in chunks:
        assert (
            len(json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")) <= 220
            or len(payload) == 1
        )
    rebuilt = PlaybackTimeline.from_chunked_segments([seg for chunk in chunks for seg in chunk])
    assert rebuilt == tl_aligned
    whole_rebuilt = PlaybackTimeline.from_segments_list(tl_aligned.to_segments_list())
    assert whole_rebuilt == tl_aligned


def test_long_recording_binary_search_and_large_segment_splitting():
    # 2000 сегментов по 10 слов (как длинная запись ~1.5 часа) — быстрый поиск.
    utterances = []
    t = 0.0
    for _ in range(200):
        words = []
        tokens = []
        for w in range(10):
            token = f"слово{w}"
            tokens.append(token)
            words.append({"text": token, "start": round(t, 3), "end": round(t + 0.25, 3)})
            t += 0.35
        utterances.append({
            "transcription": " ".join(tokens),
            "boundaries": (words[0]["start"], words[-1]["end"]),
            "words": words,
        })
        t += 0.5
    tl = PlaybackTimeline.from_utterances(utterances)
    mid_seg = tl.segments[100]
    mid_word = mid_seg.words[5]
    assert tl.active(mid_word.start_ms) == (100, 5)
    assert tl.active(mid_word.end_ms) is None  # пауза 100 мс между словами

    # Большой одиночный фрагмент разбивается на несколько частей с сохранением segment.id.
    huge_chunks = tl.chunk_segments(max_utf8_bytes=512)
    assert len(huge_chunks) > 5
    merged = PlaybackTimeline.from_chunked_segments([item for ch in huge_chunks for item in ch])
    assert merged == tl


def test_ctc_forced_alignment_preserves_original_text_and_finds_repeated_words():
    # Синтетический CTC-словарь (символьный + пробел + blank) и чёткие кадры log_probs.
    vocab = [" ", "д", "а", "в", "п", "я", "т", "ь", "<blk>"]
    blank = len(vocab) - 1
    idx = {ch: i for i, ch in enumerate(vocab)}

    # 65 кадров по 40 мс = 2600 мс.
    # «Да» на кадрах 8..12 (320..520 мс), «да» на кадрах 24..28 (960..1160 мс),
    # пауза 29..51, «в» на кадрах 52..54 (2080..2200 мс), «пять» на 56..63 (2240..2560 мс).
    T = 65
    log_probs = np.full((T, len(vocab)), -8.0, dtype=np.float32)
    log_probs[:, blank] = -0.05

    def paint(frame_start: int, chars: str, frames_per_char: int = 2) -> None:
        t_pos = frame_start
        for ch in chars:
            for _ in range(frames_per_char):
                log_probs[t_pos, :] = -8.0
                log_probs[t_pos, idx[ch]] = -0.02
                t_pos += 1

    paint(8, "да", 2)      # кадры 8..11 → 320..480 мс
    paint(24, "да", 2)     # кадры 24..27 → 960..1120 мс
    paint(52, "в", 2)      # кадры 52..53 → 2080..2160 мс
    paint(56, "пять", 2)   # кадры 56..63 → 2240..2560 мс

    text = "Да, да, в пять!"
    aligned = align_ctc_log_probs(
        text=text,
        log_probs=log_probs,
        vocab=vocab,
        blank_id=blank,
        frame_duration_sec=0.04,
        window_start_sec=10.0,
    )
    assert aligned is not None
    assert len(aligned) == 4
    # Исходный текст и пунктуация не изменяются.
    assert [w["text"] for w in aligned] == ["Да,", "да,", "в", "пять!"]
    assert all(w["origin"] == "aligned" for w in aligned)
    assert aligned[0]["start"] == pytest.approx(10.32, abs=0.05)
    assert aligned[1]["start"] == pytest.approx(10.96, abs=0.05)
    assert aligned[1]["end"] == pytest.approx(11.12, abs=0.05)
    assert aligned[2]["start"] == pytest.approx(12.08, abs=0.05)
    assert aligned[3]["start"] == pytest.approx(12.24, abs=0.05)


def test_ctc_forced_alignment_bpe_vocab_and_unalignable_wildcard():
    # BPE-словарь с разделителем ▁ (как в v3_e2e_ctc_vocab.txt).
    vocab = ["▁да", "▁в", "▁пя", "ть", "<blk>"]
    blank = len(vocab) - 1
    idx = {tok: i for i, tok in enumerate(vocab)}

    T = 40
    log_probs = np.full((T, len(vocab)), -8.0, dtype=np.float32)
    log_probs[:, blank] = -0.05

    def set_tok(frame: int, tok: str) -> None:
        log_probs[frame, :] = -8.0
        log_probs[frame, idx[tok]] = -0.02

    set_tok(5, "▁да")
    set_tok(6, "▁да")
    # На кадрах 12..15 неизвестное слово «123» (нет в словаре) → wildcard не ломает «в пять».
    set_tok(20, "▁в")
    set_tok(25, "▁пя")
    set_tok(28, "ть")

    aligned = align_ctc_log_probs(
        text="Да, 123, в пять",
        log_probs=log_probs,
        vocab=vocab,
        blank_id=blank,
        frame_duration_sec=0.04,
    )
    assert aligned is not None
    # Неизвестное слово «123» не получает ложную метку, остальные выровнены точно.
    assert [w["text"] for w in aligned] == ["Да,", "в", "пять"]
    assert aligned[0]["start"] == pytest.approx(0.20, abs=0.04)
    assert aligned[1]["start"] == pytest.approx(0.80, abs=0.04)
    assert aligned[2]["start"] == pytest.approx(1.00, abs=0.04)
    assert aligned[2]["end"] == pytest.approx(1.16, abs=0.04)


def test_ctc_forced_alignment_low_confidence_returns_empty():
    # Плоские/мусорные log_probs не должны выдавать ложные метки.
    vocab = [" ", "д", "а", "<blk>"]
    blank = 3
    log_probs = np.full((20, len(vocab)), -5.0, dtype=np.float32)
    log_probs[:, blank] = -0.01  # модель уверена, что везде тишина (blank)

    aligned = align_ctc_log_probs(
        text="Да да",
        log_probs=log_probs,
        vocab=vocab,
        blank_id=blank,
        frame_duration_sec=0.04,
    )
    assert aligned == []
