"""Страница результата обработки и передача транскриптов на вкладку LLM."""

import os
import sys
import types
from pathlib import Path

import pytest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtCore import QEvent, QPoint, QPointF, Qt  # noqa: E402
from PyQt6.QtGui import QWheelEvent  # noqa: E402
from PyQt6.QtTest import QTest  # noqa: E402
from PyQt6.QtWidgets import QAbstractScrollArea, QApplication, QLabel, QPushButton  # noqa: E402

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
    instance.close()
    app.processEvents()


def _flush_deletes():
    QApplication.sendPostedEvents(None, QEvent.Type.DeferredDelete.value)
    QApplication.processEvents()


def _segments(count):
    return [
        {"start": f"00:00:0{index}", "seconds": float(index), "speaker": "Спикер 1", "text": f"фраза {index}"}
        for index in range(count)
    ]


def test_repopulating_the_transcript_replaces_segment_rows(window):
    window._populate_result_transcript(_segments(5), "")
    _flush_deletes()
    window._populate_result_transcript(_segments(5), "")
    _flush_deletes()

    buttons = [b for b in window.result_transcript.findChildren(QPushButton) if b.objectName() == "text_button"]
    bodies = [label for label in window.result_transcript.findChildren(QLabel) if label.objectName() == "result_segment"]
    assert len(buttons) == 5
    assert len(bodies) == 5

    window._populate_result_transcript([], "текст без таймкодов")
    _flush_deletes()
    assert window.result_transcript.findChildren(QPushButton) == []
    assert [label.text() for label in window.result_transcript.findChildren(QLabel)] == ["текст без таймкодов"]


def test_result_tabs_scroll_long_documents_without_scrolling_the_whole_page(window, monkeypatch):
    window._populate_result_transcript([], "Short transcript")
    window.processing_stack.setCurrentWidget(window._processing_result_page)
    window.resize(1200, 1000)
    window.show()
    _flush_deletes()
    outer_scroll = window._tab_pages["processing"].verticalScrollBar()
    short_page_maximum = outer_scroll.maximum()

    segments = _segments(120)
    for segment in segments:
        segment["text"] = "Long wrapped transcript text. " * 12
    seeks = []
    monkeypatch.setattr(window, "_seek_result_to", seeks.append)
    window._populate_result_transcript(segments, "")
    long_document = "\n".join(f"Result line {index}" for index in range(500))
    for document in (window.result_srt, window.result_diarization, window.result_summary, window.result_json):
        document.setPlainText(long_document)
    _flush_deletes()

    for index in range(window.result_tabs.count()):
        window.result_tabs.setCurrentIndex(index)
        _flush_deletes()
        page = window.result_tabs.currentWidget()
        assert isinstance(page, QAbstractScrollArea)
        assert outer_scroll.maximum() <= short_page_maximum + 5
        assert page.verticalScrollBar().maximum() > 0
        outer_scroll.setValue(0)
        wheel = QWheelEvent(
            QPointF(20, 20), QPointF(20, 20), QPoint(), QPoint(0, -120),
            Qt.MouseButton.NoButton, Qt.KeyboardModifier.NoModifier,
            Qt.ScrollPhase.ScrollUpdate, False,
        )
        QApplication.sendEvent(page.viewport(), wheel)
        assert page.verticalScrollBar().value() > 0
        assert outer_scroll.value() == 0
        assert window.result_tabs.tabBar().isVisible()
        page.verticalScrollBar().setValue(0)
        page.setFocus()
        QTest.keyClick(page, Qt.Key.Key_PageDown)
        assert page.verticalScrollBar().value() > 0
        assert outer_scroll.value() == 0

    window.result_tabs.setCurrentIndex(0)
    first_time = window.result_transcript.findChild(QPushButton, "text_button")
    first_time.click()
    assert seeks == [0]
    first_segment = window.result_transcript.findChild(QLabel, "result_segment")
    assert first_segment.height() >= first_segment.heightForWidth(first_segment.width())


