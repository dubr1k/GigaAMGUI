"""Реальные кнопки, жизненный цикл и отдельный рабочий процесс PyQt."""
import os
import time

import pytest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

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
