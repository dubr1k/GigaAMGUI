"""Progress orchestration tests for the transcription processor."""

from pathlib import Path

import pytest

from src.core.processor import TranscriptionProcessor
from src.core.progress import ProgressEvent
from src.core.subtitles import SubtitleOptions

_HF_TOKEN = "hf_test"


@pytest.fixture(autouse=True)
def _forbid_diarization_backend_creation(monkeypatch):
    def unexpected_factory(*_args, **_kwargs):
        pytest.fail("processor progress tests must not create real diarization backends")

    monkeypatch.setattr(
        "src.core.diarization.factory.create_diarization_backend",
        unexpected_factory,
    )


class DummyStats:
    def estimate_processing_time(self, filepath, media_duration):
        return 0.0


class DummyLoader:
    def __init__(self, events):
        self.events = events

    def transcribe_longform(self, audio_path, progress_callback=None):
        for value in self.events:
            if progress_callback:
                progress_callback(value, value, value)
        return [{"transcription": "hi", "boundaries": (0.0, 1.0)}]


class DummyLoaderRegression:
    def transcribe_longform(self, audio_path, progress_callback=None):
        if progress_callback:
            progress_callback(0.6, 6.0, 10.0)
            progress_callback(0.2, 2.0, 10.0)
        return [{"transcription": "hi", "boundaries": (0.0, 1.0)}]


class DummyLoaderFailure:
    def transcribe_longform(self, audio_path, progress_callback=None):
        raise RuntimeError("boom")


class DummyLoaderEmpty:
    def transcribe_longform(self, audio_path, progress_callback=None):
        if progress_callback:
            progress_callback(0.75, 3.0, 4.0)
        return []


class DummyDiarizationManager:
    backend = "pyannote-community"
    hf_token = _HF_TOKEN

    def __init__(self):
        self.calls = []

    def diarize(self, audio_path, num_speakers=None, progress_callback=None):
        self.calls.append(audio_path)
        if progress_callback:
            progress_callback(None, None, None)
            progress_callback(0.2, 1.0, 5.0)
            progress_callback(1.0, 5.0, 5.0)
        return [object()]

    def map_speakers_to_transcription(self, utterances, speaker_segments):
        for item in utterances:
            item["speaker"] = "Спикер №1"
        return utterances


class EmptyDiarizationManager:
    backend = "pyannote-community"
    hf_token = _HF_TOKEN

    def __init__(self):
        self.calls = []

    def diarize(self, audio_path, num_speakers=None, progress_callback=None):
        self.calls.append(audio_path)
        return []

    def map_speakers_to_transcription(self, utterances, speaker_segments):
        raise AssertionError("empty speaker timeline must not be mapped")


class DummyLoaderWithValue:
    def transcribe_longform(self, audio_path, progress_callback=None):
        if progress_callback:
            progress_callback(0.33, 0.0, 0.0)
            progress_callback(0.66, 2.0, 3.0)
            progress_callback(1.0, 3.0, 3.0)
        return [{"transcription": "x", "boundaries": (0.0, 3.0)}]


class DummyLoaderChunks:
    def transcribe_longform(self, audio_path, progress_callback=None):
        if progress_callback:
            progress_callback(1.0, 20.0, 20.0)
        return [
            {"transcription": "Первая часть фразы", "boundaries": (0.0, 10.0)},
            {"transcription": "продолжается без разрыва.", "boundaries": (10.0, 20.0)},
        ]


class FailingDiarizationManager:
    backend = "pyannote-community"
    hf_token = _HF_TOKEN

    def diarize(self, audio_path, num_speakers=None, progress_callback=None):
        raise RuntimeError("diarization failed")


class FailingSortformerOnnxManager(FailingDiarizationManager):
    backend = "sortformer"


def _prepare_inputs(tmp_path: Path) -> Path:
    path = tmp_path / "in.wav"
    path.write_bytes(b"stub")
    return path


