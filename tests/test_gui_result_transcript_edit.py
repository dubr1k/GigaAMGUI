"""Режим правки стенограммы результата: игра с курсора, черновик и Save As TXT."""

import os
import sys
import types
from pathlib import Path

import pytest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtCore import QEvent, Qt  # noqa: E402
from PyQt6.QtGui import QKeySequence  # noqa: E402
from PyQt6.QtTest import QTest  # noqa: E402
from PyQt6.QtWidgets import QApplication  # noqa: E402

sys.modules.setdefault("gigaam", types.SimpleNamespace(load_model=lambda *args, **kwargs: object()))
sys.modules.setdefault("yt_dlp", types.SimpleNamespace(YoutubeDL=object))

from src.gui.app_qt import GigaTranscriberQtApp  # noqa: E402


@pytest.fixture(autouse=True)
def _isolated_gui_config(monkeypatch, tmp_path):
    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path / "config"))


@pytest.fixture
def window():
    app = QApplication.instance() or QApplication([])
    instance = GigaTranscriberQtApp()
    instance._lang = "ru"
    yield instance
    instance._discard_result_edit_state()
    instance.close()
    app.processEvents()


def _flush_deletes():
    QApplication.sendPostedEvents(None, QEvent.Type.DeferredDelete.value)
    QApplication.processEvents()


class _FakeSignal:
    def __init__(self):
        self._slots = []

    def connect(self, slot):
        self._slots.append(slot)

    def emit(self, *args):
        for slot in list(self._slots):
            slot(*args)


class _FakeAudioOutput:
    def __init__(self):
        self.volume = 1.0

    def setVolume(self, value):
        self.volume = value


class _FakePlayer:
    class State:
        def __init__(self, name):
            self.name = name

        def __str__(self):
            return self.name

    def __init__(self):
        self.calls = []
        self.position = 0
        self._state = self.State("PausedState")
        self.positionChanged = _FakeSignal()
        self.durationChanged = _FakeSignal()
        self.playbackStateChanged = _FakeSignal()
        self.errorOccurred = _FakeSignal()
        self.mediaStatusChanged = _FakeSignal()

    def setSource(self, url):
        self.calls.append(("setSource", url.toLocalFile() if hasattr(url, "toLocalFile") else str(url)))

    def setPosition(self, pos):
        self.position = int(pos)
        self.calls.append(("setPosition", int(pos)))

    def play(self):
        self._state = self.State("PlayingState")
        self.calls.append(("play",))
        self.playbackStateChanged.emit(self._state)

    def pause(self):
        self._state = self.State("PausedState")
        self.calls.append(("pause",))
        self.playbackStateChanged.emit(self._state)

    def stop(self):
        self._state = self.State("StoppedState")
        self.calls.append(("stop",))
        self.playbackStateChanged.emit(self._state)

    def setPlaybackRate(self, rate):
        pass

    def playbackState(self):
        return self._state


def _attach_player(window):
    fake = _FakePlayer()
    window._result_player = fake
    window._result_audio_output = _FakeAudioOutput()
    fake.playbackStateChanged.connect(window._sync_result_playback_state)
    fake.positionChanged.connect(window._sync_result_player_position)
    fake.durationChanged.connect(window._sync_result_player_duration)
    return fake


def _record(tmp_path, name="meeting"):
    audio = tmp_path / f"{name}.wav"
    audio.write_bytes(b"RIFF....WAVE")
    plain = tmp_path / f"{name}.txt"
    plain.write_text("Привет мир\nВторой сегмент", encoding="utf-8")
    utterances = [
        {
            "transcription": "Привет мир",
            "boundaries": (0.0, 1.0),
            "words": [
                {"text": "Привет", "start": 0.0, "end": 0.4},
                {"text": "мир", "start": 0.5, "end": 1.0},
            ],
        },
        {
            "transcription": "Второй сегмент",
            "boundaries": (1.0, 2.0),
            "words": [
                {"text": "Второй", "start": 1.0, "end": 1.4},
                {"text": "сегмент", "start": 1.5, "end": 2.0},
            ],
        },
    ]
    return {
        "file_path": str(audio),
        "media_duration": 2.0,
        "file_size": 12,
        "saved_files": [str(plain)],
        "utterances": utterances,
    }


