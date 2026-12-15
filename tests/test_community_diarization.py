"""Community-1 selection, isolated worker protocol, and opt-in real-model smoke."""

import os
import subprocess
import sys
import venv
from pathlib import Path

import pytest

from src.core.diarization import community_backend
from src.core.diarization.base import DiarizationBackend
from src.core.diarization.factory import create_diarization_backend
from src.core.diarization.names import normalize_diarization_backend
from src.core.model_preparation import PreparationState


@pytest.fixture(autouse=True)
def _isolate_environment(monkeypatch, request):
    if request.node.name != "test_community_real_model_offline_smoke":
        for name in ("GIGAAM_COMMUNITY_MODEL_DIR", "GIGAAM_COMMUNITY_PYTHON", "HF_TOKEN"):
            monkeypatch.delenv(name, raising=False)


@pytest.mark.parametrize("backend", ["pyannote-community", "pyannote"])
def test_community_factory_migrates_old_name_and_keeps_onnx_model_dir_separate(tmp_path, backend):
    snapshot = tmp_path / "community"
    manager = create_diarization_backend(
        backend,
        hf_token="test-token",
        device="cpu",
        model_dir=str(tmp_path / "onnx"),
        community_model_dir=str(snapshot),
    )
    assert normalize_diarization_backend("pyannote-community") == "pyannote-community"
    assert normalize_diarization_backend(None) == "pyannote-community"
    assert normalize_diarization_backend("pyannote") == "pyannote-community"
    assert manager.backend == "pyannote-community"
    assert isinstance(manager, DiarizationBackend)
    assert manager.model_dir == snapshot
    assert manager.hf_token == "test-token"


def test_community_missing_runtime_explains_how_to_install(tmp_path, monkeypatch):
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", str(tmp_path / "missing-python"))
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.setattr(community_backend, "hf_repo_is_cached", lambda _repo: False)
    manager = create_diarization_backend("pyannote-community", hf_token="test-token", device="cpu")

    with pytest.raises(RuntimeError) as error:
        manager.prepare()

    assert "install_community_runtime.py" in str(error.value)
    assert "GIGAAM_COMMUNITY_PYTHON" in str(error.value)
    assert "test-token" not in str(error.value)


def test_community_process_passes_token_via_stdin_and_reuses_worker(tmp_path, monkeypatch):
    script = tmp_path / "protocol_worker.py"
    script.write_text(
        "import json, os, sys\n"
        "for line in sys.stdin:\n"
        "    request = json.loads(line)\n"
        "    if request['action'] == 'prepare':\n"
        "        assert request['token'] == 'secret-for-test'\n"
        "        assert not os.environ.get('HF_TOKEN')\n"
        "        print(json.dumps({'event': 'result', 'value': {'device': 'cpu'}}), flush=True)\n"
        "    else:\n"
        "        assert request['options'] == {'num_speakers': 2}\n"
        "        print(json.dumps({'event': 'progress'}), flush=True)\n"
        "        print(json.dumps({'event': 'result', 'value': [[4, 5, 'B'], [0, 1, 'A'], [2, 3, 'A']]}), flush=True)\n",
        encoding="utf-8",
    )
    monkeypatch.setenv("HF_TOKEN", "secret-for-test")
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", sys.executable)
    monkeypatch.setattr(community_backend, "_WORKER", script)
    monkeypatch.setattr(community_backend, "hf_repo_is_cached", lambda _repo: False)
    real_popen = subprocess.Popen
    processes = []

    def start(command, **kwargs):
        assert "secret-for-test" not in " ".join(map(str, command))
        assert "HF_TOKEN" not in kwargs["env"]
        process = real_popen(command, **kwargs)
        processes.append(process)
        return process

    monkeypatch.setattr(community_backend.subprocess, "Popen", start)
    manager = create_diarization_backend("pyannote-community", device="cpu")
    events = []
    progress = []
    try:
        manager.prepare(report=lambda state, **kwargs: events.append((state, kwargs)))
        first = manager.diarize("one.wav", num_speakers=2, progress_callback=lambda *args: progress.append(args))
        second = manager.diarize("two.wav", num_speakers=2)
        assert [(s.start, s.end, s.speaker) for s in first] == [
            (0.0, 1.0, "Спикер №1"),
            (2.0, 3.0, "Спикер №1"),
            (4.0, 5.0, "Спикер №2"),
        ]
        assert second == first
        assert progress == [(None, None, None)]
        assert [event[0] for event in events] == [
            PreparationState.DOWNLOADING, PreparationState.LOADING, PreparationState.LOADING,
        ]
        assert manager.device == "cpu"
        assert len(processes) == 1
    finally:
        manager.unload()
    assert processes[0].poll() is not None


