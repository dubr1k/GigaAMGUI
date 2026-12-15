"""Install Community-1 separately and publish only complete environments."""

from __future__ import annotations

import os
import platform
import shlex
import shutil
import signal
import subprocess
import sys
import tempfile
from pathlib import Path

from filelock import FileLock, Timeout

from ...utils.atomic_json import load_json, save_json_atomic
from ...utils.runtime_manager import base_dir, detect_recommended_variant, get_selected_variant
from ..model_preparation import PreparationCancelled, PreparationState

_INSTALLER = Path(__file__).with_name("install_community_runtime.py")


def _runtime_root() -> Path:
    return base_dir() / "community-1"


def _venv_python(root: Path) -> Path:
    return root / ("Scripts/python.exe" if sys.platform == "win32" else "bin/python")


def runtime_python() -> Path:
    override = os.environ.get("GIGAAM_COMMUNITY_PYTHON")
    if override:
        return Path(override).expanduser()
    root = _runtime_root()
    marker = load_json(str(root / "current.json"), {})
    name = marker.get("directory") if isinstance(marker, dict) else None
    if isinstance(name, str) and name.startswith("install-") and Path(name).name == name:
        candidate = _venv_python(root / "versions" / name)
        if candidate.is_file():
            return candidate
    return _venv_python(root)


def install_hint(cuda_variant: str | None = None) -> str:
    # The managed root contains versions/ and current.json; it is not an
    # empty venv target and the installer rightly refuses to overwrite it.
    target = _runtime_root() / (f"manual-{cuda_variant}" if cuda_variant else "manual")
    args = ["py", "-3.11", str(_INSTALLER)] if sys.platform == "win32" else ["python3", str(_INSTALLER)]
    if cuda_variant:
        args.extend(["--torch-variant", cuda_variant])
    args.append(str(target))
    command = subprocess.list2cmdline(args) if sys.platform == "win32" else shlex.join(args)
    if os.environ.get("GIGAAM_COMMUNITY_PYTHON"):
        from ...config import user_env_path

        selection = (
            "GIGAAM_COMMUNITY_PYTHON сейчас задана в среде приложения: указанное пользователем "
            "окружение не изменяется автоматически. Чтобы использовать автоматическую установку, "
            f"удалите эту переменную из {user_env_path()}, других файлов .env и системного окружения, "
            "затем полностью перезапустите приложение и запускающую его оболочку."
        )
    else:
        selection = (
            "GIGAAM_COMMUNITY_PYTHON сейчас не задана в среде приложения; "
            "выбирается автоматически управляемое окружение."
        )
    selection += (
        f"\nПосле ручной установки задайте GIGAAM_COMMUNITY_PYTHON={_venv_python(target)} "
        "и перезапустите приложение."
    )
    return (
        "Установите отдельный Community-1 runtime (Python 3.10–3.13, рекомендуется 3.11):\n"
        f"{command}\n{selection}"
    )


def isolated_environment() -> dict[str, str]:
    env = os.environ.copy()
    for key in ("HF_TOKEN", "HUGGING_FACE_HUB_TOKEN", "PYTHONPATH", "PYTHONHOME", "_MEIPASS2"):
        env.pop(key, None)
    # A frozen app's library search paths are for its embedded Python, not this venv.
    if getattr(sys, "frozen", False):
        for key in ("LD_LIBRARY_PATH", "DYLD_LIBRARY_PATH"):
            original = env.pop(f"{key}_ORIG", None)
            if original is None:
                env.pop(key, None)
            else:
                env[key] = original
    return env


