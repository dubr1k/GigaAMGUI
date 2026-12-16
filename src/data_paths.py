"""Ранний выбор единого каталога данных без импорта Qt, torch или config."""

from __future__ import annotations

import json
import os
import re
import sys
import tempfile
from dataclasses import dataclass
from pathlib import Path

DATA_DIR_ENV = "GIGAAM_DATA_DIR"
MODELS_DIR_ENV = "GIGAAM_MODELS_DIR"
DATA_DIR_RECOVERY_ENV = "GIGAAM_DATA_DIR_RECOVERY_REQUIRED"
_SELECTION_FILE = "data_directory.json"


@dataclass(frozen=True)
class DataLayout:
    root: Path
    runtime_dir: Path
    models_dir: Path
    pytorch_model_dir: Path
    huggingface_dir: Path
    onnx_model_dir: Path
    torch_home: Path
    nemo_home: Path
    deepfilter_dir: Path


def default_config_dir() -> Path:
    """Системный config-каталог, где хранится только указатель на выбранный root."""
    if sys.platform == "darwin":
        return Path.home() / "Library" / "Application Support" / "GigaAMTranscriber"
    if sys.platform == "win32":
        base = os.environ.get("APPDATA") or str(Path.home() / "AppData" / "Roaming")
        return Path(base) / "GigaAMTranscriber"
    base = os.environ.get("XDG_CONFIG_HOME") or str(Path.home() / ".config")
    return Path(base) / "GigaAMTranscriber"


def selection_path() -> Path:
    return default_config_dir() / _SELECTION_FILE


def _normalized(path: str | os.PathLike[str]) -> Path:
    text = os.path.expandvars(os.path.expanduser(os.fspath(path).strip()))
    if not text:
        raise ValueError("Каталог данных не задан / Data directory is empty")
    result = Path(text).absolute()
    if sys.platform == "win32" and re.search(r"[а-яА-ЯёЁ]", str(result)):
        raise ValueError(
            "Путь к данным не должен содержать кириллицу в Windows / "
            "The Windows data path must not contain Cyrillic characters"
        )
    return result


def layout_for(path: str | os.PathLike[str], *, models_dir: str | os.PathLike[str] | None = None) -> DataLayout:
    root = _normalized(path)
    models = _normalized(models_dir) if models_dir is not None else root / "models"
    return DataLayout(
        root=root,
        runtime_dir=root / "runtimes",
        models_dir=models,
        pytorch_model_dir=models / "gigaam",
        huggingface_dir=models / "huggingface",
        onnx_model_dir=models / "onnx",
        torch_home=models / "torch",
        nemo_home=models / "nemo",
        deepfilter_dir=models / "deepfilter",
    )


def ensure_data_layout(layout: DataLayout) -> None:
    """Создать layout и проверить запись безопасным уникальным temp-файлом."""
    layout.runtime_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(prefix=".gigaam-write-test-", dir=layout.root):
        pass
    _ensure_models(layout)


def _ensure_models(layout: DataLayout) -> None:
    for directory in (
        layout.pytorch_model_dir,
        layout.huggingface_dir,
        layout.onnx_model_dir,
        layout.torch_home,
        layout.nemo_home,
        layout.deepfilter_dir,
    ):
        directory.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(prefix=".gigaam-write-test-", dir=layout.models_dir):
        pass


def apply_data_dir(
    path: str | os.PathLike[str],
    *,
    force_specialized: bool = False,
    create: bool = True,
    models_dir: str | os.PathLike[str] | None = None,
) -> DataLayout:
    """Направить все крупные кэши и runtime под единый root.

    Специализированные переменные окружения сохраняют приоритет, если вызывающий
    код не запросил переключение через --data-dir или подтверждение в настройках.
    """
    layout = layout_for(path, models_dir=models_dir)
    if create:
        # Проверяем root до изменения процесса: нерабочий путь не должен
        # оставить частично переключённое окружение.
        ensure_data_layout(layout)

    os.environ[DATA_DIR_ENV] = str(layout.root)
    if force_specialized or "GIGAAM_RUNTIME_DIR" not in os.environ:
        os.environ["GIGAAM_RUNTIME_DIR"] = str(layout.runtime_dir)
    if models_dir is not None:
        os.environ[MODELS_DIR_ENV] = str(layout.models_dir)
    elif force_specialized:
        os.environ.pop(MODELS_DIR_ENV, None)
    _apply_models(layout, force_specialized or models_dir is not None)
    return layout


