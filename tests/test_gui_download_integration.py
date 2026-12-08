import os
import re
import sys
import threading
import types
from pathlib import Path

import pytest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtWidgets import QApplication, QFileDialog, QMessageBox

sys.modules.setdefault("gigaam", types.SimpleNamespace(load_model=lambda *args, **kwargs: object()))
sys.modules.setdefault("yt_dlp", types.SimpleNamespace(YoutubeDL=object))

from src.config import AUDIO_PREPROCESSING_MODE  # noqa: E402
from src.core.model_preparation import PreparationEvent, PreparationState  # noqa: E402
from src.gui.app_qt import GigaTranscriberQtApp  # noqa: E402


@pytest.fixture(autouse=True)
def _isolated_gui_config(monkeypatch, tmp_path):
    """Не читать и не перезаписывать пользовательские GUI-настройки в тестах."""

    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path / "config"))


def _autoclose(window, monkeypatch):
    """Закрытие окна во время активной загрузки/обработки теперь спрашивает
    подтверждение — в тестах автоматически отвечаем «Да», чтобы не блокироваться
    на модальном диалоге."""
    monkeypatch.setattr(
        QMessageBox, "question",
        lambda *a, **k: QMessageBox.StandardButton.Yes,
    )
    window.close()


def test_llm_progress_updates_bar():
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()

    window._update_llm_progress(2, 3)

    assert window.progress_bar_llm.value() == 67
    assert "2 из 3" in window.lbl_llm_status.text()
    window.close()


def test_llm_progress_is_indeterminate_while_request_runs():
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()

    window._start_llm_progress(1, 3)

    assert window.progress_bar_llm.minimum() == 0
    assert window.progress_bar_llm.maximum() == 0
    assert "размышляет" in window.lbl_llm_status.text()
    window.close()


def test_processing_tab_in_scroll_area_no_overlap_when_short():
    # Регрессия: вкладка «Обработка» в QScrollArea, элементы не наезжают при низком окне
    from PyQt6.QtWidgets import QScrollArea
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()
    window.resize(940, 560)
    window.show()
    app.processEvents()

    proc_scroll = window.tabs.widget(0)
    assert isinstance(proc_scroll, QScrollArea)
    assert window.btn_start.isVisible()
    assert window.btn_clear.isVisible()
    assert not window.btn_start.geometry().intersects(window.btn_clear.geometry())
    window.close()


def test_default_size_needs_no_scroll():
    # При стартовом размере вкладка «Обработка» должна помещаться без прокрутки
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()
    window.show()
    app.processEvents()

    proc_scroll = window.tabs.widget(0)
    assert proc_scroll.verticalScrollBar().maximum() == 0
    assert proc_scroll.horizontalScrollBar().maximum() == 0
    window.close()

def test_workspaces_fit_the_minimum_window_width():
    """At the classic 940×680 minimum no page needs a horizontal scroll bar;
    the tall Processing page may scroll vertically, Live and LLM must not."""
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()
    window.resize(window.minimumSize())
    window.show()
    app.processEvents()

    assert window.size().width() == window._px(940)
    assert window.size().height() == window._px(680)
    for index in (0, 1, 2):
        window.tabs.setCurrentIndex(index)
        app.processEvents()
        scroll = window.tabs.widget(index)
        assert scroll.horizontalScrollBar().maximum() == 0, index
        if index:
            assert scroll.verticalScrollBar().maximum() == 0, index
    window.close()

def test_header_switches_stay_visible_with_large_ui_scale(monkeypatch):
    monkeypatch.setenv("GIGAAM_UI_SCALE", "1.75")
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()
    window.resize(1568, 900)
    window.show()
    app.processEvents()

    assert window._btn_lang.isVisible() and window._btn_theme.isVisible()
    window.close()


def test_log_is_on_dedicated_tab():
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()
    window._lang = "ru"
    window._apply_language()
    assert [window.tabs.tabText(index) for index in range(window.tabs.count())] == [
        "Обработка",
        "Live",
        "LLM",
        "API",
        "Журнал",
        "Настройки",
    ]
    # Журнал лежит на отдельной вкладке, и логирование в него работает
    window.log("тестовое сообщение")
    assert "тестовое сообщение" in window.log_text.toPlainText()
    window.close()