def _run_process(processor, path, output_formats=None, enable_diarization=False, loader=None):
    events: list[ProgressEvent] = []
    output_formats = output_formats or ["txt"]

    def progress_cb(event: ProgressEvent):
        events.append(event)

    if loader is not None:
        processor.model_loader = loader

    processor.progress_callback = progress_cb
    result = processor.process_file(
        filepath=str(path),
        output_dir=str(path.parent),
        file_index=0,
        total_files=1,
        original_filename=path.name,
        output_formats=output_formats,
        enable_diarization=enable_diarization,
        diarization_backend="pyannote",
    )
    return result, events


def _collect_stage_progress(events, stage):
    return [ev.file_progress for ev in events if ev.stage == stage]


def _collect_events(events, stage):
    return [ev for ev in events if ev.stage == stage]


def test_processor_progress_without_diarization(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    processor = TranscriptionProcessor(DummyLoader([0.0, 0.5, 1.0]), DummyStats())

    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *args, **kwargs: str(path))
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 10.0)

    result, events = _run_process(processor, path, output_formats=["txt", "md"])

    assert result["success"]
    assert [ev.stage for ev in events][:2] == ["preparing", "conversion"]
    assert "export" in [ev.stage for ev in events]
    assert "finalizing" == events[-1].stage
    assert events[-1].file_progress == 1.0
    assert _collect_stage_progress(events, "conversion")[-1] == 0.12
    assert _collect_stage_progress(events, "preprocessing")[-1] == 0.15
    assert _collect_stage_progress(events, "transcription")[-1] >= 0.95
    assert _collect_stage_progress(events, "finalizing")[-1] == 1.0

    file_progress = [ev.file_progress for ev in events]
    assert file_progress == sorted(file_progress)


def test_processor_passes_probed_duration_to_converter(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    processor = TranscriptionProcessor(DummyLoader([1.0]), DummyStats())
    captured = {}

    def convert(*args, **kwargs):
        captured.update(kwargs)
        return str(path)

    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", convert)
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 42.0)

    result, _events = _run_process(processor, path)

    assert result["success"]
    assert captured["media_duration"] == 42.0


def test_processor_passes_subtitle_options_to_srt_export(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    processor = TranscriptionProcessor(DummyLoader([1.0]), DummyStats())
    captured = {}
    options = SubtitleOptions(max_line_count=1, max_line_width=40)

    monkeypatch.setattr(
        processor.audio_converter,
        "convert_to_wav",
        lambda *args, **kwargs: str(path),
    )
    monkeypatch.setattr(
        "src.core.processor.AudioConverter.get_media_duration",
        lambda _path: 1.0,
    )

    def generate_srt(utterances, subtitle_options=None):
        captured["options"] = subtitle_options
        return "subtitle"

    monkeypatch.setattr(processor, "_generate_srt", generate_srt)

    result = processor.process_file(
        filepath=str(path),
        output_dir=str(tmp_path),
        file_index=0,
        total_files=1,
        output_formats=["srt"],
        subtitle_options=options,
    )

    assert result["success"]
    assert captured["options"] is options


def test_processor_progress_with_diarization(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    manager = DummyDiarizationManager()
    processor = TranscriptionProcessor(
        DummyLoaderWithValue(),
        DummyStats(),
        diarization_manager=manager,
        diarization_backend="pyannote",
    )
    monkeypatch.setenv("HF_TOKEN", _HF_TOKEN)

    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *args, **kwargs: str(path))
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 10.0)

    result, events = _run_process(processor, path, output_formats=["txt"], enable_diarization=True)

    assert result["success"]
    assert result["diarization"]["applied"] is True
    assert manager.calls == [str(path)]
    assert _collect_events(events, "diarization")
    assert _collect_stage_progress(events, "diarization")
    assert any(ev.stage_progress is None for ev in _collect_events(events, "diarization"))
    assert max(_collect_stage_progress(events, "diarization")) <= 1.0

    stages = [ev.stage for ev in events]
    assert stages.index("conversion") < stages.index("transcription") < stages.index("diarization") < stages.index("export")


def test_processor_transcription_progress_regression_is_clamped_to_monotonic(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    processor = TranscriptionProcessor(DummyLoaderRegression(), DummyStats())

    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *args, **kwargs: str(path))
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 10.0)

    result, events = _run_process(processor, path)

    assert result["success"]

    trans = _collect_stage_progress(events, "transcription")
    assert trans == sorted(trans)
    assert trans[0] > 0.15


