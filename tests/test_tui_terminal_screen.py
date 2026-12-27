"""Тесты экранного PTY-драйвера и сквозного чтения/воспроизведения в 80×24."""
import json
import os
import sys

import pytest

from tests.tui_terminal_driver import TerminalScreen, TerminalSession


def test_screen_overwrite_erase_cursor_and_split_utf8():
    screen = TerminalScreen(12, 3)
    encoded = "Запись".encode()
    screen.feed(encoded[:3])
    screen.feed(encoded[3:])
    assert screen.lines[0].startswith("Запись")
    screen.feed(b"\x1b[1;1Hnew\x1b[K")
    assert screen.lines[0] == "new         "
    screen.feed(b"\x1b[2;3H123\x1b[2D!\x1b[1X")
    assert screen.lines[1] == "  1!        "
    screen.feed(b"\x1b[2J")
    assert all(not line.strip() for line in screen.lines)


def test_screen_resize_and_wide_cells():
    screen = TerminalScreen(12, 3)
    screen.feed("🦄x\r\nвторая".encode())
    assert screen.lines[0].startswith("🦄x")
    assert screen.x == 6 and screen.y == 1
    screen.resize(8, 2)
    assert len(screen.cells) == 2
    assert len(screen.cells[0]) == 8
    screen.feed(b"\x1b[H\x1b[?25l\x1b[31mOK\x1b[0m")
    assert screen.lines[0].startswith("OKx")


def test_screen_ignores_osc_and_handles_chunked_escape_sequences():
    screen = TerminalScreen(20, 2)
    screen.feed(b"\x1b]0;title")
    screen.feed(b"\x07abc\x1b[")
    screen.feed(b"1;1HXYZ")
    assert screen.lines[0].startswith("XYZ")
    assert "title" not in "\n".join(screen.lines)


def _commands(directory, kind):
    record = directory / "commands.jsonl"
    if not record.exists():
        return []
    return [
        value
        for line in record.read_text(encoding="utf-8").splitlines()
        if (value := json.loads(line))["type"] == kind
    ]


@pytest.mark.skipif(sys.platform == "win32", reason="requires a Unix PTY")
def test_pty_manual_release_notes_navigation(tmp_path):
    binary = os.environ.get("GIGAAM_TUI_TEST_BINARY")
    if not binary:
        pytest.skip("set GIGAAM_TUI_TEST_BINARY to the built TUI")

    # Только фикстуры: настоящий обмен с воркером, без обращения к GitHub.
    python = tmp_path / "python"
    python.write_text(
        '#!/bin/sh\n'
        'case "$2:$3" in\n'
        '  tests.fixtures.tui_worker_stub:*) exec "$TEST_PYTHON" "$@" ;;\n'
        '  src.services.updates.source:--check-update) printf "%s\\n" "$TEST_OFFER" ;;\n'
        '  src.services.updates.source:--startup) exit 0 ;;\n'
        '  *) exit 1 ;;\n'
        'esac\n'
    )
    python.chmod(0o755)
    notes = ("## Русский\n\n1. **Запись**\n\n" + "Подробнее. " * 120
             + "\n\n## English\n\n> Preview\n\n" + "More. " * 200 + "\n\nLast paragraph")
    offer = json.dumps({"current": "1.0.0", "latest": "2.0.0", "available": True, "notes": notes})
    session = TerminalSession(binary, tmp_path, width=80, height=24, GIGAAM_PYTHON=str(python),
                              TEST_PYTHON=sys.executable, TEST_OFFER=offer, GIGAAM_SOURCE_MANAGER="shell")
    try:
        session.wait(lambda t: "● Готово" in t.text)
        session.command("/update")
        session.wait(lambda t: "1. Запись" in t.text and "gigaam --update" in t.text)
        session.click("2 EN")
        session.wait(lambda t: "Preview" in t.text and "Запись" not in t.text)
        session.resize(43, 15)
        session.wait(lambda t: "Preview" in t.text and "Esc" in t.text)
        session.send("\x1b[F")
        session.wait(lambda t: "Last paragraph" in t.text)
        session.send("1")
        session.wait(lambda t: "1. Запись" in t.text)
        session.send("\x1b")
        session.wait(lambda t: "GigaAM TUI" in t.text and "Запись" not in t.text)
    finally:
        session.close()


