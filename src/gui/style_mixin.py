"""Примитивы оформления: палитра цветов, масштаб UI, шрифты, метрики для окна.

Mixin: методы работают со `self` главного окна. Поведение сохранено 1:1.
"""
from __future__ import annotations

import os
import sys

from PyQt6.QtCore import Qt
from PyQt6.QtGui import QColor, QFont, QFontDatabase, QFontMetrics
from PyQt6.QtWidgets import QApplication, QColorDialog, QLabel

_MIN_UI_SCALE = 0.85
_MAX_UI_SCALE = 1.75
# The UI scale follows the system font so that users who enlarge it get a
# larger window. Default fonts differ per platform (macOS 13 pt, Windows 9 pt
# Segoe UI, most Linux desktops 10 pt), so each platform needs its own
# baseline; with a single 12 pt baseline Windows collapsed to the minimum
# scale and text shrank while card metrics did not (#54). The design was tuned
# on macOS, so every baseline maps the platform default to ≈1.05–1.08.
_PLATFORM_BASE_FONT_PT = {"darwin": 12.0, "win32": 8.5}
_FALLBACK_BASE_FONT_PT = 9.5


def font_scale_for(font_pt: float, platform: str | None = None) -> float:
    base = _PLATFORM_BASE_FONT_PT.get(platform or sys.platform, _FALLBACK_BASE_FONT_PT)
    if font_pt <= 0:
        font_pt = base
    return max(_MIN_UI_SCALE, min(_MAX_UI_SCALE, font_pt / base))


def _read_ui_scale() -> float:
    raw_value = os.getenv("GIGAAM_UI_SCALE", "1").strip().replace(",", ".")
    try:
        scale = float(raw_value)
    except ValueError:
        scale = 1.0
    return max(_MIN_UI_SCALE, min(_MAX_UI_SCALE, scale))


def _format_css_number(value: float) -> str:
    return f"{value:.2f}".rstrip("0").rstrip(".")


# Светлая палитра 2.0. Раньше _LIGHT 1.6 лежал в app_qt, а _colors() целиком
# переписывал его этими значениями — в том числе иконку кнопки темы на «☀»,
# так что в обеих темах кнопка показывала солнце. Иконка — тема, на которую
# кнопка переключит.
LIGHT_PALETTE = {
    "bg": "#F6F8FB", "bg_card": "#FFFFFF", "border": "#E5E9EF",
    "text": "#0D0D0D", "text_sub": "#344054", "text_mute": "#98A2B3",
    "text_mute2": "#667085", "btn_bg": "#FFFFFF", "btn_border": "#DDE3EA",
    "btn_text": "#0D0D0D", "btn_hover_bg": "#EAF4FF", "btn_hover_border": "#0A84FF",
    "btn_hover_text": "#006FD6", "accent": "#0A84FF", "accent2": "#0077ED",
    "accent3": "#006FD6", "accent_dis": "#EAF4FF", "clear_bg": "#F8FAFC",
    "clear_text": "#667085", "clear_border": "#E5E9EF", "clear_hover_bg": "#FFF1F2",
    "clear_hover_border": "#FECACA", "clear_hover_text": "#EF4444", "input_bg": "#FFFFFF",
    "input_sel": "#CFE8FF", "input_dis": "#F8FAFC", "input_dis_text": "#B8C0CC",
    "progress_bg": "#E8EEF5", "progress_chunk": "#0A84FF", "progress_chunk2": "#0A84FF",
    "tab_bg": "#F8FAFC", "tab_text": "#667085", "tab_sel_bg": "#EAF4FF",
    "tab_sel_text": "#006FD6", "tab_accent": "#0A84FF", "tab_hover": "#F0F7FF",
    "scroll_bg": "transparent", "scroll_handle": "#CBD5E1", "scroll_handle_hover": "#98A2B3",
    # Текстовый полумесяц есть и в DejaVu Sans без установленного шрифта emoji.
    "status_bg": "#FFFFFF", "status_text": "#667085", "theme_btn": "\u263e",
}

DARK_PALETTE = {
    "bg": "#1e1e21", "bg_card": "#2d2d30", "border": "#3e3e42",
    "text": "#e8e8e8", "text_sub": "#c8c8c8", "text_mute": "#6b6b6b",
    "text_mute2": "#888888", "btn_bg": "#3a3a3d", "btn_border": "#4a4a4e",
    "btn_text": "#d0d0d0", "btn_hover_bg": "#45455a", "btn_hover_border": "#5b7ee5",
    "btn_hover_text": "#a8c4ff", "accent": "#4f7de8", "accent2": "#3a6ad4",
    "accent3": "#2c57be", "accent_dis": "#2c3f6b", "clear_bg": "#35353a",
    "clear_text": "#888888", "clear_border": "#3e3e44", "clear_hover_bg": "#4a2020",
    "clear_hover_border": "#8b3a3a", "clear_hover_text": "#e05050", "input_bg": "#252528",
    "input_sel": "#1a3a6b", "input_dis": "#222225", "input_dis_text": "#555558",
    "progress_bg": "#303035", "progress_chunk": "#4f7de8", "progress_chunk2": "#3a6ad4",
    "tab_bg": "#2a2a2d", "tab_text": "#909090", "tab_sel_bg": "#1e1e21",
    "tab_sel_text": "#e8e8e8", "tab_accent": "#4f7de8", "tab_hover": "#333338",
    "scroll_bg": "#252528", "scroll_handle": "#4a4a50", "scroll_handle_hover": "#6a6a72",
    "status_bg": "#252528", "status_text": "#c0c0c0", "theme_btn": "☀️",
}