@pytest.mark.parametrize(("selected", "requested", "expected"), [
    ("cpu", "auto", "cpu"), ("cu128", "auto", "cuda"), ("cpu", "cuda", "cuda"),
])
def test_windows_selected_cpu_controls_community_worker(tmp_path, monkeypatch, selected, requested, expected):
    from types import SimpleNamespace

    script = tmp_path / "device_worker.py"
    script.write_text(
        "import json, sys\n"
        "for line in sys.stdin:\n"
        "    req = json.loads(line)\n"
        "    device = 'cuda' if req['device'] == 'auto' else req['device']\n"
        "    print(json.dumps({'event': 'result', 'value': {'device': device}}), flush=True)\n",
        encoding="utf-8",
    )
    monkeypatch.setattr(community_backend, "sys", SimpleNamespace(platform="win32"))
    monkeypatch.setattr(community_backend, "get_selected_variant", lambda: selected)
    monkeypatch.setattr(community_backend, "ensure_runtime", lambda *_args, **_kwargs: Path(sys.executable))
    monkeypatch.setattr(community_backend, "_WORKER", script)
    monkeypatch.setattr(community_backend, "hf_repo_is_cached", lambda _repo: True)
    manager = create_diarization_backend("pyannote-community", device=requested)
    try:
        manager.prepare()
        assert manager.device == expected
    finally:
        manager.unload()


def test_offline_snapshot_needs_no_token_and_discard_stops_worker(tmp_path, monkeypatch):
    snapshot = tmp_path / "snapshot"
    snapshot.mkdir()
    (snapshot / "config.yaml").write_text("pipeline: {}", encoding="utf-8")
    script = tmp_path / "offline_worker.py"
    script.write_text(
        "import json, os, sys\n"
        "request = json.loads(sys.stdin.readline())\n"
        "assert request['token'] is None\n"
        "assert os.path.isfile(os.path.join(request['model_dir'], 'config.yaml'))\n"
        "print(json.dumps({'event': 'result', 'value': {'device': 'cpu'}}), flush=True)\n"
        "sys.stdin.read()\n",
        encoding="utf-8",
    )
    monkeypatch.delenv("HF_TOKEN", raising=False)
    monkeypatch.setenv("GIGAAM_COMMUNITY_MODEL_DIR", str(snapshot))
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", sys.executable)
    monkeypatch.setattr(community_backend, "_WORKER", script)
    manager = create_diarization_backend("pyannote-community", device="cpu")
    manager.prepare()
    process = manager._process
    del manager
    assert process.poll() is not None


def test_cancel_during_model_loading_stops_worker(tmp_path, monkeypatch):
    from src.core.model_preparation import PreparationCancelled

    script = tmp_path / "slow_worker.py"
    script.write_text(
        "import sys, time\n"
        "sys.stdin.readline()\n"
        "time.sleep(30)\n",
        encoding="utf-8",
    )
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", sys.executable)
    monkeypatch.setattr(community_backend, "_WORKER", script)
    monkeypatch.setattr(community_backend, "hf_repo_is_cached", lambda _repo: True)
    processes = []
    real_popen = subprocess.Popen

    def start(command, **kwargs):
        process = real_popen(command, **kwargs)
        processes.append(process)
        return process

    monkeypatch.setattr(community_backend.subprocess, "Popen", start)
    checks = iter((False, False, True))
    manager = create_diarization_backend("pyannote-community", device="cpu")
    with pytest.raises(PreparationCancelled):
        manager.prepare(cancel_check=lambda: next(checks, True))
    assert processes[0].poll() is not None


