"""Распаковать общий лицензированный набор речи FLEURS для release gates."""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import wave
import zlib
from pathlib import Path

MANIFEST = Path(__file__).resolve().parents[1] / "rust-liquid" / "tinyasr-smoke.json"
LANGUAGES = ("ru", "en", "uk")


def materialize(output: Path) -> dict[str, str]:
    """Проверяем точный PCM, записываем 16 kHz mono WAV и возвращаем слова-маркеры."""
    records = json.loads(MANIFEST.read_text(encoding="utf-8"))["records"]
    output.mkdir(parents=True, exist_ok=True)
    clips = {}
    markers = {}
    for language in LANGUAGES:
        record = records[language]
        pcm = zlib.decompress(base64.b64decode(record["pcm_zlib_base64"], validate=True))
        if (len(pcm) != record["pcm_bytes"] or len(pcm) % 2
                or hashlib.sha256(pcm).hexdigest() != record["pcm_sha256"]):
            raise ValueError(f"Invalid speech fixture: {language}")
        clips[language] = pcm
        markers[language] = record["marker"]
    # Один непрерывный поток с паузами — реальное переключение языков для Live.
    clips["mixed"] = bytes(2 * 16_000 * 2).join(clips[lang] for lang in LANGUAGES)
    for name, pcm in clips.items():
        with wave.open(str(output / f"{name}.wav"), "wb") as stream:
            stream.setnchannels(1)
            stream.setsampwidth(2)
            stream.setframerate(16_000)
            stream.writeframes(pcm)
    return markers


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    materialize(args.output)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
