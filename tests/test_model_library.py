"""Пользователь выбирает модель вручную. Просмотр не запрашивает сеть и не копирует веса."""
import json
import os
import subprocess
import sys
from pathlib import Path

import pytest

from src.utils.model_cache import hf_repo_cache_name


def _snapshot(root, repo, revision, files):
    folder = root / hf_repo_cache_name(repo) / "snapshots" / revision
    for name in files:
        path = folder / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(b"ok")
    return folder


def _rows(result):
    return {entry["id"]: entry for entry in result["models"]}


def test_pinned_mlx_rejects_partial_and_other_revisions(tmp_path, monkeypatch):
    from src.core.asr.mlx_models import MULTILINGUAL_FILES, MULTILINGUAL_REPO, MULTILINGUAL_REVISION
    from src.services.model_library import ModelLibrary

    library = ModelLibrary(tmp_path, apple=True)
    key = "mlx:multilingual_v2_rnnt"
    hub = tmp_path / "huggingface" / "hub"
    _snapshot(hub, MULTILINGUAL_REPO, "other", MULTILINGUAL_FILES)
    folder = _snapshot(hub, MULTILINGUAL_REPO, MULTILINGUAL_REVISION, MULTILINGUAL_FILES[:-1])
    (folder / MULTILINGUAL_FILES[-1]).touch()
    assert _rows(library.status())[key]["state"] == "partial"
    calls = []

    def download(repo_id, filename, *, revision, cache_dir, **kwargs):
        calls.append((filename, repo_id, revision))
        assert cache_dir == str(hub)
        return _snapshot(hub, repo_id, revision, (filename,)) / filename

    monkeypatch.setattr("huggingface_hub.hf_hub_download", download)
    monkeypatch.delenv("HF_HUB_OFFLINE", raising=False)
    assert _rows(library.download(key))[key]["state"] == "local"
    library.download(key)
    assert calls == [(MULTILINGUAL_FILES[-1], MULTILINGUAL_REPO, MULTILINGUAL_REVISION)]


def test_reuses_builtin_or_common_snapshot_and_respects_offline(tmp_path, monkeypatch):
    from src.services.model_library import ModelLibrary

    root, bundled = tmp_path / "data", tmp_path / "bundle"
    monkeypatch.setenv("HF_HUB_OFFLINE", "1")
    library = ModelLibrary(root, bundled=bundled)
    files = ("config.json", "silero_vad.onnx")
    key = "onnx:silero"
    with pytest.raises(ValueError, match="offline"):
        library.download(key)
    _snapshot(root / "huggingface/hub", "istupakov/silero-vad-onnx", "main", files)
    assert _rows(library.download(key))[key]["state"] == "local"
    _snapshot(bundled / "hub", "istupakov/silero-vad-onnx", "main", files)
    assert _rows(library.download(key))[key]["state"] == "bundled"
    assert not (root / "onnx").exists()


def test_directory_uses_shared_locator_and_never_uses_client_urls(tmp_path, monkeypatch):
    from src import data_paths
    from src.maintenance import run_command

    locator = tmp_path / "loc.json"
    monkeypatch.setattr(data_paths, "selection_path", lambda: locator)
    root = tmp_path / "Весы SSD"
    result = run_command("liquid", {"command": "model_directory", "directory": str(root)}, print, owner=3)
    assert Path(result["directory"]) == root
    assert data_paths.load_models_dir_selection() == str(root)
    with pytest.raises(ValueError):
        run_command("liquid", {"command": "model_download", "id": "https://invalid.test/a"}, print, owner=3)


def test_zapformer_partial_download_is_verified_and_cancellable(tmp_path, monkeypatch):
    import hashlib

    from src.core.asr.zapformer_onnx import EXPORTS, Asset
    from src.services.model_library import ModelLibrary
    from src.services.updates.catalog import Cancelled

    repo = "guest363/gigaam-v4-e2e-rnnt-int8-onnx"
    monkeypatch.setitem(EXPORTS, repo, (Asset(repo, "a" * 40, "model.onnx", hashlib.sha256(b"good").hexdigest()),))
    monkeypatch.delenv("HF_HUB_OFFLINE", raising=False)
    library = ModelLibrary(tmp_path)
    key = "onnx:v4_rnnt"
    with pytest.raises(Cancelled):
        library.download(key, cancelled=lambda: True)
    calls = []

    def download(repo_id, filename, **kwargs):
        calls.append((repo_id, filename))
        path = Path(kwargs["local_dir"]) / filename
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(b"bad")
        return path

    monkeypatch.setattr("huggingface_hub.hf_hub_download", download)
    with pytest.raises(ValueError, match="SHA-256"):
        library.download(key)
    assert calls == [(repo, "model.onnx")]
    assert _rows(library.status())[key]["state"] != "local"


def test_list_matches_offline_models_without_importing_torch_or_qt(tmp_path):
    run = subprocess.run(
        [sys.executable, "-c", "import sys; from src.maintenance import main; "
         "assert main() == 0; assert 'torch' not in sys.modules and 'PyQt6' not in sys.modules",
         "--data-dir", str(tmp_path)],
        input='{"command":"model_list"}\n', capture_output=True, text=True, timeout=30,
        env={**os.environ, "GIGAAM_DATA_DIR": str(tmp_path), "HF_HUB_OFFLINE": "1"},
    )
    assert run.returncode == 0, (run.stderr, run.stdout)
    result = json.loads(run.stdout)["data"]
    assert Path(result["directory"]) == tmp_path / "models"
    assert {"onnx:multilingual_v2_rnnt", "onnx:v4_rnnt", "tinyasr", "onnx:v3_e2e_rnnt"} <= _rows(result).keys()
    assert all(row["state"] == "missing" for row in result["models"])


def test_default_hub_can_hold_one_onnx_export_in_two_repositories(tmp_path, monkeypatch):
    from src.core.asr.zapformer_onnx import EXPORTS
    from src.services.model_library import ModelLibrary

    hub = tmp_path / "hub"
    monkeypatch.setenv("HF_HUB_CACHE", str(hub))
    monkeypatch.delenv("ONNX_MODEL_DIR", raising=False)
    monkeypatch.setenv("HF_HUB_OFFLINE", "1")
    key = "onnx:multilingual_v2_rnnt"
    library = ModelLibrary()
    for asset in EXPORTS[library.entries[key].repo]:
        _snapshot(hub, asset.repo, asset.revision, (asset.filename,))
    assert _rows(library.download(key))[key]["state"] == "local"


def test_user_changing_folder_during_download_does_not_redirect_files(tmp_path, monkeypatch):
    from src import data_paths
    from src.services.model_library import run_models

    monkeypatch.setattr(data_paths, "selection_path", lambda: tmp_path / "locator")
    monkeypatch.setenv("HF_HUB_OFFLINE", "1")
    data_paths.save_models_dir_selection(tmp_path / "current")
    with pytest.raises(ValueError, match="folder"):
        run_models({"command": "model_download", "directory": str(tmp_path / "previous"), "id": "tinyasr"}, print)