@pytest.mark.skipif(sys.platform == "win32", reason="requires a Unix PTY")
def test_pty_reader_open_next_word_play_950_pause_and_80x24(tmp_path):
    binary = os.environ.get("GIGAAM_TUI_TEST_BINARY")
    if not binary:
        pytest.skip("set GIGAAM_TUI_TEST_BINARY to the built TUI")
    audio = tmp_path / "meeting.wav"
    audio.write_bytes(b"RIFF....WAVE")

    session = TerminalSession(binary, tmp_path, width=80, height=24)
    try:
        session.wait(lambda t: "● Готово" in t.text)
        session.paste(str(audio))
        session.wait(lambda t: "Очередь (1)" in t.text)
        session.send("s")
        session.wait(lambda t: "Результаты (1)" in t.text)

        # F9 (or 'r') -> Results -> Enter opens reader and requests get_timeline on demand.
        session.send("r")
        session.wait(lambda t: "Результаты (1)" in t.text and "meeting.txt" in t.text)
        session.send("\r")
        session.wait(lambda t: "Да, да, в пять" in t.text)
        assert len(_commands(tmp_path, "get_timeline")) == 1

        # Right arrow moves to second "да" (950 ms), Enter plays at 950 ms, Space pauses.
        session.send("\x1b[C")  # Right
        session.send("\r")  # Enter -> playback_play(950)
        session.wait(lambda t: len(_commands(tmp_path, "playback_play")) == 1)
        play_cmd = _commands(tmp_path, "playback_play")[0]
        assert play_cmd["file_index"] == 0
        assert play_cmd["position_ms"] == 950

        session.send(" ")  # Space -> playback_pause
        session.wait(lambda t: len(_commands(tmp_path, "playback_pause")) == 1)

        # Esc closes reader and stops playback.
        session.send("\x1b")
        session.wait(lambda t: len(_commands(tmp_path, "playback_stop")) == 1)
    finally:
        session.close()


@pytest.mark.skipif(sys.platform == "win32", reason="requires a Unix PTY")
def test_pty_legacy_worker_and_local_live_at_80x24(tmp_path):
    binary = os.environ.get("GIGAAM_TUI_TEST_BINARY")
    if not binary:
        pytest.skip("set GIGAAM_TUI_TEST_BINARY to the built TUI")

    # 1. Legacy worker (no timeline_chunks_v1 / playback_v1 / live_local_capture_v1).
    legacy_dir = tmp_path / "legacy"
    legacy_dir.mkdir()
    audio = legacy_dir / "old.wav"
    audio.write_bytes(b"RIFF....WAVE")
    legacy = TerminalSession(binary, legacy_dir, width=80, height=24, GIGAAM_TEST_LEGACY_WORKER="1")
    try:
        legacy.wait(lambda t: "● Готово" in t.text)
        legacy.paste(str(audio))
        legacy.wait(lambda t: "Очередь (1)" in t.text)
        legacy.send("s")
        legacy.wait(lambda t: "Результаты (1)" in t.text)
        legacy.send("r")
        legacy.wait(lambda t: "old.txt" in t.text)
        legacy.send("\r")
        legacy.wait(lambda t: "Да, да, в пять" in t.text)
        assert _commands(legacy_dir, "get_timeline") == []
        legacy.send("\r")  # playback unsupported on legacy worker
        legacy.wait(lambda t: "не поддерживает воспроизведение" in t.text)
        assert _commands(legacy_dir, "playback_play") == []
    finally:
        legacy.close()

    # 2. Modern worker: /live starts local capture and Esc stops it cleanly.
    live_dir = tmp_path / "live"
    live_dir.mkdir()
    live = TerminalSession(binary, live_dir, width=80, height=24)
    try:
        live.wait(lambda t: "● Готово" in t.text)
        live.command("/live")
        live.wait(lambda t: "Живая фраза" in t.text)
        starts = _commands(live_dir, "live_start")
        assert len(starts) == 1
        assert starts[0]["capture"] == "local"
        live.send("\x1b")
        live.wait(lambda t: len(_commands(live_dir, "live_stop")) == 1)
    finally:
        live.close()
