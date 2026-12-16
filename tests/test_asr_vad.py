"""Unit tests for VAD-driven ASR segmentation."""

import os
import sys
import types
from types import SimpleNamespace

import pytest

from src.core.asr import vad
from src.core.asr.vad import (
    PyannoteVadSegmenter,
    VadUnavailableError,
    merge_speech_regions,
    resolve_vad_device,
)


def test_auto_vad_device_prefers_mps_when_available():
    torch_module = SimpleNamespace(
        cuda=SimpleNamespace(is_available=lambda: False),
        backends=SimpleNamespace(mps=SimpleNamespace(is_available=lambda: True)),
    )

    assert resolve_vad_device("auto", torch_module=torch_module) == "mps"


def test_explicit_vad_device_is_preserved_without_torch_probe():
    assert resolve_vad_device("cpu", torch_module=object()) == "cpu"


def test_merge_speech_regions_preserves_vad_outer_boundaries():
    boundaries = merge_speech_regions(
        [(3.11909375, 4.5), (4.7, 9.0), (9.2, 19.65659375)],
        audio_duration=20.581587,
    )

    assert boundaries == [(3.11909375, 19.65659375)]


@pytest.mark.parametrize("engine", ["onnx", "mlx"])
@pytest.mark.parametrize("model", ["multilingual_v2_rnnt", "v4_rnnt", "v3_e2e_rnnt"])
def test_multilingual_decodes_utterances_separately_after_long_pauses(engine, model, tmp_path, monkeypatch):
    """Три фразы на разных языках укладываются в одно обычное окно ASR."""
    regions = [(0.5, 2.0), (1.5, 1.75), (2.25, 4.0), (5.5, 8.0), (11.0, 14.0)]
    if engine == "onnx":
        import numpy as np
        import soundfile as sf

        from src.core.asr.onnx_backend import OnnxBackend

        audio = tmp_path / "phrases.wav"
        sf.write(audio, np.zeros(15 * 16000, dtype=np.float32), 16000)
        detected = [(int(start * 16000), int(end * 16000)) for start, end in regions]
        segmenter = OnnxBackend(model=model)._ensure_vad_segmenter()
        detector = SimpleNamespace(segment_batch=lambda *_: [detected])
        monkeypatch.setattr(segmenter, "_ensure_vad", lambda: detector)
        actual = segmenter.segment_file(str(audio), audio_duration=15)
    else:
        from src.core.asr.mlx_backend import MLXBackend

        detected = [SimpleNamespace(start=start, end=end) for start, end in regions]
        timeline = SimpleNamespace(support=lambda: detected)
        annotation = SimpleNamespace(get_timeline=lambda: timeline)
        monkeypatch.setattr(vad, "load_pyannote_vad_pipeline", lambda **_: lambda _: annotation)
        actual = MLXBackend(model=model)._vad_cache.segment(
            "test", "phrases.wav", audio_duration=15, token=None, device="cpu",
        )
    if model == "multilingual_v2_rnnt":
        assert actual == [(0.5, 4.0), (5.5, 8.0), (11.0, 14.0)]
    else:
        assert actual == [(0.5, 14.0)]


def test_merge_speech_regions_starts_new_chunk_after_completed_long_region():
    boundaries = merge_speech_regions(
        [(0.0, 10.0), (10.1, 16.0), (16.5, 25.0)],
        audio_duration=25.0,
    )

    assert boundaries == [(0.0, 16.0), (16.5, 25.0)]


def test_merge_speech_regions_preserves_continuous_region_for_overlap_planner():
    boundaries = merge_speech_regions(
        [(0.0, 65.0)],
        audio_duration=65.0,
    )

    assert boundaries == [(0.0, 65.0)]


def test_merge_speech_regions_does_not_shrink_for_nested_region():
    assert merge_speech_regions(
        [(0.0, 10.0), (2.0, 4.0)],
        audio_duration=10.0,
    ) == [(0.0, 10.0)]


def test_pyannote_segmenter_returns_merged_speech_boundaries():
    class FakeAnnotation:
        def get_timeline(self):
            return self

        def support(self):
            return [
                SimpleNamespace(start=3.11909375, end=6.0),
                SimpleNamespace(start=6.2, end=19.65659375),
            ]

    class FakePipeline:
        def __call__(self, audio_path):
            assert audio_path == "sample.wav"
            return FakeAnnotation()

    segmenter = PyannoteVadSegmenter(
        token="hf_test",
        device="cpu",
        pipeline_loader=lambda **_kwargs: FakePipeline(),
    )

    assert segmenter.segment_file("sample.wav", audio_duration=20.581587) == [
        (3.11909375, 19.65659375)
    ]


