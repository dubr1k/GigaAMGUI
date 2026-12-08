#!/usr/bin/env python3
"""Сборка обоих C ABI из pinned upstream (без моделей и Rust-зависимостей)."""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import tarfile
from pathlib import Path

REVISIONS = {
    "tinyasr": "8ca4715e57fce38e7e48a3fc2558776dd29b1d53",
    "tinylid": "3aa39d3ffd3fd25c15be35de1fbc8c2646fef238",
}
ROOT = Path(__file__).resolve().parents[2]


def library_name(crate: str, platform: str = sys.platform) -> str:
    if platform == "win32":
        return f"{crate}.dll"
    return f"lib{crate}.{'dylib' if platform == 'darwin' else 'so'}"


def run(*command, cwd=None, env=None):
    subprocess.run(command, cwd=cwd, env=env, check=True)


def build(crate: str, revision: str, directory: Path, target: str | None, *, source_only=False) -> None:
    checkout = directory / crate
    if not (checkout / ".git").is_dir():
        checkout.mkdir(parents=True, exist_ok=True)
        run("git", "init", str(checkout))
        run("git", "remote", "add", "origin", f"https://github.com/dkaraush/{crate}.git", cwd=checkout)
        run("git", "sparse-checkout", "init", "--no-cone", cwd=checkout)
        run("git", "sparse-checkout", "set", "--no-cone",
            "/src/", "/include/", "/Cargo.toml", "/Cargo.lock", "/LICENSE",
            "/README.md", "/.gitignore", cwd=checkout)
    # Частичный shallow fetch только нужной ревизии; не скачиваем сотни МБ весов.
    if subprocess.run(
        ["git", "cat-file", "-e", f"{revision}^{{commit}}"],
        cwd=checkout, stderr=subprocess.DEVNULL, check=False,
    ).returncode:
        run("git", "fetch", "--depth=1", "--filter=blob:none", "origin", revision, cwd=checkout)
    run("git", "checkout", "--force", "--detach", revision, cwd=checkout)

    native = directory / "native"
    native.mkdir(parents=True, exist_ok=True)
    if not source_only:
        # Не наследуем target-cpu=native; SIMD выбирается в рантайме upstream.
        target_dir = checkout / "target"
        args = ["--target", target] if target else []
        env = os.environ.copy()
        for key in ("RUSTFLAGS", "CARGO_ENCODED_RUSTFLAGS"):
            env.pop(key, None)
        run("cargo", "rustc", "--offline", "--release", "--features", "c-api", "--lib",
            "--crate-type", "cdylib", "--target-dir", str(target_dir), *args, cwd=checkout, env=env)
        artifact = (target_dir / target if target else target_dir) / "release" / library_name(crate)
        shutil.copy2(artifact, native / artifact.name)
        print(f"{crate}@{revision}: {native / artifact.name}")

    # Исходный код именно этой библиотеки, без лишних весов и .git.
    # TinyASR не хранит Cargo.lock в git (у обоих crates нет зависимостей).
    source_files = ["src", "include", "Cargo.toml", "LICENSE", "README.md"]
    if subprocess.run(
        ["git", "cat-file", "-e", f"{revision}:Cargo.lock"],
        cwd=checkout, stderr=subprocess.DEVNULL, check=False,
    ).returncode == 0:
        source_files.append("Cargo.lock")
    # git archive a partial clone can download unrelated model blobs;
    # archive only the tracked checked-out Rust source files instead.
    tracked = subprocess.check_output(
        ["git", "ls-files", "-z", "--", *source_files], cwd=checkout
    ).decode("utf-8").split("\0")
    archive = native / f"{crate}-source.tar.gz"
    with tarfile.open(archive, "w:gz") as stream:
        for name in filter(None, tracked):
            stream.add(checkout / name, arcname=f"{crate}-{revision}/{name}", recursive=False)
    print(f"{crate}@{revision} source: {archive}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--target", default=os.environ.get("GIGAAM_TINYASR_TARGET"),
                        help="Rust target triple (по умолчанию архитектура хоста)")
    parser.add_argument("--source-only", action="store_true",
                        help="Упаковать только pinned исходники (для Rust Liquid)")
    args = parser.parse_args()
    directory = ROOT / "build" / "tinyasr"
    for crate, revision in REVISIONS.items():
        build(crate, revision, directory, args.target, source_only=args.source_only)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
