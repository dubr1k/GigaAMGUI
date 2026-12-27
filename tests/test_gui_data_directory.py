import os

import pytest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
PyQt6 = pytest.importorskip("PyQt6")

from PyQt6.QtWidgets import QApplication, QFileDialog, QMessageBox  # noqa: E402

from src.gui import settings_mixin  # noqa: E402
from src.gui.app_qt import GigaTranscriberQtApp  # noqa: E402


@pytest.fixture(autouse=True)
def isolate_gui_settings(monkeypatch, tmp_path):
    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path / "config"))


def test_settings_menu_exposes_retranslated_data_directory_action():
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()

    assert "Папка данных" in window._act_data_dir.text()
    window._lang = "en"
    window._apply_language()
    assert window._act_data_dir.text() == "Data and model directory…"

    window.close()
    app.processEvents()


def test_gui_persists_selected_data_directory_and_requires_restart(tmp_path, monkeypatch):
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()
    selected = tmp_path / "large-disk"
    monkeypatch.setenv("GIGAAM_DATA_DIR", str(tmp_path / "current"))
    selected.mkdir()
    custom_hub = tmp_path / "custom-hub"
    monkeypatch.setenv("HF_HUB_CACHE", str(custom_hub))
    saved = []
    shown = []
    questions = []

    monkeypatch.setattr(
        QFileDialog,
        "getExistingDirectory",
        lambda *_args, **_kwargs: str(selected),
    )

    def select_policy(*args):
        questions.append(args[2])
        return QMessageBox.StandardButton.Yes

    monkeypatch.setattr(QMessageBox, "question", select_policy)
    monkeypatch.setattr(settings_mixin, "save_data_dir_selection", lambda path, **kw: saved.append((path, kw)))
    monkeypatch.setattr(
        QMessageBox,
        "information",
        lambda *_args, **_kwargs: shown.append(_args[2]),
    )

    window._select_data_directory()

    assert saved == [(str(selected), {"force_specialized": True})]
    assert questions and "HF_HOME" in questions[0]
    assert os.environ["HF_HUB_CACHE"] == str(custom_hub)
    assert str(custom_hub) in window.settings_hf_cache_value.toPlainText()
    assert str(custom_hub) in window.settings_hf_cache_value.toolTip()
    assert any("Перезапустите" in message for message in shown)
    assert str(selected) in window.settings_data_dir_value.toPlainText()
    assert "после перезапуска" in window.settings_data_dir_value.toPlainText()
    window.tabs.setCurrentWidget(window._tab_pages["journal"])
    window.tabs.setCurrentWidget(window._tab_pages["settings"])
    assert str(selected) in window.settings_data_dir_value.toPlainText()
    assert "после перезапуска" in window.settings_data_dir_value.toPlainText()
    window._toggle_language()
    assert str(selected) in window.settings_data_dir_value.toPlainText()
    assert "after restart" in window.settings_data_dir_value.toPlainText()
    monkeypatch.setattr(QMessageBox, "question", lambda *_: QMessageBox.StandardButton.Cancel)
    window._select_data_directory()
    assert len(saved) == 1 and len(shown) == 1
    monkeypatch.setattr(QMessageBox, "question", lambda *_: QMessageBox.StandardButton.No)
    window._select_data_directory()
    assert saved[-1] == (str(selected), {"force_specialized": False})

    window.close()
    app.processEvents()