def test_load_pyannote_pipeline_uses_runtime_compatible_token_parameter(monkeypatch):
    calls = []
    model_instance = object()
    monkeypatch.setenv("HF_TOKEN", "original")

    class FakeModel:
        @classmethod
        def from_pretrained(cls, model_id, use_auth_token=None):
            calls.append(("model", model_id, use_auth_token, os.getenv("HF_TOKEN")))
            return model_instance

    class FakePipeline:
        def __init__(self, segmentation):
            calls.append(("pipeline", segmentation))

        def instantiate(self, parameters):
            calls.append(("instantiate", parameters))

        def to(self, device):
            calls.append(("device", str(device)))
            return None

    fake_pyannote = types.ModuleType("pyannote")
    fake_audio = types.ModuleType("pyannote.audio")
    fake_pipelines = types.ModuleType("pyannote.audio.pipelines")
    fake_audio.Model = FakeModel
    fake_pipelines.VoiceActivityDetection = FakePipeline
    fake_pyannote.audio = fake_audio
    monkeypatch.setitem(sys.modules, "pyannote", fake_pyannote)
    monkeypatch.setitem(sys.modules, "pyannote.audio", fake_audio)
    monkeypatch.setitem(sys.modules, "pyannote.audio.pipelines", fake_pipelines)
    monkeypatch.setattr("src.utils.pyannote_patch.apply_pyannote_patch", lambda: calls.append(("patch",)))

    pipeline = vad.load_pyannote_vad_pipeline(token="hf_runtime", device="cpu")

    assert isinstance(pipeline, FakePipeline)
    assert calls == [
        ("patch",),
        ("model", "pyannote/segmentation-3.0", "hf_runtime", "original"),
        ("pipeline", model_instance),
        ("instantiate", {"min_duration_on": 0.0, "min_duration_off": 0.0}),
        ("device", "cpu"),
    ]


def test_pyannote_segmenter_uses_default_pipeline_loader(monkeypatch):
    class FakeAnnotation:
        def get_timeline(self):
            return self

        def support(self):
            return [SimpleNamespace(start=1.0, end=4.0)]

    class FakePipeline:
        def __call__(self, _audio_path):
            return FakeAnnotation()

    calls = []
    monkeypatch.setattr(
        vad,
        "load_pyannote_vad_pipeline",
        lambda **kwargs: calls.append(kwargs) or FakePipeline(),
    )

    segmenter = PyannoteVadSegmenter(token="hf_default", device="cpu")

    assert segmenter.segment_file("sample.wav", audio_duration=5.0) == [(1.0, 4.0)]
    assert calls == [{"token": "hf_default", "device": "cpu"}]


def test_pyannote_segmenter_can_retry_after_loader_failure():
    class FakePipeline:
        def __call__(self, _audio_path):
            raise AssertionError("not used")

    pipeline = FakePipeline()
    calls = []

    def loader(**_kwargs):
        calls.append(True)
        if len(calls) == 1:
            raise OSError("offline")
        return pipeline

    segmenter = PyannoteVadSegmenter(
        token=None,
        device="cpu",
        pipeline_loader=loader,
    )

    with pytest.raises(VadUnavailableError):
        _ = segmenter.pipeline
    assert segmenter.pipeline is pipeline
    assert len(calls) == 2


def test_load_pyannote_pipeline_supports_modern_token_parameter(monkeypatch):
    calls = []

    class FakeModel:
        @classmethod
        def from_pretrained(cls, model_id, token=None):
            calls.append((model_id, token))
            return object()

    class FakePipeline:
        def __init__(self, segmentation):
            self.segmentation = segmentation

        def instantiate(self, _parameters):
            return None

        def to(self, _device):
            return None

    fake_pyannote = types.ModuleType("pyannote")
    fake_audio = types.ModuleType("pyannote.audio")
    fake_pipelines = types.ModuleType("pyannote.audio.pipelines")
    fake_audio.Model = FakeModel
    fake_pipelines.VoiceActivityDetection = FakePipeline
    fake_pyannote.audio = fake_audio
    monkeypatch.setitem(sys.modules, "pyannote", fake_pyannote)
    monkeypatch.setitem(sys.modules, "pyannote.audio", fake_audio)
    monkeypatch.setitem(sys.modules, "pyannote.audio.pipelines", fake_pipelines)
    monkeypatch.setattr("src.utils.pyannote_patch.apply_pyannote_patch", lambda: None)

    vad.load_pyannote_vad_pipeline(token="hf_modern", device="cpu")

    assert calls == [("pyannote/segmentation-3.0", "hf_modern")]


def test_merge_speech_regions_clips_overlap_from_padded_vad_output():
    # onnx-asr режет речь длиннее max_speech_duration_s и добавляет speech_pad
    # с обеих сторон каждого куска, поэтому соседние области приходят
    # перекрытыми на 2*pad. Ровно такие числа выдаёт silero на 60 с речи.
    boundaries = merge_speech_regions(
        [(0.0, 19.97), (19.91, 39.91), (39.85, 59.85)],
        audio_duration=59.85,
    )

    assert boundaries == [(0.0, 19.97), (19.97, 39.91), (39.91, 59.85)]


def test_merge_speech_regions_never_returns_overlapping_boundaries():
    boundaries = merge_speech_regions(
        [(0.0, 16.0), (15.5, 34.0), (33.4, 40.0), (39.8, 60.0)],
        audio_duration=60.0,
    )

    starts = [start for start, _ in boundaries]
    ends = [end for _, end in boundaries]
    assert all(start >= previous_end for start, previous_end in zip(starts[1:], ends[:-1], strict=True))
