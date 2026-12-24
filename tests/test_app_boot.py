import json
import sys
import types

import pytest

import app


def test_prepare_torch_runtime_switches_saved_runtime_before_model_import():
    calls = []
    runtime_manager = types.SimpleNamespace(
        get_selected_variant=lambda: "cpu",
        is_installed=lambda variant: variant == "cpu",
        torch_is_available=lambda: True,
        switch_runtime=lambda variant: calls.append(variant),
    )

    ready = app._prepare_torch_runtime(runtime_manager, lambda: pytest.fail("unexpected chooser"))

    assert ready is True
    assert calls == ["cpu"]


@pytest.fixture(autouse=True)
def isolate_saved_boot_settings(monkeypatch, tmp_path):
    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path))


def test_boot_does_not_require_torch_when_mlx_is_available(monkeypatch):
    monkeypatch.setattr(app, "ASR_BACKEND", "auto")
    monkeypatch.setattr(app, "_is_mlx_available", lambda: True)
    monkeypatch.setattr(app.sys, "platform", "darwin", raising=False)
    monkeypatch.setattr(app.platform, "machine", lambda: "arm64")

    assert app._boot_requires_torch() is False


def test_boot_requires_torch_when_auto_and_mlx_is_unavailable(monkeypatch):
    monkeypatch.setattr(app, "ASR_BACKEND", "auto")
    monkeypatch.setattr(app, "_is_mlx_available", lambda: False)
    monkeypatch.setattr(app.sys, "platform", "darwin", raising=False)
    monkeypatch.setattr(app.platform, "machine", lambda: "arm64")

    assert app._boot_requires_torch() is True


def test_boot_does_not_require_torch_for_explicit_onnx(monkeypatch):
    monkeypatch.setattr(app, "ASR_BACKEND", "onnx")

    assert app._boot_requires_torch() is False


def test_boot_still_requires_torch_for_non_macos_auto_before_quality_gate(monkeypatch):
    monkeypatch.setattr(app, "ASR_BACKEND", "auto")
    monkeypatch.setattr(app, "_is_onnx_available", lambda: True)
    monkeypatch.setattr(app.sys, "platform", "linux", raising=False)

    assert app._boot_requires_torch() is True


def test_boot_uses_saved_onnx_backend_before_torch_activation(monkeypatch, tmp_path):
    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path))
    monkeypatch.setattr(app, "ASR_BACKEND", "pytorch")
    (tmp_path / "user_settings.json").write_text(
        json.dumps({"asr_backend": "onnx"}),
        encoding="utf-8",
    )

    assert app._boot_requires_torch() is False


def test_boot_uses_terminal_selection_before_first_desktop_save(monkeypatch, tmp_path):
    monkeypatch.setattr(app, "ASR_BACKEND", "pytorch")
    (tmp_path / "tui_settings.json").write_text('{"backend":"onnx","onnx_provider":"cpu"}')
    assert not app._boot_requires_torch()
    assert app._saved_onnx_provider() == "cpu"


def test_saved_onnx_provider_is_read_without_qt_or_torch(monkeypatch, tmp_path):
    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path))
    (tmp_path / "user_settings.json").write_text(
        json.dumps({"onnx_provider": "CUDA"}),
        encoding="utf-8",
    )

    assert app._saved_onnx_provider() == "cuda"


def test_onnx_auto_activates_an_installed_selected_cuda_runtime(monkeypatch):
    fake_rm = type(
        "RuntimeManager",
        (),
        {
            "get_selected_variant": staticmethod(lambda: "cu124"),
            "is_installed": staticmethod(lambda variant: variant == "cu124"),
            "torch_device_for": staticmethod(lambda variant: "cuda"),
        },
    )
    monkeypatch.setattr(app.sys, "platform", "win32", raising=False)

    assert app._installed_onnx_cuda_variant("auto", runtime_manager=fake_rm) == "cu124"


def test_onnx_cpu_does_not_activate_or_download_cuda_runtime(monkeypatch):
    class RuntimeManager:
        @staticmethod
        def get_selected_variant():
            raise AssertionError("CPU provider must not inspect/install CUDA runtime")

    monkeypatch.setattr(app.sys, "platform", "linux", raising=False)

    assert app._installed_onnx_cuda_variant("cpu", runtime_manager=RuntimeManager) is None


def test_onnx_auto_does_not_download_when_cuda_runtime_is_missing(monkeypatch):
    fake_rm = type(
        "RuntimeManager",
        (),
        {
            "get_selected_variant": staticmethod(lambda: "cu128"),
            "is_installed": staticmethod(lambda _variant: False),
            "torch_device_for": staticmethod(lambda _variant: "cuda"),
        },
    )
    monkeypatch.setattr(app.sys, "platform", "linux", raising=False)

    assert app._installed_onnx_cuda_variant("auto", runtime_manager=fake_rm) is None


