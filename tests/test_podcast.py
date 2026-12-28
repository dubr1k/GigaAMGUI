"""One aligned recording, one export per format; no intermediate transcripts."""
from pathlib import Path
from types import SimpleNamespace

import pytest

from src.core.processor import TranscriptionProcessor


@pytest.fixture
def tracks(tmp_path, monkeypatch):
    paths = [tmp_path / 'a' / 'mic.wav', tmp_path / 'b' / 'mic.wav']
    for path in paths:
        path.parent.mkdir()
        path.write_bytes(b'input')
    lines = [
        [{'transcription': 'Первый.', 'boundaries': (1, 3)},
         {'transcription': 'Конец.', 'boundaries': (7, 9)}],
        [{'transcription': 'Старт.', 'boundaries': (0, 1)},
         {'transcription': 'Вместе.', 'boundaries': (1, 4)}],
    ]
    loader = SimpleNamespace(transcribe_longform=lambda path, **kw: lines.pop(0))
    processor = TranscriptionProcessor(loader, None, logger=lambda _: None)
    monkeypatch.setattr(processor.audio_converter, 'convert_to_wav', lambda path, *a, **k: path)
    monkeypatch.setattr('src.core.processor.AudioConverter.get_media_duration', lambda path: 9 if path == str(paths[0]) else 4)
    return processor, list(map(str, paths)), tmp_path / 'out'


def test_podcast_exports_only_merged_speaker_formats(tracks, monkeypatch):
    processor, files, out = tracks
    out.mkdir()
    (out / 'podcast_diarize.txt').write_text('keep')
    original = processor.process_file

    def check(*args, **kwargs):
        assert not kwargs['enable_diarization'] and kwargs['output_formats'] == []
        return original(*args, **kwargs)

    monkeypatch.setattr(processor, 'process_file', check)
    result = processor.process_podcast(files, str(out), output_formats=[
        'txt', 'txt_diarize', 'txt_timecodes', 'srt', 'vtt', 'md',
    ])
    assert result['success'], result['error']
    assert result['media_duration'] == 9
    assert [u['speaker'] for u in result['utterances']] == ['Спикер №2', 'Спикер №1', 'Спикер №2', 'Спикер №1']
    assert (out / 'podcast_diarize.txt').read_text() == 'keep'
    expected = {'podcast_1' + s for s in ('_diarize.txt', '_diarize_timecodes.txt', '.md', '.srt', '.vtt')}
    assert {Path(f).name for f in result['saved_files']} == expected
    assert {p.name for p in out.iterdir()} == expected | {'podcast_diarize.txt'}
    for file in result['saved_files']:
        text = Path(file).read_text(encoding='utf-8')
        assert 'Спикер №1' in text and 'Спикер №2' in text
        assert text.index('Старт') < text.index('Первый') < text.index('Вместе') < text.index('Конец')
    assert '00:00:07,000' in (out / 'podcast_1.srt').read_text(encoding='utf-8')


def test_podcast_interleaves_padded_segments_and_orders_overlapping_cues(tracks, monkeypatch):
    processor, files, out = tracks
    segments = iter([
        [{'transcription': 'Вопрос. Дальше.', 'boundaries': (0, 10), 'words': [
            {'text': 'Вопрос.', 'start': 1, 'end': 2}, {'text': 'Дальше.', 'start': 8, 'end': 9},
        ]}],
        [{'transcription': 'Согласен.', 'boundaries': (0.5, 6), 'words': [
            {'text': 'Согласен.', 'start': 4, 'end': 5},
        ]}],
    ])
    monkeypatch.setattr(processor, '_transcribe', lambda *args: next(segments))
    result = processor.process_podcast(files, str(out), output_formats=['srt', 'txt'])
    assert result['success'] and len(result['saved_files']) == 2
    for path in result['saved_files']:
        text = Path(path).read_text(encoding='utf-8')
        assert text.index('Вопрос') < text.index('Согласен') < text.index('Дальше')
        assert text.count('Спикер №1') == 2


def test_podcast_subtitle_cues_do_not_jump_backwards(tracks, monkeypatch):
    processor, files, out = tracks
    segments = iter([
        [{'transcription': 'Раз. Два. Три.', 'boundaries': (0, 12)}],
        [{'transcription': 'Ответ.', 'boundaries': (2, 3)}],
    ])
    monkeypatch.setattr(processor, '_transcribe', lambda *args: next(segments))
    result = processor.process_podcast(files, str(out), output_formats=['srt', 'vtt'])
    assert len(result['saved_files']) == 2
    for path in result['saved_files']:
        text = Path(path).read_text(encoding='utf-8')
        starts = [line.split()[0] for line in text.splitlines() if ' --> ' in line]
        assert len(starts) == 4 and starts == sorted(starts)
        assert text.index('Раз') < text.index('Ответ') < text.index('Два')
        if path.endswith('.srt'):
            assert 'Спикер №1: Два.' in text


@pytest.mark.parametrize('stop', ['cancel', 'failure'])
def test_podcast_never_writes_incomplete_session(tracks, monkeypatch, stop):
    processor, files, out = tracks
    calls = []

    def recognize(*args, **kwargs):
        calls.append(True)
        if len(calls) == 2:
            raise ValueError('bad track')
        return [{'transcription': 'Начало.', 'boundaries': (0, 1)}]

    monkeypatch.setattr(processor, '_transcribe', recognize)
    result = processor.process_podcast(files, str(out), cancel_check=lambda: stop == 'cancel' and bool(calls))
    assert not result['success'] and not list(out.glob('*'))
    if stop == 'cancel':
        assert result['cancelled'] and len(calls) == 1
    else:
        assert 'bad track' in result['error'] and len(calls) == 2
