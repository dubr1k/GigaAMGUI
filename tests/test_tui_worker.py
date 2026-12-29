import io
import json
import os
import subprocess
import sys

import pytest

from src.tui_worker import TuiWorker

# fcntl/O_NONBLOCK and select() on pipes are POSIX-only; build.yml runs this file
# on windows-latest too, where these two pipe-level regressions cannot be reproduced.
posix_pipes_only = pytest.mark.skipif(sys.platform == "win32", reason="needs fcntl and select() on pipes")


def test_frozen_native_worker_entrypoint_replies_to_ping():
    result = subprocess.run(
        [sys.executable, "app.py", "--native-worker"],
        input='{"type":"ping"}\n',
        capture_output=True,
        text=True,
        timeout=30,
    )
    assert result.returncode == 0, result.stderr
    assert json.loads(result.stdout.splitlines()[-1]) == {"type": "pong"}


def _messages(output):
    return [json.loads(line) for line in output.getvalue().splitlines()]


def test_tui_worker_hello_is_lightweight():
    result = subprocess.run(
        [sys.executable, "-c", """
import io, json, sys
from src.tui_worker import TuiWorker
out = io.StringIO()
worker = TuiWorker(out)
worker.handle({'type': 'hello'})
worker.handle({'type': 'ping'})
worker.close()
values = [json.loads(line) for line in out.getvalue().splitlines()]
assert values == [
    {'type': 'ready', 'protocol_version': 1,
     'capabilities': ['resolve_inputs', 'asr', 'llm', 'compact_completed', 'tinyasr_language', 'timeline_chunks_v1', 'playback_v1', 'live_local_capture_v1', 'podcast_v1']},
    {'type': 'pong'},
], values
assert not {'torch', 'gigaam', 'pyannote.audio', 'mlx'}.intersection(sys.modules)
"""],
        capture_output=True, text=True, timeout=10,
    )
    assert result.returncode == 0, result.stderr


@pytest.mark.parametrize("interactive", [False, True])
def test_only_interactive_tui_negotiates_compact_asr_completion(interactive):
    output = io.StringIO()
    worker = TuiWorker(output)
    try:
        if interactive:
            worker.handle({"type": "hello", "client": "tui"})
        result = {"file_path": "/long.wav", "success": True, "saved_files": ["/long.txt"],
                  "utterances": [{"text": "длинная запись " * 10000}]}
        worker.emit("file_completed", file="/long.wav", result=result)
        worker.emit("completed", success=True, results=[result])
        messages = _messages(output)[-2:]
        assert messages[0]["result"]["saved_files"] == ["/long.txt"]
        assert messages[1]["results"][0]["success"]
        for summary in (messages[0]["result"], messages[1]["results"][0]):
            assert ("utterances" in summary) is not interactive
        assert "utterances" in result, "emit must not mutate the processor result"
    finally:
        worker.close()


@pytest.mark.parametrize(("hello", "compact_file", "compact_completed"), [
    (None, False, False),  # headless and old clients: the full contract
    ({"type": "hello", "client": "tui"}, True, True),
    # Liquid takes full results from file_completed; only `completed` repeated
    # every result with its word timings and outgrew the 8 MiB line limit.
    ({"type": "hello", "client": "liquid", "features": ["compact_completed"]}, False, True),
    ({"type": "hello", "client": "liquid"}, False, False),
    ({"type": "hello", "client": "liquid", "features": "compact_completed"}, False, False),
    ({"type": "hello", "client": "liquid", "features": [None, 7, "compact_completed"]}, False, True),
])
def test_hello_negotiates_which_asr_events_are_compact(hello, compact_file, compact_completed):
    output = io.StringIO()
    worker = TuiWorker(output)
    try:
        if hello is not None:
            worker.handle(hello)
            assert _messages(output)[-1] == {
                "type": "ready", "protocol_version": 1,
                "capabilities": [
                    "resolve_inputs", "asr", "llm", "compact_completed",
                    "tinyasr_language", "timeline_chunks_v1",
                    "playback_v1", "live_local_capture_v1", "podcast_v1",
                ],
            }
        result = {"file_path": "/long.wav", "success": True, "saved_files": ["/long.txt"],
                  "utterances": [{"text": "длинная запись"}]}
        worker.emit("file_completed", file="/long.wav", result=result)
        worker.emit("completed", success=True, results=[result])
        file_completed, completed = _messages(output)[-2:]
        assert ("utterances" in file_completed["result"]) is not compact_file
        assert ("utterances" in completed["results"][0]) is not compact_completed
        assert completed["results"][0]["saved_files"] == ["/long.txt"]
        assert "utterances" in result, "emit must not mutate the processor result"
    finally:
        worker.close()


@posix_pipes_only
def test_worker_survives_a_child_that_makes_stdin_non_blocking(tmp_path):
    """`pi --version` (probed by llm_tools) sets O_NONBLOCK on its inherited stdin —
    the flag lives on the shared open-file description, so the worker's own pipe
    turned non-blocking, `for line in sys.stdin` got EAGAIN, Python reported EOF and
    the worker exited 0 while the TUI still held the pipe («Worker exited»)."""
    import os

    # Drive the worker's own reader with a pipe whose read end is flipped to
    # non-blocking mid-stream, exactly what a probed CLI does to the shared fd.
    reader = tmp_path / "reader.py"
    reader.write_text(
        "import fcntl, json, os, sys, threading, time\n"
        "from src.tui_worker import read_commands\n"
        "r, w = os.pipe()\n"
        "def writer():\n"
        "    os.write(w, b'{\"type\":\"ping\"}\\n')\n"
        "    time.sleep(0.2)\n"
        "    fl = fcntl.fcntl(r, fcntl.F_GETFL); fcntl.fcntl(r, fcntl.F_SETFL, fl | os.O_NONBLOCK)\n"
        "    time.sleep(0.4)\n"
        "    os.write(w, b'{\"type\":\"ping\"}\\n')\n"
        "    time.sleep(0.2)\n"
        "    os.close(w)\n"
        "threading.Thread(target=writer, daemon=True).start()\n"
        "got = [c['type'] for c in read_commands(os.fdopen(r, 'rb', buffering=0))]\n"
        "print(json.dumps(got))\n"
    )
    result = subprocess.run([sys.executable, str(reader)], capture_output=True, text=True, timeout=30, env={**os.environ, "PYTHONPATH": "."})
    assert result.returncode == 0, result.stderr
    assert json.loads(result.stdout.strip()) == ["ping", "ping"], result.stdout


