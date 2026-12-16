"""Поставить проверенную локальную сборку Liquid на macOS без копии в Корзине."""
from __future__ import annotations

import argparse
import ctypes
import os
import plistlib
import subprocess
import tempfile
from pathlib import Path


def _check_app(app: Path) -> None:
    if app.is_symlink() or app.suffix != ".app" or not app.is_dir():
        raise ValueError(f"Недопустимый путь к приложению: {app}")
    with (app / "Contents/Info.plist").open("rb") as stream:
        info = plistlib.load(stream)
    if (info.get("CFBundleIdentifier") != "ru.dubr1k.gigaam-liquid"
            or info.get("CFBundleExecutable") != "GigaAMLiquid"):
        raise ValueError(f"Приложение не является GigaAM Liquid: {app}")


def _exchange(left: Path, right: Path) -> None:
    # Darwin <sys/stdio.h>: атомарный обмен двух каталогов на одном томе.
    rename = ctypes.CDLL(None, use_errno=True).renamex_np
    rename.argtypes = (ctypes.c_char_p, ctypes.c_char_p, ctypes.c_uint)
    rename.restype = ctypes.c_int
    if rename(os.fsencode(left), os.fsencode(right), 0x00000002):  # RENAME_SWAP
        error = ctypes.get_errno()
        raise OSError(error, os.strerror(error))


def install(source: Path, target: Path) -> None:
    _check_app(source)
    if (target.is_symlink() or target.suffix != ".app" or target.resolve().is_relative_to(source.resolve())
            or source.resolve().is_relative_to(target.resolve())):
        raise ValueError(f"Недопустимое место установки: {target}")
    if target.exists():
        _check_app(target)
    with tempfile.TemporaryDirectory(prefix=".gigaam-install-", dir=target.parent) as folder:
        incoming = Path(folder) / "GigaAMLiquid.app"
        subprocess.run(["/usr/bin/ditto", source, incoming], check=True)
        _check_app(incoming)
        subprocess.run(["/usr/bin/codesign", "--verify", "--deep", "--strict", incoming], check=True)
        if not target.exists():
            incoming.rename(target)
            return
        _check_app(target)
        executable = target.resolve() / "Contents/MacOS/GigaAMLiquid"
        running = subprocess.check_output(["/bin/ps", "-axww", "-o", "comm="], text=True, errors="replace")
        if str(executable) in running.splitlines():
            raise ValueError(f"Перед установкой завершите работу {target}")
        embedded = target / "Contents/Resources/models"
        sidecar = target.parent / "GigaAMLiquid.models"
        migrate = embedded.exists() and not (incoming / "Contents/Resources/models").exists()
        if migrate:
            if embedded.is_symlink() or not embedded.is_dir() or sidecar.exists() or sidecar.is_symlink():
                raise ValueError(f"Конфликт хранилищ моделей: {embedded}, {sidecar}")
            embedded.rename(sidecar)
        try:
            _exchange(incoming, target)
        except OSError:
            if migrate:
                sidecar.rename(embedded)
            raise
        # Теперь в приватном временном каталоге осталась только прежняя программа.


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("target", type=Path)
    args = parser.parse_args()
    try:
        install(args.source, args.target)
    except (ValueError, OSError, subprocess.SubprocessError) as exc:
        parser.exit(1, f"Не удалось установить Liquid. {exc}\n")
