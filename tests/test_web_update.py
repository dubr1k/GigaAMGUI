"""Сервер обновляется с хоста. Веб-процессу не выдаём Docker socket."""
import io
import tarfile
from pathlib import Path

import pytest

from src.services.updates.catalog import Asset, Target, UpdateError
from src.services.updates.github import Offer


def _release():
    package = Asset(Target("source", "any", "any"), "v3.4.0", "3.4.0", "GigaAMGUI-source-v3.4.0.tar.gz",
                    1, "b" * 64, 304000)
    return Offer("3.4.0", package, commit="a" * 40)


def _tar(path, member=None):
    with tarfile.open(path, "w:gz") as archive:
        for name, body in [("Dockerfile", b"FROM scratch"), ("src/__init__.py", b'__version__ = "3.4.0"')]:
            info = tarfile.TarInfo("GigaAMGUI/" + name)
            info.size = len(body)
            archive.addfile(info, io.BytesIO(body))
        if member:
            archive.addfile(member)
    return path


@pytest.mark.parametrize("name", ["../outside", "GigaAMGUI/../../outside", "/absolute", "GigaAMGUI/link"])
def test_unpack_requires_normal_files_inside_release_root(tmp_path, name):
    from scripts import update_web

    member = tarfile.TarInfo(name)
    if name.endswith("/link"):
        member.type = tarfile.SYMTYPE
        member.linkname = "/outside"
    with pytest.raises(UpdateError):
        update_web.unpack(_tar(tmp_path / "source.tar.gz", member), tmp_path / "build", "3.4.0")
    assert not (tmp_path / "outside").exists()


class FakeDocker:
    def __init__(self):
        self.events = []
        self.version = "3.3.1"
        self.busy = False
        self.fail_upgrade = False
        self.busy_during_build = False

    def current(self):
        self.events.append("status")
        return {"version": self.version, "active_tasks": int(self.busy), "model_loaded": True}

    def image(self):
        return "sha256:" + "f" * 64, "local-web"

    def build(self, source, tag):
        self.events.append("build")
        assert (source / "Dockerfile").exists()
        self.busy = self.busy_during_build

    def activate(self, image, target):
        assert target == "local-web"
        if image.startswith("sha256:"):
            self.events.append("rollback")
            self.version = "3.3.1"
        else:
            self.events.append("activate")
            if self.fail_upgrade:
                raise UpdateError("failed")
            self.version = "3.4.0"


@pytest.fixture
def host(tmp_path, monkeypatch):
    from scripts import update_web

    monkeypatch.setattr(update_web.github, "download", lambda asset, cache: _tar(tmp_path / "source.tar.gz"))
    monkeypatch.setattr(update_web.github, "check", lambda target, current: _release())
    return FakeDocker()


def test_upgrades_only_a_verified_idle_service(host):
    from scripts import update_web

    update_web.apply(host)
    assert host.events == ["status", "build", "status", "activate", "status"]


def test_scheduled_upgrade_refuses_legacy_service_before_download(host, monkeypatch):
    from scripts import update_web

    def forbidden(*args):
        pytest.fail("scheduled updater started downloading without a request guard")

    monkeypatch.setattr(update_web.github, "download", forbidden)
    with pytest.raises(UpdateError, match="GIGAAM_UPDATE_GUARD"):
        update_web.apply(host, scheduled=True)
    assert host.events == ["status"]


@pytest.mark.parametrize("busy", [False, True])
def test_scheduled_upgrade_holds_guard_while_rechecking_and_activating(host, monkeypatch, busy):
    from contextlib import contextmanager

    from scripts import update_web

    current = host.current
    guarded = False

    @contextmanager
    def pause_requests():
        nonlocal guarded
        guarded = True
        host.events.append("pause")
        try:
            yield
        finally:
            guarded = False
            host.events.append("resume")

    def status():
        if "build" in host.events:
            assert guarded
        return {**current(), "update_guard": True}

    monkeypatch.setattr(host, "current", status)
    monkeypatch.setattr(host, "pause_requests", pause_requests, raising=False)
    host.busy_during_build = busy
    if busy:
        with pytest.raises(UpdateError, match="занят"):
            update_web.apply(host, scheduled=True)
        assert host.events == ["status", "build", "pause", "status", "resume"]
    else:
        update_web.apply(host, scheduled=True)
        assert host.version == "3.4.0"
        assert host.events == ["status", "build", "pause", "status", "activate", "status", "resume"]


def test_new_job_during_build_blocks_replacement(host):
    from scripts import update_web

    host.busy_during_build = True
    with pytest.raises(UpdateError):
        update_web.apply(host)
    assert "activate" not in host.events


def test_reuses_old_image_if_health_check_fails(host):
    from scripts import update_web

    host.fail_upgrade = True
    with pytest.raises(UpdateError):
        update_web.apply(host)
    assert "rollback" in host.events


def test_no_catalog_is_no_local_execution(host, monkeypatch):
    from scripts import update_web

    monkeypatch.setattr(update_web.github, "check", lambda target, current: Offer("3.3.1"))
    update_web.apply(host)
    assert host.events == ["status"]


def test_docker_build_only_overrides_the_source_directory(tmp_path):
    from scripts import update_web

    (tmp_path / "docker-compose.yml").touch()
    (tmp_path / "docker-compose.override.yml").touch()
    compose = update_web.Compose(tmp_path)
    assert compose.command[:2] == ["docker", "compose"]
    for file in ("docker-compose.yml", "docker-compose.override.yml"):
        assert str(tmp_path / file) in compose.command
    assert Path(compose.command[compose.command.index("--project-directory") + 1]) == tmp_path


def test_defer_update_until_long_running_requests_finish(host, monkeypatch):
    from scripts import update_web

    original = host.current
    monkeypatch.setattr(host, "current", lambda: {**original(), "active_requests": 1})
    with pytest.raises(UpdateError):
        update_web.apply(host)
    assert "build" not in host.events


def test_rejects_mismatched_release_version(tmp_path):
    from scripts import update_web

    with pytest.raises(UpdateError):
        update_web.unpack(_tar(tmp_path / "source.tar.gz"), tmp_path / "build", "3.4.1")
