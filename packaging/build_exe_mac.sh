#!/bin/bash
# Сборка .app для macOS (GigaAM v3 Transcriber)
# Результат: dist/GigaAMTranscriber.app
# Запуск: bash scripts/build_exe_mac.sh

set -e

# Полная macOS-сборка включает доступный в GUI backend Sortformer. Значение
# можно явно отключить через GIGAAM_BUNDLE_SORTFORMER=0 для отладочной сборки.
export GIGAAM_BUNDLE_SORTFORMER="${GIGAAM_BUNDLE_SORTFORMER:-1}"

# Скрипт лежит в scripts/ — работаем из корня проекта.
cd "$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

if [[ "$(uname -s)" != "Darwin" ]]; then
    echo "[ERROR] build_exe_mac.sh предназначен только для macOS."
    exit 1
fi

if [[ "$(uname -m)" != "arm64" ]]; then
    echo "[ERROR] Требуется Apple Silicon (arm64) для текущего пайплайна."
    exit 1
fi

echo "============================================================"
echo " GigaAM Transcriber — Сборка macOS .app"
echo "============================================================"
echo ""

# ── Найти Python ──────────────────────────────────────────────────────────────
PYTHON="${GIGAAM_BUILD_PYTHON:-}"
if [ -n "$PYTHON" ] && [ ! -x "$PYTHON" ]; then
    echo "[ERROR] GIGAAM_BUILD_PYTHON не указывает на исполняемый Python: $PYTHON"
    exit 1
fi
if [ -n "${CONDA_PREFIX:-}" ] && [ -x "$CONDA_PREFIX/bin/python" ]; then
    if [ -z "$PYTHON" ]; then
        PYTHON="$CONDA_PREFIX/bin/python"
    fi
fi
for py in .venv/bin/python python3 python; do
    if [ -z "$PYTHON" ] && command -v "$py" &>/dev/null; then
        PYTHON="$py"
        break
    fi
done

if [ -z "$PYTHON" ]; then
    echo "[ERROR] Python не найден. Установи через Homebrew:"
    echo "  brew install python"
    exit 1
fi

$PYTHON --version

# Конфликтные копии Syncthing в site-packages тихо подменяют пакеты и их
# метаданные (пустой namespace gigaam, dist-info без METADATA) — бандл
# собирается «зелёным», но без кода модели. Проверяем до сборки.
if ! $PYTHON scripts/check_site_packages.py; then
    echo "[ERROR] Окружение сборки повреждено (см. выше)."
    exit 1
fi
echo ""

# ── Проверить gigaam ──────────────────────────────────────────────────────────
# `from gigaam import load_model`, а не `import gigaam`: каталог-пустышка
# gigaam/ в site-packages (конфликтные копии Syncthing) импортируется как
# namespace-пакет и затеняет editable-установку — бандл уезжал без модели.
if ! $PYTHON -c "from gigaam import load_model; import torch; import torchaudio; import PyQt6; import mlx; import gigaam_mlx.zapformer" 2>/dev/null; then
    echo "[ERROR] Пакет gigaam не найден. Установи зависимости:"
    echo "  python3 -m venv .venv"
    echo "  .venv/bin/python -m pip install -r requirements.txt"
    echo "  .venv/bin/python -m pip install git+https://github.com/salute-developers/GigaAM.git@559d88d6b72541412743929f633a6ae7c9950b85#egg=gigaam --no-build-isolation"
    echo "  .venv/bin/python -m pip install git+https://github.com/aystream/gigaam-mlx.git@3cc96995b7e5d8b5e427933f35b089670567eef6#egg=gigaam-mlx"
    exit 1
fi
echo "[OK] зависимости GUI найдены"

# Без этих пакетов collect_live_capture_deps() молча собирал бандл без
# live-захвата, и вкладка Live падала уже у пользователя (issue #47).
if ! $PYTHON -c "import sounddevice; import AVFoundation; import ScreenCaptureKit" 2>/dev/null; then
    echo "[ERROR] Зависимости live-захвата не найдены:"
    echo "  $PYTHON -m pip install -r requirements-live-macos.txt"
    exit 1
fi
echo "[OK] зависимости live-захвата найдены"

if [[ "$GIGAAM_BUNDLE_SORTFORMER" =~ ^(1|true|yes|on)$ ]]; then
    if ! $PYTHON -c "from nemo.collections.asr.models import SortformerEncLabelModel" 2>/dev/null; then
        echo "[ERROR] GIGAAM_BUNDLE_SORTFORMER включён, но NeMo ASR не установлен."
        echo "  $PYTHON -m pip install -r requirements-sortformer.txt"
        exit 1
    fi
    echo "[OK] зависимости NVIDIA Sortformer найдены"
fi

# ── PyInstaller ───────────────────────────────────────────────────────────────
echo ""
echo "[1/4] Проверка PyInstaller..."
$PYTHON -m PyInstaller --version >/dev/null
echo "[OK] PyInstaller найден"

# ── Очистка ───────────────────────────────────────────────────────────────────
echo ""
echo "[2/4] Очистка предыдущей сборки..."
rm -rf "dist/GigaAMTranscriber.app" "build/gigaam_app_mac" "build/GigaAMTranscriber" "dist/GigaAMTranscriber"

# ── Сборка ────────────────────────────────────────────────────────────────────
echo ""
echo "[3/4] Сборка .app (может занять 5-20 минут)..."
echo ""
export PYTHONPATH="$(pwd)/pyinstaller_hooks${PYTHONPATH:+:$PYTHONPATH}"
GIGAAM_TINYASR_TARGET=aarch64-apple-darwin "$PYTHON" packaging/tinyasr/build.py
$PYTHON -m PyInstaller packaging/gigaam_app_mac.spec --noconfirm

echo ""
echo "[4/4] Проверка итогового .app..."
$PYTHON scripts/verify_macos_bundle.py dist/GigaAMTranscriber.app
$PYTHON packaging/verify_macos_community.py dist/GigaAMTranscriber.app

echo ""
echo "============================================================"
echo " СБОРКА УСПЕШНА!"
echo " .app находится в: dist/GigaAMTranscriber.app"
echo ""
echo " При первом запуске скачается модель GigaAM (~1-2 GB)"
echo " Токен не нужен — модель публичная."
echo "============================================================"