def test_community_worker_errors_redact_token_and_explain_missing_runtime(tmp_path, monkeypatch):
    script = tmp_path / "failure_worker.py"
    script.write_text(
        "import json, sys\n"
        "request = json.loads(sys.stdin.readline())\n"
        "print(json.dumps({'event': 'error', 'kind': 'runtime', 'message': 'failed: ' + request['token']}), flush=True)\n",
        encoding="utf-8",
    )
    monkeypatch.setattr(community_backend, "_WORKER", script)
    monkeypatch.setattr(community_backend, "hf_repo_is_cached", lambda _repo: True)
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", sys.executable)
    manager = create_diarization_backend("pyannote-community", hf_token="sensitive-test-token", device="cpu")

    with pytest.raises(RuntimeError) as error:
        manager.prepare()

    assert "sensitive-test-token" not in str(error.value)
    assert "[REDACTED]" in str(error.value)
    assert f"Использованный интерпретатор: {sys.executable}" in str(error.value)
    assert "install_community_runtime.py" in str(error.value)
    assert "удалите эту переменную" in str(error.value)


@pytest.fixture
def isolated_community_python(tmp_path):
    root = tmp_path / "runtime"
    venv.create(root, with_pip=False)
    site = root / (
        "Lib/site-packages" if os.name == "nt"
        else f"lib/python{sys.version_info.major}.{sys.version_info.minor}/site-packages"
    )
    info = site / "pyannote_audio-4.0.7.dist-info"
    info.mkdir()
    (info / "METADATA").write_text(
        "Metadata-Version: 2.1\nName: pyannote.audio\nVersion: 4.0.7\n", encoding="utf-8"
    )
    (site / "torch.py").write_text(
        "import os\n"
        "from types import SimpleNamespace\n"
        "__version__ = '2.8.0+cu128' if os.getenv('TEST_CUDA') == '1' else '2.8.0+cpu'\n"
        "cuda = SimpleNamespace(is_available=lambda: os.getenv('TEST_CUDA') == '1')\n"
        "backends = SimpleNamespace(mps=SimpleNamespace(is_available=lambda: os.getenv('TEST_MPS') == '1'))\n"
        "def device(name): return name\n"
        "def from_numpy(value): return value\n",
        encoding="utf-8",
    )
    (site / "soundfile.py").write_text(
        "class Audio:\n"
        "    @property\n"
        "    def T(self): return self\n"
        "def read(*args, **kwargs): return Audio(), 16000\n",
        encoding="utf-8",
    )
    audio = site / "pyannote" / "audio"
    audio.mkdir(parents=True)
    (audio.parent / "__init__.py").write_text("", encoding="utf-8")
    (audio / "__init__.py").write_text(
        "import os\n"
        "from pathlib import Path\n"
        "from types import SimpleNamespace\n"
        "class Annotation:\n"
        "    def itertracks(self, yield_label=False):\n"
        "        yield SimpleNamespace(start=0.0, end=1.0), None, 'A'\n"
        "class Pipeline:\n"
        "    @classmethod\n"
        "    def from_pretrained(cls, model, token=None, cache_dir=None):\n"
        "        cache = Path(cache_dir)\n"
        "        cache.mkdir(parents=True, exist_ok=True)\n"
        "        (cache / 'synthetic-community-model').write_text(model)\n"
        "        return cls()\n"
        "    def to(self, device):\n"
        "        if device == 'cuda' and os.getenv('TEST_CUDA') != '1':\n"
        "            raise RuntimeError('CUDA unavailable in this runtime')\n"
        "        self.device = device\n"
        "    def __call__(self, audio, **kwargs):\n"
        "        return SimpleNamespace(exclusive_speaker_diarization=Annotation())\n",
        encoding="utf-8",
    )
    return root / ("Scripts/python.exe" if os.name == "nt" else "bin/python")


