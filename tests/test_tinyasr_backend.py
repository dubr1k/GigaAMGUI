import numpy as np
import pytest

from src.core.asr.factory import create_backend
from src.core.asr.models import validate_asr_model

MODEL = "tinyasr-en-ru-uk"


def test_tinyasr_model_is_selected_even_with_saved_onnx_backend():
    assert validate_asr_model(MODEL) == MODEL
    backend, reason = create_backend(
        "onnx", model_name=MODEL, model_revision=MODEL,
        mlx_repo="", allow_fallback=True,
    )
    assert backend.name == "tinyasr"
    assert backend.capabilities().device == "cpu"
    assert reason is None


def test_language_candidates_are_explicit():
    from src.core.asr.models import tinyasr_decoder_language, tinyasr_language

    assert tinyasr_language(None) == "auto"
    assert tinyasr_decoder_language("auto") == b"ru"
    assert tinyasr_decoder_language("UK") == b"uk"
    with pytest.raises(ValueError, match="language"):
        tinyasr_decoder_language("xx")


def test_window_uses_absolute_timestamps_and_keeps_language(monkeypatch):
    from src.core.asr.tinyasr_backend import TinyASRBackend

    class Model:
        def decode(self, audio, language, cancel_check):
            assert language == "uk"
            yield "uk", [{"text": "Привіт!", "start": .1, "end": .5}]

    backend = TinyASRBackend()
    backend.model = Model()
    segments = backend.transcribe_window(np.zeros(16000, dtype=np.float32), 16000, 32000, language="uk")
    assert segments == [{
        "transcription": "Привіт!", "boundaries": (2.1, 2.5),
        "words": [{"text": "Привіт!", "start": 2.1, "end": 2.5}], "language": "uk",
    }]


def test_native_live_commits_last_phrase_and_retains_detected_language():
    from contextlib import contextmanager

    from src.live.tinyasr_scheduler import TinyASRScheduler
    from src.live.types import CaptureSource, PcmChunk

    class Stream:
        def push(self, audio):
            return [{"type": "language", "lang": "uk"}, {"type": "partial", "open": [
                {"text": "Привіт", "start": 0.0, "end": 0.2}], "tail": []}]

        def finish(self):
            return [{"type": "commit", "words": [{"text": "Привіт!", "start": 0.0, "end": 0.2}]}]

    @contextmanager
    def open_stream():
        yield Stream()

    finals, drafts, errors = [], [], []
    scheduler = TinyASRScheduler(open_stream, CaptureSource.MIC, "auto", finals.append, drafts.append, errors.append)
    scheduler.submit(PcmChunk(CaptureSource.MIC, 16000, 1, 16000, np.zeros((3200, 1), np.float32), 0))
    assert scheduler.close(timeout=2)
    assert not errors
    assert drafts[0].text == "Привіт"
    assert [(e.text, e.language, e.sample_start) for e in finals] == [("Привіт!", "uk", 16000)]


def test_live_finalizes_when_wasapi_sends_no_silence_packets(monkeypatch):
    from contextlib import contextmanager
    from threading import Event

    from src.live import tinyasr_scheduler
    from src.live.types import CaptureSource, PcmChunk

    monkeypatch.setattr(tinyasr_scheduler, "IDLE_FINAL_SECONDS", 0.05, raising=False)
    finals, errors = [], []
    finished = Event()

    class Stream:
        def push(self, audio):
            return [{"type": "partial", "open": [{"text": "test", "start": 0, "end": .1}], "tail": []}]

        def finish(self):
            return [{"type": "commit", "words": [{"text": "test", "start": 0, "end": .1}]}]

    @contextmanager
    def open_stream():
        yield Stream()

    def on_final(entry):
        finals.append(entry)
        finished.set()

    scheduler = tinyasr_scheduler.TinyASRScheduler(
        open_stream, CaptureSource.SYSTEM, "en", on_final, lambda event: None, errors.append)
    try:
        scheduler.submit(PcmChunk(CaptureSource.SYSTEM, 16000, 1, 16000, np.zeros((3200, 1), np.float32), 0))
        assert finished.wait(1), "phrase remained a draft without further audio"
        finished.clear()
        scheduler.submit(PcmChunk(CaptureSource.SYSTEM, 16000, 1, 48000, np.zeros((3200, 1), np.float32), 0))
        assert finished.wait(1)
    finally:
        assert scheduler.close(timeout=2)
    assert not errors
    assert [entry.sample_start for entry in finals] == [16000, 48000]


