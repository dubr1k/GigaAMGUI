"""Подпись охватывает исходные байты, независимо от сериализатора каждого клиента."""
from __future__ import annotations

import base64
import json
import re
import sys
import time
from dataclasses import dataclass
from pathlib import Path

RELEASES = "https://github.com/dubr1k/GigaAMGUI/releases"
CATALOG = "gigaam-updates.json"
MAX_CATALOG = 512 * 1024


def public_key_path() -> Path:
    if root := getattr(sys, "_MEIPASS", None):
        return Path(root) / "_gigaam_updates" / "release.pem"
    return Path(__file__).with_name("keys") / "release.pem"


PUBLIC_KEY = public_key_path()


class UpdateError(Exception):
    """Ошибка проверки или установки приложения, которую можно показать в UI."""


class Cancelled(UpdateError):
    def __init__(self):
        super().__init__("Загрузка отменена / Download cancelled")


def version_key(version: str) -> tuple[int, ...]:
    # В этом проекте -N означает номер пересборки, а не предварительную версию.
    match = re.fullmatch(r"([0-9]{1,6})\.([0-9]{1,6})\.([0-9]{1,6})(?:-([0-9]))?", version)
    if not match:
        raise UpdateError("Недопустимая версия / Invalid version")
    return tuple(map(int, match.groups("0")))


@dataclass(frozen=True)
class Target:
    product: str
    system: str
    arch: str
    variant: str = "online"


@dataclass(frozen=True)
class Asset:
    target: Target
    tag: str
    version: str
    file: str
    size: int
    sha256: str
    build: int

    @property
    def url(self) -> str:
        # Из сети не принимаем команды запуска, произвольные адреса или пути.
        return f"{RELEASES}/download/{self.tag}/{self.file}"


@dataclass(frozen=True)
class Catalog:
    tag: str
    commit: str
    notes: str
    issued: int
    expires: int
    assets: tuple[Asset, ...]

    def select(self, target: Target, current: str) -> Asset | None:
        for item in self.assets:
            if target == item.target:
                return item if version_key(item.version) > version_key(current) else None
        raise UpdateError("Нет совместимой сборки / No compatible package")


def _number(value: object, limit: int = 2**63 - 1) -> int:
    if type(value) is not int or not 0 < value <= limit:
        raise ValueError
    return value


def _parse(doc: dict, now: int) -> Catalog:
    if doc["schema"] != 1 or not doc["tag"].startswith("v"):
        raise ValueError
    version_key(doc["tag"][1:])
    issued, expires = _number(doc["issued"]), _number(doc["expires"])
    if not issued - 3600 <= now < expires or not 0 < expires - issued <= 366 * 86400:
        raise UpdateError("Проверьте время и срок действия каталога / Check clock and catalog expiry")
    if not re.fullmatch("[0-9a-f]{40}", doc["commit"]) or not isinstance(doc["notes"], str):
        raise ValueError
    items: dict[Target, Asset] = {}
    for entry in doc["assets"]:
        target = Target(*(entry[k] for k in ("product", "system", "arch", "variant")))
        if target in items or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,180}", entry["file"]):
            raise ValueError
        if not re.fullmatch("[0-9a-f]{64}", entry["sha256"]):
            raise ValueError
        version_key(entry["version"])
        if target.product != "android" and doc["tag"] != "v" + entry["version"]:
            raise ValueError
        items[target] = Asset(target, doc["tag"], entry["version"], entry["file"],
                              _number(entry["size"], 2**31), entry["sha256"], _number(entry["build"]))
    if not items:
        raise ValueError
    return Catalog(doc["tag"], doc["commit"], doc["notes"], issued, expires, tuple(items.values()))


def verify(raw: bytes, *, now: int | None = None, public_key: bytes | None = None) -> Catalog:
    from cryptography.exceptions import InvalidSignature
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import padding

    try:
        if len(raw) > MAX_CATALOG:
            raise ValueError
        envelope = json.loads(raw)
        payload = base64.b64decode(envelope["payload"], validate=True)
        signature = base64.b64decode(envelope["signature"], validate=True)
        key = serialization.load_pem_public_key(PUBLIC_KEY.read_bytes() if public_key is None else public_key)
        key.verify(signature, payload, padding.PKCS1v15(), hashes.SHA256())
        return _parse(json.loads(payload), int(time.time()) if now is None else now)
    except (InvalidSignature, ValueError, TypeError, KeyError, AttributeError, RecursionError, OSError) as exc:
        raise UpdateError("Не удалось проверить подписанный каталог / Invalid signed catalog") from exc
