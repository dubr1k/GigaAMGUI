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


@pytest.mark.parametrize('stop', ['cancel', 'disk', 'conflict'])
def test_podcast_export_is_all_or_nothing(tracks, monkeypatch, stop):
    from src.core import export

    processor, files, out = tracks
    original = export.write_text_atomic
    writes = []

    def write(path, content):
        if writes and stop == 'disk':
            raise OSError('disk full')
        original(path, content)
        writes.append(path)
        if stop == 'conflict' and len(writes) == 1:
            (out / 'podcast.srt').write_text('external', encoding='utf-8')

    monkeypatch.setattr(export, 'write_text_atomic', write)
    result = processor.process_podcast(files, str(out), output_formats=['txt', 'srt'],
                                       cancel_check=lambda: stop == 'cancel' and bool(writes))
    assert writes and not result['success'] and not result['saved_files']
    assert result['cancelled'] == (stop == 'cancel')
    assert result['error']
    assert {file.name for file in out.iterdir()} == ({'podcast.srt'} if stop == 'conflict' else set())
    if stop == 'conflict':
        assert (out / 'podcast.srt').read_text(encoding='utf-8') == 'external'


def test_podcast_export_works_without_hardlinks(tracks, monkeypatch):
    processor, files, out = tracks

    def no_links(src, dst):
        raise OSError('links not supported')

    monkeypatch.setattr('src.core.export.os.link', no_links)
    result = processor.process_podcast(files, str(out), output_formats=['txt', 'srt'])
    assert result['success'] and len(result['saved_files']) == 2
    assert {file.name for file in out.iterdir()} == {'podcast_diarize.txt', 'podcast.srt'}


def test_podcast_rollback_leaves_replaced_file_intact(tracks, monkeypatch):
    import os

    processor, files, out = tracks
    link = os.link
    first = out / 'podcast_diarize.txt'

    def replace_before_failure(src, dst):
        if Path(dst) == first:
            link(src, dst)
            return
        replacement = out / 'other'
        replacement.write_text('external', encoding='utf-8')
        replacement.replace(first)
        raise FileExistsError('concurrent export')

    monkeypatch.setattr('src.core.export.os.link', replace_before_failure)
    result = processor.process_podcast(files, str(out), output_formats=['txt', 'srt'])
    assert not result['success'] and not result['saved_files']
    assert list(out.iterdir()) == [first] and first.read_text(encoding='utf-8') == 'external'


@pytest.mark.parametrize('outcome', ['success', 'failure', 'cancel', 'late_cancel'])
def test_liquid_podcast_protocol(tracks, monkeypatch, outcome):
    import io
    import json

    from src.tui_worker import TuiWorker

    processor, files, out = tracks
    output = io.StringIO()
    worker = TuiWorker(output)
    monkeypatch.setattr('src.core.model_loader.ModelLoader.load_model', lambda *args, **kw: True)
    monkeypatch.setattr('src.services.transcription_service.build_processor', lambda *args, **kw: processor)
    sources = []
    monkeypatch.setattr(worker._playback, 'register_source', lambda *a, **k: sources.append(a))
    original = processor._transcribe

    def recognize(path, *args):
        if path == files[1]:
            if outcome == 'failure':
                raise ValueError('bad track')
            if outcome == 'cancel':
                worker.handle({'type': 'cancel'})
        return original(path, *args)

    monkeypatch.setattr(processor, '_transcribe', recognize)
    if outcome == 'late_cancel':
        original_emit = worker.emit

        def emit(kind, **kwargs):
            original_emit(kind, **kwargs)
            if kind == 'file_completed':
                worker.handle({'type': 'cancel'})

        monkeypatch.setattr(worker, 'emit', emit)
    try:
        worker.handle({'type': 'hello', 'client': 'liquid', 'features': ['compact_completed', 'timeline_chunks_v1']})
        worker.handle({'type': 'podcast_start', 'files': files, 'output_dir': str(out), 'formats': ['txt', 'srt']})
        assert worker._task is not None, output.getvalue()
        worker._task.join(timeout=10)
        assert not worker._task.is_alive()
        events = [json.loads(line) for line in output.getvalue().splitlines()]
        assert 'podcast_v1' in events[0]['capabilities']
        assert [e['file'] for e in events if e['type'] == 'file_started'] == files
        assert not sources and not any(e['type'] == 'timeline_chunk' for e in events)
        finished = [e for e in events if e['type'] == 'file_completed']
        last = events[-1]
        assert last['type'] == 'completed' and last['success'] == (outcome in ('success', 'late_cancel'))
        assert last['cancelled'] == (outcome == 'cancel')
        if outcome not in ('success', 'late_cancel'):
            assert not list(out.glob('*'))
        if outcome == 'cancel':
            assert not finished and not last['results']
            return
        assert len(finished) == len(last['results']) == 1
        event = finished[0]
        result = event['result']
        assert event['file_index'] == 0 and result['file_path'] == event['file'] == files[0]
        assert result['tracks'] == files and 'utterances' not in result
        if outcome == 'failure':
            assert 'bad track' in result['error']
        else:
            assert {f.name for f in out.iterdir()} == {'podcast_diarize.txt', 'podcast.srt'}
            assert (out / 'podcast_diarize.txt').read_text(encoding='utf-8').startswith('[Спикер №2]')
    finally:
        worker.close()