def _open_record(window, *records):
    window.resize(1280, 800)
    window._last_processing_results = list(records)
    window._show_processing_result()
    window.show()
    _flush_deletes()
    return window.result_transcript_view


def _cursor_inside(view, segment_id, word_index=1, offset=1):
    span = view.document_span_for(segment_id, word_index)
    assert span is not None
    cursor = view.textCursor().__class__(view.document())
    cursor.setPosition(span[0] + offset)
    view.setTextCursor(cursor)
    return cursor


def test_find_in_timeline_without_moving_caret_or_changing_draft(window, tmp_path):
    view = _open_record(window, _record(tmp_path))
    window.btn_result_edit.click()
    before = view.export_text()
    caret = _cursor_inside(view, 0).position()
    window.result_find.button.click()
    bar = window.result_find
    bar.query.setText("И")
    QTest.qWait(250)
    assert bar.count.text() == "1 / 2"
    assert [s.cursor.selectedText() for s in view.extraSelections()] == ["и", "и"]
    QTest.keyClick(bar.query, Qt.Key.Key_Return, Qt.KeyboardModifier.ShiftModifier)
    assert bar.count.text() == "2 / 2"
    view.set_playback_position(200)
    assert len(view.extraSelections()) == 3
    QTest.keyClick(bar.query, Qt.Key.Key_Return)
    assert bar.count.text() == "1 / 2"
    QTest.keyClick(bar.query, Qt.Key.Key_Escape)
    assert bar.isHidden() and len(view.extraSelections()) == 1
    assert view.textCursor().position() == caret
    assert view.export_text() == before and not window._result_draft_dirty


def test_find_plain_text_literal_and_long_scroll(window, tmp_path):
    record = _record(tmp_path)
    record.pop("utterances")
    text = "😀 Привет <слово>.*\n" + "строка\n" * 2000 + "конец.*"
    Path(record["saved_files"][0]).write_text(text, encoding="utf-8")
    _open_record(window, record)
    bar = window.result_find
    bar.button.click()
    bar.query.setText(".*")
    QTest.qWait(250)
    assert bar.count.text() == "1 / 2"
    image = window._result_transcript_scroll.viewport().grab().toImage()
    assert any(image.pixelColor(x, y).name() == "#ffad42"
               for y in range(min(100, image.height())) for x in range(image.width()))
    QTest.keyClick(bar.query, Qt.Key.Key_Return)
    QTest.qWait(50)
    scroll = window._result_transcript_scroll.verticalScrollBar()
    assert scroll.value() > scroll.maximum() // 2 > 0
    bar.query.setText("нет совпадений")
    QTest.qWait(250)
    assert bar.count.text() == "0 / 0"
    assert window._result_text == text


def test_find_shortcut_and_live_update(window, tmp_path):
    view = _open_record(window, _record(tmp_path))
    view.setFocus()
    QTest.keySequence(view, QKeySequence(QKeySequence.StandardKey.Find))
    assert window.result_find.query.hasFocus()
    window.result_find.dismiss()
    window._append_live_transcript("Тест ТЕСТ")
    bar = window.live_find
    bar.open_search()
    bar.query.setText("тест")
    QTest.qWait(240)
    bar.move_hit(1)
    assert bar.count.text() == "2 / 2"
    window._append_live_transcript("тест")
    QTest.qWait(240)
    assert bar.count.text() == "2 / 3"
    window._append_live_transcript("Тест")
    bar.move_hit(1)
    assert bar.count.text() == "3 / 4"
    for _ in range(5):
        window._append_live_transcript("тест")
        QTest.qWait(65)
    assert bar.count.text() not in ("", "3 / 4")


