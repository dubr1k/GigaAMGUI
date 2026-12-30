"""Full-context GigaAM v4 and Multilingual v2 ONNX exports.

These are third-party Zapformer exports, not onnx-asr model identifiers. The
encoder and RNNT advance graphs are self-contained; no model Python code is
executed. Network downloads and their expected digests are pinned independently
of the remote repository's moving default branch.
"""

from __future__ import annotations

import hashlib
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import numpy as np

from ...utils.model_cache import hf_hub_cache_dir, hf_hub_offline
from .types import normalize_window_audio


@dataclass(frozen=True)
class Asset:
    repo: str
    revision: str
    filename: str
    sha256: str


_CTC = "guest363/gigaam-v4-e2e-ctc-int8-onnx"
_CTC_REV = "cba7ac76a55dc9aaa3a6982e16d71552d266e8cc"
_V4 = "guest363/gigaam-v4-e2e-rnnt-int8-onnx"
_MULTI = "DonYin/gigaam-multilingual-v2-onnx"
_V4_REV = "b325c09e4b92368930db3f7ae9948fde45fa5572"
_MULTI_REV = "1a61a2fb7d5d4fb739e069b1e8bed0b5f5b5baf0"

EXPORTS = {
    _CTC: (
        Asset(_CTC, _CTC_REV, "gigaam_ctc_q.onnx", "0123bcccbe25b4e6775b9350d87e8fb77812fd07ea80cbbaee0f4dbe243d3750"),
        Asset(_CTC, _CTC_REV, "gigaam_ctc_vocab.txt", "4d2eff5a043cc91a9b42a58640acffd9081465067c300250dd261828b0cb6e86"),
    ),
    _V4: (
        Asset(_V4, _V4_REV, "rnnt_encoder.onnx", "6c975ed5909e6ccb97263f163ee7f67386e2b6ff26f27682e131391a904ac5fe"),
        Asset(_V4, _V4_REV, "rnnt_advance.onnx", "f2662f86c17474ee5d382ee5e039fa88a119aff1ffdd49612494d64eae8950ec"),
        Asset(_V4, _V4_REV, "rnnt_e2e_tokenizer.model", "f547bcb38e071694ef1ddb25d9d40c86b4ab88cd0b16ab9fd52f27dd52c48e39"),
    ),
    _MULTI: (
        Asset(_MULTI, _MULTI_REV, "multilingual_v2_rnnt_encoder.int8.onnx", "0929f08fb05cf7c18ea11a30318770377fe1de3879d07722c16c662b85a15082"),
        Asset(_MULTI, _MULTI_REV, "multilingual_v2_rnnt_advance.onnx", "32eac2abd4c5fbcc3cded3a4f62280ff719b11f2e4353bef69fe4a7151e90d30"),
        Asset(_MULTI, _MULTI_REV, "multilingual_v2_rnnt_e2e_vocab.txt", "0d6873073f5ba056dcd2ecd57654f27ff84c2474c7b399b6d39a9dfecdf533f1"),
        Asset("ai-sage/GigaAM-Multilingual-v2", "c21483b5e185ff32f6fb2e2c801f92f4e7fbfee8", "e2e_tokenizer.model", "3b049685e51a893350452f31613b47f4bd7640857f53facdf32266de82df3c0a"),
    ),
}


def _resolve_asset(asset: Asset, directory: Path | None, offline: bool | None) -> Path:
    local = directory / asset.filename if directory is not None else None
    if local is not None and local.is_file():
        path = local
    elif directory is not None and offline is not False:
        raise FileNotFoundError(f"Missing ONNX model file: {local}")
    else:
        from huggingface_hub import hf_hub_download  # noqa: PLC0415

        path = Path(hf_hub_download(
            repo_id=asset.repo,
            revision=asset.revision,
            filename=asset.filename,
            local_dir=directory,
            **({"cache_dir": str(hf_hub_cache_dir())} if directory is None else {}),
            local_files_only=bool(offline) or hf_hub_offline(),
        ))
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    if digest.hexdigest() != asset.sha256:
        raise ValueError(f"ONNX model file failed SHA-256 verification: {path}")
    return path


