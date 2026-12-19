"""Только PTY-тесты: настоящий resolver, управляемая имитация распознавания без ML."""
import json
import os
import subprocess
import sys
import threading
from pathlib import Path

from src.services import tui_input_service


def main():
    directory = Path(os.environ["GIGAAM_TEST_WORKER_DIR"])
    (directory / "worker.pid").write_text(str(os.getpid()))
    output_lock = threading.Lock()
    stopped = threading.Event()
    closing = threading.Event()
    real_resolve = tui_input_service.resolve_paths

    def emit(kind, **payload):
        with output_lock:
            print(json.dumps({"type": kind, **payload}, ensure_ascii=False), flush=True)

    def resolve(paths, cancelled):
        if os.environ.get("GIGAAM_TEST_DELAY_RESOLVE"):
            while not (directory / "release-inputs").exists():
                if cancelled():
                    return {"files": [], "duplicates": [], "errors": [], "cancelled": True}
                stopped.wait(0.02)
        return real_resolve(paths, cancelled)

    tui_input_service.resolve_paths = resolve
    resolver = tui_input_service.InputResolver(emit)

    def hello():
        while os.environ.get("GIGAAM_TEST_DELAY_HELLO") and not (directory / "release-hello").exists():
            if stopped.wait(0.02):
                return
        version = 99 if os.environ.get("GIGAAM_TEST_INVALID_HELLO") else 1
        if os.environ.get("GIGAAM_TEST_LEGACY_WORKER"):
            caps = ["resolve_inputs", "asr", "llm"]
        else:
            caps = [
                "resolve_inputs",
                "asr",
                "llm",
                "compact_completed",
                "timeline_chunks_v1",
                "playback_v1",
                "live_local_capture_v1",
            ]
        emit("ready", protocol_version=version, capabilities=caps)

    def run(command):
        if os.environ.get("GIGAAM_TEST_REJECT_AFTER_CANCEL"):
            reject_start("start")
            return
        if os.environ.get("GIGAAM_TEST_WORKER_DELAY_START"):
            while not (directory / "release-start").exists():
                if stopped.wait(0.02):
                    emit("completed", success=False, cancelled=True)
                    return
        if os.environ.get("GIGAAM_TEST_WORKER_FAIL_START"):
            # Как настоящий worker: ошибка называет команду, на которую отвечает.
            emit("error", message="fixture initialization failed", command="start")
            return
        files = command["files"]
        emit("started", total_files=len(files), backend="fixture")
        for index, file in enumerate(files):
            if stopped.is_set():
                break
            emit("file_started", file=file, file_index=index)
            if os.environ.get("GIGAAM_TEST_PROGRESS_GATES"):
                emit("progress", file=file, stage="transcription", file_progress=0.5,
                     processed_seconds=10, total_seconds=20)
                while not (directory / f"finish-file-{index}").exists():
                    if closing.wait(0.02):
                        return
            saved = Path(file).with_suffix(".txt")
            saved.write_text("Да, да, в пять", encoding="utf-8")
            emit("file_completed", file=file, file_index=index, result={"success": True, "saved_files": [str(saved)]})
        emit("completed", success=True, cancelled=stopped.is_set())

    def reject_start(request):
        while not (directory / "reject-start").exists():
            if closing.wait(0.02):
                return
        # Валидация может отклонить запуск после получения отмены, без completed.
        emit("error", message="Input file does not exist", command=request)

    def long_llm_result():
        emit("llm_started", mode="summary", index=1, total=1)
        text = "Длинный ответ. " * 10000
        saved = directory / "long-summary.md"
        saved.write_text(text, encoding="utf-8")
        emit("llm_completed", success=True, saved_files=[str(saved)],
             results=[{"mode": "summary", "text": text}])

    try:
        for line in sys.stdin:
            command = json.loads(line)
            with (directory / "commands.jsonl").open("a", encoding="utf-8") as record:
                record.write(json.dumps(command, ensure_ascii=False) + "\n")
            kind = command["type"]
            if kind == "hello":
                threading.Thread(target=hello, daemon=True).start()
            elif kind == "llm_tools":
                emit("llm_tools", providers=["API"], tools=[])
            elif kind == "resolve_inputs":
                resolver.start(command)
            elif kind == "cancel_inputs":
                resolver.cancel(command["request_id"])
            elif kind == "start":
                stopped.clear()
                threading.Thread(target=run, args=(command,), daemon=True).start()
            elif kind == "cancel":
                stopped.set()
                emit("cancelling")
            elif kind == "get_timeline":
                file_index = int(command.get("file_index", 0))
                emit(
                    "timeline_chunk",
                    file_index=file_index,
                    seq=0,
                    last=True,
                    segments=[
                        {
                            "id": 0,
                            "startMs": 300,
                            "endMs": 2600,
                            "text": "Да, да, в пять",
                            "words": [
                                {"startMs": 300, "endMs": 510, "fromUtf16": 0, "toUtf16": 2, "origin": "asr"},
                                {"startMs": 950, "endMs": 1150, "fromUtf16": 4, "toUtf16": 6, "origin": "asr"},
                                {"startMs": 2100, "endMs": 2250, "fromUtf16": 8, "toUtf16": 9, "origin": "asr"},
                                {"startMs": 2250, "endMs": 2600, "fromUtf16": 10, "toUtf16": 14, "origin": "asr"},
                            ],
                        }
                    ],
                )
            elif kind == "playback_play":
                emit(
                    "playback_state",
                    file_index=int(command.get("file_index", 0)),
                    position_ms=int(command.get("position_ms", 0)),
                    state="playing",
                    rate=1.0,
                )
            elif kind == "playback_pause":
                emit("playback_state", file_index=0, position_ms=950, state="paused", rate=1.0)
            elif kind == "playback_stop":
                emit("playback_state", file_index=0, position_ms=0, state="stopped", rate=1.0)
            elif kind == "live_start":
                live_dir = directory / "live_stub"
                live_dir.mkdir(parents=True, exist_ok=True)
                emit("live_status", session_dir=str(live_dir), state="recording", active_sources=["mic"], failed_sources=[])
                emit("live_final", event_id="e1", revision=1, source="mic", sample_start=0, sample_end=16000, text="Живая фраза")
            elif kind == "live_stop":
                live_dir = directory / "live_stub"
                saved = live_dir / "transcript.txt"
                saved.write_text("Живая фраза", encoding="utf-8")
                emit("live_stopped", session_dir=str(live_dir), saved_files=[str(saved)], recordings={}, audio_recorded=False)
            elif kind == "llm_start" and os.environ.get("GIGAAM_TEST_REJECT_AFTER_CANCEL"):
                threading.Thread(target=reject_start, args=("llm_start",), daemon=True).start()
            elif kind == "llm_start" and os.environ.get("GIGAAM_TEST_LONG_LLM_RESULT"):
                threading.Thread(target=long_llm_result, daemon=True).start()
            elif kind == "llm_start" and os.environ.get("GIGAAM_TEST_BLOCK_ON_LLM"):
                child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(30)"])
                (directory / "cli-child.pid").write_text(str(child.pid))
                emit("llm_started", mode="summary", index=1, total=1)
                print("\x1b[2Junstructured stdout diagnostic", flush=True)
                print("\x1b[31mfixture stderr diagnostic\x1b[0m", file=sys.stderr, flush=True)
                # Воспроизводим движок, переставший читать stdin; остановить его
                # сможет только владелец процесса, не очередная JSON-команда.
                threading.Event().wait()
    finally:
        closing.set()
        stopped.set()
        resolver.close()


if __name__ == "__main__":
    main()