def _bootstrap_python(cancel_check) -> str | None:
    if not getattr(sys, "frozen", False) and (3, 10) <= sys.version_info[:2] <= (3, 13):
        return sys.executable
    search_path = os.environ.get("PATH", "")
    if sys.platform == "win32":
        # Python 3.11's shutil.which prepends the current directory on Windows,
        # even with path= supplied. Never run an executable from an implicit or
        # relative PATH entry when probing a frozen application.
        directories = [
            entry for entry in search_path.split(os.pathsep)
            if os.path.isabs(entry) and (os.name != "nt" or os.path.splitdrive(entry)[0])
        ]

        def find_python(name: str) -> str | None:
            for directory in directories:
                candidate = os.path.join(directory, f"{name}.exe")
                if os.path.isfile(candidate):
                    return candidate
            return None

        launcher = find_python("py")
        if launcher:
            for version in ("3.11", "3.12", "3.10", "3.13"):
                if cancel_check():
                    raise PreparationCancelled("Установка Community-1 отменена")
                try:
                    result = subprocess.run(
                        [launcher, f"-{version}", "-I", "-c", "import sys; print(sys.executable)"],
                        stdin=subprocess.DEVNULL,
                        stdout=subprocess.PIPE,
                        stderr=subprocess.DEVNULL,
                        text=True,
                        env=isolated_environment(),
                        timeout=3,
                        check=False,
                    )
                except (OSError, subprocess.TimeoutExpired):
                    continue
                if result.returncode == 0 and result.stdout.strip():
                    return result.stdout.strip()
    else:
        search_path = os.pathsep.join(filter(None, (search_path, "/opt/homebrew/bin", "/usr/local/bin")))

        def find_python(name: str) -> str | None:
            return shutil.which(name, path=search_path)
    names = ("python3.11", "python3.12", "python3.10", "python3.13", "python3", "python")
    seen = set()
    for name in names:
        if cancel_check():
            raise PreparationCancelled("Установка Community-1 отменена")
        python = find_python(name)
        if not python or python in seen:
            continue
        seen.add(python)
        try:
            result = subprocess.run(
                [python, "-I", "-c", "import sys; sys.exit(not ((3, 10) <= sys.version_info[:2] <= (3, 13)))"],
                stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                env=isolated_environment(),
                timeout=3,
                check=False,
            )
        except (OSError, subprocess.TimeoutExpired):
            continue
        if result.returncode == 0:
            return python
    return None


def _terminate_install(process: subprocess.Popen) -> None:
    if process.poll() is not None:
        return
    if os.name == "posix":
        try:
            os.killpg(process.pid, signal.SIGTERM)
        except ProcessLookupError:
            pass
    elif sys.platform == "win32":
        try:
            subprocess.run(
                ["taskkill", "/PID", str(process.pid), "/T", "/F"],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                check=False,
            )
        except OSError:
            process.terminate()
    else:
        process.terminate()
    try:
        process.wait(timeout=2)
    except subprocess.TimeoutExpired:
        if os.name == "posix":
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
        else:
            process.kill()
        process.wait()


