#!/usr/bin/env bash
# Exercise the real pinned models in source and the packaged worker, offline.
set -euo pipefail
BIN="${1:?Pass the packaged application executable}"
: "${RUNNER_TEMP:?Set RUNNER_TEMP to an isolated directory}"
unset HF_TOKEN HUGGING_FACE_HUB_TOKEN HUGGINGFACE_HUB_TOKEN HF_TOKEN_PATH
unset HF_HUB_OFFLINE TRANSFORMERS_OFFLINE HF_HUB_CACHE HUGGINGFACE_HUB_CACHE TRANSFORMERS_CACHE
export ASR_SMOKE_HOME="$RUNNER_TEMP/gigaam-new-onnx-smoke"
export GIGAAM_DATA_DIR="$ASR_SMOKE_HOME/data" GIGAAM_CONFIG_DIR="$ASR_SMOKE_HOME/config"
export HF_HOME="$ASR_SMOKE_HOME/hf" ONNX_MODEL_DIR="$ASR_SMOKE_HOME/onnx"
export PYTHONIOENCODING=utf-8
export HF_HUB_DISABLE_IMPLICIT_TOKEN=1 HF_HUB_DISABLE_XET=1 ASR_SEGMENTATION_MODE=fixed_chunks AUDIO_PREPROCESSING_MODE=off
python download_models.py --backend onnx --provider cpu --skip-vad \
  --model-dir "$ONNX_MODEL_DIR" --model v4_rnnt --model multilingual_v2_rnnt
export HF_HUB_OFFLINE=1
GIGAAM_TEST_REAL_ONNX=1 python -m pytest -q \
  tests/test_zapformer_onnx.py::test_real_pinned_model_on_speech_when_requested
chmod +x "$BIN" || true
for model in v4_rnnt multilingual_v2_rnnt; do
  python scripts/native_worker_smoke.py "$BIN" tests/fixtures/liquid_smoke.wav \
    "$ASR_SMOKE_HOME/frozen-$model" --backend onnx --model "$model"
done
