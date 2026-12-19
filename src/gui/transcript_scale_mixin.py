"""Масштаб текста расшифровки (Result и Live) с сохранением позиции чтения.

Настройка `transcript_scale_percent` (85..200%, по умолчанию 100%) масштабирует
только текст расшифровки относительно системного/прикладного шрифта и не
затрагивает остальной интерфейс или экспорты. Доступна через кнопку «Аа» / «Aa»
на экране результата и на вкладке Live, а также через сочетания клавиш
увеличения, уменьшения и сброса (Ctrl/Cmd + +, -, 0).

Mixin: методы работают со `self` главного окна.
"""
from __future__ import annotations

from PyQt6.QtCore import QPoint, Qt
from PyQt6.QtGui import QAction, QActionGroup, QKeySequence, QShortcut
from PyQt6.QtWidgets import QLabel, QMenu, QPushButton

from .style_mixin import _format_css_number

TRANSCRIPT_SCALE_STEPS: tuple[int, ...] = (85, 100, 115, 125, 150, 175, 200)
DEFAULT_TRANSCRIPT_SCALE_PERCENT: int = 100
TRANSCRIPT_SCALE_SETTING_KEY: str = "transcript_scale_percent"
_TRANSCRIPT_BASE_FONT_PT: float = 10.0


def normalize_transcript_scale(value: object) -> int:
    """Привести значение настройки к ближайшему допустимому шагу (85..200)."""
    if isinstance(value, bool) or value is None:
        return DEFAULT_TRANSCRIPT_SCALE_PERCENT
    try:
        numeric = int(round(float(value)))
    except (TypeError, ValueError):
        return DEFAULT_TRANSCRIPT_SCALE_PERCENT
    return min(TRANSCRIPT_SCALE_STEPS, key=lambda step: (abs(step - numeric), step))


def step_transcript_scale(current: int, delta: int) -> int:
    """Сдвинуть масштаб на `delta` шагов по шкале `TRANSCRIPT_SCALE_STEPS`."""
    normalized = normalize_transcript_scale(current)
    index = TRANSCRIPT_SCALE_STEPS.index(normalized)
    target = max(0, min(len(TRANSCRIPT_SCALE_STEPS) - 1, index + delta))
    return TRANSCRIPT_SCALE_STEPS[target]


def _deduplicate_sequences(sequences: list[QKeySequence]) -> list[QKeySequence]:
    seen: set[str] = set()
    result: list[QKeySequence] = []
    for sequence in sequences:
        key = sequence.toString()
        if key and key not in seen:
            seen.add(key)
            result.append(sequence)
    return result


