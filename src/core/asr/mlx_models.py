"""Выбор весов MLX без импорта MLX и запуска Metal."""

from pathlib import Path

from ...utils.model_cache import (
    hf_hub_cache_dir,
    hf_hub_offline,
    hf_repo_cache_name,
    hf_repo_is_cached,
)
from ...utils.runtime_manager import bundled_hf_cache_dir
from .models import snapshot_missing_files

MULTILINGUAL_REPO = "aystream/GigaAM-Multilingual-v2-mlx"
MULTILINGUAL_REVISION = "7b1658a966fe1d448d7545dc4270b81835629b78"
MULTILINGUAL_FILES = ("config.json", "tokenizer.model", "weights.safetensors")

# Имена в приложении и в gigaam_mlx у v4 различаются.
ZAPFORMER_MLX = {
    "v4_rnnt": ("v4_e2e_rnnt", "aystream/GigaAM-v4-e2e-rnnt-mlx"),
    "multilingual_v2_rnnt": ("multilingual_v2_rnnt", MULTILINGUAL_REPO),
}


def multilingual_snapshot() -> Path | None:
    """Неполная загрузка не должна вытеснять рабочую офлайн-модель ONNX."""
    bundled = bundled_hf_cache_dir()
    hubs = [hf_hub_cache_dir()]
    if bundled is not None:
        hubs.insert(0, bundled / "hub")
    for hub in hubs:
        snapshot = hub / hf_repo_cache_name(MULTILINGUAL_REPO) / "snapshots" / MULTILINGUAL_REVISION
        if not snapshot_missing_files(snapshot, MULTILINGUAL_FILES):
            return snapshot
    return None


def asr_repo_is_cached(repo_id: str) -> bool:
    if repo_id == MULTILINGUAL_REPO:
        return multilingual_snapshot() is not None
    return hf_repo_is_cached(repo_id)


def download_multilingual_snapshot() -> Path:
    if hf_hub_offline():
        raise FileNotFoundError(f"В локальном кэше нет полного набора файлов {MULTILINGUAL_REPO}")

    from huggingface_hub import hf_hub_download

    for name in MULTILINGUAL_FILES:
        hf_hub_download(
            repo_id=MULTILINGUAL_REPO, revision=MULTILINGUAL_REVISION,
            filename=name, cache_dir=str(hf_hub_cache_dir()),
        )
    snapshot = multilingual_snapshot()
    if snapshot is None:
        raise FileNotFoundError(f"Не все файлы {MULTILINGUAL_REPO} доступны после загрузки")
    return snapshot
