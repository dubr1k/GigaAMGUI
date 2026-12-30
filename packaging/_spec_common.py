"""
Единый контракт полноты сборки для портативных/CUDA спеков.

Проблема: torch/torchaudio/torchvision качаются в рантайме и на этапе заморозки
PyInstaller НЕ видит, что они импортируют. Их чистопитоновые зависимости
(Pillow и т.п.) поэтому собираются частично — отсюда класс ошибок вида
`ImportError: cannot import name 'ImageEnhance' from 'PIL'` (issue #19).

Решение: здесь перечислены пакеты, которые рантайм-torch/pyannote-семейство
импортирует, и они собираются ЦЕЛИКОМ (collect_all). Любой спек, качающий torch
в рантайме, обязан подмешать результат collect_pure_runtime_deps().

Как чинить будущий `ImportError: cannot import name X from <pkg>` в рантайм-цепочке
импорта: добавь <pkg> в PURE_RUNTIME_DEPS — НЕ перечисляй подмодули вручную в спеке.
"""

import os
import subprocess
import sys
from pathlib import Path

from PyInstaller.utils.hooks import (
    collect_all,
    collect_data_files,
    collect_dynamic_libs,
    get_all_package_paths,
)

#: Тег релиза показывается в About; macOS требует числовой маркетинговый
#: номер и не более трёх компонентов в CFBundleVersion.
APP_VERSION = "4.0.2"
APP_MARKETING_VERSION = APP_VERSION.split("-", 1)[0]
APP_BUILD_VERSION = "4.0.20"

def collect_community_runtime_files(project_root, destination="src/core/diarization"):
    """Collect the standalone Community-1 worker, installer, and requirements."""
    root = Path(project_root)
    return [
        (str(root / "src/core/diarization/community_worker.py"), destination),
        (str(root / "src/core/diarization/install_community_runtime.py"), destination),
        (str(root / "requirements-community.txt"), destination),
    ]



def collect_tinyasr_runtime(project_root):
    """Обе pinned библиотеки обязательны, включая исходники и лицензии."""
    root = Path(project_root)
    native = root / "build" / "tinyasr" / "native"
    prefix, suffix = ("", ".dll") if sys.platform == "win32" else (
        ("lib", ".dylib") if sys.platform == "darwin" else ("lib", ".so")
    )
    binaries = []
    for crate in ("tinyasr", "tinylid"):
        path = Path(os.environ.get(f"GIGAAM_{crate.upper()}_LIBRARY") or native / f"{prefix}{crate}{suffix}")
        if path.name != f"{prefix}{crate}{suffix}":
            raise SystemExit(f"TinyASR runtime file must be named {prefix}{crate}{suffix}: {path}")
        binaries.append((str(path), "native"))
    datas = [
        (str(root / "LICENSE"), "licenses"),
        (str(root / "licenses" / "TinyASR-GPL-3.0.txt"), "licenses"),
        (str(root / "licenses" / "TinyASR-Apache-2.0.txt"), "licenses"),
        (str(root / "licenses" / "TinyASR-distribution.md"), "licenses"),
        (str(root / "licenses" / "Silero-VAD-MIT.txt"), "licenses"),
        (str(root / "licenses" / "Whisper-MIT.txt"), "licenses"),
        (str(root / "packaging" / "tinyasr" / "build.py"), "licenses/tinyasr"),
        *((str(native / f"{crate}-source.tar.gz"), "licenses/tinyasr")
          for crate in ("tinyasr", "tinylid")),
    ]
    for path, _destination in binaries + datas:
        if not Path(path).is_file() or Path(path).stat().st_size == 0:
            raise SystemExit(f"TinyASR runtime/source missing: {path}; run packaging/tinyasr/build.py")
    return datas, binaries


# Пакеты, которые импортирует рантайм-torchvision/pyannote, но не видит
# замороженный анализ. Собираем целиком.
PURE_RUNTIME_DEPS = ["PIL", "asteroid_filterbanks"]


#: Куда кладём libportaudio для Linux-сборки. Читается из
#: ``src/live/capture/linux.py`` — менять только вместе с ним.
BUNDLED_PORTAUDIO_RELPATH = "_portaudio/libportaudio.so.2"


