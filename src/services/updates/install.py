"""Подготовка проверенного пакета рядом с программой. Статические помощники — в handoff."""
from __future__ import annotations

import os
import platform
import plistlib
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile
from dataclasses import dataclass
from pathlib import Path, PurePosixPath

from src import __version__

from . import handoff
from .catalog import Asset, Target, UpdateError, version_key
from .github import matches

BUNDLES = {
    "liquid": ("GigaAMLiquid", "ru.dubr1k.gigaam-liquid"),
    "desktop": ("GigaAMTranscriber", "com.dubr1k.gigaamtranscriber"),
}
INVALID = "Неподходящий пакет обновления / Incompatible update package"


@dataclass(frozen=True)
class Installation:
    target: Target
    version: str
    path: Path | None
    offline: bool = False


def installed(product: str, *, executable: Path | None, system="", machine="") -> Installation:
    os_name = {"Darwin": "macos", "Windows": "windows", "Linux": "linux"}.get(system or platform.system())
    arch = (machine or platform.machine()).lower()
    arch = {"aarch64": "arm64", "amd64": "x64", "x86_64": "x64"}.get(arch, arch)
    if not os_name or product not in BUNDLES:
        raise UpdateError(INVALID)
    path = executable.resolve() if executable else None
    variant = "online"
    offline = False
    if path:
        if product == "liquid":
            tail = "Contents/Resources/GigaAMWorker.app/Contents/MacOS/GigaAMWorker"
            if os_name != "macos" or not path.as_posix().endswith("/" + tail):
                raise UpdateError(INVALID)
            path = path.parents[5]
            offline = ((path / "Contents/Resources/models/hf").is_dir()
                       or (path.parent / "GigaAMLiquid.models/hf").is_dir())
        else:
            if os_name == "macos":
                if path.parent.name == "MacOS" and path.parents[2].suffix == ".app":
                    path = path.parents[2]
                    if arch == "x64":
                        variant = "offline"
                else:
                    product = "portable"
            offline = (path.parent / "models/hf").is_dir() or variant == "offline"
    return Installation(Target(product, os_name, arch, variant), __version__, path, offline)


def discover(product: str) -> Installation:
    return installed(product, executable=Path(sys.executable) if getattr(sys, "frozen", False) else None)


def inspect_archive(archive: Path, bundle_name: str) -> Path:
    candidates = []
    total = 0
    with zipfile.ZipFile(archive) as zipped:
        for entry in zipped.infolist():
            name = entry.filename.rstrip("/")
            parts = name.split("/")
            if any(part in {"", ".", ".."} for part in parts) or "\\" in name:
                raise UpdateError(INVALID)
            total += entry.file_size
            if total > 12 * 1024**3:
                raise UpdateError(INVALID)
            if stat.S_ISLNK(entry.external_attr >> 16):
                if entry.file_size > 4096:
                    raise UpdateError(INVALID)
                link = os.fsdecode(zipped.read(entry))
                # В PyInstaller штатно есть относительные ссылки Frameworks ↔ Resources.
                dest = PurePosixPath(name).parent / link
                if dest.is_absolute() or os.path.normpath(str(dest)).split("/")[0] == "..":
                    raise UpdateError(INVALID)
            if len(parts) in (3, 4) and parts[-3:] == [bundle_name, "Contents", "Info.plist"]:
                candidates.append(Path(*parts[:-2]))
    if len(candidates) != 1:
        raise UpdateError(INVALID)
    return candidates[0]


def _bundle_version(bundle: Path, identifier: str) -> str:
    with (bundle / "Contents/Info.plist").open("rb") as stream:
        info = plistlib.load(stream)
    if info.get("CFBundleIdentifier") != identifier:
        raise UpdateError(INVALID)
    return info.get("GigaAMReleaseVersion", "")


