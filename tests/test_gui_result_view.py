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

    menu = window.btn_result_actions.menu()
    actions = [action for action in menu.actions() if not action.isSeparator()][2:]
    assert [action.text() for action in actions] == labels
    assert [action.toolTip() for action in actions] == saved_files
    window.processing_stack.setCurrentWidget(window._processing_result_page)
    window.resize(1009, 917)
    window.show()
    font = menu.font()
    font.setPointSize(14)
    menu.setFont(font)
    menu.popup(window.btn_result_actions.mapToGlobal(QPoint()))
    _flush_deletes()
    for action in actions:
        rect = menu.actionGeometry(action)
        assert menu.rect().contains(rect)
        assert rect.width() >= menu.fontMetrics().horizontalAdvance(action.text())
    menu.hide()
    opened = []
    from src.gui import result_view_mixin
    monkeypatch.setattr(result_view_mixin, "QDesktopServices", types.SimpleNamespace(
        openUrl=lambda url: opened.append(url.toLocalFile())
    ))
    for action in actions:
        action.trigger()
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


def _menu_action_for_data(button: QPushButton, data):
    menu = button.menu()
    assert menu is not None
    return next(action for action in menu.actions() if action.data() == data)


def test_transcript_scale_persists_after_restart_and_resets():
    """scaleAfterRestart(125) == 125 и resetScale() == 100 через UserSettings."""
    app = QApplication.instance() or QApplication([])

    def scale_after_restart(target_scale: int) -> int:
        first = GigaTranscriberQtApp()
        try:
            _menu_action_for_data(first.btn_result_scale, target_scale).trigger()
            assert first._transcript_scale_percent == target_scale
            first._save_ui_settings()
        finally:
            first.close()
            app.processEvents()

        second = GigaTranscriberQtApp()
        try:
            return second._transcript_scale_percent
        finally:
            second.close()
            app.processEvents()

    def reset_scale() -> int:
        inst = GigaTranscriberQtApp()
        try:
            _menu_action_for_data(inst.btn_live_scale, "reset").trigger()
            return inst._transcript_scale_percent
        finally:
            inst.close()
            app.processEvents()

    assert scale_after_restart(125) == 125
    assert reset_scale() == 100


def test_transcript_scale_affects_only_result_and_live_transcript_text(window, tmp_path):
    window._result_player = None
    txt = tmp_path / "sample.txt"
    timed = tmp_path / "sample_timecodes.txt"
    txt.write_text("Привет мир.", encoding="utf-8")
    timed.write_text("[00:00:00 - 00:00:02] Привет мир.", encoding="utf-8")
    window._populate_processing_result({
        "file_path": str(tmp_path / "sample.wav"),
        "media_duration": 2.0,
        "saved_files": [str(txt), str(timed)],
    })
    window.live_transcript.setPlainText("Живая расшифровка")
    window.resize(1280, 720)
    window.show()
    _flush_deletes()

    segment = window.result_transcript.findChild(QLabel, "result_segment")
    base_result_pt = segment.font().pointSizeF()
    base_live_pt = window.live_transcript.font().pointSizeF()
    base_title_pt = window.result_title.font().pointSizeF()
    base_button_pt = window.btn_back_to_processing.font().pointSizeF()
    base_log_pt = window.log_text.font().pointSizeF()

    # Все шаги присутствуют в меню «Аа» / «Aa» на обеих поверхностях.
    expected_steps = [85, 100, 115, 125, 150, 175, 200]
    for btn in (window.btn_result_scale, window.btn_live_scale):
        step_data = [a.data() for a in btn.menu().actions() if isinstance(a.data(), int)]
        assert step_data == expected_steps
        assert btn.text() == "Аа"

    window._lang = "en"
    window._apply_language()
    _flush_deletes()
    assert window.btn_result_scale.text() == "Aa"
    assert window.btn_live_scale.text() == "Aa"

    segment = window.result_transcript.findChild(QLabel, "result_segment")
    _menu_action_for_data(window.btn_result_scale, 150).trigger()
    _flush_deletes()

    # Смена масштаба обновляет размер текста на месте, без пересборки виджетов.
    assert window.result_transcript.findChild(QLabel, "result_segment") is segment
    assert segment.font().pointSizeF() == pytest.approx(base_result_pt * 1.5, rel=0.05)
    assert window.live_transcript.font().pointSizeF() == pytest.approx(base_live_pt * 1.5, rel=0.05)
    assert window.result_title.font().pointSizeF() == pytest.approx(base_title_pt)
    assert window.btn_back_to_processing.font().pointSizeF() == pytest.approx(base_button_pt)
    assert window.log_text.font().pointSizeF() == pytest.approx(base_log_pt)
    assert txt.read_text(encoding="utf-8") == "Привет мир."