def test_processor_failure_does_not_emit_completion_progress(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    processor = TranscriptionProcessor(DummyLoaderFailure(), DummyStats())

    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *args, **kwargs: str(path))
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 10.0)

    result, events = _run_process(processor, path, loader=DummyLoaderFailure())

    assert not result["success"]
    assert all(ev.file_progress < 1.0 for ev in events)


def test_processor_empty_speech_exports_and_finishes(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    processor = TranscriptionProcessor(DummyLoaderEmpty(), DummyStats())

    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *args, **kwargs: str(path))
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 5.0)

    result, events = _run_process(processor, path, output_formats=["txt"])

    assert result["success"]
    assert result["saved_files"]
    assert events[-1].file_progress == 1.0


def test_processor_multiple_output_formats_progresses_export_deterministically(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    processor = TranscriptionProcessor(DummyLoader([0.5]), DummyStats())

    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *args, **kwargs: str(path))
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 10.0)

    result, events = _run_process(processor, path, output_formats=["txt", "txt_timecodes", "md"])

    export_values = _collect_stage_progress(events, "export")
    assert export_values == sorted(export_values)
    assert export_values[0] == 0.95
    assert export_values[1:] == [0.9633333333333333, 0.9766666666666667, 0.99]
    assert all(value < 1.0 for value in export_values)
    assert result["success"]


def test_processor_preserves_existing_results_and_disambiguates_same_stem_inputs(monkeypatch, tmp_path):
    first_input = tmp_path / "first" / "meeting.wav"
    second_input = tmp_path / "second" / "meeting.mp3"
    first_input.parent.mkdir()
    second_input.parent.mkdir()
    first_input.write_bytes(b"first")
    second_input.write_bytes(b"second")
    output_dir = tmp_path / "results"
    output_dir.mkdir()
    existing_result = output_dir / "meeting.txt"
    existing_result.write_text("previous result", encoding="utf-8")

    processor = TranscriptionProcessor(DummyLoaderWithValue(), DummyStats())
    monkeypatch.setattr(
        processor.audio_converter,
        "convert_to_wav",
        lambda filepath, *_args, **_kwargs: str(filepath),
    )
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 3.0)

    first_result = processor.process_file(
        str(first_input), str(output_dir), 0, 2, output_formats=["txt"]
    )
    second_result = processor.process_file(
        str(second_input), str(output_dir), 1, 2, output_formats=["txt"]
    )

    assert first_result["saved_files"] == [str(output_dir / "meeting_1.txt")]
    assert second_result["saved_files"] == [str(output_dir / "meeting_2.txt")]
    assert existing_result.read_text(encoding="utf-8") == "previous result"
    assert (output_dir / "meeting_1.txt").read_text(encoding="utf-8") == "x"
    assert (output_dir / "meeting_2.txt").read_text(encoding="utf-8") == "x"


def test_plain_txt_joins_decoder_chunks_without_artificial_newlines(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    processor = TranscriptionProcessor(DummyLoaderChunks(), DummyStats())
    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *args, **kwargs: str(path))
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 20.0)

    result, _events = _run_process(processor, path, output_formats=["txt"])

    assert result["success"]
    assert (tmp_path / "in.txt").read_text(encoding="utf-8") == (
        "Первая часть фразы продолжается без разрыва."
    )


def test_enabled_diarization_always_exports_visible_diarized_txt(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    manager = DummyDiarizationManager()
    processor = TranscriptionProcessor(
        DummyLoaderWithValue(),
        DummyStats(),
        diarization_manager=manager,
        diarization_backend="pyannote",
    )
    monkeypatch.setenv("HF_TOKEN", _HF_TOKEN)
    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *args, **kwargs: str(path))
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 3.0)

    result, _events = _run_process(
        processor,
        path,
        output_formats=["txt"],
        enable_diarization=True,
    )

    assert result["success"]
    assert result["diarization"]["applied"] is True
    assert manager.calls == [str(path)]
    diarized = tmp_path / "in_diarize.txt"
    assert diarized in [Path(item) for item in result["saved_files"]]
    assert diarized.read_text(encoding="utf-8") == "[Спикер №1]\nx"


