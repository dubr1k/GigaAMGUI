import builtins
import os
import sys
import types

import pytest

from src.core.diarization import community_backend, pyannote_backend
from src.core.model_preparation import (
    ModelPreparationPlan,
    PreparationError,
    PreparationState,
    PreparationStep,
)
from src.core.processor import TranscriptionProcessor


class _Stats:
    pass


def test_processor_recreates_manager_when_hf_token_changes(monkeypatch):
    created = []

    class FakeManager:
        backend = "pyannote-community"

        def __init__(self, hf_token, device, model_dir=None):
            self.hf_token = hf_token
            self.device = device
            created.append(self)

    monkeypatch.setattr(community_backend, "CommunityDiarizationManager", FakeManager)
    monkeypatch.setenv("HF_TOKEN", "hf_first")
    processor = TranscriptionProcessor(object(), _Stats(), diarization_backend="pyannote")

    first = processor.diarization_manager
    monkeypatch.setenv("HF_TOKEN", "hf_second")
    second = processor.diarization_manager

    assert first.hf_token == "hf_first"
    assert second.hf_token == "hf_second"
    assert second is not first
    assert created == [first, second]


def test_processor_keeps_injected_onnx_manager_prepared_for_same_provider(monkeypatch):
    # GUI готовит ONNX-диаризацию заранее (build_processing_preparation_plan) и
    # передаёт менеджер в процессор. Прежде _diarization_provider стартовал с
    # None, сравнение None != "auto" выбрасывало готовый менеджер, и обе
    # ONNX-модели грузились второй раз уже внутри обработки файла.
    class PreparedOnnx:
        backend = "onnx"
        provider = "auto"
        hf_token = None

    class Loader:
        requested_provider = "auto"

    def unexpected_factory(*_args, **_kwargs):
        raise AssertionError("готовый менеджер не должен пересоздаваться")

    monkeypatch.setattr(
        "src.core.diarization.factory.create_diarization_backend",
        unexpected_factory,
    )
    prepared = PreparedOnnx()
    processor = TranscriptionProcessor(
        Loader(),
        _Stats(),
        diarization_manager=prepared,
        diarization_backend="onnx",
    )

    assert processor.diarization_manager is prepared


def test_processor_replaces_injected_onnx_manager_after_provider_change(monkeypatch):
    class PreparedOnnx:
        backend = "onnx"
        provider = "auto"
        hf_token = None

    class Loader:
        requested_provider = "cpu"

    created = []
    monkeypatch.setattr(
        "src.core.diarization.factory.create_diarization_backend",
        lambda backend, **kwargs: created.append((backend, kwargs["provider"])) or object(),
    )
    processor = TranscriptionProcessor(
        Loader(),
        _Stats(),
        diarization_manager=PreparedOnnx(),
        diarization_backend="onnx",
    )

    manager = processor.diarization_manager

    assert manager is not None
    assert created == [("onnx", "cpu")]


