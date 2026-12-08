#!/usr/bin/env python3
"""Real packaged TinyASR UI: first run, offline restart, all languages and long audio.

Python is only a WebDriver controller and fixture validator. It does not provide
inference to the installed application. Fixture clips are attributed FLEURS
read speech, not an accuracy benchmark.
"""

import argparse
import base64
import hashlib
import http.client
import importlib.util
import json
import math
import os
import shutil
import sys
import traceback
import wave
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("rust_liquid_ui_proof", HERE / "ui-proof.py")
if SPEC is None or SPEC.loader is None:
    raise ImportError("Cannot load the packaged UI proof controller")
UI = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(UI)

RATE = 16000
MODEL = "tinyasr-en-ru-uk"
REVISION = "8ca4715e57fce38e7e48a3fc2558776dd29b1d53"
ASSETS = {
    "en-ru-uk.tzf": (38257705, "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"),
    "silero_vad.onnx": (2204103, "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"),
    "tinylid.bin": (4438743, "866dcbc28e0c02df2ef06bed564d0b94ccb7c680baa835fcc3f06ab01e7c123b"),
}
MARKERS = {"ru": "звонок", "en": "satellite", "uk": "ініціативу"}


def materialize_fixtures(source, output):
    """Decode only the three independently hashed public attribution records."""
    source = json.loads(source.read_text(encoding="utf-8"))
    records = source["records"]
    if set(records) != set(MARKERS):
        raise RuntimeError("Invalid TinyASR smoke fixture languages")
    output.mkdir(parents=True, exist_ok=True)
    pcm = {}
    for code in MARKERS:
        entry = records[code]
        data = zlib.decompress(base64.b64decode(entry["pcm_zlib_base64"], validate=True))
        if (len(data) != entry["pcm_bytes"] or
                hashlib.sha256(data).hexdigest() != entry["pcm_sha256"] or
                not 3 * RATE * 2 <= len(data) <= 9 * RATE * 2):
            raise RuntimeError(f"FLEURS {code} fixture hash or duration mismatch")
        pcm[code] = data

    silence = b"\0" * (2 * RATE * 2)
    fixtures = {**pcm, "mixed": pcm["ru"] + silence + pcm["en"] + silence + pcm["uk"]}
    fixtures["long"] = pcm["ru"] + b"\0" * (64 * RATE * 2 - len(pcm["ru"])) + pcm["en"] + silence + pcm["uk"]
    for name, data in fixtures.items():
        with wave.open(str(output / f"{name}.wav"), "wb") as stream:
            stream.setnchannels(1)
            stream.setsampwidth(2)
            stream.setframerate(RATE)
            stream.writeframes(data)
    return {name: output / f"{name}.wav" for name in fixtures}


def verify_cache(root):
    cache = root / "models" / "tinyasr" / REVISION
    if cache.is_symlink() or not cache.is_dir() or set(p.name for p in cache.iterdir()) != set(ASSETS):
        raise RuntimeError("TinyASR has an incomplete or duplicate model cache")
    fingerprints = {}
    for name, (size, digest) in ASSETS.items():
        path = cache / name
        if (path.is_symlink() or not path.is_file() or path.stat().st_size != size or
                hashlib.sha256(path.read_bytes()).hexdigest() != digest):
            raise RuntimeError(f"Invalid TinyASR model file {name}")
        fingerprints[name] = (path.stat().st_mtime_ns, digest)
    return fingerprints


def validate_export(data, transcript, expected, long_audio=False):
    words = data.get("words")
    segments = data.get("language_segments")
    duration = data.get("duration")
    if (not isinstance(words, list) or not words or not isinstance(segments, list) or not segments or
            not isinstance(duration, (int, float)) or not math.isfinite(duration) or duration <= 0):
        raise RuntimeError("TinyASR JSON lacks words, languages or valid duration")
    codes = []
    previous = 0.0
    by_language = {}
    for segment in segments:
        code, left, right = (segment[key] for key in ("language", "start", "end"))
        if not (code in MARKERS and math.isfinite(left) and math.isfinite(right)
                and previous - 0.001 <= left <= right <= duration + 0.001):
            raise RuntimeError(f"Invalid TinyASR language segment {segment}")
        previous = right
        if not codes or codes[-1] != code:
            codes.append(code)
        text = " ".join(word["word"] for word in words if left - 0.001 <= (word["start"] + word["end"]) / 2 <= right + 0.001)
        by_language[code] = by_language.get(code, "") + " " + text
        if long_audio and code == "en" and left < 60:
            raise RuntimeError("Long-file language timestamps restarted at the window boundary")
    if codes != expected:
        raise RuntimeError(f"Expected real recognized language sequence {expected}, found {codes}")
    if long_audio and duration <= 60:
        raise RuntimeError("Long fixture did not cross the TinyASR window boundary")
    previous = 0.0
    for word in words:
        left, right = word["start"], word["end"]
        if (not math.isfinite(left) or not math.isfinite(right) or
                not previous - 0.001 <= left <= right <= duration + 0.001 or not word["word"].strip()):
            raise RuntimeError(f"Invalid word timeline: {word}")
        previous = left
        if word.get("confidence") is not None:
            raise RuntimeError("TinyASR emitted a confidence score it does not provide")
    for code in expected:
        marker = MARKERS[code]
        if marker not in by_language[code].casefold() or transcript.casefold().count(marker) != 1:
            raise RuntimeError(f"TinyASR {code} marker absent or duplicated: {marker}")


