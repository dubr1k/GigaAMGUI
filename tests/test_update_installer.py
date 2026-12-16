"""Настоящие процессы в изолированном каталоге. Установку пользователя не трогаем."""
import hashlib
import os
import shutil
import subprocess
import sys
import zipfile

import pytest

from src.services.updates.catalog import Asset, Target, UpdateError


def asset(path, target):
    return Asset(target, "v3.4.0", "3.4.0", path.name, path.stat().st_size,
                 hashlib.sha256(path.read_bytes()).hexdigest(), 30040000)


@pytest.mark.skipif(os.name == "nt" or not shutil.which("pwsh"), reason="PowerShell с тестовыми POSIX-программами")
@pytest.mark.parametrize("broken", [True, False])
def test_powershell_removes_hidden_stage_after_swap_and_rollback(tmp_path, broken):
    """Запускаем тот же сценарий, что для .exe, с двумя маленькими программами."""
    from src.services.updates.handoff import _WINDOWS

    dest = tmp_path / "Программа владельца's $test"
    original = "#!/bin/sh\nexit 0\n"
    candidate = "#!/bin/sh\nexit 1\n" if broken else '#!/bin/sh\n: > "$GIGAAM_SWAP_DIR/started"\n'
    stage = tmp_path / ".gigaam-update-fixture"
    stage.mkdir()
    dest.write_text(original)
    dest.chmod(0o500)
    (stage / "new").write_text(candidate)
    (stage / "new").chmod(0o700)
    owner = subprocess.Popen([sys.executable, "-c", "pass"])
    owner.wait(timeout=10)
    env = dict(os.environ, GIGAAM_SWAP_DEST=str(dest), GIGAAM_SWAP_DIR=str(stage),
               GIGAAM_SWAP_PID=str(owner.pid), GIGAAM_SWAP_TIMEOUT="30",
               POWERSHELL_TELEMETRY_OPTOUT="1", POWERSHELL_UPDATECHECK="Off")
    result = subprocess.run(["pwsh", "-NoProfile", "-NonInteractive", "-Command", _WINDOWS],
                            cwd=tmp_path, env=env, text=True, capture_output=True, timeout=30)
    assert result.returncode == int(broken), result.stderr
    assert dest.read_text() == (original if broken else candidate)
    assert not stage.exists(), result.stderr


@pytest.mark.skipif(os.name == "nt", reason="POSIX")
@pytest.mark.parametrize("broken", [True, False])
def test_actual_swap_waits_for_exit_and_rolls_back_if_no_start_ack(tmp_path, broken):
    from src.services.updates.install import Installation, launch

    home = tmp_path / "Программы владельца's $test"
    home.mkdir()
    target = home / "GigaAM GUI"
    target.write_text('#!/bin/sh\necho restored > "$(dirname "$0")/did-restore"\n')
    target.chmod(0o755)
    before = target.read_bytes()
    package = tmp_path / "new"
    package.write_text("#!/bin/sh\nexit 2\n" if broken else
                       '#!/bin/sh\n: > "$(dirname "$0")/$GIGAAM_UPDATE_STAGE/started"\n')
    app = Installation(Target("desktop", "linux", "x64"), "3.3.1", target)
    data = home / "models"
    data.mkdir()
    (data / "test").write_text("unchanged")
    owner = subprocess.Popen([sys.executable, "-c", "import sys; sys.stdin.read()"], stdin=subprocess.PIPE)
    try:
        job = launch(app, asset(package, app.target), package, owner.pid)
        assert target.read_bytes() == before
        expected = package.read_bytes()
        owner.communicate(timeout=3)
        assert job.wait(timeout=15) == (1 if broken else 0)
    finally:
        if owner.poll() is None:
            owner.kill()
            owner.wait()
    assert target.read_bytes() == (before if broken else expected)
    assert os.access(target, os.X_OK)
    assert (data / "test").read_text() == "unchanged"
    assert not list(home.glob(".gigaam-update-*"))


