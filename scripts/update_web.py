"""Разовое обновление Compose с хоста. Веб-панели не нужен доступ к Docker."""
from __future__ import annotations

import argparse
import contextlib
import hashlib
import json
import os
import re
import subprocess
import sys
import tarfile
import tempfile
from pathlib import Path, PurePosixPath

if __name__ == "__main__":
    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from src.services.updates import github
from src.services.updates.catalog import Target, UpdateError, version_key

ROOT = Path(__file__).resolve().parents[1]
SERVICE = "gigaam-web"
SOURCE = Target("source", "any", "any")


def unpack(path: Path, directory: Path, version: str) -> Path:
    """Распаковываем только обычные файлы подписанного git archive."""
    directory.mkdir(mode=0o700)
    with tarfile.open(path, "r:gz") as archive:
        for member in archive:
            parts = PurePosixPath(member.name).parts
            if (not parts or parts[0] != "GigaAMGUI" or ".." in parts or "\\" in member.name
                    or ":" in member.name or not (member.isfile() or member.isdir())):
                raise UpdateError("Недопустимый путь в архиве исходников")
            archive.extract(member, directory, filter="data")
    root = directory / "GigaAMGUI"
    release = (root / "src/__init__.py").read_text(encoding="utf-8")
    if not (root / "Dockerfile").is_file() or not re.search(
            rf"""(?m)^__version__\s*=\s*['"]{re.escape(version)}['"]\s*$""", release):
        raise UpdateError("Версия архива не совпадает с версией релиза")
    return root


class Compose:
    def __init__(self, root: Path):
        self.root = root
        self.command = ["docker", "compose", "--project-directory", str(root)]
        files = [root / "docker-compose.yml"]
        override = root / "docker-compose.override.yml"
        if override.exists():
            files.append(override)
        if os.environ.get("COMPOSE_FILE"):
            files = [root / name for name in os.environ["COMPOSE_FILE"].split(os.pathsep)]
        for file in files:
            self.command.extend(["-f", str(file)])

    def _output(self, args):
        return subprocess.check_output(args, cwd=self.root, text=True, timeout=30).strip()

    def current(self):
        return json.loads(self._output([*self.command, "exec", "-T", SERVICE, "curl", "-fsS",
                                        "--max-time", "10", "http://127.0.0.1:8000/health"]))

    def image(self):
        container = self._output([*self.command, "ps", "-q", SERVICE])
        if not re.fullmatch("[0-9a-f]{12,64}", container):
            raise UpdateError("Нужен один работающий контейнер gigaam-web")
        value = self._output(["docker", "inspect", "-f", "{{.Image}} {{.Config.Image}}", container])
        image, target = value.split()
        if (not re.fullmatch("sha256:[0-9a-f]{64}", image) or "@" in target
                or target.startswith(("-", "sha256:"))):
            raise UpdateError("Автозамена закреплённого образа отключена")
        return image, target

    def build(self, source: Path, tag: str):
        # Сохраняем настройки хоста и аргументы сборки. Не подмешиваем файлы
        # рабочей копии хоста в загруженные исходники.
        override = source.parent / "build.json"
        override.write_text(json.dumps({"services": {SERVICE: {
            "build": {"context": str(source), "dockerfile": "Dockerfile"}, "image": tag,
        }}}), encoding="utf-8")
        subprocess.run([*self.command, "-f", str(override), "build", SERVICE], cwd=self.root, check=True)

    @contextlib.contextmanager
    def pause_requests(self):
        container = self._output([*self.command, "ps", "-q", SERVICE])
        if not re.fullmatch("[0-9a-f]{12,64}", container):
            raise UpdateError("Не удалось определить контейнер")
        # Команды адресованы старому контейнеру, даже если его успели заменить.
        command = ["docker", "exec", container]
        marker = "/tmp/gigaam-updating"
        self._output([*command, "touch", marker])
        try:
            yield
        finally:
            with contextlib.suppress(subprocess.SubprocessError):
                subprocess.run([*command, "rm", "-f", marker], stderr=subprocess.DEVNULL, timeout=10)

    def activate(self, image: str, target: str):
        subprocess.run(["docker", "image", "tag", image, target], cwd=self.root, check=True)
        subprocess.run([*self.command, "up", "-d", "--no-deps", "--no-build", "--pull", "never",
                        "--wait", "--wait-timeout", "300", SERVICE], cwd=self.root, check=True)


def idle(status):
    if status.get("active_tasks") != 0 or status.get("active_requests", 0) != 0 or not status.get("model_loaded"):
        raise UpdateError("Сервер занят или ещё не готов. Установка отложена.")


def apply(host: Compose, *, check_only=False, scheduled=False):
    status = host.current()
    version = status["version"]
    version_key(version)
    offer = github.check(SOURCE, version)
    print(f"GigaAM Web {version} · GitHub v{offer.latest}")
    if not offer.asset or check_only:
        return
    if offer.asset.target != SOURCE or version_key(offer.latest) <= version_key(version):
        raise UpdateError("Для этого сервера обновление неприменимо")
    if scheduled and not status.get("update_guard"):
        raise UpdateError("Плановое обновление требует защиту от новых запросов (GIGAAM_UPDATE_GUARD=1).")
    idle(status)
    image, target = host.image()
    # Отдельная метка на время сборки не меняет образ работающего сервиса.
    tag = "gigaam-web-local:" + offer.asset.sha256[:24]
    with tempfile.TemporaryDirectory(prefix="gigaam-web-") as work:
        source = github.download(offer.asset, Path(work))
        host.build(unpack(source, Path(work) / "build", offer.latest), tag)
    guard = host.pause_requests() if status.get("update_guard") else contextlib.nullcontext()
    with guard:
        _deploy(host, version, offer.latest, image, target, tag)
    print(f"Установлена версия {offer.latest}")


def _deploy(host: Compose, version: str, latest: str, image: str, target: str, tag: str):
    status = host.current()
    idle(status)
    if status["version"] != version or host.image() != (image, target):
        raise UpdateError("За время сборки изменился работающий сервер")
    try:
        host.activate(tag, target)
        current = host.current()
        if current["version"] != latest or not current["model_loaded"]:
            raise UpdateError("Сервер не подтвердил запуск новой версии")
    except (OSError, ValueError, KeyError, subprocess.SubprocessError, UpdateError):
        # Возвращаем ссылку на существующий образ. Не копируем образ и тома.
        host.activate(image, target)
        raise


def main():
    from filelock import FileLock, Timeout

    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--apply", action="store_true", help="применить доступное обновление")
    mode.add_argument("--scheduled", action="store_true", help="обновиться по расписанию только с защитой запросов")
    args = parser.parse_args()
    key = hashlib.sha256(os.fsencode(ROOT)).hexdigest()[:16]
    lock = Path.home() / ".cache/gigaam" / f"web-{key}.lock"
    try:
        lock.parent.mkdir(parents=True, exist_ok=True)
        with FileLock(str(lock), timeout=0):
            apply(Compose(ROOT), check_only=not (args.apply or args.scheduled), scheduled=args.scheduled)
    except Timeout:
        parser.exit(1, "Обновление сервера уже запущено\n")
    except (OSError, ValueError, KeyError, subprocess.SubprocessError, tarfile.TarError, UpdateError) as exc:
        parser.exit(1, f"Не удалось обновить веб-сервер. {exc}\n")


if __name__ == "__main__":
    main()
