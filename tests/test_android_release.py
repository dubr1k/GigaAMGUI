"""Release contracts: independent signer, five verified APKs, no partial publish."""

from pathlib import Path

import pytest

from android.tools import release_apks as apk


@pytest.mark.parametrize("bad", ["dev.dubr1k.gigaam.preview", "dev.dubr1k.gigaamX"])
def test_only_stable_android_package(bad):
    good = "package: name='dev.dubr1k.gigaam' versionCode='3080000' versionName='3.8.0'\napplication-label:'GigaAM'"
    apk.check_manifest(good, "3.8.0", "3080000")
    for wrong in (good.replace(apk.PACKAGE, bad), good.replace("GigaAM", "GigaAM Preview"),
                  good.replace("3.8.0", "3.7.9"), good.replace("3080000", "3070900"),
                  good + "\napplication-debuggable"):
        with pytest.raises(ValueError):
            apk.check_manifest(wrong, "3.8.0", "3080000")


def test_signature_pinned_and_debug_key_rejected():
    digest = "ab" * 32
    info = f"Signer #1 certificate DN: CN=Release\nSigner #1 certificate SHA-256 digest: {digest}\n"
    apk.check_signature(info, digest.upper())
    for invalid in (info + info, "", info.replace("Release", "Android Debug"), info.replace(digest, "ff" * 32)):
        with pytest.raises(ValueError):
            apk.check_signature(invalid, digest)


def test_only_five_apks(tmp_path):
    expected = {f"GigaAM-3.8.0-{abi}.apk" for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64", "universal")}
    for name in expected:
        (tmp_path / name).touch()
    apk.check_names(tmp_path, "3.8.0")
    (tmp_path / "other.apk").touch()
    with pytest.raises(ValueError):
        apk.check_names(tmp_path, "3.8.0")
    (tmp_path / "other.apk").unlink()
    (tmp_path / "GigaAM-3.8.0-x86.apk").unlink()
    with pytest.raises(ValueError):
        apk.check_names(tmp_path, "3.8.0")


def test_required_android_jobs_and_secret_isolation():
    root = Path(__file__).resolve().parents[1] / ".github/workflows"
    build = (root / "build.yml").read_text(encoding="utf-8")
    before, after = build.split("\n  sign-android:")
    signing, publisher = after.split("\n  publish-release:")
    assert "bash native/build-all.sh" in before and ":app:assembleRelease" in before
    assert "secrets.GIGAAM_ANDROID" not in before + publisher
    assert "needs: build-android" in signing and "name: Android signed APKs" in signing
    assert "gradlew" not in signing and "secrets.GIGAAM_ANDROID_KEYSTORE_B64" in signing
    assert "sign-android" in publisher.split("runs-on:", 1)[0]
    fallback = (root / "publish-release.yml").read_text(encoding="utf-8")
    assert "ref: ${{ steps.source.outputs.tag_sha }}" in fallback
    assert "--gradle-file tag-source/android/app/build.gradle.kts" in fallback
    assert '--expected-tag-sha "$SOURCE_SHA"' in fallback
    for flow in (signing, publisher, fallback):
        setup = flow.split("release_apks.py ", 1)[0]
        assert "actions/setup-python@" in setup and 'python-version: "3.11"' in setup
        assert "actions/setup-java@" in setup and 'java-version: "21"' in setup
        assert "android-actions/setup-android@" in setup and 'sdkmanager "build-tools;36.0.0"' in setup
    for flow in (publisher, fallback):
        assert flow.index("release_apks.py verify") < flow.index("bash scripts/publish_release_assets.sh")
