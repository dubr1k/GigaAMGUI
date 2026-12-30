"""Native runtime is required in all release variants."""
import hashlib
import importlib.util
from pathlib import Path

import pytest


def _load(path):
    spec = importlib.util.spec_from_file_location(path.stem, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def test_native_build_pins_match_runtime_and_platforms():
    from src.utils.tinyasr_assets import ENGINE_REVISION, LID_REVISION

    builder = _load(Path("packaging/tinyasr/build.py"))
    assert builder.REVISIONS == {"tinyasr": ENGINE_REVISION, "tinylid": LID_REVISION}
    for platform, prefix, extension in (
        ("darwin", "lib", ".dylib"), ("linux", "lib", ".so"), ("win32", "", ".dll"),
    ):
        assert builder.library_name("tinyasr", platform) == prefix + "tinyasr" + extension
        assert builder.library_name("tinylid", platform) == prefix + "tinylid" + extension


def test_offline_tinyasr_copies_only_verified_pinned_assets(tmp_path, monkeypatch):
    from scripts import build_offline_models as builder
    from src.utils import tinyasr_assets as assets

    data = b"test model"
    record = ("model.tzf", 0, "", len(data), hashlib.sha256(data).hexdigest())
    lid_record = ("lid.bin", *record[1:])
    source = tmp_path / "source"
    source.mkdir()
    for name in (record[0], lid_record[0], "unrelated"):
        (source / name).write_bytes(data)
    monkeypatch.setattr(assets, "ASSETS", (record,))
    monkeypatch.setattr(assets, "LID_ASSET", lid_record)
    monkeypatch.setattr(assets, "model_dir", lambda: source)
    target = tmp_path / "models" / "hf"
    assert builder.stage_tinyasr_models(target, skip_download=True) == len(data) * 2
    result = target / "tinyasr" / assets.REVISION
    assert {p.name for p in result.iterdir()} == {record[0], lid_record[0]}
    assert all(p.read_bytes() == data and not p.is_symlink() for p in result.iterdir())

    (source / record[0]).write_bytes(b"corrupt")
    with pytest.raises(SystemExit, match="model.tzf"):
        builder.stage_tinyasr_models(tmp_path / "bad", skip_download=True)


def test_all_desktop_specs_use_required_native_runtime():
    for spec in Path("packaging").glob("gigaam_app*.spec"):
        text = spec.read_text(encoding="utf-8-sig")
        assert "collect_tinyasr_runtime" in text, spec.name


def test_docker_builds_then_copies_native_runtime():
    text = Path("Dockerfile").read_text(encoding="utf-8")
    assert "AS tinyasr-builder" in text
    assert "COPY --from=tinyasr-builder" in text
    assert "packaging/tinyasr/build.py" in text
    assert "/app/build/tinyasr/native" in text


def test_tui_distribution_installs_native_runtime():
    for path in (
        "distribution/npm/gigaam-tui/bin/gigaam.js",
        "distribution/homebrew/Formula/gigaam-tui.rb",
    ):
        assert "packaging/tinyasr/build.py" in Path(path).read_text(encoding="utf-8")


def test_real_native_runtime_when_requested(tmp_path, monkeypatch):
    """Use actual shipped ABI and pinned weights, not mock native bindings."""
    import os

    if os.environ.get("GIGAAM_TEST_REAL_TINYASR") != "1":
        pytest.skip("set GIGAAM_TEST_REAL_TINYASR=1")
    from src.core.asr.tinyasr_backend import TinyASRBackend
    from src.utils import tinyasr_assets as assets

    # Online first, followed by the exact offline model layout used by release.
    monkeypatch.setenv("GIGAAM_DATA_DIR", str(tmp_path / "online-data"))
    monkeypatch.delenv("HF_HUB_OFFLINE", raising=False)
    speech = tmp_path / "speech"
    fixtures = _load(Path("packaging/tinyasr/smoke_fixtures.py"))
    markers = fixtures.materialize(speech)

    def transcribe():
        backend = TinyASRBackend()
        assert backend.load(), backend.error
        try:
            for expected, marker in markers.items():
                for language in ("auto", expected):
                    result = backend.transcribe_longform(speech / f"{expected}.wav", language=language)
                    assert result
                    assert all(segment["language"] == expected and segment["words"] for segment in result)
                    text = " ".join(segment["transcription"] for segment in result)
                    assert marker.casefold() in text.casefold(), (language, expected, text)
            mixed = backend.transcribe_longform(speech / "mixed.wav", language="auto")
            assert list(dict.fromkeys(segment["language"] for segment in mixed)) == list(fixtures.LANGUAGES)
            text = " ".join(segment["transcription"] for segment in mixed).casefold()
            assert all(marker.casefold() in text for marker in markers.values())
        finally:
            backend.unload()

    transcribe()
    from scripts import build_offline_models as builder

    bundle = tmp_path / "models" / "hf"
    builder.stage_tinyasr_models(bundle, skip_download=True)
    from src.utils import runtime_manager

    monkeypatch.setattr(runtime_manager, "bundled_hf_cache_dir", lambda: bundle)
    monkeypatch.setenv("GIGAAM_DATA_DIR", str(tmp_path / "offline-data"))
    monkeypatch.setenv("HF_HUB_OFFLINE", "1")
    transcribe()
    assert not assets.model_dir().exists()


def test_release_workflow_smokes_online_and_offline_and_publishes_matching_source():
    workflow = Path(".github/workflows/build.yml").read_text(encoding="utf-8")
    for target in (
        'smoke.sh "${{ matrix.built }}" online',
        'smoke.sh "$BIN" offline',
        "GigaAMTranscriber.app/Contents/MacOS/GigaAMTranscriber online",
        "offline/GigaAMTranscriber.app/Contents/MacOS/GigaAMTranscriber offline",
        'smoke.sh "$COMPANION" online',
        'smoke.sh "$COMPANION" offline',
    ):
        assert target in workflow
    assert "GigaAMGUI-source-" in workflow
    assert "GigaAMGUI/corresponding-source/tinyasr-source.tar.gz" in workflow
    assert "GigaAMGUI/corresponding-source/tinylid-source.tar.gz" in workflow
    gate = Path("packaging/tinyasr/smoke.sh").read_text(encoding="utf-8")
    assert "HF_HUB_OFFLINE=1" in gate
    assert "for mode in batch live" in gate
    assert "--backend tinyasr --model tinyasr-en-ru-uk" in gate


def test_release_smoke_accepts_empty_batch_arguments_on_system_bash(tmp_path, monkeypatch):
    """macOS system Bash 3.2 treats an empty array as unset under set -u."""
    import os
    import subprocess
    import sys

    if sys.platform == "win32":
        pytest.skip("the macOS system Bash regression is exercised on Unix")
    log = tmp_path / "argv"
    stub = tmp_path / "python"
    stub.write_text("#!/bin/bash\nprintf '%s\\n' \"$*\" >> \"$SMOKE_ARGV\"\n", encoding="utf-8")
    stub.chmod(0o755)
    monkeypatch.setenv("PYTHON", str(stub))
    monkeypatch.setenv("SMOKE_ARGV", str(log))
    subprocess.run(
        ["/bin/bash", "packaging/tinyasr/smoke.sh", "worker", "offline", str(tmp_path / "proof")],
        env=os.environ.copy(), check=True, capture_output=True, text=True,
    )
    commands = [line for line in log.read_text(encoding="utf-8").splitlines()
                if line.startswith("scripts/native_worker_smoke.py")]
    assert len(commands) == 3
    assert "--live" not in commands[0] and "--expect-language ru" in commands[0]
    assert "--language en" in commands[1] and "--live" not in commands[1]
    assert "--live" in commands[2] and "--expect-language uk" in commands[2]


def test_multilingual_smoke_fixtures_are_hash_verified_and_license_documented(tmp_path):
    import json
    import wave

    fixtures = _load(Path("packaging/tinyasr/smoke_fixtures.py"))
    manifest = json.loads(fixtures.MANIFEST.read_text(encoding="utf-8"))
    assert "CC-BY-4.0" in manifest["license"]
    assert all(manifest[key] for key in ("dataset", "source", "paper", "changes"))
    markers = fixtures.materialize(tmp_path)
    assert tuple(markers) == fixtures.LANGUAGES
    total = 2 * 2 * 16_000  # два промежутка тишины по 2 с.
    for language, record in manifest["records"].items():
        with wave.open(str(tmp_path / f"{language}.wav"), "rb") as clip:
            assert (clip.getframerate(), clip.getnchannels(), clip.getsampwidth()) == (16_000, 1, 2)
            assert clip.getnframes() * 2 == record["pcm_bytes"]
            total += clip.getnframes()
    with wave.open(str(tmp_path / "mixed.wav"), "rb") as mixed:
        assert mixed.getnframes() == total


def test_language_tables_match_the_same_verified_packs():
    from src.core.asr.models import tinyasr_decoder_language, tinyasr_language
    from src.utils.tinyasr_assets import LANGUAGES, PACKS, weights

    catalog = _load(Path("packaging/tinyasr/catalog.py"))
    assert len(LANGUAGES) == 94
    assert len(PACKS) == 37
    assert {row[1] for row in LANGUAGES.values()} == PACKS.keys()
    for code, (native, name, *labels) in LANGUAGES.items():
        assert tinyasr_language(native) == code
        assert tinyasr_decoder_language(code).decode() == native
        assert weights(code) == (name, *PACKS[name])
        assert all(labels)
    for path, body in catalog.generate():
        assert Path(path).read_text(encoding="utf-8") == catalog.header + body + "\n", path
    assert weights("de") == weights("fr") != weights("auto")
    with pytest.raises(ValueError):
        tinyasr_language("../de")
