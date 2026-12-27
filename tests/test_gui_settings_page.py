"""Вкладка «Настройки» — второе представление тех же настроек, что и в меню,
на вкладке обработки и в диалоге LLM. Она не должна сохранять значение,
которое окно отвергло, и не должна отставать от изменений в других местах."""

import os
import sys
import types
from pathlib import Path

import pytest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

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
    instance._apply_language()
    yield instance
    instance.close()
    app.processEvents()


@pytest.mark.parametrize("path", [
    "/Users/example/Documents/" + "long-directory-name/" * 6,
    r"D:\Работа\Записи" + r"\Редакторские_материалы" * 7,
])
def test_settings_long_paths_fit_and_copy_without_inserted_breaks(window, monkeypatch, path):
    monkeypatch.setenv("GIGAAM_DATA_DIR", path)
    monkeypatch.setenv("HF_HUB_CACHE", path)
    window.output_dir = path
    window._show_tab("settings")
    window.settings_categories.setCurrentIndex(0)
    window._sync_support_surface_settings()
    window.resize(1100, 800)
    window.show()
    for size in (window.size(), window.minimumSize()):
        window.resize(size)
        QApplication.processEvents()
        assert window.settings_categories.currentWidget().horizontalScrollBar().maximum() == 0
        for field, expected in (
            (window.settings_data_dir_value, path),
            (window.settings_output_dir_value, path),
            (window.settings_hf_cache_value, str(Path(path))),
        ):
            assert field.isReadOnly() and field.viewport().width() > 0
            assert field.document().size().height() <= field.viewport().height()
            assert field.document().idealWidth() <= field.viewport().width()
            field.selectAll()
            assert field.textCursor().selectedText() == expected


def test_settings_categories_fit_and_follow_language_at_minimum_size(window):
    window._show_tab("settings")
    window.resize(window.minimumSize())
    window.show()
    tabs = window.settings_categories
    tabs.setCurrentIndex(2)
    for caption in ("Аудио", "Audio"):
        QApplication.processEvents()
        assert tabs.tabText(tabs.currentIndex()) == caption
        assert window.settings_speakers.isVisible()
        bar = tabs.tabBar()
        for index in range(tabs.count()):
            rect = bar.tabRect(index)
            assert bar.rect().contains(rect), tabs.tabText(index)
            assert rect.height() >= bar.fontMetrics().height()
        window._btn_lang.click()


def test_language_switch_keeps_running_llm_and_status_bar_messages(window):
    window.lbl_llm_status.setText("Ошибка LLM: Неверный API key")
    window._set_status("Обработка 3 файлов…")

    window._toggle_language()

    assert window.lbl_llm_status.text() == "Ошибка LLM: Неверный API key"
    assert window.statusBar().currentMessage() != "Ready to work"


def test_language_switch_translates_idle_llm_and_status_bar_messages(window):
    assert window.lbl_llm_status.text() == "Готово к LLM-обработке"

    window._toggle_language()

    assert window.lbl_llm_status.text() == "Ready for LLM processing"
    assert window.statusBar().currentMessage() == "Ready to work"


def test_settings_provider_choice_survives_a_language_switch(window):
    window._toggle_language()
    other = window.settings_llm_provider.findText("Other")
    assert other >= 0, [window.settings_llm_provider.itemText(i) for i in range(window.settings_llm_provider.count())]

    window.settings_llm_provider.setCurrentIndex(other)

    assert window.combo_llm_provider.currentData() == "Other"
    assert window.user_settings.get_value("llm_provider") == "Other"

    window.combo_llm_provider.setCurrentIndex(window.combo_llm_provider.findData("Codex"))
    window._sync_support_surface_settings()
    assert window.settings_llm_provider.currentText() == "Codex"

    window._toggle_language()
    window.combo_llm_provider.setCurrentIndex(window.combo_llm_provider.findData("Other"))
    window._sync_support_surface_settings()
    assert window.settings_llm_provider.currentText() == "Другое"


