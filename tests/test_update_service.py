"""Настройка, планировщик и повторная проверка отложенной установки."""
import os
import time

import pytest

from src.services.updates.catalog import Target, UpdateError
from src.services.updates.install import Installation


@pytest.fixture
def signed(tmp_path, monkeypatch):
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric import rsa

    from scripts.release_catalog import build_catalog, sign
    from src.services.updates import catalog

    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    pem = tmp_path / "test.pem"
    pem.write_bytes(key.public_key().public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo))
    monkeypatch.setattr(catalog, "PUBLIC_KEY", pem)
    name = "GigaAMLiquid-macos-arm64-v3.4.0.zip"
    (tmp_path / name).write_bytes(b"release")
    return sign(build_catalog(tmp_path, "v3.4.0", "Примечания", "e" * 40, "3.8.1", 3080100), key)


def application(tmp_path, **kwargs):
    return Installation(Target("liquid", "macos", "arm64"), "3.3.1", tmp_path / "app", **kwargs)


def test_online_auto_once_a_day_offline_and_dev_manual(tmp_path):
    from src.services.updates.service import UpdateService

    regular = UpdateService(application(tmp_path), tmp_path)
    assert regular.due(500000)
    assert regular.status()["mode"] == "notify"
    offline = UpdateService(application(tmp_path, offline=True), tmp_path / "offline")
    assert not offline.due(500000)
    dev = UpdateService(Installation(regular.app.target, "3.4.0", None), tmp_path / "src")
    assert not dev.due(500000)
    assert not dev.status()["can_install"]
    regular.set_mode("manual")
    assert not UpdateService(regular.app, tmp_path).due(600000)
    with pytest.raises(UpdateError):
        regular.set_mode("untrusted")


def test_persists_release_without_trusting_mutable_client_fields(tmp_path, signed, monkeypatch):
    from src.services.updates import github
    from src.services.updates.service import UpdateService

    app = application(tmp_path)
    offer = github.from_signed(signed, app.target, app.version)
    monkeypatch.setattr(github, "check", lambda *_: offer)
    service = UpdateService(app, tmp_path)
    result = service.check()
    assert result["version"] == "3.4.0" and result["size"] == 7
    assert result["notes"] == "Примечания"
    other = UpdateService(app, tmp_path)
    assert not other.due(time.time() + 1)
    assert other.due(time.time() + 90000)
    assert not other.status()["ready"]
    other.skip("3.4.0")
    assert other.status()["skipped"]
    assert other.check()["version"] == "3.4.0"
    with pytest.raises(UpdateError):
        other.download("3.5.0")
    cached = github.cached_path(offer.asset, service.cache)
    cached.parent.mkdir(parents=True, exist_ok=True)
    cached.write_bytes(b"release")
    assert service.download("3.4.0")["ready"]
    cached.write_bytes(b"replace")
    with pytest.raises(UpdateError):
        other.install("3.4.0", os.getpid())
    assert not other.status()["ready"]


def test_cached_offer_does_not_survive_modified_signature_or_install(tmp_path, signed, monkeypatch):
    from src.services.updates import github
    from src.services.updates.service import UpdateService

    app = application(tmp_path)
    monkeypatch.setattr(github, "check", lambda *_: github.from_signed(signed, app.target, app.version))
    first = UpdateService(app, tmp_path)
    first.check()
    assert first.status()["available"]
    first.manifest.write_bytes(b"{}")
    assert not first.status()["available"]
    with pytest.raises(UpdateError):
        first.download("3.4.0")
    first.check()
    after = UpdateService(Installation(app.target, "3.4.0", app.path), tmp_path)
    assert not after.status()["available"]


def test_failed_relaunch_disables_automatic_retry_only_for_that_release(tmp_path, signed, monkeypatch):
    from src.services.updates import github, install
    from src.services.updates.service import UpdateService

    app = application(tmp_path)
    offer = github.from_signed(signed, app.target, app.version)
    monkeypatch.setattr(github, "check", lambda *_: offer)
    service = UpdateService(app, tmp_path)
    service.set_mode("install")
    service.check()
    cached = github.cached_path(offer.asset, service.cache)
    cached.parent.mkdir(parents=True)
    cached.write_bytes(b"release")
    launches = []
    monkeypatch.setattr(install, "launch", lambda *args: launches.append(args))
    service.install("3.4.0", os.getpid())
    # Установщик вернулся к старому приложению. Предложение остаётся для ручного повтора.
    retry = UpdateService(app, tmp_path)
    state = retry.check()
    assert state["install_incomplete"] and state["skipped"] and state["ready"]
    assert state["mode"] == "install"
    retry.install("3.4.0", os.getpid())
    assert len(launches) == 2
    upgraded = UpdateService(Installation(app.target, "3.4.0", app.path), tmp_path)
    assert not upgraded.status()["install_incomplete"]
    assert not cached.exists()


def test_background_check_never_downloads_without_permission(tmp_path, signed, monkeypatch):
    from src.services.updates import github
    from src.services.updates.service import UpdateService

    app = application(tmp_path)
    service = UpdateService(app, tmp_path)
    monkeypatch.setattr(github, "check", lambda *_: github.from_signed(signed, app.target, app.version))
    assert service.check(background=True)["available"]
    assert not service.status()["ready"]
    monkeypatch.setattr(github, "check", lambda *_: pytest.fail("unwanted check"))
    assert service.check(background=True)["available"]
    service.set_mode("manual")
    assert not service.due(time.time() + 90000)


@pytest.mark.parametrize("mode", ["download", "install"])
def test_automatic_transfer_respects_skipped_versions(tmp_path, signed, monkeypatch, mode):
    from src.services.updates import github
    from src.services.updates.service import UpdateService

    app = application(tmp_path)
    service = UpdateService(app, tmp_path)
    monkeypatch.setattr(github, "check", lambda *_: github.from_signed(signed, app.target, app.version))
    calls = []
    monkeypatch.setattr(service, "download", lambda version, **kw: calls.append(version) or service.status())
    service.set_mode(mode)
    assert service.check(background=True)["available"]
    assert calls == ["3.4.0"]
    service.skip("3.4.0")
    now = time.time()
    monkeypatch.setattr(time, "time", lambda: now + 86401)
    assert service.check(background=True)["skipped"]
    assert calls == ["3.4.0"]


@pytest.mark.parametrize("entry", [["-m", "src.maintenance"], ["native_worker.py", "--maintenance"]])
def test_maintenance_is_an_isolated_one_command_protocol(tmp_path, entry):
    import json
    import subprocess
    import sys

    for request in ({"command": "update_status"}, {"command": "update_install", "version": "3.4.0"},
                    {"command": "unknown"}, None):
        run = subprocess.run([sys.executable, *entry], input=json.dumps(request) + "\n", text=True,
                             env={**os.environ, "GIGAAM_CONFIG_DIR": str(tmp_path)},
                             capture_output=True, timeout=10)
        assert len(run.stdout.splitlines()) == 1, run.stderr
        response = json.loads(run.stdout)
        if request and request["command"] == "update_status":
            assert run.returncode == 0
            assert response["type"] == "result" and response["data"]["current"]
            assert response["data"]["can_install"] is False
        else:
            assert run.returncode != 0
            assert response["type"] == "error" and response["message"]
        assert "Traceback" not in run.stderr