def mac_binary_matches(binary: Path, arch: str) -> bool:
    # CI выпускает отдельные 64-битные Mach-O для Intel и ARM. Заголовок
    # MH_MAGIC_64 и cpu_type_t читаем без зависимости от Xcode/lipo.
    cpu = {"arm64": 0x0100000C, "x64": 0x01000007}.get(arch)
    with binary.open("rb") as stream:
        return cpu is not None and stream.read(8) == bytes.fromhex("cffaedfe") + cpu.to_bytes(4, "little")


def _mac_package(app: Installation, package: Path, stage: Path, release: Asset) -> tuple[str, str]:
    assert app.path is not None
    name, identifier = BUNDLES[app.target.product]
    if _bundle_version(app.path, identifier) != app.version:
        raise UpdateError(INVALID)
    rel = inspect_archive(package, f"{name}.app")
    extracted = stage / "unpacked"
    subprocess.run(["/usr/bin/ditto", "-x", "-k", package, extracted], check=True, timeout=600)
    bundle = extracted / rel
    if bundle.is_symlink() or not bundle.resolve().is_relative_to(stage) or (
        _bundle_version(bundle, identifier) != release.version
    ):
        raise UpdateError(INVALID)
    binary = f"/Contents/MacOS/{name}"
    command = bundle / binary.lstrip("/")
    if not command.is_file() or not os.access(command, os.X_OK):
        raise UpdateError(INVALID)
    subprocess.run(["/usr/bin/codesign", "--verify", "--deep", "--strict", bundle], check=True, timeout=120)
    if not mac_binary_matches(command, app.target.arch):
        raise UpdateError(INVALID)
    sidecar = ""
    if app.target.product == "liquid":
        worker = bundle / "Contents/Resources/GigaAMWorker.app"
        if _bundle_version(worker, "com.dubr1k.gigaamworker") != release.version:
            raise UpdateError(INVALID)
        result = subprocess.run([worker / "Contents/MacOS/GigaAMWorker", "--native-worker"],
                                input=b'{"type":"ping"}\n', capture_output=True, timeout=60, check=True,
                                env={**os.environ, "PYINSTALLER_RESET_ENVIRONMENT": "1"})
        if b'"pong"' not in result.stdout:
            raise UpdateError(INVALID)
        # Не заменяем полный офлайн-комплект урезанным. При первой замене
        # выносим его из предыдущей .app, при откате возвращаем вместе с ней.
        old = app.path / "Contents/Resources/models"
        if old.exists():
            destination = app.path.parent / "GigaAMLiquid.models"
            if destination.exists() or destination.is_symlink() or old.is_symlink() or not old.is_dir():
                raise UpdateError("Проверьте папку GigaAMLiquid.models / Model folder conflict")
            sidecar = str(destination)
    bundle.rename(stage / "new")
    return binary, sidecar


def launch(app: Installation, release: Asset, package: Path, owner: int) -> subprocess.Popen:
    """Вызывать только после проверки подписи каталога и завершения заданий UI."""
    if (app.path is None or app.path.is_symlink() or owner <= 1 or app.target != release.target
            or version_key(release.version) <= version_key(app.version) or not matches(package, release)):
        raise UpdateError(INVALID)
    stage = None
    try:
        stage = Path(tempfile.mkdtemp(prefix=".gigaam-update-", dir=app.path.parent))
        binary = sidecar = ""
        if app.target.system == "macos" and app.target.product in BUNDLES:
            binary, sidecar = _mac_package(app, package, stage, release)
        else:
            candidate = stage / "new"
            shutil.copyfile(package, candidate)
            candidate.chmod(0o755)
            if not matches(candidate, release):
                raise UpdateError(INVALID)
        return handoff.start(app.path, stage, owner, binary, sidecar)
    except Exception as exc:
        if stage:
            shutil.rmtree(stage, ignore_errors=True)
        if isinstance(exc, UpdateError):
            raise
        raise UpdateError("Не удалось подготовить замену. Проверьте права и место на диске. / "
                          "Cannot prepare update. Check permissions and disk space.") from exc
