from pathlib import Path

from src.utils.model_cache import (
    hf_hub_cache_dir,
    hf_repo_cache_name,
    hf_repo_is_cached,
    resolve_bundled_snapshot,
    resolve_model_dir,
)


def _snapshot(root: Path, repo_id: str, revision: str = "abc") -> Path:
    repo = root / "hub" / hf_repo_cache_name(repo_id)
    snapshot = repo / "snapshots" / revision
    snapshot.mkdir(parents=True)
    (snapshot / "config.json").write_text("{}", encoding="utf-8")
    (repo / "refs").mkdir()
    (repo / "refs" / "main").write_text(revision, encoding="utf-8")
    return snapshot


def test_hf_repo_cache_name_matches_huggingface_layout():
    assert hf_repo_cache_name("onnx-community/pyannote-segmentation-3.0") == (
        "models--onnx-community--pyannote-segmentation-3.0"
    )


def test_bundled_snapshot_follows_main_ref(tmp_path):
    expected = _snapshot(tmp_path, "org/model", revision="pinned")

    assert resolve_bundled_snapshot("org/model", bundled_root=tmp_path) == expected


def test_bundled_snapshot_falls_back_to_only_complete_snapshot(tmp_path):
    repo = tmp_path / "hub" / hf_repo_cache_name("org/model") / "snapshots"
    (repo / "partial").mkdir(parents=True)
    complete = repo / "complete"
    complete.mkdir()
    (complete / "model.onnx").write_bytes(b"onnx")

    assert resolve_bundled_snapshot("org/model", bundled_root=tmp_path) == complete


def test_missing_bundled_repo_returns_none_so_user_cache_can_download(tmp_path):
    _snapshot(tmp_path, "org/other")

    assert resolve_bundled_snapshot("org/missing", bundled_root=tmp_path) is None
    assert resolve_model_dir("org/missing", bundled_root=tmp_path) is None


def test_explicit_model_directory_wins_over_bundle(tmp_path):
    explicit = tmp_path / "explicit"
    bundled = tmp_path / "bundled"
    explicit.mkdir()
    _snapshot(bundled, "org/model")

    assert resolve_model_dir(
        "org/model",
        explicit=explicit,
        bundled_root=bundled,
    ) == explicit


def test_cached_repo_uses_huggingface_hub_selected_cache(tmp_path, monkeypatch):
    expected = _snapshot(tmp_path, "org/model")
    monkeypatch.setenv("HF_HUB_CACHE", str(tmp_path / "hub"))
    monkeypatch.setenv("HUGGINGFACE_HUB_CACHE", str(tmp_path / "other-hub"))
    monkeypatch.setenv("HF_HOME", str(tmp_path / "different-home"))

    assert expected.is_dir()
    assert hf_repo_is_cached("org/model") is True


def test_hub_cache_follows_late_data_directory_selection_without_overriding_explicit_settings(
    tmp_path, monkeypatch,
):
    from huggingface_hub import constants  # imported before the directory is selected

    from src.data_paths import apply_data_dir

    monkeypatch.setattr(constants, "HF_HUB_CACHE", str(tmp_path / "old" / "hub"))
    for key in (
        "HF_HOME", "HF_HUB_CACHE", "HUGGINGFACE_HUB_CACHE", "TRANSFORMERS_CACHE",
        "PYTORCH_TRANSFORMERS_CACHE", "PYTORCH_PRETRAINED_BERT_CACHE", "HF_MODULES_CACHE",
        "GIGAAM_DATA_DIR", "GIGAAM_RUNTIME_DIR", "GIGAAM_PYTORCH_MODEL_DIR",
        "TORCH_HOME", "NEMO_HOME", "GIGAAM_DEEPFILTER_DIR", "ONNX_MODEL_DIR",
    ):
        monkeypatch.setenv(key, "test-previous-value")
        monkeypatch.delenv(key)
    apply_data_dir(tmp_path / "selected", create=False)
    assert hf_hub_cache_dir() == tmp_path / "selected" / "models" / "huggingface" / "hub"

    monkeypatch.setenv("HF_HUB_CACHE", str(tmp_path / "explicit-new"))
    monkeypatch.setenv("HUGGINGFACE_HUB_CACHE", str(tmp_path / "explicit-legacy"))
    assert hf_hub_cache_dir() == tmp_path / "explicit-new"
    monkeypatch.delenv("HF_HUB_CACHE")
    assert hf_hub_cache_dir() == tmp_path / "explicit-legacy"