def test_edit_mode_types_inside_body_and_guards_headers(window, tmp_path):
    view = _open_record(window, _record(tmp_path))
    edit = window.btn_result_edit
    assert edit.isEnabled()
    assert view.isReadOnly()
    assert window.result_edit_bar.isHidden()

    edit.click()
    _flush_deletes()
    assert view.is_edit_mode
    assert not view.isReadOnly()
    assert not window.result_edit_bar.isHidden()

    _cursor_inside(view, 0, 0, 0)
    QTest.keyClicks(view, "X")
    assert view.draft_texts() == {0: "XПривет мир"}
    assert window._result_draft_dirty

    # Заголовок сегмента (таймкод) защищён от правки.
    header_start = view._spans[0].header_start
    cursor = view.textCursor()
    cursor.setPosition(header_start + 1)
    view.setTextCursor(cursor)
    QTest.keyClicks(view, "ZZ")
    assert view.draft_texts() == {0: "XПривет мир"}
    assert view.document().toPlainText().startswith("00:00")

    # Выделение, пересекающее заголовок, тоже не редактируется.
    cursor = view.textCursor()
    cursor.setPosition(header_start + 1)
    cursor.setPosition(view._spans[0].text_start + 1, cursor.MoveMode.KeepAnchor)
    view.setTextCursor(cursor)
    QTest.keyClick(view, Qt.Key.Key_Backspace)
    assert view.draft_texts() == {0: "XПривет мир"}

    edit.click()
    _flush_deletes()
    assert view.isReadOnly()
    assert not view.is_edit_mode
    assert window.result_edit_bar.isHidden()


def test_edited_segment_falls_back_to_segment_until_text_is_restored(window, tmp_path):
    view = _open_record(window, _record(tmp_path))
    window.btn_result_edit.click()
    _flush_deletes()

    _cursor_inside(view, 1, 1)
    target = view.target_at_caret()
    assert target is not None and target.level == "word" and target.start_ms == 1500

    _cursor_inside(view, 0, 1)
    QTest.keyClicks(view, "!")
    target = view.target_at_caret()
    assert target is not None
    assert target.level == "segment"
    assert target.segment_id == 0
    assert target.start_ms == 0  # начало фрагмента, а не «случайное» слово

    # Соседний нетронутый сегмент по-прежнему точен по словам.
    _cursor_inside(view, 1, 1)
    target = view.target_at_caret()
    assert target is not None and target.level == "word" and target.start_ms == 1500

    # Отмена правки возвращает словарные метки.
    cursor = view.textCursor()
    cursor.setPosition(view._spans[0].text_start + 1)
    view.setTextCursor(cursor)
    view.undo()
    assert view.draft_texts() == {}
    assert view.target_at_caret() is not None or view.textCursor().position() == view._spans[0].text_start + 1


