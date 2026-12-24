import AppKit
import GigaAMLiquidCore

struct LibraryModel {
    let id: String
    let title: String
    let state: String
    let path: String
    let bytes: Int64
    let gated: Bool

    init?(_ data: [String: Any]) {
        guard let id = data["id"] as? String, let title = data["title"] as? String,
              let state = data["state"] as? String else { return nil }
        self.id = id
        self.title = title
        self.state = state
        path = data["path"] as? String ?? ""
        bytes = (data["size"] as? Int64).flatMap { state != "partial" && $0 > 0 ? $0 : nil }
            ?? (data["mb"] as? Int64 ?? 0) * 1_000_000
        gated = data["gated"] as? Bool == true
    }

    var ready: Bool { state == "local" || state == "bundled" }
    var asr: (backend: String, model: String)? {
        guard ready else { return nil }
        if id == "tinyasr" { return ("auto", SettingsSchema.tinyASRModel) }
        let parts = id.components(separatedBy: ":")
        guard parts.count == 2, SettingsSchema.backends.contains(parts[0]),
              SettingsSchema.availableModels.contains(parts[1]) else { return nil }
        return (parts[0], parts[1])
    }

    var size: String { (ready ? "" : "≈ ") + ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file) }
    var label: String {
        switch state {
        case "bundled": return L10n.text("В офлайн-комплекте")
        case "local": return L10n.text("На диске")
        case "partial": return L10n.text("Загружена частично")
        default: return L10n.text("Нет на диске")
        }
    }
}

final class ModelLibraryPanel {
    weak var body: NSStackView?
    weak var status: NSTextField?
    var job: MaintenanceJob?
    var items: [LibraryModel] = []
    var selectedID = ""
    var directory = ""
    var message = ""
    var offline = false
    var recovery = false

    func read(_ result: [String: Any]) {
        items = (result["models"] as? [[String: Any]] ?? []).compactMap(LibraryModel.init)
        directory = result["directory"] as? String ?? ""
        offline = result["offline"] as? Bool == true
        recovery = result["recovery"] as? Bool == true
        if !items.contains(where: { $0.id == selectedID }) { selectedID = items.first?.id ?? "" }
    }

    var selected: LibraryModel? { items.first { $0.id == selectedID } }
}

extension AppController {
    @objc func openModelLibrary(_ sender: Any?) {
        guard !isClosing else { return }
        defaults.set("Загрузка моделей", forKey: "settings.category")
        show(page: .settings)
    }

    func buildModelLibrary(into body: NSStackView) {
        body.spacing = 14
        let box = vertical([], spacing: 14)
        body.addArrangedSubview(box)
        library.body = box
        if library.items.isEmpty && library.job == nil {
            let model = option("settings.model", values: SettingsSchema.availableModels)
            let backend = option("settings.backend", values: SettingsSchema.backends)
            library.selectedID = model == SettingsSchema.tinyASRModel ? "tinyasr" : "\(backend):\(model)"
            runModelCommand("model_list")
        } else {
            renderLibrary()
        }
    }