@posix_pipes_only
def test_worker_answers_while_stdin_stays_open():
    """The TUI keeps the pipe open for the whole session; the worker must answer
    each line as it arrives (a BufferedReader.read(n) would wait for n bytes/EOF)."""
    import os

    worker = subprocess.Popen(
        [sys.executable, "-m", "src.tui_worker"],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True,
        env={**os.environ, "PYTHONPATH": "."},
    )
    try:
        import select

        worker.stdin.write('{"type":"ping"}\n')
        worker.stdin.flush()
        ready, _, _ = select.select([worker.stdout], [], [], 20)
        assert ready, "worker did not answer within 20 s while stdin stayed open"
        assert json.loads(worker.stdout.readline()) == {"type": "pong"}
        worker.stdin.write('{"type":"ping"}\n')
        worker.stdin.flush()
        ready, _, _ = select.select([worker.stdout], [], [], 20)
        assert ready
        assert json.loads(worker.stdout.readline()) == {"type": "pong"}
        assert worker.poll() is None, "worker exited although stdin is still open"
    finally:
        worker.kill()
        worker.wait(timeout=10)


def test_cli_probe_does_not_share_the_worker_stdin(monkeypatch):
    """Children of the worker must get /dev/null as stdin: an inherited pipe lets a
    CLI change the worker's own stdin flags (see the non-blocking test above)."""
    from src.services import cli_tools

    captured = {}

    def fake_run(command, **kwargs):
        captured["stdin"] = kwargs.get("stdin")
        return subprocess.CompletedProcess(command, 0, "1.2.3", "")

    monkeypatch.setattr(cli_tools.subprocess, "run", fake_run)
    monkeypatch.setattr(cli_tools, "locate_tool", lambda spec, override=None: "/x/claude")
    status = cli_tools.resolve_tool(cli_tools.provider_by_name("Claude Code"))
    assert status.status == "found"
    assert captured["stdin"] == subprocess.DEVNULL


def test_run_command_uses_devnull_without_input(monkeypatch):
    """llm_service._run_command must never hand the worker's own stdin to a CLI:
    /dev/null when there is no prompt, a private pipe when there is one."""
    from src.services import llm_service

    captured = []

    def fake_run(command, **kwargs):
        captured.append(("run", kwargs.get("stdin"), kwargs.get("input")))
        return subprocess.CompletedProcess(command, 0, "", "")

    class FakeStdin:
        def write(self, text):
            captured.append(("stdin", None, text))

        def close(self):
            pass

    class FakePopen:
        returncode = 0
        pid = 424242

        def __init__(self, command, **kwargs):
            captured.append(("popen", kwargs.get("stdin"), None))
            self.stdin = FakeStdin() if kwargs.get("stdin") == subprocess.PIPE else None

        def communicate(self, input=None, timeout=None):
            return "", ""

    class FakeProcess:
        def __init__(self, pid):
            pass

        def children(self, recursive=False):
            return []

    monkeypatch.setattr(llm_service.subprocess, "run", fake_run)
    monkeypatch.setattr(llm_service.subprocess, "Popen", FakePopen)
    monkeypatch.setattr(llm_service.psutil, "Process", FakeProcess)

    llm_service._run_command(["tool"])
    llm_service._run_command(["tool"], input_text="prompt")
    llm_service._run_command(["tool"], cancel_check=lambda: False)
    llm_service._run_command(["tool"], input_text="prompt", cancel_check=lambda: False)

    assert captured == [
        ("run", subprocess.DEVNULL, None),
        ("run", None, "prompt"),
        ("popen", subprocess.DEVNULL, None),
        ("popen", subprocess.PIPE, None),
        ("stdin", None, "prompt"),
    ]


def test_tui_worker_replies_to_ping():
    output = io.StringIO()
    worker = TuiWorker(output=output)

    worker.handle({"type": "ping"})

    assert _messages(output) == [{"type": "pong"}]


def test_tui_worker_rejects_empty_batch():
    output = io.StringIO()
    worker = TuiWorker(output=output)

    worker.handle({"type": "start", "files": []})

    assert _messages(output)[0]["type"] == "error"
    assert _messages(output)[0]["message"] == "No input files supplied"


@pytest.mark.parametrize("extra", [" ", None, 123, "duplicate"])
def test_podcast_rejects_bad_tracks_before_starting(tmp_path, monkeypatch, extra):
    paths = [tmp_path / f"{i}.wav" for i in range(2)]
    for path in paths:
        path.touch()
    output = io.StringIO()
    worker = TuiWorker(output)
    files = [str(paths[0]), str(paths[0]) if extra == "duplicate" else extra, str(paths[1])]
    monkeypatch.setattr("src.tui_worker.threading.Thread.start", lambda _: pytest.fail("unexpected batch"))
    worker.handle({"type": "podcast_start", "files": files})
    error, = _messages(output)
    assert error["type"] == "error" and error["command"] == "podcast_start"
    assert "track" in error["message"].lower()


@pytest.mark.parametrize("count,diarization", [(1, False), (2, True)])
def test_podcast_requires_separate_tracks_without_diarization(tmp_path, count, diarization):
    output = io.StringIO()
    worker = TuiWorker(output)
    paths = [tmp_path / f"{i}.wav" for i in range(count)]
    for path in paths:
        path.touch()
    worker.handle({"type": "podcast_start", "files": list(map(str, paths)), "diarization": diarization})
    error, = _messages(output)
    assert error["type"] == "error" and error["command"] == "podcast_start"
    assert ("diarization" if diarization else "at least two") in error["message"]
    assert worker._task is None
    worker.close()


def test_tui_worker_rejects_colliding_output_stems(tmp_path):
    first = tmp_path / "a" / "same.wav"
    second = tmp_path / "b" / "SAME.mp3"
    first.parent.mkdir()
    second.parent.mkdir()
    first.write_bytes(b"wav")
    second.write_bytes(b"mp3")
    output = io.StringIO()

    TuiWorker(output=output).handle({
        "type": "start",
        "files": [str(first), str(second)],
        "output_dir": str(tmp_path / "out"),
    })

    message = _messages(output)[0]
    assert message["type"] == "error"
    assert "overwrite" in message["message"]


def test_tui_worker_routes_llm_cancel_without_job():
    output = io.StringIO()
    worker = TuiWorker(output=output)

    worker.handle({"type": "llm_cancel"})

    assert _messages(output) == [
        {"type": "error", "message": "No LLM request is running", "command": "llm_cancel"},
    ]