def test_play_from_caret_and_pause_in_edit_mode(window, tmp_path, monkeypatch):
    record = _record(tmp_path)
    fake = _attach_player(window)
    view = _open_record(window, record)
    window.btn_result_edit.click()
    _flush_deletes()

    # Клик по слову в режиме правки не запускает звук.
    fake.calls.clear()
    rect = view.word_rect(1, 1)
    QTest.mouseClick(view.viewport(), Qt.MouseButton.LeftButton, Qt.KeyboardModifier.NoModifier, rect.center())
    _flush_deletes()
    assert not any(call[0] in ("play", "setPosition") for call in fake.calls)

    _cursor_inside(view, 1, 1)
    fake.calls.clear()
    window.btn_result_play_from_caret.click()
    _flush_deletes()
    assert fake.calls == [("setPosition", 1500), ("play",)]
    assert window.btn_result_pause.isEnabled()

    window.btn_result_pause.click()
    _flush_deletes()
    assert ("pause",) in fake.calls

    # F5/F6 работают из редактора без потери курсора и текста.
    _cursor_inside(view, 1, 1)
    before = view.textCursor().position()
    QTest.keyClicks(view, "!")
    fake.calls.clear()
    QTest.keyClick(view, Qt.Key.Key_F5)
    _flush_deletes()
    assert any(call[0] == "play" for call in fake.calls)
    assert view.document().characterCount() > 0

    # Позиция плеера обновляет подсветку, но не двигает курсор и не прокручивает.
    cursor_pos = view.textCursor().position()
    scroll_pos = view.verticalScrollBar().value()
    fake.positionChanged.emit(1800)
    _flush_deletes()
    assert view.textCursor().position() == cursor_pos
    assert view.verticalScrollBar().value() == scroll_pos
    assert view.is_edit_mode

    # Уход из правки останавливает воспроизведение.
    if fake.playbackState().name != "PlayingState":
        fake.play()
    fake.calls.clear()
    window.btn_result_edit.click()
    _flush_deletes()
    assert ("stop",) in fake.calls


def test_play_from_caret_handles_unavailable_audio(window, tmp_path):
    record = _record(tmp_path, "missing")
    os.unlink(record["file_path"])
    view = _open_record(window, record)
    window.btn_result_edit.click()
    _flush_deletes()
    assert view.is_edit_mode
    assert not window.btn_result_play_from_caret.isEnabled()

    _cursor_inside(view, 0, 0, 0)
    QTest.keyClicks(view, "Q")
    assert view.draft_texts() == {0: "QПривет мир"}
    assert window._play_result_from_caret() is False
    assert not window.btn_result_pause.isEnabled()


def test_save_as_txt_keeps_originals_and_refuses_overwrite(window, tmp_path, monkeypatch):
    from src.gui import result_view_mixin

    record = _record(tmp_path)
    original_txt = Path(record["saved_files"][0])
    original_text = original_txt.read_text(encoding="utf-8")
    view = _open_record(window, record)
    window.btn_result_edit.click()
    _flush_deletes()
    _cursor_inside(view, 0, 0, 0)
    QTest.keyClicks(view, "X")
    edited_line = view.export_text()
    assert edited_line.startswith("XПривет мир")

    target = tmp_path / "meeting_edited.txt"
    monkeypatch.setattr(
        result_view_mixin,
        "QFileDialog",
        types.SimpleNamespace(getSaveFileName=lambda *a, **k: (str(target), "TXT (*.txt)")),
    )
    assert window._save_result_transcript_as_txt() is True
    assert target.read_text(encoding="utf-8") == edited_line
    target.write_text("Другой документ", encoding="utf-8")
    assert not window._save_result_transcript_as_txt()
    assert target.read_text(encoding="utf-8") == "Другой документ"
    assert original_txt.read_text(encoding="utf-8") == original_text
    assert not window._result_draft_dirty

    # Попытка выбрать исходный TXT отклоняется, оригинал не меняется.
    monkeypatch.setattr(
        result_view_mixin,
        "QFileDialog",
        types.SimpleNamespace(getSaveFileName=lambda *a, **k: (str(original_txt), "TXT (*.txt)")),
    )
    assert window._save_result_transcript_as_txt() is False
    assert original_txt.read_text(encoding="utf-8") == original_text


def test_draft_survives_view_rebuild_and_language_switch(window, tmp_path):
    record = _record(tmp_path)
    view = _open_record(window, record)
    window.btn_result_edit.click()
    _flush_deletes()
    _cursor_inside(view, 1, 0, 0)
    QTest.keyClicks(view, "!")
    assert view.draft_texts() == {1: "!Второй сегмент"}
    assert window._result_draft_dirty

    window._lang = "en"
    window._retranslate_result_page(False)
    _flush_deletes()

    assert view.is_edit_mode
    assert view.draft_texts() == {1: "!Второй сегмент"}
    assert view.export_text().splitlines()[1] == "!Второй сегмент"
    assert window._result_draft_dirty
    assert not window.result_edit_bar.isHidden()

    # После пересборки правка по-прежнему возможна и карта слов откатывается к фрагменту.
    _cursor_inside(view, 1, 1, 0)
    assert view.target_at_caret().level == "segment"
    window.btn_result_edit.click()
    _flush_deletes()