def test_tinyasr_diagnostics_use_its_own_model_cache(monkeypatch, tmp_path):
    from src.core.asr import tinyasr_backend
    from src.core.model_loader import ModelLoader

    class Model:
        asset_root = tmp_path / "bundle"

    monkeypatch.setattr(tinyasr_backend, "NativeTinyASR", lambda logger, language: Model())
    monkeypatch.setattr(tinyasr_backend, "TinyLanguageIdentifier", lambda logger: object())
    loader = ModelLoader(requested_backend="onnx", model_revision=MODEL)
    assert loader.load_model()
    diagnostic = loader.diagnostics()
    assert diagnostic["repo"] == "dkaraush/tinyasr"
    assert diagnostic["cache_root"] == str(Model.asset_root)
    assert diagnostic["active_backend"] == "tinyasr"
    assert diagnostic["device"] == "cpu" and diagnostic["quantization"] == "int4"
    assert diagnostic["fallback_reason"] is None


def test_auto_uses_confident_audio_language_and_redecodes_complete_window():
    from src.core.asr.tinyasr_backend import TinyASRBackend

    class Model:
        def decode(self, audio, language, cancel_check):
            yield ("uk" if language == "auto" else language), [
                {"text": "Привет!" if language == "ru" else "Привіт!", "start": 0.1, "end": 0.8}]

    class Identifier:
        def identify(self, audio):
            return "ru"

    backend = TinyASRBackend()
    backend.model = Model()
    backend._lid = Identifier()
    audio = np.zeros(16000, np.float32)
    result = backend.transcribe_window(audio, 16000, 0, language="auto")
    assert [(s["language"], s["transcription"]) for s in result] == [("ru", "Привет!")]
    manual = backend.transcribe_window(audio, 16000, 0, language="uk")
    assert [(s["language"], s["transcription"]) for s in manual] == [("uk", "Привіт!")]


def test_rest_api_rejects_unsupported_tinyasr_language():
    from src.services.transcription_api import BackendError, TranscribeOptions, prepare_options

    with pytest.raises(BackendError) as error:
        prepare_options(TranscribeOptions(model=MODEL, language="xx"), None)
    assert error.value.param == "language"


def test_native_file_cancelled_before_handle_creation():
    from threading import RLock

    from src.core.asr.tinyasr_native import NativeTinyASR
    from src.utils.cancellation import ProcessingCancelled

    native = NativeTinyASR.__new__(NativeTinyASR)
    native._lock = RLock()
    native._models = 1
    native._sessions = 0
    native._closing = False

    class Lib:
        def tinyasr_file_new(self, *args):
            pytest.fail("cancelled decode must not create a decoder")

        def tinyasr_free(self, model):
            pass

    native._lib = Lib()
    with pytest.raises(ProcessingCancelled):
        list(native.decode(np.zeros(1600, np.float32), "ru", lambda: True))
    native.close()


def test_native_file_keeps_model_alive_until_handle_is_released():
    from threading import RLock

    from src.core.asr.tinyasr_native import NativeTinyASR

    calls = []

    class Lib:
        def tinyasr_file_new(self, *args):
            return 2

        def tinyasr_file_push(self, handle, data, size):
            assert handle == 2 and size == 16000

        def tinyasr_file_next(self, handle):
            return b'[{"text":"test","start":0,"end":0.5}]'

        def tinyasr_file_lang(self, handle):
            return b"en"

        def tinyasr_file_free(self, handle):
            calls.append("file")

        def tinyasr_free(self, model):
            calls.append("model")

    native = NativeTinyASR.__new__(NativeTinyASR)
    native._lib = Lib()
    native._lock = RLock()
    native._models = 1
    native._sessions = 0
    native._closing = False
    iterator = native.decode(np.zeros(16000, np.float32), "en")
    assert next(iterator)[0] == "en"
    native.close()
    assert calls == []
    iterator.close()
    assert calls == ["file", "model"]


