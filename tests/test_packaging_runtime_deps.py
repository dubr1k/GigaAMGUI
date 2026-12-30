"""Регрессии полноты PyInstaller-сборок для runtime ML-зависимостей."""

import ast
from pathlib import Path

PACKAGING_DIR = Path("packaging")
COMMON_SPEC = PACKAGING_DIR / "_spec_common.py"
ACTIVE_SPECS = [
    PACKAGING_DIR / "gigaam_app.spec",
    PACKAGING_DIR / "gigaam_app_portable.spec",
    PACKAGING_DIR / "gigaam_app_mac.spec",
]


def test_default_requirements_pin_onnx_asr_without_conflicting_ort_packages():
    text = Path("requirements.txt").read_text(encoding="utf-8")
    assert "onnx-asr==0.12.0" in text
    assert "onnxruntime==1.23.2" in text
    assert "onnxruntime-gpu" not in text


def _requirement_lines(path: str) -> list[str]:
    text = Path(path).read_text(encoding="utf-8")
    return [
        line.strip()
        for line in text.splitlines()
        if line.strip() and not line.lstrip().startswith("#")
    ]


def test_gpu_onnx_requirements_select_only_gpu_distribution():
    requirements = _requirement_lines("requirements-onnx-gpu.txt")

    assert "onnxruntime-gpu==1.23.2" in requirements
    assert not any(line.startswith("onnxruntime==") for line in requirements)


def test_gpu_onnx_requirements_warn_about_cpu_wheel_reinstall():
    """Пин gigaam на CPU-колесо возвращает CPU-провайдер молча — это должно быть в файле."""
    text = Path("requirements-onnx-gpu.txt").read_text(encoding="utf-8")

    assert "gigaam" in text
    assert "get_available_providers" in text


def test_portable_ci_replaces_cpu_ort_with_gpu_distribution_on_windows_linux():
    text = Path(".github/workflows/build.yml").read_text(encoding="utf-8")

    assert "Install GPU ONNX Runtime (Windows/Linux)" in text
    assert "runner.os != 'macOS'" in text
    uninstall_at = text.find("pip uninstall -y onnxruntime onnxruntime-gpu")
    install_at = text.find("pip install --no-cache-dir -r requirements-onnx-gpu.txt")
    verify_at = text.find("onnxruntime.preload_dlls")
    assert -1 not in {uninstall_at, install_at, verify_at}
    assert uninstall_at < install_at < verify_at


def test_portable_ci_keeps_cpu_ort_on_macos():
    text = Path(".github/workflows/build.yml").read_text(encoding="utf-8")

    assert "Verify macOS CoreML ONNX Runtime" in text
    assert "CoreMLExecutionProvider" in text


def test_docker_removes_cpu_ort_before_installing_gpu_distribution():
    """gigaam тянет onnxruntime==1.23.* сам, поэтому фильтра requirements мало."""
    text = Path("Dockerfile").read_text(encoding="utf-8")

    uninstall_at = text.find("pip uninstall -y onnxruntime")
    install_at = text.find("pip install --no-cache-dir onnxruntime-gpu")

    assert uninstall_at != -1
    assert install_at != -1
    assert uninstall_at < install_at


def test_common_runtime_contract_collects_asteroid_filterbanks():
    text = COMMON_SPEC.read_text(encoding="utf-8")

    assert '"asteroid_filterbanks"' in text
    assert "collect_all(pkg)" in text
    assert "raise RuntimeError" in text


def test_active_specs_collect_pyannote_submodules_without_importing_package():
    for spec in ACTIVE_SPECS:
        text = spec.read_text(encoding="utf-8")

        assert "collect_static_package" in text, spec
        assert "collect_static_package('pyannote.audio')" in text or (
            'package == "pyannote.audio"' in text
        ), spec