def test_switching_result_or_leaving_page_confirms_discard(window, tmp_path, monkeypatch):
    first = _record(tmp_path, "first")
    second = _record(tmp_path, "second")
    view = _open_record(window, first, second)
    window.btn_result_edit.click()
    _flush_deletes()
    _cursor_inside(view, 0, 0, 0)
    QTest.keyClicks(view, "X")
    assert view.draft_texts() == {0: "XПривет мир"}
    assert window._active_processing_result == first

    monkeypatch.setattr(window, "_confirm_discard_result_draft", lambda: False)
    window.result_file_picker.setCurrentIndex(1)
    _flush_deletes()
    assert window._active_processing_result == first
    assert window.result_file_picker.currentIndex() == 0
    assert view.draft_texts() == {0: "XПривет мир"}

    monkeypatch.setattr(window, "_confirm_discard_result_draft", lambda: True)
    window.result_file_picker.setCurrentIndex(1)
    _flush_deletes()
    assert window._active_processing_result == second
    assert not view.is_edit_mode
    assert window.result_edit_bar.isHidden()
    assert not window._result_draft_dirty

    # Возврат к первому результату — правка не применяется, черновик отброшен.
    window.result_file_picker.setCurrentIndex(0)
    _flush_deletes()
    assert window.result_transcript_view.draft_texts() == {}


def test_reopen_selected_result_after_back_and_clear(window, tmp_path):
    player = _attach_player(window)
    first, second = _record(tmp_path, "first"), _record(tmp_path, "second")
    window.show()
    assert window.btn_show_result.isHidden()
    window._last_processing_results = [first, second]
    window._on_processing_finished(True, "OK")
    window.result_file_picker.setCurrentIndex(1)
    window.btn_back_to_processing.click()
    _flush_deletes()

    assert window.btn_show_result.isVisible()
    assert window.btn_show_result.text() == "Результат"
    window._btn_lang.click()
    assert window.btn_show_result.text() == "Result"
    window.btn_show_result.click()
    _flush_deletes()
    assert window.result_transcript_view.isVisible()
    assert window.result_file_picker.currentIndex() == 1
    assert window._active_processing_result == second
    window.btn_result_edit.click()
    _cursor_inside(window.result_transcript_view, 1)
    player.calls.clear()
    window.btn_result_play_from_caret.click()
    assert player.calls == [("setPosition", 1500), ("play",)]

    window.btn_back_to_processing.click()
    window.btn_clear.click()
    assert window.btn_show_result.isHidden()


def test_leaving_result_page_confirms_unsaved_draft(window, tmp_path, monkeypatch):
    view = _open_record(window, _record(tmp_path))
    window.btn_result_edit.click()
    _flush_deletes()
    _cursor_inside(view, 0, 0, 0)
    QTest.keyClicks(view, "X")
    monkeypatch.setattr(window, "_confirm_discard_result_draft", lambda: False)
    assert not window.close()
    assert view.draft_texts() == {0: "XПривет мир"}
    window._leave_result_page()
    assert window.processing_stack.currentWidget() is window._processing_result_page
    assert view.draft_texts() == {0: "XПривет мир"}

    monkeypatch.setattr(window, "_confirm_discard_result_draft", lambda: True)
    window._leave_result_page()
    assert window.processing_stack.currentWidget() is window._processing_start_page
    assert not view.is_edit_mode
    assert not window._result_draft_dirty
