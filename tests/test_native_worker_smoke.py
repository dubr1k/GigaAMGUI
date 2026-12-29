import base64
import io
import json
import subprocess
import sys
from array import array
from pathlib import Path

import pytest

from scripts import native_worker_smoke
from scripts.native_worker_smoke import pcm_chunks


def test_pcm_chunks_are_100ms_int16_base64_with_contiguous_seq():
    samples = array("h", range(-4000, 4000))  # 0.5 s at 16 kHz

    chunks = list(pcm_chunks(samples, 16_000))

    assert [c["seq"] for c in chunks] == list(range(len(chunks)))
    assert [c["sample_offset"] for c in chunks][:3] == [0, 1600, 3200]
    assert all(c["type"] == "live_audio" and c["source"] == "mic" for c in chunks)
    first = base64.b64decode(chunks[0]["pcm"])
    assert len(first) == 1600 * 2
    assert int.from_bytes(first[:2], "little", signed=True) == -4000
    assert chunks[1]["timestamp_ns"] == 100_000_000


def test_pcm_chunks_can_continue_a_sequence():
    tail = array("h", bytes(3200 * 2))

    chunks = list(pcm_chunks(tail, 16_000, first_seq=7, first_offset=11_200))

    assert [c["seq"] for c in chunks] == [7, 8]
    assert [c["sample_offset"] for c in chunks] == [11_200, 12_800]


@pytest.mark.parametrize("live", [False, True])
@pytest.mark.parametrize("selected", [None, "v4_rnnt", "multilingual_v2_rnnt", "multilingual_ctc"])
def test_cli_forwards_selected_model_and_preserves_default(tmp_path, monkeypatch, live, selected):
    companion = tmp_path / "worker"
    clip = tmp_path / "clip.wav"
    companion.touch()
    clip.touch()
    monkeypatch.setattr(native_worker_smoke.os, "access", lambda *_args: True)
    calls = []

    def run(*args, **kwargs):
        calls.append(kwargs)
        return 0

    monkeypatch.setattr(native_worker_smoke, "run_smoke", run)
    monkeypatch.setattr(native_worker_smoke, "run_live_smoke", run)
    argv = [str(companion), str(clip), str(tmp_path / "output")]
    if live:
        argv.append("--live")
    if selected:
        argv.extend(["--model", selected])
    assert native_worker_smoke.main(argv) == 0
    assert calls[0]["model"] == (selected or "v3_e2e_rnnt")


@pytest.mark.parametrize("live", [False, True])
@pytest.mark.parametrize("model", ["v4_rnnt", "multilingual_v2_rnnt", "multilingual_ctc"])
def test_worker_start_message_contains_requested_model(tmp_path, monkeypatch, live, model):
    class RecordingInput(io.StringIO):
        def close(self):
            self.sent = self.getvalue()
            super().close()

    class FakeProcess:
        def __init__(self, events):
            self.stdin = RecordingInput()
            self.stdout = io.StringIO("".join(json.dumps(event) + "\n" for event in events))

        def wait(self, timeout):
            return 0

        def kill(self):
            raise AssertionError("worker should have exited")

    clip = Path("tests/fixtures/liquid_smoke.wav").resolve()
    output = tmp_path / "output"
    output.mkdir()
    if live:
        transcript = output / "transcript.txt"
        transcript.write_text("speech", encoding="utf-8")
        events = [
            {"type": "live_final", "text": "speech"},
            {"type": "live_stopped", "saved_files": [str(transcript)]},
        ]
    else:
        (output / f"{clip.stem}.txt").write_text("speech", encoding="utf-8")
        events = [{"type": "completed", "success": True}]
    process = FakeProcess(events)
    monkeypatch.setattr(native_worker_smoke.subprocess, "Popen", lambda *_args, **_kwargs: process)
    run = native_worker_smoke.run_live_smoke if live else native_worker_smoke.run_smoke
    assert run(tmp_path / "worker", clip, output, model=model) == 0
    start = json.loads(process.stdin.sent.splitlines()[0])
    assert start["type"] == ("live_start" if live else "start")
    assert start["model"] == model


@pytest.mark.parametrize("second_speaker", [True, False])
def test_podcast_smoke_checks_both_tracks(tmp_path, monkeypatch, second_speaker):
    tracks = [tmp_path / name for name in ("guest.wav", "host.wav")]
    for track in tracks:
        track.touch()
    worker = tmp_path / "worker"
    worker.touch(mode=0o700)
    output = tmp_path / "out"
    output.mkdir()
    result = output / "podcast_diarize.txt"
    original_popen = subprocess.Popen

    def companion(_args, **kwargs):
        result.write_text("[Спикер №1]\nДа." + ("\n[Спикер №2]\nНет." if second_speaker else ""), encoding="utf-8")
        code = (
            "import json, sys; hello=json.loads(sys.stdin.readline()); "
            "assert hello['client']=='liquid' and 'compact_completed' in hello['features']; "
            "cmd=json.loads(sys.stdin.readline()); "
            "assert cmd['type']=='podcast_start' and not cmd['diarization']; "
            f"assert cmd['files']=={[str(t.resolve()) for t in tracks]!r}; "
            f"meta=dict(file_path=cmd['files'][0], success=True, saved_files=[{str(result.resolve())!r}]); "
            "print(json.dumps(dict(type='file_completed', result=dict(meta, tracks=cmd['files'])))); "
            "print(json.dumps(dict(type='completed', success=True, results=[meta])))"
        )
        return original_popen([sys.executable, "-c", code], **kwargs)

    monkeypatch.setattr(native_worker_smoke.subprocess, "Popen", companion)
    args = [str(worker), str(tracks[0]), str(output), "--podcast-track", str(tracks[1])]
    assert native_worker_smoke.main(args) == (0 if second_speaker else 1)
    if second_speaker:
        assert native_worker_smoke.main(args) == 1  # Already populated by the first run.