@pytest.mark.parametrize(("command", "answered"), [
    ({"type": "cancel"}, "cancel"),  # the late reply that used to reject a new start
    ({"type": "start", "files": []}, "start"),
    ({"type": "llm_cancel"}, "llm_cancel"),
    ({"type": "llm_tool_check", "provider": "Nope"}, "llm_tool_check"),
    ({"type": "bogus"}, "bogus"),
])
def test_command_errors_name_the_command_they_answer(command, answered):
    """A late "Nothing is being processed" (the reply to `cancel`) arrived while
    the TUI was starting the next batch and was taken as that start's rejection:
    the TUI went idle and ignored the `started` that followed."""
    output = io.StringIO()
    worker = TuiWorker(output=output)
    try:
        worker.handle(command)
        error = _messages(output)[-1]
        assert error["type"] == "error"
        assert error["command"] == answered
        worker.emit("error", message="from a background thread")
        assert "command" not in _messages(output)[-1], "only replies to a command are tagged"
    finally:
        worker.close()


@pytest.mark.parametrize("podcast,command", [(False, "start"), (True, "podcast_start")])
def test_batch_failure_before_started_is_tagged_as_the_start(monkeypatch, podcast, command):
    import builtins

    real_import = builtins.__import__

    def failing_import(name, *args, **kwargs):
        if name == "src.core.model_loader":
            raise ModuleNotFoundError("No module named 'torch'", name="torch")
        return real_import(name, *args, **kwargs)

    monkeypatch.setattr(builtins, "__import__", failing_import)
    output = io.StringIO()
    worker = TuiWorker(output=output)
    worker._run_batch(["/a.wav"], "", ["txt"], False, "pyannote", None, "auto",
                      "v3_e2e_rnnt", "auto", "auto", True, 2, 64, podcast=podcast)
    error, completed = _messages(output)[-2:]
    assert error["type"] == "error" and error["command"] == command
    assert "torch" in error["message"] and "traceback" in error
    assert completed["type"] == "completed"


def test_tui_worker_routes_live_commands_to_service():
    output = io.StringIO()
    worker = TuiWorker(output=output)

    worker.handle({"type": "live_stop"})
    worker.handle({"type": "live_audio", "source": "mic", "seq": 0, "sample_offset": 0, "timestamp_ns": 0, "pcm": ""})
    worker.handle({"type": "live_ask", "question": "?", "settings": {}})

    assert [m["message"] for m in _messages(output)] == [
        "No live session is running",
        "No live session is running",
        "No live session is running",
    ]


def test_tui_worker_batch_start_is_rejected_while_live_session_runs(tmp_path):
    class FakeLive:
        def is_running(self):
            return True

    output = io.StringIO()
    worker = TuiWorker(output=output)
    worker._live = FakeLive()
    sample = tmp_path / "a.wav"
    sample.write_bytes(b"x")

    worker.handle({"type": "start", "files": [str(sample)]})
    worker.handle({"type": "llm_start", "text": "t", "modes": ["summary"], "settings": {}})

    assert _messages(output) == [
        {"type": "error", "message": "Processing is already running", "command": "start"},
        {"type": "error", "message": "Processing is already running", "command": "llm_start"},
    ]


def test_tui_worker_rejects_unknown_command():
    output = io.StringIO()
    worker = TuiWorker(output=output)

    worker.handle({"type": "unknown"})

    assert _messages(output)[0]["message"] == "Unknown command: 'unknown'"


def test_tui_worker_forwards_onnx_provider(tmp_path, monkeypatch):
    sample = tmp_path / "sample.wav"
    sample.write_bytes(b"wav")
    captured = {}

    class FakeThread:
        def __init__(self, *, target, args, daemon):
            captured["target"] = target
            captured["args"] = args

        def start(self):
            return None

        def is_alive(self):
            return False

    monkeypatch.setattr("src.tui_worker.threading.Thread", FakeThread)
    worker = TuiWorker(output=io.StringIO())
    worker.handle({
        "type": "start",
        "files": [str(sample)],
        "backend": "onnx",
        "onnx_provider": "cuda",
        "audio_preprocessing_mode": "denoise",
        "subtitle_sentence_split": False,
        "subtitle_max_lines": 3,
        "subtitle_max_width": 72,
    })

    assert captured["args"][-8:-5] == ("onnx", "v3_e2e_rnnt", "cuda")
    assert captured["args"][-5:] == ("denoise", False, 3, 72, None)


def test_tui_worker_defaults_preprocessing_to_config(tmp_path, monkeypatch):
    sample = tmp_path / "sample.wav"
    sample.write_bytes(b"wav")
    captured = {}

    class FakeThread:
        def __init__(self, *, target, args, daemon):
            captured["args"] = args

        def start(self):
            return None

        def is_alive(self):
            return False

    monkeypatch.setattr("src.tui_worker.threading.Thread", FakeThread)
    monkeypatch.setattr("src.tui_worker.AUDIO_PREPROCESSING_MODE", "light")
    monkeypatch.setattr("src.tui_worker.DIARIZATION_BACKEND", "onnx")

    TuiWorker(output=io.StringIO()).handle({"type": "start", "files": [str(sample)]})

    assert captured["args"][-5] == "light"
    assert captured["args"][4] == "onnx"


def test_tui_worker_rejects_explicit_invalid_preprocessing_mode(tmp_path):
    sample = tmp_path / "sample.wav"
    sample.write_bytes(b"wav")
    output = io.StringIO()

    TuiWorker(output=output).handle({
        "type": "start",
        "files": [str(sample)],
        "audio_preprocessing_mode": "invalid",
    })

    message = _messages(output)[0]
    assert message["type"] == "error"
    assert message["message"] == "Unknown audio preprocessing mode: 'invalid'"


def test_tui_worker_rejects_invalid_subtitle_limits(tmp_path):
    sample = tmp_path / "sample.wav"
    sample.write_bytes(b"wav")
    output = io.StringIO()

    TuiWorker(output=output).handle({
        "type": "start",
        "files": [str(sample)],
        "subtitle_max_lines": 0,
    })

    assert _messages(output)[0] == {
        "type": "error",
        "message": "max_line_count должен быть от 1 до 4",
        "command": "start",
    }


def test_tui_worker_rejects_non_integer_subtitle_limits(tmp_path):
    sample = tmp_path / "sample.wav"
    sample.write_bytes(b"wav")
    output = io.StringIO()

    TuiWorker(output=output).handle({
        "type": "start",
        "files": [str(sample)],
        "subtitle_max_lines": True,
    })

    message = _messages(output)[0]
    assert message["type"] == "error"
    assert "max_line_count" in message["message"]


