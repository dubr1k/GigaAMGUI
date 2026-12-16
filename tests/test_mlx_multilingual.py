"""Выбор и загрузка GigaAM Multilingual v2 для MLX."""

import os
import sys
from types import SimpleNamespace

import pytest

from src.core.asr import mlx_models
from src.core.asr.mlx_backend import MLXBackend
from src.core.model_loader import ModelLoader
from src.utils.model_cache import hf_repo_cache_name

MODEL = "multilingual_v2_rnnt"
REPO = "aystream/GigaAM-Multilingual-v2-mlx"


@pytest.fixture
def cache(tmp_path, monkeypatch):
    hub = tmp_path / "hub"
    monkeypatch.setenv("HF_HUB_CACHE", str(hub))
    monkeypatch.setattr(mlx_models, "bundled_hf_cache_dir", lambda: None)
    monkeypatch.setenv("HF_HUB_OFFLINE", "1")
    calls = []

    def load_model(**kwargs):
        calls.append(kwargs)
        return "model", "tokenizer"

    monkeypatch.setitem(sys.modules, "gigaam_mlx", SimpleNamespace(load_model=load_model))
    snapshot = hub / hf_repo_cache_name(REPO) / "snapshots" / mlx_models.MULTILINGUAL_REVISION
    snapshot.mkdir(parents=True)
    return snapshot, calls


@pytest.mark.parametrize("bundled", [True, False])
def test_offline_snapshot_is_shared_by_loader_and_backend(cache, bundled, monkeypatch):
    snapshot, calls = cache
    for name in ("config.json", "tokenizer.model", "weights.safetensors"):
        (snapshot / name).write_bytes(b"fixture")
    if bundled:
        monkeypatch.setattr(mlx_models, "bundled_hf_cache_dir", lambda: snapshot.parents[3])
        monkeypatch.setenv("HF_HUB_CACHE", str(snapshot / "empty"))
    loader = ModelLoader(requested_backend="mlx", model_revision=MODEL)
    loader._backend = MLXBackend(model=MODEL)
    assert loader.missing_asr_resources() == ()
    assert loader._backend.load()
    assert calls == [{"model_type": MODEL, "repo_id": str(snapshot)}]
    assert loader.diagnostics()["repo"] == REPO


def test_partial_download_does_not_count_as_offline_weights(cache):
    snapshot, calls = cache
    (snapshot / "config.json").write_text("{}")
    (snapshot / "tokenizer.model").write_bytes(b"fixture")
    (snapshot / "weights.safetensors").touch()
    assert not mlx_models.asr_repo_is_cached(REPO)
    logs = []
    assert not MLXBackend(model=MODEL).load(logger=logs.append)
    assert REPO in logs[-1]
    assert calls == []


def test_first_download_pins_revision_then_reuses_cache(cache, monkeypatch):
    import huggingface_hub

    snapshot, calls = cache
    downloads = []

    def download(*, repo_id, filename, revision, cache_dir):
        assert repo_id == REPO
        assert revision == mlx_models.MULTILINGUAL_REVISION
        assert cache_dir == str(snapshot.parents[2])
        downloads.append(filename)
        (snapshot / filename).write_bytes(b"fixture")

    monkeypatch.setattr(huggingface_hub, "hf_hub_download", download)
    monkeypatch.setenv("HF_HUB_OFFLINE", "0")
    assert MLXBackend(model=MODEL).load()
    assert MLXBackend(model=MODEL).load()
    assert downloads == ["config.json", "tokenizer.model", "weights.safetensors"]
    assert calls == [{"model_type": MODEL, "repo_id": str(snapshot)}] * 2


@pytest.mark.skipif(os.getenv("GIGAAM_TEST_REAL_MLX") != "1", reason="requires Apple Silicon and local MLX weights")
def test_real_multilingual_mlx_speech_and_word_offsets(monkeypatch):
    import soundfile as sf

    monkeypatch.setenv("HF_HUB_OFFLINE", "1")
    backend = MLXBackend(model=MODEL, segmentation_mode="fixed_chunks")
    logs = []
    assert backend.load(logger=logs.append), "\n".join(logs)
    assert type(backend.model).__name__ == "GigaAMMultilingualV2MLX"
    clip = "tests/fixtures/liquid_smoke.wav"
    segments = backend.transcribe_longform(clip)
    samples, rate = sf.read(clip, dtype="float32")
    window = backend.transcribe_window(samples, rate, 2 * rate)
    assert segments[0]["transcription"] == window[0]["transcription"]
    assert window[0]["words"][0]["start"] >= 2
    assert window[0]["words"][-1]["end"] <= 2 + len(samples) / rate