def test_compact_result_and_live_headers_at_1280x720(window, tmp_path):
    """Замер при 1280×720: одна компактная строка управления, без повтора имени.

    Базовый замер до изменений (1280×720, ui_scale=0.85):
    - Result: область текста начиналась на y=194 px, первая реплика на y=225 px.
    - Live: поле live_transcript начиналось на y=232 px (viewport y=241 px).
    """
    window._result_player = None
    src = tmp_path / "meeting.wav"
    txt = tmp_path / "meeting.txt"
    timed = tmp_path / "meeting_timecodes.txt"
    txt.write_text("Привет мир.", encoding="utf-8")
    timed.write_text("[00:00:00 - 00:00:02] Привет мир.\n[00:00:02 - 00:00:05] Вторая фраза.", encoding="utf-8")
    record = {
        "file_path": str(src),
        "media_duration": 5.0,
        "file_size": 123_456,
        "saved_files": [str(txt), str(timed)],
    }
    window._last_processing_results = [record]
    window._show_processing_result()
    window.resize(1280, 720)
    window.show()
    _flush_deletes()

    result_page = window._processing_result_page
    # Имя файла не дублируется: при одном файле показан только result_title.
    assert window.result_title.isVisible() is True
    assert window.result_file_picker.isVisible() is False
    assert not hasattr(window, "result_media_name")

    # Подробности свернуты по умолчанию и раскрываются по клику.
    assert window.result_details_panel.isVisible() is False
    window.btn_result_details.click()
    _flush_deletes()
    assert window.result_details_panel.isVisible() is True
    assert str(src) in window.result_source_path.text()
    window.btn_result_details.click()
    _flush_deletes()
    assert window.result_details_panel.isVisible() is False

    # Одна компактная строка управления над областью текста; плеер — внизу без перекрытия.
    header_height = window.result_header_bar.height()
    scroll_top = window._result_transcript_scroll.mapTo(result_page, QPoint(0, 0)).y()
    first_segment = window.result_transcript.findChild(QLabel, "result_segment")
    first_segment_top = first_segment.mapTo(result_page, QPoint(0, 0)).y()
    scroll_bottom = scroll_top + window._result_transcript_scroll.height()
    player_top = window.result_player_panel.mapTo(result_page, QPoint(0, 0)).y()

    assert header_height <= window._px(38)
    assert scroll_top <= window._px(90)  # было 194 px
    assert first_segment_top <= window._px(120)  # было 225 px
    assert player_top >= scroll_bottom

    # При нескольких файлах виден только выпадающий список, без дублирования result_title.
    second_record = {
        "file_path": str(tmp_path / "second.wav"),
        "media_duration": 3.0,
        "saved_files": [str(txt), str(timed)],
    }
    window._last_processing_results = [record, second_record]
    window._show_processing_result()
    _flush_deletes()
    assert window.result_file_picker.isVisible() is True
    assert window.result_title.isVisible() is False

    # Live-вкладка: компактный верх, больше высоты для расшифровки и доступная кнопка «Аа».
    window.tabs.setCurrentWidget(window._tab_pages["live"])
    _flush_deletes()
    live_workspace = window._tab_pages["live"].widget()
    live_top = window.live_transcript.mapTo(live_workspace, QPoint(0, 0)).y()
    assert live_top <= window._px(130)  # было 232 px
    assert window.btn_live_scale.isVisible() is True


