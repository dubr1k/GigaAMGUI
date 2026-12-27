"""Воспроизведение и экспорт выделенного фрагмента по исходной шкале времени."""
from __future__ import annotations

import os
import threading
from pathlib import Path

from PyQt6.QtCore import Qt, QTimer
from PyQt6.QtWidgets import QFileDialog, QMessageBox

from .result_playback import is_playing_state, live_session_position_ms
from .transcript_view import format_timestamp_ms


class ResultClipMixin:
    def _init_result_clip_state(self):
        self._result_clip_cancel: threading.Event | None = None
        self._result_selection_end: int | None = None
        self._result_selection_timer = QTimer(self, singleShot=True)
        self._result_selection_timer.setTimerType(Qt.TimerType.PreciseTimer)
        self._result_selection_timer.timeout.connect(self._schedule_selection_stop)
        self._sync_result_selection()

    def _result_selected_range(self):
        view = self.result_transcript_view
        if self.result_tabs.currentWidget() is not view:
            return None
        selection = view.selected_interval()
        if selection is None:
            return None
        start, end, segment_id = selection
        if self.result_timeline.maximum() > 0:
            end = min(end, self.result_timeline.maximum())
        return (start, end, segment_id) if start < end else None

    def _sync_result_selection(self):
        if not hasattr(self, "_result_selection_timer"):
            return
        selected = self._result_selected_range()
        can_play = bool(selected and self._result_playback_enabled)
        self.btn_result_play_selection.setEnabled(can_play)
        self.btn_result_play_selection.setVisible(self.result_transcript_view.timeline is not None)
        if selected:
            start, end, _ = selected
            self.result_selection_label.setText(
                f"{format_timestamp_ms(start)}.{start % 1000:03d} – {format_timestamp_ms(end)}.{end % 1000:03d}"
            )
        else:
            self.result_selection_label.setText(self._t("Выделите текст", "Select text"))
        if self._result_clip_cancel is not None:
            self.btn_result_export_clip.setText(self._t("Отменить экспорт", "Cancel export"))
            self.btn_result_export_clip.setEnabled(not self._result_clip_cancel.is_set())
        else:
            self.btn_result_export_clip.setText(self._t("Сохранить MP4…", "Save MP4…"))
            self.btn_result_export_clip.setEnabled(
                can_play and self._result_video_track is not None and self.btn_result_audio_only.isEnabled()
            )

    def _play_result_selection(self):
        selected = self._result_selected_range()
        if selected is None or not self._result_playback_enabled:
            return
        start, end, segment_id = selected
        self._on_transcript_word_activated(start, segment_id, None)
        if self._result_player_status_key != "missing_interval":
            self._result_selection_end = end
            self._schedule_selection_stop()

    def _cancel_selection_stop(self):
        self._result_selection_end = None
        self._result_selection_timer.stop()

    def _schedule_selection_stop(self):
        """Не ждать следующего positionChanged, особенно на скорости 2×."""
        end = self._result_selection_end
        player = self._result_player
        self._result_selection_timer.stop()
        if end is None or not is_playing_state(player.playbackState()):
            return
        pos = live_session_position_ms(
            self._result_live_manifest, self._result_active_track, self._result_active_part_path, player.position(),
        )
        if pos >= end:
            self._finish_result_selection()
        else:
            self._result_selection_timer.start(max(1, round((end - pos) / player.playbackRate())))

    def _finish_result_selection(self):
        end = self._result_selection_end
        self._cancel_selection_stop()
        self._pause_result_playback()
        self._seek_result_to(end, follow=False)

    def _export_result_clip(self):
        if self._result_clip_cancel is not None:
            self._result_clip_cancel.set()
            self._sync_result_selection()
            return
        selected = self._result_selected_range()
        if selected is None or self._result_video_track is None:
            return
        start, end, _ = selected
        source = Path(self._result_active_audio_path)
        suggestion = source.with_name(f"{source.stem}_{start}-{end}.mp4")
        title = self._t("Сохранить видеофрагмент", "Save video clip")
        chosen, _ = QFileDialog.getSaveFileName(self, title, str(suggestion), "MP4 (*.mp4)")
        if not chosen:
            return
        dest = Path(chosen)
        if not dest.suffix:
            dest = dest.with_suffix(".mp4")
            # Диалог проверил имя без расширения, а не итоговый путь.
            if dest.exists() and QMessageBox.question(
                self, title, self._t(f"Заменить файл {dest.name}?", f"Replace {dest.name}?"),
                QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No, QMessageBox.StandardButton.No,
            ) != QMessageBox.StandardButton.Yes:
                return
        if dest.suffix.lower() != ".mp4":
            self._set_status(self._t("Выберите файл с расширением .mp4.", "Choose a file with the .mp4 extension."))
            return
        if os.path.realpath(dest) in self._protected_result_paths():
            self._set_status(self._t("Выберите другое имя, чтобы сохранить оригинал.",
                                     "Choose a different name to keep the original file."))
            return
        self._result_clip_cancel = threading.Event()
        self._sync_result_selection()
        self._set_status(self._t("Сохраняем видеофрагмент…", "Saving video clip…"))
        self._result_media_bridge.start_clip_export(source, dest, start, end, self._result_clip_cancel)

    def _on_result_clip_exported(self, saved, error):
        cancelled = self._result_clip_cancel.is_set()
        self._result_clip_cancel = None
        self._sync_result_selection()
        if saved:
            message = self._t(f"Видеофрагмент сохранён: {saved}", f"Video clip saved: {saved}")
        elif cancelled:
            message = self._t("Экспорт видео отменён.", "Video export cancelled.")
        else:
            self.log(self._t(f"Ошибка экспорта MP4: {error}", f"MP4 export failed: {error}"))
            message = self._t("Не удалось сохранить MP4. Подробности — в журнале.",
                              "Could not save MP4. See the log for details.")
        self._set_status(message)
