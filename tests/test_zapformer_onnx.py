"""Exercise the public ONNX backend with real small ORT graphs and tokenizers.

The fixtures are deliberately tiny; they check the graph interface and data flow,
not the accuracy or provider compatibility of the published model weights.
"""

import hashlib
from dataclasses import replace
from pathlib import Path

import numpy as np
import pytest
import soundfile as sf

from src.core.asr import zapformer_onnx
from src.core.asr.onnx_backend import OnnxBackend


@pytest.fixture(params=["v4_rnnt", "multilingual_v2_rnnt"])
def tiny_export(request, tmp_path, monkeypatch):
    onnx = pytest.importorskip("onnx")
    pytest.importorskip("onnxruntime")
    spm = pytest.importorskip("sentencepiece")
    from onnx import TensorProto, helper, numpy_helper

    from src.core.asr.models import onnx_model_name
    from src.utils import model_cache

    model = request.param
    name = onnx_model_name(model)
    multilingual = model == "multilingual_v2_rnnt"
    root = tmp_path / "models"
    directory = root / name.replace("/", "--")
    directory.mkdir(parents=True)

    corpus = tmp_path / "corpus.txt"
    corpus.write_text(("hello world\ngoodbye world\n" * 20), encoding="utf-8")
    prefix = str(tmp_path / "tokenizer")
    spm.SentencePieceTrainer.train(
        input=str(corpus), model_prefix=prefix, model_type="word", vocab_size=12,
        hard_vocab_limit=False, bos_id=-1, eos_id=-1, minloglevel=2,
    )
    tokenizer = spm.SentencePieceProcessor(model_file=prefix + ".model")
    tokenizer_name = "e2e_tokenizer.model" if multilingual else "rnnt_e2e_tokenizer.model"
    (directory / tokenizer_name).write_bytes(Path(prefix + ".model").read_bytes())
    if multilingual:
        lines = [f"{tokenizer.id_to_piece(i)} {i}" for i in range(tokenizer.get_piece_size())]
        lines.append(f"<blk> {tokenizer.get_piece_size()}")
        (directory / "multilingual_v2_rnnt_e2e_vocab.txt").write_text(
            "\n".join(lines) + "\n", encoding="utf-8"
        )

    def constant(name, value):
        return helper.make_node("Constant", [], [name], value=numpy_helper.from_array(np.asarray(value)))

    heads = 2 if multilingual else 1
    encoder_inputs = [
        helper.make_tensor_value_info("audio_signal", TensorProto.FLOAT, [1, 64, "frames"]),
        helper.make_tensor_value_info("length", TensorProto.INT64, [1]),
    ]
    nodes = [
        constant("encoded_len", np.array([8], dtype=np.int64)),
        helper.make_node("ReduceMean", ["audio_signal"], ["mean"], keepdims=0),
    ]
    if multilingual:
        encoder_inputs.append(helper.make_tensor_value_info("language_vector", TensorProto.FLOAT, [1, 32]))
        nodes += [
            constant("slot", np.array(0, dtype=np.int64)),
            constant("one", np.array(1.0, dtype=np.float32)),
            constant("silence", np.array(-20.0, dtype=np.float32)),
            helper.make_node("Gather", ["language_vector", "slot"], ["auto_slot"], axis=1),
            helper.make_node("ReduceSum", ["auto_slot"], ["auto_value"], keepdims=0),
            helper.make_node("Equal", ["auto_value", "one"], ["auto_enabled"]),
            helper.make_node("Where", ["auto_enabled", "mean", "silence"], ["score"]),
        ]
    else:
        nodes.append(helper.make_node("Identity", ["mean"], ["score"]))
    nodes += [
        constant("template", np.ones((heads, 1, 8, 320), dtype=np.float32)),
        helper.make_node("Mul", ["score", "template"], ["head"]),
    ]
    encoder_outputs = [
        helper.make_tensor_value_info("encoded_len", TensorProto.INT64, [1]),
        helper.make_tensor_value_info("head", TensorProto.FLOAT, [heads, 1, 8, 320]),
    ]
    graph = helper.make_graph(nodes, "encoder", encoder_inputs, encoder_outputs)
    encoder = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 17)], ir_version=8)
    encoder_name = "multilingual_v2_rnnt_encoder.int8.onnx" if multilingual else "rnnt_encoder.onnx"
    onnx.save(encoder, directory / encoder_name)

    good = tokenizer.encode("hello world", out_type=int)
    quiet = tokenizer.encode("goodbye world", out_type=int)
    assert len(good) == len(quiet) == 2
    good_rows = np.full((2, heads, 1), -1, dtype=np.int64)
    quiet_rows = good_rows.copy()
    good_rows[:, 0, 0] = good
    quiet_rows[:, 0, 0] = quiet
    advance_nodes = [
        constant("threshold", np.array(-10.0, dtype=np.float32)),
        constant("good", good_rows),
        constant("quiet", quiet_rows),
        helper.make_node("ReduceMean", ["projected"], ["score"], keepdims=0),
        helper.make_node("Greater", ["score", "threshold"], ["speech"]),
        helper.make_node("Where", ["speech", "good", "quiet"], ["tokens"]),
    ]
    advance_outputs = [helper.make_tensor_value_info("tokens", TensorProto.INT64, [2, heads, 1])]
    if multilingual:
        frames = np.full((2, heads, 1), -1, dtype=np.int64)
        frames[:, 0, 0] = [2, 5]
        advance_nodes.append(constant("token_frames", frames))
        advance_outputs.append(helper.make_tensor_value_info("token_frames", TensorProto.INT64, [2, heads, 1]))
    graph = helper.make_graph(
        advance_nodes, "advance",
        [helper.make_tensor_value_info("projected", TensorProto.FLOAT, [heads, 1, 8, 320]),
         helper.make_tensor_value_info("lengths", TensorProto.INT64, [1])],
        advance_outputs,
    )
    advance = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 17)], ir_version=8)
    advance_name = "multilingual_v2_rnnt_advance.onnx" if multilingual else "rnnt_advance.onnx"
    onnx.save(advance, directory / advance_name)

    specs = tuple(
        replace(asset, sha256=hashlib.sha256((directory / asset.filename).read_bytes()).hexdigest())
        for asset in zapformer_onnx.EXPORTS[name]
    )
    monkeypatch.setitem(zapformer_onnx.EXPORTS, name, specs)
    monkeypatch.setattr(model_cache, "resolve_bundled_snapshot", lambda *_a, **_kw: None)
    monkeypatch.setattr(model_cache, "hf_repo_is_cached", lambda *_a, **_kw: False)
    monkeypatch.setenv("HF_HUB_OFFLINE", "1")
    return model, root, directory