def test_gui_data_directory_argument_is_not_treated_as_an_open_path(tmp_path):
    media = tmp_path / "audio.wav"
    media.write_bytes(b"audio")

    argv = ["app.py", "--data-dir", str(tmp_path), str(media)]

    assert app._qt_argv(argv) == ["app.py", str(media)]
    assert app._argv_open_paths(argv) == [str(media)]


def test_gui_and_launcher_share_one_argv_parser(tmp_path):
    """У app_qt была своя копия разбора argv без `--data-dir`: папку данных
    окно открывало как входные файлы и сканировало её на медиа."""
    from src.gui import app_qt, single_instance

    media = tmp_path / "audio.wav"
    media.write_bytes(b"audio")
    argv = ["app.py", "--data-dir", str(tmp_path), str(media), f"--data-dir={tmp_path}"]

    assert single_instance.argv_open_paths(argv) == [str(media)]
    assert app._argv_open_paths is single_instance.argv_open_paths
    assert app._qt_argv is single_instance.qt_argv
    assert app_qt.argv_open_paths is single_instance.argv_open_paths


def test_launcher_creates_the_file_open_aware_application(tmp_path):
    """app.py создавал обычный QApplication, и run_qt_app не подключал
    открытие файлов из Finder/Dock (isinstance(app, GigaApplication) == False)."""
    import os
    import subprocess
    import textwrap
    from pathlib import Path

    media = tmp_path / "dropped.wav"
    media.write_bytes(b"audio")
    script = textwrap.dedent(
        f"""
        import app
        from PyQt6.QtCore import QEvent, QUrl

        class FileOpen:  # QFileOpenEvent в PyQt6 не создаётся из Python
            def type(self):
                return QEvent.Type.FileOpen

            def url(self):
                return QUrl.fromLocalFile({str(media)!r})

        qt_app = app._create_qt_application(["app.py"])
        print(type(qt_app).__name__)
        qt_app.event(FileOpen())
        print(qt_app.take_pending_open_paths())
        """
    )
    env = dict(os.environ, QT_QPA_PLATFORM="offscreen", GIGAAM_CONFIG_DIR=str(tmp_path / "config"))
    result = subprocess.run(
        [sys.executable, "-c", script],
        cwd=Path(app.__file__).resolve().parent,
        capture_output=True,
        text=True,
        env=env,
        timeout=120,
    )

    assert result.returncode == 0, result.stderr[-2000:]
    lines = result.stdout.strip().splitlines()
    assert lines[-2] == "GigaApplication"
    assert lines[-1] == repr([str(media)])


def test_first_portable_launch_recovers_unavailable_saved_root_before_model_download(
    tmp_path, monkeypatch
):
    from src import config

    selected = tmp_path / "portable"
    calls = []
    monkeypatch.setattr(config, "ONNX_MODEL_DIR", None)
    monkeypatch.setattr(config, "_AUTO_HF_HOME", None)

    class FakeMessageBox:
        class StandardButton:
            Yes = 1
            No = 2

        @staticmethod
        def question(*_args, **_kwargs):
            return FakeMessageBox.StandardButton.Yes

    fake_widgets = types.SimpleNamespace(
        QFileDialog=types.SimpleNamespace(
            getExistingDirectory=lambda *_args, **_kwargs: str(selected)
        ),
        QMessageBox=FakeMessageBox,
    )
    monkeypatch.setitem(sys.modules, "PyQt6.QtWidgets", fake_widgets)
    monkeypatch.setattr(app.sys, "frozen", True, raising=False)
    monkeypatch.delenv("GIGAAM_DATA_DIR", raising=False)
    monkeypatch.setenv(app.DATA_DIR_RECOVERY_ENV, "1")
    monkeypatch.setattr(app, "has_data_dir_selection", lambda: True)
    monkeypatch.setattr(
        app,
        "apply_data_dir",
        lambda path, **kwargs: (
            monkeypatch.setenv("ONNX_MODEL_DIR", str(selected / "models" / "onnx")),
            calls.append(("apply", path, kwargs)),
        )[-1],
    )
    monkeypatch.setattr(
        app,
        "save_data_dir_selection",
        lambda path: calls.append(("save", path)),
    )

    assert app._offer_data_directory_on_first_portable_launch() == str(selected)
    assert calls == [
        ("apply", str(selected), {}),
        ("save", str(selected)),
    ]
    assert config.ONNX_MODEL_DIR == str(selected / "models" / "onnx")


