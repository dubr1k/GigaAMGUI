"""Вкладка «Настройки»: общие, модели, аудио, LLM, API, интерфейс.

Это второе представление настроек, которые живут и в меню, и на вкладках
«Обработка»/LLM, и в диалоге LLM: страница только пересылает изменения туда
и синхронизируется из них (_sync_support_surface_settings).

Mixin: методы работают со `self` главного окна.
"""
from __future__ import annotations

import os
from math import ceil
from typing import cast

from PyQt6.QtCore import Qt
from PyQt6.QtGui import QAbstractTextDocumentLayout, QTextDocument, QTextOption
from PyQt6.QtWidgets import (
    QComboBox,
    QCompleter,
    QFormLayout,
    QFrame,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QPushButton,
    QScrollArea,
    QSizePolicy,
    QSpinBox,
    QTabWidget,
    QTextEdit,
    QVBoxLayout,
    QWidget,
)

from ..core.asr.models import ASR_MODELS, TINYASR_MODEL
from ..utils.llm_client import DEFAULT_LLM_TIMEOUT, parse_llm_timeout
from ..utils.model_cache import hf_hub_cache_dir
from ..utils.tinyasr_assets import installed_packs
from ..utils.tinyasr_catalog import LANGUAGES, PACKS


class _PathView(QTextEdit):
    """Переносим даже путь без пробелов, не добавляя символы в буфер обмена."""

    def __init__(self):
        super().__init__()
        self.setObjectName("settings_path_value")
        self.setReadOnly(True)
        self.setSizePolicy(QSizePolicy.Policy.Expanding, QSizePolicy.Policy.Fixed)
        self.setWordWrapMode(QTextOption.WrapMode.WrapAnywhere)
        self.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.setVerticalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        doc = cast(QTextDocument, self.document())
        doc.setDocumentMargin(0)
        layout = cast(QAbstractTextDocumentLayout, doc.documentLayout())
        layout.documentSizeChanged.connect(self._fit_height)

    def _fit_height(self, size):
        self.setFixedHeight(ceil(size.height()) + 2 * self.frameWidth())