def test_tui_worker_lists_llm_tools(monkeypatch):
    from src.services import cli_tools

    fake = [cli_tools.ToolStatus("omp", "oh-my-pi", "found", "/opt/homebrew/bin/omp", "18.2.5", None, "brew …")]
    captured = {}

    def fake_scan(overrides=None, *, fresh=False):
        captured["overrides"] = overrides
        captured["fresh"] = fresh
        return fake

    monkeypatch.setattr(cli_tools, "scan", fake_scan)
    output = io.StringIO()
    worker = TuiWorker(output=output)

    worker.handle({"type": "llm_tools", "overrides": {"omp": "/x/omp"}, "fresh": True})

    message = _messages(output)[0]
    assert message["type"] == "llm_tools"
    assert message["providers"] == ["API", "Claude Code", "Codex", "OpenCode", "Pi", "oh-my-pi", "Other"]
    assert message["tools"] == [fake[0].to_dict()]
    assert captured == {"overrides": {"omp": "/x/omp"}, "fresh": True}


def test_tui_worker_checks_one_llm_tool(monkeypatch):
    from src.services import cli_tools

    captured = {}

    def fake_resolve(spec, override=None):
        captured["spec"] = spec.id
        captured["override"] = override
        return cli_tools.ToolStatus(spec.id, spec.name, "broken", override, None, "exit 1", spec.install_hint)

    monkeypatch.setattr(cli_tools, "resolve_tool", fake_resolve)
    output = io.StringIO()
    worker = TuiWorker(output=output)

    worker.handle({"type": "llm_tool_check", "provider": "Claude Code", "path": "/x/claude"})

    message = _messages(output)[0]
    assert message["type"] == "llm_tool_check"
    assert message["tool"]["status"] == "broken"
    assert captured == {"spec": "claude", "override": "/x/claude"}


def test_tui_worker_llm_tool_check_unknown_provider():
    output = io.StringIO()
    worker = TuiWorker(output=output)

    worker.handle({"type": "llm_tool_check", "provider": "Nope"})

    assert _messages(output)[0]["type"] == "error"


@pytest.mark.parametrize("locale_encoding", ["cp1252", "cp1251"])
def test_worker_protocol_is_utf8_whatever_the_locale_encoding(locale_encoding):
    """Windows gives a piped stdout the ANSI code page. cp1251 wrote Cyrillic as
    bytes the clients could not parse as UTF-8 (the message became a diagnostic,
    the TUI waited forever); cp1252 raised UnicodeEncodeError and no reply left
    at all. Simulated here by forcing the locale encoding of the worker process."""
    environment = {**os.environ, "PYTHONIOENCODING": locale_encoding, "PYTHONUTF8": "0"}
    result = subprocess.run(
        [sys.executable, "-m", "src.tui_worker"],
        input='{"type": "запись"}\n{"type": "ping"}\n'.encode(),
        capture_output=True, env=environment, timeout=30,
    )
    assert result.returncode == 0, result.stderr.decode(errors="replace")
    messages = [json.loads(line) for line in result.stdout.decode("utf-8").splitlines()]
    assert messages[0]["type"] == "error"
    assert "запись" in messages[0]["message"]
    assert messages[-1] == {"type": "pong"}


def test_emit_never_writes_invalid_json_or_unencodable_text():
    """`json.dumps` writes NaN/Infinity by default, which no strict parser accepts:
    the client dropped the whole line — a `completed` with a NaN duration left the
    batch running forever. A non-UTF-8 file name (surrogateescape) made the write
    itself raise, so the reply never left."""
    from pathlib import Path

    raw = io.BytesIO()
    output = io.TextIOWrapper(raw, encoding="utf-8")
    worker = TuiWorker(output)
    try:
        worker.emit("progress", file_progress=float("nan"), total_seconds=float("inf"),
                    file="/tmp/\udcff.wav", stage=Path("/x"), nested={"values": [float("-inf"), 1.5]})
        worker.emit("pong")
    finally:
        worker.close()
    output.flush()

    def reject(constant):
        raise AssertionError(f"non-JSON constant {constant}")

    lines = raw.getvalue().decode("utf-8").splitlines()
    progress = json.loads(lines[0], parse_constant=reject)
    assert progress["file_progress"] is None and progress["total_seconds"] is None
    assert progress["file"] == "/tmp/�.wav"
    assert progress["stage"] == str(Path("/x"))  # «\x» на Windows
    assert progress["nested"] == {"values": [None, 1.5]}
    assert json.loads(lines[1]) == {"type": "pong"}


# ---------- пакет на подделках: _run_batch без модели и процессора ----------


class _FakeBatchLoader:
    def __init__(self, **_kwargs):
        pass

    def load_model(self, logger=None):
        return True


@pytest.fixture
def fake_batch(monkeypatch):
    """`_run_batch` с поддельными загрузчиком, процессором и статистикой.

    Поведение файла задаёт тест: ``fake_batch.process(kwargs, progress_callback)``.
    """
    import types

    from src.core import model_loader
    from src.services import transcription_service
    from src.utils import processing_stats

    state = types.SimpleNamespace(calls=[], process=None, callback=None, manager=None)

    class Processor:
        @property
        def _diarization_manager(self):
            return state.manager

        def process_file(self, **kwargs):
            state.calls.append(kwargs)
            return state.process(kwargs, state.callback)

    def build_processor(_loader, _stats, *, logger=None, progress_callback=None, **_kwargs):
        state.callback = progress_callback
        return Processor()

    monkeypatch.setattr(model_loader, "ModelLoader", _FakeBatchLoader)
    monkeypatch.setattr(transcription_service, "build_processor", build_processor)
    monkeypatch.setattr(processing_stats, "ProcessingStats",
                        lambda *_a, **_k: types.SimpleNamespace(add_processing_record=lambda **_kw: None))
    return state


def _ok(kwargs):
    return {"file_path": kwargs["filepath"], "success": True, "error": None, "saved_files": [], "media_duration": 0}


def _run_fake_batch(worker, files):
    worker._run_batch(files, "", ["txt"], False, "pyannote", None, "auto", "v3_e2e_rnnt", "auto", "auto", True, 2, 64)


def test_batch_closes_community_process_before_completed(fake_batch):
    class Manager:
        backend = "pyannote-community"

        def unload(self):
            assert '"type": "completed"' not in output.getvalue()
            self.closed = True

    manager = Manager()
    manager.closed = False
    fake_batch.manager = manager
    fake_batch.process = lambda kwargs, _callback: _ok(kwargs)
    output = io.StringIO()
    _run_fake_batch(TuiWorker(output=output), ["/a.wav"])
    assert manager.closed
    assert '"type": "completed"' in output.getvalue()


