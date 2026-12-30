"""Реальные кнопки, жизненный цикл и отдельный рабочий процесс PyQt."""
import os
import time

import pytest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtCore import Qt  # noqa: E402
from PyQt6.QtGui import QDesktopServices, QFont, QTextFormat, QTextListFormat  # noqa: E402
from PyQt6.QtTest import QTest  # noqa: E402
from PyQt6.QtWidgets import QApplication, QMessageBox  # noqa: E402

from src.gui.app_qt import GigaTranscriberQtApp  # noqa: E402


@pytest.fixture
def window(monkeypatch, tmp_path):
    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path / "config"))
    monkeypatch.setenv("HOME", str(tmp_path))
    app = QApplication.instance() or QApplication([])
    instance = GigaTranscriberQtApp()
    instance._lang = "ru"
    instance._apply_language()
    yield instance
    instance._update_state = {}
    instance.close()
    app.processEvents()


def _wait(task):
    deadline = time.monotonic() + 15
    while task.command and time.monotonic() < deadline:
        QApplication.processEvents()
        time.sleep(0.01)
    assert not task.command


def test_isolated_worker_reads_local_status_and_list(window):
    window._start_update_service()
    _wait(window._update_task)
    assert window._update_state["current"]
    assert window.update_mode_combo.currentData() == "manual"
    assert window.update_mode_combo.count() == 2  # исходники не перезаписываются
    window._show_tab("settings")
    window.settings_categories.setCurrentIndex(1)
    _wait(window._library_task)
    assert window.settings_categories.currentIndex() == 1
    assert window.library_combo.findData("onnx:multilingual_v2_rnnt") >= 0
    assert window.library_combo.findData("tinyasr") >= 0
    window._act_model_downloads.trigger()
    _wait(window._library_task)
    assert window.library_combo.count() > 5


def test_install_failure_reenables_application_and_allows_later_quit(window, monkeypatch):
    monkeypatch.setattr(window._update_task, "start", lambda _: None)
    window._update_result(dict(available=True, version="3.5.0", ready=True, can_install=True, mode="install"))
    assert window._try_update_on_quit()
    assert not window.isEnabled()
    window._update_error("Не хватает места / Not enough disk space")
    assert window.isEnabled() and not window._try_update_on_quit()
    assert "Не хватает места" in window.update_status_label.text()
    window._toggle_language()
    assert "Not enough disk space" in window.update_status_label.text()


def test_rollback_allows_manual_retry_and_explains_why(window, monkeypatch):
    monkeypatch.setattr(window._update_task, "start", lambda _: None)
    window._update_result(dict(available=True, version="3.5.0", ready=True, can_install=True,
                               mode="install", skipped=True, install_incomplete=True))
    assert not window._try_update_on_quit()
    assert not window.update_install_button.isHidden()
    assert "не завершилась" in window.update_status_label.text()
    window._toggle_language()
    assert "did not finish" in window.update_status_label.text()


def test_update_menu_selection_skip_and_language(window, monkeypatch):
    commands = []
    monkeypatch.setattr(window._update_task, "start", commands.append)
    window._act_check_updates.trigger()
    assert window.settings_categories.currentIndex() == 0
    assert commands[-1]["command"] == "update_check"
    window._update_result({"current": "3.4.0", "version": "3.5.0", "available": True, "can_install": True,
                           "mode": "notify", "size": 115000, "notes": "<a href='invalid'>test</a>"})
    assert window.update_mode_combo.count() == 4
    assert not window.update_download_button.isHidden()
    assert window.update_install_button.isHidden()
    window.update_skip_button.click()
    assert commands[-1]["command"] == "update_skip" and commands[-1]["version"] == "3.5.0"
    window._toggle_language()
    assert "3.5.0" in window.update_status_label.text()
    assert "Download" in window.update_download_button.text()
    assert "Update" in window._act_check_updates.text()


