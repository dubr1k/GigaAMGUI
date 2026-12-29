import AppKit
import GigaAMLiquidCore
import Testing
@testable import GigaAMLiquid

@Suite(.serialized) struct PodcastTests {
    private struct Conversation {
        let worker: FakeWorker
        let files: [URL]
        let directory: URL
        let output: URL

        init(besideFirst: Bool = false) throws {
            let worker = try FakeWorker(replies: [
                "hello": [#"{"type":"ready","capabilities":["podcast_v1"]}"#],
                "cancel": [#"{"type":"completed","success":false,"cancelled":true,"results":[]}"#]
            ])
            self.worker = worker
            let tracks = ["a", "b"].map { worker.directory.appendingPathComponent("\($0)/mic.wav") }
            files = tracks
            for track in tracks {
                try FileManager.default.createDirectory(at: track.deletingLastPathComponent(), withIntermediateDirectories: true)
                try Data("RIFF".utf8).write(to: track)
            }
            directory = besideFirst ? tracks[0].deletingLastPathComponent() : worker.directory
            output = directory.appendingPathComponent("podcast_1_diarize.txt")
            try "Спикер №1: Да".write(to: output, atomically: true, encoding: .utf8)
        }

        var start: [String] {
            [#"{"type":"started","total_files":2}"#,
             #"{"type":"file_started","file_index":0,"file":"\#(files[0].path)","total_files":2}"#,
             #"{"type":"file_started","file_index":1,"file":"\#(files[1].path)","total_files":2}"#,
             #"{"type":"progress","file_index":1,"file":"\#(files[1].path)","total_files":2,"stage":"asr","file_progress":0.5}"#]
        }

        func finish(saved: [URL]? = nil, error: Bool = false) throws -> [String] {
            var result: [String: Any] = ["file_path": files[0].path, "success": !error,
                                         "saved_files": (saved ?? [output]).map(\.path)]
            if error { result["error"] = "bad track" }
            let compact = result
            result["tracks"] = files.map(\.path)
            let events: [[String: Any]] = [
                ["type": "file_completed", "file_index": 0, "file": files[0].path, "result": result],
                ["type": "completed", "success": !error, "cancelled": false, "results": [compact]]
            ]
            return try events.map { String(decoding: try JSONSerialization.data(withJSONObject: $0, options: [.withoutEscapingSlashes]), as: UTF8.self) }
        }

        func reply(_ lines: [String]) throws {
            try (lines.joined(separator: "\n") + "\n").write(to: worker.directory.appendingPathComponent("reply-podcast_start.jsonl"),
                                                           atomically: true, encoding: .utf8)
        }

        func run(_ lines: [String], cancel: Bool = false, inputs: [URL]? = nil) async throws -> [NativeTranscriptionEvent] {
            try reply(lines)
            var settings = NativeTranscriptionSettings()
            settings.podcast = true
            settings.diarization = true
            settings.numSpeakers = 4
            let log = EventLog<NativeTranscriptionEvent>()
            let job = NativeTranscriptionJob(files: inputs ?? files, outputDirectory: nil,
                                             settings: settings, runtime: worker.provider) { log.append($0) }
            job.start()
            if cancel {
                try await log.wait { if case .fileStarted(_, 1, _) = $0 { return true }; return false }
                job.cancel()
            }
            try await log.wait {
                switch $0 {
                case .completed, .failed: return true
                default: return false
                }
            }
            return log.events
        }
    }

    @Test func oneResultBesideFirstTrackAndNoSpeakerModel() async throws {
        let batch = try Conversation(besideFirst: true)
        let events = try await batch.run(batch.start + batch.finish())
        #expect(batch.worker.receivedTypes == ["hello", "podcast_start"])
        let command = try #require(batch.worker.received.last)
        #expect(command["files"] as? [String] == batch.files.map(\.path))
        #expect(command["output_dir"] as? String == "")
        #expect(WorkerJSON.boolean(command["diarization"]) == false)
        #expect(command["num_speakers"] == nil)
        #expect(events.contains { if case .progress(let value, _) = $0 { return value == 0.75 }; return false })
        let results = events.compactMap { if case .fileCompleted(let result) = $0 { return result } else { return nil } }
        #expect(results.count == 1)
        let result = try #require(results.first)
        #expect(result.inputURL == batch.files[0])
        #expect(result.podcastTracks == batch.files)
        #expect(result.outputFiles["txt_diarize"] == batch.output)
        #expect(result.transcript == "Спикер №1: Да")
        #expect(!result.audioRecorded)
        #expect(result.timeline == nil)
        guard case .completed(true, false)? = events.last else { Issue.record("Expected one successful podcast"); return }
    }

    @Test func olderWorkerNeverGetsAnOrdinaryBatchInstead() async throws {
        let batch = try Conversation(besideFirst: true)
        try "{\"type\":\"ready\",\"capabilities\":[]}\n".write(
            to: batch.worker.directory.appendingPathComponent("reply-hello.jsonl"), atomically: true, encoding: .utf8)
        let events = try await batch.run(batch.start + batch.finish())
        #expect(!batch.worker.receivedTypes.contains("start"))
        guard case .failed? = events.last else { Issue.record("Expected unsupported worker error"); return }
    }

    @Test func rejectsOneTrackBeforeLaunchingWorker() async throws {
        let batch = try Conversation()
        let events = try await batch.run([], inputs: [batch.files[0]])
        #expect(batch.worker.receivedTypes.isEmpty)
        guard case .failed? = events.last else { Issue.record("Expected minimum track validation"); return }
    }

    @Test func rejectsThirdTrackAliasingFirstBeforeLaunch() async throws {
        let batch = try Conversation()
        let alias = batch.directory.appendingPathComponent("alias.wav")
        try FileManager.default.createSymbolicLink(at: alias, withDestinationURL: batch.files[0])
        let events = try await batch.run(batch.start, inputs: batch.files + [alias])
        #expect(batch.worker.receivedTypes.isEmpty)
        guard case .failed? = events.last else { Issue.record("Expected duplicate track rejection"); return }
    }

    @Test func failedOrCancelledCompletionCannotPublishSuccessfulResult() async throws {
        let batch = try Conversation(besideFirst: true)
        let end = try batch.finish()
        for (success, cancelled) in [(false, false), (false, true), (true, true)] {
            let object = try JSONSerialization.jsonObject(with: Data(end[1].utf8))
            var terminal = try #require(object as? [String: Any])
            terminal["success"] = success
            terminal["cancelled"] = cancelled
            let line = String(decoding: try JSONSerialization.data(withJSONObject: terminal), as: UTF8.self)
            let events = try await batch.run(batch.start + [end[0], line])
            #expect(!events.contains { if case .fileCompleted = $0 { return true }; return false })
            guard case .failed? = events.last else { Issue.record("Accepted inconsistent completion"); continue }
        }
    }

    @Test func interruptedConversationHasNoPartialTranscript() async throws {
        let batch = try Conversation()
        let events = try await batch.run(batch.start, cancel: true)
        #expect(batch.worker.receivedTypes == ["hello", "podcast_start", "cancel"])
        #expect(!events.contains { if case .fileCompleted = $0 { return true }; return false })
        guard case .completed(false, true)? = events.last else { Issue.record("Expected cancellation"); return }
    }

    @Test func errorEvenBeforeLastTrackBelongsToConversation() async throws {
        let batch = try Conversation()
        let events = try await batch.run(Array(batch.start.prefix(2)) + batch.finish(saved: [], error: true))
        #expect(events.contains { if case .fileCompleted(let item) = $0 { return item.error == "bad track" }; return false })
        guard case .completed(false, false)? = events.last else { Issue.record("Expected file error"); return }
    }

    @Test func invalidRepliesCannotBecomeSuccessfulPodcasts() async throws {
        let batch = try Conversation(besideFirst: true)
        let end = try batch.finish()
        let wrongTrack = end[0].replacingOccurrences(of: batch.files[1].path, with: "/other.wav")
        let wrongFinal = end[1].replacingOccurrences(of: batch.files[0].path, with: batch.files[1].path)
        let wrongProgress = batch.start[3].replacingOccurrences(of: batch.files[1].path, with: batch.files[0].path)
        let replies: [[String]] = [
            [#"{"type":"error","command":"podcast_start","message":"not supported"}"#],
            batch.start + [wrongTrack, end[1]], batch.start + [end[0], wrongFinal],
            batch.start + [wrongProgress] + end, batch.start + [end[1]],
            batch.start + [end[0]] + end, Array(batch.start.prefix(2)) + end
        ]
        for reply in replies {
            let events = try await batch.run(reply)
            guard case .failed? = events.last else { Issue.record("Accepted invalid reply: \(reply)"); continue }
        }
    }

    @Test func neverReadsForeignOutputOrWrongStem() async throws {
        let batch = try Conversation(besideFirst: true)
        for url in [batch.files[1].deletingLastPathComponent().appendingPathComponent("podcast_diarize.txt"),
                    batch.directory.appendingPathComponent("mic_diarize.txt"), batch.directory.appendingPathComponent("podcast.txt")] {
            try "other".write(to: url, atomically: true, encoding: .utf8)
            let events = try await batch.run(batch.start + batch.finish(saved: [url]))
            #expect(events.contains { if case .fileCompleted(let result) = $0 {
                return result.transcript.isEmpty && result.outputFiles.isEmpty && result.error != nil
            }; return false })
            guard case .completed(false, false)? = events.last else { Issue.record("Accepted \(url)"); continue }
        }
    }

