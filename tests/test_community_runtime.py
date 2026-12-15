"""Atomic, isolated Community-1 environment preparation."""

import json
import os
import runpy
import shutil
import subprocess
import sys
import venv
from pathlib import Path
from types import SimpleNamespace

import pytest

from src.core.diarization import community_runtime
from src.core.model_preparation import PreparationCancelled, PreparationState


def test_runtime_install_publishes_only_completed_venv(tmp_path, monkeypatch):
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.delenv("GIGAAM_COMMUNITY_PYTHON", raising=False)
    monkeypatch.setattr(community_runtime, "_bootstrap_python", lambda _cancel: "/test/python")
    monkeypatch.setattr(community_runtime, "_managed_runtime_usable", lambda python: python.is_file())
    calls = []

    class Installer:
        def __init__(self, command, **kwargs):
            assert not (tmp_path / "community-1" / "current.json").exists()
            assert "HF_TOKEN" not in kwargs["env"]
            calls.append((command, kwargs))
            python = community_runtime._venv_python(Path(command[-1]))
            python.parent.mkdir(parents=True)
            python.touch()

        def wait(self, timeout=None):
            return 0

        def poll(self):
            return 0

    monkeypatch.setattr(community_runtime.subprocess, "Popen", Installer)
    events = []
    result = community_runtime.ensure_runtime(lambda state, **kwargs: events.append(state), lambda: False)
    marker = json.loads((tmp_path / "community-1" / "current.json").read_text())

    assert result == community_runtime._venv_python(tmp_path / "community-1" / "versions" / marker["directory"])
    assert result.is_file()
    assert community_runtime.runtime_python() == result
    assert community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: False) == result
    assert len(calls) == 1
    assert events == [PreparationState.DOWNLOADING]


def test_cancelled_install_terminates_child_and_leaves_no_published_venv(tmp_path, monkeypatch):
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.delenv("GIGAAM_COMMUNITY_PYTHON", raising=False)
    monkeypatch.setattr(community_runtime, "_bootstrap_python", lambda _cancel: "/test/python")
    state = {"cancel": False, "terminated": False, "target": None}

    class Installer:
        def __init__(self, command, **_kwargs):
            state["target"] = Path(command[-1])

        def wait(self, timeout=None):
            state["cancel"] = True
            raise subprocess.TimeoutExpired("installer", timeout)

        def poll(self):
            return -15 if state["terminated"] else None

    def terminate(_process):
        state["terminated"] = True

    monkeypatch.setattr(community_runtime.subprocess, "Popen", Installer)
    monkeypatch.setattr(community_runtime, "_terminate_install", terminate)
    with pytest.raises(PreparationCancelled):
        community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: state["cancel"])

    assert state["terminated"]
    assert not state["target"].exists()
    assert not (tmp_path / "community-1" / "current.json").exists()


def test_incomplete_managed_runtime_is_replaced_without_modifying_it(tmp_path, monkeypatch):
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.delenv("GIGAAM_COMMUNITY_PYTHON", raising=False)
    old = community_runtime._venv_python(tmp_path / "community-1")
    old.parent.mkdir(parents=True)
    old.write_text("incomplete environment")
    monkeypatch.setattr(community_runtime, "_bootstrap_python", lambda _cancel: sys.executable)
    monkeypatch.setattr(community_runtime, "_managed_runtime_usable", lambda python: python != old and python.is_file())

    class Installer:
        def __init__(self, command, **_kwargs):
            python = community_runtime._venv_python(Path(command[-1]))
            python.parent.mkdir(parents=True)
            python.touch()

        def wait(self, timeout=None):
            return 0

        def poll(self):
            return 0

    monkeypatch.setattr(community_runtime.subprocess, "Popen", Installer)
    result = community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: False)
    assert result != old and result.is_file()
    assert old.read_text() == "incomplete environment"
    assert community_runtime.runtime_python() == result