def test_pyannote_31_preparation_is_reused_by_processor_for_multiple_files(monkeypatch, tmp_path):
    from src.services.transcription_service import build_processing_preparation_plan

    calls = []

    class Annotation:
        def itertracks(self, yield_label=False):
            assert yield_label
            yield types.SimpleNamespace(start=0.0, end=1.0), None, "SPEAKER_00"

    class Pipeline:
        @classmethod
        def from_pretrained(cls, model_id, use_auth_token=None):
            calls.append(("load", model_id, use_auth_token))
            return cls()

        def to(self, _device):
            return self

        def __call__(self, path, **kwargs):
            calls.append(("diarize", path, kwargs))
            return Annotation()

    class Loader:
        requested_provider = "cpu"

        def load_model(self, logger=None):
            return True

        def transcribe_longform(self, path, progress_callback=None):
            return [{"transcription": "тест", "boundaries": (0.0, 1.0)}]

    class Converter:
        def convert_to_wav(self, path, *_args, **_kwargs):
            return path

    monkeypatch.setenv("HF_TOKEN", "hf_test")
    monkeypatch.setattr(pyannote_backend, "best_torch_device", lambda: "cpu")
    monkeypatch.setattr(pyannote_backend, "hf_repo_is_cached", lambda _repo: True)
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 1.0)
    _install_pipeline_dependencies(monkeypatch, Pipeline)

    loader = Loader()
    plan = build_processing_preparation_plan(
        loader, enable_diarization=True, diarization_backend="pyannote-3.1",
        audio_preprocessing_mode="off",
    )
    manager = plan.run()["diarization"]
    processor = TranscriptionProcessor(
        loader, _Stats(), logger=lambda _message: None,
        diarization_manager=manager, diarization_backend="pyannote-3.1",
    )
    processor.audio_converter = Converter()

    for index in range(2):
        source = tmp_path / f"audio-{index}.wav"
        source.write_bytes(b"RIFF")
        result = processor.process_file(
            str(source), str(tmp_path), index, 2, enable_diarization=True,
            diarization_backend="pyannote-3.1", output_formats=[],
        )
        assert result["success"], result["error"]
        assert result["diarization"] == {
            "requested": True, "applied": True, "backend": "pyannote-3.1", "error": None,
        }
        assert result["utterances"][0]["speaker"] == "Спикер №1"

    assert calls == [
        ("load", "pyannote/speaker-diarization-3.1", "hf_test"),
        ("diarize", str(tmp_path / "audio-0.wav"), {}),
        ("diarize", str(tmp_path / "audio-1.wav"), {}),
    ]


def test_pipeline_uses_runtime_token_for_all_huggingface_downloads(monkeypatch):
    calls = []
    monkeypatch.setenv("HF_TOKEN", "")

    class FakePipeline:
        @classmethod
        def from_pretrained(cls, model_id, use_auth_token=None):
            calls.append((model_id, use_auth_token, os.getenv("HF_TOKEN")))
            return cls()

        def to(self, _device):
            return self

    _install_pipeline_dependencies(monkeypatch, FakePipeline)
    manager = pyannote_backend.DiarizationManager(hf_token="hf_runtime", device="cpu")

    assert manager._load_pipeline() is not None
    assert calls == [("pyannote/speaker-diarization-3.1", "hf_runtime", "hf_runtime")]


def test_pipeline_preserves_internal_type_error_without_legacy_retry(monkeypatch):
    calls = []
    monkeypatch.setenv("HF_TOKEN", "")

    class FakePipeline:
        @classmethod
        def from_pretrained(cls, model_id, use_auth_token=None):
            calls.append(model_id)
            raise TypeError("missing packaged pipeline component")

    _install_pipeline_dependencies(monkeypatch, FakePipeline)
    monkeypatch.setattr(pyannote_backend, "diagnose_hf_access", lambda _token: "all repos OK")
    manager = pyannote_backend.DiarizationManager(hf_token="hf_runtime", device="cpu")

    with pytest.raises(ValueError, match="missing packaged pipeline component"):
        manager._load_pipeline()

    assert calls == ["pyannote/speaker-diarization-3.1"]


def test_pyannote_prepare_eagerly_loads_pipeline(monkeypatch):
    pipeline = object()
    events = []
    manager = pyannote_backend.DiarizationManager(hf_token="hf_test", device="cpu")
    monkeypatch.setattr(manager, "_load_pipeline", lambda: pipeline)

    prepared = manager.prepare(
        report=lambda state, **kwargs: events.append((state, kwargs)),
        cancel_check=lambda: False,
    )

    assert prepared is manager
    assert manager.pipeline is pipeline
    assert events[-1][0] is PreparationState.LOADING