    @Test func historyRejectsMissingFilesAndReplacementSymlinks() throws {
        let batch = try Conversation()
        let entry = PodcastHistoryEntry(tracks: batch.files, outputs: ["txt_diarize": batch.output])
        try FileManager.default.removeItem(at: batch.output)
        #expect(throws: Error.self) { try entry.load() }
        try FileManager.default.createSymbolicLink(at: batch.output, withDestinationURL: batch.files[0])
        #expect(throws: Error.self) { try entry.load() }
    }

    @MainActor @Test func podcastCannotExportIntoDownloadCache() throws {
        let batch = try Conversation()
        let cache = batch.files[0].deletingLastPathComponent()
        let alias = batch.directory.appendingPathComponent("alias", isDirectory: true)
        try FileManager.default.createSymbolicLink(at: alias, withDestinationURL: cache)
        let suite = "GigaAMLiquidTests.Podcast.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        _ = NSApplication.shared
        let controller = AppController(defaults: defaults)
        controller.buildWindow()
        controller.podcastMode = true
        controller.downloadedMediaRoots = [cache]
        controller.selectedFileURLs = batch.files
        controller.show(page: .processing)
        let warning = "Выберите постоянную папку для подкаста вне кэша загрузок."
        #expect(L10n.text(warning, english: true) == "Choose a permanent folder outside the download cache for this podcast.")
        let media = try MediaDownloadJob.cacheRoot()
        #expect(NativeTranscriptionJob.podcastIssue(files: batch.files, outputDirectory: media) == warning)
        for path in ["", cache.path, alias.appendingPathComponent("new").path] {
            defaults.set(path, forKey: "output.path")
            controller.refreshProcessingControls()
            #expect(controller.startProcessingButton?.isEnabled == false)
            #expect(controller.processingValidationLabel?.stringValue == L10n.text(warning))
        }
        defaults.set(batch.directory.path, forKey: "output.path")
        controller.refreshProcessingControls()
        #expect(controller.startProcessingButton?.isEnabled == true)
        defaults.set("", forKey: "output.path")
        controller.selectedFileURLs.reverse()
        controller.refreshSelectedFiles()
        #expect(controller.startProcessingButton?.isEnabled == true)
        controller.selectedFileURLs.append(batch.files[0])
        controller.refreshSelectedFiles()
        #expect(controller.startProcessingButton?.isEnabled == false)
    }