def test_batch_progress_line_keeps_its_wire_format(fake_batch):
    """`progress` разбирают TUI (serde) и Liquid: те же поля в том же порядке."""
    from src.core.progress import ProgressEvent

    def process(kwargs, callback):
        callback(ProgressEvent("transcription", 0.5, 0.42, 10.0, 20.0))
        return _ok(kwargs)

    fake_batch.process = process
    output = io.StringIO()
    _run_fake_batch(TuiWorker(output=output), ["/a.wav"])

    line = next(text for text in output.getvalue().splitlines() if text.startswith('{"type": "progress"'))
    assert line == (
        '{"type": "progress", "file": "/a.wav", "file_index": 0, "total_files": 1, "stage": "transcription", '
        '"stage_progress": 0.5, "file_progress": 0.42, "processed_seconds": 10.0, "total_seconds": 20.0, '
        '"message": null}'
    )


def test_cancel_interrupts_the_current_file_instead_of_failing_it(fake_batch):
    """Процессор умеет прерываться посреди файла (cancel_check). Прерванный файл —
    остановка, а не сбой: без `file_completed` с «ошибкой» и без строки в results;
    TUI и Liquid считают такой файл прерванным (started без file_completed)."""
    output = io.StringIO()
    worker = TuiWorker(output=output)

    def process(kwargs, _callback):
        worker._cancel_requested.set()  # пользователь нажал «Отмена» посреди файла
        cancel_check = kwargs.get("cancel_check")
        if cancel_check is None or not cancel_check():
            return _ok(kwargs)
        return {"file_path": kwargs["filepath"], "success": False, "cancelled": True,
                "error": "Обработка отменена пользователем", "saved_files": []}

    fake_batch.process = process
    _run_fake_batch(worker, ["/a.wav", "/b.wav"])

    messages = _messages(output)
    assert [call["filepath"] for call in fake_batch.calls] == ["/a.wav"]
    assert not [m for m in messages if m["type"] == "file_completed"]
    assert [m["file"] for m in messages if m["type"] == "file_started"] == ["/a.wav"]
    completed = messages[-1]
    assert completed["type"] == "completed"
    assert completed["cancelled"] is True and completed["success"] is False
    assert completed["results"] == []


def test_cancel_reply_says_the_current_file_is_interrupted():
    import types

    output = io.StringIO()
    worker = TuiWorker(output=output)
    worker._task = types.SimpleNamespace(is_alive=lambda: True)

    worker.handle({"type": "cancel"})

    reply = _messages(output)[-1]
    assert reply["type"] == "cancelling"
    assert "прерываем текущий файл" in reply["message"]
    assert worker._cancel_requested.is_set()


def test_compact_tui_completion_retains_small_language_metadata():
    output = io.StringIO()
    worker = TuiWorker(output)
    try:
        worker.handle({"type": "hello", "client": "tui"})
        result = {"file_path": "mixed.wav", "success": True, "saved_files": ["mixed.txt"],
                  "language": "uk", "languages": ["uk", "ru"], "asr_language": "auto", "utterances": [{}]}
        worker.emit("file_completed", file="mixed.wav", result=result)
        worker.emit("completed", success=True, results=[result])
        file_completed, completed = _messages(output)[-2:]
        for metadata in (file_completed["result"], completed["results"][0]):
            assert metadata["language"] == "uk"
            assert metadata["languages"] == ["uk", "ru"]
            assert metadata["asr_language"] == "auto"
            assert "utterances" not in metadata
    finally:
        worker.close()


# ---------- timeline_chunks_v1, get_timeline, prepare_playback_audio ----------


def _load_playback_fixture():
    from pathlib import Path

    fixture = Path(__file__).parent / "fixtures" / "transcript_playback.json"
    return json.loads(fixture.read_text(encoding="utf-8"))


def test_timeline_chunks_v1_liquid_streams_chunks_and_omits_utterances(fake_batch):
    from src.core.playback_timeline import PlaybackTimeline

    case = _load_playback_fixture()["cases"]["repeated_word_and_silence"]
    raw_result = {
        "file_path": "/meeting.wav",
        "success": True,
        "error": None,
        "saved_files": ["/meeting.txt"],
        "media_duration": 2.55,
        "diarization": {"requested": False, "applied": False, "backend": "onnx", "error": None},
        "utterances": case["utterances"],
    }
    fake_batch.process = lambda kwargs, _cb: raw_result

    output = io.StringIO()
    worker = TuiWorker(output=output)
    try:
        worker.handle({"type": "hello", "client": "liquid", "features": ["compact_completed", "timeline_chunks_v1"]})
        ready = _messages(output)[-1]
        assert "timeline_chunks_v1" in ready["capabilities"]

        _run_fake_batch(worker, ["/meeting.wav"])
        messages = _messages(output)
        types = [m["type"] for m in messages]
        chunk_idx = types.index("timeline_chunk")
        file_completed_idx = types.index("file_completed")
        assert chunk_idx < file_completed_idx

        chunks = [m for m in messages if m["type"] == "timeline_chunk"]
        assert len(chunks) == 1
        assert chunks[0]["file_index"] == 0
        assert chunks[0]["seq"] == 0
        assert chunks[0]["last"] is True

        timeline = PlaybackTimeline.from_chunked_segments([s for c in chunks for s in c["segments"]])
        target = timeline.target(0, 1)
        assert target is not None and target.start_ms == 950 and target.level == "word"
        assert timeline.active(950) == (0, 1)
        assert timeline.active(1150) is None
        assert timeline.active(1800) is None

        file_completed = messages[file_completed_idx]["result"]
        assert "utterances" not in file_completed
        assert file_completed["saved_files"] == ["/meeting.txt"]
        assert file_completed["media_duration"] == 2.55
        assert file_completed["diarization"]["backend"] == "onnx"
        assert file_completed["utterances_count"] == 1
        assert file_completed["has_word_timestamps"] is True

        completed = messages[-1]
        assert completed["type"] == "completed"
        assert "utterances" not in completed["results"][0]
        # Исходный словарь процессора не мутируется.
        assert "utterances" in raw_result
    finally:
        worker.close()


