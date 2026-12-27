import AppKit
import AVFoundation
import GigaAMLiquidCore
import Testing
@testable import GigaAMLiquid

@Suite(.serialized) struct VideoPlaybackTests {
    private static let root = (0..<5).reduce(URL(fileURLWithPath: #filePath)) { url, _ in url.deletingLastPathComponent() }
    private static let ffmpeg = root.appendingPathComponent("bin/ffmpeg")
    private static let speech = root.appendingPathComponent("tests/fixtures/liquid_smoke.wav")

    private let timeline = PlaybackTimeline(segments: [
        PlaybackSegment(id: 1, startMs: 200, endMs: 1500, text: "Да, да", speaker: "Первый", words: [
            PlaybackWord(startMs: 300, endMs: 520, fromUtf16: 0, toUtf16: 2),
            PlaybackWord(startMs: 900, endMs: 1300, fromUtf16: 4, toUtf16: 6)
        ]),
        PlaybackSegment(id: 2, startMs: 1700, endMs: 2300, text: "Потом", speaker: "Второй")
    ])

    @Test func selectionExcludesHeadersAndUsesWholeWordsOrUtterances() {
        let layout = TranscriptDocumentLayout(timeline: timeline)
        let body = layout.text as NSString
        #expect(layout.playbackRange(for: body.range(of: "[Первый]")) == nil)
        #expect(layout.playbackRange(for: body.range(of: ", ")) == nil)
        #expect(layout.playbackRange(for: NSRange(location: 0, length: 0)) == nil)
        #expect(layout.playbackRange(for: body.range(of: "а,")) == 300..<520)
        #expect(layout.playbackRange(for: body.range(of: "да")) == 900..<1300)
        #expect(layout.playbackRange(for: body.range(of: "да\n\n[Второй]\nПо")) == 900..<2300)
        #expect(layout.playbackRange(for: body.range(of: "отом")) == 1700..<2300)
    }

    @Test func partialAlignmentDoesNotDropSelectedWords() {
        let span = PlaybackSegment(id: 1, startMs: 100, endMs: 1600, text: "Да, точно да.", words: [
            PlaybackWord(startMs: 300, endMs: 520, fromUtf16: 0, toUtf16: 2),
            PlaybackWord(startMs: 900, endMs: 1300, fromUtf16: 10, toUtf16: 12)
        ])
        let layout = TranscriptDocumentLayout(timeline: PlaybackTimeline(segments: [span]))
        let text = layout.text as NSString
        #expect(layout.playbackRange(for: text.range(of: "точно")) == 100..<1600)
        #expect(layout.playbackRange(for: text.range(of: "Да, точно")) == 100..<1600)
        #expect(layout.playbackRange(for: text.range(of: "точно да")) == 100..<1600)
        #expect(layout.playbackRange(for: text.range(of: "Да, ")) == 300..<520)
        #expect(layout.playbackRange(for: text.range(of: "да.")) == 900..<1300)
        #expect(layout.playbackRange(for: text.range(of: ".")) == nil)
    }

    @MainActor @Test func undoRestoresTimedSelectionAfterDeletingOrReplacingSpeech() throws {
        _ = NSApplication.shared
        let suite = "GigaAMLiquidTests.Undo.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let owner = AppController(defaults: defaults)
        owner.buildWindow()
        defer { owner.window.orderOut(nil) }
        let layout = TranscriptDocumentLayout(timeline: timeline)
        let result = NativeTranscriptionResult(inputURL: Self.speech, transcript: layout.text, outputFiles: [:],
                                               error: nil, metadataJSON: "", timeline: timeline)
        let editor = ResultEditor(owner: owner, result: result, layout: layout)
        defer { editor.closeEditor() }
        let text = editor.text
        editor.focus(nil)
        let manager = try #require(text.undoManager)
        let second = (layout.text as NSString).range(of: "да")
        for (replacement, range) in [("", second), ("Иначе", (layout.text as NSString).range(of: "Да, да"))] {
            text.breakUndoCoalescing()
            text.insertText(replacement, replacementRange: range)
            #expect(text.string != layout.text)
            manager.undo()
            #expect(text.string == layout.text)
            text.setSelectedRange(second)
            #expect(editor.selectedTime() == 900..<1300)
            #expect(editor.targetAtCursor()?.startMs == 900)
            manager.redo()
            #expect(text.string != layout.text)
            manager.undo()
            text.setSelectedRange(second)
            #expect(editor.selectedTime() == 900..<1300)
        }
    }

    @MainActor private func until(_ condition: () -> Bool) async throws {
        for _ in 0..<400 {
            if condition() { return }
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        try #require(condition())
    }

    @MainActor private func view(_ key: String, in root: NSView) -> NSView? {
        if root.identifier?.rawValue == key { return root }
        for child in root.subviews {
            if let found = view(key, in: child) { return found }
        }
        return nil
    }

    @MainActor @Test func selectionStopsOnTheRecordingAndThenAllowsNormalPlayback() async throws {
        let player = TranscriptPlayer()
        defer { player.detach() }
        player.volume = 0
        player.load(url: Self.speech)
        try await until { player.state == .ready }
        #expect(!player.hasVideo)
        player.setRate(2)
        player.playSelection(300..<650)
        try await until { player.state == .paused && player.positionMs >= 640 }
        #expect(abs(player.positionMs - 650) < 30)
        player.togglePlayPause()
        try await until { player.positionMs > 770 }
        player.playSelection(210..<1200)
        try await until { player.state == .playing && player.positionMs < 500 }
        player.seek(ms: 1450)
        try await until { player.positionMs > 1550 }
    }

    @MainActor @Test(.enabled(if: FileManager.default.isExecutableFile(atPath: ffmpeg.path)))
    func realVideoSwitchKeepsSelectionClockAndDraftAndExportsClip() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let movie = directory.appendingPathComponent("test.mp4")
        let command = Process()
        command.executableURL = Self.ffmpeg
        command.arguments = ["-nostdin", "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=160x90:r=25:d=3",
                             "-i", Self.speech.path, "-c:v", "libx264", "-c:a", "aac", "-shortest", movie.path]
        try command.run()
        command.waitUntilExit()
        try #require(command.terminationStatus == 0)
        _ = NSApplication.shared
        let suite = "GigaAMLiquidTests.Video.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let owner = AppController(defaults: defaults)
        owner.buildWindow()
        defer { owner.detachResultPlayback(); owner.window.orderOut(nil) }
        let result = NativeTranscriptionResult(inputURL: movie, transcript: "Да, да\nПотом", outputFiles: [:],
                                               error: nil, metadataJSON: "", timeline: timeline)
        owner.transcriptionResults = [result]
        owner.show(page: .result)
        let player = try #require(owner.resultPlayer as? TranscriptPlayer)
        try await until { player.hasVideo && player.state == .ready }
        let media = try #require(owner.resultMedia)
        let mode = try #require(view("result.video.mode", in: media) as? PillSelector)
        let scroll = try #require(owner.resultTranscriptScroll)
        let text = try #require(owner.resultTranscript)
        let words = (text.string as NSString).range(of: "да")
        let canvas = try #require(view("result.video.canvas", in: media) as? TranscriptVideoCanvas)
        let original = try #require(canvas.player)
        player.volume = 0.02
        player.setRate(1.5)
        player.seek(ms: 990)
        text.setSelectedRange(words)
        for width in [1280, 640, 760, 1440] {
            owner.window.setContentSize(NSSize(width: width, height: width == 640 ? 540 : 720))
            owner.updateResponsiveLayout()
            owner.window.contentView?.layoutSubtreeIfNeeded()
            #expect(!canvas.frame.intersects(scroll.frame))
            #expect(canvas.frame.height > 70 && scroll.frame.height >= 90)
            #expect(canvas.frame.width > 200 && scroll.frame.width > 280)
            #expect(mode.selectedSegment == 0)
            let videoArea = scroll.frame.width * scroll.frame.height
            mode.selectedSegment = 1
            mode.sendAction(mode.action, to: mode.target)
            #expect(canvas.superview == nil)
            #expect(scroll.frame.width * scroll.frame.height > videoArea)
            #expect(scroll.documentVisibleRect.minY >= 0)
            #expect(scroll.convert(text.textContainerOrigin, from: text).y < 20)
            #expect(text.selectedRange() == words)
            #expect(owner.resultHighlightedRange == words)
            #expect(player.state != .playing && abs(player.positionMs - 990) < 35)
            mode.selectedSegment = 0
            mode.sendAction(mode.action, to: mode.target)
            #expect(canvas.player === original)
            #expect(player.rate == 1.5 && original.volume == 0.02)
        }
        owner.window.setContentSize(NSSize(width: 640, height: 540))
        owner.updateResponsiveLayout()
        owner.toggleResultTools(nil)
        owner.handleResultManualScroll()
        owner.window.contentView?.layoutSubtreeIfNeeded()
        #expect((owner.resultSeekSlider?.frame.width ?? 0) >= 70)
        owner.toggleSidebar(nil)
        #expect(owner.isResultToolsCollapsed)
        #expect((owner.resultSeekSlider?.frame.width ?? 0) >= 70)
        player.volume = 0
        player.seekAndPlay(ms: 300)
        try await until { player.state == .playing }
        mode.selectedSegment = 1
        mode.sendAction(mode.action, to: mode.target)
        try await until { player.positionMs > 520 }
        #expect(player.state == .playing && player.rate == 1.5)
        player.pause()
        let editor = ResultEditor(owner: owner, result: result, layout: owner.resultDocumentLayout)
        let root = try #require(editor.panel.contentView)
        try await until { self.view("result.video.mode", in: root) != nil }
        let editMode = try #require(view("result.video.mode", in: root) as? PillSelector)
        #expect(editMode.selectedSegment == 1)
        editor.text.insertText("Верно", replacementRange: (editor.text.string as NSString).range(of: "Да"))
        let second = (editor.text.string as NSString).range(of: "да")
        editor.text.setSelectedRange(second)
        editMode.selectedSegment = 0
        editMode.sendAction(editMode.action, to: editMode.target)
        #expect(editor.text.string.contains("Верно, да"))
        #expect(editor.text.selectedRange() == second)
        #expect(editor.selectedTime() == 900..<1300)
        try editor.writeCopy(to: directory.appendingPathComponent("draft.txt"))
        editor.closeEditor()
        let asset = try #require(original.currentItem?.asset)
        let destination = directory.appendingPathComponent("excerpt.mp4")
        #expect(throws: Error.self) { try TranscriptClipExport(asset: asset, source: movie, destination: movie, range: 300..<900) }
        let export = try TranscriptClipExport(asset: asset, source: movie, destination: destination, range: 900..<1300)
        let saved: URL = try await withCheckedThrowingContinuation { continuation in
            export.start { continuation.resume(with: $0) }
        }
        let clip = AVURLAsset(url: saved)
        let duration = try await clip.load(.duration)
        #expect(abs(duration.seconds - 0.4) < 0.05)
        #expect(try await !clip.loadTracks(withMediaType: .video).isEmpty)
        #expect(try await !clip.loadTracks(withMediaType: .audio).isEmpty)
        owner.show(page: .processing)
        #expect(!player.hasVideo && !player.isObserverAttached && canvas.player == nil)
    }
}