@pytest.mark.parametrize("legacy_has_metadata", [False, True])
def test_incomplete_managed_venv_is_replaced_before_worker_start(tmp_path, monkeypatch, legacy_has_metadata):
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.delenv("GIGAAM_COMMUNITY_PYTHON", raising=False)

    def create_runtime(directory, *, metadata, modules):
        venv.create(directory, with_pip=False)
        site = directory / (
            "Lib/site-packages" if os.name == "nt"
            else f"lib/python{sys.version_info.major}.{sys.version_info.minor}/site-packages"
        )
        if metadata:
            info = site / "pyannote_audio-4.0.7.dist-info"
            info.mkdir()
            (info / "METADATA").write_text(
                "Metadata-Version: 2.1\nName: pyannote.audio\nVersion: 4.0.7\n", encoding="utf-8"
            )
        for name in ("soundfile", "torch"):
            (site / f"{name}.py").write_text("", encoding="utf-8")
        if modules:
            audio = site / "pyannote" / "audio"
            audio.mkdir(parents=True)
            (audio.parent / "__init__.py").write_text("", encoding="utf-8")
            (audio / "__init__.py").write_text("class Pipeline: pass\n", encoding="utf-8")
        return community_runtime._venv_python(directory)

    def worker_error(python):
        worker = Path(community_runtime.__file__).with_name("community_worker.py")
        result = subprocess.run(
            [str(python), "-I", str(worker)],
            input=json.dumps({"action": "prepare", "model_dir": str(tmp_path / "missing-model")}) + "\n",
            text=True,
            capture_output=True,
            check=True,
            timeout=15,
        )
        return json.loads(result.stdout)

    legacy = create_runtime(tmp_path / "community-1", metadata=legacy_has_metadata, modules=not legacy_has_metadata)
    error = worker_error(legacy)
    assert error["kind"] == "runtime"
    expected = "No module named 'pyannote'" if legacy_has_metadata else "No package metadata was found for pyannote.audio"
    assert expected in error["message"]

    monkeypatch.setattr(community_runtime, "_bootstrap_python", lambda _cancel: "test-bootstrap")
    original_popen = subprocess.Popen

    def install(command, *args, **kwargs):
        if command[0] != "test-bootstrap":
            return original_popen(command, *args, **kwargs)
        create_runtime(Path(command[-1]), metadata=True, modules=True)
        return SimpleNamespace(wait=lambda timeout=None: 0, poll=lambda: 0)

    monkeypatch.setattr(community_runtime.subprocess, "Popen", install)
    result = community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: False)
    assert result != legacy
    assert community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: False) == result
    assert worker_error(legacy) == error
    prepared = worker_error(result)
    assert prepared["kind"] == "model"
    assert "config.yaml" in prepared["message"]


def test_explicit_runtime_is_never_repaired_or_replaced(tmp_path, monkeypatch):
    override = tmp_path / "user-python"
    override.write_text("user-managed")
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", str(override))
    monkeypatch.setattr(community_runtime, "_managed_runtime_usable", lambda _python: pytest.fail("must not probe"))
    monkeypatch.setattr(community_runtime, "_windows_cuda_variant", lambda *_args: pytest.fail("must not probe"))
    assert community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: False) == override
    assert override.read_text() == "user-managed"


def test_install_hint_reports_effective_runtime_selection(monkeypatch, tmp_path):
    monkeypatch.delenv("GIGAAM_COMMUNITY_PYTHON", raising=False)
    assert "GIGAAM_COMMUNITY_PYTHON сейчас не задана" in community_runtime.install_hint()

    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path))
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", str(tmp_path / "custom-python"))
    hint = community_runtime.install_hint()
    assert "GIGAAM_COMMUNITY_PYTHON сейчас задана" in hint
    assert "не изменяется автоматически" in hint
    assert ".env" in hint
    assert str(tmp_path / ".env") in hint