@pytest.mark.parametrize(
    ("cuda", "mps", "expected"), [("1", "0", "cuda"), ("0", "1", "mps"), ("0", "0", "cpu")]
)
def test_real_worker_reports_its_selected_device_and_uses_selected_cache(
    isolated_community_python, tmp_path, monkeypatch, cuda, mps, expected,
):
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", str(isolated_community_python))
    monkeypatch.setenv("HF_HUB_CACHE", str(tmp_path / "selected" / "hub"))
    monkeypatch.setenv("TEST_CUDA", cuda)
    monkeypatch.setenv("TEST_MPS", mps)
    monkeypatch.setattr(community_backend, "hf_repo_is_cached", lambda _repo: False)
    manager = create_diarization_backend("pyannote-community")
    events = []
    try:
        assert manager.device is None
        manager.prepare(report=lambda state, **kwargs: events.append((state, kwargs)))
        assert manager.device == expected
        assert any(f"устройство {expected}" in event[1].get("message", "") for event in events)
        if expected == "cpu":
            assert any("недоступны" in event[1].get("message", "") for event in events)
        assert (tmp_path / "selected" / "hub" / "synthetic-community-model").is_file()
        assert [(s.start, s.end, s.speaker) for s in manager.diarize("sample.wav")] == [
            (0.0, 1.0, "Спикер №1"),
        ]
    finally:
        manager.unload()


def test_torch_dll_failure_identifies_the_selected_python(isolated_community_python, monkeypatch):
    root = isolated_community_python.parent.parent
    torch = next(root.rglob("torch.py"))
    torch.write_text('raise OSError("DLL load failed")', encoding="utf-8")
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", str(isolated_community_python))
    monkeypatch.setattr(community_backend, "hf_repo_is_cached", lambda _repo: True)
    manager = create_diarization_backend("pyannote-community", device="cpu")
    try:
        with pytest.raises(RuntimeError, match="DLL load failed") as error:
            manager.prepare()
        assert f"Использованный интерпретатор: {isolated_community_python}" in str(error.value)
        assert "install_community_runtime.py" in str(error.value)
    finally:
        manager.unload()


def test_explicit_cuda_failure_is_not_reported_as_gpu_or_silently_run_on_cpu(
    isolated_community_python, tmp_path, monkeypatch,
):
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", str(isolated_community_python))
    monkeypatch.setenv("HF_HUB_CACHE", str(tmp_path / "hub"))
    monkeypatch.setenv("TEST_CUDA", "0")
    manager = create_diarization_backend("pyannote-community", device="cuda")
    with pytest.raises(RuntimeError, match="CUDA unavailable"):
        manager.prepare()
    assert manager.device is None


@pytest.mark.skipif(
    not (os.getenv("GIGAAM_COMMUNITY_PYTHON") and os.getenv("GIGAAM_COMMUNITY_MODEL_DIR")),
    reason="requires an installed Community-1 runtime and an authorized local snapshot",
)
def test_community_real_model_offline_smoke(monkeypatch):
    monkeypatch.delenv("HF_TOKEN", raising=False)
    monkeypatch.setenv("HF_HUB_OFFLINE", "1")
    manager = create_diarization_backend("pyannote-community", device="cpu")
    try:
        manager.prepare()
        segments = manager.diarize(Path("tests/fixtures/liquid_smoke.wav"))
    finally:
        manager.unload()
    assert segments
    assert all(0 <= segment.start < segment.end for segment in segments)


