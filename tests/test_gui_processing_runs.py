"""Жизненный цикл пакетной обработки: отмена, «Очистить всё» и новый запуск.

Воркер обработки — daemon-поток; отмену он проверяет между файлами и
передаёт процессору (cancel_check), который прерывает текущий файл. Поэтому
всё, что сбрасывает интерфейс посреди запуска, должно отменять именно этот
запуск, а не общий флаг окна, который следующий «Старт» тут же опустит обратно.
"""

import os
import sys
import threading
import types

import pytest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtWidgets import QApplication, QMessageBox  # noqa: E402

sys.modules.setdefault("gigaam", types.SimpleNamespace(load_model=lambda *args, **kwargs: object()))
sys.modules.setdefault("yt_dlp", types.SimpleNamespace(YoutubeDL=object))

from src.gui import processing_mixin  # noqa: E402
from src.gui.app_qt import GigaTranscriberQtApp  # noqa: E402


@pytest.fixture(autouse=True)
def _isolated_gui_config(monkeypatch, tmp_path):
    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path / "config"))


class _CapturedThread:
    """Поток, который не стартует: тест сам решает, когда выполнить воркер."""

    started: list = []

    def __init__(self, *, target, kwargs=None, daemon=None, **_ignored):
        self.target = target
        self.kwargs = kwargs or {}
        self.daemon = daemon

    def start(self):
        _CapturedThread.started.append(self)

    def is_alive(self):
        return False

    def run(self):
        self.target(**self.kwargs)


@pytest.fixture
def window(monkeypatch, tmp_path):
    app = QApplication.instance() or QApplication([])
    _CapturedThread.started = []
    monkeypatch.setattr(QMessageBox, "question", lambda *a, **k: QMessageBox.StandardButton.Yes)
    instance = GigaTranscriberQtApp()
    monkeypatch.setattr(processing_mixin, "threading", types.SimpleNamespace(Thread=_CapturedThread, Event=threading.Event))
    instance._lang = "ru"
    instance.enable_diarization = False
    processed = []

    class FakePlan:
        def run(self, _callback, *, cancel_check):
            if cancel_check():
                raise processing_mixin.PreparationCancelled("asr")
            return {}

    class FakeProcessor:
        def process_file(self, filepath, output_dir, index, total, **kwargs):
            processed.append(filepath)
            return {
                "file_path": filepath, "file_size": 1, "media_duration": 1,
                "conversion_time": 0, "transcription_time": 0, "total_time": 0,
                "success": True, "saved_files": [],
            }

    monkeypatch.setattr(
        processing_mixin.transcription_service, "build_processing_preparation_plan",
        lambda *_a, **_k: FakePlan(),
    )
    monkeypatch.setattr(
        processing_mixin.transcription_service, "build_processor",
        lambda *_a, **_k: FakeProcessor(),
    )
    monkeypatch.setattr(instance, "_show_completion_dialog", lambda *a, **k: None)
    instance.stats = types.SimpleNamespace(add_processing_record=lambda **_kwargs: None)
    instance.processed = processed
    media = []
    for name in ("first.wav", "second.wav"):
        path = tmp_path / name
        path.write_bytes(b"audio")
        media.append(str(path))
    instance.media = media
    yield instance
    instance.is_processing = False
    instance.close()
    app.processEvents()


def test_podcast_mode_excludes_diarization_and_is_frozen_during_run(window, monkeypatch):
    window.files_to_process = window.media
    window.cb_diarization.setChecked(True)
    window.cb_podcast.click()
    assert not window.cb_diarization.isEnabled()
    assert window.format_checkboxes['txt_diarize'].isEnabled()
    window._start_processing_thread()
    snapshot = _CapturedThread.started[-1].kwargs['snapshot']
    assert snapshot['podcast'] and not snapshot['enable_diarization']
    assert not window.cb_podcast.isEnabled()
    window._clear_all()
    assert window.cb_diarization.isEnabled() and not window.cb_podcast.isChecked()