def _apply_models(layout: DataLayout, force_specialized: bool) -> None:
    values = {
        "GIGAAM_PYTORCH_MODEL_DIR": layout.pytorch_model_dir,
        "HF_HOME": layout.huggingface_dir,
        "TORCH_HOME": layout.torch_home,
        "NEMO_HOME": layout.nemo_home,
        "GIGAAM_DEEPFILTER_DIR": layout.deepfilter_dir,
        # A bundled snapshot remains a read-only fallback. Both packaged GUI
        # and source TUI must also see the same writable ONNX downloads.
        "ONNX_MODEL_DIR": layout.onnx_model_dir,
    }
    for key, value in values.items():
        if force_specialized or key not in os.environ:
            os.environ[key] = str(value)
    # Explicit Hub cache overrides HF_HOME unless the caller forces a new root.
    hf_hub = Path(os.environ["HF_HOME"]) / "hub"
    if force_specialized:
        for key in ("HF_HUB_CACHE", "HUGGINGFACE_HUB_CACHE", "TRANSFORMERS_CACHE",
                    "PYTORCH_TRANSFORMERS_CACHE", "PYTORCH_PRETRAINED_BERT_CACHE"):
            os.environ[key] = str(hf_hub)
    if "HUGGINGFACE_HUB_CACHE" not in os.environ:
        os.environ["HUGGINGFACE_HUB_CACHE"] = str(hf_hub)
    # pyannote.audio 3.1 reads PYANNOTE_CACHE once, on import. Use the same
    # Hub as the offline checks and the Windows symlink probe, not ~/.cache.
    if force_specialized or "PYANNOTE_CACHE" not in os.environ:
        os.environ["PYANNOTE_CACHE"] = os.environ.get("HF_HUB_CACHE", os.environ["HUGGINGFACE_HUB_CACHE"])
    if "TRANSFORMERS_CACHE" not in os.environ:
        os.environ["TRANSFORMERS_CACHE"] = os.environ.get(
            "PYTORCH_TRANSFORMERS_CACHE",
            os.environ.get(
                "PYTORCH_PRETRAINED_BERT_CACHE",
                os.environ.get("HF_HUB_CACHE", os.environ["HUGGINGFACE_HUB_CACHE"]),
            ),
        )
    if force_specialized or "HF_MODULES_CACHE" not in os.environ:
        os.environ["HF_MODULES_CACHE"] = str(Path(os.environ["HF_HOME"]) / "modules")


def data_dir_from_argv(argv: list[str] | tuple[str, ...] | None = None) -> str | None:
    args = list(sys.argv if argv is None else argv)
    for index, arg in enumerate(args[1:], start=1):
        if arg.startswith("--data-dir="):
            value = arg.split("=", 1)[1]
            if not value:
                raise ValueError("Для --data-dir требуется путь / --data-dir requires a path")
            return value
        if arg == "--data-dir":
            if index + 1 >= len(args):
                raise ValueError("Для --data-dir требуется путь / --data-dir requires a path")
            value = args[index + 1]
            if not value or value.startswith("-"):
                raise ValueError("Для --data-dir требуется путь / --data-dir requires a path")
            return value
    return None


def _locator(path: str | os.PathLike[str] | None) -> Path:
    return Path(path) if path is not None else selection_path()


def has_data_dir_selection(*, locator_path: str | os.PathLike[str] | None = None) -> bool:
    return _locator(locator_path).is_file()


