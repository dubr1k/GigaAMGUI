"""Страница результата обработки на вкладке «Обработка».

Плеер исходного файла, текст с переходом по таймкодам, SRT/диаризация/JSON
и действия с файлами результата; данные — только из реально сохранённых
файлов последнего запуска. Здесь же — диалог завершения, когда показывать
страницу результата нечего.

Mixin: методы работают со `self` главного окна.
"""
from __future__ import annotations

import json
import os
import re

from PyQt6.QtCore import Qt, QUrl
from PyQt6.QtGui import QDesktopServices
from PyQt6.QtWidgets import (
    QComboBox,
    QDialog,
    QFileDialog,
    QFrame,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QMenu,
    QPushButton,
    QScrollArea,
    QSizePolicy,
    QTabWidget,
    QTextEdit,
    QVBoxLayout,
    QWidget,
)

from ..core.playback_timeline import PlaybackTimeline
from ..utils.output_naming import FORMAT_SUFFIX
from .result_playback import (
    is_playing_state,
    json_safe_default,
    picker_labels,
    resolve_result_timeline,
)
from .transcript_find import TranscriptFind
from .transcript_view import TranscriptView


def _same_result_record(left, right) -> bool:
    """Записи результата из QComboBox могут быть копиями одного dict."""
    if left is right:
        return True
    if not isinstance(left, dict) or not isinstance(right, dict):
        return False
    try:
        return bool(left == right)
    except Exception:  # noqa: BLE001 — сравнение не должно ломать навигацию
        return False


