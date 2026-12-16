"""Файлы для ручной загрузки. Имена и зафиксированные ревизии совпадают с движками."""
from __future__ import annotations

from dataclasses import dataclass

from src.config import ONNX_ONLY_BUILD, ONNX_QUANTIZATION
from src.core.asr.mlx_models import MULTILINGUAL_FILES, MULTILINGUAL_REVISION, ZAPFORMER_MLX
from src.core.asr.models import ASR_MODELS, ONNX_ASR_REPOS, TRANSFORMERS_ASR_FILES, TRANSFORMERS_ASR_MODELS
from src.core.asr.pytorch_backend import gigaam_checkpoint_files
from src.core.asr.zapformer_onnx import EXPORTS
from src.core.diarization.onnx_embeddings import ONNX_EMBEDDING_REPO
from src.core.diarization.onnx_segmentation import ONNX_SEGMENTATION_REPO
from src.core.diarization.sortformer_onnx import (
    SORTFORMER_ONNX_FILENAME,
    SORTFORMER_ONNX_REPO_ID,
    SORTFORMER_ONNX_REVISION,
)
from src.utils import tinyasr_assets


@dataclass(frozen=True)
class Model:
    id: str
    title: str
    mb: int  # примерный размер на диске до загрузки
    files: tuple[str, ...]
    repo: str = ""
    revision: str | None = None
    gated: bool = False

    @property
    def managed(self) -> bool:
        return self.id.startswith("onnx:")


def catalogue(apple: bool):
    int8 = ONNX_QUANTIZATION == "int8"
    suffix = ".int8.onnx" if int8 else ".onnx"
    sizes = {"v3_e2e_rnnt": (893, 227), "multilingual_ctc": (886, 225), "multilingual_large_ctc": (2345, 592)}
    for model, repo in ONNX_ASR_REPOS.items():
        precision = "INT8" if int8 or repo in EXPORTS else "FP32"
        if repo in EXPORTS:
            files = tuple(asset.filename for asset in EXPORTS[repo])
            size = 804 if model == "multilingual_v2_rnnt" else 246
        elif model == "v3_e2e_rnnt":
            files = ("config.json", "v3_e2e_rnnt_vocab.txt",
                     *(f"v3_e2e_rnnt_{part}{suffix}" for part in ("encoder", "decoder", "joint")))
            size = sizes[model][int8]
        else:
            files = ("config.json", "multilingual_vocab.txt", model + suffix)
            if model == "multilingual_large_ctc" and not int8:
                files += (model + suffix + ".data",)
            size = sizes[model][int8]
        title = ASR_MODELS[model].removesuffix(" (current)")
        yield Model(f"onnx:{model}", f"{title} · ONNX {precision}", size, files, repo)

    if apple:
        for model, size in (("v3_e2e_rnnt", 890), ("v4_rnnt", 476), ("multilingual_v2_rnnt", 1559)):
            repo = ZAPFORMER_MLX[model][1] if model in ZAPFORMER_MLX else "aystream/GigaAM-v3-e2e-rnnt-mlx"
            revision = MULTILINGUAL_REVISION if model == "multilingual_v2_rnnt" else None
            title = ASR_MODELS[model].removesuffix(" (current)")
            yield Model(f"mlx:{model}", f"{title} · MLX", size, MULTILINGUAL_FILES, repo, revision)

    if not ONNX_ONLY_BUILD:
        for model, size in (("v3_e2e_rnnt", 449), ("multilingual_ctc", 883), ("multilingual_large_ctc", 2342),
                            ("v4_rnnt", 492), ("multilingual_v2_rnnt", 1581)):
            title = ASR_MODELS[model].removesuffix(" (current)")
            if model in TRANSFORMERS_ASR_MODELS:
                repo, revision = TRANSFORMERS_ASR_MODELS[model]
                yield Model(f"pytorch:{model}", f"{title} · PyTorch", size, TRANSFORMERS_ASR_FILES, repo, revision)
            else:
                yield Model(f"pytorch:{model}", f"{title} · PyTorch", size, gigaam_checkpoint_files(model))

    yield Model("tinyasr", "TinyASR + TinyLID · RU / EN / UK", 45,
                tuple(row[0] for row in (*tinyasr_assets.ASSETS, tinyasr_assets.LID_ASSET)))
    yield Model("onnx:silero", "Silero VAD · ONNX", 2, ("config.json", "silero_vad.onnx"),
                "istupakov/silero-vad-onnx")
    yield Model("onnx:segmentation", "Pyannote Segmentation 3.0 · ONNX", 6, ("config.json", "onnx/model.onnx"),
                ONNX_SEGMENTATION_REPO)
    yield Model("onnx:wespeaker", "WeSpeaker ResNet34 · ONNX", 26, ("config.yaml", "voxceleb_resnet34.onnx"),
                ONNX_EMBEDDING_REPO)
    yield Model("onnx:sortformer", "NVIDIA Sortformer 4spk v2.1 · ONNX", 472, (SORTFORMER_ONNX_FILENAME,),
                SORTFORMER_ONNX_REPO_ID, SORTFORMER_ONNX_REVISION)
    if not ONNX_ONLY_BUILD:
        yield Model("pytorch:vad", "Pyannote Segmentation 3.0 · PyTorch", 6, ("pytorch_model.bin",),
                    "pyannote/segmentation-3.0", gated=True)
        yield Model("nemo:sortformer", "NVIDIA Sortformer 4spk v2.1 · NeMo", 472,
                    ("diar_streaming_sortformer_4spk-v2.1.nemo",), "nvidia/diar_streaming_sortformer_4spk-v2.1")