def test_timeline_chunks_v1_huge_recording_stays_under_512kib_per_line(fake_batch):
    """На длинной записи (> 8 МиБ сырых utterances) ни одна строка JSONL не
    превышает 512 КиБ UTF-8 (и тем более лимит клиента в 8 МиБ), включая
    разбиение гигантского одиночного сегмента по диапазонам слов."""
    from src.core.playback_timeline import DEFAULT_TIMELINE_CHUNK_BYTES, PlaybackTimeline

    # Создаём один гигантский сегмент на 12 000 слов (> 800 КиБ сам по себе)
    # плюс 250 сегментов по 400 слов (~112 000 слов, > 8 МиБ в сыром JSON).
    utterances = []
    t = 0.0
    big_words = []
    big_tokens = []
    for i in range(12000):
        tok = f"слово{i}"
        big_tokens.append(tok)
        big_words.append({"text": tok, "start": round(t, 3), "end": round(t + 0.1, 3)})
        t += 0.12
    utterances.append({
        "transcription": " ".join(big_tokens),
        "boundaries": [big_words[0]["start"], big_words[-1]["end"]],
        "words": big_words,
    })
    for seg_i in range(250):
        words = []
        tokens = []
        for w_i in range(400):
            tok = f"фраза{seg_i}_{w_i}"
            tokens.append(tok)
            words.append({"text": tok, "start": round(t, 3), "end": round(t + 0.1, 3)})
            t += 0.12
        utterances.append({
            "transcription": " ".join(tokens),
            "boundaries": [words[0]["start"], words[-1]["end"]],
            "words": words,
        })

    # Сырой JSON превышает 8 МиБ (лимит строки клиента), а чанки остаются <= 512 КиБ.
    raw_bytes = len(json.dumps(utterances, ensure_ascii=False).encode("utf-8"))
    assert raw_bytes > 8 * 1024 * 1024

    fake_batch.process = lambda kwargs, _cb: {
        "file_path": kwargs["filepath"],
        "success": True,
        "error": None,
        "saved_files": ["/huge.txt"],
        "media_duration": t,
        "utterances": utterances,
    }

    output = io.StringIO()
    worker = TuiWorker(output=output)
    try:
        worker.handle({"type": "hello", "client": "liquid", "features": ["compact_completed", "timeline_chunks_v1"]})
        _run_fake_batch(worker, ["/huge.wav"])

        lines = output.getvalue().splitlines()
        for line in lines:
            line_bytes = len(line.encode("utf-8"))
            assert line_bytes <= DEFAULT_TIMELINE_CHUNK_BYTES, f"line exceeded 512 KiB: {line_bytes}"
            assert line_bytes < 8 * 1024 * 1024

        messages = [json.loads(line) for line in lines]
        chunks = [m for m in messages if m["type"] == "timeline_chunk"]
        assert len(chunks) >= 4
        assert [c["seq"] for c in chunks] == list(range(len(chunks)))
        assert all(not c["last"] for c in chunks[:-1])
        assert chunks[-1]["last"] is True

        # Большой первый сегмент (id=0) действительно разбит на несколько чанков с сохранением id.
        seg0_chunks = [c for c in chunks if any(s["id"] == 0 for s in c["segments"])]
        assert len(seg0_chunks) >= 2

        rebuilt = PlaybackTimeline.from_chunked_segments([s for c in chunks for s in c["segments"]])
        expected = PlaybackTimeline.from_utterances(utterances)
        assert rebuilt == expected

        file_completed = next(m for m in messages if m["type"] == "file_completed")
        completed = next(m for m in messages if m["type"] == "completed")
        assert "utterances" not in file_completed["result"]
        assert "utterances" not in completed["results"][0]
    finally:
        worker.close()


def test_tui_stays_compact_and_fetches_timeline_on_demand_with_get_timeline(fake_batch):
    from src.core.playback_timeline import PlaybackTimeline

    dup = _load_playback_fixture()["cases"]["duplicate_filenames"]["files"]
    by_path = {
        "/a/meeting.wav": dup[0]["utterances"],
        "/b/meeting.wav": dup[1]["utterances"],
    }
    fake_batch.process = lambda kwargs, _cb: {
        "file_path": kwargs["filepath"],
        "success": True,
        "error": None,
        "saved_files": [],
        "utterances": by_path[kwargs["filepath"]],
    }

    output = io.StringIO()
    worker = TuiWorker(output=output)
    try:
        worker.handle({"type": "hello", "client": "tui", "features": ["timeline_chunks_v1"]})
        _run_fake_batch(worker, ["/a/meeting.wav", "/b/meeting.wav"])

        batch_messages = _messages(output)
        assert not [m for m in batch_messages if m["type"] == "timeline_chunk"]
        for m in batch_messages:
            if m["type"] == "file_completed":
                assert "utterances" not in m["result"]
            if m["type"] == "completed":
                assert all("utterances" not in r for r in m["results"])

        # Запрос по file_index=1 → второе «да» в /b/meeting.wav на 1420 мс.
        before = len(_messages(output))
        worker.handle({"type": "get_timeline", "file_index": 1})
        chunks_b = [m for m in _messages(output)[before:] if m["type"] == "timeline_chunk"]
        assert chunks_b and chunks_b[-1]["last"] is True and chunks_b[0]["file_index"] == 1
        tl_b = PlaybackTimeline.from_chunked_segments([s for c in chunks_b for s in c["segments"]])
        assert tl_b.target(0, 1).start_ms == 1420

        # Запрос по file_id (пути файла) → /a/meeting.wav на 950 мс.
        before = len(_messages(output))
        worker.handle({"type": "get_timeline", "file_id": "/a/meeting.wav"})
        chunks_a = [m for m in _messages(output)[before:] if m["type"] == "timeline_chunk"]
        assert chunks_a and chunks_a[0]["file_index"] == 0
        tl_a = PlaybackTimeline.from_chunked_segments([s for c in chunks_a for s in c["segments"]])
        assert tl_a.target(0, 1).start_ms == 950

        # Несуществующий индекс → error с command="get_timeline".
        before = len(_messages(output))
        worker.handle({"type": "get_timeline", "file_index": 99})
        err = _messages(output)[before]
        assert err["type"] == "error" and err["command"] == "get_timeline"

        # Новая пачка заменяет карту шкал предыдущей.
        fake_batch.process = lambda kwargs, _cb: {
            "file_path": kwargs["filepath"],
            "success": True,
            "error": None,
            "saved_files": [],
            "utterances": dup[0]["utterances"],
        }
        _run_fake_batch(worker, ["/c/new.wav"])
        before = len(_messages(output))
        worker.handle({"type": "get_timeline", "file_id": "/b/meeting.wav"})
        err_old = _messages(output)[before]
        assert err_old["type"] == "error" and err_old["command"] == "get_timeline"
    finally:
        worker.close()


def test_include_timeline_flag_streams_for_generic_client(fake_batch):
    case = _load_playback_fixture()["cases"]["repeated_word_and_silence"]
    fake_batch.process = lambda kwargs, _cb: {
        "file_path": kwargs["filepath"],
        "success": True,
        "error": None,
        "saved_files": [],
        "utterances": case["utterances"],
    }

    output = io.StringIO()
    worker = TuiWorker(output=output)
    try:
        worker.handle({"type": "hello", "client": "custom", "features": ["timeline_chunks_v1"]})
        worker._batch_include_timeline = True
        _run_fake_batch(worker, ["/a.wav"])
        messages = _messages(output)
        assert any(m["type"] == "timeline_chunk" for m in messages)
        file_completed = next(m for m in messages if m["type"] == "file_completed")
        completed = next(m for m in messages if m["type"] == "completed")
        assert "utterances" not in file_completed["result"]
        assert "utterances" not in completed["results"][0]
    finally:
        worker.close()