def test_hf_token_button_always_opens_token_dialog(monkeypatch):
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()
    opened = []

    monkeypatch.setenv("HF_TOKEN", "hf_existing_token")
    monkeypatch.setattr(window, "_show_hf_token_dialog", lambda: opened.append(True) or True)

    window.btn_hf_token.click()

    assert opened == [True]
    window.close()


def test_hf_token_button_keeps_a_translated_accessible_description():
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()

    window._lang = "en"
    window._apply_language()

    assert window.btn_hf_token.text() == "HF"
    assert "token" in window.btn_hf_token.toolTip().lower()
    window.close()


def test_gui_does_not_pin_windows_font_families():
    source = Path("src/gui/app_qt.py").read_text(encoding="utf-8")
    assert 'QFont("Arial"' not in source
    assert 'QFont("Consolas"' not in source


def test_ui_scale_env_is_clamped(monkeypatch):
    from src.gui import style_mixin

    monkeypatch.setenv("GIGAAM_UI_SCALE", "1.25")
    assert style_mixin._read_ui_scale() == 1.25

    monkeypatch.setenv("GIGAAM_UI_SCALE", "0.2")
    assert style_mixin._read_ui_scale() == style_mixin._MIN_UI_SCALE

    monkeypatch.setenv("GIGAAM_UI_SCALE", "9")
    assert style_mixin._read_ui_scale() == style_mixin._MAX_UI_SCALE


def _gui_source() -> str:
    # GUI разбит на app_qt.py + *_mixin.py; QSS/тема/построение UI лежат в разных
    # модулях. Читаем весь пакет src/gui, чтобы source-scrape находил правила
    # независимо от того, в каком модуле они сейчас определены.
    parts = [p.read_text(encoding="utf-8") for p in sorted(Path("src/gui").glob("*.py"))]
    return "\n".join(parts)


def test_gui_text_widgets_have_transparent_backgrounds():
    source = _gui_source()
    assert re.search(r"QLabel \{\{\s+background: transparent;", source)
    assert re.search(r"QCheckBox \{\{\s+background: transparent;", source)
    group_title_block = source.split("QGroupBox::title {{", 1)[1].split("            }}", 1)[0]
    assert "background: transparent;" in group_title_block
    assert "background-color:" not in group_title_block


def test_gui_tabs_do_not_elide_labels():
    source = _gui_source()
    tab_block = source.split("QTabBar::tab {{", 1)[1].split("            }}", 1)[0]
    assert "min-width: {tab_min_width}px;" in tab_block
    assert "setElideMode(Qt.TextElideMode.ElideNone)" in source


def test_stage_aware_progress():
    from src.core.progress import ProgressEvent

    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()
    window.is_processing = True
    window.total_files = 2
    window.files_processed = 0
    window.files_to_process = ["/tmp/a.mp3", "/tmp/b.mp3"]
    window.file_estimates = {"/tmp/a.mp3": 100, "/tmp/b.mp3": 100}

    # Этап конвертации с детерминированным прогрессом через ProgressEvent.
    window._on_stage_update(ProgressEvent(
        stage="conversion",
        stage_progress=0.0,
        file_progress=0.0,
    ))
    assert "Конвертация" in window.lbl_stage.text()
    assert window.progress_bar_file.value() <= 15
    assert window.lbl_file_counter.text() == "Файл 1 / 2"

    # Переключение на распознавание — в UI должно стать событие детерминированной стадии.
    window._on_stage_update(ProgressEvent(
        stage="transcription",
        stage_progress=0.5,
        file_progress=0.5,
    ))
    assert "Распознавание" in window.lbl_stage.text()
    assert window.progress_bar_file.value() >= 40

    # Диаризация может быть indeterminate (нет реального завершенного прогресса).
    window._on_stage_update(ProgressEvent(
        stage="diarization",
        stage_progress=None,
        file_progress=0.7,
    ))
    assert window.progress_bar_file.minimum() == 0
    assert window.progress_bar_file.maximum() == 0

    # Общий прогресс должен учитывать долю текущего файла без таймерных приближений.
    assert window.progress_bar_total.value() == 35

    # Новый файл обязан сбросить монотонный guard предыдущего файла.
    window.current_stage_file_progress = 1.0
    window.files_processed = 1
    window._update_current_file_info("b.mp3")
    window._on_stage_update(ProgressEvent(
        stage="preparing",
        stage_progress=0.0,
        file_progress=0.0,
    ))
    assert window.current_stage_file_progress == 0.0
    assert window.progress_bar_total.value() == 50
    window.is_processing = False  # чтобы закрытие не показывало модальный диалог
    window.close()


