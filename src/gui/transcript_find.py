"""Поиск в текущей стенограмме без правок текста и перемещения каретки."""
from bisect import bisect_left

from PyQt6.QtCore import QEvent, QPoint, QRegularExpression, Qt, QTimer
from PyQt6.QtGui import (
    QColor,
    QKeySequence,
    QShortcut,
    QTextCharFormat,
    QTextCursor,
    QTextDocument,
    QTextLayout,
)
from PyQt6.QtWidgets import QHBoxLayout, QLabel, QLineEdit, QPushButton, QTextEdit, QWidget

from .transcript_view import TranscriptView


class TranscriptFind(QWidget):
    def __init__(self, owner, scope, editors, tabs=None):
        super().__init__(scope)
        self.tabs = tabs
        self.editor = None
        self.hits = []
        self.index = 0
        self.pending_index = 0
        self.reveal = True
        self.marked = []
        self.button = QPushButton(scope)
        self.button.setObjectName("text_button")
        owner._bilingual(self.button.setText, "Найти", "Find")
        self.button.clicked.connect(self.open_search)
        shortcut = QShortcut(QKeySequence.StandardKey.Find, scope)
        shortcut.setContext(Qt.ShortcutContext.WidgetWithChildrenShortcut)
        shortcut.activated.connect(self.open_search)
        self.timer = QTimer(self, singleShot=True, interval=130)
        self.timer.timeout.connect(self.scan)
        row = QHBoxLayout(self)
        row.setContentsMargins(0, 0, 0, 0)
        row.setSpacing(owner._px(4))
        self.query = QLineEdit()
        self.query.setClearButtonEnabled(True)
        owner._bilingual(self.query.setPlaceholderText, "Поиск в тексте", "Find in text")
        self.query.textChanged.connect(self.schedule)
        self.query.installEventFilter(self)
        row.addWidget(self.query, 1)
        self.count = QLabel()
        row.addWidget(self.count)
        self.steps = []
        for title, ru, en, step in (("↑", "Предыдущее", "Previous match", -1),
                                    ("↓", "Следующее", "Next match", 1),
                                    ("×", "Закрыть поиск", "Close search", 0)):
            button = QPushButton(title)
            button.setObjectName("text_button")
            button.setFixedWidth(owner._px(32))
            owner._bilingual(button.setToolTip, ru, en)
            owner._bilingual(button.setAccessibleName, ru, en)
            if step:
                self.steps.append(button)
                button.clicked.connect(lambda _, delta=step: self.move_hit(delta))
            else:
                button.clicked.connect(self.dismiss)
            button.installEventFilter(self)
            row.addWidget(button)
        self.hide()
        self.editor = editors[0]
        for editor in editors:
            editor.textChanged.connect(self.document_changed)
            editor.verticalScrollBar().valueChanged.connect(self.refresh_visible)
            editor.viewport().installEventFilter(self)
        if tabs is not None:
            tabs.currentChanged.connect(self.dismiss)
            tabs.setCornerWidget(self.button)

    def eventFilter(self, obj, event):
        if event.type() == QEvent.Type.ShortcutOverride and event.key() == Qt.Key.Key_Escape and self.isAncestorOf(obj):
            event.accept()
            return True
        if event.type() == QEvent.Type.KeyPress and self.isAncestorOf(obj):
            if event.key() == Qt.Key.Key_Escape:
                self.dismiss()
                return True
            if event.key() in (Qt.Key.Key_Return, Qt.Key.Key_Enter):
                self.move_hit(-1 if event.modifiers() & Qt.KeyboardModifier.ShiftModifier else 1)
                return True
        if event.type() == QEvent.Type.Resize and self.hits and isinstance(self.editor, QTextEdit):
            self.refresh_visible()
        return super().eventFilter(obj, event)

    def open_search(self):
        if self.tabs is not None:
            self.editor = self.tabs.currentWidget()
        self.show()
        self.query.setFocus()
        self.query.selectAll()
        if not self.query.text():
            self.scan()

    def dismiss(self):
        if self.isHidden():
            return
        self.hide()
        self.query.clear()
        self.timer.stop()
        self.clear_hits()
        if self.tabs is None or self.editor is self.tabs.currentWidget():
            self.editor.setFocus()

    def document_changed(self):
        if not self.isHidden() and self.sender() is self.editor:
            if self.hits:
                self.pending_index = self.index
                self.reveal = False
                # Курсоры Qt следуют за правками. Не гасим подсветку между порциями Live.
                self.hits = []
            if not self.timer.isActive():
                self.timer.start()

    def schedule(self):
        self.pending_index = 0
        self.reveal = True
        self.clear_hits()
        self.count.clear()
        self.timer.start()

    def clear_hits(self):
        self.hits = []
        self.index = 0
        if isinstance(self.editor, QTextEdit):
            self.set_marks([])
        for label, block in self.marked:
            block.layout().clearFormats()
            block.document().markContentsDirty(block.position(), block.length())
            label.update()
        self.marked.clear()

    def scan(self):
        self.timer.stop()
        self.clear_hits()
        needle = self.query.text().strip()
        if needle:
            # Qt возвращает смещения UTF-16, как и QTextCursor, в том числе после эмодзи.
            regex = QRegularExpression(QRegularExpression.escape(needle),
                                       QRegularExpression.PatternOption.CaseInsensitiveOption)
            if isinstance(self.editor, QTextEdit):
                text = self.editor.toPlainText()
                if isinstance(self.editor, TranscriptView):
                    raw = text.encode('utf-16-le', errors='surrogatepass')
                    for start, end in self.editor.body_ranges():
                        body = raw[2 * start:2 * end].decode('utf-16-le', errors='surrogatepass')
                        self.collect(regex, body, start, None)
                else:
                    self.collect(regex, text, 0, None)
            else:
                for label in self.editor.widget().findChildren(QLabel, 'result_segment'):
                    document = label.findChild(QTextDocument)
                    if document is not None:
                        self.collect(regex, document.toPlainText(), 0, label)
        if self.hits:
            self.index = min(self.pending_index, len(self.hits) - 1)
        self.show_hit()

    def collect(self, regex, text, base, label):
        matches = regex.globalMatch(text)
        while matches.hasNext():
            match = matches.next()
            self.hits.append((base + match.capturedStart(), base + match.capturedEnd(), label))

    def move_hit(self, delta):
        updating = not self.reveal
        self.reveal = True
        if self.timer.isActive():
            self.scan()
            if not updating:
                return
        if self.hits:
            self.index = (self.index + delta) % len(self.hits)
            self.show_hit()

    def show_hit(self):
        for button in self.steps:
            button.setEnabled(bool(self.hits))
        self.count.setText(f'{self.index + bool(self.hits)} / {len(self.hits)}' if self.query.text().strip() else '')
        if not self.hits:
            return
        start, _, label = self.hits[self.index]
        if label is not None:
            self.paint_labels()
            return
        if not self.reveal:
            self.refresh_visible()
            return
        if isinstance(self.editor, TranscriptView):
            self.editor.pause_follow_for_search()
        cursor = QTextCursor(self.editor.document())
        cursor.setPosition(start)
        rect = self.editor.cursorRect(cursor)
        scroll = self.editor.verticalScrollBar()
        scroll.setValue(scroll.value() + rect.top() - self.editor.viewport().height() // 3)
        self.refresh_visible()

    def highlight(self, index):
        fmt = QTextCharFormat()
        fmt.setBackground(QColor('#ffad42' if index == self.index else '#fff1a1'))
        fmt.setForeground(QColor('#201a10'))
        return fmt

    def set_marks(self, marks):
        if isinstance(self.editor, TranscriptView):
            self.editor.set_search_marks(marks)
        else:
            self.editor.setExtraSelections(marks)

    def refresh_visible(self):
        if not self.hits or not isinstance(self.editor, QTextEdit):
            return
        # На длинной записи создаём QTextCursor только для видимой части.
        first = self.editor.cursorForPosition(QPoint(0, 0)).position()
        last = self.editor.cursorForPosition(self.editor.viewport().rect().bottomRight()).position()
        marks = []
        for i in range(max(0, bisect_left(self.hits, (first,)) - 1), len(self.hits)):
            start, end, _ = self.hits[i]
            if start > last:
                break
            mark = QTextEdit.ExtraSelection()
            cursor = QTextCursor(self.editor.document())
            cursor.setPosition(start)
            cursor.setPosition(end, QTextCursor.MoveMode.KeepAnchor)
            mark.cursor = cursor
            mark.format = self.highlight(i)
            marks.append(mark)
        self.set_marks(marks)

    def paint_labels(self):
        # В старых записях реплики — выделяемые QLabel. Форматируем только раскладку.
        groups = {}
        for i, (start, end, label) in enumerate(self.hits):
            doc = label.findChild(QTextDocument)
            block = doc.findBlock(start)
            fmt = QTextLayout.FormatRange()
            fmt.start = start - block.position()
            fmt.length = end - start
            fmt.format = self.highlight(i)
            groups.setdefault((label, block.position()), (block, []))[1].append(fmt)
        self.marked.clear()
        for (label, _), (block, formats) in groups.items():
            block.layout().setFormats(formats)
            block.document().markContentsDirty(block.position(), block.length())
            self.marked.append((label, block))
            label.update()
        start, _, label = self.hits[self.index]
        doc = label.findChild(QTextDocument)
        block = doc.findBlock(start)
        rect = doc.documentLayout().blockBoundingRect(block)
        line = block.layout().lineForTextPosition(start - block.position())
        y = rect.top() + (line.y() if line.isValid() else 0)
        self.editor.ensureVisible(0, label.mapTo(self.editor.widget(), QPoint(0, int(y))).y())
