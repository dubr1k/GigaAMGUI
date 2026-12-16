"""Общий каталог для GUI и терминала. Список локальный, загрузка только по явной команде."""
from __future__ import annotations

import hashlib
import os
import platform
import sys
import tempfile
from pathlib import Path

from src import config, data_paths
from src.core.asr.models import ONNX_ASR_REPOS
from src.core.asr.zapformer_onnx import EXPORTS
from src.core.diarization.sortformer_onnx import SORTFORMER_ONNX_SHA256
from src.services.model_catalogue import Model, catalogue
from src.services.updates.catalog import Cancelled
from src.utils import model_cache, tinyasr_assets
from src.utils.runtime_manager import bundled_hf_cache_dir


def _snapshot(model: Model, hub: Path) -> Path | None:
    if model.revision:
        return hub / model_cache.hf_repo_cache_name(model.repo) / "snapshots" / model.revision
    return model_cache._resolve_snapshot_from_hub(model.repo, hub)


def _size(path: Path) -> int:
    try:
        return path.stat().st_size if path.is_file() else 0
    except OSError:
        return 0


def _check_cancel(cancelled) -> None:
    if cancelled():
        raise Cancelled()


def _verify(path: Path, expected: str, cancelled, algorithm="sha256") -> None:
    digest = hashlib.new(algorithm)
    with path.open("rb") as stream:
        while block := stream.read(1024 * 1024):
            _check_cancel(cancelled)
            digest.update(block)
    if digest.hexdigest() != expected:
        raise ValueError(f"{path.name}: {'SHA-256' if algorithm == 'sha256' else algorithm} mismatch")