class ResultViewMixin:
    def _create_processing_result_page(self) -> QWidget:
        self._result_draft_dirty = False
        self._result_view_record = None
        result_page = QWidget()
        result_page.setObjectName("processing_result_page")
        result_layout = QVBoxLayout(result_page)
        result_layout.setContentsMargins(self._px(12), self._px(8), self._px(12), self._px(10))
        result_layout.setSpacing(self._px(6))

        self.result_header_bar = QWidget()
        self.result_header_bar.setObjectName("result_header_bar")
        result_head = QHBoxLayout(self.result_header_bar)
        result_head.setContentsMargins(0, 0, 0, 0)
        result_head.setSpacing(self._px(6))

        self.result_title = QLabel()
        self.result_title.setObjectName("section_title")
        self.result_title.setTextFormat(Qt.TextFormat.PlainText)
        self.result_title.setSizePolicy(QSizePolicy.Policy.Ignored, QSizePolicy.Policy.Preferred)
        result_head.addWidget(self.result_title, 1)

        self.result_file_picker = QComboBox()
        self.result_file_picker.setObjectName("result_file_picker")
        self.result_file_picker.setMinimumContentsLength(10)
        self.result_file_picker.setSizeAdjustPolicy(QComboBox.SizeAdjustPolicy.AdjustToMinimumContentsLengthWithIcon)
        self.result_file_picker.setMinimumWidth(self._px(110))
        self.result_file_picker.setFixedHeight(self._px(28))
        self.result_file_picker.currentIndexChanged.connect(self._select_processing_result)
        self.result_file_picker.hide()
        result_head.addWidget(self.result_file_picker, 1)

        self.btn_result_actions = QPushButton()
        self.btn_result_actions.setObjectName("result_actions_button")
        self.btn_result_actions.setFixedHeight(self._px(28))
        self._bilingual(self.btn_result_actions.setText, "Действия", "Actions")
        self.result_actions_menu = QMenu(self.btn_result_actions)
        self.btn_result_actions.setMenu(self.result_actions_menu)
        result_head.addWidget(self.btn_result_actions)

        self.btn_result_details = QPushButton()
        self.btn_result_details.setObjectName("result_details_button")
        self.btn_result_details.setCheckable(True)
        self.btn_result_details.setFixedHeight(self._px(28))
        self._bilingual(self.btn_result_details.setText, "Сведения", "Details")
        self._bilingual(self.btn_result_details.setToolTip, "Показать сведения о файле", "Show file details")
        self.btn_result_details.toggled.connect(self._toggle_result_details)
        result_head.addWidget(self.btn_result_details)

        self.btn_result_scale = self._create_transcript_scale_button("result_scale_button")
        result_head.addWidget(self.btn_result_scale)

        self.btn_result_edit = QPushButton()
        self.btn_result_edit.setObjectName("result_edit_button")
        self.btn_result_edit.setCheckable(True)
        self.btn_result_edit.setFixedHeight(self._px(28))
        self._bilingual(self.btn_result_edit.setText, "Редактировать", "Edit")
        self._bilingual(
            self.btn_result_edit.setToolTip,
            "Режим правки: выделяйте и меняйте текст, слушайте с курсора (F5)",
            "Edit mode: select and change text, play from the caret (F5)",
        )
        self.btn_result_edit.toggled.connect(self._set_result_edit_mode)
        self.btn_result_edit.setEnabled(False)
        result_head.addWidget(self.btn_result_edit)

        self.btn_back_to_processing = QPushButton()
        self._bilingual(self.btn_back_to_processing.setText, "К обработке", "Back to processing")
        self.btn_back_to_processing.setObjectName("secondary_button")
        self.btn_back_to_processing.setFixedHeight(self._px(28))
        self.btn_back_to_processing.clicked.connect(self._leave_result_page)
        result_head.addWidget(self.btn_back_to_processing)
        result_layout.addWidget(self.result_header_bar)

        self.result_edit_bar = QFrame()
        self.result_edit_bar.setObjectName("result_edit_bar")
        edit_layout = QHBoxLayout(self.result_edit_bar)
        edit_layout.setContentsMargins(self._px(4), 0, self._px(4), 0)
        edit_layout.setSpacing(self._px(6))
        self.result_edit_hint = QLabel()
        self.result_edit_hint.setObjectName("muted_label")
        self.result_edit_hint.setWordWrap(True)
        self._bilingual(
            self.result_edit_hint.setText,
            "При правке клик не запускает звук",
            "Clicking while editing does not start playback",
        )
        edit_layout.addWidget(self.result_edit_hint, 1)
        self.btn_result_play_from_caret = QPushButton()
        self.btn_result_play_from_caret.setObjectName("primary_button")
        self.btn_result_play_from_caret.setFixedHeight(self._px(26))
        self._bilingual(self.btn_result_play_from_caret.setText, "▶ С курсора", "▶ From caret")
        self._bilingual(
            self.btn_result_play_from_caret.setToolTip,
            "Воспроизвести исходное аудио с позиции курсора (F5)",
            "Play the original audio from the caret position (F5)",
        )
        self.btn_result_play_from_caret.setEnabled(False)
        self.btn_result_play_from_caret.clicked.connect(self._play_result_from_caret)
        edit_layout.addWidget(self.btn_result_play_from_caret)
        self.btn_result_pause = QPushButton()
        self.btn_result_pause.setObjectName("secondary_button")
        self.btn_result_pause.setFixedHeight(self._px(26))
        self._bilingual(self.btn_result_pause.setText, "❚❚ Пауза", "❚❚ Pause")
        self._bilingual(
            self.btn_result_pause.setToolTip,
            "Поставить воспроизведение на паузу, не покидая правку (F6)",
            "Pause playback without leaving the editor (F6)",
        )
        self.btn_result_pause.setEnabled(False)
        self.btn_result_pause.clicked.connect(self._pause_result_playback)
        edit_layout.addWidget(self.btn_result_pause)
        self.btn_result_save_txt = QPushButton()
        self.btn_result_save_txt.setObjectName("secondary_button")
        self.btn_result_save_txt.setFixedHeight(self._px(26))
        self._bilingual(self.btn_result_save_txt.setText, "Сохранить в TXT…", "Save as TXT…")
        self._bilingual(
            self.btn_result_save_txt.setToolTip,
            "Сохранить отредактированный текст в новый TXT-файл (оригиналы не изменяются)",
            "Save the edited text to a new TXT file (originals are not overwritten)",
        )
        self.btn_result_save_txt.clicked.connect(self._save_result_transcript_as_txt)
        edit_layout.addWidget(self.btn_result_save_txt)
        self.btn_result_edit_done = QPushButton()
        self.btn_result_edit_done.setObjectName("secondary_button")
        self.btn_result_edit_done.setFixedHeight(self._px(26))
        self._bilingual(self.btn_result_edit_done.setText, "Готово", "Done")
        self._bilingual(
            self.btn_result_edit_done.setToolTip,
            "Выйти из режима правки; черновик останется в тексте",
            "Leave edit mode; the draft stays in the transcript",
        )
        self.btn_result_edit_done.clicked.connect(lambda: self.btn_result_edit.setChecked(False))
        edit_layout.addWidget(self.btn_result_edit_done)
        self.result_edit_bar.hide()
        result_layout.addWidget(self.result_edit_bar)

        self.result_details_panel = QFrame()
        self.result_details_panel.setObjectName("result_details_panel")
        details_layout = QHBoxLayout(self.result_details_panel)
        details_layout.setContentsMargins(self._px(10), self._px(3), self._px(10), self._px(3))
        details_layout.setSpacing(self._px(12))
        self.result_meta = QLabel("")
        self.result_meta.setObjectName("muted_label")
        details_layout.addWidget(self.result_meta)
        self.result_source_path = QLineEdit()
        self.result_source_path.setObjectName("result_source_path")
        self.result_source_path.setReadOnly(True)
        self._bilingual(self.result_source_path.setAccessibleName, "Путь к исходному файлу", "Source file path")
        details_layout.addWidget(self.result_source_path, 1)
        self.result_details_panel.hide()
        result_layout.addWidget(self.result_details_panel)

        self.result_tabs = QTabWidget()
        self.result_tabs.setObjectName("result_tabs")
        self.result_tabs.setUsesScrollButtons(True)
        self.result_tabs.currentChanged.connect(self._on_result_tab_changed)
        self.result_transcript_view = TranscriptView(self, lang=self._lang, px=self._px, pt=self._pt)
        self.result_transcript_view.wordActivated.connect(self._on_transcript_word_activated)
        self.result_transcript_view.playFromCaretRequested.connect(self._play_result_from_caret)
        self.result_transcript_view.pauseRequested.connect(self._pause_result_playback)
        self.result_transcript_view.draftEdited.connect(self._on_result_transcript_edited)
        self.result_transcript_view.hide()
        self.result_transcript = QWidget()
        self.result_transcript_layout = QVBoxLayout(self.result_transcript)
        self.result_transcript_layout.setContentsMargins(self._px(8), self._px(6), self._px(8), self._px(6))
        self.result_transcript_layout.setSpacing(self._px(6))
        self.result_transcript_layout.addStretch()
        self._result_transcript_scroll = QScrollArea()
        self._result_transcript_scroll.setWidgetResizable(True)
        self._result_transcript_scroll.setFrameShape(QFrame.Shape.NoFrame)
        self._result_transcript_scroll.setWidget(self.result_transcript)
        self.result_tabs.addTab(self._result_transcript_scroll, "")
        self._bilingual(lambda text: self.result_tabs.setTabText(0, text), "Текст", "Text")
        self.result_srt = QTextEdit()
        self.result_srt.setObjectName("result_document")
        self.result_srt.setReadOnly(True)
        self.result_tabs.addTab(self.result_srt, "SRT")
        self.result_diarization = QTextEdit()
        self.result_diarization.setObjectName("result_document")
        self.result_diarization.setReadOnly(True)
        self.result_tabs.addTab(self.result_diarization, "")
        self._bilingual(lambda text: self.result_tabs.setTabText(2, text), "Диар.", "Diar.")
        self.result_summary = QTextEdit()
        self.result_summary.setObjectName("result_document")
        self.result_summary.setReadOnly(True)
        self.result_tabs.addTab(self.result_summary, "")
        self._bilingual(lambda text: self.result_tabs.setTabText(3, text), "Итог", "Summary")
        self.result_json = QTextEdit()
        self.result_json.setObjectName("result_document")
        self.result_json.setReadOnly(True)
        self.result_json.setFont(self._font(9, fixed=True))
        self.result_tabs.addTab(self.result_json, "JSON")
        self.result_find = TranscriptFind(
            self, result_page,
            [self.result_transcript_view, self.result_srt, self.result_diarization, self.result_summary, self.result_json],
            self.result_tabs,
        )
        self._init_result_player_state()
        self._build_result_media(result_layout)
        return result_page

    def _leave_result_page(self) -> None:
        if not self._confirm_leave_result_edit():
            return
        self.result_find.dismiss()
        self._discard_result_edit_state()
        self._detach_result_player()
        self.btn_show_result.setVisible(bool(self._last_processing_results))
        self.processing_stack.setCurrentWidget(self._processing_start_page)

    def _reopen_processing_result(self) -> None:
        self._select_processing_result(self.result_file_picker.currentIndex())
        self.result_tabs.setCurrentIndex(0)
        self.processing_stack.setCurrentWidget(self._processing_result_page)

    # ── Режим правки расшифровки, черновик и Save As TXT ──────────────

    def _set_result_edit_mode(self, enabled: bool) -> None:
        view = getattr(self, "result_transcript_view", None)
        if view is None:
            return
        enabled = bool(enabled)
        if enabled and view.timeline is None:
            enabled = False
        if hasattr(self, "btn_result_edit") and self.btn_result_edit.isChecked() != enabled:
            blocked = self.btn_result_edit.blockSignals(True)
            self.btn_result_edit.setChecked(enabled)
            self.btn_result_edit.blockSignals(blocked)
        if not enabled and view.is_edit_mode:
            self._stop_result_editor_playback()
        view.set_edit_mode(enabled)
        if hasattr(self, "result_edit_bar"):
            self.result_edit_bar.setVisible(enabled)
        if enabled and hasattr(self, "result_tabs"):
            if self.result_tabs.widget(0) is not view:
                self._set_result_text_tab_widget(view)
            if self.result_tabs.currentIndex() != 0:
                self.result_tabs.setCurrentIndex(0)
        self._sync_result_edit_playback_controls()
        if enabled:
            view.setFocus(Qt.FocusReason.OtherFocusReason)

    def _sync_result_edit_playback_controls(self, playing: bool | None = None) -> None:
        if not hasattr(self, "btn_result_play_from_caret"):
            return
        view = getattr(self, "result_transcript_view", None)
        editing = bool(view is not None and view.is_edit_mode)
        playback = bool(getattr(self, "_result_playback_enabled", False))
        if playing is None:
            player = getattr(self, "_result_player", None)
            playing = bool(player is not None and is_playing_state(player.playbackState()))
        self.btn_result_play_from_caret.setEnabled(playback and editing)
        self.btn_result_pause.setEnabled(playback and editing and playing)

    def _on_result_transcript_edited(self) -> None:
        view = getattr(self, "result_transcript_view", None)
        if view is not None and view.is_edit_mode:
            self._result_draft_dirty = True

    def _on_result_tab_changed(self, index: int) -> None:
        self._sync_result_selection()
        view = getattr(self, "result_transcript_view", None)
        if view is None or not view.is_edit_mode:
            return
        if self.result_tabs.widget(index) is not view:
            self._stop_result_editor_playback()

    def _has_unsaved_result_draft(self) -> bool:
        view = getattr(self, "result_transcript_view", None)
        if view is None or not getattr(self, "_result_draft_dirty", False):
            return False
        return bool(view.draft_texts())

    def _confirm_leave_result_edit(self) -> bool:
        if not self._has_unsaved_result_draft():
            return True
        return bool(self._confirm_discard_result_draft())

    def _confirm_discard_result_draft(self) -> bool:
        """Спросить, что делать с несохранёнными правками; True — можно уходить."""
        dlg = QDialog(self)
        dlg.setModal(True)
        dlg.setWindowTitle(self._t("Несохранённые изменения", "Unsaved changes"))
        outer = QVBoxLayout(dlg)
        outer.setContentsMargins(self._px(20), self._px(16), self._px(20), self._px(14))
        outer.setSpacing(self._px(12))
        label = QLabel(self._t(
            "В расшифровке есть несохранённые правки. Сохранить их перед переходом?",
            "The transcript has unsaved edits. Save them before leaving?",
        ))
        label.setWordWrap(True)
        outer.addWidget(label)
        row = QHBoxLayout()
        row.setSpacing(self._px(8))
        row.addStretch()
        action = {"value": "cancel"}
        save_btn = QPushButton(self._t("Сохранить в TXT…", "Save as TXT…"))
        save_btn.setObjectName("unsaved_save_button")
        save_btn.clicked.connect(lambda: (action.__setitem__("value", "save"), dlg.accept()))
        row.addWidget(save_btn)
        discard_btn = QPushButton(self._t("Не сохранять", "Discard"))
        discard_btn.setObjectName("unsaved_discard_button")
        discard_btn.clicked.connect(lambda: (action.__setitem__("value", "discard"), dlg.accept()))
        row.addWidget(discard_btn)
        cancel_btn = QPushButton(self._t("Отмена", "Cancel"))
        cancel_btn.setObjectName("unsaved_cancel_button")
        cancel_btn.setDefault(True)
        cancel_btn.clicked.connect(dlg.reject)
        row.addWidget(cancel_btn)
        outer.addLayout(row)
        dlg.exec()
        if action["value"] == "save":
            return bool(self._save_result_transcript_as_txt())
        return action["value"] == "discard"

    def _discard_result_edit_state(self) -> None:
        view = getattr(self, "result_transcript_view", None)
        if view is not None and view.is_edit_mode:
            self._set_result_edit_mode(False)
        if hasattr(self, "btn_result_edit"):
            blocked = self.btn_result_edit.blockSignals(True)
            self.btn_result_edit.setChecked(False)
            self.btn_result_edit.blockSignals(blocked)
        if hasattr(self, "result_edit_bar"):
            self.result_edit_bar.setVisible(False)
        self._result_draft_dirty = False
        self._result_view_record = None

    def _restore_result_file_picker(self, record: dict) -> None:
        if not hasattr(self, "result_file_picker"):
            return
        for index in range(self.result_file_picker.count()):
            if _same_result_record(self.result_file_picker.itemData(index), record):
                blocked = self.result_file_picker.blockSignals(True)
                self.result_file_picker.setCurrentIndex(index)
                self.result_file_picker.blockSignals(blocked)
                return

    def _protected_result_paths(self) -> set[str]:
        records = list(getattr(self, "_last_processing_results", []) or [])
        active = getattr(self, "_active_processing_result", None)
        if isinstance(active, dict) and active not in records:
            records.append(active)
        protected: set[str] = set()
        for record in records:
            if not isinstance(record, dict):
                continue
            candidates = [record.get("file_path"), *(record.get("saved_files") or []), *(record.get("tracks") or [])]
            for candidate in candidates:
                if candidate:
                    protected.add(os.path.realpath(str(candidate)))
        return protected

    def _save_result_transcript_as_txt(self) -> bool:
        view = getattr(self, "result_transcript_view", None)
        if view is None or view.timeline is None:
            return False
        record = getattr(self, "_active_processing_result", None)
        if not isinstance(record, dict):
            record = {}
        source = str(record.get("file_path") or "")
        stem = os.path.splitext(os.path.basename(source))[0] or "transcript"
        folder = os.path.dirname(source) or (
            os.path.dirname(str((record.get("saved_files") or [""])[0])) if record.get("saved_files") else ""
        )
        suggestion = os.path.join(folder, f"{stem}_edited.txt")
        chosen, _filter = QFileDialog.getSaveFileName(
            self,
            self._t("Сохранить расшифровку в TXT", "Save transcript as TXT"),
            suggestion,
            "TXT (*.txt)",
        )
        if not chosen:
            return False
        path = str(chosen)
        if not os.path.splitext(path)[1]:
            path += ".txt"
        if os.path.realpath(path) in self._protected_result_paths():
            self._set_status(self._t(
                "Нельзя перезаписать исходный файл результата — выберите другое имя",
                "The original result file cannot be overwritten — choose another name",
            ))
            return False
        text = view.export_text()
        try:
            with open(path, "x", encoding="utf-8") as target:
                target.write(text)
        except FileExistsError:
            self._set_status(self._t(
                "Файл уже существует. Выберите другое имя для копии.",
                "File already exists. Choose another name for the copy.",
            ))
            return False
        except OSError as error:
            self._set_status(self._t(
                f"Не удалось сохранить TXT: {error}",
                f"Could not save TXT: {error}",
            ))
            return False
        self._result_draft_dirty = False
        self._set_status(self._t(f"Сохранено: {path}", f"Saved: {path}"))
        return True

    def _toggle_result_details(self, expanded: bool) -> None:
        if hasattr(self, "result_details_panel"):
            self.result_details_panel.setVisible(bool(expanded))

    def _sync_result_title_visibility(self) -> None:
        if not hasattr(self, "result_file_picker") or not hasattr(self, "result_title"):
            return
        multiple = self.result_file_picker.count() > 1
        self.result_file_picker.setVisible(multiple)
        self.result_title.setVisible(not multiple)

    def _format_result_time(self, seconds: float) -> str:
        seconds = max(0, int(seconds or 0))
        return f"{seconds // 3600:02d}:{(seconds // 60) % 60:02d}:{seconds % 60:02d}"

    def _format_result_size(self, size: int) -> str:
        amount = float(size or 0)
        units = self._t("Б КБ МБ ГБ", "B KB MB GB").split()
        for unit in units:
            if amount < 1024 or unit == units[-1]:
                return f"{amount:.0f} {unit}" if unit == units[0] else f"{amount:.1f} {unit}"
            amount /= 1024
        return ""

    def _read_result_file(self, path: str | None, fallback: str) -> str:
        if not path or not os.path.isfile(path):
            return fallback
        try:
            with open(path, encoding="utf-8") as source:
                return source.read()
        except OSError as error:
            return self._t(f"Не удалось прочитать файл результата: {error}", f"Could not read result file: {error}")

    def _parse_result_segments(self, path: str | None, *, with_speakers: bool) -> list[dict]:
        if not path or not os.path.isfile(path):
            return []
        speaker_prefix = r"(?:(?P<speaker>[^:]+):\s*)?" if with_speakers else ""
        pattern = re.compile(r"^\[(?P<start>[^-]+)\s*-\s*(?P<end>[^]]+)\]\s*" + speaker_prefix + r"(?P<text>.*)$")
        segments = []
        for line in self._read_result_file(path, "").splitlines():
            match = pattern.match(line.strip())
            if not match:
                continue
            start = match.group("start").strip()
            try:
                seconds, end = (
                    sum(float(value) * 60 ** index for index, value in enumerate(reversed(stamp.replace(",", ".").split(":"))))
                    for stamp in (start, match.group("end"))
                )
            except ValueError:
                seconds = end = 0.0
            speaker = (match.group("speaker") or "").strip() if with_speakers else ""
            segments.append({"start": start, "seconds": seconds, "boundaries": (seconds, end),
                             "speaker": speaker, "text": match.group("text").strip()})
        return segments

    def _show_processing_result(self):
        records = getattr(self, "_last_processing_results", [])
        if not records or not hasattr(self, "result_file_picker"):
            return
        blocked = self.result_file_picker.blockSignals(True)
        self.result_file_picker.clear()
        for label, record in zip(picker_labels(records), records, strict=True):
            self.result_file_picker.addItem(label, record)
        self.result_file_picker.blockSignals(blocked)
        self.result_file_picker.setCurrentIndex(0)
        self._sync_result_title_visibility()
        self._populate_processing_result(records[0])
        self.processing_stack.setCurrentWidget(self._processing_result_page)
        self._show_tab("processing")

    def _select_processing_result(self, index: int):
        record = self.result_file_picker.itemData(index)
        if isinstance(record, dict):
            self._populate_processing_result(record)

    def _populate_processing_result(self, record: dict):
        current_record = getattr(self, "_active_processing_result", None)
        if isinstance(current_record, dict) and not _same_result_record(current_record, record):
            if self._has_unsaved_result_draft() and not self._confirm_discard_result_draft():
                self._restore_result_file_picker(current_record)
                return
            self._discard_result_edit_state()
        # Сначала останавливаем и отвязываем прежний источник, даже если новый недоступен.
        self._detach_result_player()
        source_path = record["file_path"]
        duration = float(record.get("media_duration") or 0)
        self._active_processing_result = record
        self.result_title.setText(os.path.basename(source_path))
        self.result_title.setToolTip(source_path)
        self.result_meta.setText(self._processing_result_media_info(record))
        sources = record.get("tracks") or [source_path]
        self.result_source_path.setText("; ".join(sources))
        self.result_source_path.setToolTip("\n".join(sources))
        self._sync_result_title_visibility()
        self.result_timeline.setRange(0, max(0, int(duration * 1000)))
        self.result_timeline.setValue(0)
        self._display_result_position(0)
        self._load_result_media(record)
        self._populate_result_documents(record)

    def _populate_result_documents(self, record: dict) -> None:
        """Текст, SRT, диаризация, JSON и действия; без плеера — можно повторять при смене языка."""
        view = self.result_transcript_view
        self.result_find.dismiss()
        same_record = (
            _same_result_record(getattr(self, "_result_view_record", None), record)
            and view.timeline is not None
        )
        saved_files = [path for path in record.get("saved_files", []) if os.path.isfile(path)]
        source_stem = re.escape(os.path.splitext(os.path.basename(record["file_path"]))[0])
        outputs = {}
        for fmt, (suffix, extension) in FORMAT_SUFFIX.items():
            pattern = re.compile(
                rf"{source_stem}(?:_\d+)?{re.escape(suffix)}\.{re.escape(extension)}",
                re.IGNORECASE,
            )
            path = next((path for path in saved_files if pattern.fullmatch(os.path.basename(path))), None)
            if path:
                outputs[fmt] = path
        if not outputs and saved_files:
            for path in saved_files:
                ext = os.path.splitext(path)[1].lower().lstrip(".")
                if ext in ("txt", "md", "srt", "vtt") and ext not in outputs:
                    outputs[ext] = path
        plain_text = outputs.get("txt")
        diarized_timed_text = outputs.get("txt_diarize_timecodes")
        timed_text = diarized_timed_text or outputs.get("txt_timecodes")
        diarized_text = outputs.get("txt_diarize") or outputs.get("txt_diarize_timecodes")
        srt = outputs.get("srt")
        timeline = view.timeline if same_record else resolve_result_timeline(record)
        segments = []
        if timeline is None:
            segments = self._parse_result_segments(timed_text, with_speakers=bool(diarized_timed_text))
            if self._result_playback_enabled and any(end > start for start, end in (s["boundaries"] for s in segments)):
                timeline = PlaybackTimeline.from_utterances(segments)
        text = self._read_result_file(
            plain_text,
            "\n".join(seg.text for seg in timeline.segments) if timeline is not None
            else self._t("Текстовый экспорт для этого запуска не создавался.", "A plain-text export was not created for this run."),
        )
        self._result_text = text
        if timeline is not None:
            view.set_language(self._lang)
            if not same_record:
                view.set_timeline(timeline)
                self._result_draft_dirty = False
            view.set_playback_available(self._result_playback_enabled)
            self._set_result_text_tab_widget(view)
            self._result_view_record = record
            if hasattr(self, "btn_result_edit"):
                self.btn_result_edit.setEnabled(True)
            if not same_record and hasattr(self, "_apply_transcript_scale"):
                self._apply_transcript_scale(preserve_scroll=False)
            self._sync_result_edit_playback_controls()
        else:
            if view.is_edit_mode:
                self._set_result_edit_mode(False)
            view.clear_timeline()
            self._result_draft_dirty = False
            self._result_view_record = None
            if hasattr(self, "btn_result_edit"):
                self.btn_result_edit.setEnabled(False)
            self._populate_result_transcript(segments, text)
            self._set_result_text_tab_widget(self._result_transcript_scroll)
        self.result_srt.setPlainText(self._read_result_file(srt, self._t("SRT не создавался для этого запуска.", "SRT was not created for this run.")))
        self.result_diarization.setPlainText(self._read_result_file(diarized_text, self._t("Диаризация не применялась или не создала отдельный экспорт.", "Diarization was not applied or did not create a separate export.")))
        self.result_summary.setPlainText(self._t("Краткое содержание не создавалось автоматически. Отправьте готовый текст на вкладку LLM, чтобы создать его.", "No summary was generated automatically. Send the completed text to the LLM tab to create one."))
        self.result_json.setPlainText(json.dumps(record, ensure_ascii=False, indent=2, default=json_safe_default))
        self._populate_result_actions(saved_files, {path: fmt for fmt, path in outputs.items()})
        self._sync_result_selection()

    def _retranslate_result_page(self, _is_ru: bool) -> None:
        """Страница результата: статичные подписи — через _bilingual, здесь — данные."""
        if not hasattr(self, "result_title"):
            return
        self._retranslate_result_video()
        self._sync_result_playback_state(self._result_player.playbackState() if getattr(self, "_result_player", None) else None)
        self._sync_result_selection()
        if hasattr(self, "result_transcript_view"):
            self.result_transcript_view.set_language(self._lang)
        record = getattr(self, "_active_processing_result", None)
        if record is None:
            self.result_title.setText(self._t("Результат обработки", "Processing result"))
            return
        self._populate_result_documents(record)
        self.result_meta.setText(self._processing_result_media_info(record))
        if getattr(self, "_result_player_status_key", None):
            self._set_result_player_status(self._result_player_status_key)
        elif getattr(self, "_result_player", True) is None:
            self._set_result_player_status("unavailable_build")

    def _processing_result_media_info(self, record: dict) -> str:
        duration = float(record.get("media_duration") or 0)
        parts = [self._format_result_time(duration) if duration else "",
                 self._format_result_size(record.get("file_size", 0)),
                 os.path.splitext(record["file_path"])[1].removeprefix(".").upper()]
        if "asr_language" in record:
            languages = ", ".join(code.upper() for code in record.get("languages", []))
            languages = languages or self._t("не определён", "undetermined")
            parts.append(self._t(f"Языки речи: {languages}", f"Speech languages: {languages}"))
        return " · ".join(part for part in parts if part)

    @classmethod
    def _clear_layout(cls, layout) -> None:
        """Убрать из layout всё, включая вложенные layout'ы и их виджеты.

        takeAt() возвращает вложенный layout без виджетов: сами виджеты
        остаются детьми страницы, поэтому каждая строка сегмента после
        повторного заполнения оставалась на экране вторым экземпляром.
        """
        while layout.count():
            item = layout.takeAt(0)
            widget = item.widget()
            if widget is not None:
                widget.setParent(None)
                widget.deleteLater()
            elif item.layout() is not None:
                cls._clear_layout(item.layout())
                item.layout().deleteLater()

    def _set_result_text_tab_widget(self, widget: QWidget) -> None:
        if self.result_tabs.widget(0) is widget:
            return
        was_active = self.result_tabs.currentIndex() == 0
        label = self.result_tabs.tabText(0) or self._t("Текст", "Text")
        previous = self.result_tabs.widget(0)
        self.result_tabs.removeTab(0)
        if previous is not None:
            previous.hide()
        self.result_tabs.insertTab(0, widget, label)
        if was_active:
            self.result_tabs.setCurrentIndex(0)

    def _populate_result_transcript(self, segments: list[dict], fallback_text: str):
        self.result_find.dismiss()
        self._set_result_text_tab_widget(self._result_transcript_scroll)
        layout = self.result_transcript_layout
        self._clear_layout(layout)
        if not segments:
            label = QLabel(fallback_text)
            label.setTextFormat(Qt.TextFormat.PlainText)
            label.setWordWrap(True)
            label.setObjectName("result_segment")
            label.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
            layout.addWidget(label)
        for segment in segments:
            row = QVBoxLayout()
            row.setSpacing(self._px(2))
            meta = QHBoxLayout()
            meta.setContentsMargins(0, 0, 0, 0)
            meta.setSpacing(self._px(4))
            time_button = QPushButton(segment["start"])
            time_button.setObjectName("text_button")
            time_button.clicked.connect(lambda _checked=False, position=int(segment["seconds"] * 1000): self._seek_result_to(position))
            meta.addWidget(time_button)
            if segment["speaker"]:
                badge = QLabel(segment["speaker"])
                badge.setObjectName("speaker_badge")
                meta.addWidget(badge)
            meta.addStretch()
            row.addLayout(meta)
            body = QLabel(segment["text"])
            body.setTextFormat(Qt.TextFormat.PlainText)
            body.setWordWrap(True)
            body.setObjectName("result_segment")
            body.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
            row.addWidget(body)
            layout.addLayout(row)
        layout.addStretch()
        self._result_transcript_scroll.verticalScrollBar().setValue(0)
        if hasattr(self, "_apply_transcript_scale"):
            self._apply_transcript_scale(preserve_scroll=False)

    def _populate_result_actions(self, saved_files: list[str], formats_by_path: dict[str, str]):
        menu = self.result_actions_menu
        menu.clear()
        menu.addAction(self._t("Показать результаты", "Show results"), self._open_results_folder)
        menu.addAction(self._t("Копировать текст", "Copy text"), self._copy_result_text)
        if saved_files:
            menu.addSeparator()
        labels = {
            "txt": ("TXT", "TXT"),
            "txt_timecodes": ("TXT: время", "TXT: time"),
            "txt_diarize": ("TXT: спикеры", "TXT: speakers"),
            "txt_diarize_timecodes": ("TXT: спикеры + время", "TXT: speakers + time"),
        }
        for path in saved_files:
            suffix = os.path.splitext(path)[1].removeprefix(".").upper()
            ru, en = labels.get(formats_by_path.get(path), (suffix, suffix))
            action = menu.addAction(self._t(ru, en))
            action.setToolTip(path)
            action.triggered.connect(lambda _checked=False, result_path=path: QDesktopServices.openUrl(QUrl.fromLocalFile(result_path)))

    def _copy_result_text(self):
        from PyQt6.QtWidgets import QApplication
        QApplication.clipboard().setText(getattr(self, "_result_text", ""))
        self._set_status(self._t("Текст скопирован", "Text copied"))

    def _show_completion_dialog(self, success: bool, message: str, has_results: bool):
        """Кастомный диалог завершения.

        Заменяет нативный QMessageBox: на macOS у него кнопки получались разной
        высоты (кнопка по умолчанию рисуется нативно), а иконка-«!» выглядела
        тревожно. Здесь обе кнопки — обычные QPushButton в одном ряду с общей
        высотой, поэтому они всегда на одном уровне.
        """
        c = self._colors()
        dlg = QDialog(self)
        dlg.setModal(True)
        dlg.setWindowTitle(self._t("Готово", "Done") if success else self._t("Завершено", "Finished"))

        outer = QVBoxLayout(dlg)
        outer.setContentsMargins(self._px(24), self._px(22), self._px(24), self._px(18))
        outer.setSpacing(self._px(16))

        head = QHBoxLayout()
        head.setSpacing(self._px(14))
        glyph = QLabel("✓" if success else "⚠")
        glyph.setAlignment(Qt.AlignmentFlag.AlignTop | Qt.AlignmentFlag.AlignHCenter)
        glyph.setStyleSheet(
            f"color: {c['accent'] if success else c['clear_hover_text']};"
            f" font-size: {self._pt_css(24)}pt; font-weight: bold; background: transparent;"
        )
        head.addWidget(glyph)

        text_col = QVBoxLayout()
        text_col.setSpacing(self._px(4))
        title = QLabel(
            self._t("Обработка завершена!", "Processing completed!") if success
            else self._t("Обработка остановлена", "Processing stopped")
        )
        title.setStyleSheet(
            f"color: {c['text']}; font-size: {self._pt_css(13)}pt; font-weight: bold; background: transparent;"
        )
        text_col.addWidget(title)
        body = QLabel(message)
        body.setWordWrap(True)
        body.setStyleSheet(
            f"color: {c['text_sub']}; font-size: {self._pt_css(10)}pt; background: transparent;"
        )
        text_col.addWidget(body)
        head.addLayout(text_col, 1)
        outer.addLayout(head)

        btn_row = QHBoxLayout()
        btn_row.setSpacing(self._px(10))
        btn_row.addStretch()
        btn_h = self._px(34)
        clicked = {"open": False}
        if has_results:
            open_btn = QPushButton(self._t("Открыть папку с результатами", "Open results folder"))
            open_btn.setObjectName("open_result_button")
            open_btn.setFixedHeight(btn_h)
            open_btn.clicked.connect(lambda: (clicked.__setitem__("open", True), dlg.accept()))
            btn_row.addWidget(open_btn)
        ok_btn = QPushButton(self._t("ОК", "OK"))
        ok_btn.setObjectName("start_button")
        ok_btn.setFixedHeight(btn_h)
        ok_btn.setMinimumWidth(self._px(96))
        ok_btn.setDefault(True)
        ok_btn.clicked.connect(dlg.accept)
        btn_row.addWidget(ok_btn)
        outer.addLayout(btn_row)

        dlg.exec()
        if clicked["open"]:
            self._open_results_folder()
