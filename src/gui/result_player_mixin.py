"""Управление QMediaPlayer, резервным WAV и многочастным воспроизведением Live.

Вынесено из ``ResultViewMixin`` ради соблюдения лимита размера GUI-модулей.
Mixin: методы работают со ``self`` главного окна.
"""
from __future__ import annotations

import os
import threading
from itertools import pairwise

from PyQt6.QtCore import QUrl

from .result_playback import (
    PLAYER_STATUS_TEXTS,
    ResultMediaBridge,
    cleanup_temp_dir,
    is_invalid_media_status,
    is_player_error,
    is_playing_state,
    live_session_position_ms,
    resolve_live_playback_target,
)
from .transcript_view import format_timestamp_ms


class ResultPlayerMixin:
    def _init_result_player_state(self) -> None:
        self._result_media_generation = 0
        self._result_fallback_cancel: threading.Event | None = None
        self._result_fallback_temp_dir: str | None = None
        self._result_fallback_attempted = False
        self._result_player_status_key: str | None = None
        self._result_active_audio_path: str | None = None
        self._result_live_manifest: dict | None = None
        self._result_active_track: str | None = None
        self._result_active_part_path: str | None = None
        self._result_playback_enabled = False
        self._result_media_suspended = False
        self._result_media_bridge = ResultMediaBridge(self)
        self._result_media_bridge.fallback_ready.connect(self._on_result_wav_fallback_ready)
        self._result_media_bridge.clip_exported.connect(self._on_result_clip_exported)

    def _set_result_player_status(self, key: str | None, detail: str = "") -> None:
        self._result_player_status_key = key
        if not hasattr(self, "result_player_status"):
            return
        text = self._t(*PLAYER_STATUS_TEXTS[key]) if key else ""
        self.result_player_status.setText(text)
        self.result_player_status.setToolTip(f"{text}\n{detail}" if detail else text)
        self.result_player_status.setVisible(bool(text))

    def _set_result_player_controls_enabled(self, enabled: bool) -> None:
        self._result_playback_enabled = bool(enabled)
        for control in (
            self.btn_result_back,
            self.btn_result_play,
            self.btn_result_forward,
            self.result_speed,
            self.result_volume,
            self.result_timeline,
        ):
            control.setEnabled(self._result_playback_enabled)
        if hasattr(self, "result_transcript_view"):
            self.result_transcript_view.set_playback_available(self._result_playback_enabled)
        self._sync_result_edit_playback_controls()
        self._sync_result_selection()

    def _stop_result_player_only(self) -> None:
        self._cancel_selection_stop()
        player = getattr(self, "_result_player", None)
        if player is not None:
            player.stop()
        if hasattr(self, "btn_result_play"):
            self.btn_result_play.setText("▶")
        self._sync_result_edit_playback_controls(False)

    def _stop_result_editor_playback(self) -> None:
        """Покидая правку, останавливаем воспроизведение, начатое с курсора."""
        player = getattr(self, "_result_player", None)
        if player is not None and is_playing_state(player.playbackState()):
            self._stop_result_player_only()

    def _on_result_page_changed(self) -> None:
        result = self.processing_stack.currentWidget() is self._processing_result_page
        if result and self.tabs.currentWidget() is self._tab_pages["processing"]:
            if self._result_media_suspended:
                self._result_media_suspended = False
                self._load_result_media(self._active_processing_result)
        elif self._result_active_audio_path:
            self._detach_result_player()
            self._result_media_suspended = result

    def _detach_result_player(self) -> None:
        self._result_media_suspended = False
        self._cancel_selection_stop()
        self._clear_result_video()
        self._set_result_player_controls_enabled(False)
        self._result_media_generation = getattr(self, "_result_media_generation", 0) + 1
        cancel = getattr(self, "_result_fallback_cancel", None)
        if cancel is not None:
            cancel.set()
            self._result_fallback_cancel = None
        self._result_fallback_attempted = False
        self._result_active_audio_path = None
        self._result_live_manifest = None
        self._result_active_track = None
        self._result_active_part_path = None
        player = getattr(self, "_result_player", None)
        if player is not None:
            player.stop()
            player.setSource(QUrl())
        cleanup_temp_dir(self._result_fallback_temp_dir)
        self._result_fallback_temp_dir = None
        if hasattr(self, "btn_result_play"):
            self.btn_result_play.setText("▶")
        if hasattr(self, "result_transcript_view"):
            self.result_transcript_view.set_playback_position(None)
        self._sync_result_edit_playback_controls(False)

    def _cleanup_result_playback(self) -> None:
        if self._result_clip_cancel is not None:
            self._result_clip_cancel.set()
        self._detach_result_player()

    def _ensure_result_player(self) -> bool:
        if hasattr(self, "_result_player"):
            return self._result_player is not None
        try:
            from PyQt6.QtMultimedia import QAudioOutput, QMediaPlayer
        except ImportError:
            self._result_player = None
            self._set_result_player_status("unavailable_build")
            return False
        self._result_audio_output = QAudioOutput(self)
        self._result_player = QMediaPlayer(self)
        self._result_player.setAudioOutput(self._result_audio_output)
        self._attach_result_video_sink()
        self._result_player.positionChanged.connect(self._sync_result_player_position)
        self._result_player.durationChanged.connect(self._sync_result_player_duration)
        self._result_player.playbackStateChanged.connect(self._sync_result_playback_state)
        if hasattr(self._result_player, "errorOccurred"):
            self._result_player.errorOccurred.connect(self._on_result_player_error)
        if hasattr(self._result_player, "mediaStatusChanged"):
            self._result_player.mediaStatusChanged.connect(self._on_result_media_status_changed)
        return True

    def _load_result_media(self, record: dict) -> None:
        source_path = record["file_path"]
        has_player = self._ensure_result_player()
        audio_recorded = bool(record.get("audio_recorded", True))
        manifest = record.get("recording_manifest") or None
        load_path: str | None = None
        if not audio_recorded:
            self._set_result_player_controls_enabled(False)
            self._set_result_player_status("no_audio_recorded")
            return
        if not has_player:
            self._set_result_player_controls_enabled(False)
            self._set_result_player_status("unavailable_build")
            return
        if isinstance(manifest, dict) and manifest:
            self._result_live_manifest = manifest
            hit = resolve_live_playback_target(manifest, 0)
            if hit is not None and os.path.isfile(hit[0]):
                load_path, _, self._result_active_track = hit
                self._result_active_part_path = load_path
        if load_path is None and os.path.isfile(source_path):
            load_path = source_path
        if load_path is not None:
            self._result_active_audio_path = load_path
            self._set_result_player_controls_enabled(True)
            self._result_player.setSource(QUrl.fromLocalFile(os.path.abspath(load_path)))
            self._result_player.setPlaybackRate(float(self.result_speed.currentData() or 1.0))
            if getattr(self, "_result_audio_output", None) is not None:
                self._result_audio_output.setVolume(self.result_volume.value() / 100)
            self._set_result_player_status("align_hint" if record.get("can_align_words") else None)
        else:
            self._set_result_player_controls_enabled(False)
            self._set_result_player_status("missing_source")

    def _on_result_player_error(self, error, error_string: str = "") -> None:
        if not is_player_error(error):
            return
        self._maybe_start_result_wav_fallback(error_string)

    def _on_result_media_status_changed(self, status) -> None:
        if is_invalid_media_status(status):
            self._maybe_start_result_wav_fallback("")
        elif getattr(status, "name", "") == "LoadedMedia":
            self._load_result_video_tracks()
        elif getattr(status, "name", "") == "EndOfMedia" and self._result_live_manifest:
            track = self._result_live_manifest.get(self._result_active_track) or {}
            parts = track.get("segments") or []
            for current, following in pairwise(parts):
                if current.get("path") != self._result_active_part_path:
                    continue
                path = following["path"]
                if not os.path.isfile(path):
                    self._set_result_player_status("missing_interval")
                    return
                self._result_active_part_path = self._result_active_audio_path = path
                self._result_player.setSource(QUrl.fromLocalFile(path))
                self._result_player.play()
                return

    def _maybe_start_result_wav_fallback(self, detail: str) -> None:
        source_path = getattr(self, "_result_active_audio_path", None)
        if not source_path or self._result_fallback_cancel is not None:
            return
        self._cancel_selection_stop()
        self._result_fallback_from_video = self._result_video_track is not None
        self._clear_result_video()
        if self._result_fallback_attempted or not os.path.isfile(source_path):
            self._set_result_player_controls_enabled(False)
            self._set_result_player_status("decode_failed", detail)
            return
        self._result_fallback_attempted = True
        self._set_result_player_controls_enabled(False)
        self._set_result_player_status("preparing_audio")
        cancel = threading.Event()
        self._result_fallback_cancel = cancel
        record = getattr(self, "_active_processing_result", None) or {}
        self._result_media_bridge.start_wav_fallback(
            source_path,
            generation=self._result_media_generation,
            duration=float(record.get("media_duration") or 0),
            cancel_event=cancel,
        )

    def _on_result_wav_fallback_ready(self, generation: int, wav_path, temp_dir, error_text) -> None:
        if generation != self._result_media_generation:
            cleanup_temp_dir(temp_dir)
            return
        self._result_fallback_cancel = None
        self._result_fallback_temp_dir = temp_dir
        if not wav_path or not os.path.isfile(wav_path) or not self._ensure_result_player():
            self._set_result_player_controls_enabled(False)
            self._set_result_player_status("decode_failed", str(error_text or ""))
            return
        self._set_result_player_controls_enabled(True)
        self._set_result_player_status("video_unavailable" if self._result_fallback_from_video else None)
        self._result_player.setSource(QUrl.fromLocalFile(wav_path))
        self._result_player.setPlaybackRate(float(self.result_speed.currentData() or 1.0))

    def _on_transcript_word_activated(self, start_ms: int, segment_id: int, _word_index) -> None:
        if not self._result_playback_enabled or not self._ensure_result_player():
            return
        self._cancel_selection_stop()
        target_ms = max(0, int(start_ms))
        manifest = getattr(self, "_result_live_manifest", None)
        if isinstance(manifest, dict) and manifest:
            record = getattr(self, "_active_processing_result", None) or {}
            preferred = (record.get("segment_sources") or {}).get(segment_id)
            hit = resolve_live_playback_target(manifest, target_ms, preferred_source=preferred)
            if hit is None or not os.path.isfile(hit[0]):
                self._result_player.pause()
                self._set_result_player_status("missing_interval")
                return
            if self._result_player_status_key == "missing_interval":
                self._set_result_player_status(None)
            part_path, local_ms, track_name = hit
            if part_path != self._result_active_part_path:
                self._result_active_part_path = part_path
                self._result_active_track = track_name
                self._result_active_audio_path = part_path
                self._result_player.stop()
                self._result_player.setSource(QUrl.fromLocalFile(part_path))
            self._result_player.setPosition(local_ms)
        else:
            self._result_player.setPosition(target_ms)
        self._display_result_position(target_ms)
        self._result_player.play()

    def _sync_result_player_position(self, position: int) -> None:
        manifest = getattr(self, "_result_live_manifest", None)
        session_pos = (
            live_session_position_ms(manifest, self._result_active_track, self._result_active_part_path, position)
            if isinstance(manifest, dict) and manifest
            else int(position)
        )
        if self._result_selection_end is not None and session_pos >= self._result_selection_end:
            self._finish_result_selection()
            return
        if not self.result_timeline.isSliderDown() and not self.result_video_window.timeline.isSliderDown():
            self._display_result_position(session_pos)

    def _display_result_position(self, session_pos: int) -> None:
        self.result_timeline.setValue(session_pos)
        current_time = format_timestamp_ms(session_pos)
        self.result_position_label.setText(f"{current_time} / {format_timestamp_ms(self.result_timeline.maximum())}")
        self.result_video_window.position.setText(current_time)
        if self._result_playback_enabled and self.result_tabs.widget(0) is self.result_transcript_view:
            self.result_transcript_view.set_playback_position(session_pos)

    def _sync_result_player_duration(self, duration: int) -> None:
        if duration > 0 and not getattr(self, "_result_live_manifest", None):
            self.result_timeline.setMaximum(duration)
            self._display_result_position(self.result_timeline.value())
            self._sync_result_selection()

    def _sync_result_playback_state(self, state) -> None:
        playing = is_playing_state(state)
        label = self._t("Пауза", "Pause") if playing else self._t("Воспроизвести", "Play")
        for button in (self.btn_result_play, self.result_video_window.play):
            button.setText("❚❚" if playing else "▶")
            button.setAccessibleName(label)
            button.setToolTip(label)
        self._sync_result_edit_playback_controls(playing)
        if self._result_selection_end is not None:
            self._schedule_selection_stop()

    def _play_result_from_caret(self) -> bool:
        """Воспроизвести исходное аудио с позиции курсора в режиме правки."""
        view = getattr(self, "result_transcript_view", None)
        if view is None or not view.is_edit_mode:
            return False
        if not getattr(self, "_result_playback_enabled", False) or not self._ensure_result_player():
            self._sync_result_edit_playback_controls()
            return False
        target = view.target_at_caret()
        if target is None:
            return False
        self._on_transcript_word_activated(target.start_ms, target.segment_id, target.word_index)
        return True

    def _pause_result_playback(self) -> None:
        player = getattr(self, "_result_player", None)
        if player is not None and is_playing_state(player.playbackState()):
            player.pause()

    def _toggle_result_playback(self) -> None:
        if not self._result_playback_enabled or not self._ensure_result_player():
            return
        if is_playing_state(self._result_player.playbackState()):
            self._result_player.pause()
        else:
            self._result_player.play()

    def _seek_result_to(self, position: int, *, follow=True) -> None:
        self._cancel_selection_stop()
        target_ms = max(0, int(position))
        if self._result_playback_enabled and self._ensure_result_player():
            manifest = getattr(self, "_result_live_manifest", None)
            if isinstance(manifest, dict) and manifest:
                hit = resolve_live_playback_target(manifest, target_ms, preferred_source=self._result_active_track)
                if hit is not None and os.path.isfile(hit[0]):
                    part_path, local_ms, track_name = hit
                    if part_path != self._result_active_part_path:
                        self._result_active_part_path = part_path
                        self._result_active_track = track_name
                        self._result_active_audio_path = part_path
                        self._result_player.setSource(QUrl.fromLocalFile(part_path))
                    self._result_player.setPosition(local_ms)
            else:
                self._result_player.setPosition(target_ms)
                # После конца файла setPosition передвигает шкалу, но не декодирует кадр.
                if (self._result_video_track is not None and self.btn_result_video.isChecked()
                        and self._result_player.playbackState().name == "StoppedState"
                        and target_ms < self.result_timeline.maximum()):
                    self._result_player.pause()
        self._display_result_position(target_ms)
        view = self.result_transcript_view
        if follow and self._result_playback_enabled and not view.is_edit_mode and not view.is_following_playback:
            view.resume_follow()

    def _seek_result_by(self, delta: int) -> None:
        self._seek_result_to(max(0, min(self.result_timeline.maximum(), self.result_timeline.value() + delta)))

    def _set_result_playback_rate(self, _index: int) -> None:
        if self._ensure_result_player():
            self._result_player.setPlaybackRate(float(self.result_speed.currentData() or 1.0))
            if self._result_selection_end is not None:
                self._schedule_selection_stop()

    def _set_result_volume(self, value: int) -> None:
        if self._ensure_result_player() and getattr(self, "_result_audio_output", None) is not None:
            self._result_audio_output.setVolume(value / 100)
