"""A long session rolls its recordings into segments; none of them may be forgotten."""

import base64

import numpy as np
import soundfile as sf

from src.core.diarization.base import SpeakerSegment
from src.live.recorder import SessionRecorder, resolve_recording_position
from src.live.session import LiveSession
from src.live.types import CaptureSource, DiarizationMode, LiveSettings, PcmChunk, TranscriptEvent
from src.services.live_worker_service import LiveWorkerService

SEGMENT_BYTES = 48_000 * 3  # one second of 48 kHz mono PCM_24 per segment


class FakeAdapter:
    def start(self, on_chunk, on_event):
        self.on_chunk = on_chunk

    def pause(self):
        return None

    def resume(self):
        return None

    def stop(self):
        return None


class NullScheduler:
    def submit(self, chunk):
        return None

    def flush(self):
        return None

    def close(self, timeout=None):
        return True


def small_segments(session_dir, sources, record_mix):
    return SessionRecorder(session_dir, sources, record_mix, segment_max_bytes=SEGMENT_BYTES)


def feed(adapter, seconds, source=CaptureSource.MIC):
    for index in range(int(seconds * 10)):
        frames = np.full((4_800, 1), 0.1, dtype=np.float32)
        adapter.on_chunk(PcmChunk(source, 48_000, 1, index * 4_800, frames, 1 + index * 100_000_000))


def test_session_result_lists_every_segment_of_a_rolled_recording(tmp_path):
    """Only the first file of each track was returned: after ~15 min of 48 kHz
    stereo the rest of the session's audio was missing from the result."""
    adapter = FakeAdapter()
    session = LiveSession(
        tmp_path,
        LiveSettings(record_mix_audio=False),
        {CaptureSource.MIC: adapter},
        scheduler_factory=lambda source, on_final, on_partial, on_error: NullScheduler(),
        recorder_factory=small_segments,
    )
    session.start()
    feed(adapter, 2.5)

    result = session.stop()

    names = [path.name for path in result.recording_files["mic"]]
    assert names == ["mic.flac", "mic-002.flac", "mic-003.flac"]
    assert result.recordings == {CaptureSource.MIC: result.session_dir / "mic.flac"}


def test_after_stop_diarization_hears_every_segment(tmp_path):
    adapter = FakeAdapter()
    heard = []

    class WholeFileDiarizer:
        def diarize(self, path):
            info = sf.info(path)
            heard.append((path, info.frames))
            return [SpeakerSegment(0.0, info.frames / info.samplerate, "A")]

    session = LiveSession(
        tmp_path,
        LiveSettings(diarization_mode=DiarizationMode.AFTER_STOP, record_mix_audio=False),
        {CaptureSource.MIC: adapter},
        scheduler_factory=lambda source, on_final, on_partial, on_error: NullScheduler(),
        recorder_factory=small_segments,
        diarization_factory=lambda backend: WholeFileDiarizer(),
    )
    session.start()
    feed(adapter, 2.5)
    late = TranscriptEvent("mic-late", 0, CaptureSource.MIC, 32_000, 36_000, 1, "late words", "final")
    session._on_final(late)

    session.stop()

    assert [frames for _path, frames in heard] == [120_000]
    labelled = {event.event_id: event.speaker for event in session._journal.latest_events()}
    assert labelled["mic-late"] == "Speaker 1"
    assert not [path for path in session.session_dir.iterdir() if "diarize" in path.name]


