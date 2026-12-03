"""The PyQt window uses the classic shell (menu bar, header, visible tabs,
numbered sections) with the 2.0 pages as extra tabs. The 2.0 redesign drew a
sidebar and a mock macOS window inside the real one (issue #54)."""

import os
import sys
import threading
import types
from datetime import datetime

import pytest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtWidgets import QApplication, QFrame, QLabel, QTabWidget  # noqa: E402

sys.modules.setdefault("gigaam", types.SimpleNamespace(load_model=lambda *args, **kwargs: object()))
sys.modules.setdefault("yt_dlp", types.SimpleNamespace(YoutubeDL=object))

from src.gui import journal_mixin  # noqa: E402
from src.gui.app_qt import GigaTranscriberQtApp  # noqa: E402


@pytest.fixture
def window(monkeypatch, tmp_path):
    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path / "config"))
    app = QApplication.instance() or QApplication([])
    instance = GigaTranscriberQtApp()
    instance.show()
    app.processEvents()
    yield instance
    instance.close()


def test_classic_shell_has_menu_header_and_visible_tabs(window):
    assert window.menuBar().isVisible()
    assert window._title_label.isVisible() and window._btn_lang.isVisible() and window._btn_theme.isVisible()
    tabs = window.findChild(QTabWidget, "")
    assert window.tabs.tabBar().isVisible()
    assert [window.tabs.tabText(i) for i in range(window.tabs.count())] == [
        "Обработка", "Live", "LLM", "API", "Журнал", "Настройки",
    ]
    assert tabs is not None


def test_no_sidebar_or_mock_window_chrome(window):
    names = {w.objectName() for w in window.findChildren(QFrame) + window.findChildren(QLabel)}
    for gone in ("sidebar", "window_chrome", "window_dot", "window_title", "app_window", "processing_settings_panel"):
        assert gone not in names, gone
    assert window.centralWidget().layout().contentsMargins().left() > 0  # plain page margins, no inset frame


def test_processing_page_keeps_numbered_sections_and_result_stack(window):
    assert window.grp_files.title().startswith("1.")
    assert window.grp_formats.title().startswith("5.")
    assert window.btn_start.text() == "ЗАПУСТИТЬ ОБРАБОТКУ"
    assert window.processing_stack.currentWidget() is window._processing_start_page
    assert window.result_file_picker is not None and window.journal_table is not None


def test_theme_toggle_recolours_palette(window):
    before = window._theme
    window._btn_theme.click()
    assert window._theme != before
    window._btn_theme.click()
    assert window._theme == before


@pytest.mark.parametrize("with_entry", [False, True])
def test_technical_log_uses_available_height_as_window_grows(window, with_entry):
    window.tabs.setCurrentWidget(window._tab_pages["journal"])
    if with_entry:
        window._append_log("--- Обработка файла 1/1: example.wav ---")
    else:
        window._append_log("Technical information")
    original_text = window.log_text.toPlainText()

    window.resize(1100, 900)
    QApplication.processEvents()
    compact_height = window.log_text.viewport().height()
    window.resize(1100, 1200)
    QApplication.processEvents()
    expanded_height = window.log_text.viewport().height()

    assert expanded_height >= compact_height + 100
    assert expanded_height >= 12 * window.log_text.fontMetrics().lineSpacing()
    assert window.log_text.toPlainText() == original_text
    assert window.journal_table.isVisible() is with_entry
    assert window.journal_empty.isVisible() is not with_entry
    if not with_entry:
        assert expanded_height >= 4 * window.journal_empty.height()


@pytest.mark.parametrize(("language", "labels"), [
    ("ru", ("В обработке", "Готово", "Ошибка", "Отменено")),
    ("en", ("Processing", "Ready", "Error", "Cancelled")),
])
def test_journal_tracks_actual_processor_messages_and_filters(window, language, labels):
    window._lang = language
    window.tabs.setCurrentWidget(window._tab_pages["journal"])

    window.log("Файл 1 из 2: first.wav")
    window.log("Длительность записи: 00:01:13")
    assert window.journal_table.rowCount() == 1
    assert window.journal_table.item(0, 0).text() == "first.wav"
    assert window.journal_table.item(0, 1).text() == "00:01:13"
    assert window.journal_table.cellWidget(0, 2).findChild(QLabel, "journal_status_text").text() == labels[0]

    window.log("Готово за 10 сек (подготовка звука 1.0 с, распознавание 8.0 с)")
    assert window.journal_table.cellWidget(0, 2).findChild(QLabel, "journal_status_text").text() == labels[1]

    window.log("Файл 2 из 2: second.wav")
    window.log("Файл пропущен: second.wav")
    assert window.journal_table.cellWidget(1, 2).findChild(QLabel, "journal_status_text").text() == labels[2]
    window._log_file_failure("second.wav", "conversion failed")
    assert window.journal_table.rowCount() == 2
    assert window.journal_table.cellWidget(1, 2).findChild(QLabel, "journal_status_text").text() == labels[2]

    window.log("Файл 1 из 1: cancelled.wav")
    window.log("Обработка отменена пользователем")
    assert window.journal_table.rowCount() == 3
    assert window.journal_table.cellWidget(2, 2).findChild(QLabel, "journal_status_text").text() == labels[3]

    window._journal_filter_buttons["error"].click()
    assert window.journal_table.rowCount() == 1
    assert window.journal_table.item(0, 0).text() == "second.wav"
    window._journal_filter_buttons["all"].click()
    assert window.journal_table.rowCount() == 3


def test_log_timestamps_capture_emission_time_before_the_gui_handles_messages(window, monkeypatch, tmp_path):
    class Clock:
        current = datetime(2026, 12, 3, 10, 20, 30)

        @classmethod
        def now(cls):
            return cls.current

    monkeypatch.setattr(journal_mixin, "datetime", Clock)

    def emit_messages():
        window.signals.log_message.emit("Файл 1 из 1: queued.wav")
        window.signals.log_message.emit("Long operation started")

    thread = threading.Thread(target=emit_messages)
    thread.start()
    thread.join()
    Clock.current = datetime(2026, 12, 4, 10, 45, 30)
    QApplication.processEvents()
    window.signals.log_message.emit("Long operation finished")

    expected = (
        ">> [10:20:30] Файл 1 из 1: queued.wav\n"
        ">> [10:20:30] Long operation started\n"
        ">> [10:45:30] Long operation finished"
    )
    assert window.log_text.toPlainText() == expected
    assert window.journal_table.item(0, 3).text() == "03.12"

    destination = tmp_path / "log.txt"
    monkeypatch.setattr(journal_mixin.QFileDialog, "getSaveFileName", lambda *args: (str(destination), ""))
    window._save_log()
    assert destination.read_text(encoding="utf-8") == expected


def test_repeated_failures_before_processor_start_are_separate_events(window):
    window._log_file_failure("retry.wav", "cannot open file")
    window._log_file_failure("retry.wav", "cannot open file")

    assert window.journal_table.rowCount() == 2
    assert [window.journal_table.item(row, 0).text() for row in range(2)] == ["retry.wav", "retry.wav"]


def test_recoverable_error_followed_by_success_does_not_leave_the_file_failed(window):
    window.log("Файл 1 из 1: retry.wav")
    window.log("ERROR: temporary backend failure")
    window.log("Готово за 10 сек (подготовка звука 1.0 с, распознавание 8.0 с)")

    assert window.journal_table.rowCount() == 1
    assert window.journal_table.cellWidget(0, 2).findChild(QLabel, "journal_status_text").text() == "Готово"
