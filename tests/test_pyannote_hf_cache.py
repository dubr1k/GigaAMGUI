import os

import pytest

from huggingface_hub import file_download

from src.core.diarization.pyannote_backend import _prepare_windows_hf_cache
from src.utils.model_cache import hf_repo_cache_name


def test_pyannote_cache_uses_readable_files_when_symlink_creation_lies(tmp_path, monkeypatch):
    root = tmp_path / "hub"
    repo = "pyannote/speaker-diarization-3.1"
    repo_cache = root / hf_repo_cache_name(repo)
    source = repo_cache / "blobs" / "model-hash"
    source.parent.mkdir(parents=True)
    source.write_bytes(b"real model configuration")
    target = repo_cache / "snapshots" / "revision" / "config.yaml"
    target.parent.mkdir(parents=True)

    real_symlink = os.symlink

    def broken_symlink(source, destination, *args, **kwargs):
        # CrossOver accepts same-directory links but cannot read links with "..".
        if ".." in os.fspath(source).replace("\\", "/").split("/"):
            source = "nonexistent-target"
        real_symlink(source, destination, *args, **kwargs)

    monkeypatch.setattr(os, "symlink", broken_symlink)
    monkeypatch.setattr(file_download, "_are_symlinks_supported_in_dir", {})
    _prepare_windows_hf_cache([root], [repo])
    file_download._create_symlink(str(source), str(target), new_blob=False)

    assert target.read_bytes() == b"real model configuration"


def test_pyannote_cache_keeps_working_symlinks(tmp_path, monkeypatch):
    probe_source = tmp_path / "probe-source"
    probe_source.write_bytes(b"probe")
    probe_link = tmp_path / "probe-link"
    try:
        os.symlink(probe_source.name, probe_link)
        if probe_link.read_bytes() != b"probe":
            pytest.skip("symlinks are not readable")
    except OSError:
        pytest.skip("symlinks are unavailable")

    root = tmp_path / "hub"
    repo = "pyannote/segmentation-3.0"
    repo_cache = root / hf_repo_cache_name(repo)
    source = repo_cache / "blobs" / "model-hash"
    source.parent.mkdir(parents=True)
    source.write_bytes(b"model weights")
    target = repo_cache / "snapshots" / "revision" / "pytorch_model.bin"
    target.parent.mkdir(parents=True)
    monkeypatch.setattr(file_download, "_are_symlinks_supported_in_dir", {})

    _prepare_windows_hf_cache([root], [repo])
    file_download._create_symlink(str(source), str(target), new_blob=False)

    assert target.is_symlink()
    assert target.read_bytes() == b"model weights"