def test_persistent_env_override_keeps_incomplete_runtime_and_explains_why(tmp_path):
    root = tmp_path / "runtimes"
    override_root = tmp_path / "custom runtime"
    venv.create(override_root, with_pip=False)
    override = community_runtime._venv_python(override_root)
    config = tmp_path / "config"
    config.mkdir()
    env_file = config / ".env"
    original = f"GIGAAM_COMMUNITY_PYTHON={override}\n"
    env_file.write_text(original, encoding="utf-8")
    env = os.environ.copy()
    for key in ("GIGAAM_COMMUNITY_PYTHON", "HF_TOKEN", "HUGGING_FACE_HUB_TOKEN", "PYTHONPATH", "PYTHONHOME"):
        env.pop(key, None)
    env.update({
        "GIGAAM_CONFIG_DIR": str(config),
        "GIGAAM_DATA_DIR": str(tmp_path / "data"),
        "GIGAAM_RUNTIME_DIR": str(root),
        "HF_HOME": str(tmp_path / "hf"),
        "GIGAAM_COMMUNITY_MODEL_DIR": str(tmp_path / "missing-model"),
    })
    script = """
import json
import src.config
from src.core.diarization.community_backend import CommunityDiarizationManager
try:
    CommunityDiarizationManager(device="cpu").prepare()
except RuntimeError as exc:
    print(json.dumps(str(exc)))
else:
    raise SystemExit("expected incomplete runtime error")
"""
    result = subprocess.run(
        [sys.executable, "-c", script], env=env, text=True, capture_output=True,
        check=True, timeout=30,
    )
    error = json.loads(result.stdout.splitlines()[-1])

    assert "No package metadata was found for pyannote.audio" in error
    assert str(override) in error
    assert str(env_file) in error
    assert "не изменяется автоматически" in error
    assert env_file.read_text(encoding="utf-8") == original
    assert override.is_file()
    assert not (root / "community-1" / "current.json").exists()


def test_missing_override_never_replaces_user_environment(tmp_path, monkeypatch):
    override = tmp_path / "custom" / "python"
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", str(override))
    with pytest.raises(RuntimeError, match="GIGAAM_COMMUNITY_PYTHON"):
        community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: False)
    assert not override.exists()
    assert not (tmp_path / "community-1" / "current.json").exists()


def test_windows_frozen_install_discovers_python_exe_on_path(tmp_path, monkeypatch):
    python = tmp_path / "python.exe"
    python.touch()
    monkeypatch.setenv("PATH", str(tmp_path))
    monkeypatch.setattr(community_runtime, "sys", SimpleNamespace(platform="win32", frozen=True))
    monkeypatch.setattr(community_runtime.subprocess, "run", lambda *args, **kwargs: SimpleNamespace(returncode=0))

    assert community_runtime._bootstrap_python(lambda: False) == str(python)


def test_windows_frozen_install_discovers_registered_python_with_launcher(tmp_path, monkeypatch):
    (tmp_path / "py.exe").touch()
    monkeypatch.setenv("PATH", str(tmp_path))
    monkeypatch.setattr(community_runtime, "sys", SimpleNamespace(platform="win32", frozen=True))
    monkeypatch.setattr(
        community_runtime.subprocess, "run",
        lambda *args, **kwargs: SimpleNamespace(returncode=0, stdout="C:\\Python311\\python.exe\n"),
    )

    assert community_runtime._bootstrap_python(lambda: False) == r"C:\Python311\python.exe"


def test_windows_bootstrap_ignores_current_and_relative_path_entries(tmp_path, monkeypatch):
    current = tmp_path / "current"
    current.mkdir()
    (current / "py.exe").touch()
    (current / "python.exe").touch()
    installed = tmp_path / "installed"
    installed.mkdir()
    trusted = installed / "python.exe"
    trusted.touch()
    monkeypatch.chdir(current)
    monkeypatch.setenv("PATH", os.pathsep.join(["", ".", "relative", str(installed)]))
    monkeypatch.setattr(community_runtime, "sys", SimpleNamespace(platform="win32", frozen=True))
    commands = []
    monkeypatch.setattr(
        community_runtime.subprocess, "run",
        lambda args, **kwargs: (commands.append(args) or SimpleNamespace(returncode=0)),
    )

    assert community_runtime._bootstrap_python(lambda: False) == str(trusted)
    assert [command[0] for command in commands] == [str(trusted)]


def test_missing_bootstrap_python_is_reported_without_creating_a_venv(tmp_path, monkeypatch):
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.delenv("GIGAAM_COMMUNITY_PYTHON", raising=False)
    monkeypatch.setattr(community_runtime, "_bootstrap_python", lambda _cancel: None)
    with pytest.raises(RuntimeError, match="Python 3.10–3.13"):
        community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: False)
    assert not (tmp_path / "community-1" / "current.json").exists()
    assert not (tmp_path / "community-1" / "versions").exists()

def test_intel_macos_does_not_attempt_unsupported_runtime_install(tmp_path, monkeypatch):
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.delenv("GIGAAM_COMMUNITY_PYTHON", raising=False)
    monkeypatch.setattr(community_runtime.sys, "platform", "darwin")
    monkeypatch.setattr(community_runtime.platform, "machine", lambda: "x86_64")
    with pytest.raises(RuntimeError, match="Intel macOS"):
        community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: False)
    assert not (tmp_path / "community-1").exists()



