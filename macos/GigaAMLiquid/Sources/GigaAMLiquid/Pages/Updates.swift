import AppKit

final class UpdatesPanel {
    var state = UpdateState()
    var notes: ReleaseNotes?
    var job: MaintenanceJob?
    var timer: Timer?
    var message = ""
    var notified = ""
    var prepared = false
    var failedInstall = false
    weak var body: NSStackView?
    weak var progress: NSTextField?
    let modes = [
        ("manual", "Только вручную"), ("notify", "Проверять и уведомлять"),
        ("download", "Скачивать и спрашивать об установке"), ("install", "Скачивать и устанавливать при выходе")
    ]
}

/// В компактном окне две кнопки установки не помещаются рядом с меню настроек.
private final class UpdateActions: NSStackView {
    override func layout() {
        let natural = arrangedSubviews.reduce(-spacing) { $0 + $1.intrinsicContentSize.width + spacing }
        let compact = natural > bounds.width
        if compact != (orientation == .vertical) {
            orientation = compact ? .vertical : .horizontal
            alignment = compact ? .leading : .centerY
        }
        super.layout()
    }
}

extension AppController {
    func startUpdateChecks() {
        if let token = ProcessInfo.processInfo.environment["GIGAAM_UPDATE_STAGE"] {
            UpdateState.acknowledge(token: token, bundle: Bundle.main.bundleURL)
            unsetenv("GIGAAM_UPDATE_STAGE")
        }
        // Время последней попытки хранит общий сервис. Таймер нужен для долгих сессий.
        updates.timer = Timer.scheduledTimer(withTimeInterval: 3600, repeats: true) { [weak self] _ in
            self?.runUpdate("update_check", automatic: true)
        }
        runUpdate("update_status", automatic: true)
    }

    func stopMaintenance() {
        updates.timer?.invalidate()
        updates.job?.cancel()
        library.job?.cancel()
    }

    var maintenanceIdle: Bool {
        !isClosing && library.job == nil && transcriptionJob == nil && mediaDownloadJob == nil && llmJob == nil && liveJob == nil
            && window?.attachedSheet == nil
    }

    func prepareUpdateOnQuit() -> Bool {
        if updates.prepared { return false }
        if updates.job?.command == "update_install" { return true }
        guard maintenanceIdle, !updates.failedInstall, updates.job == nil, updates.state.installOnQuit else { return false }
        runUpdate("update_install")
        return true
    }

    func buildUpdates(into body: NSStackView) {
        body.spacing = 16
        body.addArrangedSubview(wrappedLabel("Проверка раз в сутки через GitHub Releases. Модели скачиваются отдельно по вашему запросу.", size: 13, color: Palette.body))
        body.addArrangedSubview(divider())
        let stack = vertical([], spacing: 16)
        body.addArrangedSubview(stack)
        updates.body = stack
        updates.notes = nil
        renderUpdates()
    }