def test_pipeline_reports_the_dependency_that_breaks_pyannote_import(monkeypatch):
    # Issue #72: pyannote.audio установлен, но его импорт падает на зависимости
    # (на Windows — типично DLL). Любой ImportError превращался в «pyannote.audio
    # не установлен», и пользователь переустанавливал пакет, который стоит.
    _install_pipeline_dependencies(monkeypatch, object)
    _fail_import(
        monkeypatch,
        "pyannote.audio",
        ImportError(
            "DLL load failed while importing _soundfile: Не найден указанный модуль.",
            name="_soundfile",
        ),
    )
    manager = pyannote_backend.DiarizationManager(hf_token="hf_runtime", device="cpu")
    plan = ModelPreparationPlan([PreparationStep("diarization", manager.prepare)])

    with pytest.raises(PreparationError) as raised:
        plan.run()

    message = str(raised.value)
    assert "не установлен" not in message
    assert "DLL load failed while importing _soundfile" in message
    assert "_soundfile" in message


def test_pipeline_names_pinned_requirements_when_pyannote_is_missing(monkeypatch):
    # Голый `pip install pyannote.audio` ставит 4.x с torch 2.9+/torchcodec мимо
    # пинов проекта (pyannote.audio==3.1.1, torchaudio<2.9) — подсказка ломала стек.
    _install_pipeline_dependencies(monkeypatch, object)
    _fail_import(
        monkeypatch,
        "pyannote.audio",
        ModuleNotFoundError("No module named 'pyannote.audio'", name="pyannote.audio"),
    )
    manager = pyannote_backend.DiarizationManager(hf_token="hf_runtime", device="cpu")

    with pytest.raises(ImportError) as raised:
        manager._load_pipeline()

    message = str(raised.value)
    assert "pyannote.audio не установлен" in message
    assert "requirements.txt" in message
    assert "pip install pyannote.audio" not in message


def _fail_import(monkeypatch, module_name, error):
    real_import = builtins.__import__

    def fake_import(name, *args, **kwargs):
        if name == module_name:
            raise error
        return real_import(name, *args, **kwargs)

    monkeypatch.setattr(builtins, "__import__", fake_import)


def _install_pipeline_dependencies(monkeypatch, pipeline_class):
    fake_pyannote = types.ModuleType("pyannote")
    fake_audio = types.ModuleType("pyannote.audio")
    fake_audio.Pipeline = pipeline_class
    fake_pyannote.audio = fake_audio
    monkeypatch.setitem(sys.modules, "pyannote", fake_pyannote)
    monkeypatch.setitem(sys.modules, "pyannote.audio", fake_audio)

    fake_torch = types.ModuleType("torch")
    fake_torch.device = lambda value: value
    monkeypatch.setitem(sys.modules, "torch", fake_torch)
    monkeypatch.setattr(
        "src.utils.pyannote_patch.apply_pyannote_patch",
        lambda: None,
    )


def test_lazy_community_diarization_logs_the_workers_device_before_inference(monkeypatch):
    class Manager:
        backend = "pyannote-community"
        hf_token = None
        device = None

        def prepare(self):
            self.device = "cpu"

        def diarize(self, *_args, **_kwargs):
            assert any("устройство cpu" in message for message in logs)
            return [object()]

        def map_speakers_to_transcription(self, utterances, _segments):
            return [{**utterance, "speaker": "Спикер №1"} for utterance in utterances]

    monkeypatch.delenv("HF_TOKEN", raising=False)
    logs = []
    processor = TranscriptionProcessor(
        object(), _Stats(), logger=logs.append, diarization_manager=Manager(),
        diarization_backend="pyannote-community",
    )
    result = processor._run_diarization(
        "sample.wav", [{"transcription": "тест", "boundaries": (0.0, 1.0)}],
        requested=True, num_speakers=None,
    )
    assert result.applied
    assert any("устройство cpu" in message for message in logs)
    assert not any("устройство auto" in message for message in logs)