def test_podcast_opens_one_combined_document(window, monkeypatch, tmp_path):
    from src.core.processor import TranscriptionProcessor

    window.files_to_process = window.media
    window.output_dir = str(tmp_path)
    window.cb_podcast.click()
    processor = TranscriptionProcessor(object(), None, logger=lambda _: None)
    monkeypatch.setattr(processor.audio_converter, 'convert_to_wav', lambda path, *a, **k: path)
    monkeypatch.setattr('src.core.processor.AudioConverter.get_media_duration', lambda path: 2)
    monkeypatch.setattr(processor, '_transcribe', lambda path, *args: [
        {'transcription': os.path.basename(path), 'boundaries': (0, 2)},
    ])
    _, records = _finish_captured_run(window, monkeypatch, processor)
    assert len(records) == 1 and records[0]['success']
    assert len(window._last_processing_results) == 1
    assert window._last_processing_results[0]['tracks'] == window.media
    assert not window._result_playback_enabled
    assert 'Спикер №2' in window.result_diarization.toPlainText()
    assert window.files_processed == 2 and window.cb_podcast.isEnabled()
    assert not window.cb_diarization.isEnabled()


def test_clear_all_cancels_the_running_batch_even_after_a_new_start(window):
    window.files_to_process = [window.media[0]]
    window._start_processing_thread()
    first_run = _CapturedThread.started[-1]

    window._clear_all()
    window.files_to_process = [window.media[1]]
    window._start_processing_thread()
    second_run = _CapturedThread.started[-1]
    assert second_run is not first_run
    assert window.is_processing is True

    # Старый воркер доходит до проверки отмены уже после нового «Старт».
    first_run.run()

    assert window.media[0] not in window.processed
    # Его завершение не должно закрыть интерфейс нового запуска.
    assert window.is_processing is True
    assert window.btn_start.isEnabled() is False

    second_run.run()
    QApplication.processEvents()
    assert window.processed == [window.media[1]]
    assert window.is_processing is False


def test_new_start_waits_while_the_cleared_worker_still_runs(window, monkeypatch):
    window.files_to_process = [window.media[0]]
    window._start_processing_thread()
    first_run = _CapturedThread.started[-1]
    monkeypatch.setattr(first_run, "is_alive", lambda: True, raising=False)
    shown = []
    monkeypatch.setattr(QMessageBox, "information", lambda *a, **k: shown.append(a[2]))

    window._clear_all()
    window.files_to_process = [window.media[1]]
    window._start_processing_thread()

    assert _CapturedThread.started == [first_run]
    assert window.is_processing is False
    assert shown and "текущий файл" in shown[0]


def test_cancel_stops_after_current_file_and_reports_cancelled(window):
    window.files_to_process = list(window.media)
    window._start_processing_thread()
    run = _CapturedThread.started[-1]
    window._cancel_processing()

    run.run()
    QApplication.processEvents()

    assert window.processed == []
    assert window.is_processing is False
    assert window.btn_start.isEnabled() is True


def _result(filepath, **overrides):
    result = {
        "file_path": filepath, "file_size": 1, "media_duration": 1,
        "conversion_time": 0, "transcription_time": 0, "total_time": 0,
        "success": True, "error": None, "cancelled": False, "saved_files": [],
    }
    result.update(overrides)
    return result


def _finish_captured_run(window, monkeypatch, processor):
    """Запустить пакет с `processor`; вернуть итоги ((success, message), …) и записи статистики."""
    monkeypatch.setattr(processing_mixin.transcription_service, "build_processor", lambda *_a, **_k: processor)
    finished = []
    monkeypatch.setattr(window, "_show_completion_dialog", lambda success, message, _has: finished.append((success, message)))
    records = []
    window.stats = types.SimpleNamespace(add_processing_record=lambda **kwargs: records.append(kwargs))
    window._start_processing_thread()
    _CapturedThread.started[-1].run()
    QApplication.processEvents()
    return finished, records


def test_cancel_interrupts_the_running_file_and_is_not_a_failure(window, monkeypatch):
    """Процессор прерывает файл через cancel_check — запуск должен его передать
    (свой токен отмены у каждого запуска), а прерванный файл не считается сбоем."""
    seen = {}

    class InterruptibleProcessor:
        def process_file(self, filepath, output_dir, index, total, **kwargs):
            window.processed.append(filepath)
            window._cancel_processing()  # «Отменить» посреди файла
            cancel_check = kwargs.get("cancel_check")
            seen["interrupted"] = bool(cancel_check and cancel_check())
            if not seen["interrupted"]:
                return _result(filepath)
            return _result(filepath, success=False, cancelled=True, error="Обработка отменена пользователем")

    window.files_to_process = list(window.media)
    finished, records = _finish_captured_run(window, monkeypatch, InterruptibleProcessor())

    assert seen["interrupted"] is True
    assert window.processed == [window.media[0]]
    success, message = finished[-1]
    assert success is False
    assert message.startswith("Отменено")
    assert "Не удалось" not in message
    assert records == []  # прерванный файл не идёт в статистику как неуспешный
    assert not [entry for entry in window._journal_entries if entry["status"] == "error"]
    assert window.is_processing is False