    private func renderLibrary() {
        guard let body = library.body else { return }
        body.arrangedSubviews.forEach { body.removeArrangedSubview($0); $0.removeFromSuperview() }
        let busy = library.job != nil
        let root = library.directory
        let location = label(root.isEmpty ? "Системные папки" : root, size: 13, weight: .medium, color: Palette.ink)
        location.lineBreakMode = .byTruncatingMiddle
        location.toolTip = root
        location.isSelectable = true
        body.addArrangedSubview(label("Общая папка моделей GUI и TUI", size: 12, color: Palette.muted))
        body.addArrangedSubview(location)
        let choose = button("Выбрать папку…", action: #selector(chooseModelFolder(_:)))
        choose.identifier = .init("models.directory")
        choose.isEnabled = !busy
        let refresh = button("Обновить список", action: #selector(refreshLibrary(_:)))
        refresh.isEnabled = !busy
        body.addArrangedSubview(horizontal([choose, refresh, flexibleSpace()], spacing: 10))
        body.addArrangedSubview(wrappedLabel("Новые загрузки сохранятся в выбранной папке. Уже скачанные файлы останутся на месте.", size: 12, color: Palette.muted))
        body.addArrangedSubview(divider())
        if let item = library.selected {
            let menu = NSPopUpButton(frame: .zero, pullsDown: false)
            menu.identifier = .init("models.catalogue")
            for model in library.items {
                menu.addItem(withTitle: (model.ready ? "✓  " : "") + model.title + "  ·  " + model.size)
                menu.lastItem?.representedObject = model.id
                if model.id == item.id { menu.select(menu.lastItem) }
            }
            menu.isEnabled = !busy
            menu.target = self
            menu.action = #selector(selectLibraryModel(_:))
            let count = library.items.filter(\.ready).count
            let heading = L10n.format("Модели на диске · %d из %d", count, library.items.count)
            body.addArrangedSubview(settingsField(heading, control: menu))
            body.addArrangedSubview(wrappedLabel(item.label + "  ·  " + item.size, size: 15, color: Palette.ink))
            if item.gated && !item.ready {
                body.addArrangedSubview(wrappedLabel("Для Pyannote примите условия на Hugging Face и укажите HF Token в настройках диаризации.", size: 12, color: Palette.muted))
            }
            var buttons: [NSView] = []
            if library.job?.command == "model_download" {
                buttons.append(button("Отмена", action: #selector(cancelModelDownload(_:))))
            } else if item.ready {
                if item.asr != nil {
                    let activate = button("Использовать модель", primary: true, action: #selector(useLibraryModel(_:)))
                    activate.identifier = .init("models.activate")
                    activate.isEnabled = !busy
                    buttons.append(activate)
                }
                if !item.path.isEmpty {
                    buttons.append(button("Открыть папку", action: #selector(openLibraryFolder(_:))))
                }
            } else {
                let download = button("Скачать модель", primary: true, action: #selector(downloadModel(_:)))
                download.identifier = .init("models.download")
                download.isEnabled = !busy && !library.offline && !library.recovery
                buttons.append(download)
            }
            if !buttons.isEmpty { body.addArrangedSubview(horizontal(buttons + [flexibleSpace()], spacing: 12)) }
        }
        let info = wrappedLabel(library.message, size: 13, color: Palette.body)
        info.identifier = .init("models.status")
        library.status = info
        body.addArrangedSubview(info)
        if library.recovery || library.offline {
            body.addArrangedSubview(wrappedLabel(library.recovery ? "Папка недоступна. Выберите другую папку." : "Загрузка запрещена настройкой HF_HUB_OFFLINE.", size: 13, color: Palette.body))
        }
    }

    @objc private func chooseModelFolder(_ sender: Any?) {
        guard readyForModels() else { return }
        let panel = NSOpenPanel()
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.canCreateDirectories = true
        panel.allowsMultipleSelection = false
        panel.message = L10n.text("Выберите общую папку для весов. Файлы из прежней папки не переносятся.")
        if !library.directory.isEmpty { panel.directoryURL = URL(fileURLWithPath: library.directory) }
        panel.beginSheetModal(for: window) { [weak self] result in
            guard let self, result == .OK, let url = panel.url else { return }
            self.runModelCommand("model_directory", fields: ["directory": url.path])
        }
    }

    @objc private func selectLibraryModel(_ sender: NSPopUpButton) {
        guard let key = sender.selectedItem?.representedObject as? String else { return }
        library.selectedID = key
        library.message = ""
        renderLibrary()
    }

    @objc private func useLibraryModel(_ sender: Any?) {
        guard let settings = library.selected?.asr, readyForModels() else { return }
        defaults.set(settings.model, forKey: "settings.model")
        defaults.set(settings.backend, forKey: "settings.backend")
        saveRecognitionChoices(["settings.model": settings.model, "settings.backend": settings.backend])
        defaults.set("Модели", forKey: "settings.category")
        show(page: .settings)
    }

    @objc private func refreshLibrary(_ sender: Any?) { runModelCommand("model_list") }
    @objc private func cancelModelDownload(_ sender: Any?) { library.job?.cancel() }
    @objc private func openLibraryFolder(_ sender: Any?) {
        guard let path = library.selected?.path, !path.isEmpty else { return }
        NSWorkspace.shared.open(URL(fileURLWithPath: path, isDirectory: true))
    }

    @objc private func downloadModel(_ sender: Any?) {
        guard let model = library.selected, !model.ready, readyForModels() else { return }
        var fields: [String: Any] = ["id": model.id, "directory": library.directory]
        if model.gated {
            do { fields["token"] = try storedHFToken() }
            catch { showNotice("Загрузка моделей", error.localizedDescription); return }
        }
        runModelCommand("model_download", fields: fields)
    }

    private func readyForModels() -> Bool {
        guard maintenanceIdle else {
            showNotice("Загрузка моделей", "Дождитесь завершения активных задач.")
            return false
        }
        return true
    }

    private func runModelCommand(_ command: String, fields: [String: Any] = [:]) {
        guard !isClosing, library.job == nil else { return }
        library.message = L10n.text(command == "model_download" ? "Скачиваем модель…" : "Проверяем файлы на диске…")
        library.job = MaintenanceJob(command, fields: fields) { [weak self] event in
            guard let self else { return }
            if case let .progress(done, total, filename) = event {
                self.library.message = L10n.format("Файл %d из %d · %@", min(Int(done + 1), Int(total)), Int(total), filename)
                self.library.status?.stringValue = self.library.message
                return
            }
            self.library.job = nil
            switch event {
            case let .result(result):
                self.library.read(result)
                self.library.message = command == "model_download" ? L10n.text("Модель скачана.") : ""
            case let .failure(message): self.library.message = message
            case .cancelled: self.library.message = L10n.text("Загрузка отменена.")
            case .progress: break
            }
            self.renderLibrary()
        }
        renderLibrary()
        library.job?.start()
    }
}
