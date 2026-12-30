import AppKit
import GigaAMLiquidCore

/// The Настройки page: the category rail and each category's panel.
extension AppController {
    func buildSettings(into content: NSStackView) {
        settingsCategoryButtons.removeAll()
        let names = ["Общие", "Модели", "Загрузка моделей", "Обработка", "Диаризация", "Аудио", "LLM", "API", "Пути", "Обновления", "О приложении"]
        let stored = defaults.string(forKey: "settings.category") ?? "Общие"
        let selected = names.contains(stored) ? stored : "Общие"
        let categories = GlassView(radius: 18)
        let rail = vertical([], spacing: 8)
        for name in names {
            rail.addArrangedSubview(settingsCategoryButton(name, selected: name == selected))
        }
        embed(rail, in: categories.contentView, inset: 18, top: 30)
        categories.widthAnchor.constraint(equalToConstant: 260).isActive = true
        let detail = NSView()
        settingsDetail = detail
        content.addArrangedSubview(stretchy(fillRow([categories, detail], spacing: 16)))
        applySettingsCategorySelection(selected)
    }

    private func settingsPage(_ category: String) -> NSView {
        let surface = GlassView(radius: 28)
        let body = vertical([label(category, size: 24, weight: .medium, color: Palette.ink)], spacing: 24)
        switch category {
        case "Общие":
            body.addArrangedSubview(wrappedLabel("Язык и оформление приложения. Изменения сохраняются автоматически.", size: 13, color: Palette.body))
            body.addArrangedSubview(divider())
            body.addArrangedSubview(settingsField("Язык интерфейса", control: popup(["Русский", "English"], key: "settings.language")))
            body.addArrangedSubview(settingsField("Тема", control: popup(["Системная", "Светлая", "Тёмная"], key: "settings.theme")))
        case "Загрузка моделей":
            buildModelLibrary(into: body)
        case "Модели":
            body.addArrangedSubview(horizontal([
                button("Загрузка моделей…", action: #selector(openModelLibrary(_:))), flexibleSpace()
            ], spacing: 10))
            body.addArrangedSubview(divider())
            body.spacing = 16
            body.addArrangedSubview(settingsField("ASR backend", control: popup(SettingsSchema.backends, key: "settings.backend")))
            body.addArrangedSubview(settingsField("Модель", control: popup(SettingsSchema.availableModels, key: "settings.model")))
            body.addArrangedSubview(settingsField("Язык речи (TinyASR)", control: asrLanguagePopup()))
            body.addArrangedSubview(settingsField("ONNX provider", control: popup(SettingsSchema.onnxProviders, key: "settings.onnxProvider")))
            body.addArrangedSubview(settingsField("Устройство", control: inactive(popup(["Auto / GPU", "CPU", "GPU"], key: "settings.device"))))
            body.addArrangedSubview(inactive(toggleRow("Fallback на CPU", key: "settings.cpuFallback", defaultValue: false)))
            body.addArrangedSubview(wrappedLabel("Устройство и fallback выбирает backend. ONNX provider применяется только к ONNX. Язык определяется моделью.", size: 12, color: Palette.muted))
        case "Обработка":
            body.addArrangedSubview(wrappedLabel("Разбиение транскрипции и оформление субтитров.", size: 13, color: Palette.body))
            body.addArrangedSubview(divider())
            body.addArrangedSubview(toggleRow("Разбивать по предложениям", key: "subtitle.sentences", defaultValue: true))
            body.addArrangedSubview(equalColumns([
                settingsField("Строк в блоке", control: popup(SettingsSchema.subtitleLines, key: "subtitle.lines")),
                settingsField("Символов в строке", control: popup(SettingsSchema.subtitleCharacters, key: "subtitle.characters"))
            ], spacing: 20))
            body.addArrangedSubview(inactive(toggleRow("Показывать спикера", key: "settings.showSpeaker", defaultValue: true)))
            body.addArrangedSubview(wrappedLabel("Метки спикеров добавляются автоматически при включённой диаризации.", size: 12, color: Palette.muted))
        case "Диаризация":
            body.addArrangedSubview(wrappedLabel("Разделение речи по спикерам и доступ к моделям Hugging Face.", size: 13, color: Palette.body))
            body.addArrangedSubview(divider())
            body.addArrangedSubview(toggleRow("Диаризация", key: "settings.diarization", defaultValue: false))
            body.addArrangedSubview(settingsField("Движок диаризации", control: popup(SettingsSchema.availableDiarizationEngines, key: "settings.diarizationEngine")))
            body.addArrangedSubview(settingsField("Кол-во спикеров", control: speakerCountPopup()))
            body.addArrangedSubview(wrappedLabel("Sortformer определяет спикеров автоматически (до 4). Community-1 и ONNX принимают известное число спикеров.", size: 12, color: Palette.muted))
            body.addArrangedSubview(settingsField("HF Token", control: secureField(account: "hfToken", key: "settings.hfToken")))
            body.addArrangedSubview(wrappedLabel("Community-1 использует отдельный runtime; для загрузки модели нужны токен и доступ, для локальной модели токен не нужен. На Intel Mac автоматическая установка runtime недоступна.", size: 12, color: Palette.muted))
        case "Аудио":
            body.addArrangedSubview(wrappedLabel("Параметры аудиосигнала для обработки.", size: 13, color: Palette.body))
            body.addArrangedSubview(divider())
            body.addArrangedSubview(settingsField("Подготовка аудио", control: popup(SettingsSchema.audioPreprocessing, key: "processing.preprocessing")))
            body.addArrangedSubview(settingsField("Частота дискретизации", control: inactive(popup(["16000 Hz"], key: "settings.sampleRate"))))
            body.addArrangedSubview(wrappedLabel("Частоту 16000 Hz задаёт конвертер. auto — автоматическая подготовка, off — без неё, light — лёгкая обработка, denoise — шумоподавление.", size: 12, color: Palette.muted))
        case "LLM":
            body.addArrangedSubview(wrappedLabel("Провайдер постобработки и вопросов ассистенту в Live. API — OpenAI-совместимый или Anthropic адрес; остальные — локальные CLI.", size: 13, color: Palette.body))
            body.addArrangedSubview(divider())
            body.spacing = 16
            body.addArrangedSubview(settingsField("Провайдер", control: popup(Self.llmProviders, key: "llm.provider")))
            body.addArrangedSubview(settingsField("API URL", control: editableText(defaults.string(forKey: "llm.apiUrl") ?? "", key: "llm.apiUrl", placeholder: "https://api.openai.com/v1")))
            body.addArrangedSubview(settingsField("API Key", control: secureField(account: "llmApiKey", key: "llm.apiKey")))
            body.addArrangedSubview(equalColumns([
                settingsField("Модель", control: editableText(defaults.string(forKey: "llm.model") ?? "", key: "llm.model", placeholder: "gpt-4.1-mini")),
                settingsField("Temperature", control: editableText(defaults.string(forKey: "llm.temperature") ?? "", key: "llm.temperature", placeholder: "0.2"))
            ], spacing: 20))
            body.addArrangedSubview(divider())
            body.addArrangedSubview(settingsField("Таймаут API, с", control: editableText(defaults.string(forKey: "llm.timeout") ?? "", key: "llm.timeout", placeholder: "180")))
            body.addArrangedSubview(wrappedLabel("При стриминге это пауза между порциями ответа.", size: 12, color: Palette.muted))
            let rescan = button("Пересканировать", action: #selector(rescanLLMTools(_:)), height: 30)
            rescan.setAccessibilityIdentifier("llm.rescan")
            llmRescanButton = rescan
            body.addArrangedSubview(horizontal([label("Инструменты", size: 17, weight: .medium, color: Palette.ink), flexibleSpace(), rescan], spacing: 12))
            body.addArrangedSubview(wrappedLabel("Пустой путь — автопоиск по PATH и типичным каталогам (homebrew, npm, bun, nvm). Приложение из Finder не видит PATH терминала — поиск ведёт Python-сервис.", size: 12, color: Palette.muted))
            llmToolRows = [:]
            for tool in Self.llmCliProviders {
                body.addArrangedSubview(llmToolRow(tool))
            }
            body.addArrangedSubview(divider())
            body.addArrangedSubview(label("Дополнительные параметры", size: 17, weight: .medium, color: Palette.ink))
            body.addArrangedSubview(wrappedLabel("Обычно не нужны — всё работает с пустыми полями. «Аргументы» — флаги командной строки, которые добавляются к запуску CLI как есть (как в терминале): например, уровень рассуждений или профиль. «Provider» у Pi и oh-my-pi — внутренний поставщик модели (anthropic, openai, google…), если нужно переопределить настроенный в самом CLI. Модель берётся из общего поля «Модель» выше.", size: 12, color: Palette.muted))
            for tool in Self.llmCliProviders {
                let argsField = editableText(defaults.string(forKey: "llm.\(tool.prefix)Args") ?? "", key: "llm.\(tool.prefix)Args", placeholder: Self.llmArgsExamples[tool.prefix] ?? "")
                argsField.toolTip = L10n.text("Флаги командной строки, добавляются к запуску как есть. Пример: ") + (Self.llmArgsExamples[tool.prefix] ?? "")
                var fields: [NSView] = [settingsField(L10n.format("%@ — аргументы", tool.name), control: argsField)]
                if tool.hasProvider {
                    let providerField = editableText(defaults.string(forKey: "llm.\(tool.prefix)Provider") ?? "", key: "llm.\(tool.prefix)Provider", placeholder: "по умолчанию из конфига CLI")
                    providerField.toolTip = L10n.text("Внутренний поставщик модели: anthropic, openai, google, openrouter… Пусто — как настроено в ") + tool.name
                    fields.append(settingsField(L10n.format("%@ — поставщик модели", tool.name), control: providerField))
                }
                body.addArrangedSubview(fields.count == 1 ? fields[0] : equalColumns(fields, spacing: 20))
            }
            body.addArrangedSubview(divider())
            body.addArrangedSubview(wrappedLabel("«Другое» — любая своя команда. Промпт передаётся последним аргументом и одновременно в stdin; напишите {stdin} в аргументах, чтобы передавать только через stdin. Ответ читается из stdout.", size: 12, color: Palette.muted))
            body.addArrangedSubview(equalColumns([
                settingsField("Другое — команда", control: editableText(defaults.string(forKey: "llm.otherPath") ?? "", key: "llm.otherPath", placeholder: "/usr/local/bin/my-llm")),
                settingsField("Другое — аргументы", control: editableText(defaults.string(forKey: "llm.otherArgs") ?? "", key: "llm.otherArgs", placeholder: "--model x {stdin}"))
            ], spacing: 20))
            let allowTools = toggleRow("Разрешить инструменты и сессии агента", key: "llm.allowTools", defaultValue: false)
            allowTools.toolTip = L10n.text("Codex требует явного разрешения инструментов и сессий. Дополнительные аргументы и сторонние CLI могут менять поведение.")
            body.addArrangedSubview(allowTools)
            body.addArrangedSubview(wrappedLabel("Codex запускается только с разрешением инструментов и сессий. Другие CLI и дополнительные аргументы могут менять поведение; проверяйте их настройки. Ключ API хранится в Связке ключей.", size: 12, color: Palette.muted))
            refreshLLMToolRows()
            refreshLLMTools(fresh: false)
        case "API":
            body.addArrangedSubview(wrappedLabel("Отдельный REST API запускается из api.py. Нативный клиент не запускает сервер и не проверяет его доступность.", size: 13, color: Palette.body))
            body.addArrangedSubview(divider())
            body.addArrangedSubview(label("Не подключён", size: 17, weight: .medium, color: Palette.body))
            body.addArrangedSubview(settingsField("Адрес в примерах · не настройка подключения", control: label("http://127.0.0.1:8000", size: 15, color: Palette.ink)))
            body.addArrangedSubview(horizontal([button("Скопировать URL", action: #selector(copyAPIURL(_:))), button("Открыть документацию", action: #selector(openDocumentation(_:)))], spacing: 12))
            body.addArrangedSubview(wrappedLabel("Для запросов требуется заголовок Authorization: Bearer <ключ> (X-API-Key принимается как устаревший вариант). Примеры Python, cURL и JavaScript доступны в разделе API основного меню.", size: 13, color: Palette.body))
        case "Пути":
            body.addArrangedSubview(wrappedLabel("Хранение результатов и визуальные эффекты приложения.", size: 13, color: Palette.body))
            body.addArrangedSubview(divider())
            body.addArrangedSubview(settingsField("Папка результатов", control: editablePath(outputPathText, key: "output.path", placeholder: "Рядом с исходным файлом")))
            body.addArrangedSubview(toggleRow("Liquid Glass", key: "settings.liquidGlass", defaultValue: true))
        case "Обновления":
            buildUpdates(into: body)
        case "О приложении":
            body.spacing = 12
            let releaseVersion = (Bundle.main.object(forInfoDictionaryKey: "GigaAMReleaseVersion") as? String)
                ?? (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String)
                ?? "—"
            body.addArrangedSubview(label("GigaAM GUI", size: 22, weight: .medium, color: Palette.ink))
            body.addArrangedSubview(wrappedLabel("Распознавание речи в аудио и видео с помощью GigaAM и TinyASR.", size: 14, color: Palette.body))
            body.addArrangedSubview(divider())
            body.addArrangedSubview(settingsField("Версия приложения", control: label(releaseVersion, size: 15, color: Palette.ink)))
            body.addArrangedSubview(divider())
            body.addArrangedSubview(label("Модели и лицензии", size: 17, weight: .medium, color: Palette.ink))
            body.addArrangedSubview(vertical([
                wrappedLabel("SaluteDevices / GigaAM — MIT (код модели)", size: 14, color: Palette.ink),
                wrappedLabel("TinyASR — Apache-2.0", size: 14, color: Palette.ink),
                wrappedLabel("TinyLID — GPL-3.0 (определение языка)", size: 14, color: Palette.ink),
                wrappedLabel("Авторы TinyASR и TinyLID: dkaraush и соавторы.", size: 13, color: Palette.body),
                wrappedLabel("Исходный код GigaAM GUI — MIT. Сборки с TinyASR или TinyLID — GPLv3.", size: 13, color: Palette.body)
            ], spacing: 7))
            body.addArrangedSubview(horizontal([
                button("Тексты лицензий", action: #selector(openLicenses(_:))),
                button("Условия распространения", action: #selector(openDistribution(_:))), flexibleSpace()
            ], spacing: 10))
            body.addArrangedSubview(horizontal([
                button("Проверить обновления…", action: #selector(checkUpdates(_:))),
                button("Проект на GitHub", action: #selector(openProject(_:))), flexibleSpace()
            ], spacing: 10))
            body.addArrangedSubview(divider())
            body.addArrangedSubview(label("Разработчики приложения", size: 12, color: Palette.muted))
            let developers = ["dubr1k", "Baggrisha"].map { name in
                let link = button(name, action: #selector(openDeveloper(_:)))
                link.identifier = NSUserInterfaceItemIdentifier(name)
                link.toolTip = "https://github.com/\(name)"
                return link
            }
            body.addArrangedSubview(horizontal(developers + [flexibleSpace()], spacing: 12))
            body.addArrangedSubview(wrappedLabel("Импорт медиа, распознавание, live-захват и LLM используют встроенные Python-сервисы проекта; звук захватывает само приложение.", size: 13, color: Palette.body))
        default: break
        }
        // The panel is as tall as the window allows; a body taller than that (the LLM
        // tools table, or any page in a short window) scrolls inside the panel
        // instead of stretching the page. 24 + 6 pt body inset = 30 pt.
        embed(scrollable(body), in: surface.contentView, inset: 24, fillHeight: true)
        return surface
    }

    private func settingsCategoryButton(_ title: String, selected: Bool) -> NSButton {
        let button = NavigationRowButton(title: L10n.text(title), target: self, action: #selector(selectSettingsCategory(_:)))
        button.identifier = NSUserInterfaceItemIdentifier("settings.category.\(title)")
        button.isBordered = false
        button.bezelStyle = .regularSquare
        button.alignment = .left
        button.font = NSFont.systemFont(ofSize: 14, weight: .medium)
        button.wantsLayer = true
        button.layer?.cornerRadius = 9
        button.widthAnchor.constraint(equalToConstant: 224).isActive = true
        button.heightAnchor.constraint(equalToConstant: 38).isActive = true
        settingsCategoryButtons[title] = button
        button.contentTintColor = selected ? Palette.ink : Palette.body
        button.layer?.backgroundColor = (selected ? Palette.selection : .clear).cgColor
        return button
    }

    private func applySettingsCategorySelection(_ selectedTitle: String) {
        guard let settingsDetail, settingsCategoryButtons[selectedTitle] != nil else { return }
        window.makeFirstResponder(nil)
        defaults.set(selectedTitle, forKey: "settings.category")
        for (title, button) in settingsCategoryButtons {
            let isSelected = title == selectedTitle
            button.contentTintColor = isSelected ? Palette.blue : Palette.body
            button.layer?.backgroundColor = (isSelected ? Palette.selection : .clear).cgColor
        }
        settingsDetail.subviews.forEach { $0.removeFromSuperview() }
        embed(settingsPage(selectedTitle), in: settingsDetail, inset: 0, fillHeight: true)
    }

    @objc func openAbout(_ sender: Any?) {
        guard !isClosing else { return }
        defaults.set("О приложении", forKey: "settings.category")
        show(page: .settings)
        window.makeKeyAndOrderFront(nil)
    }

    @objc private func openLicenses(_ sender: Any?) {
        if let url = URL(string: "https://github.com/dubr1k/GigaAMGUI/tree/main/licenses") {
            NSWorkspace.shared.open(url)
        }
    }

    @objc private func openDistribution(_ sender: Any?) {
        if let url = URL(string: "https://github.com/dubr1k/GigaAMGUI/blob/main/licenses/TinyASR-distribution.md") {
            NSWorkspace.shared.open(url)
        }
    }

    @objc private func openProject(_ sender: Any?) {
        guard let url = URL(string: "https://github.com/dubr1k/GigaAMGUI") else { return }
        NSWorkspace.shared.open(url)
    }

    @objc private func openDeveloper(_ sender: NSButton) {
        guard let name = sender.identifier?.rawValue,
              ["Baggrisha", "dubr1k"].contains(name),
              let url = URL(string: "https://github.com/\(name)") else { return }
        NSWorkspace.shared.open(url)
    }

    @objc private func selectSettingsCategory(_ sender: NSButton) {
        guard let rawValue = sender.identifier?.rawValue,
              rawValue.hasPrefix("settings.category.") else { return }
        applySettingsCategorySelection(String(rawValue.dropFirst("settings.category.".count)))
        refreshProcessingControls()
    }
}
