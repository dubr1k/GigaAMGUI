"""Прогнать один реальный файл через JSONL-worker замороженного companion.

``ping``/``pong`` доказывает только, что бинарник стартует. Транскрибация
ломается глубже: колесо scipy, которое dyld новой macOS отказывается грузить,
или ``auto``-backend, который в офлайн-раскладке тянется за MLX-моделью, — ни то,
ни другое импортом модулей не поймать. Скрипт делает то же, что GigaAMLiquid:
держит stdin открытым, шлёт ``start`` и ждёт ``completed`` (worker завершает
фоновую задачу только пока stdin жив).

Использование::

    python scripts/native_worker_smoke.py \\
        stage/.../GigaAMWorker.app/Contents/MacOS/GigaAMWorker \\
        clip.wav out_dir [--backend auto] [--model v3_e2e_rnnt] [--timeout 600]

Код возврата 0 только при ``completed.success == true`` и непустом файле
результата. Окружение (``HF_HOME``, ``HF_HUB_OFFLINE`` …) наследуется как есть,
чтобы вызывающая сторона могла воспроизвести раскладку релиза.

``--live`` гоняет тот же клип через live-протокол (``live_start`` →
``live_audio`` чанками по 100 мс → ``live_stop``), как это делает страница Live
в GigaAMLiquid, и требует хотя бы одного ``live_final`` и непустого
``transcript.txt`` в папке сессии.
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import subprocess
import sys
import threading
import time
import wave
from array import array
from collections.abc import Iterator, Sequence
from pathlib import Path


def _valid_languages(detected, language: str | None, expected: tuple[str, ...]) -> bool:
    """TinyASR должен вернуть явные распознанные языки в порядке появления."""
    if not isinstance(detected, list) or not detected:
        return False
    if not all(isinstance(value, str) and value in {"ru", "en", "uk"} for value in detected):
        return False
    ordered = tuple(dict.fromkeys(detected))
    if not expected and language in {"ru", "en", "uk"}:
        expected = (language,)
    return not expected or ordered == expected


def run_smoke(
    companion: Path,
    clip: Path,
    output_dir: Path,
    *,
    backend: str = "auto",
    model: str = "v3_e2e_rnnt",
    timeout: float = 600.0,
    language: str | None = None,
    expected_languages: tuple[str, ...] = (),
    podcast_track: Path | None = None,
) -> int:
    output_dir.mkdir(parents=True, exist_ok=True)
    if podcast_track and any(output_dir.iterdir()):
        print("native worker smoke: podcast output directory must be empty", flush=True)
        return 1
    command = {
        "type": "podcast_start" if podcast_track else "start",
        "files": [str(clip), str(podcast_track)] if podcast_track else [str(clip)],
        "output_dir": str(output_dir),
        "formats": ["txt"],
        "backend": backend,
        "model": model,
        "onnx_provider": "auto",
        "diarization": False,
        **({"asr_language": language} if language is not None else {}),
    }
    env = dict(os.environ, PYTHONUNBUFFERED="1", PYTHONIOENCODING="utf-8")
    started = time.monotonic()
    proc = subprocess.Popen(
        [str(companion), "--native-worker"],
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=sys.stderr,
        cwd=companion.parent,
        env=env,
        text=True,
        encoding="utf-8",
        bufsize=1,
    )
    assert proc.stdin is not None and proc.stdout is not None
    if podcast_track:
        proc.stdin.write(json.dumps({
            "type": "hello", "client": "liquid", "features": ["compact_completed", "timeline_chunks_v1"],
        }) + "\n")
    proc.stdin.write(json.dumps(command) + "\n")
    proc.stdin.flush()

    completed: dict | None = None
    full_results = []
    worker_errors: list[str] = []
    returncode = 1
    try:
        for line in proc.stdout:
            line = line.strip()
            if not line:
                continue
            try:
                message = json.loads(line)
            except json.JSONDecodeError:
                print(f"[worker] {line}", flush=True)
                continue
            kind = message.get("type")
            if kind == "log":
                print(f"[worker] {message.get('message', '')}", flush=True)
            elif kind == "error":
                worker_errors.append(str(message.get("message", "")))
                print(f"[worker] ERROR: {worker_errors[-1]}", flush=True)
                break
            elif kind == "file_completed" and podcast_track:
                full_results.append(message["result"])
            elif kind == "completed":
                completed = message
                break
            if time.monotonic() - started > timeout:
                print(f"native worker smoke: timeout after {timeout:.0f}s", flush=True)
                break
    finally:
        try:
            proc.stdin.close()
        except OSError:
            pass
        try:
            returncode = proc.wait(timeout=30)
        except subprocess.TimeoutExpired:
            proc.kill()

    if worker_errors or returncode != 0:
        print(f"native worker smoke: worker errors={worker_errors}, status={returncode}", flush=True)
        return 1
    if completed is None:
        print("native worker smoke: worker exited without `completed`", flush=True)
        return 1
    if not completed.get("success"):
        print(f"native worker smoke: completed.success is false: {completed}", flush=True)
        return 1
    if language is not None or expected_languages:
        results = completed.get("results", [])
        if not results or any(
            result.get("asr_language") != (language or "auto")
            or not _valid_languages(result.get("languages"), language, expected_languages)
            or result.get("language") not in result.get("languages", [])
            for result in results
        ):
            print(f"native worker smoke: language metadata not confirmed: {results}", flush=True)
            return 1
        print(f"native worker smoke: languages={results[0]['languages']!r}", flush=True)
    result = output_dir / ("podcast_diarize.txt" if podcast_track else f"{clip.stem}.txt")
    if podcast_track:
        results = completed.get("results", [])
        if (len(results) != 1 or len(full_results) != 1 or full_results[0].get("tracks") != command["files"]
                or completed.get("cancelled") or list(output_dir.iterdir()) != [result]
                or not all(item.get("success") and item.get("file_path") == str(clip)
                           and item.get("saved_files") == [str(result)] for item in (results[0], full_results[0]))):
            print("native worker smoke: expected one result for both tracks", flush=True)
            return 1
    if not result.is_file():
        print(f"native worker smoke: result file missing: {result}", flush=True)
        return 1
    text = result.read_text(encoding="utf-8", errors="replace").strip()
    if podcast_track and not all(f"[Спикер №{i}]" in text for i in (1, 2)):
        print("native worker smoke: missing podcast speaker", flush=True)
        return 1
    if not text:
        # A silent or truncated clip yields success=true with nothing recognised;
        # that proves nothing about the ASR chain.
        print(f"native worker smoke: transcript is empty: {result}", flush=True)
        return 1
    elapsed = time.monotonic() - started
    print(f"native worker smoke: OK in {elapsed:.1f}s, backend={backend}, model={model}: {text!r}", flush=True)
    return 0


def pcm_chunks(
    samples: Sequence[int],
    sample_rate: int,
    chunk_seconds: float = 0.1,
    *,
    first_seq: int = 0,
    first_offset: int = 0,
) -> Iterator[dict]:
    """Yield ``live_audio`` payloads from int16 mono samples, 100 ms each.

    Pure Python on purpose: the Swift CI job runs this with the runner's
    system python3, which has no numpy.
    """
    frames_per_chunk = int(sample_rate * chunk_seconds)
    for index, start in enumerate(range(0, len(samples), frames_per_chunk)):
        block = array("h", samples[start:start + frames_per_chunk])
        if sys.byteorder != "little":
            block.byteswap()
        offset = first_offset + start
        yield {
            "type": "live_audio",
            "source": "mic",
            "seq": first_seq + index,
            "sample_offset": offset,
            "timestamp_ns": int(offset / sample_rate * 1_000_000_000),
            "pcm": base64.b64encode(block.tobytes()).decode("ascii"),
        }


def _load_wav_16k_mono(path: Path) -> array:
    """Read a 16-bit PCM WAV as int16 mono at 16 kHz (linear resampling)."""
    with wave.open(str(path), "rb") as handle:
        rate, channels, width = handle.getframerate(), handle.getnchannels(), handle.getsampwidth()
        raw = handle.readframes(handle.getnframes())
    if width != 2:
        raise SystemExit("live smoke expects a 16-bit PCM WAV")
    interleaved = array("h")
    interleaved.frombytes(raw)
    if sys.byteorder != "little":
        interleaved.byteswap()
    if channels > 1:
        mono = array("h", (
            sum(interleaved[i:i + channels]) // channels for i in range(0, len(interleaved), channels)
        ))
    else:
        mono = interleaved
    if rate == 16_000:
        return mono
    step = rate / 16_000
    total = int(len(mono) / step)
    resampled = array("h")
    for index in range(total):
        position = index * step
        left = int(position)
        right = min(left + 1, len(mono) - 1)
        weight = position - left
        resampled.append(int(mono[left] * (1 - weight) + mono[right] * weight))
    return resampled


def run_live_smoke(
    companion: Path,
    clip: Path,
    session_root: Path,
    *,
    backend: str = "auto",
    model: str = "v3_e2e_rnnt",
    timeout: float = 600.0,
    language: str | None = None,
    expected_languages: tuple[str, ...] = (),
    worker_args: tuple[str, ...] = ("--native-worker",),
) -> int:
    session_root.mkdir(parents=True, exist_ok=True)
    samples = _load_wav_16k_mono(clip)
    env = dict(os.environ, PYTHONUNBUFFERED="1", PYTHONIOENCODING="utf-8")
    started = time.monotonic()
    proc = subprocess.Popen(
        [str(companion), *worker_args],
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=sys.stderr,
        cwd=companion.parent,
        env=env,
        text=True,
        encoding="utf-8",
        bufsize=1,
    )
    assert proc.stdin is not None and proc.stdout is not None

    def send(message: dict) -> None:
        proc.stdin.write(json.dumps(message) + "\n")
        proc.stdin.flush()

    # Send PCM in parallel with reading partial/final events: Windows pipe
    # buffers can fill before a 25s multilingual clip has been written.
    send_errors: list[str] = []

    def send_audio() -> None:
        try:
            send({
                "type": "live_start", "session_root": str(session_root), "sources": ["mic"], "sample_rate": 16_000,
                "diarization_mode": "off", "exports": {"txt": True},
                "backend": backend, "model": model, "onnx_provider": "auto",
                **({"asr_language": language} if language is not None else {}),
            })
            sent = 0
            for chunk in pcm_chunks(samples, 16_000):
                send(chunk)
                sent += 1
            # Trailing silence lets the scheduler finalize the last utterance before stop.
            silence = array("h", bytes(16_000 * 4 * 2))
            for chunk in pcm_chunks(silence, 16_000, first_seq=sent, first_offset=len(samples)):
                send(chunk)
            send({"type": "live_stop"})
        except OSError as exc:
            send_errors.append(str(exc))
            try:
                proc.stdin.close()
            except OSError:
                pass

    sender = threading.Thread(target=send_audio, daemon=True)
    sender.start()

    finals: list[str] = []
    final_languages: list[str | None] = []
    stopped: dict | None = None
    worker_errors: list[str] = []
    returncode = 1
    try:
        for line in proc.stdout:
            line = line.strip()
            if not line:
                continue
            try:
                message = json.loads(line)
            except json.JSONDecodeError:
                print(f"[worker] {line}", flush=True)
                continue
            kind = message.get("type")
            if kind == "log":
                print(f"[worker] {message.get('message', '')}", flush=True)
            elif kind == "error":
                worker_errors.append(str(message.get("message", "")))
                print(f"[worker] ERROR: {worker_errors[-1]}", flush=True)
            elif kind == "live_capture_event" and message.get("kind") != "status":
                worker_errors.append(str(message))
            elif kind == "live_status" and (message.get("state") == "failed" or message.get("failed_sources")):
                worker_errors.append(str(message))
            elif kind == "live_final":
                finals.append(str(message.get("text", "")))
                final_languages.append(message.get("language"))
            elif kind == "live_stopped":
                stopped = message
                break
            if time.monotonic() - started > timeout:
                print(f"live smoke: timeout after {timeout:.0f}s", flush=True)
                break
    finally:
        sender.join(timeout=30)
        if sender.is_alive():
            proc.kill()
            sender.join(timeout=5)
            send_errors.append("PCM writer did not finish")
        try:
            proc.stdin.close()
        except OSError:
            pass
        try:
            returncode = proc.wait(timeout=30)
        except subprocess.TimeoutExpired:
            proc.kill()

    if worker_errors or send_errors or returncode != 0:
        print(f"live smoke: worker errors={worker_errors}, send errors={send_errors}, status={returncode}", flush=True)
        return 1
    if stopped is None:
        print("live smoke: worker exited without `live_stopped`", flush=True)
        return 1
    if not finals:
        print("live smoke: no `live_final` events", flush=True)
        return 1
    if language is not None or expected_languages:
        if not _valid_languages(final_languages, language, expected_languages):
            print(f"live smoke: language metadata not confirmed: {final_languages}", flush=True)
            return 1
        print(f"live smoke: languages={final_languages!r}", flush=True)
    transcript = next((Path(p) for p in stopped.get("saved_files", []) if p.endswith("transcript.txt")), None)
    if transcript is None or not transcript.is_file() or not transcript.read_text(encoding="utf-8").strip():
        print(f"live smoke: transcript.txt missing or empty: {stopped}", flush=True)
        return 1
    elapsed = time.monotonic() - started
    print(f"live smoke: OK in {elapsed:.1f}s, backend={backend}, model={model}, finals={finals!r}", flush=True)
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=(__doc__ or "").split("\n\n", 1)[0])
    parser.add_argument("companion", type=Path, help="исполняемый файл companion (Contents/MacOS/GigaAMWorker)")
    parser.add_argument("clip", type=Path, help="аудиофайл для транскрибации")
    parser.add_argument("output_dir", type=Path, help="куда писать результат (для --live: корень сессий)")
    parser.add_argument("--backend", default="auto", help="ASR backend, как его передаёт GigaAMLiquid (по умолчанию auto)")
    parser.add_argument("--model", default="v3_e2e_rnnt", help="ASR model, как его передаёт GigaAMLiquid")
    parser.add_argument("--timeout", type=float, default=600.0)
    parser.add_argument("--language", choices=("auto", "ru", "en", "uk"), default=None,
                        help="Язык TinyASR (если указан, проверяет метаданные результата)")

    parser.add_argument(
        "--expect-language", action="append", choices=("ru", "en", "uk"), default=[],
        help="Ожидаемый язык речи (повторить для нескольких языков в порядке появления)",
    )
    parser.add_argument("--podcast-track", type=Path, help="вторая синхронная дорожка подкаста")
    parser.add_argument("--live", action="store_true", help="прогнать клип через live_start/live_audio/live_stop")
    parser.add_argument(
        "--worker-arg", action="append", default=None,
        help="аргумент запуска worker'а вместо --native-worker (можно повторять; пустое значение — без аргументов)",
    )
    args = parser.parse_args(argv)
    if args.expect_language and args.language in {"ru", "en", "uk"} and args.expect_language != [args.language]:
        parser.error("--expect-language must match the requested manual language")
    if args.expect_language and args.language is None:
        args.language = "auto"
    expected = ({"expected_languages": tuple(args.expect_language)} if args.expect_language else {})
    if not os.access(args.companion, os.X_OK):
        parser.error(f"companion не исполняемый: {args.companion}")
    if not args.clip.is_file():
        parser.error(f"нет аудиофайла: {args.clip}")
    if args.podcast_track:
        if args.live or args.language or not args.podcast_track.is_file():
            parser.error("--podcast-track requires a second file and batch mode without --language")
        expected["podcast_track"] = args.podcast_track.resolve()
    if args.live:
        worker_args = ("--native-worker",) if args.worker_arg is None else tuple(a for a in args.worker_arg if a)
        return run_live_smoke(
            args.companion.resolve(),
            args.clip.resolve(),
            args.output_dir.resolve(),
            backend=args.backend,
            model=args.model,
            timeout=args.timeout,
            language=args.language,
            worker_args=worker_args,
            **expected,
        )
    return run_smoke(
        args.companion.resolve(),
        args.clip.resolve(),
        args.output_dir.resolve(),
        backend=args.backend,
        model=args.model,
        timeout=args.timeout,
        language=args.language,
        **expected,
    )


if __name__ == "__main__":
    raise SystemExit(main())
