"""Таймкоды остаются с результатом, а не с исходной записью или в общем индексе."""
from __future__ import annotations

import json
import math
import re
from pathlib import Path

from src.utils.atomic_json import load_json, write_text_atomic

_TIMELINE = 'playback.json'
_CLOCK = r'(?:\d+:)?\d+:\d{2}(?:[.,]\d{3})?'
_TIME_LINE = re.compile(rf'^(?:\[|- `)({_CLOCK}) - ({_CLOCK})(?:\]|`) (.+)$', re.MULTILINE)
_SUBTITLE = re.compile(rf'^({_CLOCK}) --> ({_CLOCK})\n(.+?)(?=\n\n|\Z)', re.MULTILINE | re.DOTALL)


def _word_times(words: list) -> list:
    # CTC иногда пропускает отдельные слова. Остальные сохраняют точные границы.
    times = []
    for word in words:
        try:
            start, end = float(word['start']), float(word['end'])
        except (KeyError, TypeError, ValueError):
            continue
        if not (0 <= start < end and math.isfinite(end) and word.get('text')):
            continue
        times.append({'text': word['text'], 'start': start, 'end': end})
    return times


def save_timeline(directory: Path, utterances: list) -> None:
    # Только поля, нужные для синхронизации: метаданные процессора могут содержать пути.
    segments = []
    for utterance in utterances:
        text = (utterance.get('transcription') or '').strip()
        if not text:
            continue
        start, end = utterance['boundaries']
        segment = {'text': text, 'start': float(start), 'end': float(end)}
        if speaker := utterance.get('speaker'):
            segment['speaker'] = speaker
        if utterance.get('words') and (words := _word_times(utterance['words'])):
            segment['words'] = words
        segments.append(segment)
    if segments:
        write_text_atomic(directory / _TIMELINE, json.dumps(segments, ensure_ascii=False, allow_nan=False,
                                                           separators=(',', ':')))


def _seconds(clock: str) -> float:
    seconds = 0.0
    for part in clock.replace(',', '.').split(':'):
        seconds = seconds * 60 + float(part)
    return seconds


def load_timeline(directory: Path, files: list[dict]) -> list[dict]:
    segments = load_json(str(directory / _TIMELINE), [])
    if segments:
        return segments

    # Старые задачи: по возможности используем субтитры с точностью до миллисекунд.
    by_format = {file['format']: file['content'] for file in files}
    for fmt in ('vtt', 'srt', 'txt_diarize_timecodes', 'txt_timecodes', 'md'):
        pattern = _SUBTITLE if fmt in ('vtt', 'srt') else _TIME_LINE
        for match in pattern.finditer(by_format.get(fmt, '')):
            start, end, text = match.groups()
            if fmt == 'vtt':
                text = re.sub(r'^<v ([^>]+)>', r'\1: ', text)
            segments.append({'text': text.strip(), 'start': _seconds(start), 'end': _seconds(end)})
        if segments:
            break
    return segments
