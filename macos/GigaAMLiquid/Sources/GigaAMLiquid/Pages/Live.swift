import AppKit
import GigaAMLiquidCore

/// The Live page: capture sources, the live session job, its transcript and
/// the assistant's questions.
extension AppController {
    private func liveLanguageStatus() -> String {
        [LiveSource.mic, .system].compactMap { source in
            liveLanguages[source].map { language in
                let title = source == .mic ? L10n.text("Микрофон") : L10n.text("Системный звук")
                return "\(title): \(language.uppercased())"
            }
        }.joined(separator: " · ")
    }

    func buildLive(into content: NSStackView) {
        content.detachesHiddenViews = true
        liveContentStack = content

        // Compact recording strip always visible above the transcript.
        let recorderBar = GlassView(radius: 16)
        recorderBar.translatesAutoresizingMaskIntoConstraints = false
        let start = compactIconButton("record.circle", hint: "Начать запись", identifier: "live.start", action: #selector(startLive(_:)), size: 34)
        liveStartButton = start
        let pause = compactIconButton("pause.fill", hint: "Приостановить запись", identifier: "live.pause", action: #selector(pauseLive(_:)), size: 34)
        livePauseButton = pause
        let stop = compactIconButton("stop.fill", hint: "Остановить запись", identifier: "live.stop", action: #selector(stopLive(_:)), size: 34)
        liveStopButton = stop
        let reveal = compactIconButton("folder", hint: "Открыть папку сессии", identifier: "live.reveal", action: #selector(revealLiveSession(_:)), size: 34)
        liveRevealButton = reveal
        let transport = horizontal([start, pause, stop, reveal], spacing: 6)
        transport.detachesHiddenViews = true
        transport.setContentHuggingPriority(.required, for: .horizontal)
        transport.setContentCompressionResistancePriority(.required, for: .horizontal)

        let clock = label("00:00:00", size: 20, weight: .medium, color: Palette.ink)
        clock.font = NSFont.monospacedDigitSystemFont(ofSize: 20, weight: .medium)
        clock.identifier = NSUserInterfaceItemIdentifier("live.clock")
        clock.setContentHuggingPriority(.required, for: .horizontal)
        clock.setContentCompressionResistancePriority(.required, for: .horizontal)
        liveClockLabel = clock

        let status = label("Запись не начата", size: 12, color: Palette.body)
        status.identifier = NSUserInterfaceItemIdentifier("live.status")
        liveStatusLabel = status
        let folderPath = label("", size: 11, color: Palette.muted)
        folderPath.identifier = NSUserInterfaceItemIdentifier("live.folderPath")
        folderPath.lineBreakMode = .byTruncatingMiddle
        folderPath.isSelectable = true
        liveFolderLabel = folderPath
        let statusStack = vertical([status, folderPath], spacing: 2)
        statusStack.setContentHuggingPriority(.defaultLow, for: .horizontal)
        statusStack.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)

        let meter = LiveWaveformView()
        meter.heightAnchor.constraint(equalToConstant: 28).isActive = true
        let minMeter = meter.widthAnchor.constraint(greaterThanOrEqualToConstant: 64)
        minMeter.priority = .defaultHigh
        minMeter.isActive = true
        let maxMeter = meter.widthAnchor.constraint(lessThanOrEqualToConstant: 150)
        maxMeter.priority = .defaultHigh
        maxMeter.isActive = true
        meter.setContentHuggingPriority(.defaultLow, for: .horizontal)
        meter.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        meter.setAccessibilityLabel(L10n.text("Уровень сигнала"))
        liveLevelView = meter

        let paramsToggle = compactIconButton("slider.horizontal.3", hint: "Параметры записи", identifier: "live.parameters.toggle", action: #selector(toggleLiveParameters(_:)), size: 32)
        liveParametersToggleButton = paramsToggle

        let barRow = NSStackView(views: [transport, clock, statusStack, meter, paramsToggle])
        barRow.orientation = .horizontal
        barRow.alignment = .centerY
        barRow.distribution = .fill
        barRow.detachesHiddenViews = true
        barRow.spacing = 10
        barRow.translatesAutoresizingMaskIntoConstraints = false
        recorderBar.contentView.addSubview(barRow)
        NSLayoutConstraint.activate([
            barRow.leadingAnchor.constraint(equalTo: recorderBar.leadingAnchor, constant: 14),
            barRow.trailingAnchor.constraint(equalTo: recorderBar.trailingAnchor, constant: -14),
            barRow.topAnchor.constraint(equalTo: recorderBar.topAnchor, constant: 10),
            barRow.bottomAnchor.constraint(equalTo: recorderBar.bottomAnchor, constant: -10)
        ])
        content.addArrangedSubview(recorderBar)

        // Collapsible audio source and export parameters drawer.
        let source = card("Источник аудио", dense: true)
        let sourceBody = contentStack(source)
        sourceBody.spacing = 6
        let devices = MicrophoneCapture.devices()
        liveDeviceIDs = ["default"] + devices.map(\.id)
        let microphone = popup([L10n.text("По умолчанию")] + devices.map(\.name), key: "live.microphone")
        if let stored = defaults.string(forKey: "live.microphone"), let index = liveDeviceIDs.firstIndex(of: stored) { microphone.selectItem(at: index) }
        sourceBody.addArrangedSubview(equalColumns([
            compactField("Микрофон", control: microphone),
            compactField("Модель", control: popup(SettingsSchema.availableModels, key: "settings.model"))
        ], spacing: 8))
        // Live speaker estimates are not offered: no backend implements them, and a
        // session started with them had no speakers at all.
        let diarizationMode = popup(SettingsSchema.liveDiarizationModes.map(\.title), key: "live.diarizationMode")
        diarizationMode.toolTip = L10n.text("Оценка спикеров во время записи пока недоступна: спикеры размечаются после остановки.")
        sourceBody.addArrangedSubview(equalColumns([
            compactField("Диаризация", control: diarizationMode),
            compactField("Движок", control: popup(SettingsSchema.availableDiarizationEngines, key: "live.diarizationEngine"))
        ], spacing: 8))
        sourceBody.addArrangedSubview(compactField("Язык речи (TinyASR)", control: asrLanguagePopup()))
        sourceBody.addArrangedSubview(toggleRow("Системный звук", key: "live.systemAudio", defaultValue: false))
        sourceBody.addArrangedSubview(toggleRow("Записывать микрофон", key: "live.recordMic", defaultValue: true))
        sourceBody.addArrangedSubview(toggleRow("Записывать системный звук", key: "live.recordSystem", defaultValue: false))
        let languageLabel = label(liveLanguageStatus(), size: 11, color: Palette.muted)
        liveLanguageLabel = languageLabel
        sourceBody.addArrangedSubview(languageLabel)

        let parameters = card("Параметры", dense: true)
        let parametersBody = contentStack(parameters)
        parametersBody.spacing = 5
        parametersBody.addArrangedSubview(equalColumns([
            checkbox("TXT (.txt)", key: "live.txt", defaultValue: true),
            checkbox("Таймкоды", key: "live.timestamps", defaultValue: false)
        ], spacing: 8))
        parametersBody.addArrangedSubview(equalColumns([
            checkbox("Markdown", key: "live.md", defaultValue: false),
            checkbox("SRT (.srt)", key: "live.srt", defaultValue: true)
        ], spacing: 8))
        parametersBody.addArrangedSubview(checkbox("VTT (.vtt)", key: "live.vtt", defaultValue: false))
        // The diarization titles do not fit a half-width column of this card
        // ("Диар. + таймкоды" was truncated to "Диар. +"); give them full rows
        // like the processing page does.
        parametersBody.addArrangedSubview(checkbox("Диаризация (.txt)", key: "live.diarize", defaultValue: false))
        parametersBody.addArrangedSubview(checkbox("Диар. + таймкоды", key: "live.diarizeTimestamps", defaultValue: false))
        parametersBody.addArrangedSubview(equalColumns([
            compactField("Строк в блоке", control: popup(SettingsSchema.subtitleLines, key: "live.lines")),
            compactField("Символов", control: popup(SettingsSchema.subtitleCharacters, key: "live.characters"))
        ], spacing: 8))
        parametersBody.addArrangedSubview(toggleRow("Разбивать по предложениям", key: "live.sentences", defaultValue: true))
        let folder = editablePath(liveSessionRootText, key: "live.sessionRoot", placeholder: "Папка сессий")
        folder.font = NSFont.systemFont(ofSize: 12)
        folder.setAccessibilityLabel(L10n.text("Папка сессий"))
        liveRootField = folder
        let chooseRoot = button("Выбрать", action: #selector(chooseLiveSessionRoot(_:)), height: 28)
        chooseRoot.identifier = NSUserInterfaceItemIdentifier("live.chooseRoot")
        chooseRoot.widthAnchor.constraint(equalToConstant: 76).isActive = true
        parametersBody.addArrangedSubview(compactField("Папка сессий", control: fillRow([folder, chooseRoot], spacing: 6)))

        let parametersPanel = NSStackView(views: [source, parameters])
        parametersPanel.orientation = .horizontal
        parametersPanel.alignment = .top
        parametersPanel.distribution = .fill
        parametersPanel.spacing = 12
        parametersPanel.identifier = NSUserInterfaceItemIdentifier("live.parameters.panel")
        parametersPanel.setContentHuggingPriority(.required, for: .vertical)
        parametersPanel.setContentCompressionResistancePriority(.required, for: .vertical)
        source.setContentHuggingPriority(.defaultLow, for: .horizontal)
        source.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        let paramsWidth = parameters.widthAnchor.constraint(equalToConstant: 290)
        paramsWidth.isActive = true
        liveParametersPanel = parametersPanel
        liveSourceCard = source
        liveParametersCard = parameters
        liveParametersCardWidthConstraint = paramsWidth
        // Constraints for an earlier Live page can still be active while it is offscreen.
        liveSourceWidthEqualConstraint = nil
        liveParametersFullWidthConstraint = nil
        content.addArrangedSubview(parametersPanel)
        liveParametersWidthConstraint = content.constraints.first {
            ($0.firstItem === parametersPanel || $0.secondItem === parametersPanel) && $0.firstAttribute == .width
        }
        refreshLiveFolderLabel()

        let scaleButton = transcriptScaleButton(identifier: "live.textScale")
        liveScaleButton = scaleButton
        let transcript = card("Стенограмма Live", trailing: scaleButton, dense: true)
        let transcriptBody = contentStack(transcript)
        transcriptBody.detachesHiddenViews = true
        transcriptBody.spacing = 8
        let editor = stretchy(textEditor("", key: nil, height: nil, minHeight: 160))
        liveTranscriptView = editor.documentView as? NSTextView
        liveTranscriptRenderer.reset()  // a new view: render everything once
        liveTranscriptView?.isEditable = false
        liveTranscriptView?.isSelectable = true
        liveTranscriptView?.identifier = NSUserInterfaceItemIdentifier("live.transcript")
        liveTranscriptView?.setAccessibilityLabel(L10n.text("Стенограмма Live"))
        applyTranscriptFont(to: liveTranscriptView, preserveScroll: false)
        transcriptBody.addArrangedSubview(editor)
        renderLiveTranscript()
        let question = editableText("", key: "live.question", placeholder: "Вопрос ассистенту по текущей записи")
        question.heightAnchor.constraint(equalToConstant: 34).isActive = true
        question.setContentHuggingPriority(.defaultLow, for: .horizontal)
        question.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        liveQuestionField = question
        let ask = button("Спросить", primary: true, action: #selector(askLive(_:)), height: 34)
        ask.identifier = NSUserInterfaceItemIdentifier("live.ask")
        ask.setContentHuggingPriority(.required, for: .horizontal)
        ask.setContentCompressionResistancePriority(.required, for: .horizontal)
        liveAskButton = ask
        // Not «Отменить»: that key is the Edit menu's Undo.
        let cancelAsk = button("Отменить вопрос", action: #selector(cancelAskLive(_:)), height: 34)
        cancelAsk.identifier = NSUserInterfaceItemIdentifier("live.askCancel")
        cancelAsk.setContentHuggingPriority(.required, for: .horizontal)
        cancelAsk.setContentCompressionResistancePriority(.required, for: .horizontal)
        liveAskCancelButton = cancelAsk
        let askRow = horizontal([question, ask, cancelAsk], spacing: 8)
        askRow.detachesHiddenViews = true
        transcriptBody.addArrangedSubview(askRow)
        let answer = textEditor(liveAnswerText, key: nil, height: 96)
        liveAnswerScroll = answer
        liveAnswerView = answer.documentView as? NSTextView
        liveAnswerView?.isEditable = false
        liveAnswerView?.identifier = NSUserInterfaceItemIdentifier("live.answer")
        liveAnswerView?.setAccessibilityLabel(L10n.text("Ответ ассистента"))
        transcriptBody.addArrangedSubview(answer)
        liveAnswerWidthConstraint = transcriptBody.constraints.first {
            ($0.firstItem === answer || $0.secondItem === answer) && $0.firstAttribute == .width
        }
        transcriptBody.bottomAnchor.constraint(equalTo: transcript.bottomAnchor, constant: -12).isActive = true
        content.addArrangedSubview(stretchy(transcript))

        let size = window?.contentLayoutRect.size ?? NSSize(width: 1280, height: 720)
        updateLiveResponsiveLayout(windowSize: size)
        refreshLiveControls()
        refreshLiveClock()
    }

    func updateLiveResponsiveLayout(windowSize: NSSize) {
        guard let panel = liveParametersPanel else { return }
        let width = Double(windowSize.width)
        let height = Double(windowSize.height)
        let autoCollapsed = ReadingLayoutPolicy.shouldCollapseLiveParameters(windowWidth: width, windowHeight: height)
        if lastAutoCollapsedLiveParameters != autoCollapsed {
            lastAutoCollapsedLiveParameters = autoCollapsed
            liveParametersUserCollapsed = nil
        }
        let collapsed = liveParametersUserCollapsed ?? autoCollapsed
        applyLiveParametersCollapsed(collapsed)

        let stackVertically = windowSize.width < 960
        panel.orientation = stackVertically ? .vertical : .horizontal
        if stackVertically {
            liveParametersCardWidthConstraint?.isActive = false
            if liveSourceWidthEqualConstraint == nil {
                liveSourceWidthEqualConstraint = liveSourceCard?.widthAnchor.constraint(equalTo: panel.widthAnchor)
                liveParametersFullWidthConstraint = liveParametersCard?.widthAnchor.constraint(equalTo: panel.widthAnchor)
            }
            liveSourceWidthEqualConstraint?.isActive = true
            liveParametersFullWidthConstraint?.isActive = true
        } else {
            liveSourceWidthEqualConstraint?.isActive = false
            liveParametersFullWidthConstraint?.isActive = false
            liveParametersCardWidthConstraint?.isActive = true
        }
        liveLevelView?.isHidden = windowSize.width < 740
    }

    private func applyLiveParametersCollapsed(_ collapsed: Bool) {
        guard let panel = liveParametersPanel else { return }
        panel.isHidden = collapsed
        if !collapsed, let content = liveContentStack, panel.superview === content {
            if liveParametersWidthConstraint?.isActive != true {
                let constraint = panel.widthAnchor.constraint(equalTo: content.widthAnchor)
                constraint.isActive = true
                liveParametersWidthConstraint = constraint
            }
        }
        liveParametersToggleButton?.state = collapsed ? .off : .on
    }

    @objc func toggleLiveParameters(_ sender: Any?) {
        guard let panel = liveParametersPanel else { return }
        let nextCollapsed = !panel.isHidden
        liveParametersUserCollapsed = nextCollapsed
        applyLiveParametersCollapsed(nextCollapsed)
        window?.contentView?.layoutSubtreeIfNeeded()
    }

    private func refreshLiveAnswerVisibility() {
        guard let answer = liveAnswerScroll else { return }
        let hidden = liveAnswerText.isEmpty && !liveAsking
        answer.isHidden = hidden
        if !hidden, let body = answer.superview as? NSStackView {
            if liveAnswerWidthConstraint?.isActive != true {
                let constraint = answer.widthAnchor.constraint(equalTo: body.widthAnchor)
                constraint.isActive = true
                liveAnswerWidthConstraint = constraint
            }
        }
    }

    // MARK: - Session

    private var liveExports: [String: Any] {
        [
            "txt": enabledOption("live.txt", defaultValue: true),
            "txt_timecodes": enabledOption("live.timestamps", defaultValue: false),
            "txt_diarize": enabledOption("live.diarize", defaultValue: false),
            "txt_diarize_timecodes": enabledOption("live.diarizeTimestamps", defaultValue: false),
            "md": enabledOption("live.md", defaultValue: false),
            "srt": enabledOption("live.srt", defaultValue: true),
            "vtt": enabledOption("live.vtt", defaultValue: false),
            "sentence_split": enabledOption("live.sentences", defaultValue: true),
            "max_line_count": Int(option("live.lines", values: SettingsSchema.subtitleLines)) ?? 2,
            "max_line_width": Int(option("live.characters", values: SettingsSchema.subtitleCharacters)) ?? 64
        ]
    }

    /// Like `outputPathText`: an empty field means the default folder.
    private var liveSessionRootText: String {
        let stored = (defaults.string(forKey: "live.sessionRoot") ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return stored.isEmpty ? "~/Documents/GigaAM/live" : stored
    }

    private var liveSessionRoot: URL? {
        let path = (liveSessionRootText as NSString).expandingTildeInPath
        guard path.hasPrefix("/"), !path.contains("\0") else { return nil }
        return URL(fileURLWithPath: path, isDirectory: true).standardizedFileURL
    }

    @objc private func startLive(_ sender: Any?) {
        window.makeFirstResponder(nil)
        if liveState == "paused" { liveJob?.resume(); return }
        guard liveJob == nil, transcriptionJob == nil, mediaDownloadJob == nil, llmJob == nil, !isClosing else {
            showNotice("Не удалось начать запись", "Дождитесь завершения текущей обработки.")
            return
        }
        guard let root = liveSessionRoot else { showNotice("Не удалось начать запись", "Укажите абсолютный путь к папке сессий."); return }
        do { try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true) }
        catch { showNotice("Не удалось начать запись", error.localizedDescription); return }
        let wantsSystem = enabledOption("live.systemAudio", defaultValue: false)
        liveStatusLabel?.stringValue = L10n.text("Запрос доступа к микрофону…")
        MicrophoneCapture.requestAccess { [weak self] granted in
            guard let self, !self.isClosing, self.liveJob == nil else { return }
            guard granted else {
                self.liveStatusLabel?.stringValue = L10n.text("Запись не начата")
                self.showNotice("Нет доступа к микрофону", "Разрешите доступ в Системных настройках → Конфиденциальность и безопасность → Микрофон.")
                return
            }
            if wantsSystem, !SystemAudioCapture.requestAccess() {
                self.liveStatusLabel?.stringValue = L10n.text("Запись не начата")
                self.showNotice("Нет доступа к системному звуку", "Разрешите «Запись экрана и системного звука» для GigaAMLiquid в Системных настройках → Конфиденциальность и безопасность.")
                return
            }
            self.launchLive(root: root, withSystem: wantsSystem)
        }
    }

    private func launchLive(root: URL, withSystem: Bool) {
        var settings = LiveSessionSettings(sessionRoot: root, sources: withSystem ? [.mic, .system] : [.mic])
        let device = defaults.string(forKey: "live.microphone") ?? "default"
        settings.microphoneDeviceID = device == "default" ? nil : device
        settings.diarizationMode = SettingsSchema.liveDiarizationMode(stored: defaults.string(forKey: "live.diarizationMode"))
        settings.diarizationBackend = option("live.diarizationEngine", values: SettingsSchema.availableDiarizationEngines)
        settings.recordMic = enabledOption("live.recordMic", defaultValue: true)
        settings.recordSystem = enabledOption("live.recordSystem", defaultValue: false)
        settings.exports = liveExports
        settings.backend = option("settings.backend", values: SettingsSchema.backends)
        settings.model = option("settings.model", values: SettingsSchema.availableModels)
        settings.asrLanguage = option("settings.asrLanguage", values: SettingsSchema.asrLanguages)
        if settings.model == SettingsSchema.tinyASRModel { settings.backend = "auto" }
        settings.onnxProvider = option("settings.onnxProvider", values: SettingsSchema.onnxProviders)
        do { settings.hfToken = try storedHFToken() } catch {
            liveStatusLabel?.stringValue = L10n.text("Запись не начата")
            showNotice("Не удалось начать запись", error.localizedDescription)
            return
        }
        // Captures forward audio to the job, which owns them: the job hands them a
        // sink that holds it weakly, so a finished session (worker, AVAudioEngine) is freed.
        let microphoneID = settings.microphoneDeviceID
        let created = LiveSessionJob(settings: settings, makeCaptures: { forward in
            var captures: [LiveCaptureSource] = [MicrophoneCapture(deviceID: microphoneID, onEvent: forward)]
            if withSystem { captures.append(SystemAudioCapture(onEvent: forward)) }
            return captures
        }, onEvent: { [weak self] event in self?.receiveLiveEvent(event) })
        liveJob = created
        liveSessionDir = nil
        refreshLiveFolderLabel()
        liveFinals = []
        liveFinalsRevision += 1
        liveDraftTracker.reset()
        livePartials = [:]
        liveAnswerText = ""
        liveAnswerView?.string = ""
        // The clock starts with capture, once the model is loaded.
        liveStartedAt = nil
        refreshLiveClock()
        liveTimer?.invalidate()
        liveTimer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in self?.refreshLiveClock() }
        liveState = "starting"
        liveStatusLabel?.stringValue = L10n.text("Запуск…")
        processingLog.clear()
        refreshLiveControls()
        refreshProcessingControls()
        renderLiveTranscript()
        created.start()
    }

    func refreshLiveFolderLabel() {
        func short(_ url: URL) -> String { (url.path as NSString).abbreviatingWithTildeInPath }
        let root = liveSessionRoot
        let text: String
        if let directory = liveSessionDir {
            text = L10n.text(liveJob == nil ? "Сохранено в " : "Запись в ") + short(directory)
        } else if let root {
            text = L10n.text("Сохраняется в ") + short(root)
        } else {
            text = L10n.text("Укажите абсолютный путь к папке сессий.")
        }
        liveFolderLabel?.stringValue = text
        liveRootField?.toolTip = root?.path ?? liveRootField?.stringValue
        let hint = L10n.text("Каждая запись сохраняется в свою папку ГГГГ-ММ-ДД_ЧЧ-ММ-СС: транскрипт, субтитры и аудио.")
        liveFolderLabel?.toolTip = [(liveSessionDir ?? root)?.path, hint].compactMap { $0 }.joined(separator: "\n")
    }

    @objc private func revealLiveSession(_ sender: Any?) {
        if let directory = liveSessionDir, FileManager.default.fileExists(atPath: directory.path) {
            NSWorkspace.shared.open(directory)
            return
        }
        guard let root = liveSessionRoot else {
            showNotice("Не удалось открыть папку", "Укажите абсолютный путь к папке сессий.")
            return
        }
        do { try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true) }
        catch { showNotice("Не удалось открыть папку", error.localizedDescription); return }
        NSWorkspace.shared.open(root)
    }

    @objc private func chooseLiveSessionRoot(_ sender: Any?) {
        guard liveJob == nil, !isClosing else { return }
        // A focused root field would write its old text back over the pick when
        // it ends editing.
        window.makeFirstResponder(nil)
        let panel = NSOpenPanel()
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.canCreateDirectories = true
        panel.allowsMultipleSelection = false
        panel.directoryURL = liveSessionRoot
        panel.beginSheetModal(for: window) { [weak self] response in
            guard response == .OK, let url = panel.url, let self else { return }
            self.defaults.set(url.path, forKey: "live.sessionRoot")
            self.liveRootField?.stringValue = (url.path as NSString).abbreviatingWithTildeInPath
            self.liveSessionDir = nil
            self.refreshLiveFolderLabel()
        }
    }

    @objc private func pauseLive(_ sender: Any?) { liveJob?.pause() }

    @objc private func stopLive(_ sender: Any?) {
        guard let job = liveJob, liveState != "stopping" else { return }
        // Recording ends now; the worker can still drain recognition and write exports.
        liveState = "stopping"
        liveTimer?.invalidate()
        liveTimer = nil
        liveLevelView?.reset()
        liveStatusLabel?.stringValue = L10n.text("Остановка…")
        refreshLiveControls()
        job.stop()
    }

    @objc private func askLive(_ sender: Any?) {
        guard let job = liveJob else { return }
        let question = (liveQuestionField?.stringValue ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !question.isEmpty else { return }
        let settings: [String: Any]
        do { settings = try llmSettings() } catch { showNotice("LLM не настроена", error.localizedDescription); return }
        guard !liveAsking else { return }
        liveAsking = true
        liveAnswerText = ""
        liveAnswerView?.string = L10n.text("Ассистент отвечает…")
        refreshLiveControls()
        job.ask(question, settings: settings)
    }

    @objc private func cancelAskLive(_ sender: Any?) { liveJob?.cancelAsk() }

    private func receiveLiveEvent(_ event: LiveSessionEvent) {
        switch event {
        case .loading:
            liveStatusLabel?.stringValue = L10n.text("Загрузка модели распознавания… Запись начнётся, когда она будет готова.")
        case .status(let state, _, let failed, let sessionDir):
            if let sessionDir, sessionDir != liveSessionDir {
                liveSessionDir = sessionDir
                refreshLiveFolderLabel()
            }
            // The local stop latch is authoritative until the terminal result arrives:
            // queued recording statuses must not make the UI look active again.
            guard liveState != "stopping" else { return }
            liveState = state
            if state == "recording", liveStartedAt == nil {
                liveStartedAt = Date()
                refreshLiveClock()
            }
            if !failed.isEmpty {
                liveStatusLabel?.stringValue = L10n.text("Источник недоступен: ") + failed.map(\.rawValue).joined(separator: ", ")
            } else {
                // Every CaptureState of src/live/types.py; an unknown state shows as is.
                let titles = ["idle": "Ожидание", "starting": "Запуск…", "recording": "Идёт запись", "paused": "Пауза",
                              "stopping": "Остановка…", "stopped": "Остановлено", "failed": "Захват не удался"]
                liveStatusLabel?.stringValue = L10n.text(titles[state] ?? state)
            }
            refreshLiveControls()
        case .partial(let id, let revision, let source, _, let text):
            guard liveDraftTracker.applyPartial(source: source.rawValue, id: id, revision: revision, text: text) else { return }
            livePartials[source] = text
            renderLiveTranscript()
        case .final(let id, let revision, let source, let sampleStart, let sampleEnd, let text, let speaker, let language, let words):
            guard liveDraftTracker.applyFinal(source: source.rawValue, id: id, revision: revision) else { return }
            if let language {
                liveLanguages[source] = language
                liveLanguageLabel?.stringValue = liveLanguageStatus()
            }
            // Only this source's draft is settled; the other source may still be talking.
            if liveDraftTracker.draft(for: source.rawValue) == nil {
                livePartials.removeValue(forKey: source)
            }
            let firstFinal = liveFinals.isEmpty
            let entry = (id: id, revision: revision, source: source, sampleStart: sampleStart, sampleEnd: sampleEnd,
                         text: text, speaker: speaker, words: words)
            if let index = liveFinals.firstIndex(where: { $0.id == id }) {
                liveFinals[index] = entry
                liveFinalsRevision += 1
            } else { liveFinals.append(entry) }
            renderLiveTranscript()
            if firstFinal { refreshLiveControls() }  // the assistant needs at least one final
        case .level(_, let rms):
            if liveState == "recording" { liveLevelView?.append(level: Double(min(1, rms * 4))) }
        case .captureEvent(let source, let kind, let detail):
            // The status line holds the recording state; an idle gap of a silent
            // system-audio loopback replaced it with "idle gap=3.512s" every time.
            switch LiveCaptureNotice.classify(kind: kind, detail: detail) {
            case .logOnly: break
            case .detail: liveStatusLabel?.stringValue = detail
            case .droppedAudio(let seconds):
                liveStatusLabel?.stringValue = L10n.format("Worker не успевает обрабатывать звук (%@): пропущено %@ с.",
                                                           source.rawValue, String(format: "%.1f", seconds))
            }
            appendLogLine("[live/\(kind)] \(detail)")
        case .answerChunk(_, let text):
            // The first chunk replaces "Ассистент отвечает…"; later ones are appended.
            if liveAnswerText.isEmpty { liveAnswerView?.string = text } else { liveAnswerView?.appendStreamed(text) }
            liveAnswerText += text
            scrollToTail(liveAnswerView)
        case .answer(_, let status, let text):
            switch status {
            case "complete": liveAnswerText = text
            case "cancelled": liveAnswerText = L10n.text("Запрос отменён.")
            // The worker refused the question itself (asked before the first phrase, …).
            case "rejected": liveAnswerText = L10n.text("Ассистент не ответил: ") + L10n.workerMessage(text)
            default: liveAnswerText = L10n.text("Ошибка LLM: ") + text
            }
            liveAnswerView?.string = liveAnswerText
            liveAsking = false
            refreshLiveControls()
        case .stopped(let directory, let exports, let recordings, let outcome, let playback):
            liveSessionDir = directory
            // Every file in the log — each recording segment of a long session too;
            // the status line names them as far as it reaches.
            let saved = exports + recordings
            saved.forEach { appendLogLine(L10n.format("Сохранён файл: %@", $0.path)) }
            let names = saved.map(\.lastPathComponent).joined(separator: ", ")
            let list = names.isEmpty ? "" : " · " + names
            let liveResult = buildLiveTranscriptionResult(
                directory: directory,
                exports: exports,
                recordings: recordings,
                outcome: outcome,
                playback: playback
            )
            switch outcome {
            case .saved:
                finishLive(status: L10n.text("Сессия сохранена") + list)
            case .savedWithWarning(let message):
                // A failed stage (after-stop diarization, one export) next to saved files.
                finishLive(status: L10n.format("Сессия сохранена, но не полностью: %@", message) + list)
            case .failed(let message):
                finishLive(status: L10n.text("Сессия остановлена с ошибкой: ") + message)
            }
            if let liveResult, !isClosing, !isTerminating {
                transcriptionResults.removeAll { $0.inputURL == liveResult.inputURL }
                transcriptionResults.insert(liveResult, at: 0)
                selectedResultURL = liveResult.inputURL
                selectedResultTab = "transcript"
                show(page: .result)
            }
        case .failed(let message):
            appendLogLine(message)
            finishLive(status: message)
        case .log(let message):
            appendProcessingLog(message)
        }
    }

    private func buildLiveTranscriptionResult(
        directory: URL,
        exports: [URL],
        recordings: [URL],
        outcome: LiveStopOutcome,
        playback: LiveStoppedPlayback
    ) -> NativeTranscriptionResult? {
        var outputFiles: [String: URL] = [:]
        for url in exports {
            let name = url.lastPathComponent.lowercased()
            let ext = url.pathExtension.lowercased()
            let key: String
            if name.contains("diarize") && name.contains("time") { key = "txt_diarize_timecodes" }
            else if name.contains("diarize") { key = "txt_diarize" }
            else if name.contains("time") { key = "txt_timecodes" }
            else if ext == "md" { key = "md" }
            else if ext == "srt" { key = "srt" }
            else if ext == "vtt" { key = "vtt" }
            else { key = "txt" }
            outputFiles[key] = url
        }

        let resolvedTimeline: PlaybackTimeline?
        let segmentSources: [Int: String]
        if let workerTimeline = playback.timeline, !workerTimeline.segments.isEmpty {
            resolvedTimeline = workerTimeline
            segmentSources = playback.segmentSources
        } else if !liveFinals.isEmpty {
            var rawUtterances: [[String: Any]] = []
            var sources: [Int: String] = [:]
            for (idx, item) in liveFinals.enumerated() {
                var dict: [String: Any] = [
                    "transcription": item.text,
                    "boundaries": [Double(item.sampleStart) / 16_000.0, Double(item.sampleEnd) / 16_000.0]
                ]
                if let speaker = item.speaker { dict["speaker"] = speaker }
                if !item.words.isEmpty {
                    dict["words"] = item.words.map { w in
                        ["text": w.text, "start": w.start, "end": w.end, "origin": w.origin.rawValue] as [String: Any]
                    }
                }
                rawUtterances.append(dict)
                sources[idx] = item.source.rawValue
            }
            resolvedTimeline = PlaybackTimeline.fromUtterances(rawUtterances)
            segmentSources = sources
        } else {
            resolvedTimeline = nil
            segmentSources = [:]
        }

        let transcriptText: String = {
            if let txtURL = outputFiles["txt"], let text = try? String(contentsOf: txtURL, encoding: .utf8), !text.isEmpty {
                return text
            }
            return liveFinals.map { ($0.speaker.map { "\($0): " } ?? "") + $0.text }.joined(separator: "\n")
        }()

        guard !transcriptText.isEmpty || !(resolvedTimeline?.segments.isEmpty ?? true) else { return nil }

        let primaryAudioURL: URL = {
            if playback.audioRecorded {
                if let preferred = playback.recordingManifest.preferredTrackName(),
                   let firstPath = playback.recordingManifest.tracks[preferred]?.segments.first?.path {
                    return URL(fileURLWithPath: firstPath)
                }
                if let first = recordings.first { return first }
            }
            return directory.appendingPathComponent(directory.lastPathComponent + ".live")
        }()

        let warningError: String? = {
            switch outcome {
            case .saved: return nil
            case .savedWithWarning(let msg), .failed(let msg): return msg
            }
        }()

        return NativeTranscriptionResult(
            inputURL: primaryAudioURL,
            transcript: transcriptText,
            outputFiles: outputFiles,
            error: warningError,
            metadataJSON: "",
            timeline: resolvedTimeline,
            liveManifest: playback.recordingManifest.isEmpty ? nil : playback.recordingManifest,
            segmentSources: segmentSources,
            audioRecorded: playback.audioRecorded,
            canAlignWords: playback.canAlignWords
        )
    }

    private func finishLive(status: String) {
        liveJob = nil
        liveAsking = false
        liveState = "idle"
        liveTimer?.invalidate()
        liveTimer = nil
        liveStartedAt = nil
        liveLevelView?.reset()
        liveStatusLabel?.stringValue = status
        // A draft whose final never came (too short, low confidence) is not in
        // the exports; leaving it on screen after stop misrepresented the session.
        liveDraftTracker.clearDrafts()
        livePartials.removeAll()
        liveLanguages.removeAll()
        liveLanguageLabel?.stringValue = liveLanguageStatus()
        renderLiveTranscript()
        refreshLiveFolderLabel()
        // Quitting waited for this session to end.
        let exitHandler = liveExitHandler
        liveExitHandler = nil
        liveExitDeadline?.invalidate()
        liveExitDeadline = nil
        defer { exitHandler?() }
        if isTerminating { replyWhenJobsFinished(); return }
        guard !isClosing else { return }
        refreshLiveControls()
        refreshProcessingControls()
    }

    func renderLiveTranscript() {
        guard let view = liveTranscriptView, let storage = view.textStorage else { return }
        var attrs = view.typingAttributes
        attrs[.font] = transcriptFont()
        if attrs[.foregroundColor] == nil { attrs[.foregroundColor] = Palette.ink }
        view.typingAttributes = attrs
        let finals = liveFinals.map { ($0.speaker.map { "\($0): " } ?? "") + $0.text }
        let drafts = livePartials.sorted(by: { $0.key.rawValue < $1.key.rawValue }).map { "[\($0.key.rawValue) …] \($0.value)" }
        // Appends new finals and swaps the drafts at the end; the whole text is
        // laid out again only when a shown final changes.
        liveTranscriptRenderer.render(finals: finals, revision: liveFinalsRevision, drafts: drafts,
                                      placeholder: L10n.text("Нет фрагментов. Начните запись."),
                                      into: storage, attributes: attrs)
        scrollToTail(view)
    }

    private func refreshLiveClock() {
        guard let started = liveStartedAt else { liveClockLabel?.stringValue = "00:00:00"; return }
        let seconds = Int(Date().timeIntervalSince(started))
        liveClockLabel?.stringValue = String(format: "%02d:%02d:%02d", seconds / 3600, seconds % 3600 / 60, seconds % 60)
    }

    func refreshLiveControls() {
        let running = liveJob != nil
        let recording = running && liveState == "recording"
        let paused = running && liveState == "paused"
        let stopping = running && liveState == "stopping"
        liveStartButton?.isHidden = running && !paused
        livePauseButton?.isHidden = !recording
        liveStopButton?.isHidden = !running
        liveRevealButton?.isHidden = running || liveSessionDir == nil
        liveStartButton?.isEnabled = !isClosing && (!running || paused) && transcriptionJob == nil && mediaDownloadJob == nil && llmJob == nil
        livePauseButton?.isEnabled = recording
        liveStopButton?.isEnabled = running && !stopping
        liveQuestionField?.isEnabled = running && !stopping
        // One question at a time: a second one cleared the streaming answer, the
        // worker rejected it, and the old answer's chunks kept arriving.
        liveAskButton?.isEnabled = running && !stopping && !liveFinals.isEmpty && !liveAsking
        liveAskCancelButton?.isEnabled = running && !stopping && liveAsking
        liveAskCancelButton?.isHidden = !liveAsking
        refreshLiveAnswerVisibility()
        func update(_ view: NSView) {
            if let control = view as? NSControl, let key = control.identifier?.rawValue,
               key.hasPrefix("live."), !["live.question", "live.start", "live.pause", "live.stop", "live.ask", "live.askCancel", "live.reveal", "live.folderPath", "live.textScale", "live.parameters.toggle"].contains(key) {
                control.isEnabled = !running
            }
            view.subviews.forEach(update)
        }
        if let root = window.contentView { update(root) }
    }
}