def test_active_specs_collect_onnx_asr_code_data_and_runtime_binaries():
    common = COMMON_SPEC.read_text(encoding="utf-8")
    assert "collect_onnx_runtime_deps" in common
    assert '("onnx_asr", "onnxruntime")' in common
    assert "collect_all(package)" in common

    for spec in ACTIVE_SPECS:
        text = spec.read_text(encoding="utf-8")
        assert "collect_onnx_runtime_deps" in text, spec
        assert "onnx_d" in text and "onnx_b" in text and "onnx_h" in text, spec


def test_docker_replaces_cpu_ort_with_gpu_distribution():
    text = Path("Dockerfile").read_text(encoding="utf-8")
    assert "onnxruntime" in text
    assert "onnxruntime-gpu==1.23.2" in text


def test_docker_installs_pinned_torch_once_before_dependency_resolution():
    """Раньше torch приезжал дважды: как зависимость и принудительной переустановкой."""
    text = Path("Dockerfile").read_text(encoding="utf-8")

    torch_at = text.find("torch==2.6.0 torchaudio==2.6.0 torchvision==0.21.0")
    gigaam_at = text.find("git clone https://github.com/salute-developers/GigaAM.git")
    requirements_at = text.find("pip install --no-cache-dir -r /tmp/req.txt")

    assert torch_at != -1
    assert gigaam_at != -1
    assert requirements_at != -1
    assert torch_at < gigaam_at
    assert torch_at < requirements_at
    assert text.count("torch==2.6.0 torchaudio==2.6.0 torchvision==0.21.0") == 1
    assert "--force-reinstall" not in text


def test_docker_asserts_pinned_torch_survives_later_installs():
    """Единственная установка работает только пока её никто не перебивает."""
    text = Path("Dockerfile").read_text(encoding="utf-8")

    assert "assert torch.__version__ == '2.6.0+cu124'" in text
    assert "assert torchaudio.__version__ == '2.6.0+cu124'" in text
    assert "assert torchvision.__version__ == '0.21.0+cu124'" in text


def test_all_specs_use_shared_runtime_dependency_contract():
    for spec in PACKAGING_DIR.glob("*.spec"):
        text = spec.read_text(encoding="utf-8")
        if "pyannote.audio" not in text:
            continue

        assert "collect_pure_runtime_deps" in text, spec
        assert "runtime_h" in text, spec


def test_all_desktop_specs_include_platform_live_capture_dependencies():
    for spec in PACKAGING_DIR.glob("gigaam_app*.spec"):
        text = spec.read_text(encoding="utf-8-sig")

        assert "collect_live_capture_deps" in text, spec
        assert "live_d" in text and "live_b" in text and "live_h" in text, spec



def test_windows_portable_build_installs_live_capture_runtime():
    workflow = Path(".github/workflows/build.yml").read_text(encoding="utf-8")

    assert "Install Windows live capture runtime" in workflow
    assert "requirements-live-windows.txt" in workflow
    assert "runner.os == 'Windows'" in workflow


def test_every_platform_has_a_live_capture_requirements_file():
    """Тексты ошибок и README ссылаются на все три файла — их нельзя не иметь (issue #47)."""
    assert "pyaudiowpatch" in Path("requirements-live-windows.txt").read_text(encoding="utf-8").casefold()

    for path in ("requirements-live-linux.txt", "requirements-live-macos.txt"):
        assert any(line.startswith("sounddevice==") for line in _requirement_lines(path)), path

    macos = _requirement_lines("requirements-live-macos.txt")
    # _load_macos_system_api() импортирует AVFoundation и ScreenCaptureKit;
    # CoreMedia/Foundation приезжают зависимостями AVFoundation.
    assert any(line.startswith("pyobjc-framework-AVFoundation==") for line in macos)
    assert any(line.startswith("pyobjc-framework-ScreenCaptureKit==") for line in macos)


