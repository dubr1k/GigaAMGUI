"""Обновление приложения и ручная загрузка весов в настройках PyQt."""
from __future__ import annotations

import os
from datetime import datetime

from PyQt6.QtCore import QSignalBlocker, Qt, QTimer, QUrl
from PyQt6.QtGui import QDesktopServices
from PyQt6.QtWidgets import (
    QComboBox,
    QFileDialog,
    QGroupBox,
    QHBoxLayout,
    QLabel,
    QMessageBox,
    QPushButton,
    QVBoxLayout,
)

from src import __version__
from src.core.asr.models import ASR_MODELS, TINYASR_MODEL
from src.services.updates.catalog import RELEASES

from .maintenance_task import MaintenanceTask
from .update_notes import UpdateNotes


def _plain_label():
    label = QLabel()
    label.setTextFormat(Qt.TextFormat.PlainText)
    label.setWordWrap(True)
    label.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
    return label


def _bytes(size):
    return f"{size / 1e9:.2f} GB" if size >= 1e9 else f"{size / 1e6:.1f} MB"


class MaintenanceMixin:
    def _init_maintenance(self):
        self._update_state = {}
        self._library_state = {}
        self._pending_directory = ""
        self._update_task = MaintenanceTask(self)
        self._library_task = MaintenanceTask(self)
        self._update_task.result.connect(self._update_result)
        self._update_task.error.connect(self._update_error)
        self._update_task.progress.connect(self._update_progress)
        self._library_task.result.connect(self._library_result)
        self._library_task.error.connect(self._library_error)
        self._library_task.progress.connect(self._library_progress)
        self._update_error_text = self._library_error_text = ""
        self._update_command = ""
        self._update_automatic = self._prepared_update = self._install_failed = False
        self._notified_version = ""
        self._update_timer = QTimer(self)
        self._update_timer.timeout.connect(self._check_automatically)

    def _maintenance_button(self, layout, ru, en, slot):
        button = QPushButton()
        self._bilingual(button.setText, ru, en)
        button.clicked.connect(slot)
        layout.addWidget(button)
        return button

    def _update_controls(self, layout):
        group = QGroupBox()
        self._bilingual(group.setTitle, "Обновления приложения", "Application Updates")
        self.update_box = group
        box = QVBoxLayout(group)
        box.setSpacing(self._px(8))
        version = QHBoxLayout()
        label = _plain_label()
        self._bilingual(label.setText, f"Версия {__version__} · Автопроверка раз в сутки через GitHub Releases",
                        f"Version {__version__} · Automatic checks once a day via GitHub Releases")
        version.addWidget(label, 1)
        button = self._maintenance_button
        button(version, "Выпуски на GitHub", "GitHub Releases", lambda: QDesktopServices.openUrl(QUrl(RELEASES)))
        box.addLayout(version)
        self.update_mode_combo = QComboBox()
        self.update_mode_combo.activated.connect(self._change_update_mode)
        box.addWidget(self.update_mode_combo)
        status = QHBoxLayout()
        self.update_status_label = _plain_label()
        status.addWidget(self.update_status_label, 1)
        self.update_check_button = button(status, "Проверить обновления", "Check for Updates", self._check_update)
        box.addLayout(status)
        row = QHBoxLayout()
        self.update_download_button = button(row, "Скачать", "Download", self._download_update)
        self.update_install_button = button(row, "Установить и перезапустить", "Install and Relaunch", self._install_update)
        self.update_skip_button = button(row, "Пропустить версию", "Skip Version", lambda: self._run_update("update_skip"))
        self.update_cancel_button = button(row, "Отмена", "Cancel", self._update_task.cancel)
        row.addStretch()
        box.addLayout(row)
        self.update_notes = UpdateNotes(self)
        self._bilingual(self.update_notes.setAccessibleName, "Что нового", "Release notes")
        box.addWidget(self.update_notes)
        layout.addWidget(group)

    def _start_update_service(self):
        self._update_timer.start(3600_000)
        self.settings_categories.currentChanged.connect(self._load_visible_library)
        self.tabs.currentChanged.connect(self._load_visible_library)
        self._load_visible_library()
        self._run_update("update_status")

    def _load_visible_library(self):
        if self.tabs.currentWidget() is self._tab_pages["settings"] and self.settings_categories.currentIndex() == 1:
            self._refresh_library()

    def _check_automatically(self):
        if self._update_state.get("mode") != "manual" and not self._busy_items() and not self._update_task.command:
            self._run_update("update_check", automatic=True)

    def _check_update(self):
        self._run_update("update_check")

    def _show_maintenance(self, models=False):
        if models:
            self._show_tab("settings")
            self.settings_categories.setCurrentIndex(1)
            self.settings_categories.currentWidget().ensureWidgetVisible(self.library_box)
            self._refresh_library()
        else:
            self._go_to_updates()
            self._check_update()

    def _change_update_mode(self):
        self._run_update("update_mode", mode=self.update_mode_combo.currentData())

    def _download_update(self):
        self._run_update("update_download")

    def _install_update(self):
        if self._busy_items():
            QMessageBox.information(self, self._t("Обновления", "Updates"),
                                    self._t("Дождитесь завершения активных задач.", "Wait for active tasks to finish."))
            return
        if self._update_task.command:
            return
        self.setEnabled(False)
        self._run_update("update_install")

    def _try_update_on_quit(self) -> bool:
        if self._prepared_update:
            return False
        if self._update_task.command == "update_install":
            return True
        state = self._update_state
        if (state.get("mode") == "install" and state.get("can_install") and state.get("available")
                and state.get("ready") and not state.get("skipped") and not state.get("install_incomplete")
                and not self._install_failed
                and not self._busy_items() and not self._update_task.command):
            self._install_update()
            return True
        return False

    def _run_update(self, command, **fields):
        if self._update_task.command:
            return
        self._update_command = command
        self._update_error_text = ""
        self._update_automatic = fields.get("automatic", False)
        self._update_task.start({"command": command, "version": self._update_state.get("version", ""), **fields})
        self._render_update()

    def _update_result(self, state):
        if state.get("installing"):
            self._prepared_update = True
            self.close()
            return
        self._update_state = state
        self._render_update()
        if self._update_command == "update_check" and not self._update_automatic and not self.update_notes.isHidden():
            # После ручной проверки у блока появилась новая высота.
            QTimer.singleShot(0, self._reveal_updates)
        if self._update_command in ("update_status", "update_mode"):
            if self._update_command == "update_mode":
                self._install_failed = False
                if (state.get("mode") in ("install", "download") and state.get("available")
                        and not state.get("ready") and not state.get("skipped")):
                    self._run_update("update_download", automatic=True)
                    return
            self._check_automatically()
        elif (self._update_automatic and state.get("available") and not state.get("skipped")
              and state["version"] != self._notified_version and not self._busy_items()):
            self._notified_version = state["version"]
            self.status_bar.showMessage(self.update_status_label.text(), 30000)
            if state["mode"] == "notify":
                self._show_update_offer()

    def _show_update_offer(self):
        dialog = QMessageBox(self)
        dialog.setWindowTitle(self._t("Обновления", "Updates"))
        dialog.setTextFormat(Qt.TextFormat.PlainText)
        dialog.setText(self.update_status_label.text())
        show = dialog.addButton(self._t("Подробнее", "Details"), QMessageBox.ButtonRole.AcceptRole)
        dialog.addButton(self._t("Позже", "Later"), QMessageBox.ButtonRole.RejectRole)
        dialog.setAttribute(Qt.WidgetAttribute.WA_DeleteOnClose)
        dialog.buttonClicked.connect(lambda button: self._go_to_updates() if button is show else None)
        dialog.open()

    def _go_to_updates(self):
        self._show_tab("settings")
        self.settings_categories.setCurrentIndex(0)
        QTimer.singleShot(0, self._reveal_updates)

    def _reveal_updates(self):
        if self.update_box.isVisible():
            self.settings_categories.currentWidget().ensureWidgetVisible(self.update_box)

    def _update_error(self, message):
        self._update_error_text = message
        if self._update_command == "update_install":
            self._install_failed = True
            self.setEnabled(True)
            self._go_to_updates()
        self._render_update()

    def _maintenance_error(self, message):
        parts = message.split(" / ")
        return self._t(*parts) if len(parts) == 2 else message

    def _update_progress(self, progress):
        total = max(1, progress["total"])
        self.update_status_label.setText(f'{progress["done"] * 100 // total}% · {_bytes(total)}')

    def _render_update(self):
        state = self._update_state
        busy = self._update_task.command
        can = state.get("can_install", False)
        available = state.get("available", False)
        modes = [
            ("manual", "Только вручную", "Manual only"),
            ("notify", "Проверять и уведомлять", "Check and notify me"),
            ("download", "Скачивать и спрашивать об установке", "Download and ask before installing"),
            ("install", "Скачивать и устанавливать при выходе", "Download and install on quit"),
        ]
        combo = self.update_mode_combo
        with QSignalBlocker(combo):
            combo.clear()
            for mode, ru, en in modes[:4 if can else 2]:
                combo.addItem(self._t(ru, en), mode)
            combo.setCurrentIndex(max(0, combo.findData(state.get("mode", "manual"))))
        combo.setEnabled(not busy)
        self.update_check_button.setEnabled(not busy)
        self.update_cancel_button.setVisible(busy in ("update_check", "update_download"))
        self.update_download_button.setVisible(bool(available and can and not state.get("ready") and not busy))
        self.update_install_button.setVisible(bool(available and can and state.get("ready") and not busy))
        self.update_skip_button.setVisible(bool(available and not state.get("skipped") and not busy))
        self.update_notes.set_notes(state.get("notes") if available else None)
        if busy == "update_install":
            text = self._t("Подготовка перезапуска…", "Preparing to relaunch…")
        elif busy:
            text = self._t("Проверка…", "Checking…")
        elif self._update_error_text:
            text = self._maintenance_error(self._update_error_text)
        elif available and state.get("install_incomplete"):
            text = self._t(
                "Установка версии {} не завершилась. Повторите вручную.",
                "Installation of version {} did not finish. Retry manually.",
            ).format(state["version"])
        elif available:
            label = self._t("Доступна версия", "Version available")
            if state.get("skipped"):
                label = self._t("Пропущена версия", "Version skipped")
            elif state.get("ready"):
                label = (self._t("При выходе программа перезапустится с версией", "Will relaunch on quit with version")
                         if state.get("mode") == "install" else self._t("Готова к установке", "Ready to install"))
            text = f'{label} {state["version"]} · {_bytes(state.get("size", 0))}'
        elif state.get("checked_at"):
            text = self._t("Новых версий нет.", "You are up to date.")
        else:
            text = self._t("Проверка ещё не выполнялась.", "No checks yet.")
        if state.get("checked_at") and not busy:
            text += "  ·  " + datetime.fromtimestamp(state["checked_at"]).strftime("%d.%m.%Y %H:%M")
        self.update_status_label.setText(text)

    def _retranslate_maintenance(self, is_ru):
        self._render_update()
        self._render_library()

    def _library_controls(self, layout):
        group = QGroupBox()
        self._bilingual(group.setTitle, "Загрузка моделей", "Model Downloads")
        self.library_box = group
        box = QVBoxLayout(group)
        box.setSpacing(self._px(8))
        self.library_path = _plain_label()
        box.addWidget(self.library_path)
        row = QHBoxLayout()
        button = self._maintenance_button
        self.library_choose_button = button(row, "Выбрать папку…", "Choose Folder…", self._choose_model_folder)
        self.library_list_button = button(row, "Обновить список", "Refresh List", self._refresh_library)
        row.addStretch()
        box.addLayout(row)
        hint = _plain_label()
        self._bilingual(hint.setText,
                        "Папка общая для GUI и TUI. Старые файлы останутся на месте. Для распознавания из новой папки перезапустите приложение.",
                        "The GUI and TUI share this folder. Existing files stay in place. Restart the app to use the new folder for recognition.")
        box.addWidget(hint)
        self.library_combo = QComboBox()
        self.library_combo.setSizeAdjustPolicy(QComboBox.SizeAdjustPolicy.AdjustToMinimumContentsLengthWithIcon)
        self.library_combo.currentIndexChanged.connect(self._select_library_item)
        box.addWidget(self.library_combo)
        self.library_status = _plain_label()
        box.addWidget(self.library_status)
        actions = QHBoxLayout()
        self.library_download_button = button(actions, "Скачать модель", "Download Model", self._download_library_item)
        self.library_activate_button = button(actions, "Использовать модель", "Use Model", self._activate_library_item)
        self.library_open_button = button(actions, "Открыть папку", "Open Folder", self._open_library_folder)
        self.library_cancel_button = button(actions, "Отмена", "Cancel", self._library_task.cancel)
        actions.addStretch()
        box.addLayout(actions)
        layout.addWidget(group)

    def _open_library_folder(self):
        path = self._library_item().get("path")
        if path:
            QDesktopServices.openUrl(QUrl.fromLocalFile(path))

    def _choose_model_folder(self):
        if self._refuse_model_change_while_busy(self._t("Папка моделей", "Model Folder")):
            return
        path = QFileDialog.getExistingDirectory(self, self._t("Папка моделей", "Model Folder"),
                                                self._library_state.get("directory") or os.path.expanduser("~"))
        if path:
            self._run_library({"command": "model_directory", "directory": path})

    def _refresh_library(self):
        request = {"command": "model_list"}
        if self._pending_directory:
            request["directory"] = self._pending_directory
        self._run_library(request)

    def _run_library(self, request):
        if self._library_task.command or self._update_task.command == "update_install":
            return
        self._library_error_text = ""
        self._library_command = request["command"]
        self._library_task.start(request)
        self._render_library()

    def _library_item(self):
        return next((row for row in self._library_state.get("models", []) if row["id"] == self.library_combo.currentData()), {})

    def _select_library_item(self):
        self._library_error_text = ""
        self._render_library()

    def _library_result(self, result):
        self._library_state = result
        if getattr(self, "_library_command", "") == "model_directory":
            self._pending_directory = result["directory"]
        self._render_library()

    def _library_error(self, message):
        self._library_error_text = message
        self._render_library()

    def _library_progress(self, progress):
        total = progress["total"]
        current = min(total, progress["done"] + 1)
        self.library_status.setText(f'{current} / {total}  ·  {progress["detail"]}')

    def _download_library_item(self):
        if not self.library_combo.currentData() or self._refuse_model_change_while_busy(self._t("Модели", "Models")):
            return
        self._run_library({"command": "model_download", "id": self.library_combo.currentData(),
                           "directory": self._library_state.get("directory", "")})

    def _library_asr(self):
        key = self.library_combo.currentData() or ""
        if key == "tinyasr":
            return "auto", TINYASR_MODEL
        backend, _, model = key.partition(":")
        if backend in ("mlx", "onnx", "pytorch") and model in ASR_MODELS:
            return backend, model
        return None

    def _activate_library_item(self):
        pair = self._library_asr()
        if not pair or self._refuse_model_change_while_busy(self._t("Модели", "Models")):
            return
        backend, model = pair
        try:
            self.model_loader.configure_model(model)
            self.model_loader.configure_backend(backend)
            self.user_settings.set_value("asr_model", model)
            self.user_settings.set_value("asr_backend", backend)
            self._sync_support_surface_settings()
        except Exception as exc:
            self._library_error(str(exc))

    def _render_library(self):
        rows = self._library_state.get("models", [])
        busy = self._library_task.command
        combo = self.library_combo
        selected = combo.currentData()
        with QSignalBlocker(combo):
            combo.clear()
            for item in rows:
                ready = item["state"] in ("bundled", "local")
                size = _bytes(item.get("size", 0) if ready else item.get("mb", 0) * 1_000_000)
                combo.addItem(("✓  " if ready else "") + item["title"] + "  ·  " + ("" if ready else "≈ ") + size, item["id"])
            if rows:
                combo.setCurrentIndex(max(0, combo.findData(selected)))
        combo.setEnabled(bool(rows and not busy))
        directory = self._library_state.get("directory") or self._t("Системные папки", "System folders")
        self.library_path.setText(self._t("Папка моделей", "Model folder") + " · " + directory)
        self.library_choose_button.setEnabled(not busy)
        self.library_list_button.setEnabled(not busy)
        item = self._library_item()
        ready = item.get("state") in ("bundled", "local")
        self.library_download_button.setVisible(bool(item and not ready and not busy))
        self.library_download_button.setEnabled(not self._library_state.get("offline") and not self._library_state.get("recovery"))
        self.library_activate_button.setVisible(bool(ready and not busy and self._library_asr()))
        self.library_open_button.setVisible(bool(ready and not busy and item.get("path")))
        self.library_cancel_button.setVisible(busy == "model_download")
        if self._library_error_text:
            message = self._maintenance_error(self._library_error_text)
        elif busy:
            message = self._t("Загрузка модели…", "Downloading model…") if busy == "model_download" else self._t("Чтение списка…", "Reading list…")
        elif self._library_state.get("recovery"):
            message = self._t("Папка недоступна. Выберите другую папку.", "Folder unavailable. Choose a different folder.")
        elif not item:
            message = self._t("Нажмите «Обновить список», чтобы проверить файлы.", "Click Refresh List to check local files.")
        elif ready:
            message = self._t("В офлайн-комплекте", "Included in offline package") if item["state"] == "bundled" else self._t("На диске", "On disk")
        elif self._library_state.get("offline"):
            message = self._t("Загрузка отключена в HF_HUB_OFFLINE.", "Downloads disabled by HF_HUB_OFFLINE.")
        elif item.get("gated"):
            message = self._t("Нужны HF Token и доступ к модели.", "Requires an HF token and access to the model.")
        elif item.get("state") == "partial":
            message = self._t("Загружена частично", "Partially downloaded")
        else:
            message = self._t("Нет на диске", "Not downloaded")
        self.library_status.setText(message)