def select(driver, selector, value):
    driver.click(selector)
    driver.click(f'{selector} option[value="{value}"]')
    if driver.property(selector, "value") != value:
        raise RuntimeError(f"Failed to set {selector}={value} via the UI")


def await_model(driver, selector):
    def available():
        try:
            driver.element(f'{selector} option[value="{MODEL}"]')
            return True
        except UI.WebDriverError as error:
            if error.code == "no such element":
                return False
            raise
    UI.wait_for("TinyASR model option", available, 30)


def run_case(app, native_driver, fixture, output, data_dir, diagnostics, language, expected, timeout,
             online=False, corrupt=False, long_audio=False):
    output.mkdir()
    diagnostics.mkdir(parents=True)
    driver = UI.WebDriver(app, native_driver, data_dir, diagnostics / "driver.log")
    try:
        driver.start()
        def wait_displayed(selector):
            try:
                return driver.state(selector, "displayed")
            except UI.WebDriverError as error:
                if error.code == "no such element":
                    return False
                raise
        UI.wait_for("processing page", lambda: wait_displayed("#choose-media"), 30)
        await_model(driver, "#asr-model")
        if driver.state("#asr-language-field", "displayed"):
            raise RuntimeError("TinyASR language control displayed for a different model")
        select(driver, "#asr-model", MODEL)
        if not driver.state("#asr-language-field", "displayed"):
            raise RuntimeError("TinyASR language control not displayed")
        if driver.property("#asr-language", "value") != "auto":
            raise RuntimeError("TinyASR language did not default to automatic recognition")
        if language != "auto":
            select(driver, "#asr-language", language)
        if online:
            UI.require_uninstalled_model(driver, MODEL)
            # Check the actual Live controls as well; the native streaming
            # inference gate uses real audio separately (no fake microphone).
            driver.click('.nav-item[data-page-target="live"]')
            await_model(driver, "#live-model")
            select(driver, "#live-model", MODEL)
            if driver.property("#live-language", "value") != "auto":
                raise RuntimeError("Live language did not default to auto")
            for code in ("ru", "en", "uk", "auto"):
                select(driver, "#live-language", code)
            driver.click('.nav-item[data-page-target="processing"]')
        if driver.state("#asr-diarization", "selected"):
            raise RuntimeError("Standalone TinyASR fixture unexpectedly enabled diarization")
        for fmt in ("txt", "json", "srt", "vtt", "md"):
            selector = f'.output-card input[value="{fmt}"]'
            if not driver.state(selector, "selected"):
                driver.click(selector)
            if not driver.state(selector, "selected"):
                raise RuntimeError(f"Cannot select TinyASR {fmt} export")

        UI.choose(driver, "#choose-media", fixture)
        def fixture_selected():
            try:
                return UI.same_path(driver.property("#selected-files .selected-file span", "textContent"), fixture)
            except UI.WebDriverError as error:
                if error.code == "no such element":
                    return False
                raise
        UI.wait_for("selected TinyASR fixture", fixture_selected, 30)
        UI.choose(driver, "#choose-output", output, folder=True)
        UI.wait_for("selected TinyASR output directory", lambda: UI.same_path(
            driver.property("#output-directory", "value"), output), 30)
        if list(output.iterdir()):
            raise RuntimeError("TinyASR output directory was not empty")
        driver.click("#start-processing")
        previous_status = None
        resets = 0
        def complete():
            nonlocal previous_status, resets
            try:
                state = driver.command("POST", "/execute/sync", {
                    "script": """
                        const result = document.querySelector('[data-page="result"]');
                        return {shown: !result.hidden && result.classList.contains('active'),
                                enabled: !document.querySelector('#start-processing').disabled,
                                status: document.querySelector('#progress-status').textContent};
                    """, "args": [],
                })
            except (http.client.RemoteDisconnected, ConnectionResetError) as error:
                resets += 1
                if resets > 5:
                    raise RuntimeError("Repeated WebDriver resets during TinyASR proof") from error
                return False
            if state["status"] != previous_status:
                previous_status = state["status"]
                print(f"TinyASR {fixture.name}/{language}: {previous_status}", flush=True)
            if corrupt:
                if state["shown"]:
                    raise RuntimeError("Offline corrupted model generated a transcript")
                return state["enabled"] and "автономный режим" in state["status"].lower()
            if state["shown"]:
                return True
            if state["enabled"]:
                raise RuntimeError(f"TinyASR ended without result: {state['status']}")
            return False
        UI.wait_for("TinyASR recognition result" if not corrupt else "offline corruption error", complete, timeout, interval=2)
        if corrupt:
            if list(output.iterdir()):
                raise RuntimeError("Offline corrupted cache generated export files")
            return
        paths = {fmt: output / f"{fixture.stem}.gigaam.{fmt}" for fmt in ("txt", "json", "srt", "vtt", "md")}
        if any(not path.is_file() or not path.stat().st_size for path in paths.values()):
            raise RuntimeError("TinyASR did not write every selected export format")
        transcript = paths["txt"].read_text(encoding="utf-8").strip()
        if driver.text("#result-content pre").strip() != transcript:
            raise RuntimeError("TinyASR TXT differs from the visible result")
        validate_export(json.loads(paths["json"].read_text(encoding="utf-8")), transcript, expected, long_audio)
        legend = driver.text("#result-language-legend").upper()
        if not all(code.upper() in legend for code in expected):
            raise RuntimeError("TinyASR language metadata not shown in result page")
        if ("-->" not in paths["srt"].read_text(encoding="utf-8") or
                not paths["vtt"].read_text(encoding="utf-8").startswith("WEBVTT") or
                transcript not in paths["md"].read_text(encoding="utf-8")):
            raise RuntimeError("TinyASR exported invalid subtitle or Markdown data")
        print(f"PASS installed UI TinyASR {fixture.name}: {expected}", flush=True)
    except Exception:
        traceback.print_exc()
        driver.screenshot(diagnostics / "failure.png")
        raise
    finally:
        original = sys.exc_info()[1]
        try:
            driver.close()
        except Exception as error:
            if original is None:
                raise
            original.add_note(f"WebDriver process cleanup failed: {error}")


