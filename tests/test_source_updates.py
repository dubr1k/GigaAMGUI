from __future__ import annotations

import io
import json
import re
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


@pytest.fixture
def available_update(tmp_path, monkeypatch):
    from src.services.updates import source

    asset = Asset(source.TARGET, "v9.1.0", "9.1.0", "source.tar.gz", 7, "f" * 64, 1)
    notes = ("## Запись\n\n1. Выберите **MP4** и `file_name.zip`.\n"
             "2. [Помощь](https://example.org/help) [локально](file:///hidden)\n\n"
             "![alt](https://example.org/image)\n\n"
             "\x1b]52;c;secret\x07\x1b[2J\x9b31mГотово\u202e")
    offer = Offer("9.1.0", asset, notes)
    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path))
    monkeypatch.setattr(source.github, "check", lambda *args: offer)
    return source, offer


def test_manual_release_notes_pipe_and_json(available_update, capsys, monkeypatch):
    source, offer = available_update
    monkeypatch.setenv("FORCE_COLOR", "1")
    assert source.main(["--check-update"]) == 0
    text = capsys.readouterr().out
    assert "python cli.py --download-update" in text
    assert "1. Выберите MP4 и file_name.zip." in text
    assert "Помощь (https://example.org/help) локально" in text
    assert "Готово" in text
    for unsafe in ("\x1b", "\x07", "\x9b", "\u202e", "secret", "file://", "example.org/image"):
        assert unsafe not in text
    assert source.main(["--check-update", "--json"]) == 0
    raw = capsys.readouterr().out
    assert "\x1b" not in raw
    assert json.loads(raw)["notes"] == offer.notes


def test_release_notes_do_not_change_startup_or_download_output(available_update, tmp_path, capsys, monkeypatch):
    source, _ = available_update
    assert source.main(["--update-mode", "notify"]) == 0
    capsys.readouterr()
    assert source.main(["--startup", "--json"]) == 0
    assert "notes" not in json.loads(capsys.readouterr().out)
    path = tmp_path / "source.tar.gz"
    monkeypatch.setattr(source.github, "download", lambda *_: path)
    for command in ("--download-update", "--update"):
        assert source.main([command]) == 0
        assert capsys.readouterr().out == f"{path}\n"


@pytest.mark.parametrize("available, notes", [(False, "Unreleased"), (True, "  \n ")])
def test_release_notes_absent_if_current_or_empty(available_update, monkeypatch, capsys, available, notes):
    source, offer = available_update
    current = Offer(offer.latest, offer.asset if available else None, notes)
    monkeypatch.setattr(source.github, "check", lambda *_: current)
    assert source.main(["--check-update", "--json"]) == 0
    assert "notes" not in json.loads(capsys.readouterr().out)
    assert source.main(["--check-update"]) == 0
    assert len(capsys.readouterr().out.splitlines()) == 1


def test_release_notes_without_rich_keep_code_and_table_content(available_update, monkeypatch):
    source, offer = available_update
    notes = "> Quote\n\n| OS | File |\n|---|---|\n| Linux | `pkg.zip` |\n\n```\n# **literal**\n```"
    monkeypatch.setattr(source.github, "check", lambda *_: Offer(offer.latest, offer.asset, notes))
    terminal = io.StringIO()
    monkeypatch.setattr(terminal, "isatty", lambda: True)
    monkeypatch.setattr(sys, "stdout", terminal)
    monkeypatch.setitem(sys.modules, "rich.markdown", None)
    assert source.main(["--check-update"]) == 0
    text = terminal.getvalue()
    assert "│ Quote" in text and "Linux  │  pkg.zip" in text
    assert "# **literal**" in text and "---" not in text and "\x1b" not in text


def test_release_notes_rich_folds_tables_without_truncating_or_linking(available_update, monkeypatch):
    pytest.importorskip("rich.markdown")
    source, offer = available_update
    name = "desktop-with-a-very-long-offline-package-name.zip"
    table = f"| OS | File |\n|---|---|\n| Linux | `{name}` |\n"
    release = Offer(offer.latest, offer.asset, offer.notes + "\n\n" + table)
    monkeypatch.setattr(source.github, "check", lambda *_: release)
    terminal = io.StringIO()
    monkeypatch.setattr(terminal, "isatty", lambda: True)
    monkeypatch.setattr(sys, "stdout", terminal)
    monkeypatch.setenv("TERM", "xterm-256color")
    monkeypatch.setenv("COLUMNS", "44")
    monkeypatch.delenv("NO_COLOR", raising=False)
    assert source.main(["--check-update"]) == 0
    raw = terminal.getvalue()
    assert "\x1b[" in raw
    text = re.sub(r"\x1b\[[\d;]*m", "", raw)
    assert name in "".join(text.split())
    assert "MP4" in text and "**" not in text and "https://example.org/help" in text
    assert "\x1b" not in text and "secret" not in text and "file:///" not in text


def test_source_cli_lists_models_without_loading_asr(monkeypatch, tmp_path):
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
