"""Команды обслуживания TUI и CLI. Опубликованный тег связан с подписанным SHA коммита."""
from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import time
from pathlib import Path

from src import __version__
from src.data_paths import default_config_dir
from src.utils.atomic_json import load_json, save_json_atomic

from . import github
from .catalog import Target, UpdateError, version_key

GITHUB = "https://github.com/dubr1k/GigaAMGUI.git"
TARGET = Target("source", "any", "any")
ROOT = Path(__file__).resolve().parents[3]
COMMANDS = {"--check-update", "--update", "--download-update", "--update-mode",
            "--models", "--model-dir", "--download-model"}
MANAGED = ("shell", "npm")


def _git(repo, *args) -> str:
    return subprocess.check_output(["git", "-C", str(repo), "-c", "http.followRedirects=false", *args],
                                   encoding="utf-8", errors="replace", timeout=180).strip()


def _clean(repo):
    if _git(repo, "status", "--porcelain", "--untracked-files=normal"):
        raise UpdateError("Сохраните локальные изменения / Please commit local changes before updating")


def install_release(repo: Path, release: github.Offer, manager: str) -> None:
    from filelock import FileLock, Timeout

    if (manager not in MANAGED or not release.asset or release.asset.target != TARGET
            or repo.name != "repo" or not (repo / ".git").is_dir()):
        raise UpdateError("Требуется установка TUI / Expected a managed TUI checkout")
    try:
        with FileLock(str(repo.parent / "update.lock"), timeout=0):
            _clean(repo)
            old = _git(repo, "rev-parse", "HEAD")
            branch = _git(repo, "branch", "--show-current")
            _git(repo, "fetch", "--quiet", "--no-tags", "--depth=1", GITHUB, f"refs/tags/{release.asset.tag}")
            if _git(repo, "rev-parse", "FETCH_HEAD^{commit}") != release.commit:
                raise UpdateError("Не совпал подписанный коммит / Signed commit mismatch")
            _clean(repo)
            _git(repo, "checkout", "--quiet", "--no-overwrite-ignore", "--detach", release.commit)
            try:
                env = {**os.environ, "GIGAAM_VERIFIED_COMMIT": release.commit, "GIGAAM_HOME": str(repo.parent)}
                if manager == "npm":
                    args = ["node", str(repo / "distribution/npm/gigaam-tui/bin/gigaam.js"), "--rebuild-verified"]
                else:
                    args = ["bash", str(repo / "scripts/install_tui.sh"), "--prefix", str(repo.parent),
                            "--no-path", "--no-skill"]
                subprocess.run(args, cwd=repo, env=env, stdin=subprocess.DEVNULL, check=True)
            except BaseException:
                # На диске остаётся предыдущий исходный код. Никаких reset --hard и git clean.
                _git(repo, "checkout", "--quiet", "--no-overwrite-ignore", branch or old)
                raise
            # Имя нужно только для отображения в --version. Не перемещаем существующий тег.
            if not _git(repo, "tag", "--list", release.asset.tag):
                _git(repo, "tag", release.asset.tag, release.commit)
    except Timeout as exc:
        raise UpdateError("Идёт другое обновление / Another update is in progress") from exc
    except (OSError, subprocess.SubprocessError) as exc:
        raise UpdateError("Проверьте вывод Git и сборки / Check Git and build output") from exc


def _models(args):
    from src.services.model_library import run_models

    request = {"command": "model_list"}
    if args.model_dir:
        request = {"command": "model_directory", "directory": str(Path(args.model_dir).expanduser().resolve())}
    if args.download_model:
        request = {"command": "model_download", "id": args.download_model}

    def progress(event):
        if not args.json and event["detail"]:
            print(f'[{event["done"] + 1}/{event["total"]}] {event["detail"]}', file=sys.stderr)

    result = run_models(request, progress)
    if args.json:
        print(json.dumps(result, ensure_ascii=False))
    else:
        print(result["directory"] or "System cache")
        for model in result["models"]:
            print(f'{model["id"]:32s} {model["state"]:10s} {model["title"]}')
    return 0