@dataclass(frozen=True)
class _Selection:
    path: str | None
    force_specialized: bool
    models_dir: str | None


def _read_selection(*, locator_path: str | os.PathLike[str] | None) -> _Selection | None:
    target = _locator(locator_path)
    try:
        payload = json.loads(target.read_text(encoding="utf-8"))
    except (OSError, ValueError, TypeError):
        return None
    if not isinstance(payload, dict):
        return None
    value = payload.get("data_dir")
    models = payload.get("models_dir")
    return _Selection(value if isinstance(value, str) and value.strip() else None,
                      payload.get("force_specialized") is True,
                      models if isinstance(models, str) and models.strip() else None)


def load_data_dir_selection(*, locator_path: str | os.PathLike[str] | None = None) -> str | None:
    saved = _read_selection(locator_path=locator_path)
    return saved.path if saved else None


def load_models_dir_selection(*, locator_path: str | os.PathLike[str] | None = None) -> str | None:
    saved = _read_selection(locator_path=locator_path)
    return saved.models_dir if saved else None


def _save_locator(value: str | None, target: Path, *, force_specialized: bool = False,
                  models_dir: str | None = None) -> Path:
    from .utils.atomic_json import write_text_atomic

    payload = {"schema": 1, "data_dir": value, "force_specialized": force_specialized}
    if models_dir is not None:
        payload["models_dir"] = models_dir
    write_text_atomic(target, json.dumps(payload, ensure_ascii=False, indent=2) + "\n")
    os.environ.pop(DATA_DIR_RECOVERY_ENV, None)
    return target


def save_models_dir_selection(
    path: str | os.PathLike[str], *, locator_path: str | os.PathLike[str] | None = None,
) -> Path:
    """Выбрать непосредственно хранилище весов, не меняя runtime и старые файлы."""
    saved = _read_selection(locator_path=locator_path) or _Selection(None, False, None)
    layout = layout_for(saved.path or default_config_dir(), models_dir=path)
    _ensure_models(layout)
    return _save_locator(saved.path, _locator(locator_path), force_specialized=saved.force_specialized,
                         models_dir=str(layout.models_dir))


def save_data_dir_selection(
    path: str | os.PathLike[str],
    *,
    locator_path: str | os.PathLike[str] | None = None,
    force_specialized: bool = False,
) -> Path:
    layout = layout_for(path)
    ensure_data_layout(layout)
    return _save_locator(str(layout.root), _locator(locator_path), force_specialized=force_specialized)


def save_default_data_dir_selection(
    *,
    locator_path: str | os.PathLike[str] | None = None,
) -> Path:
    """Запомнить осознанный выбор legacy/default, чтобы не спрашивать снова."""
    return _save_locator(None, _locator(locator_path))


def bootstrap_data_dir(
    argv: list[str] | tuple[str, ...] | None = None,
    *,
    locator_path: str | os.PathLike[str] | None = None,
) -> DataLayout | None:
    """Применить каталог с приоритетом CLI > env > сохранённый GUI-выбор."""
    command_line = data_dir_from_argv(argv)
    selected = command_line or os.environ.get(DATA_DIR_ENV)
    if selected:
        return apply_data_dir(selected, force_specialized=command_line is not None)

    saved = _read_selection(locator_path=locator_path)
    if not saved or not (saved.path or saved.models_dir):
        return None
    try:
        if saved.path:
            return apply_data_dir(saved.path, force_specialized=saved.force_specialized, models_dir=saved.models_dir)
        layout = layout_for(default_config_dir(), models_dir=saved.models_dir)
        _ensure_models(layout)
        os.environ[MODELS_DIR_ENV] = str(layout.models_dir)
        _apply_models(layout, True)
        return None
    except (OSError, ValueError):
        # Съёмный диск может быть отключён. Запускаемся на legacy-default,
        # чтобы пользователь мог выбрать доступный каталог через GUI.
        os.environ[DATA_DIR_RECOVERY_ENV] = "1"
        return None