@pytest.mark.parametrize(
    "frozen,available,selected,installed,requested,expected",
    [
        (True, False, None, True, "auto", ["default-runtime", "detect"]),
        (True, False, "cu128", True, "auto", ["cu128", "detect"]),
        (True, False, "cpu", True, "cpu", ["cpu"]),
        (True, True, "cu128", True, "auto", ["detect"]),
        (True, False, "cu128", False, "auto", ["detect"]),
        (False, False, "cpu", True, "auto", ["detect"]),
    ],
)
def test_pyannote_31_uses_installed_runtime_before_detection(
    monkeypatch, frozen, available, selected, installed, requested, expected,
):
    from src.utils import runtime_manager

    events = []
    monkeypatch.setattr(sys, "frozen", frozen, raising=False)
    monkeypatch.setattr(runtime_manager, "DEFAULT_VARIANT", "default-runtime")
    monkeypatch.setattr(runtime_manager, "torch_is_available", lambda: available)
    monkeypatch.setattr(runtime_manager, "get_selected_variant", lambda: selected)
    monkeypatch.setattr(runtime_manager, "is_installed", lambda v: installed or v != selected)
    monkeypatch.setattr(runtime_manager, "activate", events.append)
    monkeypatch.setattr(pyannote_backend, "best_torch_device", lambda: events.append("detect") or "cpu")

    manager = pyannote_backend.DiarizationManager(device=requested)
    assert events == expected
    assert manager.device == "cpu"


def test_pyannote_31_replaces_cached_torch_namespace_before_detection(monkeypatch, tmp_path):
    import importlib.util
    from importlib.machinery import PathFinder

    from src.utils import runtime_manager

    # A namespace cached before activation wins over a regular package on sys.path.
    (tmp_path / "stub" / "torch").mkdir(parents=True)
    stub = PathFinder.find_spec("torch", [str(tmp_path / "stub")])
    monkeypatch.setitem(sys.modules, "torch", importlib.util.module_from_spec(stub))
    assert not runtime_manager.torch_is_available()
    runtime = tmp_path / "runtime"
    package = runtime / "torch" / "__init__.py"
    package.parent.mkdir(parents=True)
    package.touch()
    monkeypatch.setattr(sys, "frozen", True, raising=False)
    monkeypatch.setattr(runtime_manager, "get_selected_variant", lambda: "cpu")
    monkeypatch.setattr(runtime_manager, "is_installed", lambda variant: variant == "cpu")
    monkeypatch.setattr(runtime_manager, "activate", lambda variant: monkeypatch.syspath_prepend(str(runtime)))

    def detect():
        assert importlib.util.find_spec("torch").origin == str(package)
        return "cpu"

    monkeypatch.setattr(pyannote_backend, "best_torch_device", detect)
    assert pyannote_backend.DiarizationManager().device == "cpu"


def test_pyannote_31_does_not_claim_cuda_after_failed_transfer(monkeypatch):
    class Pipeline:
        @classmethod
        def from_pretrained(cls, model, use_auth_token=None):
            return cls()

        def to(self, device):
            raise RuntimeError("CUDA unavailable")

    monkeypatch.setenv("HF_TOKEN", "test")
    _install_pipeline_dependencies(monkeypatch, Pipeline)
    manager = pyannote_backend.DiarizationManager(device="cuda")
    with pytest.raises(RuntimeError, match="CUDA unavailable"):
        manager.prepare()
    assert manager._pipeline is None


def test_pyannote_31_checks_cancellation_in_pipeline_hook(tmp_path):
    from src.utils.cancellation import ProcessingCancelled

    class Pipeline:
        def __call__(self, path, hook=None):
            assert hook is not None
            hook("segmentation", None, total=100, completed=1)
            pytest.fail("cancelled pyannote pipeline continued")

    manager = pyannote_backend.DiarizationManager(device="cpu")
    manager._pipeline = Pipeline()
    checks = iter([False, True])
    with pytest.raises(ProcessingCancelled):
        manager.diarize(tmp_path / "sample.wav", cancel_check=lambda: next(checks, True))