    @MainActor @Test func processingToHistoryWithSameNamesAndNoPlayback() async throws {
        let batch = try Conversation()
        let timed = batch.directory.appendingPathComponent("podcast_1_diarize_timecodes.txt")
        try "00:00 Спикер №1: Да".write(to: timed, atomically: true, encoding: .utf8)
        try batch.reply(batch.start + batch.finish(saved: [batch.output, timed]))
        let suite = "GigaAMLiquidTests.Podcast.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set(true, forKey: "settings.diarization")
        defaults.set(batch.directory.path, forKey: "output.path")
        _ = NSApplication.shared
        let controller = AppController(defaults: defaults)
        controller.transcriptionRuntime = batch.worker.provider
        let player = SpyTranscriptPlayer()
        controller.resultPlayer = player
        controller.installMainMenu()
        controller.buildWindow()
        controller.selectedFileURLs = [batch.files[0]]
        controller.show(page: .processing)
        func view(_ key: String, _ root: NSView) -> NSView? {
            if root.identifier?.rawValue == key { return root }
            for child in root.subviews { if let match = view(key, child) { return match } }
            return nil
        }
        func button(_ key: String, _ root: NSView) -> NSButton? { view(key, root) as? NSButton }
        let toggle = try #require(button("processing.podcast", controller.pageScroll.documentView!))
        #expect(toggle.state == .off)
        #expect(controller.startProcessingButton?.isEnabled == true)
        toggle.performClick(nil)
        #expect(controller.startProcessingButton?.isEnabled == false)
        #expect(button("settings.diarization", controller.pageScroll.documentView!) == nil)
        controller.selectedFileURLs = batch.files
        controller.refreshSelectedFiles()
        #expect(controller.startProcessingButton?.isEnabled == true)
        controller.startProcessingButton?.performClick(nil)
        #expect(controller.transcriptionJob != nil)
        controller.show(page: .history)
        @MainActor func waitForJob() async throws {
            let deadline = Date().addingTimeInterval(10)
            while controller.transcriptionJob != nil && Date() < deadline {
                try await Task.sleep(nanoseconds: 20_000_000)
            }
            try #require(controller.transcriptionJob == nil)
        }
        try await waitForJob()
        #expect(button("history.podcast.0", controller.pageScroll.documentView!) != nil)
        #expect(controller.fileStates.values.filter { $0 == "Готово" }.count == 2)
        #expect(controller.transcriptionResults.count == 1)
        let recent = try #require(button("history.result", controller.pageScroll.documentView!))
        #expect(recent.isEnabled)
        recent.performClick(nil)
        #expect(controller.resultTranscript?.string == "Спикер №1: Да")
        #expect(controller.resultPages.contains { $0.key == "txt_diarize_timecodes" })
        #expect(controller.resultPlaybackBar == nil)
        #expect(player.sourceURL == nil)
        #expect(!player.actions.contains(.load(batch.files[0])))
        #expect(controller.resultDetailsLines().contains((batch.files[1].path as NSString).abbreviatingWithTildeInPath))
        let item = try #require(controller.transcriptionResults.first)
        let editor = ResultEditor(owner: controller, result: item, layout: nil, player: player)
        #expect(throws: Error.self) { try editor.writeCopy(to: batch.files[1]) }
        #expect(!player.actions.contains(.load(batch.files[0])))
        editor.closeEditor()

        // Same protocol key, different export. Reopening must not replace the new result.
        let next = batch.directory.appendingPathComponent("podcast_2_diarize.txt")
        try "Второй выпуск".write(to: next, atomically: true, encoding: .utf8)
        try batch.reply(batch.start + batch.finish(saved: [next]))
        controller.show(page: .processing)
        controller.startProcessingButton?.performClick(nil)
        try #require(controller.transcriptionJob != nil)
        try await waitForJob()
        try "Исправленный текст".write(to: batch.output, atomically: true, encoding: .utf8)
        controller.show(page: .history)
        let history = try #require(controller.pageScroll.documentView)
        let count = try #require(view("history.podcast.count", history) as? NSTextField)
        #expect(count.stringValue == L10n.format("Готовые подкасты за сеанс: %d", 2))
        #expect(button("history.podcast.1", history) != nil)
        let earlier = try #require(button("history.podcast.0", history))
        earlier.performClick(nil)
        #expect(controller.resultTranscript?.string == "Исправленный текст")
        #expect(controller.resultPages.contains { $0.key == "txt_diarize_timecodes" })
        #expect(controller.resultPlaybackBar == nil)
        #expect(controller.transcriptionResults.count == 1)
        #expect(controller.transcriptionResults.first?.transcript == "Второй выпуск")
        controller.show(page: .history)
        #expect(controller.reopenedPodcast == nil)
        #expect(controller.resultPages.isEmpty)
        let latest = try #require(button("history.podcast.1", controller.pageScroll.documentView!))
        latest.performClick(nil)
        #expect(controller.resultTranscript?.string == "Второй выпуск")
        #expect(!player.actions.contains(.load(batch.files[0])))
        let saved = try PropertyListSerialization.data(fromPropertyList: defaults.persistentDomain(forName: suite) ?? [:],
                                                       format: .xml, options: 0)
        let preferences = String(decoding: saved, as: UTF8.self)
        for value in [batch.files[0].path, batch.output.path, next.path, "Спикер №1: Да", "Второй выпуск"] {
            #expect(!preferences.contains(value))
        }
        controller.show(page: .processing)
        let back = try #require(button("processing.podcast", controller.pageScroll.documentView!))
        back.performClick(nil)
        #expect(button("settings.diarization", controller.pageScroll.documentView!)?.state == .on)
        #expect(L10n.text("Подкаст / интервью", english: true) == "Podcast / interview")
    }
}