def test_download_progress_updates_bar():
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()
    window._update_download_progress(37)
    assert window.progress_upload.value() == 37
    window.close()


def test_url_download_asks_for_download_folder(monkeypatch, tmp_path):
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    app = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()
    started = {}

    class FakeThread:
        def __init__(self, target, args, daemon):
            started["target"] = target
            started["args"] = args
            started["daemon"] = daemon

        def start(self):
            started["started"] = True

    monkeypatch.setattr(
        QFileDialog,
        "getExistingDirectory",
        lambda *args, **kwargs: str(tmp_path),
    )
    monkeypatch.setattr(threading, "Thread", FakeThread)

    window.input_dir = ""
    window.input_path.setText("https://example.test/video")
    window._start_download()

    assert window.input_dir == str(tmp_path)
    assert window.lbl_input_folder.text().endswith(str(tmp_path)[-60:])
    assert started["args"] == ("https://example.test/video", str(tmp_path))
    assert started["daemon"] is True
    assert started["started"] is True
    _autoclose(window, monkeypatch)


_APP = None


def _new_window():
    global _APP
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    _APP = QApplication.instance() or QApplication([])
    window = GigaTranscriberQtApp()
    window._lang = "ru"
    window._apply_language()
    return window


def test_file_queue_list_reflects_and_removes():
    window = _new_window()
    # Пустое состояние: показывается подсказка, список скрыт
    assert window.drop_hint.isHidden() is False
    assert window.files_list.isHidden() is True

    window.files_to_process = ["/tmp/a.mp3", "/tmp/b.mp3", "/tmp/c.mp3"]
    window._refresh_files_list()
    assert window.files_list.count() == 3
    assert window.files_list.isHidden() is False
    assert window.drop_hint.isHidden() is True
    assert "3" in window.lbl_files_count.text()

    # Убираем один файл по выделению
    window.files_list.item(1).setSelected(True)
    window._remove_selected_files()
    assert window.files_to_process == ["/tmp/a.mp3", "/tmp/c.mp3"]
    assert window.files_list.count() == 2

    # Полная очистка списка
    window._clear_files_list()
    assert window.files_to_process == []
    assert window.files_list.isHidden() is True
    assert window.drop_hint.isHidden() is False
    window.close()


def test_speakers_spinbox_auto_value():
    window = _new_window()
    assert window.entry_num_speakers.value() == 0
    assert window.entry_num_speakers.specialValueText() == "Авто"
    window.entry_num_speakers.setValue(3)
    assert window.entry_num_speakers.value() == 3
    window.close()


def test_desktop_gui_selects_and_persists_onnx_coreml(monkeypatch):
    window = _new_window()
    monkeypatch.setattr(
        "src.gui.menu_mixin.ASRBackendDialog.pick_configuration",
        lambda *args, **kwargs: ("onnx", "coreml"),
    )

    window._select_asr_backend()

    assert window.model_loader.requested_backend == "onnx"
    assert window.model_loader.requested_provider == "coreml"
    assert window.user_settings.get_value("asr_backend") == "onnx"
    assert window.user_settings.get_value("onnx_provider") == "coreml"
    window.close()


def test_desktop_gui_selects_and_persists_large_ctc(monkeypatch):
    from PyQt6.QtWidgets import QInputDialog

    window = _new_window()
    monkeypatch.setattr(
        QInputDialog,
        "getItem",
        lambda *args, **kwargs: (
            "GigaAM Multilingual Large CTC (600M) [multilingual_large_ctc]",
            True,
        ),
    )

    window._select_asr_model()

    assert window.model_loader.requested_model == "multilingual_large_ctc"
    assert window.user_settings.get_value("asr_model") == "multilingual_large_ctc"
    window.close()