def test_failed_file_reason_reaches_the_log_journal_and_summary(window, monkeypatch):
    reason = "FFmpeg не смог подготовить звук (код ошибки 1)"

    class FailingProcessor:
        def process_file(self, filepath, output_dir, index, total, **kwargs):
            return _result(filepath, success=False, error=reason)

    window.files_to_process = [window.media[0]]
    finished, _records = _finish_captured_run(window, monkeypatch, FailingProcessor())

    success, message = finished[-1]
    assert success is False
    assert f"first.wav: {reason}" in message
    assert f"first.wav: {reason}" in window.log_text.toPlainText()
    assert {"file": "first.wav", "status": "error"}.items() <= next(
        entry for entry in window._journal_entries if entry["file"] == "first.wav"
    ).items()


@pytest.mark.parametrize("backend", ["onnx", "pyannote-community"])
def test_diarization_does_not_activate_main_torch_runtime(window, monkeypatch, backend):
    from src.gui import device_dialog
    from src.utils import runtime_manager

    torch_module = types.SimpleNamespace(__file__="/native/torch/__init__.py")
    pyannote_module = types.SimpleNamespace(__file__="/native/pyannote/audio/__init__.py")
    monkeypatch.setitem(sys.modules, "torch", torch_module)
    monkeypatch.setitem(sys.modules, "pyannote.audio", pyannote_module)
    monkeypatch.setattr(
        device_dialog, "ensure_device_ready",
        lambda parent=None: pytest.fail("diarization must not install the main torch runtime"),
    )
    monkeypatch.setattr(
        runtime_manager, "switch_runtime",
        lambda variant: pytest.fail("diarization must not switch the main torch runtime"),
    )
    window.asr_backend = "onnx"
    window.enable_diarization = True
    window.diarization_backend = backend
    window.files_to_process = [window.media[0]]

    window._start_processing_thread()

    assert len(_CapturedThread.started) == 1
    assert window.is_processing is True
    assert sys.modules["torch"] is torch_module
    assert sys.modules["pyannote.audio"] is pyannote_module


def test_pyannote_31_prepares_missing_torch_runtime_before_processing(window, monkeypatch):
    from src.gui import device_dialog
    from src.utils import runtime_manager

    calls = []
    monkeypatch.setattr(runtime_manager, "torch_is_available", lambda: False)
    monkeypatch.setattr(device_dialog, "ensure_device_ready", lambda parent=None: calls.append(parent) or "cpu")
    monkeypatch.setattr(runtime_manager, "switch_runtime", lambda variant: calls.append(variant))
    window.asr_backend = "onnx"
    window.enable_diarization = True
    window.diarization_backend = "pyannote-3.1"
    window.files_to_process = [window.media[0]]

    window._start_processing_thread()

    assert calls == [window, "cpu"]
    assert len(_CapturedThread.started) == 1


def test_cancelling_pyannote_31_runtime_install_does_not_start_processing(window, monkeypatch):
    from src.gui import device_dialog
    from src.utils import runtime_manager

    monkeypatch.setattr(runtime_manager, "torch_is_available", lambda: False)
    monkeypatch.setattr(device_dialog, "ensure_device_ready", lambda parent=None: None)
    monkeypatch.setattr(
        runtime_manager, "switch_runtime",
        lambda _variant: pytest.fail("cancelled installation must not switch runtimes"),
    )
    window.enable_diarization = True
    window.diarization_backend = "pyannote-3.1"
    window.files_to_process = [window.media[0]]

    window._start_processing_thread()

    assert not _CapturedThread.started
    assert window.is_processing is False


def test_pyannote_31_keeps_an_already_available_torch_runtime(window, monkeypatch):
    from src.gui import device_dialog
    from src.utils import runtime_manager

    monkeypatch.setattr(runtime_manager, "torch_is_available", lambda: True)
    monkeypatch.setattr(
        device_dialog, "ensure_device_ready",
        lambda parent=None: pytest.fail("available torch must not be reinstalled"),
    )
    monkeypatch.setattr(
        runtime_manager, "switch_runtime",
        lambda _variant: pytest.fail("available torch must not be switched"),
    )
    window.enable_diarization = True
    window.diarization_backend = "pyannote-3.1"
    window.files_to_process = [window.media[0]]

    window._start_processing_thread()

    assert len(_CapturedThread.started) == 1