def run_proof(app, fixtures_source, diagnostics, timeout):
    UI.check_display()
    native_driver = shutil.which("msedgedriver.exe" if sys.platform == "win32" else "WebKitWebDriver")
    if not native_driver or not app.is_file():
        raise RuntimeError("Installed app or native WebDriver missing")
    with UI.proof_temporary_directory() as temporary:
        root = Path(temporary)
        fixtures = materialize_fixtures(fixtures_source, root / "fixtures")
        data = root / "shared-models"
        data.mkdir()
        # Same model cache for all fresh application processes. Never touch
        # the user's default cache or copy a predownloaded model into this proof.
        os.environ["GIGAAM_DATA_DIR"] = str(data)
        os.environ.pop("HF_HUB_OFFLINE", None)
        args = app, native_driver
        def run(name, language, expected, **options):
            case = f"{name}-{language}" + ("-corrupt" if options.get("corrupt") else "")
            run_case(*args, fixtures[name], root / f"output-{case}", root / "app-data",
                     diagnostics / case, language, expected, timeout, **options)
        run("mixed", "auto", ["ru", "en", "uk"], online=True)
        first = verify_cache(data)
        os.environ["HF_HUB_OFFLINE"] = "1"
        for code in MARKERS:
            run(code, code, [code])
            if verify_cache(data) != first:
                raise RuntimeError("Offline restart replaced the verified TinyASR cache")
        run("long", "auto", ["ru", "en", "uk"], long_audio=True)
        if verify_cache(data) != first:
            raise RuntimeError("Long offline job modified the verified TinyASR cache")

        # Tamper one same-size file in proof-owned storage. Offline loading
        # must now fail before inference, rather than trusting a UI size hint.
        lid = data / "models" / "tinyasr" / REVISION / "tinylid.bin"
        with lid.open("r+b") as stream:
            first_byte = stream.read(1)
            stream.seek(0)
            stream.write(bytes([first_byte[0] ^ 0x01]))
        run("ru", "ru", ["ru"], corrupt=True)
        print("PASS: online first-run, offline restarts, long audio and corrupted-cache refusal", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--app", type=Path)
    parser.add_argument("--fixtures", type=Path, default=HERE / "tinyasr-smoke.json")
    parser.add_argument("--diagnostics", type=Path)
    parser.add_argument("--timeout", type=int, default=600)
    parser.add_argument("--materialize", type=Path)
    args = parser.parse_args()
    if args.materialize:
        materialize_fixtures(args.fixtures, args.materialize)
        return
    if not args.app or not args.diagnostics:
        parser.error("--app and --diagnostics required")
    run_proof(args.app.resolve(), args.fixtures.resolve(), args.diagnostics.resolve(), args.timeout)


if __name__ == "__main__":
    main()
