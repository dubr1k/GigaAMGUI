"""Собирает подписанный список из проверенных файлов перед публикацией релиза."""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import re
import sys
import time
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding

if __name__ == "__main__":
    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from src.services.updates.catalog import CATALOG, verify, version_key


def artifacts(tag: str, android: str) -> dict[str, tuple[str, ...]]:
    # В обычном desktop офлайн-модели лежат рядом с программой. Их при замене
    # бинарника не трогаем. У Liquid с офлайн-весами отдельная подписанная .app.
    files = {
        f"GigaAMLiquid-macos-arm64-{tag}.zip": ("liquid", "macos", "arm64", "online"),
        f"GigaAMLiquid-macos-arm64-offline-{tag}.zip": ("liquid", "macos", "arm64", "offline"),
        f"GigaAMTranscriber-macos-app-{tag}.zip": ("desktop", "macos", "arm64", "online"),
        f"GigaAMTranscriber-macos-x86_64-app-offline-{tag}.zip": ("desktop", "macos", "x64", "offline"),
        "GigaAMTranscriber-macos-arm64": ("portable", "macos", "arm64", "online"),
        "GigaAMTranscriber-windows-x64.exe": ("desktop", "windows", "x64", "online"),
        "GigaAMTranscriber-linux-x64": ("desktop", "linux", "x64", "online"),
        "GigaAMGUI-Rust-Liquid-linux-x64.AppImage": ("rust-liquid", "linux", "x64", "online"),
        "GigaAMGUI-Rust-Liquid-windows-x64-setup.exe": ("rust-liquid", "windows", "x64", "online"),
        f"GigaAMGUI-source-{tag}.tar.gz": ("source", "any", "any", "online"),
    }
    for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64", "universal"):
        files[f"GigaAM-{android}-{abi}.apk"] = ("android", "android", abi, "online")
    return files


def fingerprint(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def build_catalog(directory: Path, tag: str, notes: str, commit: str, android: str, code: int,
                  *, now: int | None = None, required=False) -> dict:
    version = tag.removeprefix("v")
    major, minor, patch, rebuild = version_key(version)
    if required and android != version:
        raise ValueError(f"Android {android} does not match release tag {tag}")
    issued = int(time.time()) if now is None else now
    entries = []
    for name, (product, system, arch, variant) in artifacts(tag, android).items():
        path = directory / name
        if not path.is_file() and not required:
            continue
        if not path.is_file() or path.is_symlink() or not path.stat().st_size:
            raise ValueError(f"Missing or invalid package: {name}")
        entries.append({
            "product": product, "system": system, "arch": arch, "variant": variant,
            "version": android if product == "android" else version,
            "build": code if product == "android" else ((major * 1000 + minor) * 1000 + patch) * 10 + rebuild,
            "file": name, "size": path.stat().st_size, "sha256": fingerprint(path),
        })
    return {
        "schema": 1, "tag": tag, "commit": commit, "issued": issued,
        "expires": issued + 365 * 86400, "notes": notes[:24000], "assets": entries,
    }


def sign(doc: dict, key) -> bytes:
    payload = json.dumps(doc, separators=(",", ":"), ensure_ascii=False).encode()
    signature = key.sign(payload, padding.PKCS1v15(), hashes.SHA256())
    return json.dumps({
        "payload": base64.b64encode(payload).decode("ascii"),
        "signature": base64.b64encode(signature).decode("ascii"),
    }).encode()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--assets", type=Path, required=True)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--notes", type=Path, required=True)
    parser.add_argument("--gradle-file", type=Path, default=Path("android/app/build.gradle.kts"))
    args = parser.parse_args()
    secret = os.environ.pop("GIGAAM_UPDATE_KEY_B64", "")
    if not secret:
        parser.error("Set the GIGAAM_UPDATE_KEY_B64 release signing secret")
    key = serialization.load_pem_private_key(base64.b64decode(secret, validate=True), password=None)
    gradle = args.gradle_file.read_text(encoding="utf-8")
    android = re.search(r'versionName\s*=\s*"([^"]+)"', gradle)[1]
    code = int(re.search(r"versionCode\s*=\s*(\d+)", gradle)[1])
    doc = build_catalog(args.assets, args.tag, args.notes.read_text(encoding="utf-8"), args.commit,
                        android, code, required=True)
    raw = sign(doc, key)
    verified = verify(raw)
    (args.assets / CATALOG).write_bytes(raw)
    print(f"{verified.tag}: signed and verified {len(verified.assets)} packages")


if __name__ == "__main__":
    main()