def test_collected_community_files_form_a_working_worker_layout(tmp_path):
    collector = runpy.run_path("packaging/_spec_common.py")["collect_community_runtime_files"]
    for source, destination in collector(Path.cwd()):
        target = tmp_path / destination
        target.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, target / Path(source).name)
    directory = tmp_path / "src/core/diarization"
    result = subprocess.run(
        [sys.executable, str(directory / "community_worker.py")],
        input='{"action":"invalid"}\n', text=True, capture_output=True, check=True,
    )
    assert json.loads(result.stdout)["event"] == "error"
    installer = subprocess.run(
        [sys.executable, str(directory / "install_community_runtime.py"), "--help"],
        text=True, capture_output=True, check=True,
    )
    assert "directory" in installer.stdout
    assert (directory / "requirements-community.txt").is_file()


@pytest.mark.parametrize(("selected", "expected"), [("cu124", "cu126"), ("cu128", "cu128")])
@pytest.mark.parametrize("succeeds", [True, False])
def test_windows_cuda_replaces_managed_cpu_runtime_only_after_success(
    tmp_path, monkeypatch, selected, expected, succeeds,
):
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.delenv("GIGAAM_COMMUNITY_PYTHON", raising=False)
    monkeypatch.setattr(community_runtime.sys, "platform", "win32")
    monkeypatch.setattr(community_runtime.platform, "machine", lambda: "AMD64")
    monkeypatch.setattr(community_runtime, "get_selected_variant", lambda: selected)
    monkeypatch.setattr(community_runtime, "_bootstrap_python", lambda _cancel: "test-bootstrap")
    monkeypatch.setattr(community_runtime, "_managed_runtime_usable", lambda python: python.is_file())
    monkeypatch.setattr(
        community_runtime, "_managed_cuda_build",
        lambda python, variant: python.is_file() and python.read_text() == variant,
    )
    root = tmp_path / "community-1"
    old = root / "versions" / "install-old"
    old_python = community_runtime._venv_python(old)
    old_python.parent.mkdir(parents=True)
    old_python.write_text("cpu")
    marker = root / "current.json"
    marker.write_text(json.dumps({"directory": old.name}))

    class Installer:
        def __init__(self, command, **_kwargs):
            assert command[-3:-1] == ["--torch-variant", expected]
            assert json.loads(marker.read_text())["directory"] == old.name
            python = community_runtime._venv_python(Path(command[-1]))
            python.parent.mkdir(parents=True)
            python.write_text(expected)

        def wait(self, timeout=None):
            return 0 if succeeds else 1

        def poll(self):
            return 0 if succeeds else 1

    monkeypatch.setattr(community_runtime.subprocess, "Popen", Installer)
    if succeeds:
        result = community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: False)
        assert result.read_text() == expected
        assert json.loads(marker.read_text())["directory"] != old.name
    else:
        with pytest.raises(RuntimeError, match="Не удалось установить") as error:
            community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: False)
        assert f"--torch-variant {expected}" in str(error.value)
        assert "GIGAAM_COMMUNITY_PYTHON" in str(error.value)
        assert json.loads(marker.read_text())["directory"] == old.name
    assert old_python.read_text() == "cpu"


def test_windows_explicit_cpu_selection_does_not_trigger_cuda_install(monkeypatch):
    monkeypatch.setattr(community_runtime.sys, "platform", "win32")
    monkeypatch.setattr(community_runtime.platform, "machine", lambda: "AMD64")
    monkeypatch.setattr(community_runtime, "get_selected_variant", lambda: "cpu")
    monkeypatch.setattr(
        community_runtime, "detect_recommended_variant",
        lambda: pytest.fail("explicit CPU selection should not probe the GPU"),
    )
    assert community_runtime._windows_cuda_variant() is None