class PreferencesMixin:
    """Build the desktop preferences surface."""

    def _create_settings_tab(self) -> QWidget:
        self._init_maintenance()
        page = QWidget()
        page.setObjectName("settings_page")
        root = QVBoxLayout(page)
        root.setContentsMargins(self._px(12), self._px(12), self._px(12), self._px(12))
        root.setSpacing(self._px(10))

        self.settings_categories = QTabWidget()
        self.settings_categories.setObjectName("settings_category_tabs")
        self.settings_categories.setUsesScrollButtons(True)
        self.settings_categories.setElideMode(Qt.TextElideMode.ElideNone)
        for (name_ru, name_en), builder in (
            (("Общие", "General"), self._create_general_settings),
            (("Модели", "Models"), self._create_models_settings),
            (("Аудио", "Audio"), self._create_audio_settings),
            (("LLM", "LLM"), self._create_llm_settings),
            (("API", "API"), self._create_api_settings),
            (("Интерфейс", "Interface"), self._create_interface_settings),
            (("Экспериментальные", "Experimental"), self._create_experimental_settings),
        ):
            index = self.settings_categories.addTab(builder(), "")
            self._bilingual(lambda text, i=index: self.settings_categories.setTabText(i, text), name_ru, name_en)
        root.addWidget(self.settings_categories)

        initial_category = int(self.user_settings.get_value("settings_category", 0) or 0)
        self.settings_categories.setCurrentIndex(max(0, min(initial_category, self.settings_categories.count() - 1)))
        self.settings_categories.currentChanged.connect(self._set_settings_category)
        return page

    def _settings_text(self, apply, text) -> None:
        """Подпись страницы настроек: строка как есть или пара (ru, en) с переводом."""
        if isinstance(text, tuple):
            self._bilingual(apply, *text)
        else:
            apply(text)

    def _settings_page(self, title, subtitle) -> tuple[QScrollArea, QVBoxLayout]:
        content = QFrame()
        content.setObjectName("settings_form_panel")
        layout = QVBoxLayout(content)
        layout.setContentsMargins(self._px(16), self._px(14), self._px(16), self._px(14))
        layout.setSpacing(self._px(10))
        heading = QLabel()
        self._settings_text(heading.setText, title)
        heading.setObjectName("settings_section_heading")
        heading.setFont(self._font(13))
        layout.addWidget(heading)
        description = QLabel()
        self._settings_text(description.setText, subtitle)
        description.setObjectName("settings_section_description")
        description.setWordWrap(True)
        layout.addWidget(description)
        scroll = QScrollArea()
        scroll.setObjectName("settings_form_scroll")
        scroll.setWidgetResizable(True)
        scroll.setFrameShape(QFrame.Shape.NoFrame)
        scroll.setWidget(content)
        return scroll, layout

    def _form_row(self, form: QFormLayout, label, control: QWidget | QHBoxLayout) -> None:
        label_widget = QLabel()
        self._settings_text(label_widget.setText, label)
        label_widget.setObjectName("settings_field_label")
        if isinstance(control, QWidget) and not control.objectName():
            control.setObjectName("settings_field_control")
        form.addRow(label_widget, control)

    def _create_general_settings(self) -> QWidget:
        page, layout = self._settings_page(
            ("Общие", "General"),
            ("Язык, тема и папки, которые использует приложение.", "Language, theme, and application folders."),
        )
        form = QFormLayout()
        form.setObjectName("settings_preferences_form")
        form.setSpacing(self._px(10))
        form.setLabelAlignment(Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
        self.settings_language = QComboBox()
        # Название языка — на самом этом языке, независимо от текущего.
        self.settings_language.addItem("Русский", "ru")
        self.settings_language.addItem("English", "en")
        self.settings_language.currentIndexChanged.connect(self._set_settings_language)
        self._form_row(form, ("Язык интерфейса", "Interface language"), self.settings_language)
        self.settings_theme = QComboBox()
        self.settings_theme.addItem("", "light")
        self.settings_theme.addItem("", "dark")
        self._bilingual(lambda text: self.settings_theme.setItemText(0, text), "Светлая", "Light")
        self._bilingual(lambda text: self.settings_theme.setItemText(1, text), "Тёмная", "Dark")
        self.settings_theme.currentIndexChanged.connect(self._set_settings_theme)
        self._form_row(form, ("Тема", "Theme"), self.settings_theme)

        paths_title = QLabel()
        self._bilingual(paths_title.setText, "Пути", "Paths")
        paths_title.setObjectName("settings_section_label")
        paths_title.setFont(self._font(11))
        form.addRow(paths_title)
        data_row = QHBoxLayout()
        data_row.setContentsMargins(0, 0, 0, 0)
        self.settings_data_dir_value = _PathView()
        data_row.addWidget(self.settings_data_dir_value, 1)
        choose_data = QPushButton()
        self._bilingual(choose_data.setText, "Папка данных и моделей…", "Data and models folder…")
        choose_data.setObjectName("settings_path_button")
        choose_data.clicked.connect(self._select_data_directory)
        data_row.addWidget(choose_data)
        self._form_row(form, ("Данные и модели", "Data and models"), data_row)
        self.settings_hf_cache_value = _PathView()
        self._form_row(form, ("Кэш Hugging Face сейчас", "Current Hugging Face cache"), self.settings_hf_cache_value)

        output_row = QHBoxLayout()
        output_row.setContentsMargins(0, 0, 0, 0)
        self.settings_output_dir_value = _PathView()
        output_row.addWidget(self.settings_output_dir_value, 1)
        choose_output = QPushButton()
        self._bilingual(choose_output.setText, "Папка результатов…", "Results folder…")
        choose_output.setObjectName("settings_path_button")
        choose_output.clicked.connect(self._select_settings_output_folder)
        output_row.addWidget(choose_output)
        self._form_row(form, ("Результаты", "Results"), output_row)
        layout.addLayout(form)
        self._update_controls(layout)
        layout.addStretch()
        return page

    def _create_models_settings(self) -> QWidget:
        page, layout = self._settings_page(
            ("Модели", "Models"),
            ("Настройки используются следующей обработкой файлов.", "These settings are used by the next file processing run."),
        )
        form = QFormLayout()
        form.setObjectName("settings_preferences_form")
        form.setLabelAlignment(Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
        form.setSpacing(self._px(12))
        self.settings_model_combo = QComboBox()
        for model_id, model_name in ASR_MODELS.items():
            self.settings_model_combo.addItem(f"{model_name} [{model_id}]", model_id)
        self.settings_model_combo.currentIndexChanged.connect(self._set_settings_model)
        self._form_row(form, ("Модель", "Model"), self.settings_model_combo)
        self.settings_asr_language_combo = QComboBox()
        combo = self.settings_asr_language_combo
        combo.addItem("Auto", "auto")
        combo.setEditable(True)
        combo.setInsertPolicy(QComboBox.InsertPolicy.NoInsert)
        combo.setSizeAdjustPolicy(QComboBox.SizeAdjustPolicy.AdjustToMinimumContentsLengthWithIcon)
        combo.setMinimumContentsLength(18)
        combo.completer().setCompletionMode(QCompleter.CompletionMode.PopupCompletion)
        combo.completer().setFilterMode(Qt.MatchFlag.MatchContains)
        combo.completer().setCaseSensitivity(Qt.CaseSensitivity.CaseInsensitive)
        combo.lineEdit().setClearButtonEnabled(True)
        def confirm_code():
            code = combo.currentText().strip().lower()
            index = combo.findData(code)
            if index >= 0:
                combo.setCurrentIndex(index)
            combo.setEditText(combo.itemText(combo.currentIndex()))

        combo.lineEdit().editingFinished.connect(confirm_code)
        self._bilingual(combo.lineEdit().setPlaceholderText, "Название или код языка", "Language name or code")
        self._bilingual(lambda _: self._refresh_tiny_languages(), "ru", "en")
        self.settings_asr_language_combo.currentIndexChanged.connect(self._set_settings_asr_language)
        self._form_row(form, ("Язык речи (TinyASR)", "Speech language (TinyASR)"), self.settings_asr_language_combo)
        self.settings_backend_button = QPushButton()
        self.settings_backend_button.clicked.connect(self._choose_settings_backend)
        self._form_row(form, ("ASR backend", "ASR backend"), self.settings_backend_button)
        self.settings_device_button = QPushButton()
        self._bilingual(self.settings_device_button.setText, "Изменить устройство…", "Change device…")
        self.settings_device_button.clicked.connect(self._choose_settings_device)
        self._form_row(form, ("Устройство", "Device"), self.settings_device_button)
        layout.addLayout(form)
        self._library_controls(layout)
        layout.addStretch()
        return page

    def _create_audio_settings(self) -> QWidget:
        page, layout = self._settings_page(
            ("Аудио", "Audio"),
            ("Подготовка записи и распознавание спикеров.", "Recording preparation and speaker recognition."),
        )
        form = QFormLayout()
        form.setObjectName("settings_preferences_form")
        form.setLabelAlignment(Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
        form.setSpacing(self._px(12))
        self.settings_audio_preprocessing = QComboBox()
        if hasattr(self, "combo_audio_preprocessing"):
            for index in range(self.combo_audio_preprocessing.count()):
                self.settings_audio_preprocessing.addItem(
                    self.combo_audio_preprocessing.itemText(index),
                    self.combo_audio_preprocessing.itemData(index),
                )
        self.settings_audio_preprocessing.currentIndexChanged.connect(self._set_settings_audio_preprocessing)
        self._form_row(form, ("Подготовка аудио", "Audio preparation"), self.settings_audio_preprocessing)
        self.settings_diarization = QPushButton()
        self.settings_diarization.setCheckable(True)
        self.settings_diarization.clicked.connect(self._set_settings_diarization)
        self._form_row(form, ("Диаризация", "Diarization"), self.settings_diarization)
        self.settings_speakers = QSpinBox()
        self.settings_speakers.setMinimum(0)
        self.settings_speakers.setMaximum(32)
        self._bilingual(self.settings_speakers.setSpecialValueText, "Авто", "Auto")
        self.settings_speakers.valueChanged.connect(self._set_settings_speakers)
        self._form_row(form, ("Количество спикеров", "Speaker count"), self.settings_speakers)
        layout.addLayout(form)
        layout.addStretch()
        return page

    def _create_llm_settings(self) -> QWidget:
        page, layout = self._settings_page(
            "LLM",
            ("Провайдер и параметры постобработки транскрипций.", "Provider and transcription post-processing parameters."),
        )
        form = QFormLayout()
        form.setObjectName("settings_preferences_form")
        form.setLabelAlignment(Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
        form.setSpacing(self._px(12))
        self.settings_llm_provider = QComboBox()
        if hasattr(self, "combo_llm_provider"):
            # Провайдер узнаётся по каноническому имени в itemData: подпись
            # «Другое»/«Other» меняется с языком, и findText по ней терял выбор.
            for index in range(self.combo_llm_provider.count()):
                self.settings_llm_provider.addItem(
                    self.combo_llm_provider.itemText(index), self.combo_llm_provider.itemData(index),
                )
        self.settings_llm_provider.currentIndexChanged.connect(self._set_settings_llm_provider)
        self._form_row(form, ("Провайдер", "Provider"), self.settings_llm_provider)
        self.settings_llm_api_url = QLineEdit()
        self.settings_llm_api_url.editingFinished.connect(self._save_settings_llm_fields)
        self._form_row(form, "API URL", self.settings_llm_api_url)
        self.settings_llm_model = QLineEdit()
        self.settings_llm_model.editingFinished.connect(self._save_settings_llm_fields)
        self._form_row(form, ("Модель", "Model"), self.settings_llm_model)
        self.settings_llm_temperature = QLineEdit()
        self.settings_llm_temperature.editingFinished.connect(self._save_settings_llm_fields)
        self._form_row(form, ("Температура", "Temperature"), self.settings_llm_temperature)
        self.settings_llm_timeout = QSpinBox()
        self.settings_llm_timeout.setRange(1, 2_147_483_647)
        self.settings_llm_timeout.setValue(DEFAULT_LLM_TIMEOUT)
        self._bilingual(self.settings_llm_timeout.setToolTip,
                        "При стриминге это пауза между порциями ответа.",
                        "For streaming, this is the wait between chunks.")
        self.settings_llm_timeout.editingFinished.connect(self._save_settings_llm_timeout)
        self._form_row(form, ("Таймаут API, с", "API timeout, s"), self.settings_llm_timeout)
        layout.addLayout(form)
        advanced = QPushButton()
        self._bilingual(advanced.setText, "Расширенные настройки LLM…", "Advanced LLM settings…")
        advanced.setObjectName("settings_secondary_action")
        advanced.clicked.connect(self._open_llm_settings_dialog)
        layout.addWidget(advanced, alignment=Qt.AlignmentFlag.AlignLeft)
        layout.addStretch()
        return page

    def _create_api_settings(self) -> QWidget:
        page, layout = self._settings_page(
            "API",
            ("Адрес используется для документации и проверки доступности отдельного API-сервиса.", "The address is used by documentation and to check the separate API service."),
        )
        form = QFormLayout()
        form.setObjectName("settings_preferences_form")
        form.setLabelAlignment(Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
        self.settings_api_endpoint = QLineEdit(self._api_base_url())
        self.settings_api_endpoint.editingFinished.connect(self._save_settings_api_endpoint)
        self._form_row(form, ("Адрес API", "API address"), self.settings_api_endpoint)
        layout.addLayout(form)
        layout.addStretch()
        return page

    def _create_interface_settings(self) -> QWidget:
        page, layout = self._settings_page(
            ("Интерфейс", "Interface"),
            ("Настройте реальный акцент приложения; основная тема выбирается в «Общих».", "Set the application accent; the base theme is selected under General."),
        )
        buttons = QHBoxLayout()
        choose_accent = QPushButton()
        self._bilingual(choose_accent.setText, "Выбрать акцент…", "Choose accent…")
        choose_accent.setObjectName("settings_secondary_action")
        choose_accent.clicked.connect(self._choose_accent_color)
        buttons.addWidget(choose_accent)
        reset_accent = QPushButton()
        self._bilingual(reset_accent.setText, "Сбросить акцент", "Reset accent")
        reset_accent.setObjectName("settings_secondary_action")
        reset_accent.clicked.connect(self._reset_accent_color)
        buttons.addWidget(reset_accent)
        buttons.addStretch()
        layout.addLayout(buttons)
        layout.addStretch()
        return page

    def _create_experimental_settings(self) -> QWidget:
        page, layout = self._settings_page(
            ("Экспериментальные", "Experimental"),
            ("Экспериментальные параметры для desktop-приложения пока не доступны.", "No experimental settings are currently available for the desktop application."),
        )
        layout.addStretch()
        return page

    def _set_settings_category(self, index: int) -> None:
        if index < 0:
            return
        self.user_settings.set_value("settings_category", index)

    def _set_settings_language(self) -> None:
        language = self.settings_language.currentData()
        if language and language != self._lang:
            self._lang = language
            self.user_settings.set_value("language", language)
            self._apply_language()

    def _set_settings_theme(self) -> None:
        theme = self.settings_theme.currentData()
        if theme and theme != self._theme:
            self._theme = theme
            self.user_settings.set_value("theme", theme)
            self._apply_theme()

    def _can_change_processing_settings(self) -> bool:
        if not self.is_processing:
            return True
        self._set_status(self._t("Дождитесь завершения обработки.", "Wait for processing to finish."))
        self._sync_support_surface_settings()
        return False

    def _set_settings_model(self) -> None:
        model = self.settings_model_combo.currentData()
        if self._refuse_model_change_while_busy(self._t("Смена модели", "Model change")):
            self._sync_support_surface_settings()
            return
        if not model or model == self.model_loader.requested_model:
            return
        try:
            self.model_loader.configure_model(model)
        except ValueError:
            return
        self.user_settings.set_value("asr_model", model)
        self._sync_support_surface_settings()

    def _refresh_tiny_languages(self) -> None:
        combo = self.settings_asr_language_combo
        selected = combo.currentData() or "auto"
        previous = combo.blockSignals(True)
        combo.clear()
        combo.addItem(self._t("Авто", "Auto") + " · RU / EN / UK", "auto")
        installed = installed_packs()
        for code, (_, name, ru, native, en) in LANGUAGES.items():
            label = self._t(ru, en)
            if self._lang == "ru" and native.casefold() != label.casefold():
                label += f" · {native}"
            size = round(PACKS[name][0] / 1e6)
            hint = "✓" if name in installed else f"↓ {size} MB"
            combo.addItem(f"{label} · {code}  {hint}", code)
        combo.setCurrentIndex(max(0, combo.findData(selected)))
        combo.blockSignals(previous)

    def _set_settings_asr_language(self) -> None:
        if self._refuse_model_change_while_busy(self._t("Смена языка речи", "Speech language change")):
            self._sync_support_surface_settings()
            return
        language = self.settings_asr_language_combo.currentData()
        self.model_loader.configure_language(language)
        self.user_settings.set_value("asr_language", language)

    def _choose_settings_backend(self) -> None:
        self._select_asr_backend()
        self._sync_support_surface_settings()

    def _choose_settings_device(self) -> None:
        self._change_device()
        self._sync_support_surface_settings()

    def _set_settings_audio_preprocessing(self) -> None:
        mode = self.settings_audio_preprocessing.currentData()
        if not self._can_change_processing_settings():
            return
        if mode is None:
            return
        if hasattr(self, "combo_audio_preprocessing"):
            index = self.combo_audio_preprocessing.findData(mode)
            if index >= 0:
                self.combo_audio_preprocessing.setCurrentIndex(index)
        self.user_settings.set_value("audio_preprocessing_mode", mode)

    def _set_settings_diarization(self, checked: bool) -> None:
        if not self._can_change_processing_settings():
            return
        if hasattr(self, "cb_diarization"):
            self.cb_diarization.setChecked(checked)
            # Сохраняем фактическое состояние основного флажка.
            checked = self.cb_diarization.isChecked()
        self.user_settings.set_value("enable_diarization", checked)
        self._sync_support_surface_settings()

    def _set_settings_speakers(self, count: int) -> None:
        if not self._can_change_processing_settings():
            return
        if hasattr(self, "entry_num_speakers"):
            self.entry_num_speakers.setValue(count)
        self.user_settings.set_value("num_speakers", count)

    def _set_settings_llm_provider(self, _index: int | None = None) -> None:
        provider = self.settings_llm_provider.currentData()
        if not provider:
            return
        if hasattr(self, "combo_llm_provider"):
            index = self.combo_llm_provider.findData(provider)
            if index >= 0:
                self.combo_llm_provider.setCurrentIndex(index)
                self._update_llm_provider_fields(self.combo_llm_provider.currentText())
        self.user_settings.set_value("llm_provider", self._normalize_llm_provider(provider))

    def _save_settings_llm_timeout(self) -> None:
        timeout = self.settings_llm_timeout.value()
        self.entry_llm_timeout.setText(str(timeout))
        self.user_settings.set_value("llm_timeout", timeout)

    def _save_settings_llm_fields(self) -> None:
        fields = (
            ("llm_api_url", self.settings_llm_api_url, "entry_llm_api_url"),
            ("llm_model", self.settings_llm_model, "entry_llm_model"),
            ("llm_temperature", self.settings_llm_temperature, "entry_llm_temperature"),
        )
        for key, source, target_name in fields:
            value = source.text().strip()
            target = getattr(self, target_name, None)
            if target is not None:
                target.setText(value)
            self.user_settings.set_value(key, value)

    def _save_settings_api_endpoint(self) -> None:
        self.api_endpoint_input.setText(self.settings_api_endpoint.text().strip())
        self._save_api_base_url()

    def _select_settings_output_folder(self) -> None:
        self._select_output_folder()
        self._sync_support_surface_settings()

    def _sync_support_surface_settings(self) -> None:
        if not hasattr(self, "settings_language"):
            return
        def select_data(combo: QComboBox, value) -> None:
            index = combo.findData(value)
            if index >= 0:
                combo.blockSignals(True)
                combo.setCurrentIndex(index)
                combo.blockSignals(False)

        select_data(self.settings_language, self._lang)
        select_data(self.settings_theme, self._theme)
        select_data(self.settings_model_combo, self.model_loader.requested_model)
        select_data(self.settings_asr_language_combo, getattr(self.model_loader, "requested_language", "auto"))
        tiny = self.model_loader.requested_model == TINYASR_MODEL
        self.settings_asr_language_combo.setEnabled(tiny)
        self.settings_backend_button.setEnabled(not tiny)
        self.settings_backend_button.setText("TinyASR / CPU" if tiny else self.model_loader.requested_backend or "auto")
        if hasattr(self, "combo_audio_preprocessing"):
            # Подписи режимов — копия вкладки «Обработка», переведённой раньше.
            for index in range(self.settings_audio_preprocessing.count()):
                source = self.combo_audio_preprocessing.findData(self.settings_audio_preprocessing.itemData(index))
                if source >= 0:
                    self.settings_audio_preprocessing.setItemText(index, self.combo_audio_preprocessing.itemText(source))
            select_data(self.settings_audio_preprocessing, self.combo_audio_preprocessing.currentData())
        if hasattr(self, "cb_diarization"):
            self.settings_diarization.blockSignals(True)
            self.settings_diarization.setChecked(self.cb_diarization.isChecked())
            self.settings_diarization.blockSignals(False)
            self.settings_diarization.setText(
                self._t("Включена", "Enabled") if self.cb_diarization.isChecked() else self._t("Выключена", "Disabled")
            )
        if hasattr(self, "entry_num_speakers"):
            self.settings_speakers.blockSignals(True)
            self.settings_speakers.setValue(self.entry_num_speakers.value())
            self.settings_speakers.blockSignals(False)
        if hasattr(self, "combo_llm_provider"):
            self.settings_llm_provider.blockSignals(True)
            for index in range(self.settings_llm_provider.count()):
                source = self.combo_llm_provider.findData(self.settings_llm_provider.itemData(index))
                if source >= 0:
                    self.settings_llm_provider.setItemText(index, self.combo_llm_provider.itemText(source))
            index = self.settings_llm_provider.findData(self.combo_llm_provider.currentData())
            if index >= 0:
                self.settings_llm_provider.setCurrentIndex(index)
            self.settings_llm_provider.blockSignals(False)
        for source_name, target_name in (
            ("entry_llm_api_url", "settings_llm_api_url"),
            ("entry_llm_model", "settings_llm_model"),
            ("entry_llm_temperature", "settings_llm_temperature"),
        ):
            source = getattr(self, source_name, None)
            target = getattr(self, target_name, None)
            if source is not None and target is not None:
                target.setText(source.text())
        if hasattr(self, "entry_llm_timeout") and hasattr(self, "settings_llm_timeout"):
            try:
                self.settings_llm_timeout.setValue(parse_llm_timeout(self.entry_llm_timeout.text().strip() or DEFAULT_LLM_TIMEOUT))
            except ValueError:
                pass
        if hasattr(self, "settings_data_dir_value"):
            pending_data_dir = getattr(self, "_pending_data_dir", None)
            if pending_data_dir:
                data_dir = self._t(
                    f"{pending_data_dir} (после перезапуска)",
                    f"{pending_data_dir} (after restart)",
                )
            else:
                data_dir = os.environ.get("GIGAAM_DATA_DIR", self._t("По умолчанию", "Default"))
            self.settings_data_dir_value.setPlainText(data_dir)
            hub = str(hf_hub_cache_dir())
            self.settings_hf_cache_value.setPlainText(hub)
            self.settings_hf_cache_value.setToolTip(self._t(
                f"{hub}\nПри выборе папки можно заменить пути из HF_HUB_CACHE, HUGGINGFACE_HUB_CACHE и HF_HOME.",
                f"{hub}\nWhen selecting a folder, you can override HF_HUB_CACHE, HUGGINGFACE_HUB_CACHE and HF_HOME.",
            ))
        if hasattr(self, "settings_output_dir_value"):
            self.settings_output_dir_value.setPlainText(
                self.output_dir or self._t("Рядом с исходным файлом", "Next to the source file")
            )

    def _restore_support_surface_settings(self) -> None:
        self._sync_support_surface_settings()
