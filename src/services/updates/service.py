"""Пользовательские настройки отдельны для каждой программы и общего каталога весов."""
from __future__ import annotations

import os
import time
from pathlib import Path

from src.data_paths import default_config_dir
from src.utils.atomic_json import load_json, save_json_atomic, write_text_atomic

from . import github, install
from .catalog import UpdateError, version_key

MODES = ("manual", "notify", "download", "install")


class UpdateService:
    def __init__(self, app: install.Installation, directory: Path | None = None):
        self.app = app
        config = directory or Path(os.environ.get("GIGAAM_CONFIG_DIR") or default_config_dir())
        self.cache = config / "updates" / app.target.product
        self.manifest = self.cache / "catalog.json"
        self.settings = self.cache / "settings.json"
        self.default = "manual" if app.offline or app.path is None else "notify"

    def _prefs(self) -> dict:
        data = load_json(str(self.settings), {})
        if not isinstance(data, dict):
            data = {}
        if data.get("mode") not in MODES:
            data["mode"] = self.default
        if type(data.get("attempt")) is not int:
            data["attempt"] = 0
        return data

    def _update(self, **fields) -> None:
        save_json_atomic(str(self.settings), {**self._prefs(), **fields})

    def due(self, now: float) -> bool:
        prefs = self._prefs()
        elapsed = now - prefs["attempt"]
        return prefs["mode"] != "manual" and (not prefs["attempt"] or elapsed < 0 or elapsed >= 86400)

    def set_mode(self, mode: str) -> dict:
        if mode not in MODES or (not self.app.path and mode in ("install", "download")):
            raise UpdateError("Недоступный режим / Unsupported update mode")
        self._update(mode=mode)
        return self.status()

    def _offer(self) -> github.Offer:
        return github.from_signed(self.manifest.read_bytes(), self.app.target, self.app.version)

    def status(self) -> dict:
        prefs = self._prefs()
        result = {
            "current": self.app.version, "offline": self.app.offline, "can_install": self.app.path is not None,
            "mode": prefs["mode"], "checked_at": prefs.get("checked_at", 0), "latest": prefs.get("latest", ""),
            "available": False, "ready": False, "skipped": False, "version": "", "size": 0, "notes": "",
            "install_incomplete": False,
        }
        try:
            offer = self._offer()
            if offer.asset:
                item = offer.asset
                incomplete = prefs.get("pending_install") == item.version
                result.update(available=True, version=item.version, size=item.size, notes=offer.notes,
                              skipped=incomplete or prefs.get("skipped") == item.version,
                              install_incomplete=incomplete,
                              ready=github.matches(github.cached_path(item, self.cache), item))
            else:
                # После первого успешного запуска оставляем только настройки.
                self._forget()
                if prefs.get("pending_install"):
                    self._update(pending_install="")
        except (OSError, UpdateError):
            pass
        return result

    def _forget(self) -> None:
        # Путь строится только по повторно проверенной подписи, не из настроек.
        from .catalog import verify

        try:
            signed = verify(self.manifest.read_bytes())
            for item in signed.assets:
                if item.target == self.app.target:
                    file = github.cached_path(item, self.cache)
                    file.unlink(missing_ok=True)
                    (file.parent / "package.part").unlink(missing_ok=True)
        except (OSError, UpdateError):
            pass
        self.manifest.unlink(missing_ok=True)

    def check(self, background=False, **transfer) -> dict:
        now = int(time.time())
        if background and not self.due(now):
            return self.status()
        self._update(attempt=now)
        found = github.check(self.app.target, self.app.version)
        prior = self._prefs().get("latest")
        if isinstance(prior, str) and prior and version_key(found.latest) < version_key(prior):
            raise UpdateError("Каталог старее предыдущего / Stale release catalog")
        if self.manifest.is_file() and self.manifest.read_bytes() != found.signed:
            self._forget()
        if found.asset:
            write_text_atomic(self.manifest, found.signed.decode("utf-8"))
        self._update(checked_at=now, latest=found.latest)
        result = self.status()
        if (background and result["available"] and not result["skipped"] and self.app.path
                and result["mode"] in ("download", "install") and not result["ready"]):
            return self.download(result["version"], **transfer)
        return result

    def _selected(self, version: str):
        try:
            item = self._offer().asset
        except OSError as exc:
            raise UpdateError("Повторите проверку / Check for updates again") from exc
        if not item or item.version != version:
            raise UpdateError("Выпуск изменился, повторите проверку / Release changed, check again")
        return item

    def skip(self, version: str) -> dict:
        self._update(skipped=self._selected(version).version)
        return self.status()

    def download(self, version: str, **transfer) -> dict:
        if not self.app.path:
            raise UpdateError("Сборка из исходников / Source installation")
        item = self._selected(version)
        github.download(item, self.cache, **transfer)
        self._update(skipped="", pending_install="")
        return self.status()

    def install(self, version: str, owner: int):
        item = self._selected(version)
        # Если при следующем открытии та же версия всё ещё новее установленной,
        # замена не завершилась. Не повторяем её на каждом выходе из приложения.
        prior = self._prefs().get("pending_install", "")
        self._update(pending_install=item.version)
        try:
            return install.launch(self.app, item, github.cached_path(item, self.cache), owner)
        except Exception:
            self._update(pending_install=prior)
            raise


def run_update(product: str, request: dict, emit, *, owner: int, cancelled=lambda: False) -> dict:
    service = UpdateService(install.discover(product))
    action = request["command"]
    version = request.get("version", "")

    def progress(done: int, total: int):
        emit({"type": "progress", "done": done, "total": total})

    if action == "update_status":
        return service.status()
    if action == "update_check":
        return service.check(background=request.get("automatic") is True, progress=progress, cancelled=cancelled)
    if action == "update_mode":
        return service.set_mode(request["mode"])
    if action == "update_skip":
        return service.skip(version)
    if action == "update_download":
        return service.download(version, progress=progress, cancelled=cancelled)
    if action == "update_install":
        service.install(version, owner)
        return {"installing": True}
    raise UpdateError("Неизвестная команда / Unknown command")