@pytest.mark.skipif(os.name == "nt", reason="POSIX")
def test_offline_rollback_needs_no_new_files_after_moving_the_app(tmp_path):
    from src.services.updates.handoff import _POSIX

    app = tmp_path / "GigaAMLiquid.app"
    models = app / "Contents/Resources/models/hf"
    models.mkdir(parents=True)
    (models / "marker").write_text("offline")
    (app / "run").write_text("#!/bin/sh\nexit 0\n")
    (app / "run").chmod(0o755)
    stage = tmp_path / ".gigaam-update-fixture"
    (stage / "new").mkdir(parents=True)
    (stage / "new/run").write_text("#!/bin/sh\nexit 1\n")
    (stage / "new/run").chmod(0o755)
    sidecar = tmp_path / "GigaAMLiquid.models"
    owner = subprocess.Popen([sys.executable, "-c", "pass"])
    owner.wait(timeout=10)
    # Имитируем нехватку места под служебный файл сразу после переноса весов.
    script = "touch() { return 1; }\n" + _POSIX
    result = subprocess.run(["/bin/sh", "-c", script, "test", app, stage, str(owner.pid),
                             "/run", sidecar, "2"], env=dict(os.environ, original_path=os.defpath),
                            timeout=10)
    assert result.returncode == 1
    assert app.is_dir() and (models / "marker").read_text() == "offline"
    assert (app / "run").read_text().endswith("exit 0\n")
    assert not sidecar.exists() and not stage.exists()


@pytest.mark.skipif(os.name == "nt", reason="POSIX")
def test_swap_discards_staging_if_the_user_has_moved_the_app(tmp_path):
    from src.services.updates import handoff

    dest = tmp_path / "Program"
    dest.write_bytes(b"old")
    stage = tmp_path / ".gigaam-update-fixture"
    stage.mkdir()
    (stage / "new").write_bytes(b"new")
    with subprocess.Popen([sys.executable, "-c", "input()"], stdin=subprocess.PIPE) as owner:
        job = handoff.start(dest, stage, owner.pid)
        moved = dest.rename(tmp_path / "Moved")
        owner.communicate(input=b"exit\n", timeout=5)
        assert job.wait(timeout=10) != 0
    assert moved.read_bytes() == b"old"
    assert not dest.exists() and not stage.exists()


@pytest.mark.skipif(os.name == "nt", reason="POSIX")
def test_stalled_app_rolls_back_with_its_offline_models(tmp_path, monkeypatch):
    from src.services.updates import handoff

    monkeypatch.setattr(handoff, "STARTUP_TIMEOUT", 1, raising=False)
    app = tmp_path / "GigaAMLiquid.app"
    models = app / "Contents/Resources/models/hf"
    models.mkdir(parents=True)
    (models / "marker").write_text("offline")
    (app / "run").write_text("#!/bin/sh\nexit 0\n")
    (app / "run").chmod(0o755)
    stage = tmp_path / ".gigaam-update-fixture"
    (stage / "new").mkdir(parents=True)
    (stage / "new/run").write_text("#!/bin/sh\nexec /bin/sleep 10\n")
    (stage / "new/run").chmod(0o755)
    sidecar = tmp_path / "GigaAMLiquid.models"
    with subprocess.Popen([sys.executable, "-c", "pass"]) as exited:
        exited.wait()
    job = handoff.start(app, stage, exited.pid, "/run", str(sidecar))
    try:
        assert job.wait(timeout=6) == 1
    finally:
        if job.poll() is None:
            job.wait(timeout=12)
    assert (models / "marker").read_text() == "offline"
    assert (app / "run").read_text().endswith("exit 0\n")
    assert not sidecar.exists() and not stage.exists()


