import json
import os

import pytest

from src import data_paths

_MANAGED_ENV = (
    "GIGAAM_DATA_DIR",
    "GIGAAM_MODELS_DIR",
    "GIGAAM_DATA_DIR_RECOVERY_REQUIRED",
    "GIGAAM_RUNTIME_DIR",
    "GIGAAM_PYTORCH_MODEL_DIR",
    "HF_HOME",
    "HF_HUB_CACHE",
    "HUGGINGFACE_HUB_CACHE",
    "TRANSFORMERS_CACHE",
    "PYTORCH_TRANSFORMERS_CACHE",
    "PYTORCH_PRETRAINED_BERT_CACHE",
    "HF_MODULES_CACHE",
    "TORCH_HOME",
    "PYANNOTE_CACHE",
    "NEMO_HOME",
    "ONNX_MODEL_DIR",
    "GIGAAM_DEEPFILTER_DIR",
)


@pytest.fixture(autouse=True)
def clean_managed_environment(monkeypatch):
    for key in _MANAGED_ENV:
        monkeypatch.delenv(key, raising=False)
    yield
    # apply_data_dir writes os.environ directly, outside monkeypatch bookkeeping.
    # Remove those values; monkeypatch then restores the process's initial state.
    for key in _MANAGED_ENV:
        os.environ.pop(key, None)


def test_apply_data_dir_routes_all_large_and_persistent_data(tmp_path):
    selected = tmp_path / "portable data"

    layout = data_paths.apply_data_dir(selected)

    assert layout.root == selected.resolve()
    assert os.environ["GIGAAM_DATA_DIR"] == str(selected.resolve())
    assert os.environ["GIGAAM_RUNTIME_DIR"] == str(selected.resolve() / "runtimes")

    assert os.environ["GIGAAM_PYTORCH_MODEL_DIR"] == str(selected.resolve() / "models" / "gigaam")
    assert os.environ["HF_HOME"] == str(selected.resolve() / "models" / "huggingface")
    assert os.environ["HUGGINGFACE_HUB_CACHE"] == str(
        selected.resolve() / "models" / "huggingface" / "hub"
    )
    assert os.environ["TRANSFORMERS_CACHE"] == os.environ["HUGGINGFACE_HUB_CACHE"]
    assert os.environ["HF_MODULES_CACHE"] == str(selected.resolve() / "models" / "huggingface" / "modules")
    assert os.environ["TORCH_HOME"] == str(selected.resolve() / "models" / "torch")
    assert os.environ["NEMO_HOME"] == str(selected.resolve() / "models" / "nemo")
    assert os.environ["ONNX_MODEL_DIR"] == str(selected.resolve() / "models" / "onnx")
    assert os.environ["GIGAAM_DEEPFILTER_DIR"] == str(
        selected.resolve() / "models" / "deepfilter"
    )

    assert layout.runtime_dir.is_dir()
    assert layout.pytorch_model_dir.is_dir()
    assert layout.huggingface_dir.is_dir()
    assert layout.onnx_model_dir.is_dir()
    assert layout.torch_home.is_dir()
    assert layout.nemo_home.is_dir()
    assert layout.deepfilter_dir.is_dir()


def test_specialized_environment_override_wins_over_data_dir(tmp_path, monkeypatch):
    explicit_hf = tmp_path / "explicit-hf"
    monkeypatch.setenv("HF_HOME", str(explicit_hf))

    data_paths.apply_data_dir(tmp_path / "portable")

    assert os.environ["HF_HOME"] == str(explicit_hf)
    assert os.environ["HUGGINGFACE_HUB_CACHE"] == str(explicit_hf / "hub")
    assert os.environ["TRANSFORMERS_CACHE"] == str(explicit_hf / "hub")


@pytest.mark.parametrize("old_key", [
    "HF_HUB_CACHE", "HUGGINGFACE_HUB_CACHE", "TRANSFORMERS_CACHE",
    "PYTORCH_TRANSFORMERS_CACHE", "PYTORCH_PRETRAINED_BERT_CACHE",
])
def test_forced_directory_redirects_model_loaders_from_old_cache(tmp_path, monkeypatch, old_key):
    from src.utils.model_cache import hf_hub_cache_dir

    monkeypatch.setenv(old_key, str(tmp_path / "old"))
    layout = data_paths.apply_data_dir(tmp_path / "new", force_specialized=True)
    expected = layout.huggingface_dir / "hub"
    assert hf_hub_cache_dir() == expected
    assert os.environ["TRANSFORMERS_CACHE"] == str(expected)
    assert os.environ[old_key] == str(expected)