def test_subtitle_settings_persist_and_follow_format_selection():
    window = _new_window()
    assert window.cb_subtitle_sentence_split.isChecked()
    assert window.spin_subtitle_max_lines.value() == 2
    assert window.spin_subtitle_max_width.value() == 64
    assert not window.spin_subtitle_max_lines.isEnabled()

    window.format_checkboxes["srt"].setChecked(True)
    assert window.spin_subtitle_max_lines.isEnabled()
    window.cb_subtitle_sentence_split.setChecked(False)
    window.spin_subtitle_max_lines.setValue(3)
    window.spin_subtitle_max_width.setValue(72)
    window._save_ui_settings()
    window.close()

    restored = GigaTranscriberQtApp()
    assert not restored.cb_subtitle_sentence_split.isChecked()
    assert restored.spin_subtitle_max_lines.value() == 3
    assert restored.spin_subtitle_max_width.value() == 72
    restored.close()


def test_audio_preprocessing_mode_defaults_translates_and_persists():
    window = _new_window()
    assert window.combo_audio_preprocessing.currentData() == AUDIO_PREPROCESSING_MODE

    denoise_index = window.combo_audio_preprocessing.findData("denoise")
    window.combo_audio_preprocessing.setCurrentIndex(denoise_index)
    window._lang = "en"
    window._apply_language()
    assert window.combo_audio_preprocessing.currentData() == "denoise"
    assert window.combo_audio_preprocessing.currentText() == "Noise suppression"
    assert window.lbl_audio_preprocessing_mode.text() == "Mode:"
    window._save_ui_settings()
    window.close()

    restored = GigaTranscriberQtApp()
    assert restored.combo_audio_preprocessing.currentData() == "denoise"
    restored.close()


def test_audio_preprocessing_mode_is_snapshotted_and_locked(monkeypatch):
    window = _new_window()
    window.files_to_process = ["/tmp/input.wav"]
    captured = {}

    class FakeThread:
        def __init__(self, *, target, kwargs, daemon):
            captured.update(target=target, kwargs=kwargs, daemon=daemon)

        def start(self):
            captured["started"] = True

    monkeypatch.setattr(threading, "Thread", FakeThread)
    window.combo_audio_preprocessing.setCurrentIndex(
        window.combo_audio_preprocessing.findData("light")
    )
    window.cb_subtitle_sentence_split.setChecked(False)
    window.spin_subtitle_max_lines.setValue(3)
    window.spin_subtitle_max_width.setValue(72)

    window._start_processing_thread()

    assert captured["kwargs"]["snapshot"]["audio_preprocessing_mode"] == "light"
    subtitle_options = captured["kwargs"]["snapshot"]["subtitle_options"]
    assert not subtitle_options.sentence_split
    assert subtitle_options.max_line_count == 3
    assert subtitle_options.max_line_width == 72
    assert captured["started"] is True
    assert window.combo_audio_preprocessing.isEnabled() is False
    window.is_processing = False
    window.close()


def test_processing_snapshot_captures_hf_token(monkeypatch):
    window = _new_window()
    window.files_to_process = ["/tmp/input.wav"]
    captured = {}

    class FakeThread:
        def __init__(self, *, target, kwargs, daemon):
            captured.update(target=target, kwargs=kwargs, daemon=daemon)

        def start(self):
            captured["started"] = True

    monkeypatch.setenv("HF_TOKEN", "token-at-start")
    monkeypatch.setattr(threading, "Thread", FakeThread)

    window._start_processing_thread()

    assert captured["kwargs"]["snapshot"]["hf_token"] == "token-at-start"
    window.is_processing = False
    window.close()


def test_new_processing_batch_clears_previous_result_state(monkeypatch):
    window = _new_window()
    window.files_to_process = ["/tmp/input.wav"]
    window._last_generated_transcript_files = ["/tmp/old.txt"]
    window._last_processing_results = [{"file_path": "/tmp/old.wav"}]

    class FakeThread:
        def __init__(self, *, target, kwargs, daemon):
            pass

        def start(self):
            pass

    monkeypatch.setattr(threading, "Thread", FakeThread)

    window._start_processing_thread()

    assert window._last_generated_transcript_files == []
    assert window._last_processing_results == []
    window.is_processing = False
    window.close()