@pytest.mark.parametrize("hello", [
    None,
    {"type": "hello", "client": "liquid", "features": ["compact_completed"]},
])
def test_old_client_without_timeline_chunks_v1_preserves_utterances(fake_batch, hello):
    case = _load_playback_fixture()["cases"]["repeated_word_and_silence"]
    fake_batch.process = lambda kwargs, _cb: {
        "file_path": kwargs["filepath"],
        "success": True,
        "error": None,
        "saved_files": ["/a.txt"],
        "utterances": case["utterances"],
    }

    output = io.StringIO()
    worker = TuiWorker(output=output)
    try:
        if hello is not None:
            worker.handle(hello)
        _run_fake_batch(worker, ["/a.wav"])
        messages = _messages(output)
        assert not [m for m in messages if m["type"] == "timeline_chunk"]
        file_completed = next(m for m in messages if m["type"] == "file_completed")
        assert file_completed["result"]["utterances"] == case["utterances"]
    finally:
        worker.close()


def test_cancelled_file_emits_no_timeline_chunks_and_does_not_leak(fake_batch):
    case = _load_playback_fixture()["cases"]["repeated_word_and_silence"]
    output = io.StringIO()
    worker = TuiWorker(output=output)

    def process(kwargs, _cb):
        if kwargs["file_index"] == 0:
            return {
                "file_path": kwargs["filepath"],
                "success": True,
                "error": None,
                "saved_files": [],
                "utterances": case["utterances"],
            }
        worker._cancel_requested.set()
        return {
            "file_path": kwargs["filepath"],
            "success": False,
            "cancelled": True,
            "error": "Обработка отменена пользователем",
            "saved_files": [],
        }

    fake_batch.process = process
    try:
        worker.handle({"type": "hello", "client": "liquid", "features": ["compact_completed", "timeline_chunks_v1"]})
        _run_fake_batch(worker, ["/a.wav", "/b.wav"])

        messages = _messages(output)
        chunks = [m for m in messages if m["type"] == "timeline_chunk"]
        assert chunks and all(c["file_index"] == 0 for c in chunks)
        assert not any(m["type"] == "file_completed" and m["file_index"] == 1 for m in messages)

        before = len(_messages(output))
        worker.handle({"type": "get_timeline", "file_index": 1})
        err = _messages(output)[before]
        assert err["type"] == "error" and err["command"] == "get_timeline"
    finally:
        worker.close()


def test_prepare_playback_audio_converts_caches_and_cleans_up(tmp_path, monkeypatch, fake_batch):
    from src.utils import audio_converter

    source = tmp_path / "clip.mkv"
    source.write_bytes(b"fake-mkv")
    convert_calls = []

    class FakeConverter:
        def __init__(self, logger=None):
            self.last_error = None

        def convert_to_wav(self, input_path, output_dir, **_kwargs):
            convert_calls.append((input_path, output_dir))
            out = os.path.join(output_dir, "prepared.wav")
            with open(out, "wb") as handle:
                handle.write(b"RIFF....WAVE")
            return out

    monkeypatch.setattr(audio_converter, "AudioConverter", FakeConverter)
    output = io.StringIO()
    worker = TuiWorker(output=output)
    try:
        # Ошибка при отсутствии пути / несуществующем файле.
        worker.handle({"type": "prepare_playback_audio", "path": ""})
        err1 = _messages(output)[-1]
        assert err1["type"] == "error" and err1["command"] == "prepare_playback_audio"

        worker.handle({"type": "prepare_playback_audio", "path": str(tmp_path / "missing.mkv")})
        err2 = _messages(output)[-1]
        assert err2["type"] == "error" and err2["command"] == "prepare_playback_audio"

        # Успешная конвертация и кэширование повторного запроса.
        worker.handle({"type": "prepare_playback_audio", "path": str(source)})
        ready1 = _messages(output)[-1]
        assert ready1["type"] == "playback_audio_ready"
        assert ready1["source_path"] == str(source)
        playable1 = ready1["playable_path"]
        assert os.path.isfile(playable1)
        assert len(convert_calls) == 1

        worker.handle({"type": "prepare_playback_audio", "path": str(source)})
        ready2 = _messages(output)[-1]
        assert ready2["playable_path"] == playable1
        assert len(convert_calls) == 1

        # Новая пачка очищает временную папку воспроизведения.
        fake_batch.process = lambda kwargs, _cb: _ok(kwargs)
        _run_fake_batch(worker, [str(source)])
        assert not os.path.exists(playable1)

        # Повторный запрос создаёт новый временный WAV, а close() удаляет его.
        worker.handle({"type": "prepare_playback_audio", "path": str(source)})
        playable2 = _messages(output)[-1]["playable_path"]
        assert os.path.isfile(playable2)
        assert len(convert_calls) == 2
    finally:
        worker.close()

    assert not os.path.exists(playable2)


def test_playback_video_remux_preserves_audio_only_clients_and_cleans_up(tmp_path):
    from src.utils.audio_converter import _find_ffmpeg, ffmpeg_available

    if not ffmpeg_available():
        pytest.skip("FFmpeg is not installed")
    movie = tmp_path / "meeting.mkv"
    subprocess.run([
        _find_ffmpeg(), "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=96x64:d=0.4",
        "-f", "lavfi", "-i", "sine=d=0.4", "-c:v", "libx264", "-c:a", "aac", str(movie),
    ], check=True)
    output = io.StringIO()
    worker = TuiWorker(output=output)
    request = {"type": "prepare_playback_audio", "path": str(movie)}
    try:
        worker.handle({**request, "prefer_video": True})
        remuxed = _messages(output)[-1]["playable_path"]
        assert remuxed.endswith(".mp4")
        subprocess.run([
            _find_ffmpeg(), "-v", "error", "-i", remuxed, "-map", "0:V:0", "-map", "0:a:0",
            "-abort_on", "empty_output_stream", "-f", "null", "-",
        ], check=True)
        worker.handle(request)
        audio = _messages(output)[-1]["playable_path"]
        assert audio.endswith(".wav") and os.path.isfile(audio)
        worker.handle({**request, "prefer_video": True})
        assert _messages(output)[-1]["playable_path"] == remuxed
    finally:
        worker.close()
    assert movie.exists() and not os.path.exists(audio) and not os.path.exists(remuxed)