def _managed_runtime_usable(python: Path) -> bool:
    """Reject incomplete managed environments without modifying them."""
    if not python.is_file():
        return False
    try:
        result = subprocess.run(
            [str(python), "-I", "-c",
             "import importlib.metadata as m, importlib.util as u, sys; "
             "sys.exit(m.version('pyannote.audio') != '4.0.7' or "
             "any(u.find_spec(name) is None for name in ('soundfile', 'torch', 'pyannote.audio')))"],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            env=isolated_environment(),
            timeout=15,
            check=False,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    except (OSError, subprocess.TimeoutExpired):
        return False
    return result.returncode == 0


def _windows_cuda_variant(device: str = "auto") -> str | None:
    """Use a compatible torch 2.8 wheel for the selected/detected NVIDIA GPU."""
    if sys.platform != "win32" or platform.machine().lower() not in ("amd64", "x86_64"):
        return None
    if device in ("cpu", "mps"):
        return None
    selected = get_selected_variant()
    if selected is None or (device.startswith("cuda") and selected == "cpu"):
        selected = detect_recommended_variant()
    return {"cu124": "cu126", "cu128": "cu128"}.get(selected) or (
        "cu126" if device.startswith("cuda") else None
    )


def device_install_hint(device: str, *, cuda_only: bool = False) -> str:
    """For a manual runtime, recommend the same build as the automatic installer."""
    variant = _windows_cuda_variant(device)
    if cuda_only and variant is None:
        return ""
    return install_hint(variant)


def _managed_cuda_build(python: Path, variant: str) -> bool:
    try:
        result = subprocess.run(
            [str(python), "-I", "-c",
             "import importlib.metadata as m, sys; "
             f"sys.exit(not m.version('torch').lower().endswith('+{variant}'))"],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            env=isolated_environment(),
            timeout=15,
            check=False,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    except (OSError, subprocess.TimeoutExpired):
        return False
    return result.returncode == 0


def _managed_runtime_matches(python: Path, cuda_variant: str | None) -> bool:
    return _managed_runtime_usable(python) and (
        cuda_variant is None or _managed_cuda_build(python, cuda_variant)
    )


def ensure_runtime(report, cancel_check, *, device: str = "auto") -> Path:
    python = runtime_python()
    if os.environ.get("GIGAAM_COMMUNITY_PYTHON"):
        if python.is_file():
            return python
        raise RuntimeError(f"Community-1 runtime не найден: {python}\n{device_install_hint(device)}")
    cuda_variant = _windows_cuda_variant(device)
    if _managed_runtime_matches(python, cuda_variant):
        return python
    if sys.platform == "darwin" and platform.machine().lower() in ("x86_64", "amd64"):
        raise RuntimeError(
            "Автоматическая установка Community-1 на Intel macOS не поддерживается: "
            "для закреплённого PyTorch 2.8 нет готового x86_64 macOS wheel. "
            "Используйте другой движок диаризации или укажите проверенный совместимый "
            "интерпретатор через GIGAAM_COMMUNITY_PYTHON."
        )
    if not _INSTALLER.is_file():
        raise RuntimeError("Установщик Community-1 отсутствует в приложении; переустановите сборку.")

    root = _runtime_root()
    root.mkdir(parents=True, exist_ok=True)
    lock = FileLock(str(root / ".install.lock"))
    while True:
        if cancel_check():
            raise PreparationCancelled("Установка Community-1 отменена")
        try:
            lock.acquire(timeout=0.2)
            break
        except Timeout:
            continue
    try:
        python = runtime_python()
        if _managed_runtime_matches(python, cuda_variant):
            return python
        bootstrap = _bootstrap_python(cancel_check)
        if not bootstrap:
            raise RuntimeError("Не найден Python 3.10–3.13 для установки Community-1.\n" + install_hint(cuda_variant))

        report(
            PreparationState.DOWNLOADING,
            message="Установка отдельного runtime Community-1; требуются интернет и свободное место",
        )
        versions = root / "versions"
        versions.mkdir(parents=True, exist_ok=True)
        target = Path(tempfile.mkdtemp(prefix="install-", dir=versions))
        published = False
        process = None
        try:
            env = isolated_environment()
            command = [bootstrap, "-I", str(_INSTALLER)]
            if cuda_variant:
                command.extend(["--torch-variant", cuda_variant])
            command.append(str(target))
            process = subprocess.Popen(
                command,
                stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                env=env,
                start_new_session=os.name == "posix",
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            )
            while True:
                if cancel_check():
                    _terminate_install(process)
                    raise PreparationCancelled("Установка Community-1 отменена")
                try:
                    status = process.wait(timeout=0.2)
                    break
                except subprocess.TimeoutExpired:
                    continue
            if status != 0:
                raise RuntimeError(
                    f"Не удалось установить Community-1 (код {status}). "
                    "Для подробной ошибки запустите установку вручную:\n" + install_hint(cuda_variant)
                )
            python = _venv_python(target)
            if not python.is_file():
                raise RuntimeError("Установщик Community-1 не создал интерпретатор.\n" + install_hint(cuda_variant))
            if not _managed_runtime_usable(python):
                raise RuntimeError(
                    "Проверка установленного окружения Community-1 не пройдена: "
                    "требуются pyannote.audio 4.0.7 с метаданными, torch и soundfile.\n"
                    + install_hint(cuda_variant)
                )
            if cuda_variant and not _managed_cuda_build(python, cuda_variant):
                raise RuntimeError(
                    f"Установленный runtime Community-1 не содержит PyTorch {cuda_variant}.\n"
                    + install_hint(cuda_variant)
                )
            if cancel_check():
                raise PreparationCancelled("Установка Community-1 отменена")
            save_json_atomic(str(root / "current.json"), {"directory": target.name})
            published = True
            return python
        finally:
            if process is not None and process.poll() is None:
                _terminate_install(process)
            if not published:
                shutil.rmtree(target, ignore_errors=True)
    finally:
        lock.release()