def test_worker_reports_every_recording_file(tmp_path):
    """live_stopped.recordings names one file per source; the new
    recording_files lists every segment of every track."""
    messages = []

    class Scheduler(NullScheduler):
        def __init__(self, *args):
            return None

    service = LiveWorkerService(
        lambda message_type, **payload: messages.append({"type": message_type, **payload}),
        # 16 kHz mono: SEGMENT_BYTES holds 3 s per segment.
        session_factory=lambda *args, **kwargs: LiveSession(*args, recorder_factory=small_segments, **kwargs),
        scheduler_factory=Scheduler,
    )
    service.start({"type": "live_start", "session_root": str(tmp_path), "sources": ["mic"]})
    session_dir = service.session.session_dir
    pcm = base64.b64encode(np.full(1_600, 3_276, dtype=np.int16).tobytes()).decode("ascii")
    for seq in range(40):
        service.audio({
            "type": "live_audio", "source": "mic", "seq": seq, "sample_offset": seq * 1_600,
            "timestamp_ns": seq * 100_000_000, "pcm": pcm,
        })

    service.stop()

    stopped = messages[-1]
    assert stopped["type"] == "live_stopped"
    assert stopped["recordings"] == {"mic": str(session_dir / "mic.flac")}
    assert stopped["recording_files"] == {"mic": [str(session_dir / "mic.flac"), str(session_dir / "mic-002.flac")]}


def test_resolve_recording_position_handles_1800s_rollover_gaps_and_rates(tmp_path):
    """Часть 1 заканчивается на 1800-й секунде -> resolve(1800950) == (part2, 950)."""
    part1 = str(tmp_path / "mic.flac")
    part2 = str(tmp_path / "mic-002.flac")
    manifest_1800 = {
        "rate": 48_000,
        "channels": 1,
        "segments": [
            {
                "path": part1,
                "frames": 1800 * 48_000,
                "start_ms": 0,
                "end_ms": 1_800_000,
                "spans": [
                    {
                        "session_start_sample": 0,
                        "session_end_sample": 1800 * 48_000,
                        "file_start_frame": 0,
                        "frames": 1800 * 48_000,
                    }
                ],
            },
            {
                "path": part2,
                "frames": 600 * 48_000,
                "start_ms": 1_800_000,
                "end_ms": 2_400_000,
                "spans": [
                    {
                        "session_start_sample": 1800 * 48_000,
                        "session_end_sample": 2400 * 48_000,
                        "file_start_frame": 0,
                        "frames": 600 * 48_000,
                    }
                ],
            },
        ],
    }
    assert resolve_recording_position(manifest_1800, 1_800_950) == (part2, 950)
    assert resolve_recording_position(manifest_1800, 950) == (part1, 950)

    # Разрыв захвата (capture gap) и разные частоты дорожек (48 кГц mic и 44.1 кГц system).
    recorder = SessionRecorder(tmp_path / "gap", record_sources=True, record_mix=False, segment_max_bytes=SEGMENT_BYTES)
    # 0.5 с записано, затем разрыв 2.0 с (sample_offset прыгнул на +2.0 с), затем ещё 1.0 с.
    recorder.write(PcmChunk(CaptureSource.MIC, 48_000, 1, 0, np.full((24_000, 1), 0.1, dtype=np.float32), 1))
    recorder.write(PcmChunk(CaptureSource.MIC, 48_000, 1, 120_000, np.full((48_000, 1), 0.1, dtype=np.float32), 2))
    recorder.write(PcmChunk(CaptureSource.SYSTEM, 44_100, 1, 0, np.full((44_100, 1), 0.1, dtype=np.float32), 3))
    recorder.close()
    artifacts = recorder.playback_manifest()

    # Внутри разрыва захвата (1000 мс) — None; после разрыва (2600 мс) — 600 мс в файле (0.5 с + 0.1 с)!
    assert resolve_recording_position(artifacts["mic"], 1_000) is None
    resolved_after_gap = resolve_recording_position(artifacts["mic"], 2_600)
    assert resolved_after_gap is not None
    assert resolved_after_gap[0].endswith("mic.flac")
    assert resolved_after_gap[1] == 600
    # Вторая дорожка (44.1 кГц) разрешается по собственной частоте.
    resolved_sys = resolve_recording_position(artifacts["system"], 500)
    assert resolved_sys is not None
    assert resolved_sys[0].endswith("system.flac")
    assert resolved_sys[1] == 500
    # Режим без записи возвращает None.
    assert resolve_recording_position(None, 500) is None