def test_processing_prepares_selected_models_before_first_file(monkeypatch, tmp_path):
    from src.gui import processing_mixin

    window = _new_window()
    source = tmp_path / "input.wav"
    source.write_bytes(b"audio")
    call_order = []
    prepared_diarizer = object()

    class FakePlan:
        def run(self, callback, *, cancel_check):
            call_order.append("prepare")
            callback(PreparationEvent("diarization", PreparationState.DOWNLOADING))
            callback(PreparationEvent("diarization", PreparationState.READY))
            assert cancel_check() is False
            return {"asr": window.model_loader, "diarization": prepared_diarizer}

    class FakeProcessor:
        def process_file(self, filepath, output_dir, index, total, **kwargs):
            call_order.append("process")
            return {
                "file_path": filepath,
                "file_size": 5,
                "media_duration": 1,
                "conversion_time": 0,
                "transcription_time": 0,
                "total_time": 0,
                "success": True,
                "saved_files": [],
                "asr_language": "auto", "language": "uk", "languages": ["uk", "ru"],
            }

    plan_args = {}
    processor_args = {}

    def build_plan(model_loader, **kwargs):
        plan_args.update(kwargs)
        return FakePlan()

    def build_processor(model_loader, stats, **kwargs):
        processor_args.update(kwargs)
        return FakeProcessor()

    monkeypatch.setattr(
        processing_mixin.transcription_service,
        "build_processing_preparation_plan",
        build_plan,
    )
    monkeypatch.setattr(
        processing_mixin.transcription_service,
        "build_processor",
        build_processor,
    )
    window.stats = types.SimpleNamespace(add_processing_record=lambda **_kwargs: None)
    window.signals = types.SimpleNamespace(
        current_file_info=types.SimpleNamespace(emit=lambda *_args: None),
        log_message=types.SimpleNamespace(emit=window._append_log),
        processing_finished=types.SimpleNamespace(emit=lambda *_args: None),
    )
    window._cancel_requested = False
    snapshot = {
        "num_speakers": None,
        "enable_diarization": True,
        "diarization_backend": "pyannote",
        "audio_preprocessing_mode": "auto",
        "selected_formats": ["txt"],
        "output_dir": str(tmp_path),
        "files": [str(source)],
        "start_time": __import__("time").time(),
        "hf_token": "snapshot-token",
    }

    window._process_files(snapshot)

    assert call_order == ["prepare", "process"]
    assert plan_args == {
        "enable_diarization": True,
        "diarization_backend": "pyannote",
        "audio_preprocessing_mode": "auto",
        "hf_token": "snapshot-token",
    }
    assert processor_args["diarization_manager"] is prepared_diarizer
    assert processor_args["diarization_backend"] == "pyannote"
    assert window._last_processing_results[0]["success"] is True
    assert window._last_processing_results[0]["asr_language"] == "auto"
    assert window._last_processing_results[0]["language"] == "uk"
    assert window._last_processing_results[0]["languages"] == ["uk", "ru"]
    assert "Скачивание модели диаризации" in window.log_text.toPlainText()
    window.close()


def test_preparation_download_progress_is_visible_and_throttled():
    window = _new_window()
    window._preparation_log_progress = {}
    event = PreparationEvent(
        "asr",
        PreparationState.DOWNLOADING,
        completed_bytes=50 * 1024 * 1024,
        total_bytes=100 * 1024 * 1024,
    )

    window._on_preparation_event(event)
    window._on_preparation_event(event)

    lines = [line for line in window.log_text.toPlainText().splitlines() if "50%" in line]
    assert len(lines) == 1
    assert "50.0 MiB / 100.0 MiB" in lines[0]
    window.close()


def test_disabling_diarization_clears_dependent_output_formats():
    window = _new_window()
    window.combo_diarization_backend.setCurrentIndex(
        window.combo_diarization_backend.findData("sortformer")
    )
    window.cb_diarization.setChecked(True)
    for fmt in ("txt_diarize", "txt_diarize_timecodes"):
        window.format_checkboxes[fmt].setChecked(True)

    window.cb_diarization.setChecked(False)

    for fmt in ("txt_diarize", "txt_diarize_timecodes"):
        assert window.format_checkboxes[fmt].isChecked() is False
        assert window.format_checkboxes[fmt].isEnabled() is False
        assert window.output_formats[fmt] is False
        assert fmt not in window._get_selected_formats()
    window.close()