def make_backend(model, root):
    return OnnxBackend(
        model=model, provider="cpu", model_dir=str(root), segmentation_mode="fixed_chunks",
        available_provider_probe=lambda: ("CPUExecutionProvider",),
    )


@pytest.mark.parametrize("provider", ["auto", "coreml"])
def test_coreml_sessions_use_the_export_compatible_format(tiny_export, monkeypatch, provider):
    import onnxruntime as ort

    from src.core.asr import onnx_backend
    from src.core.asr.onnx_provider import resolve_onnx_providers

    model, root, _directory = tiny_export
    choices = ("CoreMLExecutionProvider", "CPUExecutionProvider")
    sessions = []

    def resolve_for_macos(requested, *, available):
        return resolve_onnx_providers(requested, available=available, platform_name="darwin")

    def capture_session(path, *, sess_options, providers):
        sessions.append(providers)

    monkeypatch.setattr(onnx_backend, "resolve_onnx_providers", resolve_for_macos)
    monkeypatch.setattr(ort, "InferenceSession", capture_session)
    backend = OnnxBackend(
        model=model, provider=provider, model_dir=str(root), available_provider_probe=lambda: choices,
    )

    assert backend.load()
    expected = [(choices[0], {
        "ModelFormat": "NeuralNetwork", "MLComputeUnits": "ALL", "RequireStaticInputShapes": "1",
    })]
    if provider == "auto":
        expected.append(choices[1])
    assert sessions == [expected, expected]
    assert backend.capabilities().provider == "CoreMLExecutionProvider"