class ModelLibrary:
    def __init__(self, directory: Path | None = None, *, bundled: Path | None = None, apple: bool | None = None):
        if apple is None:
            apple = sys.platform == "darwin" and platform.machine() == "arm64"
        self.entries = {model.id: model for model in catalogue(apple)}
        self.bundled = bundled if bundled is not None else bundled_hf_cache_dir()
        self.directory = directory
        if directory is not None:
            self.hub = directory / "huggingface" / "hub"
            self.onnx = directory / "onnx"
            self.gigaam = directory / "gigaam"
            self.tiny = directory / "tinyasr" / tinyasr_assets.REVISION
        else:
            if root := os.environ.get(data_paths.MODELS_DIR_ENV):
                self.directory = Path(root)
            elif root := os.environ.get(data_paths.DATA_DIR_ENV):
                self.directory = Path(root) / "models"
            self.hub = model_cache.hf_hub_cache_dir()
            self.onnx = Path(root) if (root := os.environ.get("ONNX_MODEL_DIR")) else None
            self.gigaam = Path(os.environ.get("GIGAAM_PYTORCH_MODEL_DIR") or Path.home() / ".cache/gigaam")
            self.tiny = tinyasr_assets.model_dir()

    def _locations(self, model: Model):
        """Готовые файлы в комплекте и кэше предпочтительнее повторной загрузки."""
        if model.id == "tinyasr":
            if self.bundled:
                yield self.bundled / "tinyasr" / tinyasr_assets.REVISION, True
            yield self.tiny, False
            return
        if not model.repo:
            if hasattr(sys, "_MEIPASS"):
                yield Path(sys._MEIPASS) / "models" / "gigaam", True
            yield self.gigaam, False
            return
        if self.onnx and model.managed:
            if model.repo in ONNX_ASR_REPOS.values() or model.id == "onnx:sortformer":
                if any((self.onnx / f).is_file() for f in model.files if f.endswith(".onnx")):
                    yield self.onnx, False
            yield model_cache.onnx_model_subdir(self.onnx, model.repo), False
        if self.bundled:
            if folder := _snapshot(model, self.bundled / "hub"):
                yield folder, True
        if folder := _snapshot(model, self.hub):
            yield folder, False

    def _row(self, model: Model) -> dict:
        row = dict(id=model.id, title=model.title, mb=model.mb, gated=model.gated,
                   state="missing", path="", size=0)
        for folder, bundled in self._locations(model):
            sizes = [_size(folder / file) for file in model.files]
            if not any(sizes):
                continue
            good = all(sizes)
            if model.id == "tinyasr":
                good = all(tinyasr_assets._valid(folder / name, size, digest)
                           for name, _, _, size, digest in (*tinyasr_assets.ASSETS, tinyasr_assets.LID_ASSET))
            if good:
                return {**row, "state": "bundled" if bundled else "local", "path": str(folder), "size": sum(sizes)}
            if not bundled:
                row.update(state="partial", path=str(folder), size=sum(sizes))
        if model.repo in EXPORTS and self.onnx is None:
            paths = [self.hub / model_cache.hf_repo_cache_name(asset.repo) / "snapshots"
                     / asset.revision / asset.filename for asset in EXPORTS[model.repo]]
            sizes = list(map(_size, paths))
            if any(sizes):
                row.update(state="local" if all(sizes) else "partial", path=str(paths[0].parent), size=sum(sizes))
        return row

    def status(self) -> dict:
        return {"models": [self._row(model) for model in self.entries.values()],
                "directory": str(self.directory or ""), "offline": model_cache.hf_hub_offline(),
                "recovery": bool(os.environ.get(data_paths.DATA_DIR_RECOVERY_ENV))}

    def download(self, key: str, emit=lambda event: None, cancelled=lambda: False, token=None) -> dict:
        from filelock import FileLock, Timeout

        if key not in self.entries:
            raise ValueError("Неизвестная модель / Unknown model")
        model = self.entries[key]
        _check_cancel(cancelled)
        if self._row(model)["state"] in {"bundled", "local"}:
            return self.status()
        if model_cache.hf_hub_offline():
            raise ValueError("Запрещена загрузка моделей / Model downloads disabled in offline mode")
        if os.environ.get(data_paths.DATA_DIR_RECOVERY_ENV):
            raise ValueError("Выберите доступную папку моделей / Select an available folder first")

        def progress(index, filename):
            _check_cancel(cancelled)
            emit({"type": "progress", "done": index, "total": len(model.files), "detail": filename})

        locks = (self.directory or config.user_config_dir()) / ".locks"
        locks.mkdir(parents=True, exist_ok=True)
        try:
            with FileLock(str(locks / (model.id.replace(":", "-") + ".lock")), timeout=0):
                if model.id == "tinyasr":
                    progress(0, model.files[0])
                    tinyasr_assets.ensure_assets(directory=self.tiny)
                    progress(len(model.files) - 1, model.files[-1])
                    tinyasr_assets.ensure_language_model(directory=self.tiny)
                elif not model.repo:
                    self._checkpoint(model, progress, cancelled)
                else:
                    self._hub_files(model, progress, cancelled, token)
        except Timeout as exc:
            raise ValueError("Загрузка модели уже запущена / Model download already running") from exc
        except (ValueError, Cancelled):
            raise
        except Exception as exc:
            if model.gated:
                raise ValueError("Проверьте HF Token и доступ к модели / Check your HF token and model access") from exc
            # В сетевой ошибке могут быть временные ключи из подписанного URL.
            raise ValueError(f"Ошибка загрузки / Download failed ({type(exc).__name__})") from exc
        if self._row(model)["state"] not in {"bundled", "local"}:
            raise ValueError("Не все файлы модели получены / Incomplete model")
        progress(len(model.files), "")
        return self.status()

    def _hub_files(self, model: Model, progress, cancelled, token):
        from huggingface_hub import hf_hub_download

        local = None
        exports = {asset.filename: asset for asset in EXPORTS.get(model.repo, ())}
        if model.managed and self.onnx is not None:
            local = model_cache.onnx_model_subdir(self.onnx, model.repo)
            # У продолжаемой загрузки мог быть стандартный кэш Hub вместо папки ONNX.
            if not local.exists() and not exports and self._row(model)["state"] == "partial":
                local = None
        if exports and local is None:
            # В одном экспорте могут быть файлы из нескольких репозиториев.
            # Без ONNX_MODEL_DIR их читает тот же штатный загрузчик, что и при распознавании.
            from src.core.asr.zapformer_onnx import _resolve_asset

            for index, asset in enumerate(exports.values()):
                progress(index, asset.filename)
                _resolve_asset(asset, None, False)
            return
        for index, name in enumerate(model.files):
            progress(index, name)
            asset = exports.get(name)
            sha = asset.sha256 if asset else SORTFORMER_ONNX_SHA256 if model.id == "onnx:sortformer" else ""
            folder = local or _snapshot(model, self.hub)
            candidate = folder / name if folder else None
            if candidate and _size(candidate):
                if not sha:
                    continue
                try:
                    _verify(candidate, sha, cancelled)
                    continue
                except ValueError:
                    pass  # повреждённый файл загружаем повторно
            path = Path(hf_hub_download(
                repo_id=asset.repo if asset else model.repo, filename=name,
                revision=asset.revision if asset else model.revision, cache_dir=str(self.hub), local_dir=local,
                force_download=bool(candidate and candidate.exists()),
                token=(token or config.HF_TOKEN or None) if model.gated else False,
            ))
            if sha:
                try:
                    _verify(path, sha, cancelled)
                except ValueError:
                    if local and path.parent == local:
                        path.unlink(missing_ok=True)
                    raise

    def _checkpoint(self, model: Model, progress, cancelled):
        # Официальный клиент пишет сразу в целевой файл. Изолируем незавершённый
        # checkpoint, проверяем тот же digest, что gigaam.load_model, до публикации.
        import gigaam

        name = model.id.split(":")[1]
        self.gigaam.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=self.gigaam) as staging:
            for index, filename in enumerate(model.files):
                progress(index, filename)
                target = self.gigaam / filename
                if _size(target):
                    continue
                if filename.endswith(".ckpt"):
                    _, path = gigaam._download_model(name, staging)
                    _verify(Path(path), gigaam._MODEL_HASHES[name], cancelled, "md5")
                else:
                    path = gigaam._download_tokenizer(name, staging)
                    _verify(Path(path), "828c12c991019eef952a960661f25a92d6ad279591e2ea466b4aeddf1d20a18a", cancelled)
                os.replace(path, target)


def run_models(request: dict, emit, *, cancelled=lambda: False) -> dict:
    action = request["command"]
    if action == "model_directory":
        value = request.get("directory", "")
        if not isinstance(value, str) or not Path(value).is_absolute():
            raise ValueError("Нужен полный путь к папке / An absolute folder path is required")
        bundled = bundled_hf_cache_dir()
        if bundled and Path(value).resolve().is_relative_to(bundled.resolve()):
            raise ValueError("Папка офлайн-комплекта доступна только для чтения / Read-only bundled models")
        data_paths.save_models_dir_selection(value)
        return ModelLibrary(Path(value)).status()

    # Qt продолжает сеанс с прежним runtime. Новые загрузки сразу направляем
    # в только что выбранное хранилище, пока старые модели остаются в памяти.
    saved = data_paths.load_models_dir_selection()
    pending = Path(saved) if saved and request.get("directory") == saved else None
    library = ModelLibrary(pending)
    if action == "model_list":
        return library.status()
    if action == "model_download":
        if request.get("directory") and request["directory"] != str(saved or library.directory):
            raise ValueError("Папка была изменена, обновите список / Model folder changed, refresh the list")
        return library.download(request["id"], emit, cancelled, token=request.get("token"))
    raise ValueError("Неизвестная команда / Unknown command")
