"""Вывод заметок только при явном --check-update, без переходов и загрузки ресурсов."""
from __future__ import annotations

import re
import sys

# Убираем также содержимое управляющих последовательностей (включая OSC 8/52),
# а не только ESC. Переносы строк и отступы в примерах кода сохраняем.
_CONTROLS = re.compile(
    r"(?:\x1b[\]P^_]|[\x90\x9d-\x9f])[^\x07\x1b\x9c\n]*(?:\x07|\x1b\\|\x9c)?"
    r"|(?:\x1b\[|\x9b)[0-?]*[ -/]*[@-~]"
    r"|[\x00-\x08\x0b-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]"
)
_LINK = re.compile(r"(!?)\[([^\[\]\n]*)\]\(((?:[^()\n]|\([^()\n]*\))*)\)")


def _link_label(match: re.Match) -> str:
    image, label, url = match.groups()
    if not image and url.startswith("https://"):
        return f"{label} ({url})"
    return label


def _plain(text: str) -> str:
    """В канал выводим обычный текст, не разбивая длинные имена и адреса."""
    lines = []
    fence = None
    for line in text.splitlines():
        marker = line.lstrip()[:3]
        if marker in ("```", "~~~") and fence in (None, marker):
            fence = None if fence else marker
            continue
        if not fence and not line.startswith(("    ", "\t")):
            line = re.sub(r"^#{1,6}\s+", "", line)
            if line.startswith("|") and line.endswith("|"):
                if re.fullmatch(r"\|(?:\s*:?-+:?\s*\|)+", line):
                    continue
                line = line[1:-1].strip().replace(" | ", "  │  ")
            elif line.startswith("> "):
                line = "│ " + line[2:]
            line = _LINK.sub(_link_label, line)
            line = re.sub(r"(?<!\w)(\*\*|__|`|\*|_)(\S(?:.*?\S)?)\1(?!\w)", r"\2", line)
        lines.append(line)
    return "\n".join(lines)


def print_notes(notes: str) -> None:
    text = _CONTROLS.sub("", notes.replace("\r\n", "\n").replace("\r", "\n")).strip("\n")
    if not text.strip():
        return
    print()
    if not sys.stdout.isatty():
        print(_plain(text))
        return
    try:
        from rich.console import Console
        from rich.markdown import Markdown, TableElement
        from rich.table import Table
    except ImportError:  # В минимальной установке воркера Rich не обязателен.
        print(_plain(text))
        return

    class WrappingTable(TableElement):
        def __rich_console__(self, console, options):
            for table in super().__rich_console__(console, options):
                if isinstance(table, Table):
                    for column in table.columns:
                        column.overflow = "fold"  # Не обрезать имя APK или URL многоточием.
                yield table

    class NotesMarkdown(Markdown):
        elements = {**Markdown.elements, "table_open": WrappingTable}

    md = NotesMarkdown(text, hyperlinks=False)
    for block in md.parsed:
        # Не просим Pygments загружать лексер по произвольному имени из релиза.
        if block.type == "html_block":
            block.type = "code_block"
        if block.type in ("fence", "code_block"):
            block.info = "text"
        show_url = False
        for token in block.children or ():
            # Парсер может раскрыть символьную ссылку в управляющий символ.
            token.content = _CONTROLS.sub("", token.content)
            if token.type == "text":
                # Небезопасные адреса CommonMark оставляет как обычный текст.
                token.content = _LINK.sub(_link_label, token.content)
            if token.type == "link_open":
                href = str(token.attrs.get("href", ""))
                show_url = href.startswith("https://") and not _CONTROLS.search(href)
            if token.type == "image" or (token.type in ("link_open", "link_close") and not show_url):
                token.type, token.tag, token.children = "text", "", None
    Console().print(md)
