import subprocess

import pytest

from src.utils.audio_converter import _find_ffmpeg, ffmpeg_available
from src.utils.cancellation import ProcessingCancelled
from src.utils.video_clip import export_video_clip


@pytest.fixture(scope='module')
def ffmpeg():
    if not ffmpeg_available():
        pytest.skip('FFmpeg is not installed')
    return _find_ffmpeg()


def test_excerpt_starts_at_selected_frame_and_contains_audio(tmp_path, ffmpeg):
    source = tmp_path / 'Интервью 01.mp4'
    destination = tmp_path / 'фрагмент.mp4'
    # First second red, second blue. A stream copy from the previous keyframe
    # instead of an accurate cut would also include the red portion.
    subprocess.run([
        ffmpeg, '-v', 'error', '-f', 'lavfi', '-i',
        'color=red:s=64x48:r=20:d=1[r];color=blue:s=64x48:r=20:d=1[b];[r][b]concat=n=2:v=1:a=0',
        '-f', 'lavfi', '-i', 'sine=frequency=600:duration=2', '-c:v', 'mpeg4', '-g', '60',
        '-c:a', 'aac', str(source),
    ], check=True)
    original = source.read_bytes()
    assert export_video_clip(source, destination, 1050, 1550) == destination
    assert source.read_bytes() == original
    pixels = subprocess.check_output([
        ffmpeg, '-v', 'error', '-i', str(destination), '-map', '0:v', '-vf', 'scale=1:1',
        '-pix_fmt', 'rgb24', '-f', 'rawvideo', '-',
    ])
    assert len(pixels) == 10 * 3 and min(pixels[2::3]) > 200 and max(pixels[::3]) < 30
    samples = subprocess.check_output([
        ffmpeg, '-v', 'error', '-i', str(destination), '-map', '0:a', '-ac', '1',
        '-ar', '16000', '-f', 's16le', '-',
    ])
    assert 15500 < len(samples) < 17000 and any(samples)
    with pytest.raises(RuntimeError):
        export_video_clip(source, destination, 4000, 4200)
    assert destination.read_bytes()[4:8] == b'ftyp'


def test_clip_never_overwrites_source_or_leaves_partial_files(tmp_path, ffmpeg):
    source = tmp_path / 'source.mp4'
    source.write_bytes(b'original')
    target = tmp_path / 'clip.mp4'
    target.write_bytes(b'previous')
    with pytest.raises(ValueError):
        export_video_clip(source, source, 10, 30)
    with pytest.raises(ProcessingCancelled):
        export_video_clip(source, target, 10, 30, cancel_check=lambda: True)
    audio = tmp_path / 'audio.m4a'
    subprocess.run([ffmpeg, '-v', 'error', '-f', 'lavfi', '-i', 'sine=d=0.1', str(audio)], check=True)
    with pytest.raises(RuntimeError):
        export_video_clip(audio, target, 10, 30)
    assert source.read_bytes() == b'original'
    assert target.read_bytes() == b'previous'
    assert set(tmp_path.iterdir()) == {source, target, audio}


@pytest.mark.parametrize(('start', 'end'), [(-1, 200), (0, 0), (200, 150)])
def test_invalid_selection_rejected_before_encoding(tmp_path, start, end):
    with pytest.raises(ValueError):
        export_video_clip(tmp_path / 'source.mp4', tmp_path / 'clip.mp4', start, end)
