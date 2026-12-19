import AppKit
import Foundation
import GigaAMLiquidCore
import Testing
@testable import GigaAMLiquid

/// NativeTranscriptionJob against the scripted worker. Event lines follow what
/// src.tui_worker really prints (captured from a run on tests/fixtures/liquid_smoke.wav).
@Suite struct TranscriptionJobTests {
    /// An input file with its already "saved" transcript next to it.
    private struct Batch {
        let input: URL
        let transcript: URL

        init(in worker: FakeWorker, name: String = "clip") throws {
            input = worker.directory.appendingPathComponent("\(name).wav")
            transcript = worker.directory.appendingPathComponent("\(name).txt")
            try Data("RIFF".utf8).write(to: input)
            try "Тестовый транскрипт".write(to: transcript, atomically: true, encoding: .utf8)
        }

        var fileStarted: String {
            #"{"type": "file_started", "file": "\#(input.path)", "file_index": 0, "total_files": 1}"#
        }

        func progress(stage: String, stageProgress: String, fileProgress: String) -> String {
            #"{"type": "progress", "file": "\#(input.path)", "file_index": 0, "total_files": 1, "stage": "\#(stage)", "stage_progress": \#(stageProgress), "file_progress": \#(fileProgress), "processed_seconds": null, "total_seconds": null, "message": null}"#
        }

        var fileCompleted: String {
            #"{"type": "file_completed", "file": "\#(input.path)", "file_index": 0, "result": {"success": true, "file_path": "\#(input.path)", "media_duration": 3.9, "diarization": {"requested": false, "applied": false, "backend": "pyannote", "error": null}, "saved_files": ["\#(transcript.path)"], "utterances": [{"transcription": "Тестовый транскрипт", "boundaries": [0.0, 3.7]}]}}"#
        }

        /// `completed` as the worker sends it to a client that negotiated
        /// compact_completed: per-file metadata only.
        var compactCompleted: String {
            #"{"type": "completed", "success": true, "cancelled": false, "results": [{"file_path": "\#(input.path)", "success": true, "error": null, "saved_files": ["\#(transcript.path)"]}], "elapsed_seconds": 13.8}"#
        }

        var startReply: [String] {
            [#"{"type": "started", "files": ["\#(input.path)"], "total_files": 1, "backend": "auto"}"#,
             #"{"type": "log", "message": "Загружаем модель распознавания речи…"}"#,
             fileStarted, fileCompleted, compactCompleted]
        }
    }

    private static let ready = #"{"type": "ready", "protocol_version": 1, "capabilities": ["resolve_inputs", "asr", "llm"]}"#

    private func run(_ worker: FakeWorker, _ batch: Batch) async throws -> EventLog<NativeTranscriptionEvent> {
        let log = EventLog<NativeTranscriptionEvent>()
        let job = NativeTranscriptionJob(files: [batch.input], outputDirectory: nil, settings: NativeTranscriptionSettings(),
                                         runtime: worker.provider) { log.append($0) }
        job.start()
        try await log.wait { event in
            switch event {
            case .completed, .failed: return true
            default: return false
            }
        }
        return log
    }

    private func outcome(_ log: EventLog<NativeTranscriptionEvent>) -> String {
        for event in log.events {
            switch event {
            case .completed(let success, let cancelled): return "completed(success: \(success), cancelled: \(cancelled))"
            case .failed(let message): return "failed: \(message)"
            default: continue
            }
        }
        return "none"
    }

    private func logs(_ log: EventLog<NativeTranscriptionEvent>) -> [String] {
        log.events.compactMap { if case .log(let text) = $0 { return text } else { return nil } }
    }

    @Test func negotiatesCompactCompletionBeforeStarting() async throws {
        let worker = try FakeWorker(replies: [:])
        let batch = try Batch(in: worker)
        try (Self.ready + "\n").write(to: worker.directory.appendingPathComponent("reply-hello.jsonl"), atomically: true, encoding: .utf8)
        try (batch.startReply.joined(separator: "\n") + "\n").write(to: worker.directory.appendingPathComponent("reply-start.jsonl"), atomically: true, encoding: .utf8)
        let log = try await run(worker, batch)
        #expect(outcome(log) == "completed(success: true, cancelled: false)")
        #expect(worker.receivedTypes.prefix(2) == ["hello", "start"])
        let hello = worker.received.first
        #expect(hello?["client"] as? String == "liquid")
        #expect(hello?["features"] as? [String] == ["compact_completed", "timeline_chunks_v1"])
        let start = worker.received.first { $0["type"] as? String == "start" }
        #if arch(x86_64)
        #expect(start?["diarization_backend"] as? String == "onnx")
        #else
        #expect(start?["diarization_backend"] as? String == "pyannote-community")
        #endif
        // file_completed stays full on older workers and deduplicates against completed.
        let fileResults = log.events.compactMap { if case .fileCompleted(let result) = $0 { return result } else { return nil } }
        #expect(fileResults.count == 1)
        let result = fileResults.first
        #expect(result?.transcript == "Тестовый транскрипт")
        #expect(result?.metadataJSON.contains("utterances") == true)
        #expect(result?.error == nil)
    }

