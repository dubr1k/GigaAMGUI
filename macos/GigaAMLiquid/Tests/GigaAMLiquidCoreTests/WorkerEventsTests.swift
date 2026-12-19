import Foundation
import Testing
@testable import GigaAMLiquidCore

private func data(_ line: String) -> Data { Data(line.utf8) }

@Suite struct WorkerLineTests {
    @Test func strayStdoutIsTextNotAnError() {
        guard case .text(let repr) = WorkerLine.decode(data("{'loaded': True}")) else { Issue.record("dict repr"); return }
        #expect(repr == "{'loaded': True}")
        guard case .text = WorkerLine.decode(data("[1, 2]")) else { Issue.record("bare JSON value"); return }
        guard case .text = WorkerLine.decode(data(#"{"no_type": 1}"#)) else { Issue.record("object without type"); return }
        #expect(WorkerLine.decode(data("   ")) == nil)
    }

    @Test func strictJSONValues() {
        #expect(WorkerJSON.boolean(NSNumber(value: true)) == true)
        #expect(WorkerJSON.boolean(NSNumber(value: 1)) == nil)
        #expect(WorkerJSON.integer(NSNumber(value: true)) == nil)
        #expect(WorkerJSON.integer(NSNumber(value: 2.5)) == nil)
        #expect(WorkerJSON.integer(NSNumber(value: -1)) == nil)
        #expect(WorkerJSON.integer(NSNumber(value: 3)) == 3)
        #expect(WorkerJSON.number(NSNumber(value: 0.12)) == 0.12)
        #expect(WorkerJSON.number(NSNumber(value: false)) == nil)
    }
}

@Suite struct BatchEventDecoderTests {
    private func event(_ line: String) -> BatchEvent? {
        if case .event(let event) = BatchEventDecoder.decode(data(line)) { return event }
        return nil
    }

    @Test func realBatchRunDecodes() throws {
        guard case .ready(let capabilities) = event(WorkerFixtures.ready) else { Issue.record("ready"); return }
        #expect(capabilities.contains("asr"))
        guard case .started(let total) = event(WorkerFixtures.started) else { Issue.record("started"); return }
        #expect(total == 1)
        guard case .log(let text) = event(WorkerFixtures.log) else { Issue.record("log"); return }
        #expect(text == "Загружаем модель распознавания речи…")
        guard case .fileStarted(0, "/tmp/fixture/clip.wav", 1) = event(WorkerFixtures.fileStarted) else { Issue.record("file_started"); return }
        guard case .progress(0, _, 1, "preparing", nil, 0.0) = event(WorkerFixtures.progressPreparing) else { Issue.record("progress"); return }
        guard case .progress(_, _, _, "transcription", nil, let fraction) = event(WorkerFixtures.progressNullSeconds) else { Issue.record("progress null seconds"); return }
        #expect(fraction == 0.95)
    }

    @Test func fileResultsAreFullAndCompletionMayBeCompact() {
        guard case .fileCompleted(0, _, let result) = event(WorkerFixtures.fileCompleted) else { Issue.record("file_completed"); return }
        #expect(result.success && result.error == nil && result.diarizationError == nil)
        #expect(result.savedFiles == ["/tmp/fixture/clip.txt", "/tmp/fixture/clip.srt"])
        #expect(result.metadataJSON.contains("\"utterances\""))
        for line in [WorkerFixtures.completedFull, WorkerFixtures.completedCompact] {
            guard case .completed(true, false, let results, nil) = event(line) else { Issue.record("completed"); return }
            #expect(results.map(\.filePath) == ["/tmp/fixture/clip.wav"])
            #expect(results.first?.savedFiles.count == 2)
        }
        #expect(WorkerFixtures.completedCompact.utf8.count < WorkerFixtures.completedFull.utf8.count / 5)
    }

    @Test func nullStageProgressKeepsTheFileProgress() {
        let line = #"{"type": "progress", "file": "/a.wav", "file_index": 0, "total_files": 1, "stage": "diarization", "stage_progress": null, "file_progress": 0.8, "message": null}"#
        guard case .progress(_, _, _, "diarization", _, 0.8) = event(line) else { Issue.record("diarization progress"); return }
        let missing = #"{"type": "progress", "file": "/a.wav", "file_index": 0, "stage": "export", "file_progress": null}"#
        guard case .progress(_, _, nil, "export", _, nil) = event(missing) else { Issue.record("null file progress"); return }
    }

    @Test func errorsCarryTheirCommandWhenTheWorkerNamesIt() {
        guard case .error("Nothing is being processed", nil, "cancel") = event(WorkerFixtures.cancelError) else { Issue.record("cancel error"); return }
        guard case .error("boom", nil, nil) = event(#"{"type": "error", "message": "boom"}"#) else { Issue.record("old error"); return }
    }

    @Test func brokenKnownEventsAreInvalidAndNewOnesUnknown() {
        guard case .invalid("progress") = BatchEventDecoder.decode(data(#"{"type": "progress", "file": "/a.wav", "file_index": 0, "stage": "x", "file_progress": "half"}"#)) else { Issue.record("string progress"); return }
        guard case .invalid("file_completed") = BatchEventDecoder.decode(data(#"{"type": "file_completed", "file": "/a.wav", "file_index": 0, "result": {"success": 1}}"#)) else { Issue.record("bad result"); return }
        guard case .invalid("file_started") = BatchEventDecoder.decode(data(#"{"type": "file_started", "file": "/a.wav", "file_index": true}"#)) else { Issue.record("bool index"); return }
        guard case .unknown("inputs_resolved") = BatchEventDecoder.decode(data(#"{"type": "inputs_resolved", "files": []}"#)) else { Issue.record("unknown"); return }
    }
}

@Suite struct LiveEventDecoderTests {
    private func event(_ line: String) -> LiveWorkerEvent? {
        if case .event(let event) = LiveEventDecoder.decode(data(line)) { return event }
        return nil
    }

    @Test func realLiveSessionDecodes() {
        guard case .loading = event(WorkerFixtures.liveLoading) else { Issue.record("loading"); return }
        guard case .status("recording", ["mic"], [], let dir) = event(WorkerFixtures.liveRecording) else { Issue.record("recording"); return }
        #expect(dir == "/tmp/fixture/live/2026-10-03_17-21-49")
        guard case .status("stopped", [], [], _) = event(WorkerFixtures.liveStoppedState) else { Issue.record("stopped state"); return }
        guard case .partial("mic-0", _, "mic", 0, let draft) = event(WorkerFixtures.livePartial) else { Issue.record("partial"); return }
        #expect(draft.hasPrefix("Testing"))
        guard case .final("mic-0", _, "mic", 0, 109_413, _, nil, nil, _) = event(WorkerFixtures.liveFinal) else { Issue.record("final"); return }
        guard case .error("No assistant question is running", nil) = event(WorkerFixtures.liveError) else { Issue.record("error"); return }
        guard case .log(let log) = event(WorkerFixtures.liveLog) else { Issue.record("log"); return }
        #expect(log.hasPrefix("session start"))
        guard case .stopped(_, let saved, let recordings, nil, let playback) = event(WorkerFixtures.liveStopped) else { Issue.record("live_stopped"); return }
        #expect(saved.contains { $0.hasSuffix("transcript.txt") })
        #expect(recordings.count == 1)
        #expect(playback.audioRecorded)
    }

    /// The decoder hands the answer over as sent; redaction is the job's decision.
    @Test func answersArriveVerbatim() {
        guard case .answer("conversation-0", "complete", let text) = event(WorkerFixtures.liveAnswer) else { Issue.record("answer"); return }
        #expect(text.contains("О чём запись?"))
        #expect(text.contains("\n"))
    }

    /// A long session rolls each track over to further FLACs; `recording_files`
    /// lists every segment (the mix too), `recordings` only a source's first file.
    @Test func stopListsEveryRecordingSegment() {
        guard case .stopped(_, let saved, let recordings, let message, let playback) = event(WorkerFixtures.liveStoppedPartial) else { Issue.record("live_stopped"); return }
        #expect(saved.map { ($0 as NSString).lastPathComponent } == ["transcript.txt"])
        #expect(recordings.map { ($0 as NSString).lastPathComponent } == ["mic.flac", "mic-002.flac", "mix.flac", "mix-002.flac", "system.flac"])
        #expect(message == "diarize: RuntimeError: diarization backend unavailable")
        #expect(playback.audioRecorded)
    }

    /// The stop finished and wrote files: a failed stage is a warning, not a failure.
    @Test func stopOutcomeSeparatesPartialSuccessFromFailure() {
        #expect(LiveStopOutcome(message: nil, savedFiles: ["t.txt"], recordings: ["mic.flac"]) == .saved)
        #expect(LiveStopOutcome(message: nil, savedFiles: [], recordings: []) == .saved)
        #expect(LiveStopOutcome(message: "export: OSError", savedFiles: ["t.txt"], recordings: []) == .savedWithWarning("export: OSError"))
        #expect(LiveStopOutcome(message: "export: OSError", savedFiles: [], recordings: ["mic.flac"]) == .savedWithWarning("export: OSError"))
        #expect(LiveStopOutcome(message: "session is not running", savedFiles: [], recordings: []) == .failed("session is not running"))
    }

    /// A current worker names the command an error answers.
    @Test func errorsCarryTheirCommand() {
        guard case .error("Session is already paused", "live_pause") = event(WorkerFixtures.liveErrorWithCommand) else { Issue.record("error with command"); return }
    }

    @Test func unknownLiveEventsAreReported() {
        guard case .unknown("live_level") = LiveEventDecoder.decode(data(#"{"type": "live_level", "rms": 0.1}"#)) else { Issue.record("unknown"); return }
    }
}

@Suite struct LLMDecoderTests {
    @Test func realLLMRequestDecodes() {
        guard case .event(.started("custom", 1, 1)) = LLMEventDecoder.decode(data(WorkerFixtures.llmStarted)) else { Issue.record("started"); return }
        guard case .event(.completed(let results, let saved)) = LLMEventDecoder.decode(data(WorkerFixtures.llmCompleted)) else { Issue.record("completed"); return }
        #expect(results.map(\.mode) == ["custom"])
        #expect(results.first?.text.contains("Привет, мир.") == true)
        #expect(saved.isEmpty)
        guard case .event(.cancelled) = LLMEventDecoder.decode(data(#"{"type": "llm_completed", "success": false, "cancelled": true}"#)) else { Issue.record("cancelled"); return }
        guard case .event(.failed("boom")) = LLMEventDecoder.decode(data(#"{"type": "llm_completed", "success": false, "message": "boom"}"#)) else { Issue.record("failed"); return }
    }

    @Test func realToolRegistryDecodes() {
        guard case .event(.tools(let providers, let tools)) = LLMToolsDecoder.decode(data(WorkerFixtures.llmTools)) else { Issue.record("tools"); return }
        #expect(providers == ["API", "Claude Code", "Codex", "OpenCode", "Pi", "oh-my-pi", "Other"])
        #expect(tools.map(\.provider).contains("Claude Code"))
        guard case .event(.tool(let pi)) = LLMToolsDecoder.decode(data(WorkerFixtures.llmToolCheck)) else { Issue.record("check"); return }
        #expect(pi.status == "missing" && pi.path == nil && pi.installHint.contains("pi-coding-agent"))
        #expect(LLMToolStatus(pi.dictionary) == pi)
        guard case .invalid("llm_tool_check") = LLMToolsDecoder.decode(data(#"{"type": "llm_tool_check", "tool": {}}"#)) else { Issue.record("invalid"); return }
    }
}

@Suite struct PlaybackTimelineAndProtocolTests {
    private static func loadSharedFixture() throws -> [String: Any] {
        let testFile = URL(fileURLWithPath: #filePath)
        let repoRoot = testFile
            .deletingLastPathComponent()  // GigaAMLiquidCoreTests
            .deletingLastPathComponent()  // Tests
            .deletingLastPathComponent()  // GigaAMLiquid
            .deletingLastPathComponent()  // macos
            .deletingLastPathComponent()  // repo root
        let fixtureURL = repoRoot.appendingPathComponent("tests/fixtures/transcript_playback.json")
        let raw = try Data(contentsOf: fixtureURL)
        return try #require(try JSONSerialization.jsonObject(with: raw) as? [String: Any])
    }

    private func verifyCase(_ caseObj: [String: Any]) throws -> PlaybackTimeline {
        let utterances = try #require(caseObj["utterances"] as? [[String: Any]])
        let timeline = PlaybackTimeline.fromUtterances(utterances)

        if let expectedRaw = caseObj["expectedSegments"] as? [[String: Any]] {
            let expected = expectedRaw.compactMap(PlaybackSegment.init)
            #expect(expected.count == expectedRaw.count)
            #expect(timeline.segments == expected)
        }

        if let targetChecks = caseObj["targetChecks"] as? [[String: Any]] {
            for check in targetChecks {
                let segId = try #require(WorkerJSON.integer(check["segmentId"]))
                let wordIdx = WorkerJSON.integer(check["wordIndex"])
                let expectedStart = try #require(WorkerJSON.integer(check["expectedStartMs"]))
                let expectedLevel = try #require((check["expectedLevel"] as? String).flatMap(TargetLevel.init(rawValue:)))
                let resolved = try #require(timeline.target(segmentId: segId, wordIndex: wordIdx))
                #expect(resolved.startMs == expectedStart)
                #expect(resolved.level == expectedLevel)
            }
        }

        if let activeChecks = caseObj["activeChecks"] as? [[String: Any]] {
            for check in activeChecks {
                let posMs = try #require(WorkerJSON.integer(check["positionMs"]))
                let actual = timeline.active(positionMs: posMs)
                if check["expected"] == nil || check["expected"] is NSNull {
                    #expect(actual == nil, "Expected nil active at \(posMs) ms")
                } else if let pair = check["expected"] as? [Any], pair.count == 2,
                          let segId = WorkerJSON.integer(pair[0]) {
                    let wordIdx = WorkerJSON.integer(pair[1])
                    #expect(actual == PlaybackActive(segmentId: segId, wordIndex: wordIdx), "Mismatch at \(posMs) ms")
                } else {
                    Issue.record("Unexpected activeCheck format: \(check)")
                }
            }
        }
        return timeline
    }

    @Test func sharedFixtureMatchesAllCrossClientCases() throws {
        let fixture = try Self.loadSharedFixture()
        let cases = try #require(fixture["cases"] as? [String: [String: Any]])

        // 1. Repeated word & silence pause
        let repeated = try verifyCase(try #require(cases["repeated_word_and_silence"]))
        #expect(repeated.hasWordTimestamps)
        #expect(repeated.target(segmentId: 0, wordIndex: 1)?.startMs == 950)
        #expect(repeated.active(positionMs: 950) == PlaybackActive(segmentId: 0, wordIndex: 1))
        #expect(repeated.active(positionMs: 1150) == nil)
        #expect(repeated.active(positionMs: 1800) == nil)
        #expect(repeated.targetAtUtf16(segmentId: 0, utf16Offset: 0)?.startMs == 300)
        #expect(repeated.targetAtUtf16(segmentId: 0, utf16Offset: 4)?.startMs == 950)
        #expect(repeated.targetAtUtf16(segmentId: 0, utf16Offset: 3)?.level == .segment)

        // 2. Non-BMP emoji prefix ("🎙 ") UTF-16 offset preservation
        let emoji = try verifyCase(try #require(cases["emoji_prefix_non_bmp"]))
        #expect(emoji.segments[0].words[1].fromUtf16 == 7)
        #expect(emoji.segments[0].words[1].toUtf16 == 10)
        #expect(emoji.targetAtUtf16(segmentId: 0, utf16Offset: 7)?.startMs == 950)
        let emojiLayout = TranscriptDocumentLayout(timeline: emoji)
        let activeRange = try #require(emojiLayout.highlightRange(for: PlaybackActive(segmentId: 0, wordIndex: 1)))
        #expect(activeRange == NSRange(location: 7, length: 3))
        #expect((emojiLayout.text as NSString).substring(with: activeRange) == "да,")
        #expect(emojiLayout.target(atDocumentUtf16: 8)?.startMs == 950)

        // 3. Multiple speakers: speaker headers stay outside clickable word spans
        let speakers = try verifyCase(try #require(cases["multiple_speakers"]))
        let speakersLayout = TranscriptDocumentLayout(timeline: speakers)
        #expect(speakersLayout.text.hasPrefix("[Спикер №1]\nДа, да, в пять"))
        #expect(speakersLayout.target(atDocumentUtf16: 2) == nil)
        let secondDaRange = try #require(speakersLayout.highlightRange(for: PlaybackActive(segmentId: 0, wordIndex: 1)))
        #expect((speakersLayout.text as NSString).substring(with: secondDaRange) == "да")
        #expect(speakersLayout.target(atDocumentUtf16: secondDaRange.location)?.startMs == 950)
        let sp2WordRange = try #require(speakersLayout.highlightRange(for: PlaybackActive(segmentId: 1, wordIndex: 1)))
        #expect((speakersLayout.text as NSString).substring(with: sp2WordRange) == "до")
        #expect(speakersLayout.target(atDocumentUtf16: sp2WordRange.location)?.startMs == 3700)

        // 4. Segment-only (no word timestamps)
        let noWords = try verifyCase(try #require(cases["no_words_segment_only"]))
        #expect(!noWords.hasWordTimestamps)

        // 5. Invalid word boundaries degrade only the broken segment
        let invalid = try verifyCase(try #require(cases["invalid_word_boundaries"]))
        #expect(invalid.segments[0].words.isEmpty)
        #expect(invalid.segments[1].words.count == 2)

        // 6. Aligned origin
        let aligned = try verifyCase(try #require(cases["aligned_origin"]))
        #expect(aligned.segments[0].words.allSatisfy { $0.origin == .aligned })

        // 7. Duplicate filenames keep independent timelines
        let dupCase = try #require(cases["duplicate_filenames"])
        let dupFiles = try #require(dupCase["files"] as? [[String: Any]])
        #expect(dupFiles.count == 2)
        let tlA = PlaybackTimeline.fromUtterances(try #require(dupFiles[0]["utterances"] as? [[String: Any]]))
        let tlB = PlaybackTimeline.fromUtterances(try #require(dupFiles[1]["utterances"] as? [[String: Any]]))
        #expect(tlA.target(segmentId: 0, wordIndex: 1)?.startMs == 950)
        #expect(tlB.target(segmentId: 0, wordIndex: 1)?.startMs == 1420)
    }

    @Test func batchFileResultDecodesUtterancesWordsAndDeduplicates() throws {
        guard case .event(.fileCompleted(0, _, let result)) = BatchEventDecoder.decode(data(WorkerFixtures.fileCompleted)) else {
            Issue.record("file_completed"); return
        }
        let utterances = try #require(result.utterances)
        #expect(utterances.count == 1)
        #expect(utterances[0].words.count == 9)
        #expect(utterances[0].words[3].text == "релиз")
        let timeline = try #require(result.timeline)
        #expect(timeline.hasWordTimestamps)
        #expect(timeline.segments.count == 1)
        #expect(timeline.segments[0].words.count == 9)

        guard case .event(.completed(true, false, let completedResults, nil)) = BatchEventDecoder.decode(data(WorkerFixtures.completedCompact)) else {
            Issue.record("completed"); return
        }
        #expect(completedResults.first?.utterances == nil)
        #expect(completedResults.first?.timeline == nil)

        // Deduplicating repeated file_completed + completed keeps exactly one entry (the rich one).
        let merged = BatchFileResult.deduplicated([result] + completedResults)
        #expect(merged.count == 1)
        #expect(merged.first?.timeline != nil)
    }

    @Test func timelineChunkAndPlaybackAudioEventsDecode() throws {
        let chunk0 = #"{"type":"timeline_chunk","file_index":0,"seq":0,"segments":[{"id":0,"startMs":300,"endMs":2550,"text":"Да, да, в пять","words":[{"startMs":300,"endMs":510,"fromUtf16":0,"toUtf16":2,"origin":"asr"}]}],"last":false}"#
        let chunk1 = #"{"type":"timeline_chunk","file_index":0,"seq":1,"segments":[{"id":0,"startMs":300,"endMs":2550,"text":"Да, да, в пять","words":[{"startMs":950,"endMs":1150,"fromUtf16":4,"toUtf16":6,"origin":"asr"}]}],"last":true}"#

        guard case .event(.timelineChunk(let c0)) = BatchEventDecoder.decode(data(chunk0)),
              case .event(.timelineChunk(let c1)) = BatchEventDecoder.decode(data(chunk1)) else {
            Issue.record("timeline_chunk decode failed"); return
        }
        var assembler = TimelineChunkAssembler()
        let accepted0 = assembler.accept(c0)
        let accepted1 = assembler.accept(c1)
        #expect(accepted0)
        #expect(accepted1)
        let taken = assembler.takeTimeline(forFileIndex: 0)
        let timeline = try #require(taken)
        #expect(timeline.segments.count == 1)
        #expect(timeline.segments[0].words.count == 2)
        #expect(timeline.target(segmentId: 0, wordIndex: 1)?.startMs == 950)

        let audioLine = #"{"type":"playback_audio_ready","source_path":"/tmp/a.mkv","playable_path":"/tmp/prepared.wav"}"#
        guard case .event(.playbackAudioReady("/tmp/a.mkv", "/tmp/prepared.wav")) = BatchEventDecoder.decode(data(audioLine)) else {
            Issue.record("playback_audio_ready in BatchEventDecoder"); return
        }
        guard case .event(.ready("/tmp/a.mkv", "/tmp/prepared.wav")) = PlaybackAudioDecoder.decode(data(audioLine)) else {
            Issue.record("playback_audio_ready in PlaybackAudioDecoder"); return
        }
        guard case .invalid("timeline_chunk") = BatchEventDecoder.decode(data(#"{"type":"timeline_chunk","file_index":0,"seq":true,"segments":[],"last":true}"#)) else {
            Issue.record("invalid timeline_chunk"); return
        }
        guard case .invalid("playback_audio_ready") = PlaybackAudioDecoder.decode(data(#"{"type":"playback_audio_ready","source_path":"","playable_path":"/tmp/a.wav"}"#)) else {
            Issue.record("invalid playback_audio_ready"); return
        }
    }

    @Test func timelineChunkAssemblerRejectsIncompleteOutOfOrderAndCancelledSequences() {
        let segA = PlaybackSegment(id: 0, startMs: 300, endMs: 2550, text: "Да, да, в пять",
                                   words: [PlaybackWord(startMs: 300, endMs: 510, fromUtf16: 0, toUtf16: 2)])
        let segB = PlaybackSegment(id: 0, startMs: 400, endMs: 2900, text: "Другой файл",
                                   words: [PlaybackWord(startMs: 400, endMs: 900, fromUtf16: 0, toUtf16: 6)])

        // Incomplete sequence (last: false) must return nil and never leak to file 1.
        var incomplete = TimelineChunkAssembler()
        let inc0 = incomplete.accept(TimelineChunk(fileIndex: 0, seq: 0, segments: [segA], last: false))
        let incTake0 = incomplete.takeTimeline(forFileIndex: 0)
        let inc1 = incomplete.accept(TimelineChunk(fileIndex: 1, seq: 0, segments: [segB], last: true))
        let incTake1 = incomplete.takeTimeline(forFileIndex: 1)
        #expect(inc0)
        #expect(incTake0 == nil)
        #expect(inc1)
        #expect(incTake1?.segments == [segB])

        // Out-of-order (seq 1 before seq 0) is rejected.
        var outOfOrder = TimelineChunkAssembler()
        let ooo1 = outOfOrder.accept(TimelineChunk(fileIndex: 0, seq: 1, segments: [segA], last: true))
        let ooo0 = outOfOrder.accept(TimelineChunk(fileIndex: 0, seq: 0, segments: [segA], last: false))
        let oooTake = outOfOrder.takeTimeline(forFileIndex: 0)
        #expect(!ooo1)
        #expect(!ooo0)
        #expect(oooTake == nil)

        // Gap in seq (0 -> 2) is rejected.
        var gapped = TimelineChunkAssembler()
        let gap0 = gapped.accept(TimelineChunk(fileIndex: 0, seq: 0, segments: [segA], last: false))
        let gap2 = gapped.accept(TimelineChunk(fileIndex: 0, seq: 2, segments: [segA], last: true))
        let gapTake = gapped.takeTimeline(forFileIndex: 0)
        #expect(gap0)
        #expect(!gap2)
        #expect(gapTake == nil)

        // Extra chunk after last: true invalidates the sequence.
        var extra = TimelineChunkAssembler()
        let ex0 = extra.accept(TimelineChunk(fileIndex: 0, seq: 0, segments: [segA], last: true))
        let ex1 = extra.accept(TimelineChunk(fileIndex: 0, seq: 1, segments: [segA], last: true))
        let exTake = extra.takeTimeline(forFileIndex: 0)
        #expect(ex0)
        #expect(!ex1)
        #expect(exTake == nil)

        // Cancelled file discarded before next file starts.
        var cancelled = TimelineChunkAssembler()
        let can0 = cancelled.accept(TimelineChunk(fileIndex: 0, seq: 0, segments: [segA], last: false))
        cancelled.discardIncompleteBefore(fileIndex: 1)
        let canTake = cancelled.takeTimeline(forFileIndex: 0)
        #expect(can0)
        #expect(canTake == nil)
    }
}