def main(argv=None, *, manager="source") -> int:
    parser = argparse.ArgumentParser(prog="gigaam")
    group = parser.add_mutually_exclusive_group(required=True)
    for name in ("--check-update", "--update", "--download-update", "--startup", "--models"):
        group.add_argument(name, action="store_true")
    group.add_argument("--update-mode", choices=["manual", "notify", "install"])
    group.add_argument("--model-dir")
    group.add_argument("--download-model")
    parser.add_argument("--ref", help="vMAJOR.MINOR.PATCH")
    parser.add_argument("--startup-mode", choices=["install", "notify"], help=argparse.SUPPRESS)
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args(argv)
    try:
        if args.models or args.model_dir is not None or args.download_model is not None:
            return _models(args)
        directory = Path(os.environ.get("GIGAAM_CONFIG_DIR") or default_config_dir()) / "updates"
        folder = directory / ("cli" if manager == "source" else "tui")
        settings = str(folder / "settings.json")
        prefs = load_json(settings, {})
        if not isinstance(prefs, dict):
            prefs = {}
        if args.update_mode:
            if manager not in MANAGED and args.update_mode == "install":
                raise UpdateError("Установка управляется извне / Externally managed installation")
            save_json_atomic(settings, {**prefs, "mode": args.update_mode, "attempt": 0})
            print(args.update_mode)
            return 0
        mode = prefs.get("mode", "manual")
        if args.startup and args.startup_mode and mode != args.startup_mode:
            return 0
        now, previous = int(time.time()), prefs.get("attempt")
        if args.startup and (mode not in ("notify", "install") or
                             (type(previous) is int and 0 <= now - previous < 86400)):
            return 0
        requested = args.ref.removeprefix("v") if args.ref is not None else None
        if requested is not None:
            version_key(requested)
        if not requested:
            save_json_atomic(settings, {**prefs, "attempt": now})
        release = github.check(TARGET, __version__, requested)
        if not requested:
            prior = prefs.get("latest")
            if prior and version_key(prior) > version_key(release.latest):
                raise UpdateError("Каталог устарел / Stale release catalog")
            save_json_atomic(settings, {**prefs, "attempt": now, "latest": release.latest})
        info = {"current": __version__, "latest": release.latest, "available": bool(release.asset)}
        if not release.asset:
            if not args.startup:
                print(json.dumps(info) if args.json else f"GigaAM {__version__} · GitHub v{release.latest} · up to date")
            return 0
        install = args.update or (args.startup and mode == "install")
        if install and manager in MANAGED:
            install_release(ROOT, release, manager)
            info["installed"] = release.latest
        elif install and manager == "brew":
            raise UpdateError("Homebrew: brew upgrade --fetch-HEAD gigaam-tui")
        elif args.download_update or install:
            # Никогда не заменяем рабочую копию разработчика или запущенный сервер.
            info["archive"] = str(github.download(release.asset, folder))
        if args.json:
            if args.check_update and release.notes.strip():
                info["notes"] = release.notes
            print(json.dumps(info))
        elif "archive" in info:
            print(info["archive"])
        elif "installed" in info:
            print(f'GigaAM v{info["installed"]} installed')
        else:
            hint = "gigaam --update" if manager in MANAGED else "brew upgrade --fetch-HEAD gigaam-tui"
            if manager == "source":
                hint = "python cli.py --download-update"
            print(f"GigaAM {__version__} → {release.latest} · {hint}")
            if args.check_update and release.notes.strip():
                from .terminal_notes import print_notes

                print_notes(release.notes)
        return 0
    except (UpdateError, ValueError, OSError) as exc:
        print(str(exc), file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main(manager=os.environ.get("GIGAAM_SOURCE_MANAGER", "source")))