@pytest.mark.parametrize("provider", ["coreml", "cpu"])
def test_coreml_long_mask_keeps_original_length(tiny_export, monkeypatch, provider):
    import onnxruntime as ort

    model, root, _ = tiny_export
    backend = OnnxBackend(
        model=model, provider=provider, model_dir=str(root),
        available_provider_probe=lambda: ("CoreMLExecutionProvider", "CPUExecutionProvider"),
    )
    create_session = ort.InferenceSession

    def cpu_session(path, *, sess_options, providers):
        return create_session(path, sess_options=sess_options, providers=["CPUExecutionProvider"])

    monkeypatch.setattr(ort, "InferenceSession", cpu_session)
    assert backend.load()
    adapter = backend.model
    run = adapter.encoder.run
    captured = []

    def capture(names, inputs):
        captured.append(inputs)
        return run(names, inputs)

    monkeypatch.setattr(adapter.encoder, "run", capture)
    for frames in (741, 2048, 2049, 2499, 2500):
        features = np.ones((1, 64, frames), dtype=np.float32)
        lengths = np.array([frames], dtype=np.int64)
        adapter.preprocessor = lambda *_args, x=features, n=lengths: (x, n)
        adapter.recognize(np.zeros(16000, dtype=np.float32))
        inputs = captured[-1]
        padded = model == "multilingual_v2_rnnt" and provider == "coreml" and frames in (2049, 2499)
        assert inputs["audio_signal"].shape == (1, 64, frames + int(padded))
        assert inputs["length"].tolist() == [frames]
        np.testing.assert_array_equal(inputs["audio_signal"][..., :frames], features)
        if padded:
            assert not inputs["audio_signal"][..., -1].any()


def test_real_frontend_encoder_decoder_and_longform(tiny_export, tmp_path):
    model, root, _directory = tiny_export
    backend = make_backend(model, root)
    assert backend.load()
    assert backend.capabilities().quantization == "int8"
    rng = np.random.default_rng(42)
    audio = rng.normal(0, 0.2, 32_000).astype(np.float32)
    path = tmp_path / "speech.wav"
    sf.write(path, audio, 16_000, subtype="FLOAT")
    segments = backend.transcribe_longform(str(path))
    assert len(segments) == 1
    assert segments[0]["transcription"] == "hello world"
    assert segments[0]["boundaries"] == (0.0, 2.0)
    if model == "v4_rnnt":
        assert "words" not in segments[0]
    else:
        assert [word["text"] for word in segments[0]["words"]] == ["hello", "world"]
        # The decoder reports emission frames 2 and 5. Playback compensates
        # for the 160 ms lag once and never seeks before the window.
        decoded = backend.model.recognize(audio, sample_rate=16_000)
        assert decoded.timestamps == pytest.approx([0.08, 0.20])
        assert [word["start"] for word in segments[0]["words"]] == pytest.approx([0.0, 0.04])
        shifted = backend.transcribe_window(audio, 16_000, 32_000)
        assert [word["start"] for word in shifted[0]["words"]] == pytest.approx([2.0, 2.04])
    # The output comes from actual frontend values, not a canned model response.
    silent = backend.transcribe_window(np.zeros(16_000, dtype=np.float32), 16_000, 0)
    assert silent[0]["transcription"] == "goodbye world"


def test_corrupt_or_missing_local_asset_fails_closed(tiny_export):
    model, root, directory = tiny_export
    asset = zapformer_onnx.EXPORTS[zapformer_onnx._V4 if model == "v4_rnnt" else zapformer_onnx._MULTI][0]
    path = directory / asset.filename
    path.write_bytes(b"not the pinned graph")
    logs = []
    assert not make_backend(model, root).load(logger=logs.append)
    assert any("SHA-256" in line for line in logs)
    path.unlink()
    # A flat directory is a complete user-supplied export, never a network target.
    logs.clear()
    assert not make_backend(model, directory).load(logger=logs.append)
    assert any("Missing ONNX model file" in line for line in logs)


