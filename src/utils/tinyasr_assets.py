"""Зафиксированные веса TinyASR и TinyLID, включая офлайн-комплект."""

from __future__ import annotations

import gzip
import hashlib
import os
import tempfile
from pathlib import Path
from urllib.request import urlopen

from ..config import user_config_dir
from .model_cache import hf_hub_offline
from .tinyasr_catalog import ENGINE_REVISION, LANGUAGES, PACKS

REVISION = "8ca4715e57fce38e7e48a3fc2558776dd29b1d53"
# Веса и каталог кеша не менялись при переходе на API 10.
ABI = 10
LID_REVISION = "3aa39d3ffd3fd25c15be35de1fbc8c2646fef238"
LID_ASSET = ("tinylid.bin", 3873157, "bdbe2aa4284e50a3e925e9d691288dfc1a5e30ae17a4239683029a191ba773c5",
             4438743, "866dcbc28e0c02df2ef06bed564d0b94ccb7c680baa835fcc3f06ab01e7c123b")
# Имя, размер gzip, SHA-256 gzip, размер распакованного файла, SHA-256 файла.
ASSETS = (
    ("en-ru-uk.tzf", 33400935, "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53",
     38257705, "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"),
    ("silero_vad.onnx", 1936861, "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
     2204103, "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"),
)


def model_dir() -> Path:
    root = Path(os.environ.get("GIGAAM_DATA_DIR") or user_config_dir())
    return Path(os.environ.get("GIGAAM_MODELS_DIR") or root / "models") / "tinyasr" / REVISION


def _valid(path: Path, size: int, digest: str) -> bool:
    if not path.is_file() or path.stat().st_size != size:
        return False
    with path.open("rb") as stream:
        checksum = hashlib.sha256()
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            checksum.update(block)
        return checksum.hexdigest() == digest


def _bundled_asset(name, size, digest) -> Path | None:
    from .runtime_manager import bundled_hf_cache_dir

    cache = bundled_hf_cache_dir()
    if cache is not None:
        candidate = cache / "tinyasr" / REVISION / name
        if _valid(candidate, size, digest):
            return candidate
    return None


def installed_packs() -> set[str]:
    """Быстрая подсказка для UI. Перед загрузкой по-прежнему проверяем SHA-256."""
    from .runtime_manager import bundled_hf_cache_dir

    roots = [model_dir()]
    if cache := bundled_hf_cache_dir():
        roots.append(cache / "tinyasr" / REVISION)
    found = set()
    for name, (_, _, size, _) in PACKS.items():
        for root in roots:
            try:
                if (root / name).stat().st_size == size:
                    found.add(name)
                    break
            except OSError:
                continue
    return found


def weights(language="auto"):
    if language in ("auto", "ru", "en", "uk"):
        return ASSETS[0]
    name = LANGUAGES[language][1]
    return (name, *PACKS[name])


def missing_resources(language="auto") -> tuple[str, ...]:
    return tuple(name for name, _, _, size, digest in (weights(language), ASSETS[1], LID_ASSET)
                 if not _bundled_asset(name, size, digest) and not _valid(model_dir() / name, size, digest))


def _ensure_assets(assets, repository, revision, prefix, logger=None, *, directory=None) -> tuple[Path, ...]:
    root = directory or model_dir()
    resolved = []
    for name, compressed_size, compressed_hash, size, digest in assets:
        if bundled := _bundled_asset(name, size, digest):
            resolved.append(bundled)
            continue
        target = root / name
        resolved.append(target)
        if _valid(target, size, digest):
            continue
        if hf_hub_offline():
            raise RuntimeError(f"TinyASR offline: model asset missing or damaged: {name}")
        root.mkdir(parents=True, exist_ok=True)
        if logger:
            logger(f"TinyASR: downloading {name} ({compressed_size / 2**20:.1f} MiB)")
        url = f"https://raw.githubusercontent.com/dkaraush/{repository}/{revision}/{prefix}{name}.gz"
        with urlopen(url, timeout=60) as response:
            compressed = response.read(compressed_size + 1)
        if len(compressed) != compressed_size or hashlib.sha256(compressed).hexdigest() != compressed_hash:
            raise RuntimeError(f"TinyASR: invalid archive {name}")
        data = gzip.decompress(compressed)
        if len(data) != size or hashlib.sha256(data).hexdigest() != digest:
            raise RuntimeError(f"TinyASR: invalid model {name}")
        with tempfile.NamedTemporaryFile(dir=root, delete=False) as stream:
            temporary = Path(stream.name)
            try:
                stream.write(data)
                stream.close()
                os.replace(temporary, target)
            finally:
                temporary.unlink(missing_ok=True)
    return tuple(resolved)


def ensure_assets(logger=None, *, directory=None, language="auto") -> tuple[Path, ...]:
    files = (weights(language), ASSETS[1])
    return _ensure_assets(files, "tinyasr", ENGINE_REVISION, "models/", logger, directory=directory)


def ensure_language_model(logger=None, *, directory=None) -> Path:
    return _ensure_assets((LID_ASSET,), "tinylid", LID_REVISION, "", logger, directory=directory)[0]