def test_bundled_snapshot_is_not_overridden_by_selected_data_dir(tmp_path, monkeypatch):
    bundled = tmp_path / "bundle"
    snapshot = (
        bundled
        / "models"
        / "hf"
        / "hub"
        / "models--istupakov--gigaam-v3-onnx"
        / "snapshots"
        / "abc"
    )
    snapshot.mkdir(parents=True)
    (snapshot / "config.json").write_text("{}", encoding="utf-8")
    monkeypatch.setattr(data_paths.sys, "frozen", True, raising=False)
    monkeypatch.setattr(data_paths.sys, "executable", str(bundled / "GigaAMTranscriber"))

    layout = data_paths.apply_data_dir(tmp_path / "selected", force_specialized=True)

    from src.utils.model_cache import onnx_model_location

    assert layout.onnx_model_dir.is_dir()
    assert os.environ["ONNX_MODEL_DIR"] == str(layout.onnx_model_dir)
    assert onnx_model_location("istupakov/gigaam-v3-onnx", root=layout.onnx_model_dir).path == snapshot


def test_command_line_data_dir_has_priority_over_environment_and_saved_choice(tmp_path, monkeypatch):
    saved = tmp_path / "saved"
    env = tmp_path / "env"
    command_line = tmp_path / "command-line"
    locator = tmp_path / "locator.json"
    locator.write_text(json.dumps({"data_dir": str(saved)}), encoding="utf-8")
    monkeypatch.setenv("GIGAAM_DATA_DIR", str(env))
    monkeypatch.setenv("HF_HUB_CACHE", str(env / "old-hub"))
    monkeypatch.setenv("PYANNOTE_CACHE", str(env / "old-torch"))
    monkeypatch.setenv("ONNX_MODEL_DIR", str(env / "onnx"))

    layout = data_paths.bootstrap_data_dir(
        ["program", "--data-dir", str(command_line)],
        locator_path=locator,
    )

    assert layout is not None
    assert layout.root == command_line.resolve()
    assert os.environ["PYANNOTE_CACHE"] == str(layout.huggingface_dir / "hub")
    assert os.environ["HF_HUB_CACHE"] == str(layout.huggingface_dir / "hub")
    assert os.environ["ONNX_MODEL_DIR"] == str(layout.onnx_model_dir)


def test_saved_choice_is_loaded_without_command_line_or_environment(tmp_path):
    selected = tmp_path / "saved"
    locator = tmp_path / "locator.json"
    data_paths.save_data_dir_selection(selected, locator_path=locator)

    layout = data_paths.bootstrap_data_dir(["program"], locator_path=locator)

    assert layout is not None
    assert layout.root == selected.resolve()


@pytest.mark.parametrize("force", [True, False])
def test_gui_choice_can_override_stale_model_paths_after_restart(tmp_path, monkeypatch, force):
    locator = tmp_path / "locator.json"
    selected = tmp_path / "large-disk"
    old = tmp_path / "old-disk"
    for key in ("HF_HOME", "HF_HUB_CACHE", "HUGGINGFACE_HUB_CACHE", "ONNX_MODEL_DIR", "PYANNOTE_CACHE"):
        monkeypatch.setenv(key, str(old))
    data_paths.save_data_dir_selection(selected, locator_path=locator, force_specialized=force)
    assert data_paths.load_data_dir_selection(locator_path=locator) == str(selected)
    assert os.environ["HF_HUB_CACHE"] == str(old)
    data_paths.bootstrap_data_dir(["program"], locator_path=locator)
    new_hub = selected / "models" / "huggingface" / "hub"
    assert os.environ["HF_HUB_CACHE"] == str(new_hub if force else old)
    assert os.environ["PYANNOTE_CACHE"] == str(new_hub if force else old)
    assert os.environ["ONNX_MODEL_DIR"] == str(selected / "models" / "onnx" if force else old)
    assert not old.exists()


def test_old_locator_or_string_flag_does_not_override_explicit_settings(tmp_path, monkeypatch):
    locator = tmp_path / "locator.json"
    explicit = str(tmp_path / "custom")
    monkeypatch.setenv("HF_HUB_CACHE", explicit)
    locator.write_text(json.dumps({"data_dir": str(tmp_path / "new"), "force_specialized": "false"}))
    data_paths.bootstrap_data_dir(["program"], locator_path=locator)
    assert os.environ["HF_HUB_CACHE"] == explicit