def test_linux_auto_honors_saved_cpu_even_with_cuda_worker(isolated_community_python, tmp_path, monkeypatch):
    from types import SimpleNamespace

    monkeypatch.setattr(community_backend, "sys", SimpleNamespace(platform="linux"))
    monkeypatch.setattr(community_backend, "get_selected_variant", lambda: "cpu")
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", str(isolated_community_python))
    monkeypatch.setenv("HF_HUB_CACHE", str(tmp_path / "hub"))
    monkeypatch.setenv("TEST_CUDA", "1")
    manager = create_diarization_backend("pyannote-community")
    try:
        manager.prepare()
        assert manager.device == "cpu"
    finally:
        manager.unload()


@pytest.mark.parametrize("phase", ["prepare", "diarize"])
def test_processor_cancels_silent_community_worker_without_export(tmp_path, monkeypatch, phase):
    from src.core.processor import TranscriptionProcessor

    # No progress events: cancellation must be polled while waiting for the worker.
    script = tmp_path / "busy.py"
    busy = tmp_path / "busy"
    script.write_text(
        "import json, sys, time, pathlib\n"
        "for line in sys.stdin:\n"
        "    action = json.loads(line)['action']\n"
        f"    if action == {phase!r}:\n"
        f"        pathlib.Path({str(busy)!r}).touch()\n"
        "        time.sleep(2)\n"
        "        break\n"
        "    print(json.dumps({'event':'result', 'value':{'device':'cpu'}}), flush=True)\n",
        encoding="utf-8",
    )
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", sys.executable)
    monkeypatch.setattr(community_backend, "_WORKER", script)
    monkeypatch.setattr(community_backend, "hf_repo_is_cached", lambda _repo: True)
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 1.0)

    class Loader:
        def transcribe_longform(self, *_args, **_kwargs):
            return [{"transcription": "тест", "boundaries": (0.0, 1.0)}]

    manager = create_diarization_backend("pyannote-community", device="cpu")
    logs = []
    processor = TranscriptionProcessor(Loader(), object(), logger=logs.append, diarization_manager=manager)
    source = tmp_path / "input.wav"
    source.touch()
    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *_args, **_kwargs: str(source))
    observed = []

    def cancelled():
        if busy.exists() and manager._process is not None:
            observed.append(manager._process)
            return True
        return False

    result = processor.process_file(
        str(source), str(tmp_path), 0, 1, enable_diarization=True,
        diarization_backend="pyannote-community", cancel_check=cancelled, output_formats=["txt"],
    )
    assert result["cancelled"] and not result["success"]
    assert observed and observed[0].poll() is not None
    assert manager.device is None and manager._process is None
    assert not result["saved_files"] and result["diarization"]["error"] is None
    assert not any("текст сохранён" in line for line in logs)


def test_worker_reports_missing_pyannote_metadata_as_environment_not_hub_error(tmp_path, monkeypatch):
    root = tmp_path / "empty"
    venv.create(root, with_pip=False)
    python = root / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", str(python))
    manager = create_diarization_backend("pyannote-community", device="cpu")
    with pytest.raises(RuntimeError) as raised:
        manager.prepare()
    error = str(raised.value)
    assert "PackageNotFoundError" in error and "pyannote.audio" in error
    assert "4.0.7" in error and "метаданн" in error
    assert str(python) in error and "HF_TOKEN" not in error
    assert manager._process is None


def test_explicit_cuda_preflight_precedes_model_download(isolated_community_python, tmp_path, monkeypatch):
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", str(isolated_community_python))
    monkeypatch.setenv("HF_HUB_CACHE", str(tmp_path / "hub"))
    monkeypatch.setenv("TEST_CUDA", "0")
    manager = create_diarization_backend("pyannote-community", device="cuda:0")
    try:
        with pytest.raises(RuntimeError, match="CUDA unavailable"):
            manager.prepare()
        assert not (tmp_path / "hub" / "synthetic-community-model").exists()
    finally:
        manager.unload()


