#!/usr/bin/env bash
# Проверяем реальный frozen worker: батч + live, с чистыми данными и профилем.
set -euo pipefail
BIN="$1"
MODE="$2"
ROOT="$3"
unset GIGAAM_TINYASR_LIBRARY GIGAAM_TINYLID_LIBRARY HF_HUB_CACHE HUGGINGFACE_HUB_CACHE
unset HF_HUB_OFFLINE TRANSFORMERS_OFFLINE
if [[ "$MODE" == offline ]]; then
    export HF_HUB_OFFLINE=1 TRANSFORMERS_OFFLINE=1
elif [[ "$MODE" != online ]]; then
    echo "expected online or offline" >&2
    exit 2
fi
export PYTHONIOENCODING=utf-8 AUDIO_PREPROCESSING_MODE=off
if [[ -z "${PYTHON:-}" ]]; then
    if command -v python >/dev/null; then PYTHON=python; else PYTHON=python3; fi
fi
"$PYTHON" packaging/tinyasr/smoke_fixtures.py "$ROOT/fixtures"
for mode in batch live; do
    # В системном Bash 3.2 macOS пустой массив с set -u считается unset.
    set --
    if [[ "$mode" == live ]]; then set -- --live; fi
    # В offline оба режима стартуют без пользовательских весов. В online
    # вторая проверка повторно использует скачанные веса (как у пользователя).
    CACHE="$ROOT/$MODE"
    if [[ "$MODE" == offline ]]; then CACHE="$ROOT/$MODE-$mode"; fi
    if [[ "$mode" == batch || "$MODE" == offline ]]; then test ! -e "$CACHE"; fi
    export GIGAAM_DATA_DIR="$CACHE/data" GIGAAM_CONFIG_DIR="$CACHE/config"
    export GIGAAM_RUNTIME_DIR="$CACHE/runtime" HF_HOME="$CACHE/hf"
    # Одна RU→EN→UK запись доказывает автоматическое переключение языков,
    # не заставляя onefile PyInstaller распаковывать библиотеку по три раза.
    "$PYTHON" scripts/native_worker_smoke.py "$@" --backend tinyasr --model tinyasr-en-ru-uk \
        --language auto --expect-language ru --expect-language en --expect-language uk \
        "$BIN" "$ROOT/fixtures/mixed.wav" "$ROOT/$MODE-$mode-out"
    if [[ "$mode" == batch ]]; then
        "$PYTHON" scripts/native_worker_smoke.py --backend tinyasr --model tinyasr-en-ru-uk --language en \
            "$BIN" "$ROOT/fixtures/en.wav" "$ROOT/$MODE-batch-en-out"
    fi
    if [[ "$MODE" == offline ]]; then
        test ! -d "$GIGAAM_DATA_DIR/models/tinyasr"
    fi
done