def _mix_colors(color1: str, color2: str, ratio: float) -> str:
    ratio = max(0.0, min(1.0, ratio))
    c1 = QColor(color1)
    c2 = QColor(color2)
    r = round(c1.red() * (1.0 - ratio) + c2.red() * ratio)
    g = round(c1.green() * (1.0 - ratio) + c2.green() * ratio)
    b = round(c1.blue() * (1.0 - ratio) + c2.blue() * ratio)
    return QColor(r, g, b).name()


class StyleMixin:
    _LIGHT = LIGHT_PALETTE
    _DARK = DARK_PALETTE

    def _colors(self):
        base = dict(self._DARK if self._theme == "dark" else self._LIGHT)
        accent = str(self.user_settings.get_value("accent_color", "") or "").strip()
        if not accent:
            return base
        accent_color = QColor(accent)
        if not accent_color.isValid():
            return base

        accent = accent_color.name()
        base["accent"] = accent
        base["accent2"] = accent_color.darker(112 if self._theme == "light" else 118).name()
        base["accent3"] = accent_color.darker(128 if self._theme == "light" else 138).name()
        base["accent_dis"] = _mix_colors(accent, "#ffffff" if self._theme == "light" else base["bg"], 0.58)
        base["btn_hover_border"] = accent
        base["btn_hover_text"] = _mix_colors(accent, "#000000" if self._theme == "light" else "#ffffff", 0.18)
        base["progress_chunk"] = accent
        base["progress_chunk2"] = base["accent2"]
        base["tab_accent"] = accent
        base["input_sel"] = _mix_colors(accent, "#ffffff" if self._theme == "light" else "#000000", 0.72 if self._theme == "light" else 0.55)
        return base

    def _effective_ui_scale(self) -> float:
        app = QApplication.instance()
        font_pt = app.font().pointSizeF() if app else 0.0
        ui_scale = font_scale_for(font_pt) * _read_ui_scale()
        return round(max(_MIN_UI_SCALE, min(_MAX_UI_SCALE, ui_scale)), 4)

    def _px(self, value: int | float) -> int:
        return max(1, int(round(value * self._ui_scale)))

    def _pt(self, value: int | float) -> float:
        return round(value * self._ui_scale, 2)

    def _pt_css(self, value: int | float) -> str:
        return _format_css_number(self._pt(value))

    def _transparent_label_style(
        self,
        color: str,
        font_pt: int | float | None = None,
        font_weight: str | None = None,
    ) -> str:
        parts = ["background: transparent", f"color: {color}"]
        if font_pt is not None:
            parts.append(f"font-size: {self._pt_css(font_pt)}pt")
        if font_weight:
            parts.append(f"font-weight: {font_weight}")
        return "; ".join(parts) + ";"

    def _font(self, point_size: int | float, weight: QFont.Weight = QFont.Weight.Normal, fixed: bool = False) -> QFont:
        font_kind = QFontDatabase.SystemFont.FixedFont if fixed else QFontDatabase.SystemFont.GeneralFont
        font = QFontDatabase.systemFont(font_kind)
        font.setPointSizeF(self._pt(point_size))
        font.setWeight(weight)
        return font

    def _tab_min_width(self, labels: tuple[str, ...]) -> int:
        metrics = QFontMetrics(self._font(11, QFont.Weight.Bold))
        text_width = max(metrics.horizontalAdvance(label) for label in labels)
        return text_width + self._px(36)

    def _label_column_width(self, labels: tuple[str, ...], extra: int = 6) -> int:
        """Ширина колонки, достаточная для самого длинного лейбла из набора.

        Используется, чтобы поля формы (значения справа от лейблов) всегда
        начинались с одной и той же координаты X, даже если тексты лейблов
        разной длины ("Провайдер:", "Модель:", "API URL:" и т.д.).
        """
        metrics = QFontMetrics(self._font(10))
        text_width = max(metrics.horizontalAdvance(label) for label in labels)
        return text_width + self._px(extra)

    def _form_label(self, text: str, column_width: int) -> QLabel:
        lbl = QLabel(text)
        lbl.setFixedWidth(column_width)
        lbl.setAlignment(Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
        return lbl

    def _toggle_theme(self):
        self._theme = "dark" if self._theme == "light" else "light"
        self.user_settings.settings["theme"] = self._theme
        self.user_settings._save_settings()
        self._apply_theme()

    def _choose_accent_color(self):
        current = QColor(self._colors()["accent"])
        title = self._t("Выберите акцентный цвет", "Choose accent color")
        color = QColorDialog.getColor(current, self, title)
        if not color.isValid():
            return
        self.user_settings.set_value("accent_color", color.name())
        self._apply_theme()
        self._set_status(self._t("Акцентный цвет изменён", "Accent color changed"))

    def _reset_accent_color(self):
        if "accent_color" not in self.user_settings.settings:
            return
        self.user_settings.settings.pop("accent_color", None)
        self.user_settings._save_settings()
        self._apply_theme()
        self._set_status(self._t("Акцентный цвет сброшен", "Accent color reset"))
