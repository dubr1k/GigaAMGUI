"""Короткие фоновые операции с отдельным окружением кэшей и модели."""
from __future__ import annotations

import multiprocessing
import os

from PyQt6.QtCore import QObject, QTimer, pyqtSignal

from src.maintenance import serve_pipe


class MaintenanceTask(QObject):
    progress = pyqtSignal(dict)
    result = pyqtSignal(dict)
    error = pyqtSignal(str)

    def __init__(self, parent):
        super().__init__(parent)
        self.command = ""
        self._process = None
        self._reader = None
        self._reply = None
        self._timer = QTimer(self)
        self._timer.timeout.connect(self._poll)

    def start(self, request: dict) -> None:
        if self.command:
            return
        self.command = request["command"]
        self._reply = None
        try:
            ctx = multiprocessing.get_context("spawn")
            self._reader, writer = ctx.Pipe(duplex=False)
            try:
                self._process = ctx.Process(target=serve_pipe, args=(writer, request, os.getpid()))
                self._process.start()
            finally:
                writer.close()
            self._timer.start(80)
        except Exception as exc:
            self._finish({"type": "error", "message": str(exc)})

    def _poll(self) -> None:
        # Сначала проверяем завершение. Если процесс выйдет во время чтения,
        # следующий тик всё равно успеет забрать всё до EOF.
        exited = self._process.exitcode is not None
        try:
            while self._reader.poll():
                event = self._reader.recv()
                if event["type"] == "progress":
                    self.progress.emit(event)
                else:
                    self._reply = event
        except (OSError, EOFError):
            pass
        if exited:
            self._finish(self._reply or {"type": "error", "message": "Процесс прерван / Process interrupted"})

    def _finish(self, reply):
        self._timer.stop()
        self.command = ""
        if self._reader:
            self._reader.close()
        if self._process and self._process.pid is not None:
            self._process.join(timeout=0)
            if not self._process.is_alive():
                self._process.close()
        self._process = self._reader = None
        if reply.get("type") == "result":
            self.result.emit(reply["data"])
        else:
            self.error.emit(reply.get("message", "Ошибка / Error"))

    def cancel(self) -> None:
        if self.command and self.command != "update_install":
            if self._process and self._process.is_alive():
                self._process.terminate()
            self._reply = {"type": "error", "message": "Отменено / Cancelled"}
            self._finish(self._reply)
