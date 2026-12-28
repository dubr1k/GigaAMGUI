"""Клиенты принимают только подписанный каталог и свой вариант пакета."""
import json
from hashlib import sha256

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa


@pytest.fixture(scope="module")
def key():
    return rsa.generate_private_key(public_exponent=65537, key_size=2048)


def public(key):
    return key.public_key().public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo)


@pytest.fixture()
def release(tmp_path, key):
    from scripts.release_catalog import build_catalog, sign

    files = [
        "GigaAMLiquid-macos-arm64-v3.10.0.zip",
        "GigaAMLiquid-macos-arm64-offline-v3.10.0.zip",
        "GigaAMTranscriber-macos-app-v3.10.0.zip",
        "GigaAMTranscriber-macos-x86_64-app-offline-v3.10.0.zip",
        "GigaAMTranscriber-windows-x64.exe",
        "GigaAMTranscriber-linux-x64",
        "GigaAMGUI-Rust-Liquid-linux-x64.AppImage",
        "GigaAMGUI-Rust-Liquid-windows-x64-setup.exe",
        "GigaAM-3.8.1-arm64-v8a.apk",
        "GigaAM-3.8.1-universal.apk",
        "GigaAMGUI-source-v3.10.0.tar.gz",
        "GigaAMLiquid-macos-arm64-full-offline-v3.10.0.tar.gz.partaa",
    ]
    for name in files:
        (tmp_path / name).write_bytes(name.encode())
    catalog = build_catalog(tmp_path, "v3.10.0", "Список изменений", "a" * 40, "3.8.1", 3080100, now=1000)
    return sign(catalog, key)


def test_selects_correct_artifact_and_signed_digest(release, key):
    from src.services.updates.catalog import Target, verify

    catalog = verify(release, now=2000, public_key=public(key))
    result = catalog.select(Target("liquid", "macos", "arm64", "online"), "3.9.9")
    name = "GigaAMLiquid-macos-arm64-v3.10.0.zip"
    assert result.file == name
    assert result.sha256 == sha256(name.encode()).hexdigest()
    assert result.size == len(name)
    assert result.url == f"https://github.com/dubr1k/GigaAMGUI/releases/download/v3.10.0/{name}"
    assert catalog.notes == "Список изменений"
    assert all(".part" not in a.file for a in catalog.assets)
    assert catalog.select(Target("liquid", "macos", "arm64", "offline"), "3.3.1").file.endswith("offline-v3.10.0.zip")
    assert catalog.select(Target("android", "android", "arm64-v8a"), "3.8.0").version == "3.8.1"
    assert catalog.select(Target("rust-liquid", "linux", "x64"), "3.3.1").file.endswith(".AppImage")
    assert catalog.select(Target("desktop", "windows", "x64"), "3.3.1").file.endswith(".exe")
    assert catalog.select(Target("desktop", "macos", "x64", "offline"), "3.3.1").file.startswith("GigaAMTranscriber")
    assert catalog.select(Target("source", "any", "any"), "3.3.1").file.endswith(".tar.gz")


def test_no_cross_grade_or_downgrade(release, key):
    from src.services.updates.catalog import Target, UpdateError, verify

    catalog = verify(release, now=2000, public_key=public(key))
    for current in ("3.10.0", "3.10.0-1", "3.11.0"):
        assert catalog.select(Target("liquid", "macos", "arm64"), current) is None
    with pytest.raises(UpdateError):
        catalog.select(Target("liquid", "macos", "x64"), "3.9.1")


def test_rejects_replaced_key_expiry_and_tampering(release, key):
    from src.services.updates.catalog import UpdateError, verify

    other = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    with pytest.raises(UpdateError):
        verify(release, now=2000, public_key=public(other))
    for when in (1000 + 400 * 86400, -6000):
        with pytest.raises(UpdateError):
            verify(release, now=when, public_key=public(key))
    envelope = json.loads(release)
    envelope["payload"] = envelope["payload"][:-4] + "AAAA"
    with pytest.raises(UpdateError):
        verify(json.dumps(envelope).encode(), now=2000, public_key=public(key))


@pytest.mark.parametrize("changes", [
    {"file": "../../gigaam"}, {"file": "https://evil.invalid/inject.zip"}, {"size": -1},
    {"size": True}, {"sha256": "x" * 64}, {"version": "3.4.0 beta"},
])
def test_refuses_bad_metadata_even_if_signed(release, key, changes):
    from base64 import b64decode

    from scripts.release_catalog import sign
    from src.services.updates.catalog import UpdateError, verify

    doc = json.loads(b64decode(json.loads(release)["payload"]))
    doc["assets"][0].update(changes)
    with pytest.raises(UpdateError):
        verify(sign(doc, key), now=2000, public_key=public(key))


def test_release_catalog_refuses_a_different_android_version(tmp_path):
    from scripts.release_catalog import build_catalog

    with pytest.raises(ValueError, match="Android"):
        build_catalog(tmp_path, "v4.0.1", "Notes", "a" * 40, "4.0.0", 4000000, required=True)


def test_rebuild_order_and_format():
    from src.services.updates.catalog import UpdateError, version_key

    assert version_key("3.4.0-2") > version_key("3.4.0-1") > version_key("3.4.0")
    assert version_key("3.4.1") > version_key("3.4.0-9")
    for value in ("3.4", "3.4.1/../", "v3.4.0", "3.4.0-22"):
        with pytest.raises(UpdateError):
            version_key(value)


def test_rust_liquid_uses_same_release_key():
    from pathlib import Path

    from src.services.updates.catalog import PUBLIC_KEY

    expected = serialization.load_pem_public_key(PUBLIC_KEY.read_bytes()).public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.PKCS1)
    actual = Path(__file__).resolve().parents[1] / "desktop/src-tauri/src/updater/release.der"
    assert actual.read_bytes() == expected