def test_worker_limits_default_thread_pools_and_preserves_explicit_limits(tmp_path, monkeypatch):
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", sys.executable)
    monkeypatch.setattr(community_backend.os, "cpu_count", lambda: 32)
    monkeypatch.delenv("OMP_NUM_THREADS", raising=False)
    monkeypatch.delenv("OPENBLAS_NUM_THREADS", raising=False)
    monkeypatch.setenv("MKL_NUM_THREADS", "2")
    script = tmp_path / "pools.py"
    script.write_text(
        "import json, os, sys\n"
        "sys.stdin.readline()\n"
        "counts = [os.getenv(k) for k in ('OMP_NUM_THREADS','OPENBLAS_NUM_THREADS','MKL_NUM_THREADS')]\n"
        f"with open({str(tmp_path / 'pools.json')!r}, 'w') as f: json.dump(counts,f)\n"
        "print(json.dumps({'event':'result', 'value':{'device':'cpu'}}), flush=True)\n",
        encoding="utf-8",
    )
    monkeypatch.setattr(community_backend, "_WORKER", script)
    manager = create_diarization_backend("pyannote-community", device="cpu")
    try:
        manager.prepare()
        assert (tmp_path / "pools.json").read_text() == '["4", "4", "2"]'
        assert "OMP_NUM_THREADS" not in os.environ
    finally:
        manager.unload()


def test_community_paths_survive_non_utf8_worker_stdin(tmp_path, monkeypatch):
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", sys.executable)
    script = tmp_path / "locale_worker.py"
    script.write_text(
        "import json, sys\n"
        "sys.stdin.reconfigure(encoding='cp1251', errors='strict')\n"
        "for line in sys.stdin:\n"
        "    request = json.loads(line)\n"
        "    if request['action'] == 'prepare': value = {'device': 'cpu'}\n"
        "    else: value = [[0, 1, 'A']] if request['audio_path'] == 'речь.wav' else []\n"
        "    print(json.dumps({'event': 'result', 'value': value}), flush=True)\n",
        encoding="utf-8",
    )
    monkeypatch.setattr(community_backend, "_WORKER", script)
    manager = create_diarization_backend("pyannote-community", device="cpu")
    try:
        assert manager.diarize("речь.wav")
    finally:
        manager.unload()


@pytest.mark.parametrize("recommended", ["cu128", "cpu"])
def test_manual_windows_cpu_wheel_reports_build_and_cuda_repair(
    tmp_path, monkeypatch, isolated_community_python, recommended,
):
    from types import SimpleNamespace

    from src.core.diarization import community_runtime

    monkeypatch.setenv("GIGAAM_RUNTIME_DIR", str(tmp_path))
    monkeypatch.setenv("GIGAAM_COMMUNITY_PYTHON", str(isolated_community_python))
    monkeypatch.setenv("HF_HUB_CACHE", str(tmp_path / "hub"))
    monkeypatch.setenv("TEST_CUDA", "0")
    monkeypatch.setenv("TEST_MPS", "0")
    monkeypatch.setattr(community_runtime, "sys", SimpleNamespace(platform="win32"))
    monkeypatch.setattr(community_backend, "sys", SimpleNamespace(platform="win32"))
    monkeypatch.setattr(community_runtime.platform, "machine", lambda: "AMD64")
    monkeypatch.setattr(community_runtime, "get_selected_variant", lambda: None)
    monkeypatch.setattr(community_runtime, "detect_recommended_variant", lambda: recommended)
    monkeypatch.setattr(community_backend, "get_selected_variant", lambda: None)
    manager = create_diarization_backend("pyannote-community", device="auto")
    events = []
    try:
        manager.prepare(report=lambda state, **kwargs: events.append(kwargs["message"]))
        assert manager.device == "cpu"
        assert "2.8.0+cpu" in events[-1] and "GIGAAM_COMMUNITY_PYTHON" in events[-1]
        if recommended == "cu128":
            assert "--torch-variant cu128" in events[-1]
        else:
            assert "install_community_runtime.py" not in events[-1]
    finally:
        manager.unload()