def _click_note(view, text):
    cursor = view.document().find(text)
    assert not cursor.isNull()
    cursor.setPosition(cursor.selectionStart() + 1)
    QTest.mouseClick(view.viewport(), Qt.MouseButton.LeftButton, pos=view.cursorRect(cursor).center())
    QApplication.processEvents()


@pytest.mark.parametrize("wide_font", [False, True])
def test_update_notes_markdown_navigation_and_compact_layout(window, monkeypatch, wide_font):
    monkeypatch.setattr(window._update_task, "start", lambda _: None)
    window.resize(window.minimumSize())
    window.show()
    window._act_check_updates.trigger()
    QApplication.processEvents()
    if wide_font:
        # В Windows с запасным шрифтом кириллица занимает полную ширину кегля.
        for button in (window.update_check_button, window.update_install_button, window.update_skip_button):
            mean = button.fontMetrics().horizontalAdvance(button.text()) / len(button.text())
            font = button.font()
            font.setLetterSpacing(QFont.SpacingType.AbsoluteSpacing, max(0, window._px(13) - mean))
            button.setFont(font)
    filename = "package-" + "x" * 140 + ".zip"
    notes = (
        "# Release\n\n[Русский](#русский) · [English](#english)\n\n## Русский\n\n"
        "1. **Очень *важно***\n2. Далее\n\n- Пункт\n\n> Пример\n\n"
        f"```sh\ninstall {filename}\n```\n\n"
        f"| OS | Package |\n|---|---|\n| Linux | `{filename}` |\n\n"
        + "Подробности.\n\n" * 30 + "## English\n\n" + "More details.\n\n" * 30
    )
    window._update_result(dict(available=True, version="5.0", ready=True, can_install=True, notes=notes))
    QApplication.processEvents()
    QApplication.processEvents()
    view = window.update_notes
    doc = view.document()
    assert doc.begin().blockFormat().headingLevel() == 1
    emphasis = doc.find("важно").charFormat()
    assert emphasis.fontWeight() >= QFont.Weight.Bold and emphasis.fontItalic()
    assert doc.find("Далее").currentList().format().style() == QTextListFormat.Style.ListDecimal
    assert doc.find("Пункт").currentList().format().style() == QTextListFormat.Style.ListDisc
    assert doc.find("Пример").blockFormat().intProperty(QTextFormat.Property.BlockQuoteLevel) == 1
    assert doc.find("Linux").currentTable().columns() == 2
    assert doc.find("install").block().layout().lineCount() > 1
    assert view.horizontalScrollBar().maximum() == 0
    page = window.settings_categories.currentWidget()
    assert page.horizontalScrollBar().maximum() == 0, (
        page.viewport().size(), page.widget().minimumSizeHint(), window.update_box.minimumSizeHint()
    )
    for widget in (window.update_check_button, window.update_install_button, window.update_skip_button, view):
        assert widget.isEnabled() and widget.visibleRegion().boundingRect().contains(widget.rect())

    _click_note(view, "Русский")
    ru = view.verticalScrollBar().value()
    view.verticalScrollBar().setValue(0)
    _click_note(view, "English")
    en = view.verticalScrollBar().value()
    assert en > ru > 0
    assert view.viewport().rect().intersects(view.cursorRect(doc.find("More details")))
    window._toggle_language()
    assert view.verticalScrollBar().value() == en
    link = doc.find("English").charFormat().foreground()
    window._toggle_theme()
    assert doc.find("English").charFormat().foreground() != link
    view.selectAll()
    assert filename in view.textCursor().selectedText()

    window._update_task.command = "update_download"
    window._render_update()
    QApplication.processEvents()
    cancel = window.update_cancel_button
    assert cancel.isEnabled() and cancel.visibleRegion().boundingRect().contains(cancel.rect())
    cancel.click()
    assert not window._update_task.command and window.update_install_button.isVisible()


