"""Sign on a fresh runner; verify the exact Android release again before upload."""

import argparse
import base64
import hashlib
import os
import re
import subprocess
import tempfile
import zipfile
from pathlib import Path

PACKAGE = "dev.dubr1k.gigaam"
ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
VARIANTS = sorted(ABIS) + ["universal"]
LIBS = {"libffaudio.so", "libtinyasr_jni.so", "libonnxruntime.so", "libonnxruntime4j_jni.so"}
FFMPEG = "ffmpeg-9.1.tar.xz"
FFMPEG_SHA = "1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433"
CERT = "GIGAAM_ANDROID_CERT_SHA256"
PASSWORD = "GIGAAM_ANDROID_KEYSTORE_PASSWORD"
KEY = "GIGAAM_ANDROID_KEYSTORE_B64"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def check_manifest(info, version, code):
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", info, re.M)
    require(package and package.groups() == (PACKAGE, code, version), "Wrong Android application ID or version")
    labels = re.findall(r"^application-label[^:]*:'(.*)'", info, re.M)
    require(labels and all(label in ("GigaAM", "GigaAM GUI") for label in labels), "Unexpected app label")
    require("application-debuggable" not in info, "Debug build")


def check_signature(info, expected):
    digests = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]+)$", info.lower(), re.M | re.I)
    require(re.fullmatch(r"[a-fA-F0-9]{64}", expected) and digests == [expected.lower()], "Unexpected signer")
    require("android debug" not in info.lower(), "Debug certificate")


def check_names(directory, version):
    expected = {directory / f"GigaAM-{version}-{variant}.apk" for variant in VARIANTS}
    actual = {f for f in directory.rglob("*") if f.suffix.lower() == ".apk"}
    require(actual == expected, "Expected the four ABI-specific APKs and one universal APK")


def tool(name, *args, password=None):
    sdk = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "36.0.0"
    env = os.environ.copy()
    if password is not None:
        env[PASSWORD] = password
    return subprocess.check_output([sdk / name, *args], env=env, text=True)


def inspect_apk(path, version, code):
    check_manifest(tool("aapt2", "dump", "badging", path), version, code)
    tool("zipalign", "-c", "-P", "16", "4", path)
    with zipfile.ZipFile(path) as archive:
        libs = [item for item in archive.namelist() if item.startswith("lib/") and item.endswith(".so")]
        require(len(libs) == len(set(libs)), "Duplicate library")
        abis = {name.split("/")[1] for name in libs}
        require(abis == ABIS or (len(abis) == 1 and abis <= ABIS), f"Unexpected ABI set: {abis}")
        for abi in abis:
            require(all(f"lib/{abi}/{lib}" in libs for lib in LIBS), f"Missing native code: {abi}")
        return "universal" if abis == ABIS else next(iter(abis))


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verify(directory, version, code, cert, *, create=False):
    check_names(directory, version)
    source = directory / FFMPEG
    require(sha256(source) == FFMPEG_SHA, "Unexpected FFmpeg source archive")
    checksums = [f"{FFMPEG_SHA}  {FFMPEG}\n"]
    for variant in VARIANTS:
        path = directory / f"GigaAM-{version}-{variant}.apk"
        require(inspect_apk(path, version, code) == variant, f"Incorrect ABI: {path.name}")
        check_signature(tool("apksigner", "verify", "--print-certs", path), cert)
        checksums.append(f"{sha256(path)}  {path.name}\n")
    manifest = directory / f"GigaAM-{version}-android.sha256"
    if create:
        with manifest.open("x", encoding="ascii") as output:
            output.writelines(checksums)
    require(manifest.read_text(encoding="ascii") == "".join(checksums), "Android checksums changed")
    print(f"Verified Android {version}: {', '.join(VARIANTS)}")


def sign(inputs, directory, version, code, cert):
    key = os.environ.pop(KEY, "")
    password = os.environ.pop(PASSWORD, "")
    require(key and password, "Missing Android signing secrets")
    apks = list(inputs.glob("*.apk"))
    require(len(apks) == len(VARIANTS), "Missing or unexpected unsigned APKs")
    by_abi = {inspect_apk(path, version, code): path for path in apks}
    require(set(by_abi) == set(VARIANTS), "Missing or duplicated Android variant")
    directory.mkdir(parents=True, exist_ok=False)
    source = inputs / FFMPEG
    require(sha256(source) == FFMPEG_SHA, "Unexpected FFmpeg source archive")
    (directory / FFMPEG).write_bytes(source.read_bytes())
    with tempfile.TemporaryDirectory() as tmp:
        store = Path(tmp) / "signing.p12"
        store.write_bytes(base64.b64decode(key, validate=True))
        for variant, path in by_abi.items():
            target = directory / f"GigaAM-{version}-{variant}.apk"
            tool("apksigner", "sign", "--ks", store, "--ks-pass", f"env:{PASSWORD}",
                 "--key-pass", f"env:{PASSWORD}", "--v4-signing-enabled", "false",
                 "--out", target, path, password=password)
    verify(directory, version, code, cert, create=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("sign", "verify", "check-manifests"))
    parser.add_argument("directory", type=Path)
    parser.add_argument("--inputs", type=Path)
    parser.add_argument("--gradle-file", type=Path, help="Version metadata from the verified release commit")
    args = parser.parse_args()
    require(not args.gradle_file or args.command == "verify", "Signing always uses the checked-out version")
    gradle_path = args.gradle_file or Path(__file__).resolve().parents[1] / "app/build.gradle.kts"
    gradle = gradle_path.read_text(encoding="utf-8")
    version, = re.findall(r'^\s*versionName\s*=\s*"(\d+\.\d+\.\d+)"\s*$', gradle, re.M)
    code, = re.findall(r"^\s*versionCode\s*=\s*(\d+)\s*$", gradle, re.M)
    if args.command == "check-manifests":
        for variant in VARIANTS:
            apk = args.directory / f"app-{variant}-release-unsigned.apk"
            check_manifest(tool("aapt2", "dump", "badging", apk), version, code)
        return
    cert = os.environ.get(CERT, "").strip()
    require(re.fullmatch(r"[a-fA-F0-9]{64}", cert), f"Set {CERT} to 64 hex digits")
    if args.command == "sign":
        require(args.inputs, "--inputs required for signing")
        sign(args.inputs, args.directory, version, code, cert)
    else:
        verify(args.directory, version, code, cert)


if __name__ == "__main__":
    main()