def test_non_int8_quantization_is_rejected(tiny_export):
    model, root, _directory = tiny_export
    backend = OnnxBackend(model=model, provider="cpu", quantization="fp16", model_dir=str(root),
                          available_provider_probe=lambda: ("CPUExecutionProvider",))
    logs = []
    assert not backend.load(logger=logs.append)
    assert any("INT8" in line for line in logs)


def test_managed_download_pins_all_assets_and_reuses_them_offline(tiny_export, tmp_path, monkeypatch):
    import shutil

    import huggingface_hub

    from src.core.asr.models import onnx_model_name

    model, _root, source = tiny_export
    target_root = tmp_path / "downloaded"
    calls = []

    def download(*, repo_id, revision, filename, local_dir, local_files_only):
        calls.append((repo_id, revision, filename, local_files_only))
        destination = Path(local_dir) / filename
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source / filename, destination)
        return str(destination)

    monkeypatch.setattr(huggingface_hub, "hf_hub_download", download)
    monkeypatch.delenv("HF_HUB_OFFLINE", raising=False)
    assert make_backend(model, target_root).load()
    expected = zapformer_onnx.EXPORTS[onnx_model_name(model)]
    assert calls == [(a.repo, a.revision, a.filename, False) for a in expected]

    monkeypatch.setenv("HF_HUB_OFFLINE", "1")
    monkeypatch.setattr(huggingface_hub, "hf_hub_download", lambda **_kwargs: pytest.fail("network requested"))
    backend = make_backend(model, target_root)
    assert backend.load()
    result = backend.transcribe_window(np.zeros(16_000, dtype=np.float32), 16_000, 0)
    assert result[0]["transcription"] == "goodbye world"


def test_new_models_download_into_selected_hub_when_no_onnx_root(tiny_export, tmp_path, monkeypatch):
    import shutil

    import huggingface_hub

    model, _root, source = tiny_export
    selected_hub = tmp_path / "chosen data" / "models" / "huggingface" / "hub"
    monkeypatch.setenv("HF_HUB_CACHE", str(selected_hub))
    monkeypatch.delenv("HF_HUB_OFFLINE", raising=False)
    calls = []

    def download(*, repo_id, revision, filename, local_dir, local_files_only, cache_dir):
        assert local_dir is None and not local_files_only
        calls.append(Path(cache_dir))
        target = Path(cache_dir) / repo_id.replace("/", "--") / revision / filename
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source / filename, target)
        return str(target)

    monkeypatch.setattr(huggingface_hub, "hf_hub_download", download)
    backend = OnnxBackend(
        model=model, provider="cpu", model_dir=None, segmentation_mode="fixed_chunks",
        available_provider_probe=lambda: ("CPUExecutionProvider",),
    )
    assert backend.load()
    assert calls and all(path == selected_hub for path in calls)
    assert backend.transcribe_window(np.zeros(16_000, dtype=np.float32), 16_000, 0)


def test_download_command_loads_selected_export(tiny_export):
    from download_models import download_onnx_models

    model, root, _directory = tiny_export
    downloaded, failed = download_onnx_models(
        [model], model_dir=str(root), provider="cpu",
        available_provider_probe=lambda: ("CPUExecutionProvider",),
    )
    assert downloaded == [model]
    assert failed == []


def test_frozen_and_tui_requirements_include_sentencepiece():
    portable = Path("packaging/gigaam_app_portable.spec").read_text(encoding="utf-8")
    intel = Path("packaging/gigaam_app_mac_x86_64.spec").read_text(encoding="utf-8")
    assert "collect_required('sentencepiece')" in portable
    assert '"sentencepiece"' in intel
    for requirement in ("requirements.txt", "requirements-tui.txt", "requirements-macos-x86_64.txt"):
        assert "sentencepiece==0.2.1" in Path(requirement).read_text(encoding="utf-8")