def test_long_plain_transcript_wraps_inside_a_scrollable_result(window):
    window._populate_result_transcript([], "Long unsegmented transcript. " * 300)
    window.processing_stack.setCurrentWidget(window._processing_result_page)
    window.resize(1000, 850)
    window.show()
    _flush_deletes()

    page = window.result_tabs.currentWidget()
    assert isinstance(page, QAbstractScrollArea)
    assert page.verticalScrollBar().maximum() > 0
    text = window.result_transcript.findChild(QLabel, "result_segment")
    assert text.height() >= text.heightForWidth(text.width())


def test_selecting_another_result_starts_the_transcript_at_the_top(window, tmp_path):
    records = []
    for name in ("first", "second"):
        timed = tmp_path / f"{name}_timecodes.txt"
        timed.write_text(
            "\n".join(f"[00:00:00 - 00:00:01] {name} segment {index}" for index in range(100)),
            encoding="utf-8",
        )
        records.append({"file_path": str(tmp_path / f"{name}.wav"), "saved_files": [str(timed)]})
    window._last_processing_results = records
    window._result_player = None
    window._show_processing_result()
    window.resize(1200, 1000)
    window.show()
    _flush_deletes()

    page = window.result_tabs.currentWidget()
    page.verticalScrollBar().setValue(page.verticalScrollBar().maximum() // 2)
    assert page.verticalScrollBar().value() > 0
    window.result_file_picker.setCurrentIndex(1)
    _flush_deletes()

    assert window.result_transcript.findChild(QLabel, "result_segment").text() == "second segment 0"
    assert page.verticalScrollBar().value() == 0


def test_result_preview_shows_speakers_from_the_diarized_timed_export(window, tmp_path):
    source = tmp_path / "meeting_diarize.wav"
    outputs = {
        "meeting_diarize_1.txt": "Привет. До встречи.",
        "meeting_diarize_1_timecodes.txt": "[00:00 - 00:01] Привет.\n[00:02 - 00:03] До встречи.",
        "meeting_diarize_1_diarize.txt": "[Спикер №1]\nПривет.\n\n[Спикер №2]\nДо встречи.",
        "meeting_diarize_1_diarize_timecodes.txt": (
            "[00:00 - 00:01] Спикер №1: Привет.\n"
            "[00:02 - 00:03] Спикер №2: До встречи."
        ),
    }
    saved_files = []
    for name, text in outputs.items():
        path = tmp_path / name
        path.write_text(text, encoding="utf-8")
        saved_files.append(str(path))

    window._populate_result_documents({"file_path": str(source), "saved_files": saved_files})
    _flush_deletes()

    badges = [
        label.text() for label in window.result_transcript.findChildren(QLabel)
        if label.objectName() == "speaker_badge"
    ]
    assert badges == ["Спикер №1", "Спикер №2"]
    assert window.result_diarization.toPlainText() == outputs["meeting_diarize_1_diarize.txt"]


def test_result_preview_keeps_plain_timestamps_without_diarization(window, tmp_path):
    source = tmp_path / "meeting_diarize.wav"
    text = tmp_path / "meeting_diarize.txt"
    timed = tmp_path / "meeting_diarize_timecodes.txt"
    text.write_text("Встреча в 12:30.", encoding="utf-8")
    timed.write_text("[00:00 - 00:01] Встреча в 12:30.", encoding="utf-8")

    window._populate_result_documents({
        "file_path": str(source),
        "saved_files": [str(text), str(timed)],
    })
    _flush_deletes()

    assert window._result_text == "Встреча в 12:30."
    assert not [
        label for label in window.result_transcript.findChildren(QLabel)
        if label.objectName() == "speaker_badge"
    ]
    assert [
        label.text() for label in window.result_transcript.findChildren(QLabel)
        if label.objectName() == "result_segment"
    ] == ["Встреча в 12:30."]


@pytest.mark.parametrize(("language", "labels"), [
    ("ru", ["TXT", "TXT: время", "TXT: спикеры", "TXT: спикеры + время"]),
    ("en", ["TXT", "TXT: time", "TXT: speakers", "TXT: speakers + time"]),
])
def test_result_export_actions_identify_each_saved_file(window, tmp_path, monkeypatch, language, labels):
    window._lang = language
    source = tmp_path / "meeting.wav"
    saved_files = []
    for name in ("meeting.txt", "meeting_timecodes.txt", "meeting_diarize.txt", "meeting_diarize_timecodes.txt"):
        path = tmp_path / name
        path.write_text("result", encoding="utf-8")
        saved_files.append(str(path))

    window._populate_result_documents({"file_path": str(source), "saved_files": saved_files})
    _flush_deletes()

    buttons = [
        window.result_actions_layout.itemAt(index).widget()
        for index in range(2, window.result_actions_layout.count())
    ]
    assert [button.text() for button in buttons] == labels
    assert [button.toolTip() for button in buttons] == saved_files
    window.processing_stack.setCurrentWidget(window._processing_result_page)
    window.resize(1009, 917)
    window.show()
    for button in buttons:
        font = button.font()
        font.setPointSize(14)
        button.setFont(font)
    _flush_deletes()
    assert all(button.width() >= button.sizeHint().width() for button in buttons)
    opened = []
    from src.gui import result_view_mixin
    monkeypatch.setattr(result_view_mixin, "QDesktopServices", types.SimpleNamespace(
        openUrl=lambda url: opened.append(url.toLocalFile())
    ))
    for button in buttons:
        button.click()
    assert opened == saved_files


def test_opening_transcripts_switches_to_the_llm_tab(window, tmp_path):
    transcript = tmp_path / "meeting.txt"
    transcript.write_text("текст", encoding="utf-8")
    window.tabs.setCurrentIndex(0)
    window.transcript_files_for_llm = []

    window.open_paths_from_system([str(transcript)])

    assert window.tabs.tabText(window.tabs.currentIndex()) == "LLM"
    assert window.llm_files_list.count() == 1


def test_finished_batch_lists_its_transcripts_on_the_llm_tab(window, tmp_path, monkeypatch):
    transcript = tmp_path / "meeting.txt"
    transcript.write_text("текст", encoding="utf-8")
    monkeypatch.setattr(window, "_show_completion_dialog", lambda *a, **k: None)
    window.transcript_files_for_llm = []
    window._refresh_llm_files_list()
    window._last_generated_transcript_files = [str(transcript)]

    window._on_processing_finished(True, "Готово")

    assert window.transcript_files_for_llm == [str(transcript)]
    assert window.llm_files_list.count() == 1
    assert window.llm_files_list.isHidden() is False


def test_pasted_text_and_transcript_file_get_separate_llm_results(window, tmp_path):
    transcript = tmp_path / "meeting.txt"
    transcript.write_text("текст встречи", encoding="utf-8")
    window.transcript_files_for_llm = [str(transcript)]
    window.txt_llm_transcript.setPlainText("вставленный вручную текст")
    window.llm_output_dir = ""

    inputs = window._collect_llm_inputs()
    saved = [
        path
        for entry in inputs
        for path in window._save_llm_result(entry, f"ответ для {entry['name']}", "summary", ["txt"])
    ]

    assert len(inputs) == 2
    assert len(set(saved)) == 2, saved
    assert len({Path(path).read_text(encoding="utf-8") for path in saved}) == 2


def test_tinyasr_result_displays_detected_languages_and_retranslates(window, tmp_path):
    window._result_player = None
    record = {"file_path": str(tmp_path / "mixed.wav"), "media_duration": 4,
              "language": "uk", "languages": ["uk", "ru"], "asr_language": "auto"}
    window._populate_processing_result(record)
    assert "Языки речи: UK, RU" in window.result_meta.text()
    assert '"asr_language": "auto"' in window.result_json.toPlainText()
    window._lang = "en"
    window._retranslate_result_page(False)
    assert "Speech languages: UK, RU" in window.result_meta.text()
