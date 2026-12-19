"""JSONL-facing live session controller; audio is pushed by the native client."""

from __future__ import annotations

import base64
import binascii
import sys
import threading
from collections.abc import Callable
from pathlib import Path
from typing import Any

import numpy as np

from src.config import DIARIZATION_BACKEND
from src.core.playback_timeline import PlaybackTimeline
from src.live.asr import asr_scheduler_factory
from src.live.asr_backend import LazyModelBackend
from src.live.capture.factory import CaptureUnavailable, create_capture_adapter
from src.live.capture.push import PushCaptureAdapter
from src.live.diarization import BuiltinDiarizers
from src.live.exports import ExportSelection
from src.live.journal import default_session_root
from src.live.session import LiveSession, LiveStatus
from src.live.types import (
    CaptureEvent,
    CaptureEventKind,
    CaptureSource,
    DiarizationMode,
    LiveSettings,
    TranscriptEvent,
)
from src.services import llm_service

_NOT_RUNNING = "No live session is running"


class LiveWorkerService:
    """One live session per worker, driven entirely by JSONL commands."""

    def __init__(
        self,
        emit: Callable[..., None],
        *,
        session_factory: Callable[..., LiveSession] = LiveSession,
        scheduler_factory: Callable[..., Any] | None = None,
        model_loader_factory: Callable[[dict[str, Any]], Any] | None = None,
        local_adapter_factory: Callable[[CaptureSource, str | None], Any] | None = None,
    ) -> None:
        self._emit = emit
        self._session_factory = session_factory
        self._scheduler_factory = scheduler_factory
        self._model_loader_factory = model_loader_factory or self._default_model_loader
        self._local_adapter_factory = local_adapter_factory or (
            lambda source, device_id: create_capture_adapter(sys.platform, source, device_id=device_id)
        )
        self._session: LiveSession | None = None
        self._adapters: dict[CaptureSource, PushCaptureAdapter] = {}
        self._capture_mode: str = "push"
        self._sample_rate = 16_000
        self._asr_sample_rate = 16_000
        self._emitted_finals: set[tuple[str, int]] = set()
        self._run_provider = llm_service.run_provider
        self._thread_factory: Callable[..., Any] = threading.Thread
        self._ask_cancel = threading.Event()
        self._ask_thread: Any = None

    @property
    def session(self) -> LiveSession | None:
        return self._session

    def is_running(self) -> bool:
        return self._session is not None

    # -- session commands ---------------------------------------------------

    def start(self, command: dict[str, Any]) -> None:
        if self._session is not None:
            self._error("live_start", "Processing is already running")
            return
        requested_root = str(command.get("session_root") or "").strip()
        root = Path(requested_root) if requested_root else default_session_root()
        if not requested_root:
            try:
                root.mkdir(parents=True, exist_ok=True)
            except OSError as exc:
                self._error("live_start", f"Could not create {root}: {exc}")
                return
        if not root.is_dir():
            self._error("live_start", "session_root must be an existing directory")
            return
        raw_sources = command.get("sources") or []
        if not isinstance(raw_sources, list) or not raw_sources:
            self._error("live_start", "sources must contain mic and/or system")
            return
        sources: list[CaptureSource] = []
        for value in raw_sources:
            try:
                sources.append(CaptureSource(str(value)))
            except ValueError:
                self._error("live_start", f"Unknown live source: {value!r}")
                return
        try:
            mode = DiarizationMode(str(command.get("diarization_mode") or "off"))
        except ValueError:
            self._error("live_start", f"Unknown diarization mode: {command.get('diarization_mode')!r}")
            return
        self._sample_rate = int(command.get("sample_rate") or 16_000)
        diarization_backend = str(command.get("diarization_backend") or DIARIZATION_BACKEND)
        record_mic = bool(command.get("record_mic", True))
        record_system = bool(command.get("record_system", True))
        settings = LiveSettings.for_sources(
            sources,
            record_mic=record_mic,
            record_system=record_system,
            diarization_mode=mode,
            diarization_backend=diarization_backend,
            asr_sample_rate=16_000,
        )
        exports_raw = command.get("exports") or {"txt": True}
        if not isinstance(exports_raw, dict):
            self._error("live_start", "exports must be an object")
            return
        try:
            exports = ExportSelection(**{k: v for k, v in exports_raw.items() if k in ExportSelection.__dataclass_fields__})
        except TypeError as exc:
            self._error("live_start", f"Invalid exports: {exc}")
            return
        capture_mode = str(command.get("capture") or "push").strip().lower()
        if capture_mode not in {"push", "local"}:
            self._error("live_start", f"Unknown live capture mode: {capture_mode!r}")
            return
        push_adapters: dict[CaptureSource, PushCaptureAdapter] = {}
        if capture_mode == "local":
            adapters: dict[CaptureSource, Any] = {}
            for source in sources:
                device_id = (
                    command.get("mic_device_id")
                    if source is CaptureSource.MIC
                    else command.get("system_device_id")
                )
                try:
                    adapters[source] = self._local_adapter_factory(source, device_id)
                except CaptureUnavailable as exc:
                    self._error("live_start", f"Local capture unavailable: {exc}")
                    return
                except Exception as exc:
                    self._error("live_start", f"Could not open local audio device: {exc}")
                    return
        else:
            push_adapters = {source: PushCaptureAdapter(source, self._sample_rate) for source in sources}
            adapters = dict(push_adapters)
        scheduler_factory = self._scheduler_factory
        if scheduler_factory is None:
            scheduler_factory = self._prepare_scheduler_factory(command)
            if scheduler_factory is None:
                return
        try:
            session = self._session_factory(
                root, settings, adapters,
                scheduler_factory=scheduler_factory,
                export_selection=exports,
                # The session asks for the backend it needs: the user's choice
                # (via settings) after stop, nothing it cannot use live.
                diarization_factory=BuiltinDiarizers(),
                log=lambda message: self._emit("log", message=message),
            )
            session.subscribe(lambda value, session=session: self._on_update(value, session))
            session.start()
        except Exception as exc:
            self._error("live_start", f"Could not start live session: {exc}")
            return
        self._adapters = push_adapters
        self._capture_mode = capture_mode
        self._session = session
        self._emitted_finals = set()

    def audio(self, command: dict[str, Any]) -> None:
        adapter = self._adapter_for(command, "live_audio")
        if adapter is None:
            return
        try:
            raw = base64.b64decode(str(command.get("pcm") or ""), validate=True)
            if len(raw) % 2:
                raise ValueError("odd byte count")
            samples = np.frombuffer(raw, dtype="<i2").astype(np.float32) / 32768.0
        except (binascii.Error, ValueError):
            self._error("live_audio", "live_audio pcm is not valid base64 int16")
            return
        try:
            seq = int(command.get("seq", 0))
            offset = int(command.get("sample_offset", 0))
            timestamp_ns = int(command.get("timestamp_ns", 0))
        except (TypeError, ValueError):
            self._error("live_audio", "live_audio seq/sample_offset/timestamp_ns must be integers")
            return
        adapter.push(seq, offset, timestamp_ns, samples[:, None])

    def capture_event(self, command: dict[str, Any]) -> None:
        adapter = self._adapter_for(command, "live_capture_event")
        if adapter is None:
            return
        try:
            kind = CaptureEventKind(str(command.get("kind") or ""))
        except ValueError:
            self._error("live_capture_event", f"Unknown capture event kind: {command.get('kind')!r}")
            return
        adapter.event(kind, str(command.get("detail") or ""))

    def pause(self) -> None:
        if self._session is None:
            self._error("live_pause", _NOT_RUNNING)
            return
        # A second click arrives before the client has seen the first state
        # change; that is a rejected command, not a reason to end the session.
        try:
            self._session.pause()
        except RuntimeError as exc:
            self._error("live_pause", str(exc))

    def resume(self) -> None:
        if self._session is None:
            self._error("live_resume", _NOT_RUNNING)
            return
        try:
            self._session.resume()
        except RuntimeError as exc:
            self._error("live_resume", str(exc))

    def stop(self) -> None:
        session = self._session
        if session is None:
            self._error("live_stop", _NOT_RUNNING)
            return
        try:
            result = session.stop()
        except Exception as exc:
            self._emit("live_stopped", session_dir=str(session.session_dir), saved_files=[], recordings={}, message=str(exc))
        else:
            utterances = [
                {
                    "transcription": ev.text,
                    "boundaries": (
                        ev.sample_start / self._asr_sample_rate,
                        ev.sample_end / self._asr_sample_rate,
                    ),
                    **({"speaker": ev.speaker} if ev.speaker else {}),
                    **({"language": ev.language} if ev.language else {}),
                    **({"words": list(ev.words)} if ev.words else {}),
                }
                for ev in result.final_events
            ]
            timeline = PlaybackTimeline.from_utterances(utterances)
            audio_recorded = bool(result.recording_files)
            timeline_segments = timeline.to_segments_list()
            for idx, ev in enumerate(result.final_events):
                if idx < len(timeline_segments):
                    timeline_segments[idx]["source"] = ev.source.value
                    timeline_segments[idx]["eventId"] = ev.event_id
            payload: dict[str, Any] = {
                "session_dir": str(result.session_dir),
                "saved_files": [str(path) for path in result.exports],
                "recordings": {source.value: str(path) for source, path in result.recordings.items()},
                # Additive: `recordings` keeps one path per source for old
                # clients; this lists every segment of every track, mix too.
                "recording_files": {
                    track: [str(path) for path in paths] for track, paths in result.recording_files.items()
                },
                "recording_manifest": result.recording_manifest,
                "timeline": timeline_segments,
                "has_word_timestamps": timeline.has_word_timestamps,
                "audio_recorded": audio_recorded,
                "can_align_words": bool(audio_recorded and utterances and not timeline.has_word_timestamps),
            }
            # stop() finishes even when a stage fails; `message` is what clients
            # already show as the stop error next to whatever was saved.
            if result.errors:
                payload["message"] = "; ".join(result.errors)
            self._emit("live_stopped", **payload)
        finally:
            self._session = None
            self._adapters = {}
            self._emitted_finals = set()

    # -- assistant questions ------------------------------------------------

    def ask(self, command: dict[str, Any]) -> None:
        session = self._session
        if session is None:
            self._error("live_ask", _NOT_RUNNING)
            return
        question = str(command.get("question") or "").strip()
        if not question:
            self._error("live_ask", "Question is required")
            return
        transcript = session.ask_context()
        if not transcript:
            self._error("live_ask", "No final transcript events are available yet")
            return
        settings = command.get("settings")
        if not isinstance(settings, dict):
            self._error("live_ask", "LLM settings are required")
            return
        if self._ask_thread is not None and self._ask_thread.is_alive():
            self._error("live_ask", "An assistant question is already running")
            return
        turn = session.begin_conversation(question)
        self._ask_cancel = threading.Event()
        self._ask_thread = self._thread_factory(
            target=self._answer, args=(session, turn.id, transcript, question, settings, self._ask_cancel), daemon=True,
        )
        self._ask_thread.start()

    def ask_cancel(self) -> None:
        if self._ask_thread is None or not self._ask_thread.is_alive():
            self._error("live_ask_cancel", "No assistant question is running")
            return
        self._ask_cancel.set()

    def _answer(self, session, turn_id, transcript, question, settings, cancel) -> None:
        def stream(chunk: str) -> None:
            session.append_conversation_answer(turn_id, chunk)
            self._emit("live_answer_chunk", turn_id=turn_id, text=chunk)

        try:
            answer = self._run_provider(
                settings, transcript, question, provider=str(settings.get("provider") or "API"),
                strict_empty_cli=True, on_stream_chunk=stream, cancel_check=cancel.is_set,
            )
        except Exception as exc:
            if cancel.is_set():
                session.cancel_conversation(turn_id)
                self._emit("live_answer", turn_id=turn_id, status="cancelled", text="")
            else:
                session.finish_conversation(turn_id, "", status="error")
                self._emit("live_answer", turn_id=turn_id, status="error", text=str(exc))
            return
        if cancel.is_set():
            session.cancel_conversation(turn_id)
            self._emit("live_answer", turn_id=turn_id, status="cancelled", text="")
            return
        session.finish_conversation(turn_id, answer)
        self._emit("live_answer", turn_id=turn_id, status="complete", text=answer)

    # -- helpers ------------------------------------------------------------

    def _error(self, command: str, message: str) -> None:
        """Report a rejected command; `command` names it so clients can tell which."""
        self._emit("error", message=message, command=command)

    def _adapter_for(self, command: dict[str, Any], command_type: str) -> PushCaptureAdapter | None:
        if self._session is None:
            self._error(command_type, _NOT_RUNNING)
            return None
        value = str(command.get("source") or "")
        try:
            source = CaptureSource(value)
        except ValueError:
            self._error(command_type, f"Unknown live source: {value!r}")
            return None
        adapter = self._adapters.get(source)
        if adapter is None:
            self._error(command_type, f"Unknown live source: {value!r}")
        return adapter

    def _on_update(self, value: TranscriptEvent | CaptureEvent | LiveStatus, session: LiveSession) -> None:
        if isinstance(value, LiveStatus):
            self._emit(
                "live_status",
                session_dir=str(session.session_dir),
                state=value.state.value,
                active_sources=sorted(s.value for s in value.active_sources),
                failed_sources=sorted(s.value for s in value.failed_sources),
            )
        elif isinstance(value, CaptureEvent):
            self._emit("live_capture_event", source=value.source.value, kind=value.kind.value, detail=value.detail)
        elif isinstance(value, TranscriptEvent):
            if value.status == "final":
                key = (value.event_id, value.revision)
                if key in self._emitted_finals:
                    return
                self._emitted_finals.add(key)
            self._emit(
                "live_final" if value.status == "final" else "live_partial",
                event_id=value.event_id,
                revision=value.revision,
                source=value.source.value,
                sample_start=value.sample_start,
                sample_end=value.sample_end,
                text=value.text,
                speaker=value.speaker,
                paragraph_break_after=value.paragraph_break_after,
                **({"language": value.language} if value.language else {}),
                **({"words": list(value.words)} if value.status == "final" and value.words else {}),
            )

    def _prepare_scheduler_factory(self, command: dict[str, Any]):
        """Load and warm the model before the session exists.

        The worker is spawned when recording starts. Recording used to begin
        at once while the model loaded inside the first decode, so whatever
        the user said first waited for it — about 10 s with CoreML. Now the
        client is told `live_loading`, and `live_status: recording` follows
        only once speech can be recognised; clients start capture on it.
        """
        self._emit("live_loading", message="Loading the recognition model")
        loader = self._model_loader_factory(command)
        backend = LazyModelBackend(loader, "Could not load the recognition model")
        try:
            backend.prepare()
        except Exception as exc:
            self._error("live_start", str(exc))
            return None

        return asr_scheduler_factory(backend)

    @staticmethod
    def _default_model_loader(command: dict[str, Any]):
        from src.core.model_loader import ModelLoader

        return ModelLoader(
            requested_backend=str(command.get("backend") or "auto"),
            model_revision=str(command.get("model") or "v3_e2e_rnnt"),
            onnx_provider=str(command.get("onnx_provider") or "auto"),
            asr_language=command.get("asr_language"),
        )
