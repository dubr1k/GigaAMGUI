"""Локальный просмотр Markdown из описания доступного обновления."""
from __future__ import annotations

import re
from math import ceil
from typing import cast

from PyQt6.QtCore import QByteArray, QEvent, Qt, QUrl
from PyQt6.QtGui import (
    QAbstractTextDocumentLayout,
    QColor,
    QDesktopServices,
    QFont,
    QPalette,
    QTextBlockFormat,
    QTextCharFormat,
    QTextCursor,
    QTextDocument,
    QTextFormat,
    QTextFrame,
    QTextFrameFormat,
    QTextLength,
    QTextTable,
)
from PyQt6.QtWidgets import QTextBrowser

_FEATURES = (QTextDocument.MarkdownFeature.MarkdownDialectGitHub
             | QTextDocument.MarkdownFeature.MarkdownNoHTML)
_KEEP = QTextCursor.MoveMode.KeepAnchor


def _https(url: QUrl) -> bool:
    return url.isValid() and url.scheme() == "https" and bool(url.host()) and not url.userInfo()


class UpdateNotes(QTextBrowser):
    def __init__(self, window):
        super().__init__()
        self._source = ""
        self._pane = window.settings_categories
        self._px = window._px
        self._colors = window._colors
        self.setOpenLinks(False)
        self.setOpenExternalLinks(False)
        self.anchorClicked.connect(self._activate_link)
        self.setTextInteractionFlags(self.textInteractionFlags() | Qt.TextInteractionFlag.TextSelectableByKeyboard)
        self.setStyleSheet(f"QTextBrowser {{ font-size: {window._pt_css(12)}pt; }}")
        self._pane.installEventFilter(self)
        self._doc = cast(QTextDocument, self.document())
        self._doc.setDocumentMargin(self._px(6))
        self._doc.setIndentWidth(self._px(28))
        layout = cast(QAbstractTextDocumentLayout, self._doc.documentLayout())
        layout.documentSizeChanged.connect(self._fit_height)
        self.hide()

    def loadResource(self, type, name):
        # Не передавать браузеру даже относительные пути и file://.
        return QByteArray()

    def _activate_link(self, url):
        if url.toString().startswith("#"):
            self.scrollToAnchor(url.fragment().casefold())
        elif _https(url):
            QDesktopServices.openUrl(url)

    def set_notes(self, source: str | None) -> None:
        if not source or source.isspace():
            source = ""
        if source == self._source:
            return  # Сохранить выделение и прокрутку при смене языка или статуса.
        self._source = source
        if source:
            self._format_document(parse=True)
            self.show()
            self.moveCursor(QTextCursor.MoveOperation.Start)
        else:
            self.hide()
            self.clear()

    def _fit_height(self, size):
        # До первого показа ширина документа ещё неизвестна. После переноса
        # строк занимаем не больше половины вкладки, оставляя место кнопкам.
        height = ceil(size.height()) + 2 * self.frameWidth()
        limit = max(self._px(200), self._pane.height() // 2)
        self.setFixedHeight(min(height, limit, self._px(500)))

    def eventFilter(self, a0, a1):
        if a0 is self._pane and self._source and a1 and a1.type() == QEvent.Type.Resize:
            self._fit_height(self._doc.size())
        return super().eventFilter(a0, a1)

    def changeEvent(self, e):
        super().changeEvent(e)
        if self._source and e and e.type() == QEvent.Type.StyleChange:
            self._format_document(parse=False)

    def _format_document(self, *, parse):
        doc = self._doc
        colors = self._colors()
        palette = self.palette()
        palette.setColor(QPalette.ColorRole.HighlightedText, QColor(colors["text"]))
        self.setPalette(palette)
        # Подменить картинки их подписями до первого расчёта размеров:
        # обработчик изображений Qt может сам обращаться к файловой системе.
        doc.setLayoutEnabled(False)
        try:
            if parse:
                doc.setMarkdown(self._source, _FEATURES)
                # В старых описаниях без разметки переводы строк значимы.
                if doc.isEmpty() or (doc.blockCount() == 1 and "\n" in self._source
                                     and doc.toPlainText() == " ".join(self._source.splitlines())):
                    doc.setPlainText(self._source)
            block = doc.begin()
            while block.isValid():
                self._format_block(block, colors)
                block = block.next()
            for frame in cast(QTextFrame, doc.rootFrame()).childFrames():
                if isinstance(frame, QTextTable):
                    self._format_table(frame, colors)
        finally:
            doc.setLayoutEnabled(True)

    def _format_block(self, block, colors):
        cursor = QTextCursor(block)
        fmt = block.blockFormat()
        heading = fmt.headingLevel()
        quote = fmt.intProperty(QTextFormat.Property.BlockQuoteLevel)
        code = fmt.hasProperty(QTextFormat.Property.BlockCodeLanguage)
        fmt.setLineHeight(120, QTextBlockFormat.LineHeightTypes.ProportionalHeight.value)
        if heading:
            fmt.setTopMargin(self._px(14) if block.position() else 0)
            fmt.setBottomMargin(self._px(6))
            anchor = re.sub(r"[^\w -]", "", block.text().strip().casefold()).replace(" ", "-")
            title = QTextCharFormat()
            title.setAnchor(True)
            title.setAnchorNames([anchor])
            cursor.movePosition(QTextCursor.MoveOperation.EndOfBlock, _KEEP)
            cursor.mergeCharFormat(title)
        if quote or code:
            fmt.setBackground(QColor(colors["progress_bg"]))
            fmt.setLeftMargin(self._px(16) * max(1, quote))
            fmt.setRightMargin(self._px(8))
            fmt.setNonBreakableLines(False)
        cursor.setBlockFormat(fmt)

        # Замены меняют позиции последующих фрагментов, поэтому идём с конца.
        spans = []
        it = block.begin()
        while not it.atEnd():
            fragment = it.fragment()
            char = fragment.charFormat()
            if code or char.fontFixedPitch() or char.isImageFormat() or char.anchorHref():
                spans.append((fragment.position(), fragment.length(), char))
            it += 1
        for start, length, char in reversed(spans):
            cursor.setPosition(start)
            cursor.setPosition(start + length, _KEEP)
            if char.isImageFormat():
                cursor.insertText(char.stringProperty(QTextFormat.Property.ImageAltText), QTextCharFormat())
                continue
            if code or char.fontFixedPitch():
                char.setFontFixedPitch(True)
                char.setFontStyleHint(QFont.StyleHint.Monospace)
                char.setFontPointSize(self.font().pointSizeF() * 0.94)
                char.setBackground(QColor(colors["progress_bg"]))
            href = char.anchorHref()
            if href:
                if href.startswith("#") or _https(QUrl(href)):
                    char.setForeground(QColor(colors["btn_hover_text"]))
                    char.setFontUnderline(True)
                else:
                    char.setAnchor(False)
                    char.clearProperty(QTextFormat.Property.AnchorHref)
                    char.clearForeground()
            cursor.setCharFormat(char)

    def _format_table(self, table, colors):
        fmt = table.format()
        fmt.setWidth(QTextLength(QTextLength.Type.PercentageLength, 100))
        fmt.setCellPadding(self._px(7))
        fmt.setBorderCollapse(True)
        fmt.setBorderStyle(QTextFrameFormat.BorderStyle.BorderStyle_Solid)
        fmt.setBorder(self._px(1))
        fmt.setBorderBrush(QColor(colors["btn_border"]))
        fmt.setHeaderRowCount(1)
        table.setFormat(fmt)
        header = QTextCharFormat()
        header.setFontWeight(QFont.Weight.Bold)
        for column in range(table.columns()):
            cell = table.cellAt(0, column)
            style = cell.format()
            style.setBackground(QColor(colors["progress_bg"]))
            cell.setFormat(style)
            cursor = cell.firstCursorPosition()
            cursor.setPosition(cell.lastCursorPosition().position(), _KEEP)
            cursor.mergeCharFormat(header)