def test_disabled_diarization_normalizes_restored_output_formats():
    window = _new_window()
    window.user_settings.set_value("output_formats", {
        "txt_diarize": True,
        "txt_diarize_timecodes": True,
    })
    window.user_settings.set_value("enable_diarization", False)

    restored = GigaTranscriberQtApp()

    for fmt in ("txt_diarize", "txt_diarize_timecodes"):
        assert restored.format_checkboxes[fmt].isChecked() is False
        assert restored.format_checkboxes[fmt].isEnabled() is False
        assert restored.output_formats[fmt] is False
    restored.close()
    window.close()


def test_checked_diarization_stays_visible_while_controls_are_locked():
    window = _new_window()
    window.combo_diarization_backend.setCurrentIndex(
        window.combo_diarization_backend.findData("sortformer")
    )
    window.cb_diarization.setChecked(True)

    window._set_processing_controls_enabled(False)

    assert window.cb_diarization.isChecked() is True
    assert window.cb_diarization.isEnabled() is False
    assert "QCheckBox::indicator:checked:disabled" in window.styleSheet()
    window.close()


def test_sortformer_backend_does_not_require_token_and_disables_speaker_count(monkeypatch):
    window = _new_window()
    prompted = []
    monkeypatch.delenv("HF_TOKEN", raising=False)
    monkeypatch.setattr(window, "_show_hf_token_dialog", lambda: prompted.append(True) or False)

    window.entry_num_speakers.setValue(7)
    index = window.combo_diarization_backend.findData("sortformer")
    assert index >= 0
    window.combo_diarization_backend.setCurrentIndex(index)
    window.cb_diarization.setChecked(True)

    assert window.enable_diarization is True
    assert window.diarization_backend == "sortformer"
    assert window.entry_num_speakers.value() == 0
    assert prompted == []
    assert window.btn_hf_token.isEnabled() is False
    assert window.entry_num_speakers.isEnabled() is False
    assert "4" in window.lbl_diarization_info.text()
    window.close()


def test_cancel_button_lifecycle():
    window = _new_window()
    # Скрыта, пока нет обработки
    assert window.btn_cancel.isVisible() is False
    # Имитация активной обработки
    window.is_processing = True
    window._cancel_processing()
    assert window._cancel_requested is True
    assert window.btn_cancel.isEnabled() is False
    window.is_processing = False
    window.close()


def test_upload_bar_hidden_until_download(monkeypatch, tmp_path):
    window = _new_window()
    assert window.progress_upload.isHidden() is True

    monkeypatch.setattr(QMessageBox, "warning", lambda *a, **k: QMessageBox.StandardButton.Ok)
    monkeypatch.setattr(threading, "Thread", lambda *a, **k: types.SimpleNamespace(start=lambda: None))
    window.input_dir = str(tmp_path)
    window.input_path.setText("https://example.test/video")
    window._start_download()
    assert window.progress_upload.isHidden() is False

    window._on_download_failed("boom")
    assert window.progress_upload.isHidden() is True
    window.close()


def test_open_results_folder_uses_last_dir(monkeypatch, tmp_path):
    from src.gui import settings_mixin

    window = _new_window()
    opened = {}
    monkeypatch.setattr(settings_mixin.QDesktopServices, "openUrl", lambda url: opened.setdefault("url", url))
    window._last_result_dir = str(tmp_path)
    window._open_results_folder()
    assert "url" in opened
    assert opened["url"].toLocalFile() == str(tmp_path)
    window.close()


def test_log_copy_and_clear():
    window = _new_window()
    window.log("строка журнала")
    window._copy_log()
    assert "строка журнала" in QApplication.clipboard().text()
    window._clear_log()
    assert window.log_text.toPlainText().strip() == ""
    window.close()


def test_idle_status_is_translated_when_language_changes():
    window = _new_window()
    assert window.lbl_status.text() == "Готов к работе"
    window._toggle_language()
    assert window.lbl_status.text() == "Ready to work"
    window.close()


def test_menu_bar_has_core_menus():
    window = _new_window()
    titles = [a.text() for a in window.menuBar().actions()]
    assert "Файл" in titles
    assert "Вид" in titles
    assert "Справка" in titles
    window.close()


def test_geometry_not_persisted_in_headless():
    window = _new_window()
    window.user_settings.settings.pop("window_geometry", None)
    window._save_geometry()
    assert "window_geometry" not in window.user_settings.settings
    window.close()