def test_update_notes_no_html_or_resources_and_only_explicit_https(window, monkeypatch):
    opened, resources = [], []
    view = window.update_notes
    monkeypatch.setattr(QDesktopServices, "openUrl", lambda url: opened.append(url.toString()))
    monkeypatch.setattr(type(view), "loadResource", lambda self, kind, url: resources.append(url))
    window.show()
    window._go_to_updates()
    notes = (
        "[Website](https://example.org/release) [Local](file:///invalid) [Unsafe](javascript:void) "
        "[Relative](//example.org/page) [HTTP](http://example.org/)\n\n"
        "<a href='https://example.org/hidden'>raw</a>\n\n"
        "![local alt](file:///invalid.png) ![remote alt](https://example.org/invalid.png)"
    )
    window._update_result(dict(available=True, version="5.0", notes=notes))
    QApplication.processEvents()
    view.grab()
    assert not resources and not opened
    assert "<a href=" in view.toPlainText()
    assert "local alt remote alt" in view.toPlainText()
    for label in ("Local", "Unsafe", "Relative", "HTTP", "raw"):
        assert not view.document().find(label).charFormat().isAnchor()
        _click_note(view, label)
    assert not opened
    _click_note(view, "Website")
    assert opened == ["https://example.org/release"]


def test_update_notes_clear_stale_content_and_preserve_plain_text(window):
    view = window.update_notes
    state = dict(available=True, version="5.0", notes="First fix\nSecond fix")
    window._update_result(state)
    assert not view.isHidden() and view.toPlainText() == state["notes"]
    window._update_result({**state, "notes": " \n\t"})
    assert view.isHidden() and view.document().isEmpty()
    window._update_result(state)
    window._update_result({**state, "available": False})
    assert view.isHidden() and view.document().isEmpty()


def test_no_auto_install_while_busy_or_after_skip(window, monkeypatch):
    commands = []
    monkeypatch.setattr(window._update_task, "start", commands.append)
    monkeypatch.setattr(QMessageBox, "information", lambda *_: None)
    offer = dict(current="3.3.0", available=True, ready=True, can_install=True, version="3.4.0", mode="install")
    window._update_result(offer)
    window.is_processing = True
    window.update_install_button.click()
    assert not window._try_update_on_quit() and not commands
    window.is_processing = False
    window._update_result({**offer, "skipped": True})
    assert not window._try_update_on_quit()
    window._update_result(offer)
    assert window._try_update_on_quit()
    assert commands[-1]["command"] == "update_install"
    window.setEnabled(True)


def test_library_uses_saved_directory_and_excludes_auxiliary_models(window, monkeypatch):
    calls = []
    monkeypatch.setattr(window._library_task, "start", calls.append)
    window._library_result({"directory": "/examples/SSD", "models": [
        {"id": "onnx:silero", "title": "Silero", "state": "local", "path": "/examples/SSD/onnx"},
        {"id": "onnx:v4_rnnt", "title": "ONNX", "state": "partial", "mb": 245},
        {"id": "tinyasr", "title": "TinyASR", "state": "bundled"},
    ]})
    assert window.library_activate_button.isHidden()
    window.library_combo.setCurrentIndex(1)
    window.library_download_button.click()
    assert calls[-1] == {"command": "model_download", "id": "onnx:v4_rnnt", "directory": "/examples/SSD"}
    window.library_combo.setCurrentIndex(2)
    assert window.library_download_button.isHidden()
    window.library_activate_button.click()
    assert window.user_settings.get_value("asr_model") == "tinyasr-en-ru-uk"


def test_tiny_language_search_and_explicit_code_survive_retranslation(window):
    model = window.settings_model_combo
    model.setCurrentIndex(model.findData("tinyasr-en-ru-uk"))
    combo = window.settings_asr_language_combo
    assert combo.isEnabled() and combo.count() == 95
    combo.completer().setCompletionPrefix("deutsch")
    assert combo.completer().completionCount() == 1
    combo.setEditText("DE")
    combo.lineEdit().editingFinished.emit()
    assert window.model_loader.requested_language == "de"
    assert window.user_settings.get_value("asr_language") == "de"
    window._toggle_language()
    assert combo.currentData() == "de"
    assert "German" in combo.currentText()
