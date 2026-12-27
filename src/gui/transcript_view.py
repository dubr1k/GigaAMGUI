"""Виджет синхронизированной стенограммы с переходом по словам и подсветкой.

Отображает ``PlaybackTimeline`` в одном ``QTextEdit``: шапка сегмента (таймкод и
опциональный спикер) вынесена в отдельный блок и исключена из UTF-16 диапазонов
слов, а тело сегмента содержит исходный текст без изменений. Клик по слову (не
выделение мышью) излучает ``wordActivated(start_ms, segment_id, word_index)``,
а позиция плеера подсвечивает ровно одно активное слово (или сегмент в режиме
«По фрагментам») с автопрокруткой и кнопкой возврата «К воспроизведению».
"""
from __future__ import annotations

import bisect
import re
from collections.abc import Callable
from contextlib import contextmanager
from dataclasses import dataclass

from PyQt6.QtCore import QEvent, QPoint, QPointF, QRect, Qt, pyqtSignal
from PyQt6.QtGui import (
    QColor,
    QFont,
    QPainter,
    QPalette,
    QTextBlockFormat,
    QTextCharFormat,
    QTextCursor,
    QTextOption,
)
from PyQt6.QtWidgets import QApplication, QFrame, QHBoxLayout, QLabel, QPushButton, QTextEdit

from ..core.playback_timeline import PlaybackSegment, PlaybackTarget, PlaybackTimeline

_SPEECH = re.compile(r"[^\W_]")  # Буквы и цифры, а не пунктуация между словами.