def test_portable_build_installs_live_capture_runtime_on_every_platform():
    """CI ставил live-runtime только под Windows — Linux/macOS уезжали без захвата (issue #47)."""
    workflow = Path(".github/workflows/build.yml").read_text(encoding="utf-8")

    for name, requirements, condition in (
        ("Install Windows live capture runtime", "requirements-live-windows.txt", "runner.os == 'Windows'"),
        ("Install macOS live capture runtime", "requirements-live-macos.txt", "runner.os == 'macOS'"),
        ("Install Linux live capture runtime", "requirements-live-linux.txt", "runner.os == 'Linux'"),
    ):
        step_at = workflow.find(name)
        assert step_at != -1, name
        step = workflow[step_at : step_at + 240]
        assert condition in step, name
        assert requirements in step, name

    # Полная macOS .app собирается отдельным job'ом со своим списком установки.
    full_app_at = workflow.find("build-macos-full:")
    assert "requirements-live-macos.txt" in workflow[full_app_at:]


def test_portaudio_collector_supports_isolated_linux_builds(monkeypatch, tmp_path):
    import os
    import runpy

    import pytest

    pytest.importorskip("PyInstaller")
    spec = runpy.run_path(str(COMMON_SPEC))
    lib = tmp_path / "libportaudio.so.2"
    lib.touch()
    monkeypatch.setenv("LD_LIBRARY_PATH", os.pathsep.join(("", "relative", str(tmp_path))))
    assert spec["collect_linux_portaudio"]() == [(str(lib), "_portaudio")]


def test_linux_portable_build_bundles_portaudio_for_sounddevice():
    """Linux-колесо sounddevice не содержит PortAudio: библиотеку вшиваем сами (issue #47)."""
    workflow = Path(".github/workflows/build.yml").read_text(encoding="utf-8")
    common = COMMON_SPEC.read_text(encoding="utf-8")
    runtime = Path("src/live/capture/linux.py").read_text(encoding="utf-8")

    assert "libportaudio2" in workflow
    assert "collect_linux_portaudio" in common
    # Путь вшитой копии обязан совпадать с тем, что ищет рантайм.
    assert 'BUNDLED_PORTAUDIO_RELPATH = "_portaudio/libportaudio.so.2"' in common
    assert '_BUNDLED_PORTAUDIO_RELPATH = "_portaudio/libportaudio.so.2"' in runtime


def test_macos_specs_collect_sounddevice_companion_packages():
    """libportaudio.dylib лежит в _sounddevice_data — collect_all('sounddevice') его не видит."""
    common = COMMON_SPEC.read_text(encoding="utf-8")

    assert '"_sounddevice"' in common
    assert '"_sounddevice_data"' in common


def test_builds_gate_on_live_capture_actually_being_bundled():
    """Молчаливый `[skip]` не должен доезжать до релиза — как и в issue #19."""
    selfcheck = Path("src/selfcheck.py").read_text(encoding="utf-8")
    verifier = Path("scripts/verify_macos_bundle.py").read_text(encoding="utf-8")

    assert "run_live_capture_check" in selfcheck
    assert "--live-capture-smoke" in verifier


def test_tagged_build_workflow_publishes_matching_release_notes_after_assets():
    workflow = Path(".github/workflows/build.yml").read_text(encoding="utf-8")

    assert "publish-release:" in workflow
    assert "RELEASE_NOTES_${VERSION}.md" in workflow
    # Assets go up one at a time with retries and the release stays a draft
    # until all of them are attached (parallel upload failed for v2.1.3).
    assert 'bash scripts/publish_release_assets.sh "$GITHUB_REF_NAME" release-assets "${{ steps.notes.outputs.path }}"' in workflow
    assert "uses: softprops/action-gh-release" not in workflow
    script = Path("scripts/publish_release_assets.sh").read_text(encoding="utf-8")
    assert 'gh release upload "$TAG" "$file" --clobber' in script
    assert 'gh release edit "$TAG" --draft=false --latest' in script
    assert script.index("--draft=false") > script.index("Expected ${#FILES[@]} assets")
    fallback = Path(".github/workflows/publish-release.yml").read_text(encoding="utf-8")
    assert "workflow_dispatch:" in fallback and "run-id: ${{ inputs.run_id }}" in fallback
    assert "scripts/publish_release_assets.sh" in fallback

