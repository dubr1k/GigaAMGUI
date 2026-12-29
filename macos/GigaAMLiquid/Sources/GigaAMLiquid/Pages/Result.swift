import AppKit
import GigaAMLiquidCore

extension TranscriptPlaybackControlling {
    func loadRecording(_ result: NativeTranscriptionResult) {
        let duration = result.timeline?.durationMs ?? 0
        if !result.audioRecorded {
            loadNoAudio(message: L10n.text("Звук не сохранялся"), fallbackDurationMs: duration)
        } else if let manifest = result.liveManifest, !manifest.isEmpty {
            loadManifest(manifest, preferredTrack: manifest.preferredTrackName(), fallbackDurationMs: duration)
        } else {
            load(url: result.inputURL, fallbackDurationMs: duration)
        }
    }
}

/// Read-only transcript text view that resolves single clicks to UTF-16 character
/// offsets for click-to-seek while preserving normal drag-selection, double-click
/// word selection, Shift-selection, and standard Copy/Paste.
final class TranscriptTextView: NSTextView {
    var findBar: TranscriptFindBar?

    override func draw(_ dirtyRect: NSRect) {
        // This view is transparent. Paint underneath selection and the player's
        // temporary background attribute, without editing either of them.
        findBar?.drawMatches(in: dirtyRect)
        super.draw(dirtyRect)
    }

    var isPlaybackInteractive = false
    var onClickUtf16Offset: ((Int) -> Void)?

    override func mouseDown(with event: NSEvent) {
        let modifiers = event.modifierFlags.intersection(.deviceIndependentFlagsMask)
        let eligibleClick = isPlaybackInteractive
            && event.clickCount == 1
            && modifiers.intersection([.shift, .command, .control, .option]).isEmpty
        let startWindowPoint = event.locationInWindow
        super.mouseDown(with: event)
        guard eligibleClick else { return }
        // Drag-selection leaves a non-empty range: never hijack text selection for playback.
        guard selectedRange().length == 0 else { return }
        let endWindowPoint = window?.mouseLocationOutsideOfEventStream ?? startWindowPoint
        guard hypot(endWindowPoint.x - startWindowPoint.x, endWindowPoint.y - startWindowPoint.y) <= 4.0 else {
            return
        }
        let localPoint = convert(startWindowPoint, from: nil)
        guard let offset = utf16CharacterOffset(at: localPoint) else { return }
        onClickUtf16Offset?(offset)
    }

    /// Maps a point in view coordinates to its exact UTF-16 code unit offset in `textStorage`.
    func utf16CharacterOffset(at viewPoint: NSPoint) -> Int? {
        guard let layoutManager, let textContainer, let storage = textStorage, storage.length > 0 else {
            return nil
        }
        layoutManager.ensureLayout(for: textContainer)
        guard layoutManager.numberOfGlyphs > 0 else { return nil }
        let containerPoint = NSPoint(
            x: viewPoint.x - textContainerOrigin.x,
            y: viewPoint.y - textContainerOrigin.y
        )
        guard containerPoint.x >= 0, containerPoint.y >= 0 else { return nil }
        var fraction: CGFloat = 0
        let glyphIndex = layoutManager.glyphIndex(
            for: containerPoint,
            in: textContainer,
            fractionOfDistanceThroughGlyph: &fraction
        )
        guard glyphIndex < layoutManager.numberOfGlyphs else { return nil }
        let usedRect = layoutManager.lineFragmentUsedRect(forGlyphAt: glyphIndex, effectiveRange: nil)
        guard usedRect.insetBy(dx: -4, dy: -2).contains(containerPoint) else { return nil }
        let charIndex = layoutManager.characterIndexForGlyph(at: glyphIndex)
        guard charIndex >= 0, charIndex < storage.length else { return nil }
        return charIndex
    }
}

/// The Результат page: a compact single-row reading header above the transcript,
/// timeline-synchronized AVPlayer playback bar at the bottom, on-click metadata
/// details popover, and a collapsible tools/files panel.
extension AppController {
    private static let playbackRateLabels = ["0.75×", "1×", "1.25×", "1.5×", "2×"]

    func buildResult(into content: NSStackView) {
        detachResultPlayback()
        resultDetailsPopover?.close()
        resultDetailsPopover = nil

        let selected = currentResult
        let outputs = existingOutputs

        let documentLayout: TranscriptDocumentLayout? = selected?.timeline.flatMap {
            $0.segments.isEmpty ? nil : TranscriptDocumentLayout(timeline: $0)
        }
        resultDocumentLayout = documentLayout

        resultPages = []
        if let selected {
            let readableText = documentLayout?.text ?? selected.transcript
            if !readableText.isEmpty { resultPages.append(("transcript", "Транскрипция", readableText)) }
            let subtitle: (String, String) = outputs["srt"] == nil ? ("vtt", "VTT") : ("srt", "SRT")
            let diarization = outputs["txt_diarize"] == nil ? "txt_diarize_timecodes" : "txt_diarize"
            let tabs = selected.isPodcast
                ? [("txt_diarize_timecodes", "Таймкоды"), subtitle, ("md", "Markdown")]
                : [("txt_timecodes", "Таймкоды"), subtitle, (diarization, "Диаризация"), ("md", "Markdown")]
            for (key, title) in tabs {
                guard let url = outputs[key] else { continue }
                let text = selected.isPodcast
                    ? (try? NativeTranscriptionResult.readPreview(url))
                    : (try? String(contentsOf: url, encoding: .utf8))
                if let text, !text.isEmpty { resultPages.append((key, title, text)) }
            }
            if !selected.metadataJSON.isEmpty { resultPages.append(("json", "JSON", selected.metadataJSON)) }
        }
        let selectedTab = resultPages.firstIndex { $0.key == selectedResultTab } ?? 0
        if resultPages.indices.contains(selectedTab) { selectedResultTab = resultPages[selectedTab].key }

        let result = GlassView(radius: 16)
        result.translatesAutoresizingMaskIntoConstraints = false
        result.setContentHuggingPriority(.defaultLow, for: .horizontal)
        result.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)

