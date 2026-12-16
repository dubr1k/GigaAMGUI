from __future__ import annotations

import subprocess
import sys

import pytest

from src.services.updates.catalog import Asset, Target, UpdateError
from src.services.updates.github import Offer


def git(repo, *args):
    return subprocess.check_output(["git", "-c", "user.name=Test", "-c", "user.email=t@example.org",
                                    "-C", str(repo), *args], text=True).strip()


@pytest.fixture
def checkout(tmp_path, monkeypatch):
    from src.services.updates import source

    upstream, local = tmp_path / "upstream", tmp_path / "installed" / "repo"
    (upstream / "scripts").mkdir(parents=True)
    git(upstream, "init", "-q")
    script = upstream / "scripts" / "install_tui.sh"
    script.write_text("exit 101\n")
    git(upstream, "add", ".")
    git(upstream, "commit", "-qm", "base")
    git(tmp_path, "clone", "-q", str(upstream), str(local))
    script.write_text('echo "$GIGAAM_VERIFIED_COMMIT" > ../installed.txt\nexit "${TEST_EXIT:-0}"\n')
    git(upstream, "commit", "-qam", "release")
    sha = git(upstream, "rev-parse", "HEAD")
    git(upstream, "tag", "-a", "v4.0.0", "-m", "stable")
    monkeypatch.setattr(source, "GITHUB", str(upstream))
    asset = Asset(Target("source", "any", "any"), "v4.0.0", "4.0.0", "source.tar.gz", 7, "f" * 64, 1)
    return local, Offer("4.0.0", asset, commit=sha)


def test_installer_runs_verified_revision_only(checkout):
    from dataclasses import replace

    from src.services.updates.source import install_release

    repo, release = checkout
    old = git(repo, "rev-parse", "HEAD")
    with pytest.raises(UpdateError, match="commit"):
        install_release(repo, replace(release, commit="f" * 40), "shell")
    assert git(repo, "rev-parse", "HEAD") == old
    assert not (repo.parent / "installed.txt").exists()
    install_release(repo, release, "shell")
    assert (repo.parent / "installed.txt").read_text().strip() == release.commit
    assert git(repo, "rev-parse", "HEAD") == release.commit


@pytest.mark.parametrize("filename", ["notes", "scripts/install_tui.sh"])
def test_preserves_local_work(checkout, filename):
    from src.services.updates.source import install_release

    repo, release = checkout
    old = git(repo, "rev-parse", "HEAD")
    (repo / filename).write_text("mine")
    with pytest.raises(UpdateError, match="local changes"):
        install_release(repo, release, "shell")
    assert (repo / filename).read_text() == "mine" and git(repo, "rev-parse", "HEAD") == old


def test_error_restores_the_original_revision(checkout, monkeypatch):
    from src.services.updates.source import install_release

    repo, release = checkout
    old = git(repo, "rev-parse", "HEAD")
    monkeypatch.setenv("TEST_EXIT", "3")
    with pytest.raises(UpdateError):
        install_release(repo, release, "shell")
    assert git(repo, "rev-parse", "HEAD") == old


def test_daily_check_opt_in_and_release_selection(tmp_path, monkeypatch, capsys):
    from src.services.updates import source

    calls = []

    def check(target, current, requested=None):
        calls.append(requested)
        return Offer(current)

    monkeypatch.setattr(source.github, "check", check)
    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path))
    assert source.main(["--startup"], manager="shell") == 0
    assert not calls
    assert source.main(["--update-mode", "notify"], manager="shell") == 0
    for _ in range(2):
        assert source.main(["--startup"], manager="shell") == 0
    assert calls == [None]
    assert source.main(["--check-update", "--ref", "v3.4.0"], manager="shell") == 0
    assert calls == [None, "3.4.0"]
    assert source.main(["--update", "--ref", "main"], manager="shell") != 0
    assert len(calls) == 2


def test_source_cli_lists_models_without_loading_asr(monkeypatch, tmp_path):
    import json
    import os

    result = subprocess.run([sys.executable, "cli.py", "--models", "--json"], capture_output=True, text=True,
                            env={**os.environ, "GIGAAM_CONFIG_DIR": str(tmp_path), "HF_HUB_OFFLINE": "1"}, timeout=20)
    assert result.returncode == 0, result.stderr
    assert "tinyasr" in [item["id"] for item in json.loads(result.stdout)["models"]]


def test_npm_wrapper_uses_installed_verifier_before_rust_binary(tmp_path):
    import os
    import shutil
    from pathlib import Path

    if not shutil.which("node") or sys.platform == "win32":
        pytest.skip("needs Node and a POSIX stub")
    root = tmp_path / "home with spaces"
    repo = root / "repo"
    lib = "dylib" if sys.platform == "darwin" else "so"
    for filename in (".venv/bin/python", "tui/target/release/gigaam-tui",
                     f"build/tinyasr/native/libtinyasr.{lib}", f"build/tinyasr/native/libtinylid.{lib}"):
        path = repo / filename
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text('#!/bin/sh\necho "$0:$*:$GIGAAM_SOURCE_MANAGER"\n')
        path.chmod(0o755)
    script = Path("distribution/npm/gigaam-tui/bin/gigaam.js").resolve()
    run = subprocess.run(["node", str(script), "--check-update"], capture_output=True, text=True, timeout=30,
                         env={**os.environ, "GIGAAM_HOME": str(root)})
    assert run.returncode == 0
    assert "python:-m src.services.updates.source --check-update:npm" in run.stdout