def test_narrow_window_at_200_percent_keeps_text_and_controls_usable(window, tmp_path):
    window._result_player = None
    src = tmp_path / "very_long_meeting_recording_name_2026_12_19_final.wav"
    txt = tmp_path / "very_long_meeting_recording_name_2026_12_19_final.txt"
    timed = tmp_path / "very_long_meeting_recording_name_2026_12_19_final_timecodes.txt"
    txt.write_text("Очень длинная расшифровка для узкого окна. " * 40, encoding="utf-8")
    timed.write_text(
        "\n".join(
            f"[00:00:{i:02d} - 00:00:{i + 1:02d}] Фраза {i}: длинный текст для проверки переноса."
            for i in range(40)
        ),
        encoding="utf-8",
    )
    window._last_processing_results = [{
        "file_path": str(src),
        "media_duration": 40.0,
        "saved_files": [str(txt), str(timed)],
    }]
    window._show_processing_result()
    window._set_transcript_scale(200)
    window.resize(window.minimumWidth(), window.minimumHeight())
    window.show()
    _flush_deletes()

    result_page = window._processing_result_page
    for button in (
        window.btn_result_details,
        window.btn_result_scale,
        window.btn_back_to_processing,
        window.btn_result_back,
        window.btn_result_play,
        window.btn_result_forward,
    ):
        pos = button.mapTo(result_page, QPoint(0, 0))
        assert button.isVisible()
        assert button.width() >= button.sizeHint().width()
        assert 0 <= pos.x() and pos.x() + button.width() <= result_page.width() + 2
        assert 0 <= pos.y() and pos.y() + button.height() <= result_page.height() + 2

    first_segment = window.result_transcript.findChild(QLabel, "result_segment")
    assert first_segment.height() >= first_segment.heightForWidth(first_segment.width())
    assert window._result_transcript_scroll.viewport().height() > 100
    assert window._result_transcript_scroll.verticalScrollBar().maximum() > 0


def test_transcript_scale_shortcuts_and_scroll_anchor_preservation(window):
    # Подготовим длинную расшифровку на экране результата и на вкладке Live.
    segments = [
        {
            "start": f"00:00:{index:02d}",
            "seconds": float(index),
            "speaker": "Спикер 1",
            "text": f"Абзац {index}: " + "Текст для проверки сохранения позиции чтения. " * 3,
        }
        for index in range(60)
    ]
    window._populate_result_transcript(segments, "")
    window.live_transcript.setPlainText(
        "\n".join(
            f"Строка {index}: " + "Текст в реальном времени для проверки якоря. " * 3
            for index in range(60)
        )
    )
    window.resize(1000, 680)
    window.show()
    _flush_deletes()

    # На стартовой странице «Обработка» сочетания масштаба не срабатывают.
    window.tabs.setCurrentWidget(window._tab_pages["processing"])
    window.processing_stack.setCurrentWidget(window._processing_start_page)
    _flush_deletes()
    QTest.keyClick(window, Qt.Key.Key_Equal, Qt.KeyboardModifier.ControlModifier)
    _flush_deletes()
    assert window._transcript_scale_percent == 100

    # На экране результата: прокрутим к 25-му сегменту и изменим масштаб клавишами.
    window.processing_stack.setCurrentWidget(window._processing_result_page)
    _flush_deletes()
    result_labels = [
        lbl for lbl in window.result_transcript.findChildren(QLabel)
        if lbl.objectName() == "result_segment"
    ]
    result_scroll = window._result_transcript_scroll.verticalScrollBar()
    seg25_y = result_labels[25].mapTo(window.result_transcript, QPoint(0, 0)).y()
    result_scroll.setValue(seg25_y + 4)
    _flush_deletes()

    def top_result_segment_index() -> int:
        value = result_scroll.value()
        for idx, lbl in enumerate(result_labels):
            top = lbl.mapTo(window.result_transcript, QPoint(0, 0)).y()
            if top + max(1, lbl.height()) > value:
                return idx
        return -1

    assert top_result_segment_index() == 25

    QTest.keyClick(window, Qt.Key.Key_Plus, Qt.KeyboardModifier.ControlModifier)
    assert window._transcript_scale_percent == 115
    QTest.keyClick(window, Qt.Key.Key_Equal, Qt.KeyboardModifier.ControlModifier)
    assert window._transcript_scale_percent == 125
    QTest.keyClick(window, Qt.Key.Key_Equal, Qt.KeyboardModifier.ControlModifier)
    assert window._transcript_scale_percent == 150
    _flush_deletes()
    assert top_result_segment_index() == 25

    QTest.keyClick(window, Qt.Key.Key_Minus, Qt.KeyboardModifier.ControlModifier)
    assert window._transcript_scale_percent == 125
    _flush_deletes()
    assert top_result_segment_index() == 25

    QTest.keyClick(window, Qt.Key.Key_0, Qt.KeyboardModifier.ControlModifier)
    assert window._transcript_scale_percent == 100
    _flush_deletes()
    assert top_result_segment_index() == 25

    # На вкладке Live: прокрутим к 25-му абзацу и проверим клавиши + сохранение якоря.
    window.tabs.setCurrentWidget(window._tab_pages["live"])
    window.live_transcript.setFocus()
    _flush_deletes()
    doc = window.live_transcript.document()
    blk25_top = int(doc.documentLayout().blockBoundingRect(doc.findBlockByNumber(25)).top())
    window.live_transcript.verticalScrollBar().setValue(blk25_top + 4)
    _flush_deletes()
    assert window.live_transcript.cursorForPosition(QPoint(0, 0)).blockNumber() == 25

    QTest.keyClick(window.live_transcript, Qt.Key.Key_Equal, Qt.KeyboardModifier.ControlModifier)
    QTest.keyClick(window.live_transcript, Qt.Key.Key_Plus, Qt.KeyboardModifier.ControlModifier)
    QTest.keyClick(window.live_transcript, Qt.Key.Key_Equal, Qt.KeyboardModifier.ControlModifier)
    _flush_deletes()
    assert window._transcript_scale_percent == 150
    assert window.live_transcript.cursorForPosition(QPoint(0, 0)).blockNumber() == 25

    QTest.keyClick(window.live_transcript, Qt.Key.Key_0, Qt.KeyboardModifier.ControlModifier)
    _flush_deletes()
    assert window._transcript_scale_percent == 100
    assert window.live_transcript.cursorForPosition(QPoint(0, 0)).blockNumber() == 25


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