def test_all_specs_remain_valid_python_after_shared_contract_changes():
    for spec in PACKAGING_DIR.glob("*.spec"):
        ast.parse(spec.read_text(encoding="utf-8-sig"), filename=str(spec))


def test_no_spec_hardcodes_a_developer_machine_path():
    # Шесть Windows-спеков указывали project_root и DLL conda на чужой диск
    # (C:\Users\<имя>\...): на любой другой машине сборка падала на datas.
    import re

    machine_path = re.compile(r"[A-Za-z]:\\\\?Users\\\\?|/Users/[^/\s]+/|/home/[^/\s]+/")
    for spec in sorted(PACKAGING_DIR.glob("*.spec")):
        text = spec.read_text(encoding="utf-8-sig")
        assert not machine_path.search(text), spec.name
        assert "project_root = os.path.dirname(os.path.abspath(SPECPATH))" in text, spec.name


def _load_spec_common(monkeypatch):
    import importlib.util
    import sys
    import types

    hooks = types.ModuleType("PyInstaller.utils.hooks")
    for name in ("collect_all", "collect_data_files", "collect_dynamic_libs", "get_all_package_paths"):
        setattr(hooks, name, lambda *args, **kwargs: None)
    for name in ("PyInstaller", "PyInstaller.utils"):
        monkeypatch.setitem(sys.modules, name, types.ModuleType(name))
    monkeypatch.setitem(sys.modules, "PyInstaller.utils.hooks", hooks)
    spec = importlib.util.spec_from_file_location("_spec_common_under_test", COMMON_SPEC)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def test_conda_extra_binaries_come_from_the_active_environment(monkeypatch, tmp_path):
    common = _load_spec_common(monkeypatch)
    env = tmp_path / "miniconda3" / "envs" / "gigaam_5k"
    (env / "DLLs").mkdir(parents=True)
    (env / "DLLs" / "_lzma.pyd").write_bytes(b"")
    (env / "DLLs" / "_sqlite3.pyd").write_bytes(b"")
    base_bin = tmp_path / "miniconda3" / "Library" / "bin"
    base_bin.mkdir(parents=True)
    (base_bin / "liblzma.dll").write_bytes(b"")
    monkeypatch.setattr(common.sys, "prefix", str(env))

    found = common.windows_conda_extra_binaries()

    assert found == [
        (str(env / "DLLs" / "_lzma.pyd"), "."),
        (str(env / "DLLs" / "_sqlite3.pyd"), "."),
        (str(base_bin / "liblzma.dll"), "."),
    ]


def test_conda_extra_binaries_are_empty_outside_conda(monkeypatch, tmp_path):
    common = _load_spec_common(monkeypatch)
    monkeypatch.setattr(common.sys, "prefix", str(tmp_path / "venv"))
    assert common.windows_conda_extra_binaries() == []


def test_collect_required_refuses_missing_or_empty_packages(monkeypatch):
    import pytest

    common = _load_spec_common(monkeypatch)
    monkeypatch.setattr(common, "collect_all", lambda package: ([], [], []))
    with pytest.raises(SystemExit, match="gigaam"):
        common.collect_required("gigaam")

    def broken(package):
        raise RuntimeError("metadata not found")

    monkeypatch.setattr(common, "collect_all", broken)
    with pytest.raises(SystemExit, match="transformers"):
        common.collect_required("transformers")
    assert common.collect_optional("transformers") == ([], [], [])

    monkeypatch.setattr(common, "collect_all", lambda package: ([("a", "b")], [], [package]))
    assert common.collect_required("einops") == ([("a", "b")], [], ["einops"])