class ZapformerModel:
    """Adapter for the subset of onnx-asr's recognition interface used here."""

    def __init__(self, model: str, files: dict[str, Path], providers: list[Any] | None):
        import onnxruntime as ort  # noqa: PLC0415
        from onnx_asr.preprocessors.numpy_preprocessor import GigaamPreprocessorNumpy  # noqa: PLC0415

        self.preprocessor = GigaamPreprocessorNumpy("gigaam_v3")
        self.ctc_vocab = None
        if model == _CTC:
            lines = files["gigaam_ctc_vocab.txt"].read_text(encoding="utf-8").splitlines()
            # Space is token 0. Do not strip the left side of the vocabulary.
            vocab = [line.rsplit(" ", 1) for line in lines]
            if len(vocab) != 146 or vocab[0] != [" ", "0"] or vocab[-1] != ["<blk>", "145"] or any(
                len(entry) != 2 or entry[1] != str(i) for i, entry in enumerate(vocab)
            ):
                raise ValueError("Invalid v4 CTC vocabulary")
            self.ctc_vocab = [entry[0] for entry in vocab]
            self.encoder = ort.InferenceSession(str(files["gigaam_ctc_q.onnx"]), providers=providers)
            return

        import sentencepiece as spm  # noqa: PLC0415

        self.multilingual = model == _MULTI
        self._coreml_mask = self.multilingual and any(
            (provider[0] if isinstance(provider, tuple) else provider) == "CoreMLExecutionProvider"
            for provider in providers or ()
        )
        if self.multilingual:
            encoder = files["multilingual_v2_rnnt_encoder.int8.onnx"]
            advance = files["multilingual_v2_rnnt_advance.onnx"]
            tokenizer = files["e2e_tokenizer.model"]
        else:
            encoder = files["rnnt_encoder.onnx"]
            advance = files["rnnt_advance.onnx"]
            tokenizer = files["rnnt_e2e_tokenizer.model"]

        self.tokenizer = spm.SentencePieceProcessor(model_file=str(tokenizer))
        if self.multilingual:
            # The export contains a text vocabulary rather than a tokenizer.
            # Verify it is the same vocabulary as the pinned upstream model.
            with files["multilingual_v2_rnnt_e2e_vocab.txt"].open(encoding="utf-8") as stream:
                vocab = [line.rstrip("\n").rsplit(" ", 1) for line in stream]
            if len(vocab) != self.tokenizer.get_piece_size() + 1 or any(
                int(index) != i or piece != self.tokenizer.id_to_piece(i)
                for i, (piece, index) in enumerate(vocab[:-1])
            ) or vocab[-1] != ["<blk>", str(self.tokenizer.get_piece_size())]:
                raise ValueError("Multilingual ONNX vocabulary does not match its tokenizer")

        options = ort.SessionOptions()
        if not self.multilingual:
            # guest363's CPU graph has already been optimized and serialized.
            options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_DISABLE_ALL
        self.encoder = ort.InferenceSession(str(encoder), sess_options=options, providers=providers)
        self.advance = ort.InferenceSession(str(advance), sess_options=options, providers=providers)

    def with_timestamps(self) -> ZapformerModel:
        return self

    def recognize(self, waveform: np.ndarray, *, sample_rate: int = 16_000):
        from onnx_asr.asr import TimestampedResult  # noqa: PLC0415

        audio = normalize_window_audio(waveform, sample_rate)
        if not len(audio):
            return TimestampedResult("")
        if not np.isfinite(audio).all() or len(audio) > 30 * 16_000:
            raise ValueError("Expected finite mono audio of at most 30 seconds")
        # The frontend and encoder need a minimum context for very short clips.
        if len(audio) < 16_000:
            audio = np.pad(audio, (0, 16_000 - len(audio)))
        features, lengths = self.preprocessor(audio[None, :], np.array([len(audio)], dtype=np.int64))
        if self.ctc_vocab is not None:
            scores, = self.encoder.run(["log_probs"], {"features": features, "feature_lengths": lengths})
            if (scores.ndim != 3 or scores.shape[0] != 1 or scores.shape[2] != len(self.ctc_vocab)
                    or not np.isfinite(scores).all()):
                raise ValueError("Invalid v4 CTC log probabilities")
            ids = scores[0].argmax(axis=-1)
            # Collapse repeats before filtering blanks so e.g. л <blk> л survives.
            changed = np.diff(ids, prepend=-1) != 0
            frames = np.flatnonzero(changed & (ids != len(self.ctc_vocab) - 1))
            pieces = [self.ctc_vocab[i] for i in ids[frames]]
            return TimestampedResult("".join(pieces).strip(), (frames * 0.04).tolist(), pieces)

        # Core ML NeuralNetwork округляет нечётный размер > 2048 при расчёте
        # маски (например, 2499 → 2500). В пределах 30 с достаточно одного
        # нулевого кадра. Исходная длина исключает этот кадр из распознавания.
        frames = features.shape[-1]
        if self._coreml_mask and frames > 2048 and frames % 2:
            features = np.pad(features, ((0, 0), (0, 0), (0, 1)))
        inputs = {"audio_signal": features, "length": lengths}
        if self.multilingual:
            language = np.zeros((1, 32), dtype=np.float32)
            language[0, 0] = 1.0  # auto-detect language
            inputs["language_vector"] = language
        encoded_length, projected = self.encoder.run(None, inputs)
        outputs = self.advance.run(None, {"projected": projected, "lengths": encoded_length})
        token_array = np.asarray(outputs[0])
        if token_array.ndim != 3 or token_array.shape[1] < 1 or token_array.shape[2] != 1:
            raise ValueError("Unexpected RNNT token output shape")
        row = token_array[:, 0, 0]
        mask = row >= 0
        ids = [int(value) for value in row[mask]]
        if any(value >= self.tokenizer.get_piece_size() for value in ids):
            raise ValueError("RNNT returned a token outside the tokenizer vocabulary")
        text = self.tokenizer.decode(ids)
        if not self.multilingual:
            # guest363's graph exposes tokens but not their encoder frame indices.
            return TimestampedResult(text)
        if len(outputs) != 2 or np.shape(outputs[1]) != token_array.shape:
            raise ValueError("Multilingual RNNT did not return matching token frames")
        frames = np.asarray(outputs[1])[:, 0, 0][mask]
        if np.any(frames < 0) or np.any(frames >= int(np.asarray(encoded_length).reshape(-1)[0])):
            raise ValueError("Multilingual RNNT returned invalid token frames")
        pieces = [self.tokenizer.id_to_piece(value) for value in ids]
        return TimestampedResult(text, (frames.astype(np.float64) * 0.04).tolist(), pieces)


def load_zapformer(
    model: str,
    *,
    path: str | Path | None,
    offline: bool | None,
    quantization: str | None,
    providers: list[Any] | None,
) -> ZapformerModel:
    if quantization not in (None, "int8"):
        raise ValueError(f"{model} is only available as an INT8 encoder; unsupported quantization: {quantization}")
    directory = Path(path) if path is not None else None
    files = {asset.filename: _resolve_asset(asset, directory, offline) for asset in EXPORTS[model]}
    if model in (_V4, _MULTI) and providers is not None:
        # В обоих INT8-энкодерах MLProgram передаёт неверную форму тензора
        # в Reshape блока attention. Формат меняем только для этих экспортов.
        providers = [
            (provider[0], {**provider[1], "ModelFormat": "NeuralNetwork"})
            if isinstance(provider, tuple) and provider[0] == "CoreMLExecutionProvider"
            else provider
            for provider in providers
        ]
    return ZapformerModel(model, files, providers)
