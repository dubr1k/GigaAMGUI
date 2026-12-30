"""Factory utilities for ASR backend selection and fallback."""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

from ...utils.model_cache import hf_hub_offline, onnx_model_is_local
from .mlx_backend import MLXBackend
from .mlx_models import ZAPFORMER_MLX, asr_repo_is_cached
from .models import ONNX_ASR_REPOS, TINYASR_MODEL, onnx_model_repo
from .onnx_backend import OnnxBackend
from .pytorch_backend import PyTorchBackend
from .types import validate_backend_name


def _is_macos_arm64(platform_name: str, machine_name: str) -> bool:
    return platform_name == "darwin" and machine_name == "arm64"


def _default_import_probe(modules: tuple[str, ...]) -> bool:
    try:
        for module in modules:
            __import__(module)
        return True
    except Exception:
        return False


def _mlx_supports_model(model_revision: str) -> bool:
    return model_revision.strip().lower() in {
        "rnnt",
        "e2e_rnnt",
        "v3_e2e_rnnt",
        *ZAPFORMER_MLX,
    }


def create_backend(
    requested_backend: str,
    *,
    model_name: str,
    model_revision: str,
    mlx_repo: str,
    allow_fallback: bool,
    onnx_provider: str = "auto",
    onnx_quantization: str | None = None,
    onnx_model_dir: str | None = None,
    onnx_vad_model: str = "silero",
    platform_name: str = __import__("sys").platform,
    machine_name: str = __import__("platform").machine(),
    import_probe: Callable[[tuple[str, ...]], bool] = _default_import_probe,
    repo_is_cached: Callable[[str], bool] = asr_repo_is_cached,
    offline: bool | None = None,
) -> tuple[Any, str | None]:
    if model_revision == TINYASR_MODEL:
        from .tinyasr_backend import TinyASRBackend

        return TinyASRBackend(), None

    requested = validate_backend_name(requested_backend)
    if offline is None:
        offline = hf_hub_offline()

    # v4 CTC ships as a single INT8 ONNX graph, including on Apple Silicon.
    if model_revision == "v4_ctc":
        if requested != "onnx" or onnx_provider == "auto":
            onnx_provider = "cpu"
        requested = "onnx"
        onnx_quantization = "int8"

    if requested == "pytorch":
        return PyTorchBackend(model=model_name, revision=model_revision), None

    if requested == "onnx":
        return OnnxBackend(
            model=model_revision,
            provider=onnx_provider,
            quantization=onnx_quantization,
            model_dir=onnx_model_dir,
            vad_model=onnx_vad_model,
        ), None

    # MLX_MODEL_REPO задаёт только веса v3. У каждого Zapformer свои веса.
    zapformer = model_revision in ZAPFORMER_MLX
    mlx_model_repo = None if zapformer else mlx_repo
    mlx_modules = ("mlx", "gigaam_mlx")
    if zapformer:
        mlx_modules = (*mlx_modules, "gigaam_mlx.zapformer")
    if model_revision == "multilingual_v2_rnnt":
        mlx_modules = (*mlx_modules, "gigaam_mlx.language")

    if requested == "mlx":
        if not _is_macos_arm64(platform_name, machine_name):
            raise RuntimeError(
                "Явное API mlx доступно только на macOS Apple Silicon (darwin/arm64)"
            )
        if not _mlx_supports_model(model_revision):
            raise RuntimeError(
                f"Модель {model_revision} недоступна в MLX backend"
            )
        if not import_probe(mlx_modules):
            raise RuntimeError("MLX для выбранной модели недоступен. Установите requirements-macos-mlx.txt.")
        return MLXBackend(model=model_revision, repo=mlx_model_repo), None

    # requested == "auto"
    if platform_name == "darwin" and machine_name != "arm64":
        # Под macOS x86_64 нет ни колёс torch>=2.6, ни mlx, поэтому PyTorch-ветка
        # тут не «медленнее», а мертва: она падает с «No module named 'gigaam'»
        # (issue #45). ONNX — единственная работающая цепочка на Intel-маке.
        return OnnxBackend(
            model=model_revision,
            provider=onnx_provider,
            quantization=onnx_quantization,
            model_dir=onnx_model_dir,
            vad_model=onnx_vad_model,
        ), "PyTorch недоступен на macOS x86_64, использован ONNX backend"

    if not _is_macos_arm64(platform_name, machine_name):
        # ONNX remains opt-in until the local WER/CER release corpus passes.
        return PyTorchBackend(model=model_name, revision=model_revision), None

    if not _mlx_supports_model(model_revision):
        if offline and model_revision in ONNX_ASR_REPOS and repo_is_cached(ONNX_ASR_REPOS[model_revision]):
            return OnnxBackend(
                model=model_revision,
                provider=onnx_provider,
                quantization=onnx_quantization,
                model_dir=onnx_model_dir,
                vad_model=onnx_vad_model,
            ), f"Офлайн-режим: использована локальная ONNX-модель {ONNX_ASR_REPOS[model_revision]}"
        return (
            PyTorchBackend(model=model_name, revision=model_revision),
            f"Модель {model_revision} недоступна в MLX; использован PyTorch backend",
        )

    mlx_available = import_probe(mlx_modules)
    mlx_backend = MLXBackend(model=model_revision, repo=mlx_model_repo)
    if offline and (not mlx_available or not repo_is_cached(mlx_backend.repo_id)):
        # Установщик может хранить экспорт в ONNX_MODEL_DIR вне кэша Hub.
        onnx_repo = onnx_model_repo(model_revision)
        if repo_is_cached(onnx_repo) or (
            onnx_model_dir and onnx_model_is_local(onnx_repo, root=onnx_model_dir)
        ):
            return OnnxBackend(
                model=model_revision,
                provider=onnx_provider,
                quantization=onnx_quantization,
                model_dir=onnx_model_dir,
                vad_model=onnx_vad_model,
            ), (
                f"Офлайн-режим (HF_HUB_OFFLINE): MLX-модель {mlx_backend.repo_id} недоступна, "
                f"использован ONNX backend с моделью {onnx_repo}"
            )
    if mlx_available:
        return mlx_backend, None

    if allow_fallback:
        return PyTorchBackend(model=model_name, revision=model_revision), "MLX недоступен (mlx/gigaam_mlx не импортируются), использован fallback PyTorch"

    raise RuntimeError("MLX backend недоступен для auto-настройки на этой платформе")


def create_backend_from_config(
    *,
    requested_backend: str,
    model_name: str,
    model_revision: str,
    mlx_model_repo: str,
    allow_fallback: bool,
    onnx_provider: str = "auto",
    onnx_quantization: str | None = None,
    onnx_model_dir: str | None = None,
    onnx_vad_model: str = "silero",
    platform_name: str = __import__("sys").platform,
    machine_name: str = __import__("platform").machine(),
    import_probe: Callable[[tuple[str, ...]], bool] = _default_import_probe,
    repo_is_cached: Callable[[str], bool] = asr_repo_is_cached,
    offline: bool | None = None,
):
    return create_backend(
        requested_backend=requested_backend,
        model_name=model_name,
        model_revision=model_revision,
        mlx_repo=mlx_model_repo,
        allow_fallback=allow_fallback,
        onnx_provider=onnx_provider,
        onnx_quantization=onnx_quantization,
        onnx_model_dir=onnx_model_dir,
        onnx_vad_model=onnx_vad_model,
        platform_name=platform_name,
        machine_name=machine_name,
        import_probe=import_probe,
        repo_is_cached=repo_is_cached,
        offline=offline,
    )