def test_aborted_live_correction_does_not_publish_a_late_final():
    from contextlib import contextmanager
    from threading import Event

    from src.live.tinyasr_scheduler import TinyASRScheduler
    from src.live.types import CaptureSource, PcmChunk

    correcting = Event()
    released = Event()
    finals = []

    class Stream:
        def push(self, audio):
            return [{"type": "language", "lang": "uk"}, {"type": "commit", "words": [
                {"text": "Привіт", "start": 0.0, "end": 0.2}]}]

        def finish(self):
            return []

    @contextmanager
    def open_stream():
        yield Stream()

    def correct(audio, language):
        correcting.set()
        assert released.wait(5)
        return "ru", "Привет"

    scheduler = TinyASRScheduler(open_stream, CaptureSource.MIC, "auto", finals.append, lambda e: None,
                                 pytest.fail, correct=correct)
    try:
        scheduler.submit(PcmChunk(CaptureSource.MIC, 16000, 1, 0, np.zeros((3200, 1), np.float32), 0))
        assert correcting.wait(5)
        scheduler.abort()
    finally:
        released.set()
        assert scheduler.close(timeout=5)
    assert finals == []


def test_mcp_diarized_segments_preserve_each_language():
    from src.services.transcription_api import TranscribeOptions, render_result

    result = {"language": "ru", "languages": ["ru", "uk"], "media_duration": 4,
              "utterances": [{"transcription": "Привет", "boundaries": (0, 2), "language": "ru", "speaker": "A"},
                             {"transcription": "Привіт", "boundaries": (2, 4), "language": "uk", "speaker": "A"}]}
    response = render_result(result, TranscribeOptions(model=MODEL, format="diarized", language="auto"))
    assert [segment["language"] for segment in response["segments"]] == ["ru", "uk"]


def test_offline_bundle_reads_all_valid_assets_without_writing_cache(tmp_path, monkeypatch):
    import hashlib

    from src.utils import tinyasr_assets as assets

    root = tmp_path / "bundle" / "tinyasr" / assets.REVISION
    root.mkdir(parents=True)
    cache = tmp_path / "cache"
    def asset(name):
        data = name.encode()
        (root / name).write_bytes(data)
        return name, 0, "", len(data), hashlib.sha256(data).hexdigest()
    files = (asset("asr.tzf"), asset("vad.onnx"), asset("lid.bin"))
    monkeypatch.setattr(assets, "ASSETS", files[:2])
    monkeypatch.setattr(assets, "LID_ASSET", files[2])
    monkeypatch.setattr("src.utils.runtime_manager.bundled_hf_cache_dir", lambda: tmp_path / "bundle")
    monkeypatch.setattr(assets, "model_dir", lambda: cache)
    monkeypatch.setattr(assets, "hf_hub_offline", lambda: True)
    assert assets.missing_resources() == ()
    assert assets.ensure_assets() == (root / "asr.tzf", root / "vad.onnx")
    assert assets.ensure_language_model() == root / "lid.bin"
    assert not cache.exists()
    (root / "lid.bin").write_bytes(b"bad")
    assert "lid.bin" in assets.missing_resources()
    with pytest.raises(RuntimeError, match="offline.*lid.bin"):
        assets.ensure_language_model()


def test_uncertain_segment_is_not_relabelled_by_other_segments_in_auto_mode():
    from src.core.asr.tinyasr_backend import TinyASRBackend

    class Model:
        def decode(self, audio, language, cancel_check):
            if len(audio) == 10 * 16000:
                yield "uk", [{"text": "Привіт", "start": 1.0, "end": 4.0}]
                yield "en", [{"text": "Hello", "start": 5.0, "end": 8.0}]
            else:
                yield "ru", [{"text": "Привет", "start": .5, "end": 3.5}]

    class Identifier:
        def identify(self, audio):
            return "ru" if np.mean(audio) < 0.5 else None

    backend = TinyASRBackend()
    backend.model = Model()
    backend._lid = Identifier()
    audio = np.concatenate((np.zeros(16000 * 5, np.float32), np.ones(16000 * 5, np.float32)))
    result = backend.transcribe_window(audio, 16000, 0, language="auto")
    assert [(s["language"], s["transcription"]) for s in result] == [("ru", "Привет"), ("en", "Hello")]