def test_explicit_cpu_device_never_installs_a_cuda_runtime(tmp_path, monkeypatch):
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.delenv("GIGAAM_COMMUNITY_PYTHON", raising=False)
    monkeypatch.setattr(community_runtime.sys, "platform", "win32")
    monkeypatch.setattr(community_runtime.platform, "machine", lambda: "AMD64")
    monkeypatch.setattr(
        community_runtime, "get_selected_variant",
        lambda: pytest.fail("explicit CPU request should not inspect the GPU preference"),
    )
    existing = community_runtime._venv_python(tmp_path / "community-1")
    existing.parent.mkdir(parents=True)
    existing.write_text("cpu")
    monkeypatch.setattr(community_runtime, "_managed_runtime_usable", lambda python: python.is_file())
    assert community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: False, device="cpu") == existing


def test_explicit_cuda_device_can_override_the_main_cpu_preference(monkeypatch):
    monkeypatch.setattr(community_runtime.sys, "platform", "win32")
    monkeypatch.setattr(community_runtime.platform, "machine", lambda: "AMD64")
    monkeypatch.setattr(community_runtime, "get_selected_variant", lambda: "cpu")
    monkeypatch.setattr(community_runtime, "detect_recommended_variant", lambda: "cu128")
    assert community_runtime._windows_cuda_variant("cuda:0") == "cu128"


def test_auto_device_detects_windows_nvidia_when_no_runtime_was_selected(monkeypatch):
    monkeypatch.setattr(community_runtime.sys, "platform", "win32")
    monkeypatch.setattr(community_runtime.platform, "machine", lambda: "AMD64")
    monkeypatch.setattr(community_runtime, "get_selected_variant", lambda: None)
    monkeypatch.setattr(community_runtime, "detect_recommended_variant", lambda: "cu124")
    assert community_runtime._windows_cuda_variant() == "cu126"


@pytest.mark.parametrize("variant", ["cu126", "cu128"])
def test_installer_requests_matching_cuda_torch_before_pyannote_requirements(
    tmp_path, monkeypatch, variant,
):
    from src.core.diarization import install_community_runtime as installer

    calls = []
    monkeypatch.setattr(installer.sys, "argv", ["installer", "--torch-variant", variant, str(tmp_path / "venv")])
    monkeypatch.setattr(installer.venv, "EnvBuilder", lambda **_kwargs: SimpleNamespace(create=lambda _path: None))
    monkeypatch.setattr(installer.subprocess, "run", lambda command, **_kwargs: calls.append(command))
    assert installer.main() == 0
    assert f"torch==2.8.0+{variant}" in calls[0]
    assert f"torchaudio==2.8.0+{variant}" in calls[0]
    assert f"https://download.pytorch.org/whl/{variant}" in calls[0]
    assert "-r" in calls[1]
    assert "torch.version.cuda" in calls[2][-1]


def test_success_without_metadata_does_not_replace_published_environment(tmp_path, monkeypatch):
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.delenv("GIGAAM_COMMUNITY_PYTHON", raising=False)
    monkeypatch.setattr(community_runtime, "_bootstrap_python", lambda _cancel: "test-bootstrap")
    root = tmp_path / "community-1"
    root.mkdir()
    marker = root / "current.json"
    marker.write_text(json.dumps({"directory": "install-old"}))
    installed = []
    original_popen = subprocess.Popen

    def without_packages(command, *args, **kwargs):
        if command[0] != "test-bootstrap":
            return original_popen(command, *args, **kwargs)
        installed.append(Path(command[-1]))
        venv.create(installed[0], with_pip=False)
        return SimpleNamespace(wait=lambda timeout=None: 0, poll=lambda: 0)

    monkeypatch.setattr(community_runtime.subprocess, "Popen", without_packages)
    with pytest.raises(RuntimeError, match="pyannote.audio"):
        community_runtime.ensure_runtime(lambda *_args, **_kwargs: None, lambda: False, device="cpu")
    assert json.loads(marker.read_text()) == {"directory": "install-old"}
    assert not installed[0].exists()


@pytest.mark.parametrize("override", [True, False])
def test_manual_install_hint_targets_a_separate_venv_even_without_cuda(tmp_path, monkeypatch, override):
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.delenv("GIGAAM_COMMUNITY_PYTHON", raising=False)
    root = tmp_path / "community-1"
    (root / "versions").mkdir(parents=True)
    if override:
        monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", str(community_runtime._venv_python(root)))
    hint = community_runtime.install_hint()
    target = root / "manual"
    assert str(target) in hint.splitlines()[1]
    assert f"GIGAAM_COMMUNITY_PYTHON={community_runtime._venv_python(target)}" in hint
    assert not target.exists()