class TranscriptScaleMixin:
    def _init_transcript_scale_state(self) -> None:
        raw = self.user_settings.get_value(
            TRANSCRIPT_SCALE_SETTING_KEY,
            DEFAULT_TRANSCRIPT_SCALE_PERCENT,
        )
        self._transcript_scale_percent: int = normalize_transcript_scale(raw)
        self._transcript_scale_controls: list[dict] = []
        self._transcript_scale_shortcuts: list[QShortcut] = []

    def _transcript_font_pt(self, base_pt: float = _TRANSCRIPT_BASE_FONT_PT) -> float:
        """Кегль текста расшифровки в пунктах относительно системного шрифта."""
        return round(self._pt(base_pt) * (self._transcript_scale_percent / 100.0), 2)

    def _create_transcript_scale_button(self, object_name: str) -> QPushButton:
        """Кнопка «Аа» / «Aa» с меню выбора масштаба 85..200% и сбросом на 100%."""
        button = QPushButton()
        button.setObjectName(object_name)
        button.setFixedHeight(self._px(28))

        menu = QMenu(button)
        group = QActionGroup(menu)
        group.setExclusive(True)
        step_actions: dict[int, QAction] = {}
        for step in TRANSCRIPT_SCALE_STEPS:
            action = QAction(f"{step}%", menu)
            action.setCheckable(True)
            action.setData(step)
            action.triggered.connect(
                lambda _checked=False, value=step: self._set_transcript_scale(value)
            )
            group.addAction(action)
            menu.addAction(action)
            step_actions[step] = action

        menu.addSeparator()
        reset_action = QAction(menu)
        reset_action.setData("reset")
        reset_action.triggered.connect(lambda _checked=False: self._reset_transcript_scale())
        menu.addAction(reset_action)

        button.setMenu(menu)
        entry = {
            "button": button,
            "menu": menu,
            "step_actions": step_actions,
            "reset_action": reset_action,
        }
        self._transcript_scale_controls.append(entry)
        self._sync_transcript_scale_controls()
        return button

    def _install_transcript_scale_shortcuts(self) -> None:
        """Горячие клавиши масштаба (+, -, 0), активные на Результате и в Live."""
        zoom_in = QShortcut(self)
        zoom_in.setKeys(
            _deduplicate_sequences([
                *QKeySequence.keyBindings(QKeySequence.StandardKey.ZoomIn),
                QKeySequence("Ctrl++"),
                QKeySequence("Ctrl+="),
                QKeySequence("Ctrl+Shift++"),
                QKeySequence("Ctrl+Shift+="),
            ])
        )
        zoom_in.setContext(Qt.ShortcutContext.WindowShortcut)
        zoom_in.activated.connect(self._on_transcript_zoom_in_shortcut)

        zoom_out = QShortcut(self)
        zoom_out.setKeys(
            _deduplicate_sequences([
                *QKeySequence.keyBindings(QKeySequence.StandardKey.ZoomOut),
                QKeySequence("Ctrl+-"),
                QKeySequence("Ctrl+_"),
            ])
        )
        zoom_out.setContext(Qt.ShortcutContext.WindowShortcut)
        zoom_out.activated.connect(self._on_transcript_zoom_out_shortcut)

        zoom_reset = QShortcut(self)
        zoom_reset.setKeys([QKeySequence("Ctrl+0")])
        zoom_reset.setContext(Qt.ShortcutContext.WindowShortcut)
        zoom_reset.activated.connect(self._on_transcript_zoom_reset_shortcut)

        self._transcript_scale_shortcuts = [zoom_in, zoom_out, zoom_reset]
        if hasattr(self, "tabs"):
            self.tabs.currentChanged.connect(self._sync_transcript_scale_shortcuts)
        if hasattr(self, "processing_stack"):
            self.processing_stack.currentChanged.connect(self._sync_transcript_scale_shortcuts)
        self._sync_transcript_scale_shortcuts()

    def _is_transcript_scale_context_active(self) -> bool:
        """Масштаб по клавиатуре работает только на странице результата и вкладке Live."""
        if not hasattr(self, "tabs") or not hasattr(self, "_tab_pages"):
            return False
        current_tab = self.tabs.currentWidget()
        if current_tab is self._tab_pages.get("live"):
            return True
        if (
            current_tab is self._tab_pages.get("processing")
            and hasattr(self, "processing_stack")
            and self.processing_stack.currentWidget() is getattr(self, "_processing_result_page", None)
        ):
            return True
        return False

    def _sync_transcript_scale_shortcuts(self, *_args) -> None:
        active = self._is_transcript_scale_context_active()
        for shortcut in getattr(self, "_transcript_scale_shortcuts", []):
            shortcut.setEnabled(active)

    def _on_transcript_zoom_in_shortcut(self) -> None:
        if self._is_transcript_scale_context_active():
            self._zoom_transcript_in()

    def _on_transcript_zoom_out_shortcut(self) -> None:
        if self._is_transcript_scale_context_active():
            self._zoom_transcript_out()

    def _on_transcript_zoom_reset_shortcut(self) -> None:
        if self._is_transcript_scale_context_active():
            self._reset_transcript_scale()

    def _zoom_transcript_in(self) -> int:
        return self._set_transcript_scale(step_transcript_scale(self._transcript_scale_percent, +1))

    def _zoom_transcript_out(self) -> int:
        return self._set_transcript_scale(step_transcript_scale(self._transcript_scale_percent, -1))

    def _reset_transcript_scale(self) -> int:
        return self._set_transcript_scale(DEFAULT_TRANSCRIPT_SCALE_PERCENT)

    def _set_transcript_scale(self, percent: object, *, persist: bool = True) -> int:
        normalized = normalize_transcript_scale(percent)
        self._transcript_scale_percent = normalized
        if persist:
            self.user_settings.set_value(TRANSCRIPT_SCALE_SETTING_KEY, normalized)
        self._apply_transcript_scale(preserve_scroll=True)
        self._sync_transcript_scale_controls()
        return normalized

    def _apply_transcript_scale(self, *, preserve_scroll: bool = True) -> None:
        pt = self._transcript_font_pt()
        pt_css = _format_css_number(pt)
        self._apply_result_transcript_scale(pt, pt_css, preserve_scroll=preserve_scroll)
        self._apply_live_transcript_scale(pt, pt_css, preserve_scroll=preserve_scroll)

    def _apply_result_transcript_scale(
        self, pt: float, pt_css: str, *, preserve_scroll: bool
    ) -> None:
        view = getattr(self, "result_transcript_view", None)
        if view is not None:
            view.apply_font_scale(
                pt,
                pt_css,
                base_font=self._font(_TRANSCRIPT_BASE_FONT_PT),
                preserve_scroll=preserve_scroll,
            )
        container = getattr(self, "result_transcript", None)
        scroll = getattr(self, "_result_transcript_scroll", None)
        if container is None or scroll is None:
            return
        anchor = self._capture_result_scroll_anchor() if preserve_scroll else None
        container.setStyleSheet(f"QLabel#result_segment {{ font-size: {pt_css}pt; }}")
        container.ensurePolished()
        labels = [
            label
            for label in container.findChildren(QLabel)
            if label.objectName() == "result_segment"
        ]
        for label in labels:
            label.ensurePolished()
            label.updateGeometry()
        layout = getattr(self, "result_transcript_layout", None)
        if layout is not None:
            layout.invalidate()
            layout.activate()
            vp_width = scroll.viewport().width()
            vp_height = scroll.viewport().height()
            if scroll.isVisible() and vp_width > 0:
                content_height = layout.totalHeightForWidth(vp_width)
                if content_height <= 0:
                    content_height = layout.sizeHint().height()
                container.resize(vp_width, max(vp_height, content_height))
                layout.activate()
                scroll.verticalScrollBar().setRange(0, max(0, container.height() - vp_height))
        if anchor is not None:
            self._restore_result_scroll_anchor(anchor)

    def _capture_result_scroll_anchor(self) -> dict | None:
        container = getattr(self, "result_transcript", None)
        scroll = getattr(self, "_result_transcript_scroll", None)
        if container is None or scroll is None:
            return None
        scrollbar = scroll.verticalScrollBar()
        old_value = scrollbar.value()
        old_max = scrollbar.maximum()
        if old_value <= 0 or old_max <= 0:
            return {"kind": "top"}
        labels = [
            label
            for label in container.findChildren(QLabel)
            if label.objectName() == "result_segment"
        ]
        if len(labels) > 1:
            for label in labels:
                top = label.mapTo(container, QPoint(0, 0)).y()
                height = max(1, label.height())
                if top + height > old_value:
                    if old_value >= top:
                        ratio = max(0.0, min(1.0, (old_value - top) / height))
                        return {"kind": "widget", "widget": label, "ratio": ratio, "gap": 0}
                    return {"kind": "widget", "widget": label, "ratio": 0.0, "gap": top - old_value}
        return {"kind": "ratio", "ratio": max(0.0, min(1.0, old_value / old_max))}

    def _restore_result_scroll_anchor(self, anchor: dict) -> None:
        container = getattr(self, "result_transcript", None)
        scroll = getattr(self, "_result_transcript_scroll", None)
        if container is None or scroll is None:
            return
        scrollbar = scroll.verticalScrollBar()
        kind = anchor.get("kind")
        if kind == "top":
            scrollbar.setValue(0)
            return
        if kind == "widget":
            widget = anchor["widget"]
            if widget.parent() is not None:
                top = widget.mapTo(container, QPoint(0, 0)).y()
                height = max(1, widget.height())
                gap = anchor.get("gap", 0)
                if gap > 0:
                    target = max(0, top - gap)
                else:
                    target = round(top + anchor.get("ratio", 0.0) * height)
                scrollbar.setValue(max(0, min(scrollbar.maximum(), target)))
                return
        ratio = anchor.get("ratio", 0.0)
        scrollbar.setValue(max(0, min(scrollbar.maximum(), round(ratio * scrollbar.maximum()))))

    def _apply_live_transcript_scale(
        self, pt: float, pt_css: str, *, preserve_scroll: bool
    ) -> None:
        editor = getattr(self, "live_transcript", None)
        if editor is None:
            return
        anchor = self._capture_live_scroll_anchor() if preserve_scroll else None
        font = self._font(_TRANSCRIPT_BASE_FONT_PT * (self._transcript_scale_percent / 100.0), fixed=True)
        font.setPointSizeF(pt)
        editor.setFont(font)
        editor.setStyleSheet(f"QTextEdit#live_transcript_display {{ font-size: {pt_css}pt; }}")
        editor.ensurePolished()
        vp_width = editor.viewport().width()
        if editor.isVisible() and vp_width > 0:
            editor.document().setTextWidth(vp_width)
        if anchor is not None:
            self._restore_live_scroll_anchor(anchor)

    def _capture_live_scroll_anchor(self) -> dict | None:
        editor = getattr(self, "live_transcript", None)
        if editor is None:
            return None
        scrollbar = editor.verticalScrollBar()
        old_value = scrollbar.value()
        old_max = scrollbar.maximum()
        if old_value <= 0 or old_max <= 0:
            return {"kind": "top"}
        cursor = editor.cursorForPosition(QPoint(0, 0))
        block_number = cursor.blockNumber()
        doc = editor.document()
        block = doc.findBlockByNumber(block_number)
        if block.isValid():
            rect = doc.documentLayout().blockBoundingRect(block)
            if rect.height() > 0:
                ratio = max(0.0, min(1.0, (old_value - rect.top()) / rect.height()))
                return {"kind": "block", "block": block_number, "ratio": ratio}
        return {"kind": "ratio", "ratio": max(0.0, min(1.0, old_value / old_max))}

    def _restore_live_scroll_anchor(self, anchor: dict) -> None:
        editor = getattr(self, "live_transcript", None)
        if editor is None:
            return
        scrollbar = editor.verticalScrollBar()
        kind = anchor.get("kind")
        if kind == "top":
            scrollbar.setValue(0)
            return
        if kind == "block":
            doc = editor.document()
            block = doc.findBlockByNumber(anchor["block"])
            if block.isValid():
                rect = doc.documentLayout().blockBoundingRect(block)
                target = round(rect.top() + anchor.get("ratio", 0.0) * rect.height())
                scrollbar.setValue(max(0, min(scrollbar.maximum(), target)))
                return
        ratio = anchor.get("ratio", 0.0)
        scrollbar.setValue(max(0, min(scrollbar.maximum(), round(ratio * scrollbar.maximum()))))

    def _sync_transcript_scale_controls(self) -> None:
        scale = getattr(self, "_transcript_scale_percent", DEFAULT_TRANSCRIPT_SCALE_PERCENT)
        is_ru = getattr(self, "_lang", "ru") == "ru"
        caption = "Аа" if is_ru else "Aa"
        tooltip = (
            f"Размер текста расшифровки ({scale}%)"
            if is_ru
            else f"Transcript text size ({scale}%)"
        )
        reset_label = "Сбросить (100%)" if is_ru else "Reset (100%)"
        for entry in getattr(self, "_transcript_scale_controls", []):
            button = entry["button"]
            button.setText(caption)
            button.setToolTip(tooltip)
            button.setAccessibleName(tooltip)
            entry["reset_action"].setText(reset_label)
            for step, action in entry["step_actions"].items():
                action.setChecked(step == scale)

    def _retranslate_transcript_scale(self, _is_ru: bool) -> None:
        self._sync_transcript_scale_controls()