def test_worker_utf8_output_is_decoded_under_non_utf8_locale(tmp_path, monkeypatch, capfd):
    output = tmp_path / "output"
    output.mkdir()
    clip = tmp_path / "clip.wav"
    clip.touch()
    (output / "clip.txt").write_text("speech", encoding="utf-8")
    lines = (
        json.dumps({"type": "log", "message": "Привет"}, ensure_ascii=False) + "\n"
        + json.dumps({"type": "completed", "success": True}) + "\n"
    ).encode("utf-8")
    original_popen = subprocess.Popen
    def popen_with_non_utf8_locale(_args, **kwargs):
        # Python 3.10 defaults to the text wrapper's "locale" encoding, while
        # later versions resolve it in subprocess. Emulate both at the public
        # boundary, preserving any explicitly requested encoding.
        if kwargs.get("encoding") is None:
            kwargs["encoding"] = "cp1252"
        return original_popen(
            [sys.executable, "-c", f"import sys; sys.stdin.readline(); sys.stdout.buffer.write({lines!r}); sys.stdout.flush()"],
            **kwargs,
        )

    monkeypatch.setattr(native_worker_smoke.subprocess, "Popen", popen_with_non_utf8_locale)
    assert native_worker_smoke.run_smoke(tmp_path / "worker", clip, output) == 0
    assert "Привет" in capfd.readouterr().out


@pytest.mark.parametrize("live", [False, True])
def test_cli_forwards_manual_language(tmp_path, monkeypatch, live):
    companion = tmp_path / "worker"
    clip = tmp_path / "clip.wav"
    companion.touch()
    clip.touch()
    monkeypatch.setattr(native_worker_smoke.os, "access", lambda *_args: True)
    calls = []

    def run(*args, **kwargs):
        calls.append(kwargs)
        return 0

    monkeypatch.setattr(native_worker_smoke, "run_smoke", run)
    monkeypatch.setattr(native_worker_smoke, "run_live_smoke", run)
    args = [str(companion), str(clip), str(tmp_path / "out"),
            "--backend", "tinyasr", "--model", "tinyasr-en-ru-uk", "--language", "en"]
    if live:
        args.append("--live")
    assert native_worker_smoke.main(args) == 0
    assert calls == [{"backend": "tinyasr", "model": "tinyasr-en-ru-uk", "timeout": 600.0,
                      "language": "en", **({"worker_args": ("--native-worker",)} if live else {})}]


@pytest.mark.parametrize("live", [False, True])
@pytest.mark.parametrize("detected,expected_status", [
    (["ru", "en", "uk"], 0), (["ru", "en"], 1), (["ru", "en", "ru"], 1),
])
def test_auto_language_smoke_checks_real_language_metadata(tmp_path, monkeypatch, live, detected, expected_status):
    class FakeProcess:
        def __init__(self, events):
            self.stdin = io.StringIO()
            self.stdout = io.StringIO("".join(json.dumps(event) + "\n" for event in events))

        def wait(self, timeout):
            return 0

    clip = Path("tests/fixtures/liquid_smoke.wav").resolve()
    output = tmp_path / "output"
    output.mkdir()
    if live:
        transcript = output / "transcript.txt"
        transcript.write_text("speech", encoding="utf-8")
        events = [
            {"type": "live_final", "text": "speech", "language": language}
            for language in detected
        ] + [{"type": "live_stopped", "saved_files": [str(transcript)]}]
    else:
        (output / f"{clip.stem}.txt").write_text("speech", encoding="utf-8")
        events = [{
            "type": "completed", "success": True,
            "results": [{"asr_language": "auto", "language": detected[0], "languages": detected}],
        }]
    monkeypatch.setattr(native_worker_smoke.subprocess, "Popen", lambda *_args, **_kwargs: FakeProcess(events))
    run = native_worker_smoke.run_live_smoke if live else native_worker_smoke.run_smoke
    assert run(tmp_path / "worker", clip, output, language="auto",
               expected_languages=("ru", "en", "uk")) == expected_status


@pytest.mark.parametrize("live,issue", [
    (False, {"type": "error", "message": "ASR error"}),
    (True, {"type": "error", "message": "ASR error"}),
    (True, {"type": "live_capture_event", "kind": "overflow", "detail": "dropped samples"}),
    (True, {"type": "live_status", "state": "failed", "failed_sources": ["mic"]}),
])
def test_worker_smoke_rejects_worker_errors_even_with_transcript(tmp_path, monkeypatch, live, issue):
    class FakeProcess:
        def __init__(self, events):
            self.stdin = io.StringIO()
            self.stdout = io.StringIO("".join(json.dumps(event) + "\n" for event in events))

        def wait(self, timeout):
            return 0

    clip = Path("tests/fixtures/liquid_smoke.wav").resolve()
    output = tmp_path / "output"
    output.mkdir()
    if live:
        transcript = output / "transcript.txt"
        transcript.write_text("speech", encoding="utf-8")
        events = [issue, {"type": "live_final", "text": "speech"},
                  {"type": "live_stopped", "saved_files": [str(transcript)]}]
    else:
        (output / f"{clip.stem}.txt").write_text("speech", encoding="utf-8")
        events = [issue, {"type": "completed", "success": True}]
    monkeypatch.setattr(native_worker_smoke.subprocess, "Popen", lambda *_args, **_kwargs: FakeProcess(events))
    run = native_worker_smoke.run_live_smoke if live else native_worker_smoke.run_smoke
    assert run(tmp_path / "worker", clip, output) == 1