        let body = vertical([], spacing: 8)
        body.detachesHiddenViews = true
        body.translatesAutoresizingMaskIntoConstraints = false
        result.contentView.addSubview(body)
        NSLayoutConstraint.activate([
            body.leadingAnchor.constraint(equalTo: result.leadingAnchor, constant: 14),
            body.trailingAnchor.constraint(equalTo: result.trailingAnchor, constant: -14),
            body.topAnchor.constraint(equalTo: result.topAnchor, constant: 12),
            body.bottomAnchor.constraint(equalTo: result.bottomAnchor, constant: -12)
        ])

        // Single compact control row directly above the transcript.
        let controlRow = NSStackView()
        controlRow.orientation = .horizontal
        controlRow.alignment = .centerY
        controlRow.distribution = .fill
        controlRow.detachesHiddenViews = true
        controlRow.spacing = 6
        controlRow.identifier = NSUserInterfaceItemIdentifier("result.header")
        controlRow.heightAnchor.constraint(equalToConstant: 30).isActive = true

        if let reopenedPodcast {
            controlRow.addArrangedSubview(label(reopenedPodcast.displayName, size: 12, color: Palette.body))
        } else if !transcriptionResults.isEmpty {
            let files = GlassPopupButton()
            files.cell = GlassPopupCell(textCell: "", pullsDown: false)
            for (index, item) in transcriptionResults.enumerated() {
                files.addItem(withTitle: "\(index + 1). \(item.displayName)")
                files.lastItem?.toolTip = item.sourceURLs.map(\.path).joined(separator: "\n")
            }
            files.selectItem(at: transcriptionResults.firstIndex { $0.inputURL == selected?.inputURL } ?? 0)
            files.toolTip = selected?.displayName
            files.target = self
            files.action = #selector(resultFileChanged(_:))
            files.identifier = NSUserInterfaceItemIdentifier("result.file")
            files.setAccessibilityLabel(L10n.text("Выбранные файлы"))
            files.controlSize = .small
            files.heightAnchor.constraint(equalToConstant: 30).isActive = true
            let minFileWidth = files.widthAnchor.constraint(greaterThanOrEqualToConstant: 96)
            minFileWidth.priority = .defaultHigh
            minFileWidth.isActive = true
            let preferredFileWidth = files.widthAnchor.constraint(lessThanOrEqualToConstant: 230)
            preferredFileWidth.priority = .defaultHigh
            preferredFileWidth.isActive = true
            files.setContentHuggingPriority(.defaultLow, for: .horizontal)
            files.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
            controlRow.addArrangedSubview(files)
        } else {
            let emptyLabel = label("Файл не выбран", size: 12, color: Palette.muted)
            emptyLabel.setContentHuggingPriority(.defaultLow, for: .horizontal)
            emptyLabel.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
            controlRow.addArrangedSubview(emptyLabel)
        }