def collect_linux_portaudio():
    """Вшивает системный ``libportaudio.so.2`` в Linux-сборку.

    Linux-колесо sounddevice — чистопитоновое: в отличие от macOS/Windows оно НЕ
    содержит ``_sounddevice_data/portaudio-binaries``, а загрузчик ищет библиотеку
    через ``ctypes.util.find_library`` и на Linux не имеет запасного пути. Поэтому
    саму библиотеку кладём в бандл сами, а ``src/live/capture/linux.py`` при старте
    из бандла подставляет sounddevice этот путь (issue #47).
    """
    soname = Path(BUNDLED_PORTAUDIO_RELPATH).name
    # Respect the build process's library search path (e.g. extracted packages
    # on an isolated runner), never an empty entry or the working directory.
    candidates = [
        str(Path(directory) / soname)
        for directory in os.environ.get("LD_LIBRARY_PATH", "").split(os.pathsep)
        if Path(directory).is_absolute()
    ]

    for ldconfig in ("/sbin/ldconfig", "/usr/sbin/ldconfig", "ldconfig"):
        try:
            listing = subprocess.run(
                [ldconfig, "-p"], capture_output=True, text=True, check=False
            ).stdout
        except OSError:
            continue
        for line in listing.splitlines():
            name, _, path = line.strip().partition(" => ")
            if name.split(" ", maxsplit=1)[0] == soname and path:
                candidates.append(path)
        break

    candidates += [
        str(path)
        for pattern in (f"/usr/lib/*/{soname}", f"/usr/lib/{soname}", f"/lib/*/{soname}")
        for path in sorted(Path("/").glob(pattern.lstrip("/")))
    ]

    for candidate in candidates:
        if Path(candidate).is_file():
            return [(candidate, str(Path(BUNDLED_PORTAUDIO_RELPATH).parent))]

    print(f"[skip] {soname} not found on the build host: Linux live capture will need the system package")
    return []


def collect_live_capture_deps():
    """Collect optional native live-capture packages for target platform."""
    if sys.platform.startswith("win"):
        packages = ("pyaudiowpatch",)
    elif sys.platform == "darwin":
        # ``_sounddevice`` — cffi-обвязка, ``_sounddevice_data`` — отдельный
        # top-level пакет с libportaudio.dylib, который collect_all('sounddevice')
        # не видит; без него замороженный импорт sounddevice падает.
        packages = (
            "sounddevice",
            "_sounddevice",
            "_sounddevice_data",
            "AVFoundation",
            "CoreMedia",
            "ScreenCaptureKit",
        )
    elif sys.platform.startswith("linux"):
        packages = ("sounddevice", "_sounddevice")
    else:
        packages = ()

    datas, binaries, hiddenimports = [], [], []
    for package in packages:
        try:
            package_data, package_binaries, package_hiddenimports = collect_all(package)
        except Exception as exc:
            print(f"[skip] optional live capture package {package}: {exc}")
            continue
        datas += package_data
        binaries += package_binaries
        hiddenimports += package_hiddenimports

    if sys.platform.startswith("linux"):
        binaries += collect_linux_portaudio()
    return datas, binaries, hiddenimports


def collect_static_package(package):
    """Собирает пакет и его подмодули без выполнения ``package.__init__``.

    ``collect_all('pyannote.audio')`` вызывает пакет в изолированном процессе.
    pyannote.audio 3.1.1 при NumPy 2.x падает там на удалённом ``np.NaN``, после
    чего PyInstaller молча возвращает пустой hiddenimports. Статический обход
    сохраняет полный граф модулей и позволяет анализатору увидеть их импорты.
    """
    datas = collect_data_files(package, include_py_files=True)
    binaries = collect_dynamic_libs(package)
    hiddenimports = set()

    for package_path in get_all_package_paths(package):
        root = Path(package_path)
        for source in root.rglob("*.py"):
            relative = source.relative_to(root)
            parts = list(relative.parts)
            if parts[-1] == "__init__.py":
                parts.pop()
            else:
                parts[-1] = source.stem
            if any(not part.isidentifier() for part in parts):
                continue
            hiddenimports.add(".".join((package, *parts)) if parts else package)

    if not hiddenimports:
        raise RuntimeError(f"Не найдены Python-модули обязательного пакета {package}")

    return datas, binaries, sorted(hiddenimports)


