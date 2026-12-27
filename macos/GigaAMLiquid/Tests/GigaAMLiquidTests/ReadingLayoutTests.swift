import AppKit
import GigaAMLiquidCore
import Testing
@testable import GigaAMLiquid

@Suite(.serialized)
struct ReadingLayoutTests {
    // Baseline measured before Task 1 changes at 1280x720:
    // Result area: scroll top = 178.0 pt, first transcript line = 190.0 pt (transcript height = 333.0 pt).
    // Live area: scroll top = 468.0 pt, first transcript line = 480.0 pt (transcript height = 120.0 pt).
    private static let baselineResultFirstLineY: CGFloat = 190.0
    private static let baselineLiveFirstLineY: CGFloat = 480.0

    private func makeIsolatedDefaults() -> (UserDefaults, String) {
        let suite = "GigaAMLiquidTests.ReadingLayout.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defaults.removePersistentDomain(forName: suite)
        return (defaults, suite)
    }

    private func makeFixtureResult(in dir: URL, paragraphs: Int = 4) throws -> NativeTranscriptionResult {
        let inputURL = dir.appendingPathComponent("meeting.wav")
        let txtURL = dir.appendingPathComponent("meeting.txt")
        let srtURL = dir.appendingPathComponent("meeting.srt")
        let text = (0..<paragraphs).map { index in
            "Абзац \(index): длинная реплика стенограммы для проверки переноса строк, прокрутки и сохранения позиции при смене масштаба текста."
        }.joined(separator: "\n")
        try text.write(to: txtURL, atomically: true, encoding: .utf8)
        try "1\n00:00:00,000 --> 00:00:02,000\nАбзац 0\n".write(to: srtURL, atomically: true, encoding: .utf8)
        return NativeTranscriptionResult(
            inputURL: inputURL,
            transcript: text,
            outputFiles: ["txt": txtURL, "srt": srtURL],
            error: nil,
            metadataJSON: #"{"languages":["ru"]}"#
        )
    }

    @MainActor
    private func makeWindowController(defaults: UserDefaults, size: NSSize = NSSize(width: 1280, height: 720)) -> AppController {
        _ = NSApplication.shared
        let controller = AppController(defaults: defaults)
        controller.installMainMenu()
        controller.buildWindow()
        controller.window.setContentSize(size)
        controller.window.contentView?.layoutSubtreeIfNeeded()
        return controller
    }

    @MainActor
    private func descendants(of view: NSView) -> [NSView] {
        [view] + view.subviews.flatMap(descendants)
    }

    @MainActor
    private func findControl(_ id: String, in root: NSView) -> NSView? {
        descendants(of: root).first { $0.identifier?.rawValue == id }
    }

    @MainActor
    private func resize(_ controller: AppController, to size: NSSize) {
        controller.window.setContentSize(size)
        controller.updateResponsiveLayout()
        controller.window.contentView?.layoutSubtreeIfNeeded()
    }

    @MainActor @Test func openTranscriptFromSidebarAndCompactProcessingWindow() throws {
        let (defaults, suite) = makeIsolatedDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        let controller = makeWindowController(defaults: defaults)
        controller.show(page: .processing)
        let root = try #require(controller.window.contentView)
        let sidebar = try #require(findControl("result", in: root) as? NSButton)
        #expect(!sidebar.isHiddenOrHasHiddenAncestor)
        #expect(sidebar.title == L10n.text("Результат"))
        #expect(controller.processingResultButton?.isEnabled == false)

        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let item = try makeFixtureResult(in: dir)
        controller.transcriptionResults = [item]
        controller.refreshSelectedFiles()
        sidebar.performClick(nil)
        #expect(controller.resultTranscript?.string == item.transcript)
        #expect(controller.resultPlaybackBar?.isHidden == false)

        controller.selectResultPage(at: 1)
        controller.show(page: .processing)
        resize(controller, to: NSSize(width: 640, height: 540))
        #expect(controller.isSidebarCollapsed)
        let shortcut = try #require(findControl("transcription.result", in: root) as? NSButton)
        #expect(!shortcut.isHiddenOrHasHiddenAncestor)
        #expect(shortcut.frame.width >= shortcut.intrinsicContentSize.width)
        shortcut.performClick(nil)
        #expect(controller.resultTranscript?.string == item.transcript)
    }