    private func renderUpdates() {
        guard let stack = updates.body else { return }
        stack.arrangedSubviews.forEach { stack.removeArrangedSubview($0); $0.removeFromSuperview() }
        let state = updates.state
        let busy = updates.job != nil
        let version = Bundle.main.object(forInfoDictionaryKey: "GigaAMReleaseVersion") as? String ?? state.current
        stack.addArrangedSubview(label("GigaAM GUI  \(version)", size: 19, weight: .medium, color: Palette.ink))
        let mode = NSPopUpButton(frame: .zero, pullsDown: false)
        for (value, title) in updates.modes where state.canInstall || ["manual", "notify"].contains(value) {
            mode.addItem(withTitle: L10n.text(title))
            mode.lastItem?.representedObject = value
            if value == state.mode { mode.select(mode.lastItem) }
        }
        mode.target = self
        mode.action = #selector(updateModeChanged(_:))
        mode.isEnabled = !busy
        mode.identifier = .init("updates.mode")
        stack.addArrangedSubview(settingsField("Режим обновлений", control: mode))
        if state.checked > 0 {
            let time = DateFormatter.localizedString(from: Date(timeIntervalSince1970: state.checked), dateStyle: .medium, timeStyle: .short)
            stack.addArrangedSubview(wrappedLabel(L10n.format("Последняя проверка · %@", time), size: 12, color: Palette.muted))
        }
        let summary = wrappedLabel(updates.message.isEmpty ? updateSummary : updates.message, size: 14, color: Palette.body)
        summary.identifier = .init("updates.status")
        updates.progress = summary
        stack.addArrangedSubview(summary)
        let check = button("Проверить обновления", primary: !state.available, action: #selector(checkUpdates(_:)))
        check.identifier = .init("updates.check")
        check.isEnabled = !busy
        var actions = [check]
        if busy {
            if ["update_check", "update_download"].contains(updates.job?.command) {
                actions.append(button("Отмена", action: #selector(cancelUpdate(_:))))
            }
        } else if state.available && state.canInstall {
            if state.ready {
                actions.append(button("Установить и перезапустить", primary: true, action: #selector(installUpdate(_:))))
            } else {
                actions.append(button("Скачать обновление", primary: true, action: #selector(downloadUpdate(_:))))
            }
        }
        var secondary = [button("Выпуски на GitHub", action: #selector(openReleases(_:)), height: 32)]
        if state.available && !busy && !state.skipped {
            secondary.append(button("Пропустить эту версию", action: #selector(skipUpdate(_:)), height: 32))
        }
        for buttons in [actions, secondary] {
            let row = UpdateActions(views: buttons)
            row.spacing = 10
            row.detachesHiddenViews = false
            stack.addArrangedSubview(row)
        }
        if !state.available || state.notes.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            updates.notes = nil
        } else if updates.notes?.source != state.notes {
            updates.notes = ReleaseNotes(markdown: state.notes, preview: textEditor("", key: nil, height: 320))
        }
        if let notes = updates.notes {
            let expand = compactIconButton("arrow.up.left.and.arrow.down.right", hint: "Развернуть описание выпуска",
                                           identifier: "updates.expand", action: #selector(expandReleaseNotes(_:)))
            let title = label("Что изменилось", size: 16, weight: .semibold, color: Palette.ink)
            let header = horizontal([title, flexibleSpace(), expand], spacing: 8)
            header.alignment = .centerY
            stack.addArrangedSubview(vertical([header, notes.preview], spacing: 6))
        }
    }

    @objc private func expandReleaseNotes(_ sender: NSButton) {
        guard let notes = updates.notes, window.attachedSheet == nil else { return }
        let size = window.contentLayoutRect.size
        let rect = NSRect(x: 0, y: 0, width: min(840, size.width - 44), height: min(740, size.height - 80))
        let panel = ApplicationWindow(contentRect: rect, styleMask: [.titled, .resizable], backing: .buffered, defer: false)
        panel.title = L10n.text("Что изменилось") + " · " + updates.state.version
        panel.appearance = window.appearance
        panel.contentMinSize = NSSize(width: 380, height: 240)
        let done = button("Готово", primary: true, action: #selector(closeReleaseNotes(_:)), height: 32)
        done.keyEquivalent = "\u{1b}"
        done.keyEquivalentModifierMask = []
        let reader = textEditor("", key: nil, height: nil)
        notes.configure(reader)
        let body = vertical([stretchy(reader), horizontal([flexibleSpace(), done], spacing: 0)], spacing: 12)
        embed(stretchy(body), in: panel.contentView!, inset: 16, fillHeight: true)
        window.beginSheet(panel) { _ in notes.resume(from: reader, in: notes.preview) }
        panel.makeFirstResponder(reader.documentView)
        panel.contentView?.layoutSubtreeIfNeeded()
        notes.resume(from: notes.preview, in: reader)
    }

    @objc private func closeReleaseNotes(_ sender: NSButton) {
        if let panel = sender.window { panel.sheetParent?.endSheet(panel) }
    }

    private var updateSummary: String {
        let state = updates.state
        guard state.available else {
            return L10n.text(state.checked == 0 ? "Проверка ещё не выполнялась." : "Новых версий нет.")
        }
        if state.installIncomplete {
            return L10n.format("Установка версии %@ не завершилась. Повторите вручную.", state.version)
        }
        if state.skipped { return L10n.format("Версия %@ пропущена.", state.version) }
        if state.installOnQuit && !updates.failedInstall { return L10n.format("Версия %@ установится при выходе. Приложение откроется снова.", state.version) }
        if state.ready { return L10n.format("Версия %@ готова к установке.", state.version) }
        let size = ByteCountFormatter.string(fromByteCount: state.size, countStyle: .file)
        return L10n.format("Доступна версия %@ · %@", state.version, size)
    }

    @objc func checkUpdates(_ sender: Any?) {
        guard !isClosing else { return }
        defaults.set("Обновления", forKey: "settings.category")
        show(page: .settings)
        runUpdate("update_check")
    }

    @objc private func updateModeChanged(_ sender: NSPopUpButton) {
        guard let mode = sender.selectedItem?.representedObject as? String else { return }
        runUpdate("update_mode", fields: ["mode": mode])
    }

    @objc private func cancelUpdate(_ sender: Any?) { updates.job?.cancel() }
    @objc private func downloadUpdate(_ sender: Any?) { runUpdate("update_download") }
    @objc private func skipUpdate(_ sender: Any?) { runUpdate("update_skip") }
    @objc private func installUpdate(_ sender: Any?) {
        guard maintenanceIdle else {
            showNotice("Обновления", "Дождитесь завершения активных задач перед установкой.")
            return
        }
        runUpdate("update_install")
    }

    @objc private func openReleases(_ sender: Any?) {
        if let url = URL(string: "https://github.com/dubr1k/GigaAMGUI/releases") { NSWorkspace.shared.open(url) }
    }

    private func runUpdate(_ command: String, fields: [String: Any] = [:], automatic: Bool = false) {
        guard updates.job == nil, !isClosing else { return }
        if automatic && !maintenanceIdle { return }
        var params = fields
        params["automatic"] = automatic
        params["version"] = updates.state.version
        switch command {
        case "update_check": updates.message = L10n.text("Проверяем GitHub…")
        case "update_download": updates.message = L10n.text("Загружаем обновление…")
        case "update_install":
            isClosing = true
            refreshProcessingControls()
            updates.message = L10n.text("Проверяем пакет и готовим перезапуск…")
        default: updates.message = ""
        }
        updates.job = MaintenanceJob(command, fields: params) { [weak self] event in
            guard let self else { return }
            if case let .progress(done, total, _) = event {
                let size = ByteCountFormatter.string(fromByteCount: total, countStyle: .file)
                self.updates.message = L10n.format("Загрузка · %@%% из %@", String(done * 100 / max(1, total)), size)
                self.updates.progress?.stringValue = self.updates.message
                return
            }
            self.updates.job = nil
            self.updates.message = ""
            if command == "update_install" {
                self.isClosing = false
                self.refreshProcessingControls()
            }
            switch event {
            case let .result(result):
                if result["installing"] as? Bool == true {
                    self.updates.prepared = true
                    NSApp.terminate(nil)
                    return
                }
                self.updates.state = UpdateState(result)
                let state = self.updates.state
                if command == "update_mode" {
                    self.updates.failedInstall = false
                    if ["download", "install"].contains(state.mode), state.available, !state.skipped, !state.ready {
                        self.runUpdate("update_download", automatic: true)
                        return
                    }
                }
                if ["update_status", "update_mode"].contains(command), state.mode != "manual", self.maintenanceIdle {
                    self.runUpdate("update_check", automatic: true)
                    return
                }
                if automatic { self.notifyAboutRelease() }
            case let .failure(message):
                self.updates.message = message
                if command == "update_install" {
                    // После ошибки выход снова доступен без повторной попытки в цикле.
                    self.updates.failedInstall = true
                    self.defaults.set("Обновления", forKey: "settings.category")
                    self.show(page: .settings)
                    self.showNotice("Обновления", message)
                }
            case .cancelled: self.updates.message = L10n.text("Загрузка отменена.")
            case .progress: break
            }
            self.renderUpdates()
        }
        renderUpdates()
        updates.job?.start()
    }

    private func notifyAboutRelease() {
        let state = updates.state
        guard maintenanceIdle, state.available, !state.skipped, state.mode != "manual", !state.installOnQuit,
              updates.notified != state.version else { return }
        updates.notified = state.version
        let alert = NSAlert()
        alert.messageText = L10n.text("Обновления")
        alert.informativeText = updateSummary
        alert.addButton(withTitle: L10n.text("Подробнее"))
        alert.addButton(withTitle: L10n.text("Позже"))
        alert.beginSheetModal(for: window) { [weak self] response in
            guard response == .alertFirstButtonReturn else { return }
            self?.defaults.set("Обновления", forKey: "settings.category")
            self?.show(page: .settings)
        }
    }
}