def collect_pure_runtime_deps():
    """Возвращает (datas, binaries, hiddenimports) для PURE_RUNTIME_DEPS целиком."""
    # SciPy's Cython extensions import this binary module at runtime; PyInstaller
    # 6.11 cannot see that dependency while analysing the extensions.
    datas, binaries, hiddenimports = [], [], ["scipy._cyutility"]
    for pkg in PURE_RUNTIME_DEPS:
        try:
            d, b, h = collect_all(pkg)
        except Exception as e:  # обязательная зависимость отсутствует/сломана
            raise RuntimeError(
                f"Не удалось собрать обязательную runtime-зависимость {pkg}: {e}"
            ) from e
        datas += d
        binaries += b
        hiddenimports += h
    return datas, binaries, hiddenimports


def collect_required(package):
    """collect_all() для пакета, без которого бандл неработоспособен.

    Спеки собирали всё через safe_collect(), который при ошибке печатал
    `[skip]` и возвращал пустые списки: сборка зеленела, а у пользователя
    падал импорт (тот же класс ошибок, что #19). Пустой результат тоже
    ошибка — collect_all() не бросает исключение для неустановленного пакета.
    """
    try:
        datas, binaries, hiddenimports = collect_all(package)
    except Exception as exc:
        raise SystemExit(f"Не удалось собрать обязательный пакет {package}: {exc}") from exc
    if not (datas or binaries or hiddenimports):
        raise SystemExit(f"Обязательный пакет {package} собрался пустым — он не установлен в окружении сборки?")
    return datas, binaries, hiddenimports


def collect_optional(package):
    """collect_all() для необязательного пакета: отсутствие — не ошибка."""
    try:
        return collect_all(package)
    except Exception as exc:
        print(f"[skip] {package}: {exc}")
        return [], [], []


def collect_onnx_runtime_deps():
    """Собирает Python-код, model metadata/data и native-библиотеки ONNX runtime."""
    from PyInstaller.utils.hooks import copy_metadata

    datas, binaries, hiddenimports = [], [], []
    for package in ("onnx_asr", "onnxruntime"):
        try:
            d, b, h = collect_all(package)
        except Exception as exc:
            raise RuntimeError(
                f"Не удалось собрать обязательную ONNX-зависимость {package}: {exc}"
            ) from exc
        datas += d
        binaries += b
        hiddenimports += h
    datas += copy_metadata("onnx-asr")
    return datas, binaries, hiddenimports


def windows_conda_extra_binaries(dll_names=("_lzma.pyd", "_bz2.pyd", "_sqlite3.pyd")):
    """DLL стандартной библиотеки conda-окружения, которые PyInstaller не видит сам.

    Раньше пути были прописаны под одну машину (C:\\Users\\<имя>\\miniconda3\\…),
    и на любой другой спеки собирались без них, а project_root рядом указывал на
    чужой диск. Берём активное окружение сборки (sys.prefix) и корень conda
    (на два уровня выше envs/<имя>): на исходной машине это те же самые пути.
    """
    prefix = Path(sys.prefix)
    found = [
        (str(prefix / "DLLs" / name), ".")
        for name in dll_names
        if (prefix / "DLLs" / name).exists()
    ]
    # liblzma.dll нужна _lzma.pyd, но обычно лежит только в корне conda.
    roots = [prefix]
    if prefix.parent.name.lower() == "envs":
        roots.append(prefix.parent.parent)
    for root in roots:
        liblzma = root / "Library" / "bin" / "liblzma.dll"
        if liblzma.exists():
            found.append((str(liblzma), "."))
            break
    return found


def editable_package_roots(packages):
    """Каталоги, через которые анализ PyInstaller увидит пакеты из `pip install -e`.

    PEP 660 editable-установка (так ставит gigaam строка `-e git+…` в
    requirements.txt) кладёт в site-packages не путь, а import-finder.
    Python пакет находит, а modulegraph PyInstaller ищет модули только по путям:
    он пишет «ERROR: Hidden import 'gigaam.model' not found» и продолжает, и
    локальные сборки уходили без кода модели, хотя в CI (обычная установка)
    всё было на месте. Корень такого пакета надо явно добавить в pathex.
    """
    import importlib.machinery
    import importlib.util

    roots = []
    for name in packages:
        spec = importlib.util.find_spec(name)
        if spec is None or not spec.origin or spec.origin == "namespace":
            continue
        if importlib.machinery.PathFinder.find_spec(name, sys.path) is not None:
            continue  # и так виден по путям (обычная установка)
        root = str(Path(spec.origin).resolve().parent.parent)
        if root not in roots:
            roots.append(root)
    return roots