    // MARK: - Persistence & normalization

    @MainActor @Test func scaleAfterRestartAndReset() throws {
        let (defaults, suite) = makeIsolatedDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }

        func scaleAfterRestart(_ percent: Int) -> Int {
            let first = AppController(defaults: defaults)
            first.setTranscriptScalePercent(percent)
            let restarted = AppController(defaults: defaults)
            return restarted.transcriptScalePercent
        }

        func resetScale() -> Int {
            let controller = AppController(defaults: defaults)
            return controller.resetTranscriptScaleValue()
        }

        #expect(TranscriptScale.defaultsKey == "transcript_scale_percent")
        #expect(TranscriptScale.allowedSteps == [85, 100, 115, 125, 150, 175, 200])
        #expect(scaleAfterRestart(125) == 125)
        #expect(defaults.integer(forKey: "transcript_scale_percent") == 125)
        #expect(resetScale() == 100)
        #expect(defaults.integer(forKey: "transcript_scale_percent") == 100)

        // Clamping and unsupported values
        #expect(scaleAfterRestart(50) == 85)
        #expect(scaleAfterRestart(260) == 200)
        #expect(scaleAfterRestart(0) == 100)
        #expect(scaleAfterRestart(-40) == 100)
        #expect(scaleAfterRestart(110) == 115)
        #expect(scaleAfterRestart(130) == 125)

        defaults.set(true, forKey: "transcript_scale_percent")
        #expect(TranscriptScale.load(from: defaults) == 100)
        defaults.set("150", forKey: "transcript_scale_percent")
        #expect(TranscriptScale.load(from: defaults) == 150)
        defaults.set("invalid", forKey: "transcript_scale_percent")
        #expect(TranscriptScale.load(from: defaults) == 100)

        // Restarted controller applies saved 125% scale to Result and Live transcripts.
        #expect(scaleAfterRestart(125) == 125)
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let restarted = makeWindowController(defaults: defaults)
        let item = try makeFixtureResult(in: dir)
        restarted.transcriptionResults = [item]
        restarted.selectedResultURL = item.inputURL
        restarted.show(page: .result)
        let expected125 = CGFloat(TranscriptScale.pointSize(baseSystemSize: Double(NSFont.systemFontSize), percent: 125))
        #expect(abs((restarted.resultTranscript?.font?.pointSize ?? 0) - expected125) < 0.01)