class _FakeMediaPlayer:
    class State:
        def __init__(self, name):
            self.name = name

        def __str__(self):
            return self.name

    def __init__(self):
        self.calls = []
        self.source = ""
        self.position = 0
        self.rate = 1.0
        self._state = self.State("PausedState")
        self.positionChanged = _FakeSignal()
        self.durationChanged = _FakeSignal()
        self.playbackStateChanged = _FakeSignal()
        self.errorOccurred = _FakeSignal()
        self.mediaStatusChanged = _FakeSignal()

    def setSource(self, url):
        local = url.toLocalFile() if hasattr(url, "toLocalFile") else str(url)
        self.source = local
        self.calls.append(("setSource", local))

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
        self.rate = float(rate)
        self.calls.append(("setPlaybackRate", float(rate)))

    def playbackState(self):
        return self._state


def test_click_word_from_pause_without_timed_txt(window, tmp_path, monkeypatch):
    """Задачи 2 и 6: клик по второму «да» с паузы без _timecodes.txt → [setPosition(950), play()]."""
    import json

    from PyQt6.QtTest import QTest

    fixture = json.loads(
        (Path(__file__).resolve().parent / "fixtures" / "transcript_playback.json").read_text(encoding="utf-8")
    )
    emoji_case = fixture["cases"]["emoji_prefix_non_bmp"]
    audio_a = tmp_path / "dir_a" / "meeting.wav"
    audio_a.parent.mkdir()
    audio_a.write_bytes(b"RIFF....WAVE")
    plain_txt = audio_a.with_suffix(".txt")
    plain_txt.write_text("🎙 Да, да, в пять", encoding="utf-8")

    audio_missing = tmp_path / "dir_b" / "meeting.wav"  # намеренно не существует

    fake_player = _FakeMediaPlayer()
    window._result_player = fake_player
    window._result_audio_output = _FakeAudioOutput()
    fake_player.positionChanged.connect(window._sync_result_player_position)
    fake_player.durationChanged.connect(window._sync_result_player_duration)
    fake_player.playbackStateChanged.connect(window._sync_result_playback_state)
    fake_player.errorOccurred.connect(window._on_result_player_error)
    fake_player.mediaStatusChanged.connect(window._on_result_media_status_changed)

    record_a = {
        "file_path": str(audio_a),
        "media_duration": 3.0,
        "file_size": 12,
        "saved_files": [str(plain_txt)],  # только обычный TXT, без _timecodes.txt
        "utterances": emoji_case["utterances"],
    }
    record_missing = {
        "file_path": str(audio_missing),
        "media_duration": 2.0,
        "file_size": 0,
        "saved_files": [],
        "utterances": [{"transcription": "Без файла", "boundaries": (0.0, 2.0)}],
    }

    window.resize(1280, 720)
    window._last_processing_results = [record_a, record_missing]
    window._show_processing_result()
    window.show()
    _flush_deletes()

    # Дубликаты имён различаются по папке в выпадающем списке.
    assert window.result_file_picker.itemText(0) == "dir_a/meeting.wav"
    assert window.result_file_picker.itemText(1) == "dir_b/meeting.wav"

    view = window.result_transcript_view
    assert window.result_tabs.widget(0) is view
    assert view.timeline is not None
    assert view.timeline.has_word_timestamps

    # Клик мышью по второму «да» (word_index=1) в режиме паузы (с эмодзи-префиксом «🎙 »).
    fake_player.calls.clear()
    rect_second_da = view.word_rect(0, 1)
    assert not rect_second_da.isNull()
    QTest.mouseClick(view.viewport(), Qt.MouseButton.LeftButton, Qt.KeyboardModifier.NoModifier, rect_second_da.center())
    _flush_deletes()

    assert fake_player.calls == [("setPosition", 950), ("play",)]
    assert len(view.extraSelections()) == 1
    assert view.active_key == (0, 1)

    # Позиция плеера в паузе снимает подсветку.
    fake_player.positionChanged.emit(1150)
    assert view.active_key is None
    assert view.extraSelections() == []
    fake_player.positionChanged.emit(1800)
    assert view.active_key is None

    # Обычная перемотка слайдером/кнопкой не запускает воспроизведение принудительно.
    fake_player.pause()
    fake_player.calls.clear()
    window._seek_result_to(300)
    assert fake_player.calls == [("setPosition", 300)]
    assert fake_player.playbackState().name == "PausedState"

    # Выделение мышью (drag) не запускает воспроизведение.
    fake_player.calls.clear()
    r0 = view.word_rect(0, 0)
    r1 = view.word_rect(0, 1)
    QTest.mousePress(view.viewport(), Qt.MouseButton.LeftButton, Qt.KeyboardModifier.NoModifier, r0.center())
    QTest.mouseMove(view.viewport(), r1.center())
    QTest.mouseRelease(view.viewport(), Qt.MouseButton.LeftButton, Qt.KeyboardModifier.NoModifier, r1.center())
    _flush_deletes()
    assert not any(call[0] == "play" for call in fake_player.calls)

    # Переключение на недоступный файл останавливает и отвязывает прежний плеер.
    fake_player.play()
    fake_player.calls.clear()
    window.result_file_picker.setCurrentIndex(1)
    _flush_deletes()
    assert ("stop",) in fake_player.calls
    assert ("setSource", "") in fake_player.calls
    assert window.btn_result_play.text() == "▶"
    assert not window.btn_result_play.isEnabled()
    assert not view.mode_badge.isHidden()  # «По фрагментам» без меток слов

    # Клик при недоступном исходнике не запускает воспроизведение.
    fake_player.calls.clear()
    r_seg = view.word_rect(0, None)
    QTest.mouseClick(view.viewport(), Qt.MouseButton.LeftButton, Qt.KeyboardModifier.NoModifier, r_seg.center())
    _flush_deletes()
    assert not any(call[0] == "play" for call in fake_player.calls)