def test_prepare_playback_audio_reports_converter_error(tmp_path, monkeypatch):
    from src.utils import audio_converter

    source = tmp_path / "broken.ogg"
    source.write_bytes(b"corrupt")

    class FailingConverter:
        def __init__(self, logger=None):
            self.last_error = "FFmpeg failed: corrupt stream"

        def convert_to_wav(self, input_path, output_dir, **_kwargs):
            return None

    monkeypatch.setattr(audio_converter, "AudioConverter", FailingConverter)
    output = io.StringIO()
    worker = TuiWorker(output=output)
    try:
        worker.handle({"type": "prepare_playback_audio", "path": str(source)})
        err = _messages(output)[-1]
        assert err["type"] == "error"
        assert err["command"] == "prepare_playback_audio"
        assert "corrupt stream" in err["message"]
    finally:
        worker.close()


def test_worker_playback_play_pause_seek_stop_and_missing_device(tmp_path):
    from src.services.playback_worker_service import PlaybackWorkerService

    audio = tmp_path / "clip.wav"
    audio.write_bytes(b"RIFF....WAVE")
    saved_txt = tmp_path / "clip.txt"
    saved_txt.write_text("Да, да, в пять", encoding="utf-8")

    class FakeBackend:
        def __init__(self):
            self.calls = []
            self.playing = False
            self.pos = 0

        def start(self, audio_path, position_ms, rate=1.0):
            self.calls.append(("start", str(audio_path), position_ms, rate))
            self.playing = True
            self.pos = position_ms

        def stop(self):
            self.calls.append(("stop",))
            self.playing = False

        def is_playing(self):
            return self.playing

        def position_ms(self):
            return self.pos

    fake = FakeBackend()
    output = io.StringIO()
    worker = TuiWorker(output=output)
    worker._playback = PlaybackWorkerService(worker.emit, backend_factory=lambda: fake, poll_interval_seconds=0.5)
    try:
        worker._playback.register_source(0, str(audio), duration_ms=5000, saved_files=[str(saved_txt)])

        # Play by saved file alias at second "да" (950 ms).
        worker.handle({"type": "playback_play", "file_id": str(saved_txt), "position_ms": 950})
        state1 = _messages(output)[-1]
        assert state1["type"] == "playback_state"
        assert state1["file_index"] == 0
        assert state1["position_ms"] == 950
        assert state1["state"] == "playing"
        assert fake.calls[-1] == ("start", str(audio), 950, 1.0)

        # Pause preserves position and stops backend.
        worker.handle({"type": "playback_pause"})
        state2 = _messages(output)[-1]
        assert state2["type"] == "playback_state"
        assert state2["state"] == "paused"
        assert state2["position_ms"] == 950

        # Seek while paused updates position without forcing play.
        worker.handle({"type": "playback_seek", "file_index": 0, "position_ms": 2100})
        state3 = _messages(output)[-1]
        assert state3["state"] == "paused"
        assert state3["position_ms"] == 2100

        # Unknown file_index returns error tagged with command="playback_play".
        worker.handle({"type": "playback_play", "file_index": 99, "position_ms": 0})
        err = _messages(output)[-1]
        assert err["type"] == "error"
        assert err["command"] == "playback_play"
    finally:
        worker.close()

    # Missing audio output backend reports explicit error without crashing worker.
    class UnavailableBackend:
        def start(self, audio_path, position_ms, rate=1.0):
            raise RuntimeError("No audio output device available")

        def stop(self):
            pass

        def is_playing(self):
            return False

        def position_ms(self):
            return 0

    output2 = io.StringIO()
    worker2 = TuiWorker(output=output2)
    worker2._playback = PlaybackWorkerService(worker2.emit, backend_factory=UnavailableBackend)
    try:
        worker2._playback.register_source(0, str(audio), duration_ms=5000)
        worker2.handle({"type": "playback_play", "file_index": 0, "position_ms": 950})
        err = _messages(output2)[-1]
        assert err["type"] == "error"
        assert err["command"] == "playback_play"
        assert "No audio output device" in err["message"]
    finally:
        worker2.close()


def test_worker_local_live_capture_starts_and_stops_on_close(tmp_path):
    from src.live.capture.factory import CaptureUnavailable
    from src.services.live_worker_service import LiveWorkerService

    output = io.StringIO()
    worker = TuiWorker(output=output)
    closed_flag = {"stopped": False}

    class FakeLocalAdapter:
        def __init__(self):
            self.started = False
            self.stopped = False

        def start(self, on_chunk, on_event):
            self.started = True

        def pause(self):
            pass

        def resume(self):
            pass

        def stop(self):
            self.stopped = True
            closed_flag["stopped"] = True

    class FakeSession:
        def __init__(self, root, settings, adapters, **_kwargs):
            self.session_dir = root / "live_session"
            self.session_dir.mkdir(parents=True, exist_ok=True)
            self._adapters = adapters
            self._subs = []

        def subscribe(self, cb):
            self._subs.append(cb)

        def start(self):
            for adapter in self._adapters.values():
                adapter.start(lambda _c: None, lambda _e: None)

        def stop(self):
            for adapter in self._adapters.values():
                adapter.stop()
            from src.live.session import SessionResult

            return SessionResult(
                session_dir=self.session_dir,
                exports=[],
                recordings={},
                recording_files={},
                recording_manifest={},
                final_events=[],
                errors=[],
            )

    worker._live = LiveWorkerService(
        worker.emit,
        session_factory=FakeSession,
        scheduler_factory=lambda *_args, **_kwargs: object(),
        local_adapter_factory=lambda _src, _dev: FakeLocalAdapter(),
    )
    worker.handle({
        "type": "live_start",
        "capture": "local",
        "session_root": str(tmp_path),
        "sources": ["mic"],
    })
    assert worker._live.is_running()
    worker.close()
    assert closed_flag["stopped"]
    assert not worker._live.is_running()

    # Missing audio capture device surfaces clear live_start error.
    output_err = io.StringIO()
    worker_err = TuiWorker(output=output_err)
    worker_err._live = LiveWorkerService(
        worker_err.emit,
        scheduler_factory=lambda *_args, **_kwargs: object(),
        local_adapter_factory=lambda _src, _dev: (_ for _ in ()).throw(CaptureUnavailable("No microphone found")),
    )
    try:
        worker_err.handle({
            "type": "live_start",
            "capture": "local",
            "session_root": str(tmp_path),
            "sources": ["mic"],
        })
        err = _messages(output_err)[-1]
        assert err["type"] == "error"
        assert err["command"] == "live_start"
        assert "No microphone found" in err["message"]
    finally:
        worker_err.close()