        let tabTitles = resultPages.isEmpty ? ["Транскрипция"] : resultPages.map(\.title)
        let tabs = PillSelector(labels: tabTitles, target: self, action: #selector(resultTabChanged(_:)), compact: true)
        tabs.selectedSegment = selectedTab
        tabs.isEnabled = !resultPages.isEmpty
        tabs.identifier = NSUserInterfaceItemIdentifier("result.tabs")
        tabs.heightAnchor.constraint(equalToConstant: 30).isActive = true
        tabs.setContentHuggingPriority(.defaultHigh, for: .horizontal)
        tabs.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        resultTabsPill = tabs
        controlRow.addArrangedSubview(tabs)

        let tabPopup = GlassPopupButton()
        tabPopup.cell = GlassPopupCell(textCell: "", pullsDown: false)
        tabPopup.addItems(withTitles: tabTitles.map(L10n.text))
        if tabPopup.numberOfItems > selectedTab { tabPopup.selectItem(at: selectedTab) }
        tabPopup.isEnabled = !resultPages.isEmpty
        tabPopup.target = self
        tabPopup.action = #selector(resultTabPopupChanged(_:))
        tabPopup.identifier = NSUserInterfaceItemIdentifier("result.tabPopup")
        tabPopup.setAccessibilityLabel(L10n.text("Формат просмотра"))
        tabPopup.controlSize = .small
        tabPopup.heightAnchor.constraint(equalToConstant: 30).isActive = true
        let minPopupWidth = tabPopup.widthAnchor.constraint(greaterThanOrEqualToConstant: 90)
        minPopupWidth.priority = .defaultHigh
        minPopupWidth.isActive = true
        let maxPopupWidth = tabPopup.widthAnchor.constraint(lessThanOrEqualToConstant: 148)
        maxPopupWidth.priority = .defaultHigh
        maxPopupWidth.isActive = true
        tabPopup.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        tabPopup.isHidden = true
        resultTabsPopup = tabPopup
        controlRow.addArrangedSubview(tabPopup)

        controlRow.addArrangedSubview(flexibleSpace())

        let hasReadableCopy = !readableTranscriptText(for: selected).isEmpty
        let find = compactIconButton("magnifyingglass", hint: "Поиск по стенограмме", identifier: "result.find")
        find.isEnabled = !resultPages.isEmpty
        controlRow.addArrangedSubview(find)
        let edit = compactIconButton("square.and.pencil", hint: "Редактировать стенограмму", identifier: "result.edit", action: #selector(editTranscript(_:)))
        edit.isEnabled = hasReadableCopy
        controlRow.addArrangedSubview(edit)
        let quickCopy = compactIconButton("doc.on.doc", hint: "Копировать текст", identifier: "result.copy.quick", action: #selector(copyResult(_:)), size: 30)
        quickCopy.isEnabled = hasReadableCopy
        controlRow.addArrangedSubview(quickCopy)

        let detailsIcon = (selected?.error != nil) ? "exclamationmark.triangle" : "info.circle"
        let details = compactIconButton(detailsIcon, hint: "Сведения о файле", identifier: "result.details", action: #selector(toggleResultDetails(_:)), size: 30)
        resultDetailsButton = details
        controlRow.addArrangedSubview(details)

        let scaleButton = transcriptScaleButton(identifier: "result.textScale")
        resultScaleButton = scaleButton
        controlRow.addArrangedSubview(scaleButton)

        let toolsToggle = compactIconButton("sidebar.right", hint: "Параметры и файлы", identifier: "result.tools.toggle", action: #selector(toggleResultTools(_:)), size: 30)
        resultToolsToggleButton = toolsToggle
        controlRow.addArrangedSubview(toolsToggle)

        body.addArrangedSubview(controlRow)

        // Keep actual processing/diarization errors visible without needing to open the details popover.
        if let error = selected?.error, !error.isEmpty {
            let errorLabel = wrappedLabel(error, size: 12, color: Palette.ink)
            errorLabel.maximumNumberOfLines = 2
            errorLabel.toolTip = error
            errorLabel.identifier = NSUserInterfaceItemIdentifier("result.error")
            body.addArrangedSubview(errorLabel)
        }

        let initialText = resultPages.isEmpty ? L10n.text("Транскрипция появится после обработки файла.") : resultPages[selectedTab].text
        let (editor, textView) = makeResultTranscriptEditor(initialText)
        stretchy(editor)
        if find.isEnabled {
            let bar = TranscriptFindBar(owner: self, text: textView, button: find)
            textView.findBar = bar
            body.addArrangedSubview(bar.row)
            bar.row.isHidden = true
        }
        resultTranscript = textView
        resultTranscriptScroll = editor
        textView.isPlaybackInteractive = isReadableTabActive && documentLayout != nil
        textView.onClickUtf16Offset = { [weak self] offset in
            _ = self?.handleResultTranscriptClick(atUtf16Offset: offset)
        }
        editor.onUserScroll = { [weak self] in
            self?.handleResultManualScroll()
        }
        resultScrollObserver = NotificationCenter.default.addObserver(
            forName: NSScrollView.willStartLiveScrollNotification,
            object: editor,
            queue: .main
        ) { [weak self] _ in
            self?.handleResultManualScroll()
        }
        applyTranscriptFont(to: textView, preserveScroll: false)
        if let player = resultPlayer as? TranscriptPlayer, let selected, !selected.isPodcast {
            let media = TranscriptMediaView(owner: self, scroll: editor, player: player)
            media.selectedTime = { [weak self, weak textView] in
                guard self?.isReadableTabActive == true, let textView else { return nil }
                return documentLayout?.playbackRange(for: textView.selectedRange())
            }
            media.preferredTrack = { time in
                guard let id = documentLayout?.timeline.active(positionMs: time)?.segmentId else { return nil }
                return selected.segmentSources[id]
            }
            media.onSeek = { [weak self] in self?.resumeResultFollow() }
            media.onVideoAvailabilityChange = { [weak self] in
                guard let self, let window = self.window else { return }
                self.updateResultResponsiveLayout(windowSize: window.contentLayoutRect.size)
            }
            media.heightAnchor.constraint(greaterThanOrEqualToConstant: 200).isActive = true
            resultMedia = media
            body.addArrangedSubview(stretchy(media))
        } else {
            editor.heightAnchor.constraint(greaterThanOrEqualToConstant: 200).isActive = true
            body.addArrangedSubview(editor)
        }

        // Compact bottom playback bar (never overlaps the last line of the transcript).
        if selected?.isPodcast != true {
            let playbackBar = buildResultPlaybackBar(for: selected)
            resultPlaybackBar = playbackBar
            body.addArrangedSubview(playbackBar)
        }

        let useful = card("Полезное", dense: true)
        useful.identifier = NSUserInterfaceItemIdentifier("result.tools")
        let actions = contentStack(useful)
        actions.spacing = 10
        for (title, identifier, selector) in [("Копировать текст", "result.copy", #selector(copyResult(_:))), ("Использовать в LLM", "result.llm", #selector(useResultForLLM(_:)))] {
            let action = button(title, action: selector, height: 34)
            action.identifier = NSUserInterfaceItemIdentifier(identifier)
            action.isEnabled = hasReadableCopy
            actions.addArrangedSubview(action)
        }
        actions.addArrangedSubview(divider())
        actions.addArrangedSubview(label("Сохранённые файлы", size: 14, weight: .medium, color: Palette.ink))
        let formats = outputs.keys.sorted()
        if !formats.contains(selectedOutputFormat ?? "") { selectedOutputFormat = formats.first }
        let exports = GlassPopupButton()
        exports.cell = GlassPopupCell(textCell: "", pullsDown: false)
        exports.addItems(withTitles: formats.isEmpty ? [L10n.text("Нет файлов")] : formats)
        exports.selectItem(withTitle: selectedOutputFormat ?? L10n.text("Нет файлов"))
        exports.target = self
        exports.action = #selector(resultOutputChanged(_:))
        exports.identifier = NSUserInterfaceItemIdentifier("result.output")
        exports.isEnabled = !formats.isEmpty
        actions.addArrangedSubview(exports)
        for (title, identifier, selector) in [("Открыть файл", "result.open", #selector(openResultOutput(_:))), ("Показать в Finder", "result.reveal", #selector(revealResultOutputs(_:)))] {
            let action = button(title, action: selector, height: 34)
            action.identifier = NSUserInterfaceItemIdentifier(identifier)
            action.isEnabled = !formats.isEmpty
            actions.addArrangedSubview(action)
        }
        useful.widthAnchor.constraint(equalToConstant: 216).isActive = true

        let row = NSStackView(views: [result, useful])
        row.orientation = .horizontal
        row.alignment = .top
        row.distribution = .fill
        row.detachesHiddenViews = true
        row.spacing = 14
        row.setContentHuggingPriority(.required, for: .vertical)
        row.setContentCompressionResistancePriority(.required, for: .vertical)
        result.heightAnchor.constraint(equalTo: row.heightAnchor).isActive = true
        let usefulHeight = useful.heightAnchor.constraint(equalTo: row.heightAnchor)
        usefulHeight.isActive = true

        resultRowStack = row
        resultToolsPanel = useful
        resultToolsHeightConstraint = usefulHeight
        content.addArrangedSubview(stretchy(row))

        if selected?.isPodcast != true { attachResultPlayback(for: selected) }

        let size = window?.contentLayoutRect.size ?? NSSize(width: 1280, height: 720)
        updateResultResponsiveLayout(windowSize: size)
    }

    private func makeResultTranscriptEditor(_ value: String) -> (EditorScrollView, TranscriptTextView) {
        let text = TranscriptTextView(frame: NSRect(x: 0, y: 0, width: 280, height: 330))
        text.string = value
        text.isRichText = false
        text.isEditable = false
        text.isSelectable = true
        text.font = NSFont.systemFont(ofSize: 13)
        text.textColor = Palette.ink
        text.drawsBackground = false
        text.textContainerInset = NSSize(width: 12, height: 12)
        text.isVerticallyResizable = true
        text.isHorizontallyResizable = false
        text.autoresizingMask = [.width]
        text.minSize = .zero
        text.maxSize = NSSize(width: CGFloat.greatestFiniteMagnitude, height: CGFloat.greatestFiniteMagnitude)
        text.textContainer?.widthTracksTextView = true
        text.textContainer?.containerSize = NSSize(width: 280, height: CGFloat.greatestFiniteMagnitude)
        text.identifier = NSUserInterfaceItemIdentifier("result.content")
        text.setAccessibilityLabel(L10n.text("Результат обработки"))

        let scroll = EditorScrollView()
        scroll.drawsBackground = true
        scroll.documentView = text
        scroll.hasVerticalScroller = true
        scroll.autohidesScrollers = true
        scroll.wantsLayer = true
        scroll.layer?.cornerRadius = 12
        scroll.layer?.masksToBounds = true
        scroll.layer?.borderWidth = 1
        scroll.layer?.borderColor = (Palette.isDark ? NSColor.white.withAlphaComponent(0.25) : NSColor.black.withAlphaComponent(0.16)).cgColor
        scroll.backgroundColor = Palette.isDark ? NSColor(calibratedWhite: 0.08, alpha: 0.72) : NSColor.white.withAlphaComponent(0.72)
        scroll.contentView.drawsBackground = true
        scroll.contentView.backgroundColor = scroll.backgroundColor
        return (scroll, text)
    }

    private func buildResultPlaybackBar(for selected: NativeTranscriptionResult?) -> NSStackView {
        let bar = NSStackView()
        bar.orientation = .horizontal
        bar.alignment = .centerY
        bar.distribution = .fill
        bar.detachesHiddenViews = true
        bar.spacing = 8
        bar.identifier = NSUserInterfaceItemIdentifier("result.playback.bar")
        bar.heightAnchor.constraint(equalToConstant: 34).isActive = true

        let playPause = compactIconButton("play.fill", hint: "Воспроизвести", identifier: "result.playback.playPause", action: #selector(toggleResultPlayback(_:)), size: 28)
        playPause.isEnabled = selected != nil
        resultPlayPauseButton = playPause
        bar.addArrangedSubview(playPause)

        let time = label("00:00 / 00:00", size: 11, color: Palette.body)
        time.font = NSFont.monospacedDigitSystemFont(ofSize: 11, weight: .regular)
        time.identifier = NSUserInterfaceItemIdentifier("result.playback.time")
        time.setContentHuggingPriority(.required, for: .horizontal)
        time.setContentCompressionResistancePriority(.required, for: .horizontal)
        resultTimeLabel = time
        bar.addArrangedSubview(time)

        let slider = NSSlider(value: 0, minValue: 0, maxValue: 1, target: self, action: #selector(resultPlaybackSliderChanged(_:)))
        slider.isContinuous = true
        slider.controlSize = .small
        slider.isEnabled = false
        slider.identifier = NSUserInterfaceItemIdentifier("result.playback.slider")
        slider.setAccessibilityLabel(L10n.text("Позиция воспроизведения"))
        slider.setContentHuggingPriority(.defaultLow, for: .horizontal)
        slider.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        slider.widthAnchor.constraint(greaterThanOrEqualToConstant: 70).isActive = true
        resultSeekSlider = slider
        bar.addArrangedSubview(slider)

        let ratePopup = GlassPopupButton()
        ratePopup.cell = GlassPopupCell(textCell: "", pullsDown: false)
        ratePopup.addItems(withTitles: Self.playbackRateLabels)
        let currentRateIndex = TranscriptPlayer.supportedRates.firstIndex(of: resultPlayer.rate) ?? 1
        ratePopup.selectItem(at: currentRateIndex)
        ratePopup.target = self
        ratePopup.action = #selector(resultPlaybackRateChanged(_:))
        ratePopup.identifier = NSUserInterfaceItemIdentifier("result.playback.rate")
        ratePopup.setAccessibilityLabel(L10n.text("Скорость воспроизведения"))
        ratePopup.toolTip = L10n.text("Скорость воспроизведения")
        ratePopup.controlSize = .small
        ratePopup.heightAnchor.constraint(equalToConstant: 26).isActive = true
        ratePopup.widthAnchor.constraint(equalToConstant: 76).isActive = true
        ratePopup.setContentHuggingPriority(.required, for: .horizontal)
        ratePopup.setContentCompressionResistancePriority(.required, for: .horizontal)
        resultRatePopup = ratePopup
        bar.addArrangedSubview(ratePopup)
        if let volume = resultMedia?.volume { bar.addArrangedSubview(volume) }

        let badge = label("По фрагментам", size: 11, color: Palette.muted)
        badge.identifier = NSUserInterfaceItemIdentifier("result.playback.modeBadge")
        if selected?.canAlignWords == true && selected?.audioRecorded == true {
            badge.toolTip = L10n.text("Режим подсветки по фрагментам: метки слов можно уточнить локальным выравниванием по сохранённой записи.")
        } else {
            badge.toolTip = L10n.text("Режим подсветки по фрагментам: метки отдельных слов для этой записи недоступны.")
        }
        badge.setContentHuggingPriority(.required, for: .horizontal)
        badge.setContentCompressionResistancePriority(.required, for: .horizontal)
        let showSegmentBadge = selected?.timeline.map { !$0.hasWordTimestamps } ?? false
        badge.isHidden = !showSegmentBadge
        resultModeBadge = badge
        bar.addArrangedSubview(badge)

        let follow = PaddedButton(title: L10n.text("К воспроизведению"), target: self, action: #selector(returnToResultPlayback(_:)))
        follow.horizontalPadding = 16
        follow.font = NSFont.systemFont(ofSize: 11, weight: .medium)
        follow.contentTintColor = Palette.ink
        follow.isBordered = false
        follow.bezelStyle = .regularSquare
        follow.wantsLayer = true
        follow.layer?.cornerRadius = 13
        follow.layer?.backgroundColor = NSColor.white.withAlphaComponent(Palette.isDark ? 0.08 : 0.50).cgColor
        follow.layer?.borderWidth = 0.5
        follow.layer?.borderColor = Palette.line.cgColor
        follow.identifier = NSUserInterfaceItemIdentifier("result.playback.follow")
        follow.setAccessibilityLabel(L10n.text("К воспроизведению"))
        follow.heightAnchor.constraint(equalToConstant: 26).isActive = true
        follow.setContentHuggingPriority(.required, for: .horizontal)
        follow.setContentCompressionResistancePriority(.required, for: .horizontal)
        follow.isHidden = true
        resultFollowButton = follow
        bar.addArrangedSubview(follow)

        bar.isHidden = selected == nil
        return bar
    }

    // MARK: - Playback attachment, highlight & auto-follow

    var isReadableTabActive: Bool {
        selectedResultTab == "transcript"
    }

    func detachResultPlayback() {
        if let observer = resultScrollObserver {
            NotificationCenter.default.removeObserver(observer)
            resultScrollObserver = nil
        }
        resultTranscriptScroll?.onUserScroll = nil
        resultMedia?.detach()
        resultMedia = nil
        resultPlayer.onStateChange = nil
        resultPlayer.onPositionChange = nil
        resultPlayer.detach()
        clearResultHighlight()
        resultActivePlayback = nil
        resultAutoFollow = true
        isDraggingResultSlider = false
    }

    private func attachResultPlayback(for selected: NativeTranscriptionResult?) {
        guard let selected else { return }
        resultAutoFollow = true
        resultFollowButton?.isHidden = true
        resultActivePlayback = nil
        clearResultHighlight()

        if let concrete = resultPlayer as? TranscriptPlayer {
            concrete.onLog = { [weak self] line in self?.appendLogLine(line) }
        }
        resultPlayer.onStateChange = { [weak self] state in
            self?.refreshResultPlaybackUI(state: state)
        }
        resultPlayer.onPositionChange = { [weak self] positionMs, durationMs in
            self?.handleResultPlaybackPosition(positionMs: positionMs, durationMs: durationMs)
        }
        resultPlayer.loadRecording(selected)
        refreshResultPlaybackUI(state: resultPlayer.state)
        handleResultPlaybackPosition(positionMs: resultPlayer.positionMs, durationMs: resultPlayer.durationMs)
    }

    private func refreshResultPlaybackUI(state: TranscriptPlaybackState) {
        resultMedia?.refreshSelection()
        resultMedia?.updateTransport()
        let isPlaying = state == .playing
        let symbolName = isPlaying ? "pause.fill" : "play.fill"
        let hint = isPlaying ? "Приостановить" : "Воспроизвести"
        resultPlayPauseButton?.image = NSImage(systemSymbolName: symbolName, accessibilityDescription: L10n.text(hint))
        resultPlayPauseButton?.toolTip = L10n.text(hint)
        resultPlayPauseButton?.setAccessibilityLabel(L10n.text(hint))

        switch state {
        case .idle:
            resultPlayPauseButton?.isEnabled = false
            resultSeekSlider?.isEnabled = false
            resultTimeLabel?.toolTip = nil
        case .loading:
            resultPlayPauseButton?.isEnabled = false
            resultSeekSlider?.isEnabled = false
            resultTimeLabel?.stringValue = L10n.text("Подготовка аудио…")
            resultTimeLabel?.toolTip = L10n.text("Подготовка аудио…")
        case .ready, .playing, .paused:
            resultPlayPauseButton?.isEnabled = true
            resultSeekSlider?.isEnabled = resultPlayer.durationMs > 0
            resultTimeLabel?.toolTip = nil
            updateResultTimeLabel(positionMs: resultPlayer.positionMs, durationMs: resultPlayer.durationMs)
        case .noAudio(let message):
            resultPlayPauseButton?.isEnabled = false
            resultSeekSlider?.isEnabled = false
            resultTimeLabel?.stringValue = message
            resultTimeLabel?.toolTip = L10n.text("Запись звука была выключена во время Live-сессии. Текст и экспорт остаются доступны.")
        case .failed(let message):
            resultPlayPauseButton?.isEnabled = false
            resultSeekSlider?.isEnabled = false
            resultTimeLabel?.stringValue = L10n.text("Исходник недоступен")
            resultTimeLabel?.toolTip = message
        }
    }

    private func updateResultTimeLabel(positionMs: Int, durationMs: Int) {
        guard resultPlayer.state != .loading else { return }
        if case .failed = resultPlayer.state { return }
        if case .noAudio = resultPlayer.state { return }
        resultTimeLabel?.stringValue = "\(TranscriptPlayer.formatTime(ms: positionMs)) / \(TranscriptPlayer.formatTime(ms: durationMs))"
    }

    func handleResultPlaybackPosition(positionMs: Int, durationMs: Int) {
        resultMedia?.updateTransport()
        updateResultTimeLabel(positionMs: positionMs, durationMs: durationMs)
        if !isDraggingResultSlider, let slider = resultSeekSlider {
            let maxVal = Double(max(1, durationMs))
            if slider.maxValue != maxVal { slider.maxValue = maxVal }
            slider.doubleValue = Double(min(max(0, positionMs), max(1, durationMs)))
            if resultPlayer.state == .ready || resultPlayer.state == .playing || resultPlayer.state == .paused {
                slider.isEnabled = durationMs > 0
            }
        }
        updateResultHighlight(forPositionMs: positionMs)
    }

    func updateResultHighlight(forPositionMs positionMs: Int) {
        guard isReadableTabActive, let layout = resultDocumentLayout else {
            clearResultHighlight()
            resultActivePlayback = nil
            return
        }
        let active = layout.timeline.active(positionMs: positionMs)
        if active == resultActivePlayback { return }
        resultActivePlayback = active

        clearResultHighlight()
        guard let active,
              let range = layout.highlightRange(for: active),
              let textView = resultTranscript,
              let layoutManager = textView.layoutManager,
              let storage = textView.textStorage else { return }

        let clamped = clampRange(range, length: storage.length)
        guard clamped.length > 0 else { return }
        let color = NSColor.controlAccentColor.withAlphaComponent(Palette.isDark ? 0.34 : 0.24)
        layoutManager.addTemporaryAttribute(.backgroundColor, value: color, forCharacterRange: clamped)
        resultHighlightedRange = clamped

        if resultAutoFollow, (textView as? TranscriptTextView)?.findBar?.find.current == nil {
            scrollResultRangeIntoViewIfNeeded(clamped)
        }
    }

    private func clearResultHighlight() {
        guard let previous = resultHighlightedRange,
              let textView = resultTranscript,
              let layoutManager = textView.layoutManager,
              let storage = textView.textStorage else {
            resultHighlightedRange = nil
            return
        }
        let clamped = clampRange(previous, length: storage.length)
        if clamped.length > 0 {
            layoutManager.removeTemporaryAttribute(.backgroundColor, forCharacterRange: clamped)
        }
        resultHighlightedRange = nil
    }

    private func clampRange(_ range: NSRange, length: Int) -> NSRange {
        guard length > 0, range.location >= 0, range.location < length else {
            return NSRange(location: 0, length: 0)
        }
        let clampedLength = min(range.length, length - range.location)
        return NSRange(location: range.location, length: max(0, clampedLength))
    }

    private func scrollResultRangeIntoViewIfNeeded(_ range: NSRange) {
        guard let textView = resultTranscript,
              let scrollView = textView.enclosingScrollView,
              let layoutManager = textView.layoutManager,
              let textContainer = textView.textContainer else { return }
        layoutManager.ensureLayout(for: textContainer)
        let glyphRange = layoutManager.glyphRange(forCharacterRange: range, actualCharacterRange: nil)
        guard glyphRange.length > 0 else { return }
        var rect = layoutManager.boundingRect(forGlyphRange: glyphRange, in: textContainer)
        rect.origin.x += textView.textContainerOrigin.x
        rect.origin.y += textView.textContainerOrigin.y
        let visible = scrollView.documentVisibleRect
        let margin: CGFloat = 24
        if rect.minY >= visible.minY + margin && rect.maxY <= visible.maxY - margin {
            return
        }
        isProgrammaticResultScroll = true
        defer { isProgrammaticResultScroll = false }
        let targetY = max(0, min(textView.frame.height - visible.height, rect.midY - visible.height * 0.35))
        scrollView.contentView.scroll(to: NSPoint(x: 0, y: max(0, targetY)))
        scrollView.reflectScrolledClipView(scrollView.contentView)
    }

    func handleResultManualScroll() {
        guard !isProgrammaticResultScroll, isReadableTabActive, resultDocumentLayout != nil else { return }
        guard resultAutoFollow else { return }
        resultAutoFollow = false
        resultFollowButton?.isHidden = false
    }

    /// Resolves a UTF-16 character click inside the readable transcript and calls
    /// `seekAndPlay(ms:)`. Always a no-op on technical tabs (SRT/VTT/JSON/etc.).
    @discardableResult
    func handleResultTranscriptClick(atUtf16Offset offset: Int) -> PlaybackTarget? {
        guard isReadableTabActive, let layout = resultDocumentLayout else { return nil }
        guard let target = layout.target(atDocumentUtf16: offset) else { return nil }
        if case .failed = resultPlayer.state { return nil }
        if case .noAudio = resultPlayer.state { return nil }
        resumeResultFollow()
        let preferredTrack = currentResult?.segmentSources[target.segmentId]
        resultPlayer.seekAndPlay(ms: target.startMs, preferredTrack: preferredTrack)
        return target
    }

    @objc func toggleResultPlayback(_ sender: Any?) {
        resultPlayer.togglePlayPause()
    }

    @objc func resultPlaybackSliderChanged(_ sender: NSSlider) {
        let event = NSApp.currentEvent?.type
        if event == .leftMouseDown || event == .leftMouseDragged {
            isDraggingResultSlider = true
        }
        let targetMs = Int(sender.doubleValue.rounded())
        resumeResultFollow()
        resultPlayer.seek(ms: targetMs)
        if event != .leftMouseDown && event != .leftMouseDragged {
            isDraggingResultSlider = false
        }
    }

    @objc func resultPlaybackRateChanged(_ sender: NSPopUpButton) {
        let index = sender.indexOfSelectedItem
        guard TranscriptPlayer.supportedRates.indices.contains(index) else { return }
        resultPlayer.setRate(TranscriptPlayer.supportedRates[index])
    }

    private func resumeResultFollow() {
        resultAutoFollow = true
        resultFollowButton?.isHidden = true
    }

    @objc func returnToResultPlayback(_ sender: Any?) {
        resumeResultFollow()
        guard isReadableTabActive, let layout = resultDocumentLayout,
              let range = layout.nearestRange(forPositionMs: resultPlayer.positionMs) else { return }
        scrollResultRangeIntoViewIfNeeded(range)
    }

    // MARK: - Responsive layout & existing Result actions

    func updateResultResponsiveLayout(windowSize: NSSize) {
        guard let panel = resultToolsPanel, let row = resultRowStack else { return }
        let width = Double(windowSize.width)
        let hasVideo = (resultPlayer as? TranscriptPlayer)?.hasVideo == true
        let autoCollapsed = ReadingLayoutPolicy.shouldCollapseInspector(windowWidth: width) || (hasVideo && width < 1440)
        if lastAutoCollapsedResultTools != autoCollapsed {
            lastAutoCollapsedResultTools = autoCollapsed
            resultToolsUserCollapsed = nil
        }
        let collapsed = (!isSidebarCollapsed && width < 1040) || (resultToolsUserCollapsed ?? autoCollapsed)
        applyResultToolsCollapsed(collapsed, panel: panel, row: row)

        let available = width - (isSidebarCollapsed ? 96 : 348) - (collapsed ? 0 : 230)
        let compact = available < 555
        let showBadge = currentResult?.timeline.map { !$0.hasWordTimestamps } ?? false
        resultModeBadge?.isHidden = !showBadge || compact
        if let follow = resultFollowButton {
            follow.toolTip = L10n.text("К воспроизведению")
            follow.image = compact ? NSImage(systemSymbolName: "scope", accessibilityDescription: follow.toolTip) : nil
            follow.imagePosition = compact ? .imageOnly : .noImage
        }
        let compactTabs = ReadingLayoutPolicy.shouldUseCompactResultTabs(windowWidth: width, tabCount: resultPages.count)
            || available < 390 + Double(resultPages.count) * 76
        resultTabsPill?.isHidden = compactTabs
        resultTabsPopup?.isHidden = !compactTabs
    }

    private func applyResultToolsCollapsed(_ collapsed: Bool, panel: NSView, row: NSStackView) {
        panel.isHidden = collapsed
        if !collapsed, panel.superview === row {
            if resultToolsHeightConstraint?.isActive != true {
                let constraint = panel.heightAnchor.constraint(equalTo: row.heightAnchor)
                constraint.isActive = true
                resultToolsHeightConstraint = constraint
            }
        }
        resultToolsToggleButton?.state = collapsed ? .off : .on
    }

    @objc func toggleResultTools(_ sender: Any?) {
        guard let panel = resultToolsPanel, let window else { return }
        let nextCollapsed = !panel.isHidden
        if !nextCollapsed, window.contentLayoutRect.width < 1040, !isSidebarCollapsed {
            toggleSidebar(nil)
        }
        resultToolsUserCollapsed = nextCollapsed
        updateResultResponsiveLayout(windowSize: window.contentLayoutRect.size)
        window.contentView?.layoutSubtreeIfNeeded()
    }

    /// Structured metadata lines shown in the on-click File Details popover.
    func resultDetailsLines() -> [String] {
        let selected = currentResult
        let outputs = existingOutputs
        var lines: [String] = []
        if let selected {
            lines.append(selected.displayName)
            for source in selected.sourceURLs {
                lines.append((source.path as NSString).abbreviatingWithTildeInPath)
            }
        }
        let status = selected?.error ?? (selected == nil
            ? L10n.text("Транскрипция появится после обработки файла.")
            : (outputs.isEmpty
                ? L10n.text("Результат получен. Сохранённые файлы недоступны.")
                : L10n.text("Готовые файлы сохранены на диске.")))
        lines.append(status)
        if let data = selected?.metadataJSON.data(using: .utf8),
           let metadata = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           let languages = metadata["languages"] as? [String] {
            let codes = languages.isEmpty ? "—" : languages.map { $0.uppercased() }.joined(separator: ", ")
            lines.append(L10n.text("Языки речи") + ": " + codes)
        }
        if !outputs.isEmpty {
            lines.append(L10n.text("Сохранённые файлы") + ": " + outputs.keys.sorted().joined(separator: ", "))
        }
        return lines
    }

    @objc func toggleResultDetails(_ sender: NSButton) {
        if let popover = resultDetailsPopover, popover.isShown {
            popover.close()
            resultDetailsPopover = nil
            return
        }
        let stack = vertical([], spacing: 6)
        let title = label("Сведения о файле", size: 14, weight: .medium, color: Palette.ink)
        stack.addArrangedSubview(title)
        for (index, line) in resultDetailsLines().enumerated() {
            let color: NSColor = index == 1 ? Palette.muted : Palette.body
            let field = wrappedLabel(line, size: index == 1 ? 11 : 12, color: color)
            field.preferredMaxLayoutWidth = 292
            field.isSelectable = true
            stack.addArrangedSubview(field)
        }
        let container = NSView(frame: NSRect(x: 0, y: 0, width: 320, height: 10))
        container.translatesAutoresizingMaskIntoConstraints = false
        embed(stack, in: container, inset: 14, fillHeight: true)
        container.widthAnchor.constraint(equalToConstant: 320).isActive = true
        container.layoutSubtreeIfNeeded()
        let controller = NSViewController()
        controller.view = container
        let popover = NSPopover()
        popover.behavior = .transient
        popover.contentViewController = controller
        popover.contentSize = container.fittingSize
        resultDetailsPopover = popover
        popover.show(relativeTo: sender.bounds, of: sender, preferredEdge: .maxY)
    }

    private var currentResult: NativeTranscriptionResult? {
        reopenedPodcast ?? transcriptionResults.first { $0.inputURL == selectedResultURL } ?? transcriptionResults.first
    }

    private var existingOutputs: [String: URL] {
        (currentResult?.outputFiles ?? [:]).filter { FileManager.default.isReadableFile(atPath: $0.value.path) }
    }

    private func readableTranscriptText(for result: NativeTranscriptionResult?) -> String {
        guard let result else { return "" }
        if !result.transcript.isEmpty { return result.transcript }
        return resultDocumentLayout?.text ?? ""
    }

    func selectResultPage(at index: Int) {
        guard resultPages.indices.contains(index) else { return }
        let page = resultPages[index]
        selectedResultTab = page.key
        resultTabsPill?.selectedSegment = index
        if let popup = resultTabsPopup, popup.numberOfItems > index {
            popup.selectItem(at: index)
        }
        clearResultHighlight()
        resultActivePlayback = nil
        (resultTranscript as? TranscriptTextView)?.findBar?.close()
        resultTranscript?.string = page.text
        resultMedia?.refreshSelection()
        if let interactiveView = resultTranscript as? TranscriptTextView {
            interactiveView.isPlaybackInteractive = isReadableTabActive && resultDocumentLayout != nil
        }
        isProgrammaticResultScroll = true
        applyTranscriptFont(to: resultTranscript, preserveScroll: false)
        resultTranscript?.scrollToBeginningOfDocument(nil)
        isProgrammaticResultScroll = false
        if isReadableTabActive {
            updateResultHighlight(forPositionMs: resultPlayer.positionMs)
        }
    }

    @objc private func resultTabChanged(_ sender: PillSelector) {
        selectResultPage(at: sender.selectedSegment)
    }

    @objc private func resultTabPopupChanged(_ sender: NSPopUpButton) {
        selectResultPage(at: sender.indexOfSelectedItem)
    }

    @objc private func resultFileChanged(_ sender: NSPopUpButton) {
        guard transcriptionResults.indices.contains(sender.indexOfSelectedItem) else { return }
        detachResultPlayback()
        selectedResultURL = transcriptionResults[sender.indexOfSelectedItem].inputURL
        show(page: .result)
    }

    @objc private func resultOutputChanged(_ sender: NSPopUpButton) {
        selectedOutputFormat = sender.titleOfSelectedItem
    }

    @objc func editTranscript(_ sender: Any?) {
        guard let result = currentResult, window.attachedSheet == nil, resultEditor == nil else { return }
        resultPlayer.pause()
        resultMedia?.closeSeparate()
        let editor = ResultEditor(owner: self, result: result, layout: resultDocumentLayout)
        resultEditor = editor
        let selection = isReadableTabActive ? resultTranscript?.selectedRange() : nil
        window.beginSheet(editor.panel) { [weak self] _ in
            self?.resultEditor = nil
            self?.resultMedia?.refreshMode()
        }
        editor.focus(selection)
    }

    @objc private func copyResult(_ sender: Any?) {
        let text = readableTranscriptText(for: currentResult)
        guard !text.isEmpty else { return }
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(text, forType: .string)
    }

    @objc private func useResultForLLM(_ sender: Any?) {
        let text = readableTranscriptText(for: currentResult)
        guard !text.isEmpty else { return }
        defaults.set(text, forKey: "llm.source")
        show(page: .llm)
    }

    @objc private func openResultOutput(_ sender: Any?) {
        guard let key = selectedOutputFormat, let url = existingOutputs[key] else {
            showNotice("Не удалось открыть файл", "Файл результата больше недоступен.")
            return
        }
        if !NSWorkspace.shared.open(url) { showNotice("Не удалось открыть файл", url.path) }
    }

    @objc private func revealResultOutputs(_ sender: Any?) {
        guard let key = selectedOutputFormat, let url = existingOutputs[key] else {
            showNotice("Не удалось открыть файл", "Файл результата больше недоступен.")
            return
        }
        NSWorkspace.shared.activateFileViewerSelecting([url])
    }
}
