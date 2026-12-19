from src.core.asr.token_timestamps import tokens_to_words


def test_sentencepiece_tokens_become_monotonic_words():
    assert tokens_to_words(
        [" привет", " мир", "!"],
        [0.04, 0.44, 0.72],
        duration=1.0,
    ) == [
        {"text": "привет", "start": 0.04, "end": 0.44},
        {"text": "мир!", "start": 0.44, "end": 0.76},
    ]


def test_underscore_marker_and_continuation_pieces_form_words():
    assert tokens_to_words(
        ["▁провер", "ка", "▁свя", "зи"],
        [0.0, 0.08, 0.24, 0.32],
        duration=0.6,
    ) == [
        {"text": "проверка", "start": 0.0, "end": 0.24},
        {"text": "связи", "start": 0.24, "end": 0.36},
    ]


def test_punctuation_does_not_create_a_separate_word():
    assert tokens_to_words(
        [" тест", ",", " снова", "."],
        [0.1, 0.2, 0.5, 0.8],
        duration=1.0,
    ) == [
        {"text": "тест,", "start": 0.1, "end": 0.5},
        {"text": "снова.", "start": 0.5, "end": 0.84},
    ]


def test_missing_or_mismatched_timestamps_return_none():
    assert tokens_to_words([" тест"], None, duration=1.0) is None
    assert tokens_to_words([" тест"], [], duration=1.0) is None
    assert tokens_to_words([" тест", " два"], [0.1], duration=1.0) is None


def test_timestamps_are_clamped_and_kept_monotonic():
    assert tokens_to_words(
        [" первый", " второй"],
        [-0.2, -0.4],
        duration=0.3,
    ) == [
        {"text": "первый", "start": 0.0, "end": 0.0},
        {"text": "второй", "start": 0.0, "end": 0.04},
    ]


def test_empty_tokens_are_ignored_without_losing_timestamp_alignment():
    assert tokens_to_words(
        [" первый", "", " второй"],
        [0.1, 0.2, 0.4],
        duration=0.8,
    ) == [
        {"text": "первый", "start": 0.1, "end": 0.4},
        {"text": "второй", "start": 0.4, "end": 0.44},
    ]


def test_ctc_character_tokens_use_standalone_spaces_as_word_boundaries():
    assert tokens_to_words(
        ["в", "с", "е", " ", "т", "у", "т"],
        [0.1, 0.14, 0.18, 0.22, 0.3, 0.34, 0.38],
        duration=0.6,
    ) == [
        {"text": "все", "start": 0.1, "end": 0.3},
        {"text": "тут", "start": 0.3, "end": 0.42},
    ]


def test_standalone_sentencepiece_boundary_preserves_word_onset_and_caps_long_pause():
    # Multilingual v2 выдаёт отдельный «▁» у начала слова, а подслово позже на 120–160 мс.
    words = tokens_to_words(
        ["Да", "▁", "да", "▁", "в", "▁", "пять"],
        [0.46, 0.95, 1.11, 2.10, 2.22, 2.26, 2.40],
        duration=2.6,
        emission_lag_seconds=0.16,
    )
    assert words is not None
    # Первое слово компенсируется по lag (0.46 - 0.16 = 0.30).
    assert words[0]["text"] == "Да"
    assert words[0]["start"] == 0.3
    # Второе «да» берёт время от «▁» (0.95), а пауза до «в» (2.10 - 1.11 = 0.99 с > 0.5 с) не растягивает конец.
    assert words[1]["text"] == "да"
    assert words[1]["start"] == 0.95
    assert words[1]["end"] < 1.5
    assert words[2]["text"] == "в"
    assert words[2]["start"] == 2.1
    assert words[3]["text"] == "пять"
    assert words[3]["start"] == 2.26