def test_installer_rechecks_integrity_and_platform_before_any_changes(tmp_path):
    from src.services.updates.install import Installation, launch

    target = tmp_path / "original"
    target.write_bytes(b"old")
    package = tmp_path / "new"
    package.write_bytes(b"new")
    app = Installation(Target("desktop", "linux", "x64"), "3.3.1", target)
    approved = asset(package, app.target)
    with pytest.raises(UpdateError):
        launch(app, asset(package, Target("desktop", "windows", "x64")), package, os.getpid())
    package.write_bytes(b"bad")
    with pytest.raises(UpdateError):
        launch(app, approved, package, os.getpid())
    assert target.read_bytes() == b"old"
    assert not list(tmp_path.glob(".gigaam-update-*"))


@pytest.mark.parametrize("bad", ["../outside", "/absolute", "foo/../../escape", "a\\..\\b", "foo/./bar"])
def test_rejects_bad_mac_archive_paths(tmp_path, bad):
    from src.services.updates.install import inspect_archive

    path = tmp_path / "asset.zip"
    with zipfile.ZipFile(path, "w") as archive:
        archive.writestr(bad, "bad")
        archive.writestr("stage/GigaAMLiquid.app/Contents/Info.plist", "metadata")
    with pytest.raises(UpdateError):
        inspect_archive(path, "GigaAMLiquid.app")


def test_accepts_single_nested_bundle_but_not_ambiguous_archives(tmp_path):
    from src.services.updates.install import inspect_archive

    path = tmp_path / "app.zip"
    with zipfile.ZipFile(path, "w") as archive:
        archive.writestr("__MACOSX/stage/GigaAMLiquid.app/Contents/._Info.plist", "metadata")
        archive.writestr("stage/GigaAMLiquid.app/Contents/Info.plist", "metadata")
    assert str(inspect_archive(path, "GigaAMLiquid.app")) == "stage/GigaAMLiquid.app"
    with zipfile.ZipFile(path, "a") as archive:
        archive.writestr("GigaAMLiquid.app/Contents/Info.plist", "metadata")
    with pytest.raises(UpdateError):
        inspect_archive(path, "GigaAMLiquid.app")


def test_discovery_uses_executable_not_a_request_path(tmp_path):
    from src.services.updates.install import installed

    worker = tmp_path / "GigaAMLiquid.app/Contents/Resources/GigaAMWorker.app/Contents/MacOS/GigaAMWorker"
    worker.parent.mkdir(parents=True)
    worker.touch()
    app = installed("liquid", executable=worker, system="Darwin", machine="arm64")
    assert app.path == tmp_path / "GigaAMLiquid.app"
    assert app.target == Target("liquid", "macos", "arm64")
    assert installed("desktop", executable=None).path is None
    assert installed("desktop", executable=tmp_path / "g.exe", system="Windows",
                     machine="AMD64").target == Target("desktop", "windows", "x64")
    with pytest.raises(UpdateError):
        installed("liquid", executable=tmp_path / "fake", system="Darwin", machine="arm64")


def test_liquid_retains_offline_models_outside_the_signed_bundle(tmp_path, monkeypatch):
    from src.utils.runtime_manager import bundled_hf_cache_dir

    cache = tmp_path / "GigaAMLiquid.models/hf"
    (cache / "hub/models--org--name").mkdir(parents=True)
    worker = tmp_path / "GigaAMLiquid.app/Contents/Resources/GigaAMWorker.app/Contents/MacOS/GigaAMWorker"
    monkeypatch.setattr(sys, "executable", str(worker))
    monkeypatch.setattr(sys, "platform", "darwin")
    assert bundled_hf_cache_dir(frozen=True) == cache.resolve()


@pytest.mark.parametrize("arch,valid", [("arm64", True), ("x64", False)])
def test_inspects_architecture_without_developer_tools(tmp_path, arch, valid):
    from src.services.updates.install import mac_binary_matches

    binary = tmp_path / "program"
    binary.write_bytes(bytes.fromhex("cffaedfe0c000001") + bytes(32))
    assert mac_binary_matches(binary, arch) is valid