def test_release_specs_do_not_skip_required_packages_silently():
    # safe_collect печатал «[skip]» и возвращал пустоту: сборка зеленела без
    # gigaam/transformers/PyQt6. Релизные спеки собирают через collect_required.
    for name in ("gigaam_app_portable.spec", "gigaam_app_mac.spec", "gigaam_app_mac_x86_64.spec"):
        text = (PACKAGING_DIR / name).read_text(encoding="utf-8")
        assert "safe_collect" not in text, name
        assert "collect_required" in text, name


def test_editable_package_roots_point_the_analysis_at_editable_sources(monkeypatch, tmp_path):
    import importlib.machinery

    common = _load_spec_common(monkeypatch)
    editable_init = tmp_path / "venv" / "src" / "gigaam" / "gigaam" / "__init__.py"
    regular_init = tmp_path / "site-packages" / "numpy" / "__init__.py"
    specs = {
        "gigaam": importlib.machinery.ModuleSpec("gigaam", None, origin=str(editable_init), is_package=True),
        "numpy": importlib.machinery.ModuleSpec("numpy", None, origin=str(regular_init), is_package=True),
    }
    on_paths = {"numpy"}
    monkeypatch.setattr("importlib.util.find_spec", lambda name: specs.get(name))
    monkeypatch.setattr(
        importlib.machinery.PathFinder,
        "find_spec",
        classmethod(lambda cls, name, path=None: specs[name] if name in on_paths else None),
    )

    roots = common.editable_package_roots(["gigaam", "numpy", "missing"])

    assert roots == [str((tmp_path / "venv" / "src" / "gigaam").resolve())]


def test_collect_tinyasr_runtime_requires_both_libraries_sources_and_notices(monkeypatch, tmp_path):
    import pytest

    common = _load_spec_common(monkeypatch)
    for platform, prefix, suffix in (
        ("linux", "lib", ".so"), ("darwin", "lib", ".dylib"), ("win32", "", ".dll"),
    ):
        monkeypatch.setattr(common.sys, "platform", platform)
        monkeypatch.delenv("GIGAAM_TINYASR_LIBRARY", raising=False)
        monkeypatch.delenv("GIGAAM_TINYLID_LIBRARY", raising=False)
        with pytest.raises(SystemExit, match="TinyASR runtime/source missing"):
            common.collect_tinyasr_runtime(tmp_path)
        for path in (
            "LICENSE", "licenses/TinyASR-GPL-3.0.txt", "licenses/TinyASR-Apache-2.0.txt", "licenses/TinyASR-distribution.md",
            "licenses/Silero-VAD-MIT.txt", "licenses/Whisper-MIT.txt",
            "packaging/tinyasr/build.py",
            "build/tinyasr/native/tinyasr-source.tar.gz", "build/tinyasr/native/tinylid-source.tar.gz",
            f"build/tinyasr/native/{prefix}tinyasr{suffix}",
            f"build/tinyasr/native/{prefix}tinylid{suffix}",
        ):
            file = tmp_path / path
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_bytes(b"fixture")
        datas, binaries = common.collect_tinyasr_runtime(tmp_path)
        assert [Path(p).name for p, dest in binaries if dest == "native"] == [
            f"{prefix}tinyasr{suffix}", f"{prefix}tinylid{suffix}",
        ]
        assert [Path(p).name for p, _ in datas] == [
            "LICENSE", "TinyASR-GPL-3.0.txt", "TinyASR-Apache-2.0.txt", "TinyASR-distribution.md",
            "Silero-VAD-MIT.txt", "Whisper-MIT.txt",
            "build.py", "tinyasr-source.tar.gz", "tinylid-source.tar.gz",
        ]
        (tmp_path / f"build/tinyasr/native/{prefix}tinylid{suffix}").unlink()
        with pytest.raises(SystemExit, match="tinylid"):
            common.collect_tinyasr_runtime(tmp_path)