        restarted.show(page: .live)
        #expect(abs((restarted.liveTranscriptView?.font?.pointSize ?? 0) - expected125) < 0.01)
    }

    // MARK: - Aa menu, shortcuts, and scope isolation

    @MainActor @Test func scaleMenuShortcutsAndScopeIsolation() throws {
        let (defaults, suite) = makeIsolatedDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let controller = makeWindowController(defaults: defaults)
        let item = try makeFixtureResult(in: dir)
        let originalTxt = try Data(contentsOf: try #require(item.outputFiles["txt"]))
        controller.transcriptionResults = [item]
        controller.selectedResultURL = item.inputURL
        controller.show(page: .result)

        let scaleButton = try #require(controller.resultScaleButton)
        #expect(scaleButton.title == L10n.text("Аа"))
        #expect(scaleButton.accessibilityLabel() == L10n.text("Размер текста"))

        let menu = controller.makeTranscriptScaleMenu()
        let stepTags = menu.items.filter { !$0.isSeparatorItem }.dropLast().map(\.tag)
        #expect(stepTags == [85, 100, 115, 125, 150, 175, 200])
        #expect(menu.items.last?.tag == 100)

        let chromeFontBefore = scaleButton.font?.pointSize

        func sendShortcut(_ chars: String, raw: String, modifiers: NSEvent.ModifierFlags) throws {
            let event = try #require(NSEvent.keyEvent(
                with: .keyDown,
                location: .zero,
                modifierFlags: modifiers,
                timestamp: 0,
                windowNumber: controller.window.windowNumber,
                context: nil,
                characters: chars,
                charactersIgnoringModifiers: raw,
                isARepeat: false,
                keyCode: 0
            ))
            #expect(controller.window.performKeyEquivalent(with: event))
        }

        // Cmd+= -> 115, Cmd++ -> 125, Cmd+- -> 115, Cmd+0 -> 100
        try sendShortcut("=", raw: "=", modifiers: [.command])
        #expect(controller.transcriptScalePercent == 115)
        try sendShortcut("+", raw: "=", modifiers: [.command, .shift])
        #expect(controller.transcriptScalePercent == 125)
        try sendShortcut("-", raw: "-", modifiers: [.command])
        #expect(controller.transcriptScalePercent == 115)
        try sendShortcut("0", raw: "0", modifiers: [.command])
        #expect(controller.transcriptScalePercent == 100)

        // Scale to 175% and verify chrome + exports on disk are untouched.
        controller.setTranscriptScalePercent(175)
        let expected175 = CGFloat(TranscriptScale.pointSize(baseSystemSize: Double(NSFont.systemFontSize), percent: 175))
        #expect(abs((controller.resultTranscript?.font?.pointSize ?? 0) - expected175) < 0.01)
        #expect(scaleButton.font?.pointSize == chromeFontBefore)
        #expect(try Data(contentsOf: try #require(item.outputFiles["txt"])) == originalTxt)

        // Live header also exposes Aa button, and assistant answer font is untouched.
        controller.show(page: .live)
        let liveScaleButton = try #require(controller.liveScaleButton)
        #expect(liveScaleButton.title == L10n.text("Аа"))
        #expect(abs((controller.liveTranscriptView?.font?.pointSize ?? 0) - expected175) < 0.01)
        #expect(abs((controller.liveAnswerView?.font?.pointSize ?? 0) - 13.0) < 0.01)
    }

    @MainActor @Test func findInFreshAndSavedTranscripts() throws {
        let (defaults, suite) = makeIsolatedDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let controller = makeWindowController(defaults: defaults)
        let item = try makeFixtureResult(in: dir, paragraphs: 100)
        let saved = try #require(item.outputFiles["txt"])
        let original = try Data(contentsOf: saved)
        controller.transcriptionResults = [item]
        controller.show(page: .result)

        func send(_ key: String, _ flags: NSEvent.ModifierFlags = []) throws {
            let event = try #require(NSEvent.keyEvent(
                with: .keyDown, location: .zero, modifierFlags: flags, timestamp: 0,
                windowNumber: controller.window.windowNumber, context: nil, characters: key,
                charactersIgnoringModifiers: key, isARepeat: false, keyCode: 0))
            #expect(controller.window.performKeyEquivalent(with: event))
        }

        for fromDisk in [false, true] {
            if fromDisk {
                controller.show(page: .history)
                let history = try #require(controller.pageScroll.documentView)
                #expect(findControl("history.openTranscript", in: history) != nil)
                try controller.openSavedTranscript(saved)
            }
            let doc = try #require(controller.pageScroll.documentView)
            let text = try #require(controller.resultTranscript as? TranscriptTextView)
            let bar = try #require(text.findBar)
            let button = try #require(findControl("result.find", in: doc) as? NSButton)
            let selection = NSRange(location: 1, length: 4)
            text.setSelectedRange(selection)
            let position = controller.resultPlayer.positionMs
            if fromDisk { button.performClick(nil) } else { try send("f", .command) }
            #expect(!bar.row.isHidden)
            bar.field.stringValue = "РЕПЛИКА стеногр"
            bar.controlTextDidChange(Notification(name: NSControl.textDidChangeNotification, object: bar.field))
            let counter = try #require(findControl("result.find.count", in: doc) as? NSTextField)
            #expect(counter.stringValue == "1 / 100")
            try send("\r", .shift)
            #expect(counter.stringValue == "100 / 100")
            #expect(text.visibleRect.minY > 0)
            try send("\r")
            #expect(counter.stringValue == "1 / 100")
            try send("\u{1b}")
            #expect(bar.row.isHidden)
            #expect(bar.find.matches.isEmpty)
            #expect(text.selectedRange() == selection)
            #expect(text.string == item.transcript)
            #expect(controller.resultPlayer.positionMs == position)
            #expect(try Data(contentsOf: saved) == original)
        }
    }

    // MARK: - Compact single-row header at 1280x720

    @MainActor @Test func compactSingleRowHeaderAt1280x720() throws {
        let (defaults, suite) = makeIsolatedDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let controller = makeWindowController(defaults: defaults, size: NSSize(width: 1280, height: 720))
        let item = try makeFixtureResult(in: dir, paragraphs: 20)
        controller.transcriptionResults = [item]
        controller.selectedResultURL = item.inputURL
        controller.show(page: .result)

        let doc = try #require(controller.pageScroll.documentView)
        let textView = try #require(controller.resultTranscript)
        let editorScroll = try #require(textView.enclosingScrollView)
        let headerRow = try #require(findControl("result.header", in: doc))

        let scrollTopInArea = doc.convert(editorScroll.bounds, from: editorScroll).minY
        let glyphRect = textView.layoutManager?.lineFragmentRect(forGlyphAt: 0, effectiveRange: nil) ?? .zero
        let firstLineInText = NSPoint(x: textView.textContainerOrigin.x + glyphRect.minX,
                                      y: textView.textContainerOrigin.y + glyphRect.minY)
        let firstLineInArea = doc.convert(firstLineInText, from: textView).y

        // Single compact control row inside the Result area, drastically shorter than baseline 190 pt.
        #expect(headerRow.frame.height <= 34.0)
        #expect(scrollTopInArea <= 60.0)
        #expect(firstLineInArea <= 76.0)
        #expect(firstLineInArea < Self.baselineResultFirstLineY - 100.0)
        #expect(editorScroll.frame.height > 450.0)

        // Check full-window distance from top of 1280x720 content view to first transcript line too.
        let windowContent = try #require(controller.window.contentView)
        let firstLineInWindow = windowContent.convert(firstLineInText, from: textView)
        let windowTopToFirstLine = windowContent.isFlipped ? firstLineInWindow.y : (windowContent.bounds.height - firstLineInWindow.y)
        #expect(windowTopToFirstLine < 200.0)

        // Extra metadata (file path, status, languages, saved formats) moved to Details popover data.
        let details = controller.resultDetailsLines()
        #expect(details.contains { $0.contains("meeting.wav") })
        #expect(details.contains { $0.contains("RU") })
        #expect(details.contains { $0.contains("srt") && $0.contains("txt") })

        // Verify Live compact header height at 1280x720 as well.
        controller.show(page: .live)
        let liveDoc = try #require(controller.pageScroll.documentView)
        let liveText = try #require(controller.liveTranscriptView)
        let liveScroll = try #require(liveText.enclosingScrollView)
        let liveFirstLineInArea = liveDoc.convert(liveText.textContainerOrigin, from: liveText).y
        #expect(liveFirstLineInArea < Self.baselineLiveFirstLineY - 250.0)
        #expect(liveScroll.frame.height > 300.0)
        #expect(controller.isLiveParametersCollapsed)
    }

    // MARK: - Narrow-window auto-collapse & manual toggle

    @MainActor @Test func narrowWindowAutoCollapsesSidebarAndParametersAndToggles() throws {
        let (defaults, suite) = makeIsolatedDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let controller = makeWindowController(defaults: defaults, size: NSSize(width: 1280, height: 720))
        let item = try makeFixtureResult(in: dir)
        controller.transcriptionResults = [item]
        controller.selectedResultURL = item.inputURL
        controller.show(page: .result)

        // Wide 1280x720: sidebar and Result tools panel visible, PillSelector tabs shown.
        #expect(!controller.isSidebarCollapsed)
        #expect(!controller.isResultToolsCollapsed)
        #expect(controller.resultTabsPill?.isHidden == false)
        #expect(controller.resultTabsPopup?.isHidden == true)

        // Narrow 760x720: sidebar and Result tools auto-collapse, compact tab popup takes over.
        resize(controller, to: NSSize(width: 760, height: 720))
        #expect(controller.isSidebarCollapsed)
        #expect(controller.isResultToolsCollapsed)
        #expect(controller.resultTabsPill?.isHidden == true)
        #expect(controller.resultTabsPopup?.isHidden == false)

        // Manual toggles work while narrow and keep non-zero layout bounds.
        controller.toggleSidebar(nil)
        #expect(!controller.isSidebarCollapsed)
        controller.toggleSidebar(nil)
        #expect(controller.isSidebarCollapsed)

        controller.toggleResultTools(nil)
        #expect(!controller.isResultToolsCollapsed)
        #expect((controller.resultToolsPanel?.frame.width ?? 0) >= 200)
        #expect((controller.resultToolsPanel?.frame.height ?? 0) > 200)
        controller.toggleResultTools(nil)
        #expect(controller.isResultToolsCollapsed)

        // Widening back auto-expands sidebar and Result tools panel.
        resize(controller, to: NSSize(width: 1280, height: 720))
        #expect(!controller.isSidebarCollapsed)
        #expect(!controller.isResultToolsCollapsed)

        // Live page: wide + tall shows parameters, narrow auto-collapses, toggle expands/collapses.
        resize(controller, to: NSSize(width: 1240, height: 900))
        controller.show(page: .live)
        #expect(!controller.isSidebarCollapsed)
        #expect(!controller.isLiveParametersCollapsed)

        resize(controller, to: NSSize(width: 760, height: 900))
        #expect(controller.isSidebarCollapsed)
        #expect(controller.isLiveParametersCollapsed)

        controller.toggleLiveParameters(nil)
        #expect(!controller.isLiveParametersCollapsed)
        #expect(controller.liveParametersPanel?.orientation == .vertical)
        #expect((controller.liveParametersPanel?.frame.width ?? 0) > 400)
        controller.toggleLiveParameters(nil)
        #expect(controller.isLiveParametersCollapsed)
    }

    @MainActor @Test func liveInheritsSharedDiarizationUnlessExplicitlyOverridden() {
        let (defaults, suite) = makeIsolatedDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set("sortformer", forKey: "settings.diarizationEngine")
        let controller = AppController(defaults: defaults)
        let engines = SettingsSchema.availableDiarizationEngines
        #expect(controller.option("live.diarizationEngine", values: engines) == "sortformer")
        defaults.set("onnx", forKey: "live.diarizationEngine")
        #expect(controller.option("live.diarizationEngine", values: engines) == "onnx")
        #expect(controller.option("settings.diarizationEngine", values: engines) == "sortformer")
    }

    @MainActor @Test func folderRowsStayAlignedAndEditableWithLongPaths() throws {
        let (defaults, suite) = makeIsolatedDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        let path = "/Volumes/Архив/" + String(repeating: "Длинное имя папки/", count: 10) + "Сессии"
        defaults.set(path, forKey: "live.sessionRoot")
        defaults.set(path, forKey: "output.path")
        let controller = makeWindowController(defaults: defaults)
        let root = try #require(controller.window.contentView)

        func checkRow(_ fieldID: String, _ buttonID: String) throws {
            let field = try #require(findControl(fieldID, in: root) as? NSTextField)
            let button = try #require(findControl(buttonID, in: root) as? NSButton)
            let input = root.convert(field.bounds, from: field)
            let picker = root.convert(button.bounds, from: button)
            #expect(input.height >= 28)
            #expect(abs(input.height - picker.height) < 1)
            #expect(abs(input.midY - picker.midY) < 1)
            #expect(input.width > 120)
            #expect(input.maxX < picker.minX)
            #expect(picker.maxX <= root.bounds.maxX)
            #expect(field.lineBreakMode == .byTruncatingMiddle)
            #expect(field.isEditable)
            #expect(controller.window.makeFirstResponder(field))
            #expect(field.currentEditor()?.string == path)
            controller.window.makeFirstResponder(nil)
        }

        for width: CGFloat in [1240, 680] {
            resize(controller, to: NSSize(width: width, height: 900))
            controller.show(page: .live)
            if controller.isLiveParametersCollapsed { controller.toggleLiveParameters(nil) }
            try checkRow("live.sessionRoot", "live.chooseRoot")
            let panel = try #require(controller.liveParametersPanel)
            if panel.orientation == .vertical {
                let card = try #require(controller.liveParametersCard)
                #expect(abs(card.frame.width - panel.frame.width) < 1)
            }
            controller.show(page: .processing)
            try checkRow("output.path", "output.choose")
        }
    }

    // MARK: - In-place scale update & scroll anchor preservation

    @MainActor @Test func inPlaceScaleUpdatePreservesViewsSelectionAndScrollAnchor() throws {
        let (defaults, suite) = makeIsolatedDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let controller = makeWindowController(defaults: defaults, size: NSSize(width: 1280, height: 720))
        let item = try makeFixtureResult(in: dir, paragraphs: 120)
        controller.transcriptionResults = [item]
        controller.selectedResultURL = item.inputURL
        controller.show(page: .result)

        let docBefore = try #require(controller.pageScroll.documentView)
        let textView = try #require(controller.resultTranscript)
        let scrollView = try #require(textView.enclosingScrollView)
        let docID = ObjectIdentifier(docBefore)
        let textID = ObjectIdentifier(textView)

        // Scroll to paragraph 40 and select a phrase inside it.
        let nsText = textView.string as NSString
        let targetRange = nsText.range(of: "Абзац 40:")
        try #require(targetRange.location != NSNotFound)
        textView.setSelectedRange(targetRange)

        let lm = try #require(textView.layoutManager)
        let tc = try #require(textView.textContainer)
        lm.ensureLayout(for: tc)
        let targetGlyph = lm.glyphIndexForCharacter(at: targetRange.location)
        let lineRect = lm.lineFragmentRect(forGlyphAt: targetGlyph, effectiveRange: nil)
        scrollView.contentView.scroll(to: NSPoint(x: 0, y: textView.textContainerOrigin.y + lineRect.minY))
        scrollView.reflectScrolledClipView(scrollView.contentView)
        #expect(controller.topVisibleParagraphIndex(in: textView) == 40)

        for step in [150, 200, 125, 85, 100] {
            controller.setTranscriptScalePercent(step)
            #expect(ObjectIdentifier(try #require(controller.pageScroll.documentView)) == docID)
            #expect(ObjectIdentifier(try #require(controller.resultTranscript)) == textID)
            #expect(textView.selectedRange() == targetRange)
            let expectedSize = CGFloat(TranscriptScale.pointSize(baseSystemSize: Double(NSFont.systemFontSize), percent: step))
            #expect(abs((textView.font?.pointSize ?? 0) - expectedSize) < 0.01)
            #expect(controller.topVisibleParagraphIndex(in: textView) == 40)
        }

        // Same check on Live transcript view.
        controller.liveFinals = (0..<120).map { (id: "f\($0)", revision: 0, source: LiveSource.mic, sampleStart: 0, sampleEnd: 0, text: "Фраза \($0): проверка удержания абзаца в Live при изменении размера шрифта.", speaker: nil, words: []) }
        controller.liveFinalsRevision += 1
        controller.show(page: .live)
        let liveDocID = ObjectIdentifier(try #require(controller.pageScroll.documentView))
        let liveView = try #require(controller.liveTranscriptView)
        let liveScroll = try #require(liveView.enclosingScrollView)
        let liveID = ObjectIdentifier(liveView)

        let liveNS = liveView.string as NSString
        let liveRange = liveNS.range(of: "Фраза 35:")
        try #require(liveRange.location != NSNotFound)
        let liveLM = try #require(liveView.layoutManager)
        let liveTC = try #require(liveView.textContainer)
        liveLM.ensureLayout(for: liveTC)
        let liveGlyph = liveLM.glyphIndexForCharacter(at: liveRange.location)
        let liveLine = liveLM.lineFragmentRect(forGlyphAt: liveGlyph, effectiveRange: nil)
        liveScroll.contentView.scroll(to: NSPoint(x: 0, y: liveView.textContainerOrigin.y + liveLine.minY))
        liveScroll.reflectScrolledClipView(liveScroll.contentView)
        #expect(controller.topVisibleParagraphIndex(in: liveView) == 35)

        for step in [150, 200, 100] {
            controller.setTranscriptScalePercent(step)
            #expect(ObjectIdentifier(try #require(controller.pageScroll.documentView)) == liveDocID)
            #expect(ObjectIdentifier(try #require(controller.liveTranscriptView)) == liveID)
            #expect(controller.topVisibleParagraphIndex(in: liveView) == 35)
        }
    }

    // MARK: - 200% scale usability in narrow window

    @MainActor @Test func twoHundredPercentScaleIsUsableInNarrowWindow() throws {
        let (defaults, suite) = makeIsolatedDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let controller = makeWindowController(defaults: defaults, size: NSSize(width: 680, height: 720))
        controller.setTranscriptScalePercent(200)
        let item = try makeFixtureResult(in: dir, paragraphs: 30)
        controller.transcriptionResults = [item]
        controller.selectedResultURL = item.inputURL
        controller.show(page: .result)

        let root = try #require(controller.window.contentView)
        let textView = try #require(controller.resultTranscript)
        let scrollView = try #require(textView.enclosingScrollView)
        let expected200 = CGFloat(TranscriptScale.pointSize(baseSystemSize: Double(NSFont.systemFontSize), percent: 200))
        #expect(abs((textView.font?.pointSize ?? 0) - expected200) < 0.01)
        #expect(textView.frame.width <= scrollView.contentSize.width + 1.0)
        #expect(textView.frame.height > scrollView.contentSize.height)
        #expect(textView.isSelectable)
        // Selection and standard copy keep working at 200% scale.
        let sampleRange = (textView.string as NSString).range(of: "Абзац 0:")
        try #require(sampleRange.location != NSNotFound)
        textView.setSelectedRange(sampleRange)
        #expect(textView.selectedRange() == sampleRange)

        // All visible Result header controls stay inside the window without overlap.
        let requiredResultControls = ["result.file", "result.tabPopup", "result.copy.quick", "result.details", "result.textScale", "result.tools.toggle"]
        var rects: [NSRect] = []
        for id in requiredResultControls {
            let control = try #require(findControl(id, in: root))
            #expect(!control.isHidden)
            let frameInRoot = root.convert(control.bounds, from: control)
            #expect(frameInRoot.width >= 24)
            #expect(frameInRoot.height >= 24)
            #expect(root.bounds.insetBy(dx: -1, dy: -1).contains(frameInRoot))
            for previous in rects {
                #expect(!previous.intersects(frameInRoot.insetBy(dx: 0.5, dy: 0.5)))
            }
            rects.append(frameInRoot)
        }

        // Same 200% + narrow check on Live.
        controller.liveFinals = (0..<30).map { (id: "l\($0)", revision: 0, source: LiveSource.mic, sampleStart: 0, sampleEnd: 0, text: "Живая строка \($0) для проверки крупного шрифта в узком окне.", speaker: nil, words: []) }
        controller.liveFinalsRevision += 1
        controller.show(page: .live)
        let liveView = try #require(controller.liveTranscriptView)
        let liveScroll = try #require(liveView.enclosingScrollView)
        #expect(abs((liveView.font?.pointSize ?? 0) - expected200) < 0.01)
        #expect(liveView.frame.width <= liveScroll.contentSize.width + 1.0)
        #expect(liveView.frame.height > liveScroll.contentSize.height)

        for id in ["live.start", "live.parameters.toggle", "live.textScale", "live.question", "live.ask"] {
            let control = try #require(findControl(id, in: root))
            #expect(!control.isHidden)
            let frameInRoot = root.convert(control.bounds, from: control)
            #expect(frameInRoot.width >= 24)
            #expect(frameInRoot.height >= 24)
            #expect(root.bounds.insetBy(dx: -1, dy: -1).contains(frameInRoot))
        }
    }

    // MARK: - Bilingual RU/EN localization

    @Test func bilingualReadingLabelsHaveRussianAndEnglish() {
        let pairs: [(String, String)] = [
            ("Аа", "Aa"),
            ("Вид", "View"),
            ("Увеличить текст", "Increase Text Size"),
            ("Уменьшить текст", "Decrease Text Size"),
            ("Сбросить размер текста", "Reset Text Size"),
            ("Размер текста", "Text size"),
            ("Размер текста · %@%%", "Text size · %@%%"),
            ("Сбросить (100%)", "Reset (100%)"),
            ("Показать или скрыть боковую панель", "Toggle sidebar"),
            ("Сведения о файле", "File details"),
            ("Параметры и файлы", "Parameters and files"),
            ("Параметры записи", "Recording parameters"),
            ("Формат просмотра", "View format")
        ]
        for (ru, en) in pairs {
            #expect(L10n.text(ru, english: false) == ru)
            #expect(L10n.text(ru, english: true) == en)
        }
    }
}