def test_default_choice_is_persisted_without_forcing_a_custom_directory(tmp_path):
    locator = tmp_path / "locator.json"

    data_paths.save_default_data_dir_selection(locator_path=locator)

    assert data_paths.has_data_dir_selection(locator_path=locator) is True
    assert data_paths.load_data_dir_selection(locator_path=locator) is None


@pytest.mark.parametrize("existing", [False, True])
def test_choose_weights_alone_preserves_runtime_and_does_not_copy(tmp_path, existing, monkeypatch):
    # При отдельном запуске первый импорт config читает системный указатель на данные.
    monkeypatch.setattr(data_paths, "selection_path", lambda: tmp_path / "locator.json")
    from src.utils import tinyasr_assets

    models = tmp_path / ("SSD weights" if os.name == "nt" else "SSD весов")
    locator, previous = tmp_path / "locator.json", tmp_path / "data"
    if existing:
        data_paths.save_data_dir_selection(previous, locator_path=locator)
        (previous / "models" / "old").write_bytes(b"old")
    data_paths.save_models_dir_selection(models, locator_path=locator)
    assert data_paths.load_models_dir_selection(locator_path=locator) == str(models)
    assert data_paths.load_data_dir_selection(locator_path=locator) == (str(previous) if existing else None)
    data_paths.bootstrap_data_dir(["app"], locator_path=locator)
    assert os.environ.get("GIGAAM_RUNTIME_DIR") == (str(previous / "runtimes") if existing else None)
    assert os.environ["GIGAAM_MODELS_DIR"] == str(models)
    assert os.environ["GIGAAM_PYTORCH_MODEL_DIR"] == str(models / "gigaam")
    assert os.environ["ONNX_MODEL_DIR"] == str(models / "onnx")
    assert os.environ["HF_HUB_CACHE"] == str(models / "huggingface" / "hub")
    assert tinyasr_assets.model_dir().parent == models / "tinyasr"
    assert not (models / "models").exists()
    if existing:
        assert (previous / "models" / "old").read_bytes() == b"old"
        assert not (models / "old").exists()
    data_paths.bootstrap_data_dir(["app", "--data-dir", str(tmp_path / "cmd")], locator_path=locator)
    assert tinyasr_assets.model_dir().parent == tmp_path / "cmd" / "models" / "tinyasr"


def test_invalid_weights_directory_does_not_replace_selection(tmp_path):
    locator, models, file = tmp_path / "locator.json", tmp_path / "SSD", tmp_path / "file"
    data_paths.save_models_dir_selection(models, locator_path=locator)
    file.touch()
    with pytest.raises(OSError):
        data_paths.save_models_dir_selection(file, locator_path=locator)
    assert data_paths.load_models_dir_selection(locator_path=locator) == str(models)


def test_missing_value_after_data_dir_is_rejected():
    with pytest.raises(ValueError, match="--data-dir"):
        data_paths.data_dir_from_argv(["program", "--data-dir"])
    with pytest.raises(ValueError, match="--data-dir"):
        data_paths.data_dir_from_argv(["program", "--data-dir="])
    with pytest.raises(ValueError, match="--data-dir"):
        data_paths.data_dir_from_argv(["program", "--data-dir", "--help"])


def test_unavailable_saved_directory_falls_back_without_poisoning_environment(
    tmp_path, monkeypatch
):
    saved = tmp_path / "unavailable"
    locator = tmp_path / "locator.json"
    locator.write_text(json.dumps({"data_dir": str(saved)}), encoding="utf-8")
    monkeypatch.setattr(
        data_paths,
        "ensure_data_layout",
        lambda _layout: (_ for _ in ()).throw(PermissionError("read-only")),
    )

    assert data_paths.bootstrap_data_dir(["program"], locator_path=locator) is None
    assert "GIGAAM_DATA_DIR" not in os.environ
    assert os.environ[data_paths.DATA_DIR_RECOVERY_ENV] == "1"


def test_windows_runtime_path_rejects_cyrillic(tmp_path, monkeypatch):
    monkeypatch.setattr(data_paths.sys, "platform", "win32", raising=False)

    with pytest.raises(ValueError, match="кириллиц|Cyrillic"):
        data_paths.apply_data_dir(tmp_path / "модели")