def format_timestamp_ms(position_ms: int) -> str:
    """Форматировать миллисекунды в MM:SS или HH:MM:SS."""
    total_seconds = max(0, int(position_ms // 1000))
    hours, rem = divmod(total_seconds, 3600)
    minutes, seconds = divmod(rem, 60)
    return f"{hours:02d}:{minutes:02d}:{seconds:02d}" if hours else f"{minutes:02d}:{seconds:02d}"


@dataclass
class _SegmentSpan:
    """Диапазоны UTF-16 позиций сегмента внутри QTextDocument.

    Границы обновляются при правке текста, чтобы позиции последующих
    сегментов и заголовков оставались согласованными с документом.
    """

    segment_id: int
    header_start: int | None
    header_end: int | None
    text_start: int
    text_end: int


class TranscriptView(QTextEdit):
    """Интерактивная стенограмма результата с подсветкой активного слова/сегмента."""

    wordActivated = pyqtSignal(int, int, object)  # start_ms, segment_id, word_index | None
    followStateChanged = pyqtSignal(bool)
    playFromCaretRequested = pyqtSignal()
    pauseRequested = pyqtSignal()
    editModeChanged = pyqtSignal(bool)
    draftEdited = pyqtSignal()

    def __init__(
        self,
        parent=None,
        *,
        lang: str = "ru",
        px: Callable[[float], int] | None = None,
        pt: Callable[[float], float] | None = None,
    ) -> None:
        super().__init__(parent)
        self._px = px or (lambda value: max(1, int(round(value))))
        self._pt = pt or (lambda value: float(value))
        self._lang = "en" if lang == "en" else "ru"

        self.setObjectName("result_transcript_view")
        self.setReadOnly(True)
        self.setUndoRedoEnabled(False)
        self.setWordWrapMode(QTextOption.WrapMode.WrapAtWordBoundaryOrAnywhere)
        self.setTextInteractionFlags(
            Qt.TextInteractionFlag.TextSelectableByMouse | Qt.TextInteractionFlag.TextSelectableByKeyboard
        )
        self.setMouseTracking(True)
        self.viewport().setMouseTracking(True)
        self.document().setDocumentMargin(float(self._px(10)))

        self._timeline: PlaybackTimeline | None = None
        self._spans: list[_SegmentSpan] = []
        self._search_marks = []
        self._span_starts: list[int] = []
        self._spans_by_id: dict[int, _SegmentSpan] = {}
        self._active_key: tuple[int, int | None] | None = None
        self._last_position_ms: int | None = None
        self._follow_playback: bool = True
        self._playback_available: bool = True
        self._programmatic_scroll_depth: int = 0
        self._press_pos: QPointF | None = None
        self._dragged: bool = False
        self._suppress_next_release: bool = False
        self._body_pt: float = self._pt(10.0)
        self._edit_mode: bool = False
        self._loading: bool = False
        # Сегменты, чей текст изменён: словарные метки к ним больше не
        # применяются, позиция курсора разрешается в начало сегмента.
        self._dirty_segments: set[int] = set()

        self._build_overlay_bars()
        self.document().contentsChange.connect(self._on_contents_change)
        self.verticalScrollBar().valueChanged.connect(self._on_scrollbar_value_changed)
        self._apply_language_texts()
        self._update_overlay_bars()

    def _build_overlay_bars(self) -> None:
        self._top_bar = QFrame(self)
        self._top_bar.setObjectName("transcript_top_bar")
        top_layout = QHBoxLayout(self._top_bar)
        top_layout.setContentsMargins(self._px(10), self._px(4), self._px(10), self._px(4))
        self.mode_badge = QLabel(self._top_bar)
        self.mode_badge.setObjectName("transcript_mode_badge")
        top_layout.addWidget(self.mode_badge)
        top_layout.addStretch()
        self._top_bar.hide()

        self._bottom_bar = QFrame(self)
        self._bottom_bar.setObjectName("transcript_bottom_bar")
        bottom_layout = QHBoxLayout(self._bottom_bar)
        bottom_layout.setContentsMargins(self._px(10), self._px(4), self._px(10), self._px(4))
        bottom_layout.addStretch()
        self.btn_back_to_playback = QPushButton(self._bottom_bar)
        self.btn_back_to_playback.setObjectName("back_to_playback_button")
        self.btn_back_to_playback.setFixedHeight(self._px(24))
        self.btn_back_to_playback.clicked.connect(self.resume_follow)
        bottom_layout.addWidget(self.btn_back_to_playback)
        self._bottom_bar.hide()

    @contextmanager
    def _suppress_manual_scroll(self):
        self._programmatic_scroll_depth += 1
        try:
            yield
        finally:
            self._programmatic_scroll_depth = max(0, self._programmatic_scroll_depth - 1)

    @property
    def timeline(self) -> PlaybackTimeline | None:
        return self._timeline

    @property
    def active_key(self) -> tuple[int, int | None] | None:
        return self._active_key

    @property
    def is_following_playback(self) -> bool:
        return self._follow_playback

    def set_language(self, lang: str) -> None:
        self._lang = "en" if lang == "en" else "ru"
        self._apply_language_texts()
        self._layout_overlay_bars()

    def _apply_language_texts(self) -> None:
        is_ru = self._lang == "ru"
        badge = "По фрагментам" if is_ru else "By segments"
        badge_tip = (
            "Метки отдельных слов недоступны: переход и подсветка работают по фрагментам."
            if is_ru
            else "Word timestamps are unavailable: seek and highlight work by segments."
        )
        self.mode_badge.setText(badge)
        self.mode_badge.setToolTip(badge_tip)
        self.mode_badge.setAccessibleName(badge)

        back = "К воспроизведению" if is_ru else "Back to playback"
        back_tip = (
            "Вернуться к текущему месту воспроизведения и включить автопрокрутку"
            if is_ru
            else "Jump back to current playback position and resume auto-scroll"
        )
        self.btn_back_to_playback.setText(back)
        self.btn_back_to_playback.setToolTip(back_tip)
        self.btn_back_to_playback.setAccessibleName(back)

    def set_playback_available(self, available: bool) -> None:
        self._playback_available = bool(available)
        if not self._playback_available:
            self.viewport().setCursor(Qt.CursorShape.IBeamCursor)
        self._update_overlay_bars()

    def clear_timeline(self) -> None:
        self.set_timeline(None)

    def set_timeline(
        self,
        timeline: PlaybackTimeline | None,
        *,
        draft_texts: dict[int, str] | None = None,
    ) -> None:
        """Перестроить документ; ``draft_texts`` сохраняет правки при пересборке."""
        drafts = dict(draft_texts or {})
        undo_was_enabled = self.isUndoRedoEnabled()
        with self._suppress_manual_scroll():
            self._loading = True
            self.setUndoRedoEnabled(False)
            try:
                self._timeline = timeline
                self._spans = []
                self._span_starts = []
                self._spans_by_id = {}
                self._active_key = None
                self._last_position_ms = None
                self._follow_playback = True
                self._dirty_segments = set()
                self._search_marks = []
                self.setExtraSelections([])
                self.clear()
                if timeline is not None and timeline.segments:
                    self._render_segments(timeline.segments, drafts)
                self.verticalScrollBar().setValue(0)
            finally:
                self._span_starts = [
                    span.header_start if span.header_start is not None else span.text_start
                    for span in self._spans
                ]
                self._loading = False
                self.setUndoRedoEnabled(undo_was_enabled)
                clear_stacks = getattr(self.document(), "clearUndoRedoStacks", None)
                if callable(clear_stacks):
                    clear_stacks()
                self._update_overlay_bars()

    def _header_formats(self) -> tuple[QTextCharFormat, QTextCharFormat]:
        palette = self.palette()
        muted = QColor(palette.color(QPalette.ColorRole.Text))
        muted.setAlpha(155)
        accent = self.window().palette().color(QPalette.ColorRole.Highlight)
        if palette.color(QPalette.ColorRole.Base).lightness() < 128:
            accent = accent.lighter(145)
        header_pt = max(8.0, round(self._body_pt * 0.85, 2))
        time_fmt = QTextCharFormat()
        time_fmt.setForeground(muted)
        time_fmt.setFontPointSize(header_pt)
        speaker_fmt = QTextCharFormat()
        speaker_fmt.setForeground(accent if accent.isValid() else palette.color(QPalette.ColorRole.Text))
        speaker_fmt.setFontWeight(QFont.Weight.DemiBold)
        speaker_fmt.setFontPointSize(header_pt)
        return time_fmt, speaker_fmt

    def _render_segments(
        self,
        segments: tuple[PlaybackSegment, ...],
        draft_texts: dict[int, str] | None = None,
    ) -> None:
        drafts = draft_texts or {}
        time_fmt, speaker_fmt = self._header_formats()
        body_fmt = QTextCharFormat()
        header_block_fmt = QTextBlockFormat()
        header_block_fmt.setBottomMargin(float(self._px(2)))
        body_block_fmt = QTextBlockFormat()
        body_block_fmt.setBottomMargin(float(self._px(10)))
        body_block_fmt.setLineHeight(135.0, QTextBlockFormat.LineHeightTypes.ProportionalHeight.value)

        cursor = QTextCursor(self.document())
        cursor.beginEditBlock()
        try:
            for index, seg in enumerate(segments):
                if index > 0:
                    fmt = QTextBlockFormat(header_block_fmt)
                    fmt.setTopMargin(float(self._px(4)))
                    cursor.insertBlock(fmt)
                else:
                    cursor.setBlockFormat(header_block_fmt)

                header_start = cursor.position()
                cursor.insertText(format_timestamp_ms(seg.start_ms), time_fmt)
                if seg.speaker:
                    cursor.insertText("  ", time_fmt)
                    cursor.insertText(seg.speaker, speaker_fmt)
                header_end = cursor.position()

                cursor.insertBlock(body_block_fmt)
                text_start = cursor.position()
                body_text = drafts.get(seg.id, seg.text)
                cursor.insertText(body_text, body_fmt)
                text_end = cursor.position()
                if body_text != seg.text:
                    self._dirty_segments.add(seg.id)

                span = _SegmentSpan(seg.id, header_start, header_end, text_start, text_end)
                self._spans.append(span)
                self._span_starts.append(header_start)
                self._spans_by_id[seg.id] = span
        finally:
            cursor.endEditBlock()

    # ── Режим правки, черновик и привязка курсора к шкале ──────────────

    @property
    def is_edit_mode(self) -> bool:
        return self._edit_mode

    def set_edit_mode(self, enabled: bool) -> None:
        """Включить/выключить стандартное редактирование текста фрагментов."""
        enabled = bool(enabled) and self._timeline is not None
        if enabled == self._edit_mode:
            return
        self._edit_mode = enabled
        self._loading = True
        try:
            if enabled:
                self._set_follow_playback(True)
                self.setReadOnly(False)
                self.setUndoRedoEnabled(True)
                self.setTextInteractionFlags(Qt.TextInteractionFlag.TextEditorInteraction)
                self.setAcceptDrops(False)
            else:
                self.setReadOnly(True)
                self.setUndoRedoEnabled(False)
                self.setTextInteractionFlags(
                    Qt.TextInteractionFlag.TextSelectableByMouse
                    | Qt.TextInteractionFlag.TextSelectableByKeyboard
                )
                self.setAcceptDrops(True)
        finally:
            self._loading = False
        self.viewport().setCursor(Qt.CursorShape.IBeamCursor)
        self._update_overlay_bars()
        self.editModeChanged.emit(enabled)

    def _body_text(self, span: _SegmentSpan) -> str:
        cursor = QTextCursor(self.document())
        cursor.setPosition(span.text_start)
        cursor.setPosition(span.text_end, QTextCursor.MoveMode.KeepAnchor)
        return cursor.selectedText().replace("\u2029", "\n").replace("\u2028", "\n")

    def _segment_text_changed(self, span: _SegmentSpan) -> bool:
        """Текст фрагмента отличается от исходного (метки слов ненадёжны)."""
        if span.segment_id not in self._dirty_segments or self._timeline is None:
            return False
        seg = self._timeline.segment(span.segment_id)
        if seg is not None and self._body_text(span) == seg.text:
            self._dirty_segments.discard(span.segment_id)
            return False
        return True

    def _on_contents_change(self, position: int, chars_removed: int, chars_added: int) -> None:
        if self._loading or self._timeline is None:
            return
        delta = int(chars_added) - int(chars_removed)
        if delta == 0 and not chars_removed:
            return
        edited: set[int] = set()
        for span in self._spans:
            if position < span.text_start:
                if span.header_start is not None:
                    span.header_start += delta
                if span.header_end is not None:
                    span.header_end += delta
                span.text_start += delta
                span.text_end += delta
            elif position <= span.text_end:
                # Правка внутри тела фрагмента (включая его границы).
                span.text_end += delta
                edited.add(span.segment_id)
        self._dirty_segments.update(edited)
        if edited:
            self.draftEdited.emit()
        self._span_starts = [
            span.header_start if span.header_start is not None else span.text_start
            for span in self._spans
        ]

    def draft_texts(self) -> dict[int, str]:
        """Изменённые тексты фрагментов: ``{segment_id: text}``."""
        if self._timeline is None:
            return {}
        drafts: dict[int, str] = {}
        for span in self._spans:
            seg = self._timeline.segment(span.segment_id)
            if seg is None:
                continue
            text = self._body_text(span)
            if text != seg.text:
                drafts[span.segment_id] = text
        return drafts

    def export_text(self) -> str:
        """Текущий текст расшифровки (без заголовков) для сохранения в TXT."""
        if self._timeline is None:
            return ""
        return "\n".join(self._body_text(span) for span in self._spans)

    def _edit_allowed_for_selection(self, *, deletion: bool = False, backspace: bool = False) -> bool:
        cursor = self.textCursor()
        if cursor.hasSelection():
            start, end = cursor.selectionStart(), cursor.selectionEnd()
            return any(span.text_start <= start and end <= span.text_end for span in self._spans)
        pos = cursor.position()
        for span in self._spans:
            if span.text_start <= pos <= span.text_end:
                if backspace:
                    return pos > span.text_start
                if deletion:
                    return pos < span.text_end
                return True
        return False

    def _edit_key_allowed(self, event) -> bool:
        key = event.key()
        mods = event.modifiers()
        command = bool(mods & (Qt.KeyboardModifier.ControlModifier | Qt.KeyboardModifier.MetaModifier))
        if key == Qt.Key.Key_Backspace:
            return self._edit_allowed_for_selection(backspace=True)
        if key == Qt.Key.Key_Delete:
            return self._edit_allowed_for_selection(deletion=True)
        if key in (Qt.Key.Key_Return, Qt.Key.Key_Enter):
            return self._edit_allowed_for_selection()
        if key == Qt.Key.Key_Tab and not command and not (mods & Qt.KeyboardModifier.AltModifier):
            return self._edit_allowed_for_selection()
        if command:
            if key == Qt.Key.Key_V:
                return self._edit_allowed_for_selection()
            if key == Qt.Key.Key_X:
                return self.textCursor().hasSelection() and self._edit_allowed_for_selection()
            return True
        text = event.text()
        if text and all(ch.isprintable() or ch == "\t" for ch in text):
            return self._edit_allowed_for_selection()
        return True

    def cut(self) -> None:
        if self._edit_mode and not (
            self.textCursor().hasSelection() and self._edit_allowed_for_selection()
        ):
            return
        super().cut()

    def paste(self) -> None:
        if self._edit_mode and not self._edit_allowed_for_selection():
            return
        super().paste()

    def canPaste(self) -> bool:  # noqa: N802 — Qt API
        if self._edit_mode and not self._edit_allowed_for_selection():
            return False
        return super().canPaste()

    def target_at_caret(self) -> PlaybackTarget | None:
        """Разрешить позицию курсора (или начало выделения) в PlaybackTarget."""
        if self._timeline is None or not self._spans:
            return None
        cursor = self.textCursor()
        pos = cursor.selectionStart() if cursor.hasSelection() else cursor.position()
        candidates = [pos]
        if pos > 0:
            candidates.append(pos - 1)
        for candidate in candidates:
            target = self.target_at_doc_pos(candidate)
            if target is not None:
                return target
        return None

    def _selected_part(self, cursor: QTextCursor, span: _SegmentSpan, seg: PlaybackSegment,
                       left: int, right: int) -> tuple[int, int] | None:
        changed = self._segment_text_changed(span)
        base = span.text_start
        same_offsets = not changed and span.text_end - base == len(seg.text)

        def has_speech(start: int, end: int) -> bool:
            if start >= end:
                return False
            if same_offsets:
                return _SPEECH.search(seg.text, start - base, end - base) is not None
            # В черновике и при наличии суррогатных пар индексы Python
            # могут не совпасть с позициями курсора в документе.
            cursor.setPosition(start)
            cursor.setPosition(end, QTextCursor.MoveMode.KeepAnchor)
            return _SPEECH.search(cursor.selectedText()) is not None

        if not has_speech(left, right):
            return None
        if changed or not seg.words:
            return seg.start_ms, seg.end_ms

        first = bisect.bisect_right(seg.words, left - base, key=lambda w: w.to_utf16)
        last = bisect.bisect_left(seg.words, right - base, key=lambda w: w.from_utf16)
        # При частичном выравнивании внутри реплики встречаются слова без
        # меток. Не отрезаем их от выделения вместе с пробелами и запятыми.
        pos = left
        for index in range(first, last):
            word = seg.words[index]
            if has_speech(pos, base + word.from_utf16):
                return seg.start_ms, seg.end_ms
            pos = base + word.to_utf16
        if has_speech(pos, right):
            return seg.start_ms, seg.end_ms
        return seg.words[first].start_ms, seg.words[last - 1].end_ms

    def selected_interval(self) -> tuple[int, int, int] | None:
        """Метки выделенного текста: начало, конец и id начального фрагмента для Live.

        Заголовки и промежутки между словами не расширяют интервал. Координаты
        QTextCursor, как и слова в PlaybackTimeline, заданы в единицах UTF-16.
        """
        cursor = self.textCursor()
        if self._timeline is None or not cursor.hasSelection():
            return None
        start, end = cursor.selectionStart(), cursor.selectionEnd()
        first = max(0, bisect.bisect_right(self._span_starts, start) - 1)
        stop = bisect.bisect_left(self._span_starts, end)
        interval = None
        for index in range(first, stop):
            span = self._spans[index]
            left, right = max(start, span.text_start), min(end, span.text_end)
            if left >= right:
                continue
            seg = self._timeline.segments[index]
            part = self._selected_part(cursor, span, seg, left, right)
            if part is None:
                continue
            begin, finish = part
            if finish <= begin:
                continue
            if interval is None:
                interval = begin, finish, seg.id
            else:
                interval = min(interval[0], begin), max(interval[1], finish), seg.id if begin < interval[0] else interval[2]
        return interval

    def _refresh_header_formats(self) -> None:
        if not self._spans or self._timeline is None:
            return
        time_fmt, speaker_fmt = self._header_formats()
        cursor = QTextCursor(self.document())
        cursor.beginEditBlock()
        try:
            for span in self._spans:
                if span.header_start is None or span.header_end is None:
                    continue
                seg = self._timeline.segment(span.segment_id)
                if seg is None:
                    continue
                ts_end = min(span.header_end, span.header_start + len(format_timestamp_ms(seg.start_ms)))
                cursor.setPosition(span.header_start)
                cursor.setPosition(ts_end, QTextCursor.MoveMode.KeepAnchor)
                cursor.setCharFormat(time_fmt)
                if seg.speaker and ts_end < span.header_end:
                    cursor.setPosition(ts_end)
                    cursor.setPosition(span.header_end, QTextCursor.MoveMode.KeepAnchor)
                    cursor.setCharFormat(speaker_fmt)
        finally:
            cursor.endEditBlock()

    def _active_highlight_format(self, *, is_word: bool) -> QTextCharFormat:
        accent = self.window().palette().color(QPalette.ColorRole.Highlight)
        if not accent.isValid():
            accent = QColor("#0A84FF")
        fmt = QTextCharFormat()
        if is_word:
            fmt.setBackground(accent)
            fmt.setForeground(Qt.GlobalColor.white)
        else:
            bg = QColor(accent)
            bg.setAlpha(64)
            fmt.setBackground(bg)
        return fmt

    def document_span_for(self, segment_id: int, word_index: int | None = None) -> tuple[int, int] | None:
        """Вернуть (doc_start, doc_end) в UTF-16 единицах QTextDocument."""
        if self._timeline is None:
            return None
        span = self._spans_by_id.get(segment_id)
        seg = self._timeline.segment(segment_id)
        if span is None or seg is None:
            return None
        if word_index is not None and 0 <= word_index < len(seg.words) and not self._segment_text_changed(span):
            word = seg.words[word_index]
            start, end = span.text_start + word.from_utf16, span.text_start + word.to_utf16
        else:
            start, end = span.text_start, span.text_end
        max_pos = max(0, self.document().characterCount() - 1)
        start = max(0, min(start, max_pos))
        end = max(start, min(end, max_pos))
        return (start, end) if end > start else None

    def word_rect(self, segment_id: int, word_index: int | None = None) -> QRect:
        """Прямоугольник слова или начала сегмента в координатах viewport."""
        positions = self.document_span_for(segment_id, word_index)
        if positions is None:
            return QRect()
        doc_start, doc_end = positions
        cur_start = QTextCursor(self.document())
        cur_start.setPosition(doc_start)
        r_start = self.cursorRect(cur_start)
        cur_end = QTextCursor(self.document())
        cur_end.setPosition(doc_end)
        r_end = self.cursorRect(cur_end)
        if r_start.top() == r_end.top() and r_end.left() > r_start.left():
            return QRect(r_start.left(), r_start.top(), r_end.left() - r_start.left(), max(1, r_start.height()))
        cur_next = QTextCursor(self.document())
        cur_next.setPosition(min(doc_end, doc_start + 1))
        r_next = self.cursorRect(cur_next)
        width = max(4, r_next.left() - r_start.left()) if r_next.top() == r_start.top() else max(4, r_start.width())
        return QRect(r_start.left(), r_start.top(), width, max(1, r_start.height()))

    def body_ranges(self):
        return [(span.text_start, span.text_end) for span in self._spans]

    def set_search_marks(self, marks):
        self._search_marks = marks
        self._apply_active_highlight()

    def pause_follow_for_search(self):
        if self._playback_available:
            self._set_follow_playback(False)

    def set_playback_position(self, position_ms: int | None) -> None:
        """Обновить подсветку активного слова/сегмента по позиции плеера."""
        if position_ms is None or position_ms < 0 or self._timeline is None:
            self._last_position_ms = None
            if self._active_key is not None:
                self._active_key = None
                self.setExtraSelections(self._search_marks)
            return

        pos_ms = int(position_ms)
        self._last_position_ms = pos_ms
        new_key = self._timeline.active(pos_ms)
        if new_key == self._active_key:
            return
        self._active_key = new_key
        self._apply_active_highlight()
        if new_key is not None and self._follow_playback:
            self._scroll_to_active(force=False)

    def _apply_active_highlight(self) -> None:
        if self._active_key is None or self._timeline is None:
            self.setExtraSelections(self._search_marks)
            return
        positions = self.document_span_for(*self._active_key)
        if positions is None:
            self.setExtraSelections(self._search_marks)
            return
        span = self._spans_by_id.get(self._active_key[0])
        is_word = (
            self._active_key[1] is not None
            and span is not None
            and not self._segment_text_changed(span)
        )
        selection = QTextEdit.ExtraSelection()
        cursor = QTextCursor(self.document())
        cursor.setPosition(positions[0])
        cursor.setPosition(positions[1], QTextCursor.MoveMode.KeepAnchor)
        selection.cursor = cursor
        selection.format = self._active_highlight_format(is_word=is_word)
        self.setExtraSelections([selection, *self._search_marks])

    def paintEvent(self, event):
        super().paintEvent(event)
        # Обычное выделение Qt полностью перекрывает ExtraSelection. Отмечаем
        # текущее слово поверх него, не меняя курсор, формат документа и undo.
        if self._active_key is None:
            return
        cursor = self.textCursor()
        if not cursor.hasSelection():
            return
        span = self.document_span_for(*self._active_key)
        if not span or span[0] >= cursor.selectionEnd() or span[1] <= cursor.selectionStart():
            return
        cursor.setPosition(span[0])
        first = self.cursorRect(cursor)
        cursor.setPosition(span[1])
        last = self.cursorRect(cursor)
        if first.top() == last.top():
            marker = QRect(min(first.left(), last.left()), first.bottom() - 1, abs(last.left() - first.left()), 2)
        else:
            marker = QRect(1, first.top(), 3, last.bottom() - first.top())
        if marker.intersects(event.rect()):
            painter = QPainter(self.viewport())
            painter.fillRect(marker, self.window().palette().color(QPalette.ColorRole.Highlight))

    def _scroll_target_doc_pos(self) -> int | None:
        if self._active_key is not None:
            positions = self.document_span_for(*self._active_key)
            if positions is not None:
                return positions[0]
        if self._last_position_ms is not None and self._timeline is not None and self._timeline.segments:
            pos_ms = self._last_position_ms
            best = self._timeline.segments[0]
            for seg in self._timeline.segments:
                if seg.start_ms <= pos_ms:
                    best = seg
                else:
                    break
            span = self._spans_by_id.get(best.id)
            return span.text_start if span is not None else None
        return None

    def _scroll_to_active(self, *, force: bool) -> None:
        if self._edit_mode:
            # Во время правки не двигаем документ под курсором и не мешаем выделению.
            return
        doc_pos = self._scroll_target_doc_pos()
        vp_height = self.viewport().height()
        if doc_pos is None or vp_height <= 0:
            return
        cursor = QTextCursor(self.document())
        cursor.setPosition(doc_pos)
        rect = self.cursorRect(cursor)
        bar = self.verticalScrollBar()
        if force or rect.top() < int(vp_height * 0.10) or rect.bottom() > int(vp_height * 0.85):
            target_y = max(0, min(bar.maximum(), rect.top() + bar.value() - int(vp_height * 0.35)))
            with self._suppress_manual_scroll():
                bar.setValue(target_y)

    def _set_follow_playback(self, follow: bool) -> None:
        follow = bool(follow)
        if follow == self._follow_playback:
            return
        self._follow_playback = follow
        self._update_overlay_bars()
        self.followStateChanged.emit(follow)

    def resume_follow(self) -> None:
        """Вернуть автопрокрутку и перейти к текущему активному слову/сегменту."""
        self._set_follow_playback(True)
        self._scroll_to_active(force=True)

    def _on_scrollbar_value_changed(self, _value: int) -> None:
        if self._programmatic_scroll_depth > 0:
            return
        if self._timeline is None or not self._timeline.segments or not self._playback_available:
            return
        if self._follow_playback:
            self._set_follow_playback(False)

    def _update_overlay_bars(self) -> None:
        has_segments = self._timeline is not None and bool(self._timeline.segments)
        self._top_bar.setVisible(has_segments and not self._timeline.has_word_timestamps)
        self._bottom_bar.setVisible(
            has_segments and self._playback_available and not self._follow_playback and not self._edit_mode
        )
        self._layout_overlay_bars()

    def _layout_overlay_bars(self) -> None:
        top_h = self._top_bar.sizeHint().height() if not self._top_bar.isHidden() else 0
        bottom_h = self._bottom_bar.sizeHint().height() if not self._bottom_bar.isHidden() else 0
        with self._suppress_manual_scroll():
            self.setViewportMargins(0, top_h, 0, bottom_h)
            cr = self.contentsRect()
            if top_h > 0:
                self._top_bar.setGeometry(QRect(cr.left(), cr.top(), cr.width(), top_h))
                self._top_bar.raise_()
            if bottom_h > 0:
                self._bottom_bar.setGeometry(QRect(cr.left(), cr.bottom() - bottom_h + 1, cr.width(), bottom_h))
                self._bottom_bar.raise_()

    def target_at_doc_pos(self, doc_pos: int) -> PlaybackTarget | None:
        """Разрешить UTF-16 позицию в QTextDocument в PlaybackTarget."""
        if self._timeline is None or not self._spans or doc_pos < 0:
            return None
        idx = bisect.bisect_right(self._span_starts, doc_pos) - 1
        if idx < 0:
            return None
        span = self._spans[idx]
        if span.text_start <= doc_pos < span.text_end:
            if self._segment_text_changed(span):
                # После правки метки слов смещены: не угадываем слово, а
                # запускаем воспроизведение с начала соответствующего фрагмента.
                return self._timeline.target(span.segment_id, None)
            return self._timeline.target_at_utf16(span.segment_id, doc_pos - span.text_start)
        if span.header_start is not None and span.header_end is not None:
            if span.header_start <= doc_pos < span.header_end:
                return self._timeline.target(span.segment_id, None)
        return None

    def target_at_viewport_pos(self, pos: QPoint | QPointF) -> PlaybackTarget | None:
        """Разрешить координаты viewport в PlaybackTarget (ExactHit)."""
        if self._timeline is None or not self._spans:
            return None
        point = QPointF(pos)
        doc_point = QPointF(
            point.x() + float(self.horizontalScrollBar().value()),
            point.y() + float(self.verticalScrollBar().value()),
        )
        doc_pos = self.document().documentLayout().hitTest(doc_point, Qt.HitTestAccuracy.ExactHit)
        return self.target_at_doc_pos(doc_pos) if doc_pos >= 0 else None

    def _emit_target(self, target: PlaybackTarget) -> None:
        if not self._follow_playback:
            self._set_follow_playback(True)
        self.wordActivated.emit(target.start_ms, target.segment_id, target.word_index)

    def mousePressEvent(self, event) -> None:
        if event.button() == Qt.MouseButton.LeftButton:
            self._press_pos = QPointF(event.position())
            self._dragged = False
            self._suppress_next_release = False
        super().mousePressEvent(event)

    def mouseDoubleClickEvent(self, event) -> None:
        self._suppress_next_release = True
        self._press_pos = None
        super().mouseDoubleClickEvent(event)

    def mouseMoveEvent(self, event) -> None:
        if self._press_pos is not None:
            if (event.position() - self._press_pos).manhattanLength() >= max(4, QApplication.startDragDistance()):
                self._dragged = True
        elif self._playback_available and self._timeline is not None and not self._edit_mode:
            over_target = self.target_at_viewport_pos(event.position()) is not None
            self.viewport().setCursor(
                Qt.CursorShape.PointingHandCursor if over_target else Qt.CursorShape.IBeamCursor
            )
        else:
            self.viewport().setCursor(Qt.CursorShape.IBeamCursor)
        super().mouseMoveEvent(event)

    def mouseReleaseEvent(self, event) -> None:
        press_pos, dragged, suppressed = self._press_pos, self._dragged, self._suppress_next_release
        self._press_pos = None
        self._dragged = False
        self._suppress_next_release = False
        super().mouseReleaseEvent(event)
        if (
            event.button() != Qt.MouseButton.LeftButton
            or press_pos is None
            or dragged
            or suppressed
            or (event.position() - press_pos).manhattanLength() >= max(4, QApplication.startDragDistance())
            or bool(event.modifiers() & Qt.KeyboardModifier.ShiftModifier)
            or self.textCursor().hasSelection()
            or not self._playback_available
            or self._edit_mode
        ):
            return
        target = self.target_at_viewport_pos(event.position())
        if target is not None:
            self._emit_target(target)

    def keyPressEvent(self, event) -> None:
        if self._edit_mode:
            if event.key() == Qt.Key.Key_F5:
                self.playFromCaretRequested.emit()
                event.accept()
                return
            if event.key() == Qt.Key.Key_F6:
                self.pauseRequested.emit()
                event.accept()
                return
            if not self._edit_key_allowed(event):
                event.ignore()
                return
            super().keyPressEvent(event)
            return
        if (
            event.key() in (Qt.Key.Key_Return, Qt.Key.Key_Enter)
            and not self.textCursor().hasSelection()
            and self._playback_available
        ):
            pos = self.textCursor().position()
            target = self.target_at_doc_pos(pos) or (self.target_at_doc_pos(pos - 1) if pos > 0 else None)
            if target is not None:
                self._emit_target(target)
                event.accept()
                return
        super().keyPressEvent(event)

    def apply_font_scale(
        self,
        body_pt: float,
        pt_css: str,
        *,
        base_font: QFont | None = None,
        preserve_scroll: bool = True,
    ) -> None:
        """Обновить кегль текста расшифровки на месте с сохранением позиции чтения."""
        anchor = self._capture_scroll_anchor() if preserve_scroll else None
        self._body_pt = float(body_pt)
        with self._suppress_manual_scroll():
            font = QFont(base_font) if base_font is not None else QFont(self.font())
            font.setPointSizeF(self._body_pt)
            self.setFont(font)
            self.document().setDefaultFont(font)
            self.setStyleSheet(f"QTextEdit#result_transcript_view {{ font-size: {pt_css}pt; padding: 0px; }}")
            self._refresh_header_formats()
            self.ensurePolished()
            vp_width = self.viewport().width()
            if vp_width > 0:
                self.document().setTextWidth(float(vp_width))
            self._layout_overlay_bars()
            if anchor is not None:
                self._restore_scroll_anchor(anchor)

    def _capture_scroll_anchor(self) -> dict | None:
        scrollbar = self.verticalScrollBar()
        old_value, old_max = scrollbar.value(), scrollbar.maximum()
        if old_value <= 0 or old_max <= 0:
            return {"kind": "top"}
        block_number = self.cursorForPosition(QPoint(0, 0)).blockNumber()
        doc = self.document()
        block = doc.findBlockByNumber(block_number)
        if block.isValid():
            rect = doc.documentLayout().blockBoundingRect(block)
            if rect.height() > 0:
                return {"kind": "block", "block": block_number, "ratio": max(0.0, min(1.0, (old_value - rect.top()) / rect.height()))}
        return {"kind": "ratio", "ratio": max(0.0, min(1.0, old_value / old_max))}

    def _restore_scroll_anchor(self, anchor: dict) -> None:
        scrollbar = self.verticalScrollBar()
        if anchor.get("kind") == "top":
            scrollbar.setValue(0)
            return
        if anchor.get("kind") == "block":
            doc = self.document()
            block = doc.findBlockByNumber(anchor["block"])
            if block.isValid():
                rect = doc.documentLayout().blockBoundingRect(block)
                target = round(rect.top() + anchor.get("ratio", 0.0) * rect.height())
                scrollbar.setValue(max(0, min(scrollbar.maximum(), target)))
                return
        scrollbar.setValue(max(0, min(scrollbar.maximum(), round(anchor.get("ratio", 0.0) * scrollbar.maximum()))))

    def resizeEvent(self, event) -> None:
        anchor = self._capture_scroll_anchor() if event.oldSize().width() > 0 else None
        with self._suppress_manual_scroll():
            super().resizeEvent(event)
            self._layout_overlay_bars()
            if anchor is not None:
                self._restore_scroll_anchor(anchor)

    def showEvent(self, event) -> None:
        with self._suppress_manual_scroll():
            super().showEvent(event)
            self._layout_overlay_bars()

    def changeEvent(self, event) -> None:
        super().changeEvent(event)
        if event.type() in (QEvent.Type.PaletteChange, QEvent.Type.StyleChange):
            with self._suppress_manual_scroll():
                self._refresh_header_formats()
                if self._active_key is not None:
                    self._apply_active_highlight()