def test_failed_diarization_does_not_create_plain_file_with_diarized_name(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    processor = TranscriptionProcessor(
        DummyLoaderWithValue(),
        DummyStats(),
        diarization_manager=FailingDiarizationManager(),
        diarization_backend="pyannote",
    )
    monkeypatch.setenv("HF_TOKEN", _HF_TOKEN)
    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *args, **kwargs: str(path))
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 3.0)

    result, _events = _run_process(
        processor,
        path,
        output_formats=["txt", "txt_diarize"],
        enable_diarization=True,
    )

    assert result["success"]
    assert result["diarization"]["error"] == "diarization failed"
    assert not (tmp_path / "in_diarize.txt").exists()


def test_sortformer_failure_does_not_show_irrelevant_huggingface_hint(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    logs = []
    processor = TranscriptionProcessor(
        DummyLoaderWithValue(),
        DummyStats(),
        logger=logs.append,
        diarization_manager=FailingSortformerOnnxManager(),
        diarization_backend="sortformer",
    )
    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *args, **kwargs: str(path))
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 3.0)

    result = processor.process_file(
        filepath=str(path),
        output_dir=str(path.parent),
        file_index=0,
        total_files=1,
        original_filename=path.name,
        output_formats=["txt", "txt_diarize"],
        enable_diarization=True,
        diarization_backend="sortformer",
    )

    assert result["success"]
    assert result["diarization"]["error"] == "diarization failed"
    assert not any("huggingface" in line.lower() for line in logs)
    assert any("diarization failed" in line for line in logs)


def test_empty_diarization_timeline_is_reported_as_failure(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    manager = EmptyDiarizationManager()
    processor = TranscriptionProcessor(
        DummyLoaderWithValue(),
        DummyStats(),
        diarization_manager=manager,
        diarization_backend="pyannote",
    )
    monkeypatch.setenv("HF_TOKEN", _HF_TOKEN)
    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *args, **kwargs: str(path))
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 3.0)

    result, _events = _run_process(
        processor,
        path,
        output_formats=["txt", "txt_diarize"],
        enable_diarization=True,
    )

    assert result["success"]
    assert manager.calls == [str(path)]
    assert result["diarization"]["applied"] is False
    assert "не вернул ни одного" in result["diarization"]["error"]
    assert not (tmp_path / "in_diarize.txt").exists()


def test_injected_pyannote_manager_is_replaced_after_token_change(monkeypatch):
    monkeypatch.setenv("HF_TOKEN", _HF_TOKEN)
    initial_manager = DummyDiarizationManager()
    replacement_manager = DummyDiarizationManager()
    replacement_manager.hf_token = "hf_changed"
    calls = []

    def fake_factory(backend, **kwargs):
        calls.append((backend, kwargs["hf_token"]))
        return replacement_manager

    monkeypatch.setattr(
        "src.core.diarization.factory.create_diarization_backend",
        fake_factory,
    )
    processor = TranscriptionProcessor(
        DummyLoaderWithValue(),
        DummyStats(),
        diarization_manager=initial_manager,
        diarization_backend="pyannote",
    )

    assert processor.diarization_manager is initial_manager
    assert not calls
    monkeypatch.setenv("HF_TOKEN", "hf_changed")
    assert processor.diarization_manager is replacement_manager
    assert calls == [("pyannote-community", "hf_changed")]


def test_legacy_pyannote_uses_local_community_without_hf_token(monkeypatch, tmp_path):
    path = _prepare_inputs(tmp_path)
    manager = DummyDiarizationManager()
    manager.hf_token = None
    processor = TranscriptionProcessor(
        DummyLoaderWithValue(), DummyStats(),
        diarization_manager=manager, diarization_backend="pyannote",
    )
    monkeypatch.delenv("HF_TOKEN", raising=False)
    monkeypatch.setattr(processor.audio_converter, "convert_to_wav", lambda *args, **kwargs: str(path))
    monkeypatch.setattr("src.core.processor.AudioConverter.get_media_duration", lambda _path: 3.0)

    result, _events = _run_process(
        processor,
        path,
        output_formats=["txt"],
        enable_diarization=True,
    )

    assert result["success"]
    assert result["diarization"] == {
        "requested": True,
        "applied": True,
        "backend": "pyannote-community",
        "error": None,
    }
