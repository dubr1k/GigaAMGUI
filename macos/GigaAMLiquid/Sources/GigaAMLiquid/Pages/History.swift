import AppKit
import UniformTypeIdentifiers

/// Session only: keep references, not transcripts, timelines or worker JSON.
struct PodcastHistoryEntry {
    let tracks: [URL]
    let outputs: [String: URL]
    let date = Date()

    func load() throws -> NativeTranscriptionResult {
        // Outputs were canonical when accepted. Do not follow a replacement symlink.
        let available = outputs.filter { _, url in
            url.resolvingSymlinksInPath().standardizedFileURL == url &&
                (try? url.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true &&
                FileManager.default.isReadableFile(atPath: url.path)
        }
        guard let first = tracks.first, !available.isEmpty else {
            throw WorkerFailure(L10n.text("Нет доступных файлов результата."))
        }
        let file = ["txt_diarize", "txt_diarize_timecodes", "md"].compactMap { available[$0] }.first
        let text = try file.map { try NativeTranscriptionResult.readPreview($0) } ?? ""
        return NativeTranscriptionResult(inputURL: first, transcript: text, outputFiles: available,
                                         error: nil, metadataJSON: "", podcastTracks: tracks)
    }
}

extension AppController {
    func buildHistory(into content: NSStackView) {
        let history = card("История")
        let body = contentStack(history)
        body.spacing = 18
        let open = button("Открыть стенограмму…", action: #selector(chooseSavedTranscript(_:)))
        open.identifier = NSUserInterfaceItemIdentifier("history.openTranscript")
        let recent = button("Результат обработки", action: #selector(reopenResult(_:)))
        historyResultButton = recent
        recent.isEnabled = !transcriptionResults.isEmpty
        recent.identifier = NSUserInterfaceItemIdentifier("history.result")
        body.addArrangedSubview(horizontal([open, recent, flexibleSpace()], spacing: 12))
        body.bottomAnchor.constraint(equalTo: history.bottomAnchor, constant: -16).isActive = true
        content.addArrangedSubview(stretchy(history))
        if !podcastHistory.isEmpty {
            body.addArrangedSubview(divider())
            let count = label(L10n.format("Готовые подкасты за сеанс: %d", podcastHistory.count), size: 14, color: Palette.body)
            count.identifier = NSUserInterfaceItemIdentifier("history.podcast.count")
            body.addArrangedSubview(count)
            let rows = vertical([], spacing: 10)
            for index in podcastHistory.indices.reversed() {
                let entry = podcastHistory[index]
                let name = entry.outputs.values.map(\.lastPathComponent).sorted().first ?? ""
                let title = label("\(index + 1). \(name)", size: 14, color: Palette.body)
                title.lineBreakMode = .byTruncatingMiddle
                title.toolTip = entry.tracks.map(\.path).joined(separator: "\n")
                title.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
                let date = label(entry.date.formatted(date: .numeric, time: .shortened), size: 12, color: Palette.muted)
                let open = button("Открыть", action: #selector(openPodcast(_:)), height: 30)
                open.identifier = NSUserInterfaceItemIdentifier("history.podcast.\(index)")
                open.tag = index
                open.setAccessibilityLabel(L10n.text("Открыть") + ": " + title.stringValue)
                rows.addArrangedSubview(horizontal([title, flexibleSpace(), date, open], spacing: 12))
            }
            let scroll = stretchy(scrollable(rows, inset: 0))
            scroll.heightAnchor.constraint(greaterThanOrEqualToConstant: 160).isActive = true
            body.addArrangedSubview(scroll)
            return
        }
        let filters = PillSelector(labels: ["Все", "Успешные", "В обработке", "Ошибки"], target: nil, action: nil)
        filters.selectedSegment = 0
        filters.heightAnchor.constraint(equalToConstant: 32).isActive = true
        filters.isEnabled = false
        filters.toolTip = L10n.text("В истории пока нет записей.")
        let search = NSSearchField()
        search.isBezeled = false
        search.drawsBackground = false
        search.focusRingType = .none
        search.placeholderString = L10n.text("Поиск по истории")
        search.isEnabled = false
        let searchCapsule = insetPanel()
        searchCapsule.layer?.cornerRadius = 19
        search.translatesAutoresizingMaskIntoConstraints = false
        searchCapsule.addSubview(search)
        NSLayoutConstraint.activate([
            search.leadingAnchor.constraint(equalTo: searchCapsule.leadingAnchor, constant: 12),
            search.trailingAnchor.constraint(equalTo: searchCapsule.trailingAnchor, constant: -12),
            search.centerYAnchor.constraint(equalTo: searchCapsule.centerYAnchor)
        ])
        size(searchCapsule, width: 238, height: 38)
        let toolbar = horizontal([filters, flexibleSpace(), searchCapsule], spacing: 12)
        toolbar.alignment = .centerY
        body.addArrangedSubview(toolbar)
        body.addArrangedSubview(divider())
        let columns: [(String, CGFloat?)] = [("Файл", nil), ("Длительность", 140), ("Статус", 134), ("Дата", 180)]
        body.addArrangedSubview(columnHeadings(columns))
        body.addArrangedSubview(divider())
        let table = NSTableView()
        table.headerView = nil
        table.backgroundColor = .clear
        table.rowHeight = 56
        table.intercellSpacing = NSSize(width: 12, height: 0)
        table.gridStyleMask = .solidHorizontalGridLineMask
        table.gridColor = Palette.line.withAlphaComponent(0.65)
        table.columnAutoresizingStyle = .firstColumnOnlyAutoresizingStyle
        for (title, width) in columns {
            let column = NSTableColumn(identifier: NSUserInterfaceItemIdentifier(title))
            column.title = L10n.text(title)
            column.width = width ?? 240
            if width != nil { column.resizingMask = [] }
            table.addTableColumn(column)
        }
        table.setAccessibilityLabel(L10n.text("История обработок: записей нет"))
        let tableScroll = NSScrollView()
        tableScroll.drawsBackground = false
        tableScroll.documentView = table
        tableScroll.heightAnchor.constraint(greaterThanOrEqualToConstant: 160).isActive = true
        let tableArea = NSView()
        embed(tableScroll, in: tableArea, inset: 0, fillHeight: true)
        let note = wrappedLabel("История пуста. Завершённые обработки появятся здесь.", size: 14, color: Palette.body)
        note.translatesAutoresizingMaskIntoConstraints = false
        tableArea.addSubview(note)
        NSLayoutConstraint.activate([
            note.leadingAnchor.constraint(equalTo: tableArea.leadingAnchor),
            note.trailingAnchor.constraint(equalTo: tableArea.trailingAnchor),
            note.topAnchor.constraint(equalTo: tableArea.topAnchor, constant: 16)
        ])
        body.addArrangedSubview(stretchy(tableArea))
        body.addArrangedSubview(label("0 записей", size: 12, color: Palette.muted))
    }

    @objc private func openPodcast(_ sender: NSButton) {
        guard podcastHistory.indices.contains(sender.tag) else { return }
        do {
            reopenedPodcast = try podcastHistory[sender.tag].load()
            selectedResultTab = "transcript"
            show(page: .result)
        } catch { showNotice("Не удалось открыть транскрипт", error.localizedDescription) }
    }

    @objc func reopenResult(_ sender: Any?) {
        selectedResultTab = "transcript"
        show(page: .result)
    }

    @objc private func chooseSavedTranscript(_ sender: Any?) {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.plainText]
        panel.allowsMultipleSelection = false
        panel.beginSheetModal(for: window) { [weak self] response in
            guard let self, response == .OK, let url = panel.url else { return }
            do { try self.openSavedTranscript(url) }
            catch { self.showNotice("Не удалось открыть транскрипт", error.localizedDescription) }
        }
    }

    func openSavedTranscript(_ url: URL) throws {
        let value = try String(contentsOf: url, encoding: .utf8)
        let result = NativeTranscriptionResult(inputURL: url, transcript: value,
                                               outputFiles: ["txt": url], error: nil,
                                               metadataJSON: "", audioRecorded: false)
        if let index = transcriptionResults.firstIndex(where: { $0.inputURL == url }) {
            transcriptionResults[index] = result
        } else {
            transcriptionResults.append(result)
        }
        selectedResultURL = url
        reopenResult(nil)
    }
}