    /// A worker older than `hello` answers it with an error; that is not a failed batch.
    @Test func olderWorkerRejectingHelloStillRunsTheBatch() async throws {
        let worker = try FakeWorker(replies: [:])
        let batch = try Batch(in: worker)
        try (#"{"type": "error", "message": "Unknown command: 'hello'"}"# + "\n")
            .write(to: worker.directory.appendingPathComponent("reply-hello.jsonl"), atomically: true, encoding: .utf8)
        try (batch.startReply.joined(separator: "\n") + "\n").write(to: worker.directory.appendingPathComponent("reply-start.jsonl"), atomically: true, encoding: .utf8)
        let log = try await run(worker, batch)
        #expect(outcome(log) == "completed(success: true, cancelled: false)")
    }

    /// The worker names the command an error answers. "Nothing is being processed"
    /// is its reply to `cancel`, not the batch failing: the files still arrive.
    @Test func anErrorForAnotherCommandDoesNotFailTheBatch() async throws {
        let worker = try FakeWorker(replies: [:])
        let batch = try Batch(in: worker)
        try (Self.ready + "\n").write(to: worker.directory.appendingPathComponent("reply-hello.jsonl"), atomically: true, encoding: .utf8)
        let started = #"{"type": "started", "files": ["\#(batch.input.path)"], "total_files": 1, "backend": "auto"}"#
        try ([started, batch.fileStarted].joined(separator: "\n") + "\n")
            .write(to: worker.directory.appendingPathComponent("reply-start.jsonl"), atomically: true, encoding: .utf8)
        let cancelReply = [#"{"type": "error", "message": "Nothing is being processed", "command": "cancel"}"#,
                           batch.fileCompleted, batch.compactCompleted]
        try (cancelReply.joined(separator: "\n") + "\n")
            .write(to: worker.directory.appendingPathComponent("reply-cancel.jsonl"), atomically: true, encoding: .utf8)
        let log = EventLog<NativeTranscriptionEvent>()
        let job = NativeTranscriptionJob(files: [batch.input], outputDirectory: nil, settings: NativeTranscriptionSettings(),
                                         runtime: worker.provider) { log.append($0) }
        job.start()
        try await log.wait { if case .fileStarted = $0 { return true } else { return false } }
        job.cancel()
        try await log.wait { event in
            switch event {
            case .completed, .failed: return true
            default: return false
            }
        }
        #expect(outcome(log) == "completed(success: true, cancelled: false)")
        #expect(logs(log).contains("Nothing is being processed"))
    }

    /// An older worker names no command: an error that is not the reply to
    /// `hello` is still the batch failing.
    @Test func anUnnamedErrorStillFailsTheBatch() async throws {
        let worker = try FakeWorker(replies: [:])
        let batch = try Batch(in: worker)
        try (Self.ready + "\n").write(to: worker.directory.appendingPathComponent("reply-hello.jsonl"), atomically: true, encoding: .utf8)
        try (#"{"type": "error", "message": "No input files supplied"}"# + "\n")
            .write(to: worker.directory.appendingPathComponent("reply-start.jsonl"), atomically: true, encoding: .utf8)
        let log = try await run(worker, batch)
        #expect(outcome(log).hasPrefix("failed: No input files supplied"))
    }

    /// No `ready` at all must neither block the batch nor fail it.
    @Test func missingReadyDoesNotBlock() async throws {
        let worker = try FakeWorker(replies: [:])
        let batch = try Batch(in: worker)
        try (batch.startReply.joined(separator: "\n") + "\n").write(to: worker.directory.appendingPathComponent("reply-start.jsonl"), atomically: true, encoding: .utf8)
        let log = try await run(worker, batch)
        #expect(outcome(log) == "completed(success: true, cancelled: false)")
    }

    /// The worker is shared with the TUI and grows new events; dependencies print
    /// to stdout. Neither may abort a batch whose files are being saved.
    @Test func unknownEventsAndStrayStdoutAreLoggedNotFatal() async throws {
        let worker = try FakeWorker(replies: [:])
        let batch = try Batch(in: worker)
        var reply = batch.startReply
        reply.insert(#"{"type": "inputs_resolved", "request_id": "r1", "files": []}"#, at: 2)
        reply.insert(#"{'loaded': True, 'device': 'mps'}"#, at: 3)
        reply.insert(#"[1, 2, 3]"#, at: 4)
        try (Self.ready + "\n").write(to: worker.directory.appendingPathComponent("reply-hello.jsonl"), atomically: true, encoding: .utf8)
        try (reply.joined(separator: "\n") + "\n").write(to: worker.directory.appendingPathComponent("reply-start.jsonl"), atomically: true, encoding: .utf8)
        let log = try await run(worker, batch)
        #expect(outcome(log) == "completed(success: true, cancelled: false)")
        #expect(logs(log).contains { $0.contains("'loaded': True") })
        #expect(logs(log).contains { $0.contains("inputs_resolved") })
    }

    /// Conversion and diarization report `stage_progress: null` while the file's
    /// own progress is still known; the bar dropped to "—" mid-batch.
    @Test func nullStageProgressKeepsTheFileProgress() async throws {
        let worker = try FakeWorker(replies: [:])
        let batch = try Batch(in: worker)
        var reply = batch.startReply
        reply.insert(batch.progress(stage: "conversion", stageProgress: "0.5", fileProgress: "0.06"), at: 3)
        reply.insert(batch.progress(stage: "diarization", stageProgress: "null", fileProgress: "0.8"), at: 4)
        try (Self.ready + "\n").write(to: worker.directory.appendingPathComponent("reply-hello.jsonl"), atomically: true, encoding: .utf8)
        try (reply.joined(separator: "\n") + "\n").write(to: worker.directory.appendingPathComponent("reply-start.jsonl"), atomically: true, encoding: .utf8)
        let log = try await run(worker, batch)
        let fractions = log.events.compactMap { event -> Double?? in
            if case .progress(let value, let text) = event, text.hasPrefix(StageLabelPrefix.diarization) { return value }
            return nil
        }
        #expect(fractions == [0.8])
    }

    @Test func deduplicatesRepeatedResultInCompletedAndAssemblesChunkedTimeline() async throws {
        let worker = try FakeWorker(replies: [:])
        let batch = try Batch(in: worker)
        let ready = #"{"type": "ready", "protocol_version": 1, "capabilities": ["resolve_inputs", "asr", "llm", "compact_completed", "timeline_chunks_v1"]}"#
        let chunk0 = #"{"type":"timeline_chunk","file_index":0,"seq":0,"segments":[{"id":0,"startMs":300,"endMs":2550,"text":"Да, да, в пять","words":[{"startMs":300,"endMs":510,"fromUtf16":0,"toUtf16":2,"origin":"asr"}]}],"last":false}"#
        let chunk1 = #"{"type":"timeline_chunk","file_index":0,"seq":1,"segments":[{"id":0,"startMs":300,"endMs":2550,"text":"Да, да, в пять","words":[{"startMs":950,"endMs":1150,"fromUtf16":4,"toUtf16":6,"origin":"asr"},{"startMs":2100,"endMs":2220,"fromUtf16":8,"toUtf16":9,"origin":"asr"},{"startMs":2220,"endMs":2550,"fromUtf16":10,"toUtf16":14,"origin":"asr"}]}],"last":true}"#
        let fileCompletedNoUtterances = #"{"type": "file_completed", "file": "\#(batch.input.path)", "file_index": 0, "result": {"success": true, "file_path": "\#(batch.input.path)", "media_duration": 2.55, "utterances_count": 1, "has_word_timestamps": true, "saved_files": ["\#(batch.transcript.path)"]}}"#
        let completedRepeating = #"{"type": "completed", "success": true, "cancelled": false, "results": [{"success": true, "file_path": "\#(batch.input.path)", "saved_files": ["\#(batch.transcript.path)"]}], "elapsed_seconds": 1.2}"#

        try (ready + "\n").write(to: worker.directory.appendingPathComponent("reply-hello.jsonl"), atomically: true, encoding: .utf8)
        let startLines = [
            #"{"type": "started", "files": ["\#(batch.input.path)"], "total_files": 1, "backend": "auto"}"#,
            batch.fileStarted,
            chunk0,
            chunk1,
            fileCompletedNoUtterances,
            completedRepeating
        ]
        try (startLines.joined(separator: "\n") + "\n").write(to: worker.directory.appendingPathComponent("reply-start.jsonl"), atomically: true, encoding: .utf8)

        let log = try await run(worker, batch)
        #expect(outcome(log) == "completed(success: true, cancelled: false)")
        let results = log.events.compactMap { if case .fileCompleted(let item) = $0 { return item } else { return nil } }
        #expect(results.count == 1)
        let timeline = try #require(results.first?.timeline)
        #expect(timeline.hasWordTimestamps)
        #expect(timeline.target(segmentId: 0, wordIndex: 1)?.startMs == 950)
        #expect(timeline.active(positionMs: 950) == PlaybackActive(segmentId: 0, wordIndex: 1))
        #expect(timeline.active(positionMs: 1150) == nil)
        #expect(timeline.active(positionMs: 1800) == nil)
    }

    @Test func legacyWorkerUtterancesFallbackAttachesTimeline() async throws {
        let worker = try FakeWorker(replies: [:])
        let batch = try Batch(in: worker)
        let legacyFileCompleted = #"{"type": "file_completed", "file": "\#(batch.input.path)", "file_index": 0, "result": {"success": true, "file_path": "\#(batch.input.path)", "media_duration": 2.55, "saved_files": ["\#(batch.transcript.path)"], "utterances": [{"transcription": "Да, да, в пять", "boundaries": [0.3, 2.55], "words": [{"text": "Да", "start": 0.3, "end": 0.51}, {"text": "да", "start": 0.95, "end": 1.15}, {"text": "в", "start": 2.1, "end": 2.22}, {"text": "пять", "start": 2.22, "end": 2.55}]}]}}"#
        try (Self.ready + "\n").write(to: worker.directory.appendingPathComponent("reply-hello.jsonl"), atomically: true, encoding: .utf8)
        let lines = [
            #"{"type": "started", "files": ["\#(batch.input.path)"], "total_files": 1, "backend": "auto"}"#,
            batch.fileStarted,
            legacyFileCompleted,
            batch.compactCompleted
        ]
        try (lines.joined(separator: "\n") + "\n").write(to: worker.directory.appendingPathComponent("reply-start.jsonl"), atomically: true, encoding: .utf8)

        let log = try await run(worker, batch)
        #expect(outcome(log) == "completed(success: true, cancelled: false)")
        let results = log.events.compactMap { if case .fileCompleted(let item) = $0 { return item } else { return nil } }
        #expect(results.count == 1)
        let timeline = try #require(results.first?.timeline)
        #expect(timeline.target(segmentId: 0, wordIndex: 1)?.startMs == 950)
    }

    @Test func incompleteTimelineChunksNeverLeakIntoNextFile() async throws {
        let worker = try FakeWorker(replies: [:])
        let first = try Batch(in: worker, name: "one")
        let second = try Batch(in: worker, name: "two")
        try (Self.ready + "\n").write(to: worker.directory.appendingPathComponent("reply-hello.jsonl"), atomically: true, encoding: .utf8)

        let lines = [
            #"{"type": "started", "files": ["\#(first.input.path)", "\#(second.input.path)"], "total_files": 2, "backend": "auto"}"#,
            #"{"type": "file_started", "file": "\#(first.input.path)", "file_index": 0, "total_files": 2}"#,
            // Incomplete sequence for file 0 (last: false, never finished)
            #"{"type":"timeline_chunk","file_index":0,"seq":0,"segments":[{"id":0,"startMs":300,"endMs":2550,"text":"Да, да, в пять","words":[{"startMs":300,"endMs":510,"fromUtf16":0,"toUtf16":2,"origin":"asr"}]}],"last":false}"#,
            #"{"type": "file_completed", "file": "\#(first.input.path)", "file_index": 0, "result": {"success": true, "file_path": "\#(first.input.path)", "saved_files": ["\#(first.transcript.path)"]}}"#,
            #"{"type": "file_started", "file": "\#(second.input.path)", "file_index": 1, "total_files": 2}"#,
            #"{"type":"timeline_chunk","file_index":1,"seq":0,"segments":[{"id":0,"startMs":400,"endMs":2900,"text":"Да, да, в пять","words":[{"startMs":400,"endMs":650,"fromUtf16":0,"toUtf16":2,"origin":"asr"},{"startMs":1420,"endMs":1680,"fromUtf16":4,"toUtf16":6,"origin":"asr"}]}],"last":true}"#,
            #"{"type": "file_completed", "file": "\#(second.input.path)", "file_index": 1, "result": {"success": true, "file_path": "\#(second.input.path)", "saved_files": ["\#(second.transcript.path)"]}}"#,
            #"{"type": "completed", "success": true, "cancelled": false, "results": [{"success": true, "file_path": "\#(first.input.path)", "saved_files": ["\#(first.transcript.path)"]}, {"success": true, "file_path": "\#(second.input.path)", "saved_files": ["\#(second.transcript.path)"]}], "elapsed_seconds": 2.0}"#
        ]
        try (lines.joined(separator: "\n") + "\n").write(to: worker.directory.appendingPathComponent("reply-start.jsonl"), atomically: true, encoding: .utf8)

        let log = EventLog<NativeTranscriptionEvent>()
        let job = NativeTranscriptionJob(files: [first.input, second.input], outputDirectory: nil,
                                         settings: NativeTranscriptionSettings(), runtime: worker.provider) { log.append($0) }
        job.start()
        try await log.wait { event in
            if case .completed = event { return true }
            if case .failed = event { return true }
            return false
        }
        #expect(outcome(log) == "completed(success: true, cancelled: false)")
        let results = log.events.compactMap { if case .fileCompleted(let item) = $0 { return item } else { return nil } }
        #expect(results.count == 2)
        #expect(results[0].timeline == nil)
        #expect(results[1].timeline?.target(segmentId: 0, wordIndex: 1)?.startMs == 1420)
    }

    @Test func playbackAudioPrepJobClaimsPlayableFileBeforeWorkerExits() async throws {
        let worker = try FakeWorker(replies: [:])
        let source = worker.directory.appendingPathComponent("movie.mkv")
        let generatedWav = worker.directory.appendingPathComponent("worker-temp.wav")
        try Data("mkv".utf8).write(to: source)
        try Data("RIFF....WAVE".utf8).write(to: generatedWav)
        let reply = #"{"type":"playback_audio_ready","source_path":"\#(source.path)","playable_path":"\#(generatedWav.path)"}"#
        try (reply + "\n").write(to: worker.directory.appendingPathComponent("reply-prepare_playback_audio.jsonl"), atomically: true, encoding: .utf8)

        let outcomes = EventLog<PlaybackAudioPrepJob.Outcome>()
        let job = PlaybackAudioPrepJob(sourceURL: source, runtime: worker.provider) { outcomes.append($0) }
        job.start()
        let outcome = try await outcomes.wait { _ in true }
        guard case .ready(let ownedURL, let cleanupDir) = outcome else {
            Issue.record("Expected ready playback audio, got \(outcome)"); return
        }
        defer { try? FileManager.default.removeItem(at: cleanupDir) }
        #expect(FileManager.default.isReadableFile(atPath: ownedURL.path))
        #expect(ownedURL.deletingLastPathComponent() == cleanupDir)
        #expect(worker.receivedTypes == ["prepare_playback_audio"])
    }

    @Test func realTranscriptPlayerDetachesObserverCleanly() throws {
        let testFile = URL(fileURLWithPath: #filePath)
        let repoRoot = testFile
            .deletingLastPathComponent()  // GigaAMLiquidTests
            .deletingLastPathComponent()  // Tests
            .deletingLastPathComponent()  // GigaAMLiquid
            .deletingLastPathComponent()  // macos
            .deletingLastPathComponent()  // repo root
        let smokeWav = repoRoot.appendingPathComponent("tests/fixtures/liquid_smoke.wav")
        try #require(FileManager.default.isReadableFile(atPath: smokeWav.path))

        let player = TranscriptPlayer()
        player.load(url: smokeWav, fallbackDurationMs: 3900)
        #expect(player.isObserverAttached)
        #expect(player.sourceURL == smokeWav.standardizedFileURL)
        player.setRate(1.5)
        #expect(player.rate == 1.5)

        player.detach()
        #expect(!player.isObserverAttached)
        #expect(player.state == .idle)
        #expect(player.sourceURL == nil)
    }
}

/// Recording test double for `TranscriptPlaybackControlling`.
final class SpyTranscriptPlayer: TranscriptPlaybackControlling {
    enum Action: Equatable {
        case load(URL)
        case seekAndPlay(Int)
        case seek(Int)
        case togglePlayPause
        case pause
        case stop
        case setRate(Float)
        case detach
    }

    private(set) var actions: [Action] = []
    private(set) var state: TranscriptPlaybackState = .idle
    private(set) var positionMs = 0
    private(set) var durationMs = 0
    private(set) var rate: Float = 1.0
    private(set) var sourceURL: URL?
    private(set) var isObserverAttached = false
    var onStateChange: ((TranscriptPlaybackState) -> Void)?
    var onPositionChange: ((Int, Int) -> Void)?

    func load(url: URL, fallbackDurationMs: Int) {
        sourceURL = url.standardizedFileURL
        durationMs = fallbackDurationMs
        positionMs = 0
        isObserverAttached = true
        state = .paused
        actions.append(.load(url.standardizedFileURL))
        onStateChange?(state)
        onPositionChange?(positionMs, durationMs)
    }

    func seekAndPlay(ms: Int) {
        positionMs = ms
        state = .playing
        actions.append(.seekAndPlay(ms))
        onStateChange?(state)
        onPositionChange?(positionMs, durationMs)
    }

    func seek(ms: Int) {
        positionMs = ms
        actions.append(.seek(ms))
        onPositionChange?(positionMs, durationMs)
    }

    func togglePlayPause() {
        state = (state == .playing) ? .paused : .playing
        actions.append(.togglePlayPause)
        onStateChange?(state)
    }

    func pause() {
        state = .paused
        actions.append(.pause)
        onStateChange?(state)
    }

    func stop() {
        positionMs = 0
        state = .ready
        actions.append(.stop)
        onStateChange?(state)
        onPositionChange?(0, durationMs)
    }

    func setRate(_ newRate: Float) {
        rate = newRate
        actions.append(.setRate(newRate))
    }

    func detach() {
        isObserverAttached = false
        sourceURL = nil
        positionMs = 0
        durationMs = 0
        state = .idle
        actions.append(.detach)
    }

    func simulateTick(ms: Int) {
        positionMs = ms
        onPositionChange?(ms, durationMs)
    }
}

@Suite(.serialized)
struct ResultPlaybackUITests {
    private func makeIsolatedDefaults() -> (UserDefaults, String) {
        let suite = "GigaAMLiquidTests.ResultPlayback.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defaults.removePersistentDomain(forName: suite)
        return (defaults, suite)
    }

    @MainActor
    private func makeController(defaults: UserDefaults, player: SpyTranscriptPlayer) -> AppController {
        _ = NSApplication.shared
        let controller = AppController(defaults: defaults)
        controller.resultPlayer = player
        controller.installMainMenu()
        controller.buildWindow()
        controller.window.setContentSize(NSSize(width: 1280, height: 720))
        controller.window.contentView?.layoutSubtreeIfNeeded()
        return controller
    }

    @MainActor @Test func editPlaybackTracksRepeatedWordsAcrossChangesWithoutMovingCaret() throws {
        let (defaults, suite) = makeIsolatedDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        let controller = makeController(defaults: defaults, player: SpyTranscriptPlayer())
        let player = SpyTranscriptPlayer()
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let file = dir.appendingPathComponent("source.txt")
        let timeline = PlaybackTimeline(segments: [
            PlaybackSegment(id: 1, startMs: 120, endMs: 1300, text: "Да, да", words: [
                PlaybackWord(startMs: 300, endMs: 510, fromUtf16: 0, toUtf16: 2),
                PlaybackWord(startMs: 950, endMs: 1150, fromUtf16: 4, toUtf16: 6)
            ]),
            PlaybackSegment(id: 2, startMs: 1750, endMs: 2500, text: "Потом", words: [])
        ])
        let layout = TranscriptDocumentLayout(timeline: timeline)
        try layout.text.write(to: file, atomically: true, encoding: .utf8)
        let result = NativeTranscriptionResult(inputURL: dir.appendingPathComponent("audio.wav"),
            transcript: layout.text, outputFiles: ["txt": file], error: nil, metadataJSON: "", timeline: timeline)
        let editor = ResultEditor(owner: controller, result: result, layout: layout, player: player)
        let view = editor.text
        view.insertText("𝄞 Верно", replacementRange: NSRange(location: 0, length: 2))
        let second = (view.string as NSString).range(of: "да")
        view.setSelectedRange(second)
        editor.playFromCursor()
        #expect(player.actions.last == .seekAndPlay(950))
        player.simulateTick(ms: 1800)
        editor.togglePause()
        #expect(player.state == .paused)
        #expect(view.selectedRange() == second)
        #expect(view.string == "𝄞 Верно, да\nПотом")
        view.setSelectedRange(NSRange(location: 4, length: 0))
        editor.playFromCursor()
        #expect(player.actions.last == .seekAndPlay(120))
        view.insertText("", replacementRange: NSRange(location: 0, length: second.location))
        view.setSelectedRange(NSRange(location: view.string.utf16.count, length: 0))
        editor.playFromCursor()
        #expect(player.actions.last == .seekAndPlay(1750))
        #expect(throws: Error.self) { try editor.writeCopy(to: file) }
        #expect(try String(contentsOf: file, encoding: .utf8) == layout.text)
        let copy = dir.appendingPathComponent("copy.txt")
        try editor.writeCopy(to: copy)
        #expect(try String(contentsOf: copy, encoding: .utf8) == "да\nПотом")
        editor.closeEditor()
        #expect(player.actions.last == .detach)
    }

    @MainActor @Test func clickToSeekOnReadableTabVsTechnicalTabsAndDetachOnFileSwitch() throws {
        let (defaults, suite) = makeIsolatedDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let dirA = dir.appendingPathComponent("a", isDirectory: true)
        let dirB = dir.appendingPathComponent("b", isDirectory: true)
        try FileManager.default.createDirectory(at: dirA, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: dirB, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let wavA = dirA.appendingPathComponent("meeting.wav")
        let txtA = dirA.appendingPathComponent("meeting.txt")
        let srtA = dirA.appendingPathComponent("meeting.srt")
        let wavB = dirB.appendingPathComponent("meeting.wav")
        let txtB = dirB.appendingPathComponent("meeting.txt")
        try Data("RIFF".utf8).write(to: wavA)
        try Data("RIFF".utf8).write(to: wavB)
        try "🎙 Да, да, в пять".write(to: txtA, atomically: true, encoding: .utf8)
        try "1\n00:00:00,300 --> 00:00:02,550\n🎙 Да, да, в пять\n".write(to: srtA, atomically: true, encoding: .utf8)
        try "Да, да, в пять".write(to: txtB, atomically: true, encoding: .utf8)

        let timelineA = PlaybackTimeline(segments: [
            PlaybackSegment(id: 0, startMs: 300, endMs: 2550, text: "🎙 Да, да, в пять", words: [
                PlaybackWord(startMs: 300, endMs: 510, fromUtf16: 3, toUtf16: 6),
                PlaybackWord(startMs: 950, endMs: 1150, fromUtf16: 7, toUtf16: 10),
                PlaybackWord(startMs: 2100, endMs: 2220, fromUtf16: 11, toUtf16: 12),
                PlaybackWord(startMs: 2220, endMs: 2550, fromUtf16: 13, toUtf16: 17)
            ])
        ])
        let timelineB = PlaybackTimeline(segments: [
            PlaybackSegment(id: 0, startMs: 400, endMs: 2900, text: "Да, да, в пять", words: [
                PlaybackWord(startMs: 400, endMs: 650, fromUtf16: 0, toUtf16: 2),
                PlaybackWord(startMs: 1420, endMs: 1680, fromUtf16: 4, toUtf16: 6)
            ])
        ])
        let segmentOnlyTimeline = PlaybackTimeline(segments: [
            PlaybackSegment(id: 0, startMs: 300, endMs: 2550, text: "Да, да, в пять", words: [])
        ])

        let resultA = NativeTranscriptionResult(
            inputURL: wavA, transcript: "🎙 Да, да, в пять",
            outputFiles: ["txt": txtA, "srt": srtA], error: nil,
            metadataJSON: #"{"file_path":"a/meeting.wav"}"#, timeline: timelineA
        )
        let resultB = NativeTranscriptionResult(
            inputURL: wavB, transcript: "Да, да, в пять",
            outputFiles: ["txt": txtB], error: nil,
            metadataJSON: #"{"file_path":"b/meeting.wav"}"#, timeline: timelineB
        )
        let resultSegOnly = NativeTranscriptionResult(
            inputURL: dir.appendingPathComponent("segonly.wav"), transcript: "Да, да, в пять",
            outputFiles: ["txt": txtB], error: nil,
            metadataJSON: #"{"file_path":"segonly.wav"}"#, timeline: segmentOnlyTimeline
        )

        let spy = SpyTranscriptPlayer()
        let controller = makeController(defaults: defaults, player: spy)
        controller.transcriptionResults = [resultA, resultB, resultSegOnly]
        controller.selectedResultURL = wavA
        controller.show(page: .result)

        // Word-timed file hides «По фрагментам» badge.
        #expect(controller.resultModeBadge?.isHidden == true)

        // Clicking second «да,» after emoji prefix ("🎙 " = 3 UTF-16 units → offset 7) seeks to 950 ms from pause!
        let textView = try #require(controller.resultTranscript as? TranscriptTextView)
        #expect(textView.isPlaybackInteractive)
        let hitA = controller.handleResultTranscriptClick(atUtf16Offset: 7)
        #expect(hitA?.startMs == 950)
        #expect(hitA?.level == .word)
        #expect(spy.actions.last == .seekAndPlay(950))

        // Selection is preserved across in-place temporary highlight updates and cleared in silence.
        let copySelection = NSRange(location: 3, length: 3)
        textView.setSelectedRange(copySelection)
        spy.simulateTick(ms: 950)
        #expect(controller.resultHighlightedRange == NSRange(location: 7, length: 3))
        #expect(textView.selectedRange() == copySelection)
        spy.simulateTick(ms: 1150)  // silence pause
        #expect(controller.resultHighlightedRange == nil)
        spy.simulateTick(ms: 1800)  // silence pause
        #expect(controller.resultHighlightedRange == nil)

        // Manual scroll disables auto-follow and reveals «К воспроизведению».
        #expect(controller.resultAutoFollow)
        #expect(controller.resultFollowButton?.isHidden == true)
        controller.handleResultManualScroll()
        #expect(!controller.resultAutoFollow)
        #expect(controller.resultFollowButton?.isHidden == false)
        controller.returnToResultPlayback(nil)
        #expect(controller.resultAutoFollow)
        #expect(controller.resultFollowButton?.isHidden == true)

        // Switching to SRT and JSON tabs disables click-to-seek and clears highlight.
        spy.simulateTick(ms: 950)
        #expect(controller.resultHighlightedRange != nil)
        let seekCountBeforeTechTabs = spy.actions.filter { if case .seekAndPlay = $0 { return true } else { return false } }.count

        let srtIdx = try #require(controller.resultPages.firstIndex { $0.key == "srt" })
        controller.selectResultPage(at: srtIdx)
        #expect(!textView.isPlaybackInteractive)
        #expect(controller.resultHighlightedRange == nil)
        #expect(controller.handleResultTranscriptClick(atUtf16Offset: 5) == nil)

        let jsonIdx = try #require(controller.resultPages.firstIndex { $0.key == "json" })
        controller.selectResultPage(at: jsonIdx)
        #expect(!textView.isPlaybackInteractive)
        #expect(controller.handleResultTranscriptClick(atUtf16Offset: 5) == nil)

        let seekCountAfterTechTabs = spy.actions.filter { if case .seekAndPlay = $0 { return true } else { return false } }.count
        #expect(seekCountAfterTechTabs == seekCountBeforeTechTabs)

        // Switching back to transcript tab restores click-to-seek.
        let transcriptIdx = try #require(controller.resultPages.firstIndex { $0.key == "transcript" })
        controller.selectResultPage(at: transcriptIdx)
        #expect(textView.isPlaybackInteractive)

        // Switching to file B detaches old player BEFORE loading file B, and resolves second «да» to 1420 ms.
        let actionCountBeforeSwitch = spy.actions.count
        controller.selectedResultURL = wavB
        controller.show(page: .result)
        let switchActions = Array(spy.actions.dropFirst(actionCountBeforeSwitch))
        let firstDetach = try #require(switchActions.firstIndex(of: .detach))
        let loadB = try #require(switchActions.firstIndex(of: .load(wavB.standardizedFileURL)))
        #expect(firstDetach < loadB)

        let hitB = controller.handleResultTranscriptClick(atUtf16Offset: 4)
        #expect(hitB?.startMs == 1420)
        #expect(spy.actions.last == .seekAndPlay(1420))

        // Segment-only result displays «По фрагментам» badge.
        controller.selectedResultURL = resultSegOnly.inputURL
        controller.show(page: .result)
        #expect(controller.resultModeBadge?.isHidden == false)

        // Leaving Result page detaches the player.
        let countBeforeLeave = spy.actions.count
        controller.show(page: .processing)
        #expect(spy.actions.dropFirst(countBeforeLeave).contains(.detach))
        #expect(!spy.isObserverAttached)
    }

    @Test func playbackStringsHaveBilingualTranslations() {
        let pairs: [(String, String)] = [
            ("По фрагментам", "By segments"),
            ("К воспроизведению", "Back to playback"),
            ("Скорость воспроизведения", "Playback speed"),
            ("Позиция воспроизведения", "Playback position"),
            ("Приостановить", "Pause"),
            ("Подготовка аудио…", "Preparing audio…"),
            ("Исходник недоступен", "Source unavailable")
        ]
        for (ru, en) in pairs {
            #expect(L10n.text(ru, english: false) == ru)
            #expect(L10n.text(ru, english: true) == en)
        }
    }
}

/// The Russian stage label the job shows when a progress event has no message.
enum StageLabelPrefix {
    static let diarization = "Диаризация"
}