def test_longform_keeps_boundary_word_once_and_cancels_before_next_window(tmp_path, monkeypatch):
    import soundfile as sf

    from src.core.asr import tinyasr_backend
    from src.utils.cancellation import ProcessingCancelled

    monkeypatch.setattr(tinyasr_backend, "WINDOW_SECONDS", 2)
    monkeypatch.setattr(tinyasr_backend, "CONTEXT_SECONDS", 1)
    sample = np.zeros(4 * 16000, np.float32)
    sf.write(tmp_path / "test.wav", sample, 16000)
    calls = []

    class Model:
        def decode(self, audio, language, cancel_check):
            # The two contexts see the same word centered on the 2 s boundary.
            offset = 0 if len(calls) % 2 == 0 else 1
            calls.append(language)
            yield language, [{"text": "word", "start": 1.8 - offset, "end": 2.2 - offset}]
    backend = tinyasr_backend.TinyASRBackend()
    backend.model = Model()
    result = backend.transcribe_longform(tmp_path / "test.wav", language="en")
    assert [word for s in result for word in s["words"]] == [{"text": "word", "start": 2.0, "end": 2.2}]
    assert calls == ["en", "en"]
    calls.clear()
    with pytest.raises(ProcessingCancelled):
        backend.transcribe_longform(tmp_path / "test.wav", cancel_check=lambda: bool(calls), language="uk")
    assert calls == ["uk"]


def test_tinylid_close_waits_for_native_inference():
    from threading import Event, RLock, Thread

    from src.core.asr.tinyasr_lid import TinyLanguageIdentifier

    started, release, freed = Event(), Event(), Event()
    outcomes = []

    class Lib:
        def tinylid_predict(self, *args):
            started.set()
            assert release.wait(5)
            assert not freed.is_set(), "model freed during infer"
            return 0

        def tinylid_free(self, model):
            freed.set()

    identifier = TinyLanguageIdentifier.__new__(TinyLanguageIdentifier)
    identifier._model = 1
    identifier._lib = Lib()
    identifier._languages = ["ru", "uk", "en"]
    identifier._lock = RLock()
    def infer():
        outcomes.append(identifier.identify(np.zeros(16000, np.float32)))
    infer_thread = Thread(target=infer)
    close_thread = Thread(target=identifier.close)
    infer_thread.start()
    assert started.wait(5)
    close_thread.start()
    try:
        assert not freed.wait(.1)
    finally:
        release.set()
        infer_thread.join(5)
        close_thread.join(5)
    assert outcomes == [None]
    assert freed.is_set()
    with pytest.raises(RuntimeError, match="closed"):
        identifier.identify(np.zeros(16000, np.float32))


def test_native_stream_cannot_be_used_after_context_closed():
    from threading import RLock

    from src.core.asr.tinyasr_native import NativeTinyASR

    class Lib:
        def tinyasr_session_new(self, *args):
            return 2

        def tinyasr_session_free(self, handle):
            pass

        def tinyasr_session_finish(self, handle):
            pytest.fail("closed streaming handle used")

        def tinyasr_free(self, handle):
            pass

    native = NativeTinyASR.__new__(NativeTinyASR)
    native._lib = Lib()
    native._lock = RLock()
    native._models = 1
    native._sessions = 0
    native._closing = False
    with native.streaming("en") as stream:
        pass
    with pytest.raises(RuntimeError, match="closed"):
        stream.finish()
    native.close()


def test_tinyasr_load_failure_does_not_switch_to_other_asr(monkeypatch):
    from src.core.asr import tinyasr_backend
    from src.core.model_loader import ModelLoader

    def fail(*args, **kwargs):
        raise RuntimeError("missing pinned native library")

    monkeypatch.setattr(tinyasr_backend, "NativeTinyASR", fail)
    loader = ModelLoader(requested_backend="auto", model_revision=MODEL, allow_fallback=True)
    assert not loader.load_model()
    assert loader.active_backend == "tinyasr"
    assert loader.diagnostics()["error"] == "missing pinned native library"
    assert loader.diagnostics()["fallback_reason"] is None
