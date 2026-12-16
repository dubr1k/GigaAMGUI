"""Только публичные GitHub Releases. Учётные данные пользователя не отправляются."""
from __future__ import annotations

import hashlib
import http.client
import json
import os
import shutil
import ssl
import time
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, HTTPSHandler, Request, build_opener

from .catalog import CATALOG, MAX_CATALOG, RELEASES, Asset, Cancelled, Target, UpdateError, verify, version_key

LATEST = "https://api.github.com/repos/dubr1k/GigaAMGUI/releases/latest"
HOSTS = {"github.com", "api.github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com",
         "github-releases.githubusercontent.com"}
TIMEOUT = 15
CHUNK = 256 * 1024


def validate_url(url: str) -> None:
    parts = urlsplit(url)
    if parts.scheme != "https" or parts.netloc not in HOSTS:
        raise UpdateError("Недопустимый адрес загрузки / Only GitHub Releases downloads are allowed")


class _GitHubOnly(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        validate_url(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def fetch_github(url: str, offset: int = 0):
    import certifi

    validate_url(url)
    headers = {"User-Agent": "GigaAM-Updates/1", "Accept-Encoding": "identity"}
    if offset:
        headers["Range"] = f"bytes={offset}-"
    context = ssl.create_default_context(cafile=certifi.where())
    opener = build_opener(_GitHubOnly(), HTTPSHandler(context=context))
    return opener.open(Request(url, headers=headers), timeout=TIMEOUT)


@dataclass(frozen=True)
class Offer:
    latest: str
    asset: Asset | None = None
    notes: str = ""
    commit: str = ""
    signed: bytes = b""


def from_signed(raw: bytes, target: Target, current: str, requested: str | None = None) -> Offer:
    catalog = verify(raw)
    if requested and "v" + requested != catalog.tag:
        raise UpdateError("Запрошена другая версия / Unexpected release tag")
    asset = catalog.select(target, current)
    return Offer(catalog.tag[1:], asset, catalog.notes, catalog.commit, raw)


def check(target: Target, current: str, requested: str | None = None, *, fetch=fetch_github) -> Offer:
    if requested:
        version_key(requested)
    path = f"download/v{requested}" if requested else "latest/download"
    try:
        try:
            with fetch(f"{RELEASES}/{path}/{CATALOG}") as response:
                return from_signed(response.read(MAX_CATALOG + 1), target, current, requested)
        except HTTPError as exc:
            if exc.code != 404 or requested:
                raise
            exc.close()

        # Старые релизы ещё без каталога. Допустимо только сообщить пользователю,
        # что более новой сборки нет. Список assets из API не источник доверия.
        with fetch(LATEST) as response:
            tag = json.loads(response.read(MAX_CATALOG))["tag_name"]
        if isinstance(tag, str) and tag.startswith("v") and version_key(tag[1:]) <= version_key(current):
            return Offer(tag[1:])
        raise UpdateError("Нет подписанного каталога для новой версии / No signed update catalog")
    except (OSError, ValueError, KeyError, TypeError, http.client.HTTPException) as exc:
        raise UpdateError("Не удалось проверить релиз на GitHub / GitHub release check failed") from exc


def _digest(path: Path, cancelled: Callable[[], bool]):
    digest = hashlib.sha256()
    if path.exists():
        with path.open("rb") as stream:
            for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                if cancelled():
                    raise Cancelled()
                digest.update(chunk)
    return digest


def matches(path: Path, asset: Asset, cancelled=lambda: False) -> bool:
    return (path.is_file() and not path.is_symlink() and path.stat().st_size == asset.size
            and _digest(path, cancelled).hexdigest() == asset.sha256)


def cached_path(asset: Asset, cache: Path) -> Path:
    return cache / asset.sha256 / asset.file


def download(asset: Asset, cache: Path, *, progress=lambda done, total: None, cancelled=lambda: False,
             fetch=fetch_github) -> Path:
    from filelock import FileLock, Timeout

    path = cached_path(asset, cache)
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    try:
        with FileLock(str(path.parent / "download.lock"), timeout=0):
            if matches(path, asset, cancelled):
                progress(asset.size, asset.size)
                return path
            path.unlink(missing_ok=True)
            partial = path.parent / "package.part"
            if partial.is_symlink() or partial.exists() and partial.stat().st_size >= asset.size:
                partial.unlink()
            if cancelled():
                raise Cancelled()
            offset = partial.stat().st_size if partial.exists() else 0
            if shutil.disk_usage(cache).free < asset.size - offset:
                raise UpdateError("Недостаточно места / Not enough disk space")
            with fetch(asset.url, offset) as response:
                if response.status == 200:
                    offset = 0
                elif response.status != 206 or response.headers.get("Content-Range") != (
                    f"bytes {offset}-{asset.size - 1}/{asset.size}"
                ):
                    raise UpdateError("Невозможно продолжить загрузку / Invalid download range")
                progress(offset, asset.size)
                last = 0.0
                with partial.open("ab" if offset else "wb") as stream:
                    while True:
                        if cancelled():
                            raise Cancelled()
                        block = response.read(CHUNK)
                        if not block:
                            break
                        offset += len(block)
                        if offset > asset.size:
                            raise UpdateError("Превышен размер пакета / Package too large")
                        stream.write(block)
                        if time.monotonic() - last >= 0.15:
                            progress(offset, asset.size)
                            last = time.monotonic()
                    stream.flush()
                    os.fsync(stream.fileno())
            if offset != asset.size:
                raise UpdateError("Загрузка прервалась, повторите / Incomplete download, retry")
            if not matches(partial, asset, cancelled):
                partial.unlink()
                raise UpdateError("Неверная сумма SHA-256 / SHA-256 mismatch")
            os.replace(partial, path)
            progress(asset.size, asset.size)
            return path
    except Timeout as exc:
        raise UpdateError("Загрузка уже запущена / Download already running") from exc
    except (OSError, http.client.HTTPException) as exc:
        raise UpdateError("Сбой загрузки с GitHub / GitHub download failed") from exc
