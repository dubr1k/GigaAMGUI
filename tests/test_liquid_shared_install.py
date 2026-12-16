"""Локальная установка в тестовую папку с настоящими подписями macOS."""
import plistlib
import shutil
import subprocess
import sys
from pathlib import Path

import pytest

pytestmark = pytest.mark.skipif(sys.platform != "darwin", reason="macOS bundles")


def _make_bundle(path: Path, version: str, *, identifier="ru.dubr1k.gigaam-liquid", offline=False) -> Path:
    executable = path / "Contents/MacOS/GigaAMLiquid"
    executable.parent.mkdir(parents=True)
    shutil.copy("/usr/bin/true", executable)
    (path / "Contents/Info.plist").write_bytes(plistlib.dumps({
        "CFBundleIdentifier": identifier, "CFBundleExecutable": executable.name,
        "CFBundlePackageType": "APPL", "GigaAMReleaseVersion": version,
    }))
    if offline:
        weights = path / "Contents/Resources/models/hf"
        weights.mkdir(parents=True)
        (weights / "sample").write_bytes(b"weights")
    subprocess.run(["/usr/bin/codesign", "--force", "--sign", "-", path], check=True)
    return path


def test_replaced_bundle_preserves_offline_weights_without_a_backup(tmp_path):
    from scripts.install_liquid_bundle import install

    source = _make_bundle(tmp_path / "source/GigaAMLiquid.app", "3.3.1")
    destination = tmp_path / "Программы теста"
    target = _make_bundle(destination / "GigaAMLiquid.app", "3.3.0", offline=True)
    inode = (target / "Contents/Resources/models/hf/sample").stat().st_ino
    install(source, target)
    assert plistlib.loads((target / "Contents/Info.plist").read_bytes())["GigaAMReleaseVersion"] == "3.3.1"
    assert (destination / "GigaAMLiquid.models/hf/sample").stat().st_ino == inode
    assert {p.name for p in destination.iterdir()} == {"GigaAMLiquid.app", "GigaAMLiquid.models"}
    subprocess.run(["/usr/bin/codesign", "--verify", "--deep", "--strict", target], check=True)


@pytest.mark.parametrize("problem", ["other-app", "conflict", "tampered", "link"])
def test_failed_install_keeps_original_app(tmp_path, problem):
    from scripts.install_liquid_bundle import install

    source = _make_bundle(tmp_path / "source/GigaAMLiquid.app", "3.3.1")
    destination = tmp_path / "apps"
    original = _make_bundle(destination / "GigaAMLiquid.app", "3.3.0", offline=True,
                            identifier="other.app" if problem == "other-app" else "ru.dubr1k.gigaam-liquid")
    target = original
    if problem == "conflict":
        (destination / "GigaAMLiquid.models").mkdir()
    if problem == "tampered":
        (source / "Contents/MacOS/GigaAMLiquid").write_bytes(b"invalid")
    if problem == "link":
        target = tmp_path / "link.app"
        target.symlink_to(original)
    with pytest.raises((ValueError, OSError, subprocess.CalledProcessError)):
        install(source, target)
    assert (original / "Contents/Resources/models/hf/sample").read_bytes() == b"weights"
    assert not list(destination.glob(".gigaam-install-*"))


def test_exchange_error_restores_the_model_folder(tmp_path, monkeypatch):
    from scripts import install_liquid_bundle

    def fail_exchange(*_):
        raise OSError("swap unsupported")

    source = _make_bundle(tmp_path / "source/GigaAMLiquid.app", "3.3.1")
    target = _make_bundle(tmp_path / "installed/GigaAMLiquid.app", "3.3.0", offline=True)
    monkeypatch.setattr(install_liquid_bundle, "_exchange", fail_exchange)
    with pytest.raises(OSError, match="swap unsupported"):
        install_liquid_bundle.install(source, target)
    assert (target / "Contents/Resources/models/hf/sample").read_bytes() == b"weights"
    assert not (target.parent / "GigaAMLiquid.models").exists()
    subprocess.run(["/usr/bin/codesign", "--verify", "--deep", "--strict", target], check=True)