def test_clearing_the_llm_api_key_removes_the_saved_key(window, monkeypatch, tmp_path):
    from src.config import save_env_value, user_env_path

    monkeypatch.setenv("LLM_API_KEY", "")
    save_env_value("LLM_API_KEY", "sk-old-key")
    window.entry_llm_api_key.setText("sk-old-key")
    window._save_ui_settings()
    assert "LLM_API_KEY=sk-old-key" in user_env_path().read_text(encoding="utf-8")

    window.entry_llm_api_key.setText("")
    window._save_ui_settings()

    assert os.environ["LLM_API_KEY"] == ""
    assert "sk-old-key" not in user_env_path().read_text(encoding="utf-8")


def test_settings_page_follows_changes_made_elsewhere(window, monkeypatch):
    from PyQt6.QtWidgets import QInputDialog

    # Тема из заголовка / Ctrl+T.
    window._toggle_theme()
    assert window.settings_theme.currentData() == window._theme

    # Модель из меню «Настройки».
    monkeypatch.setattr(
        QInputDialog, "getItem",
        lambda *a, **k: ("GigaAM Multilingual Large CTC (600M) [multilingual_large_ctc]", True),
    )
    window._select_asr_model()
    assert window.settings_model_combo.currentData() == "multilingual_large_ctc"

    # Параметры на вкладке «Обработка» — видны при переходе на «Настройки».
    window.combo_audio_preprocessing.setCurrentIndex(window.combo_audio_preprocessing.findData("denoise"))
    window.entry_num_speakers.setValue(3)
    window._show_tab("processing")
    window._show_tab("settings")
    assert window.settings_audio_preprocessing.currentData() == "denoise"
    assert window.settings_speakers.value() == 3

    # Поля диалога LLM.
    monkeypatch.setattr(window._llm_settings_dialog, "exec", lambda: window.entry_llm_temperature.setText("0.7"))
    window._open_llm_settings_dialog()
    assert window.settings_llm_temperature.text() == "0.7"


def test_community_can_be_enabled_without_a_token_for_local_models(window, monkeypatch):
    monkeypatch.delenv("HF_TOKEN", raising=False)
    monkeypatch.setattr(window, "_show_hf_token_dialog", lambda: pytest.fail("unexpected token prompt"))
    window.combo_diarization_backend.setCurrentIndex(
        window.combo_diarization_backend.findData("pyannote-community")
    )

    window.settings_diarization.setChecked(True)
    window._set_settings_diarization(True)

    assert window.cb_diarization.isChecked()
    assert window.diarization_backend == "pyannote-community"
    assert window.user_settings.get_value("enable_diarization") is True


@pytest.mark.parametrize("saved, expected", [
    ("pyannote", "pyannote-community"),
    ("pyannote-community", "pyannote-community"),
    ("pyannote-3.1", "pyannote-3.1"),
    ("onnx", "onnx"),
    ("sortformer", "sortformer"),
])
def test_diarization_setting_restores_legacy_alias_and_other_backends(window, saved, expected):
    window.user_settings.set_value("diarization_backend", saved)
    window._restore_ui_settings()
    assert window.combo_diarization_backend.findData("pyannote") == -1
    assert window.combo_diarization_backend.currentData() == expected
    assert window.diarization_backend == expected
    window._save_ui_settings()
    assert window.user_settings.get_value("diarization_backend") == expected


def test_legacy_pyannote_selection_enables_token_control(window):
    window.combo_diarization_backend.setCurrentIndex(
        window.combo_diarization_backend.findData("pyannote-3.1")
    )
    assert window.diarization_backend == "pyannote-3.1"
    assert window.btn_hf_token.isEnabled()
    assert "3.1" in window.lbl_diarization_info.text()


def test_diarization_without_saved_choice_honors_offline_default(window, monkeypatch):
    from src.gui import settings_mixin

    monkeypatch.setattr(settings_mixin, "DIARIZATION_BACKEND", "onnx")
    window.user_settings.settings.pop("diarization_backend", None)
    window._restore_ui_settings()
    assert window.combo_diarization_backend.currentData() == "onnx"
    assert window.diarization_backend == "onnx"