def test_live_finished_opens_result_player_and_handles_rollover_and_no_audio(window, tmp_path):
    """Задача 10 (PyQt): ревизии черновика, граница 1800 с в плеере и режим «Звук не сохранялся»."""
    from src.gui.live_transcript import LiveTranscriptPresenter
    from src.live.session import SessionResult
    from src.live.types import CaptureSource, TranscriptEvent

    # 1. Черновик обновляется по (event_id, revision), старая ревизия и повтор финала отбрасываются.
    presenter = LiveTranscriptPresenter()
    e_rev2 = TranscriptEvent("e1", 2, CaptureSource.MIC, 0, 16000, 0, "добрый день всем", "partial")
    e_rev1 = TranscriptEvent("e1", 1, CaptureSource.MIC, 0, 8000, 0, "доб", "partial")
    e_fin = TranscriptEvent("e1", 3, CaptureSource.MIC, 0, 16000, 0, "добрый день", "final")
    presenter.add_event(e_rev2)
    assert presenter.add_event(e_rev1) == ""
    assert presenter.add_event(e_fin) == "добрый день"
    assert presenter.add_event(e_fin) == ""

    # 2. Многочастная запись через границу 1800 с: переход на 1800950 мс открывает part2 на 950 мс.
    session_dir = tmp_path / "live_long"
    session_dir.mkdir()
    part1 = session_dir / "mic.flac"
    part2 = session_dir / "mic-002.flac"
    part1.write_bytes(b"fLaC1")
    part2.write_bytes(b"fLaC2")
    rate = 48_000
    boundary = 1800 * rate
    manifest = {
        "mic": {
            "rate": rate,
            "channels": 1,
            "frames": boundary + 60 * rate,
            "segments": [
                {
                    "path": str(part1),
                    "frames": boundary,
                    "start_ms": 0,
                    "end_ms": 1_800_000,
                    "spans": [{"session_start_sample": 0, "session_end_sample": boundary, "file_start_frame": 0, "frames": boundary}],
                },
                {
                    "path": str(part2),
                    "frames": 60 * rate,
                    "start_ms": 1_800_000,
                    "end_ms": 1_860_000,
                    "spans": [{"session_start_sample": boundary, "session_end_sample": boundary + 60 * rate, "file_start_frame": 0, "frames": 60 * rate}],
                },
            ],
        }
    }
    final_ev = TranscriptEvent(
        "e2", 1, CaptureSource.MIC, 1800 * 16000, 1802 * 16000, 0, "Да, да", "final",
        words=[
            {"text": "Да,", "start": 1800.1, "end": 1800.4},
            {"text": "да", "start": 1800.95, "end": 1801.2},
        ],
    )
    fake_player = _FakeMediaPlayer()
    window._result_player = fake_player
    window._result_audio_output = _FakeAudioOutput()

    long_result = SessionResult(
        session_dir=session_dir,
        recordings={CaptureSource.MIC: part1},
        exports=[],
        recording_files={"mic": [part1, part2]},
        recording_manifest=manifest,
        final_events=[final_ev],
    )
    window._on_live_finished(long_result)
    _flush_deletes()

    assert window.processing_stack.currentWidget() is window._processing_result_page
    fake_player.calls.clear()
    window._on_result_media_status_changed(types.SimpleNamespace(name="EndOfMedia"))
    assert fake_player.calls == [("setSource", str(part2)), ("play",)]
    window._seek_result_to(0)
    fake_player.calls.clear()
    window._on_transcript_word_activated(1_800_950, 0, 1)
    assert ("setSource", str(part2)) in fake_player.calls
    assert ("setPosition", 950) in fake_player.calls
    assert ("play",) in fake_player.calls
    # Позиция 950 мс во второй части отображается обратно на 1800950 мс всей сессии.
    window._sync_result_player_position(950)
    assert window.result_timeline.value() == 1_800_950
    assert window.result_transcript_view.active_key == (0, 1)

    # Если системный звук не записывался, не подставлять вместо него микрофон.
    window._active_processing_result["segment_sources"][0] = "system"
    fake_player.calls.clear()
    window._on_transcript_word_activated(1_800_950, 0, 1)
    assert fake_player.calls == [("pause",)]
    assert "нет записи" in window.result_player_status.text()
    window._result_live_manifest["mix"] = manifest["mic"]
    window._on_transcript_word_activated(1_800_950, 0, 1)
    assert ("play",) in fake_player.calls
    assert not window.result_player_status.text()

    # 3. Live без записи звука: текст доступен, перемотка выключена, подпись «Звук не сохранялся».
    no_audio_dir = tmp_path / "live_no_audio"
    no_audio_dir.mkdir()
    no_audio_txt = no_audio_dir / "transcript.txt"
    no_audio_txt.write_text("Только текст", encoding="utf-8")
    no_audio_result = SessionResult(
        session_dir=no_audio_dir,
        recordings={},
        exports=[no_audio_txt],
        recording_files={},
        recording_manifest={},
        final_events=[TranscriptEvent("e3", 1, CaptureSource.MIC, 0, 16000, 0, "Только текст", "final")],
    )
    window._on_live_finished(no_audio_result)
    _flush_deletes()
    assert not window.btn_result_play.isEnabled()
    assert not window.result_timeline.isEnabled()
    assert "Звук не сохранялся" in window.result_player_status.text()
    assert window._result_text == "Только текст"
    window._lang = "en"
    window._retranslate_result_page(False)
    assert "Audio was not recorded" in window.result_player_status.text()