@pytest.mark.parametrize("model", ["v4_rnnt", "multilingual_v2_rnnt"])
def test_real_pinned_model_on_speech_when_requested(model):
    import os

    if os.environ.get("GIGAAM_TEST_REAL_ONNX") != "1":
        pytest.skip("set GIGAAM_TEST_REAL_ONNX=1 to run the real pinned graphs")
    backend = OnnxBackend(
        model=model, provider="cpu", model_dir=os.environ.get("ONNX_MODEL_DIR"),
        segmentation_mode="fixed_chunks",
    )
    logs = []
    assert backend.load(logger=logs.append), "\n".join(logs)
    segments = backend.transcribe_longform("tests/fixtures/liquid_smoke.wav")
    assert segments and any(segment["transcription"].strip() for segment in segments)
    if model == "v4_rnnt":
        assert all("words" not in segment for segment in segments)
    else:
        assert any(segment.get("words") for segment in segments)


@pytest.mark.parametrize("provider", ["coreml", "auto"])
def test_real_multilingual_coreml_batch_and_long_window(provider):
    import os

    if os.environ.get("GIGAAM_TEST_REAL_ONNX") != "1":
        pytest.skip("set GIGAAM_TEST_REAL_ONNX=1 to run the real pinned graphs")
    ort = pytest.importorskip("onnxruntime")
    if "CoreMLExecutionProvider" not in ort.get_available_providers():
        pytest.skip("Core ML is unavailable")
    backend = OnnxBackend(
        model="multilingual_v2_rnnt", provider=provider, model_dir=os.environ.get("ONNX_MODEL_DIR"),
        segmentation_mode="fixed_chunks",
    )
    logs = []
    assert backend.load(logger=logs.append), "\n".join(logs)
    clip = "tests/fixtures/liquid_smoke.wav"
    assert backend.transcribe_longform(clip)
    assert backend.capabilities().provider == "CoreMLExecutionProvider", "\n".join(logs)
    assert "CoreMLExecutionProvider" in backend.model.encoder.get_providers()
    # 25 секунд при 16 кГц дают 2499 кадров до выравнивания маски.
    audio, rate = sf.read(clip, dtype="float32")
    encoder = backend.model.encoder
    assert backend.transcribe_window(np.resize(audio, 25 * rate), rate, 0)
    # Успешный текст сам по себе не исключает скрытый повтор на CPU.
    assert backend.model.encoder is encoder
    assert backend.capabilities().provider == "CoreMLExecutionProvider", "\n".join(logs)
    assert encoder.get_providers()[0] == "CoreMLExecutionProvider"


def test_v4_ctc_collapses_repeats_before_blank_removal(monkeypatch, tmp_path):
    ort = pytest.importorskip("onnxruntime")
    pytest.importorskip("onnx_asr")
    vocab = tmp_path / "gigaam_ctc_vocab.txt"
    chars = [" ", "л", "а"] + ["б"] * 142 + ["<blk>"]
    vocab.write_text("".join(f"{ch} {i}\n" for i, ch in enumerate(chars)), encoding="utf-8")

    class Session:
        def run(self, names, inputs):
            assert names == ["log_probs"]
            assert inputs["features"].shape[:2] == (1, 64)
            assert inputs["feature_lengths"].dtype == np.int64
            return [np.eye(146, dtype=np.float32)[[1, 1, 145, 1, 0, 0, 2]][None, ...]]

    monkeypatch.setattr(ort, "InferenceSession", lambda *args, **kwargs: Session())
    model = zapformer_onnx.ZapformerModel(
        zapformer_onnx._CTC, {vocab.name: vocab, "gigaam_ctc_q.onnx": tmp_path / "model"}, None,
    )
    result = model.recognize(np.zeros(16000, dtype=np.float32))
    assert result.text == "лл а"
    assert result.timestamps == pytest.approx([0.0, 0.12, 0.16, 0.24])