@pytest.mark.parametrize("explicit", [
    None, "HF_HOME", "HF_HUB_CACHE", "HUGGINGFACE_HUB_CACHE", "HF_MODULES_CACHE",
    "TRANSFORMERS_CACHE", "PYTORCH_TRANSFORMERS_CACHE", "PYTORCH_PRETRAINED_BERT_CACHE",
])
def test_first_portable_directory_choice_respects_explicit_hf_settings(tmp_path, monkeypatch, explicit):
    import os

    from huggingface_hub import constants

    from src import config
    from src.utils.model_cache import hf_hub_cache_dir

    selected = tmp_path / "chosen"
    previous = tmp_path / "old-default"
    override = tmp_path / "explicit"
    for key in (
        "HF_HOME", "HF_HUB_CACHE", "HUGGINGFACE_HUB_CACHE", "TRANSFORMERS_CACHE",
        "PYTORCH_TRANSFORMERS_CACHE", "PYTORCH_PRETRAINED_BERT_CACHE", "HF_MODULES_CACHE",
        "GIGAAM_DATA_DIR", "GIGAAM_RUNTIME_DIR", "GIGAAM_PYTORCH_MODEL_DIR",
        "TORCH_HOME", "NEMO_HOME", "GIGAAM_DEEPFILTER_DIR", "ONNX_MODEL_DIR", "PYANNOTE_CACHE",
        app.DATA_DIR_RECOVERY_ENV,
    ):
        monkeypatch.setenv(key, "test-previous-value")
        monkeypatch.delenv(key)
    monkeypatch.setattr(config, "_AUTO_HF_HOME", str(previous))
    monkeypatch.setattr(constants, "HF_HUB_CACHE", str(previous / "hub"))
    monkeypatch.setenv("HF_HOME", str(previous))
    if explicit:
        monkeypatch.setenv(explicit, str(override))
        if explicit == "HF_HOME":
            monkeypatch.setattr(config, "_AUTO_HF_HOME", None)
    monkeypatch.setattr(config, "ONNX_MODEL_DIR", None)
    monkeypatch.setattr(app.sys, "frozen", True, raising=False)
    monkeypatch.setattr(app, "has_data_dir_selection", lambda: False)
    monkeypatch.setattr(app, "save_data_dir_selection", lambda _path: None)

    class MessageBox:
        class StandardButton:
            Yes = 1
            No = 2

        @staticmethod
        def question(*_args, **_kwargs):
            return MessageBox.StandardButton.Yes

    monkeypatch.setitem(sys.modules, "PyQt6.QtWidgets", types.SimpleNamespace(
        QFileDialog=types.SimpleNamespace(getExistingDirectory=lambda *_args, **_kwargs: str(selected)),
        QMessageBox=MessageBox,
    ))
    assert app._offer_data_directory_on_first_portable_launch() == str(selected)
    assert os.environ["GIGAAM_DATA_DIR"] == str(selected)
    assert config.ONNX_MODEL_DIR == str(selected / "models" / "onnx")
    if explicit:
        assert os.environ[explicit] == str(override)
    if explicit in ("HF_HUB_CACHE", "HUGGINGFACE_HUB_CACHE"):
        expected_hub = override
    elif explicit == "HF_HOME":
        expected_hub = override / "hub"
    else:
        expected_hub = selected / "models" / "huggingface" / "hub"
    assert hf_hub_cache_dir() == expected_hub
    assert os.environ["PYANNOTE_CACHE"] == str(expected_hub)
    if explicit != "TRANSFORMERS_CACHE":
        expected_transformers = (
            override if explicit in ("PYTORCH_TRANSFORMERS_CACHE", "PYTORCH_PRETRAINED_BERT_CACHE")
            else expected_hub
        )
        assert os.environ["TRANSFORMERS_CACHE"] == str(expected_transformers)
    if explicit != "HF_MODULES_CACHE":
        hf_home = override if explicit == "HF_HOME" else selected / "models" / "huggingface"
        assert os.environ["HF_MODULES_CACHE"] == str(hf_home / "modules")


def test_failed_portable_directory_choice_restores_auto_hf_home(tmp_path, monkeypatch):
    import os

    from src import config

    original = str(tmp_path / "default")
    monkeypatch.setattr(config, "_AUTO_HF_HOME", original)
    monkeypatch.setenv("HF_HOME", original)
    monkeypatch.delenv("GIGAAM_DATA_DIR", raising=False)
    monkeypatch.delenv(app.DATA_DIR_RECOVERY_ENV, raising=False)
    monkeypatch.setattr(app.sys, "frozen", True, raising=False)
    monkeypatch.setattr(app, "has_data_dir_selection", lambda: False)

    class MessageBox:
        class StandardButton:
            Yes = 1
            No = 2

        @staticmethod
        def question(*_args, **_kwargs):
            return MessageBox.StandardButton.Yes

    monkeypatch.setitem(sys.modules, "PyQt6.QtWidgets", types.SimpleNamespace(
        QFileDialog=types.SimpleNamespace(getExistingDirectory=lambda *_args, **_kwargs: str(tmp_path / "chosen")),
        QMessageBox=MessageBox,
    ))

    def fail(_path):
        raise OSError("disk unavailable")

    monkeypatch.setattr(app, "apply_data_dir", fail)
    with pytest.raises(OSError, match="disk unavailable"):
        app._offer_data_directory_on_first_portable_launch()
    assert os.environ["HF_HOME"] == original
