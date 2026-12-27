import Foundation

/// Source of word-level timing marks (mirrors `src/core/playback_timeline.py`).
public enum WordOrigin: String, Equatable, Sendable {
    case asr
    case aligned
}

/// Resolution granularity of a playback jump target.
public enum TargetLevel: String, Equatable, Sendable {
    case word
    case segment
}

/// One word with half-open `[startMs, endMs)` timing and UTF-16 span
/// `[fromUtf16, toUtf16)` relative to its parent segment's `text`.
public struct PlaybackWord: Equatable, Sendable {
    public let startMs: Int
    public let endMs: Int
    public let fromUtf16: Int
    public let toUtf16: Int
    public let origin: WordOrigin

    public var utf16Range: NSRange {
        NSRange(location: fromUtf16, length: max(0, toUtf16 - fromUtf16))
    }

    public init(startMs: Int, endMs: Int, fromUtf16: Int, toUtf16: Int, origin: WordOrigin = .asr) {
        self.startMs = startMs
        self.endMs = endMs
        self.fromUtf16 = fromUtf16
        self.toUtf16 = toUtf16
        self.origin = origin
    }

    public init?(_ raw: [String: Any]) {
        guard let startMs = WorkerJSON.integer(raw["startMs"]),
              let endMs = WorkerJSON.integer(raw["endMs"]),
              let fromUtf16 = WorkerJSON.integer(raw["fromUtf16"]),
              let toUtf16 = WorkerJSON.integer(raw["toUtf16"]),
              endMs > startMs,
              toUtf16 > fromUtf16 else { return nil }
        let origin = (raw["origin"] as? String).flatMap(WordOrigin.init(rawValue:)) ?? .asr
        self.init(startMs: startMs, endMs: endMs, fromUtf16: fromUtf16, toUtf16: toUtf16, origin: origin)
    }
}

/// One transcript segment in milliseconds without altering its recognized text.
public struct PlaybackSegment: Equatable, Sendable {
    public let id: Int
    public let startMs: Int
    public let endMs: Int
    public let text: String
    public let speaker: String?
    public let words: [PlaybackWord]
    public let language: String?

    public var hasWordTimestamps: Bool { !words.isEmpty }

    public init(id: Int, startMs: Int, endMs: Int, text: String,
                speaker: String? = nil, words: [PlaybackWord] = [], language: String? = nil) {
        self.id = id
        self.startMs = startMs
        self.endMs = endMs
        self.text = text
        self.speaker = speaker
        self.words = words
        self.language = language
    }

    public init?(_ raw: [String: Any]) {
        guard let id = WorkerJSON.integer(raw["id"]),
              let startMs = WorkerJSON.integer(raw["startMs"]),
              let endMs = WorkerJSON.integer(raw["endMs"]),
              let text = raw["text"] as? String else { return nil }
        let rawWords = raw["words"] as? [[String: Any]] ?? []
        var parsedWords: [PlaybackWord] = []
        parsedWords.reserveCapacity(rawWords.count)
        for item in rawWords {
            guard let word = PlaybackWord(item) else { return nil }
            parsedWords.append(word)
        }
        let speaker = (raw["speaker"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        let language = (raw["language"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        self.init(id: id, startMs: startMs, endMs: max(startMs, endMs), text: text,
                  speaker: speaker, words: parsedWords, language: language)
    }
}

/// Resolved playback target for a click or cursor offset.
public struct PlaybackTarget: Equatable, Sendable {
    public let startMs: Int
    public let level: TargetLevel
    public let segmentId: Int
    public let wordIndex: Int?

    public init(startMs: Int, level: TargetLevel, segmentId: Int, wordIndex: Int? = nil) {
        self.startMs = startMs
        self.level = level
        self.segmentId = segmentId
        self.wordIndex = wordIndex
    }
}

/// Active highlight position for a playback timestamp (`wordIndex == nil` in segment-only mode).
public struct PlaybackActive: Equatable, Sendable {
    public let segmentId: Int
    public let wordIndex: Int?

    public init(segmentId: Int, wordIndex: Int?) {
        self.segmentId = segmentId
        self.wordIndex = wordIndex
    }
}

/// Indexed transcript timeline with O(log N) binary search for playback position
/// and UTF-16 click resolution (mirrors `src/core/playback_timeline.py`).
public struct PlaybackTimeline: Equatable, Sendable {
    /// Rounding tolerance between word boundaries and parent segment boundaries (ms).
    private static let segmentEnvelopeToleranceMs = 50

    public let segments: [PlaybackSegment]
    private let byId: [Int: PlaybackSegment]
    private let sortedSegments: [PlaybackSegment]
    private let segStarts: [Int]
    private let segMaxEndPrefix: [Int]
    private let wordStartsBySeg: [Int: [Int]]

    public init(segments: [PlaybackSegment]) {
        self.segments = segments
        var map: [Int: PlaybackSegment] = [:]
        map.reserveCapacity(segments.count)
        for segment in segments { map[segment.id] = segment }
        self.byId = map

        let sorted = segments.sorted {
            if $0.startMs != $1.startMs { return $0.startMs < $1.startMs }
            if $0.endMs != $1.endMs { return $0.endMs < $1.endMs }
            return $0.id < $1.id
        }
        self.sortedSegments = sorted
        self.segStarts = sorted.map(\.startMs)

        var maxEnds: [Int] = []
        maxEnds.reserveCapacity(sorted.count)
        var running = -1
        for seg in sorted {
            if seg.endMs > running { running = seg.endMs }
            maxEnds.append(running)
        }
        self.segMaxEndPrefix = maxEnds

        var wordStarts: [Int: [Int]] = [:]
        for seg in segments where !seg.words.isEmpty {
            wordStarts[seg.id] = seg.words.map(\.startMs)
        }
        self.wordStartsBySeg = wordStarts
    }

    public static func == (lhs: PlaybackTimeline, rhs: PlaybackTimeline) -> Bool {
        lhs.segments == rhs.segments
    }

    public var hasWordTimestamps: Bool {
        segments.contains { $0.hasWordTimestamps }
    }

    public var allWordTimestamps: Bool {
        !segments.isEmpty && segments.allSatisfy { $0.hasWordTimestamps }
    }

    public var durationMs: Int {
        segments.map(\.endMs).max() ?? 0
    }

    public func segment(id: Int) -> PlaybackSegment? {
        byId[id]
    }

    /// Resolves `(segmentId, wordIndex?)` into `{startMs, level}`.
    public func target(segmentId: Int, wordIndex: Int? = nil) -> PlaybackTarget? {
        guard let seg = byId[segmentId] else { return nil }
        if let wordIndex, seg.words.indices.contains(wordIndex) {
            return PlaybackTarget(
                startMs: seg.words[wordIndex].startMs,
                level: .word,
                segmentId: seg.id,
                wordIndex: wordIndex
            )
        }
        return PlaybackTarget(
            startMs: seg.startMs,
            level: .segment,
            segmentId: seg.id,
            wordIndex: nil
        )
    }

    /// Finds the word index covering `utf16Offset` inside `segment.text` via binary search.
    public func wordIndexAtUtf16(segmentId: Int, utf16Offset: Int) -> Int? {
        guard let seg = byId[segmentId], !seg.words.isEmpty, utf16Offset >= 0 else { return nil }
        var lo = 0
        var hi = seg.words.count - 1
        while lo <= hi {
            let mid = (lo + hi) / 2
            let word = seg.words[mid]
            if utf16Offset < word.fromUtf16 {
                hi = mid - 1
            } else if utf16Offset >= word.toUtf16 {
                lo = mid + 1
            } else {
                return mid
            }
        }
        return nil
    }

    /// Resolves a UTF-16 offset within `segment.text` to a word or segment target.
    public func targetAtUtf16(segmentId: Int, utf16Offset: Int) -> PlaybackTarget? {
        guard byId[segmentId] != nil else { return nil }
        let wordIndex = wordIndexAtUtf16(segmentId: segmentId, utf16Offset: utf16Offset)
        return target(segmentId: segmentId, wordIndex: wordIndex)
    }

    /// Finds the active `(segmentId, wordIndex?)` at `positionMs` with half-open `[startMs, endMs)`.
    /// Returns `nil` during known silence pauses inside word-timed segments.
    public func active(positionMs: Int) -> PlaybackActive? {
        guard !sortedSegments.isEmpty, positionMs >= 0 else { return nil }
        var idx = Self.upperBound(segStarts, value: positionMs) - 1
        if idx < 0 { return nil }

        var candidateSegmentOnly: PlaybackSegment?
        while idx >= 0 && segMaxEndPrefix[idx] > positionMs {
            let seg = sortedSegments[idx]
            if seg.startMs <= positionMs && positionMs < seg.endMs {
                if !seg.words.isEmpty, let starts = wordStartsBySeg[seg.id] {
                    let wordIdx = Self.upperBound(starts, value: positionMs) - 1
                    if wordIdx >= 0 {
                        let word = seg.words[wordIdx]
                        if word.startMs <= positionMs && positionMs < word.endMs {
                            return PlaybackActive(segmentId: seg.id, wordIndex: wordIdx)
                        }
                    }
                    // Known silence inside a word-timed segment: do not carry highlight across pause.
                } else if candidateSegmentOnly == nil {
                    candidateSegmentOnly = seg
                }
            }
            idx -= 1
        }
        if let candidateSegmentOnly {
            return PlaybackActive(segmentId: candidateSegmentOnly.id, wordIndex: nil)
        }
        return nil
    }

    /// Builds a timeline from worker `utterances` dicts (in seconds, immutable).
    public static func fromUtterances(_ utterances: [[String: Any]], defaultOrigin: WordOrigin = .asr) -> PlaybackTimeline {
        var segments: [PlaybackSegment] = []
        segments.reserveCapacity(utterances.count)

        for (idx, utt) in utterances.enumerated() {
            let text = (utt["transcription"] as? String) ?? (utt["text"] as? String) ?? ""
            let startMs: Int
            let endMs: Int
            if let boundaries = utt["boundaries"] as? [Any], boundaries.count >= 2 {
                let s = secToMs(boundaries[0]) ?? 0
                let e = secToMs(boundaries[1]) ?? s
                startMs = s
                endMs = max(s, e)
            } else {
                let s = secToMs(utt["start"]) ?? 0
                let e = secToMs(utt["end"]) ?? s
                startMs = s
                endMs = max(s, e)
            }

            let speaker = (utt["speaker"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            let language = (utt["language"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            let words = buildSegmentWords(
                text: text,
                rawWords: utt["words"],
                segStartMs: startMs,
                segEndMs: endMs,
                defaultOrigin: defaultOrigin
            )
            segments.append(
                PlaybackSegment(
                    id: idx,
                    startMs: startMs,
                    endMs: endMs,
                    text: text,
                    speaker: speaker,
                    words: words,
                    language: language
                )
            )
        }
        return PlaybackTimeline(segments: segments)
    }

    /// Reassembles a timeline from streamed `timeline_chunk` segments, merging
    /// large segments split across multiple chunks under the same `id`.
    public static func fromChunkedSegments(_ items: [PlaybackSegment]) -> PlaybackTimeline {
        var order: [Int] = []
        var grouped: [Int: (base: PlaybackSegment, words: [PlaybackWord])] = [:]
        for item in items {
            if var existing = grouped[item.id] {
                existing.words.append(contentsOf: item.words)
                grouped[item.id] = existing
            } else {
                order.append(item.id)
                grouped[item.id] = (base: item, words: item.words)
            }
        }
        let merged = order.compactMap { segId -> PlaybackSegment? in
            guard let entry = grouped[segId] else { return nil }
            let base = entry.base
            return PlaybackSegment(
                id: base.id,
                startMs: base.startMs,
                endMs: base.endMs,
                text: base.text,
                speaker: base.speaker,
                words: entry.words,
                language: base.language
            )
        }
        return PlaybackTimeline(segments: merged)
    }

    // MARK: - Private helpers

    private static func upperBound(_ array: [Int], value: Int) -> Int {
        var lo = 0
        var hi = array.count
        while lo < hi {
            let mid = (lo + hi) / 2
            if array[mid] <= value {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        return lo
    }

    private static func secToMs(_ value: Any?) -> Int? {
        guard let seconds = WorkerJSON.number(value), seconds >= 0 else { return nil }
        return Int((seconds * 1000.0).rounded(.toNearestOrEven))
    }

    private static func isEdgePunct(_ scalar: UnicodeScalar) -> Bool {
        if scalar.properties.isWhitespace { return true }
        switch scalar.properties.generalCategory {
        case .connectorPunctuation, .dashPunctuation, .openPunctuation, .closePunctuation,
             .initialPunctuation, .finalPunctuation, .otherPunctuation,
             .mathSymbol, .currencySymbol, .modifierSymbol, .otherSymbol:
            return true
        default:
            return false
        }
    }

    private static func stripEdgePunct(_ token: String) -> String {
        let scalars = Array(token.unicodeScalars)
        var start = 0
        var end = scalars.count
        while start < end && isEdgePunct(scalars[start]) { start += 1 }
        while end > start && isEdgePunct(scalars[end - 1]) { end -= 1 }
        return String(String.UnicodeScalarView(scalars[start..<end]))
    }

    private static func findWordSpan(in nsText: NSString, needle: String, cursorUtf16: Int) -> NSRange? {
        guard !needle.isEmpty, cursorUtf16 <= nsText.length else { return nil }
        let searchRange = NSRange(location: cursorUtf16, length: nsText.length - cursorUtf16)

        // 1. Exact occurrence from cursor.
        let exact = nsText.range(of: needle, options: [.literal], range: searchRange)
        if exact.location != NSNotFound && exact.length > 0 { return exact }

        // 2. Case-insensitive occurrence from cursor.
        let folded = nsText.range(of: needle, options: [.caseInsensitive, .literal], range: searchRange)
        if folded.location != NSNotFound && folded.length > 0 { return folded }

        // 3. Word core stripped of leading/trailing punctuation.
        let core = stripEdgePunct(needle)
        guard !core.isEmpty else { return nil }
        let coreMatch = nsText.range(of: core, options: [.caseInsensitive, .literal], range: searchRange)
        if coreMatch.location != NSNotFound && coreMatch.length > 0 { return coreMatch }

        return nil
    }

    private static func buildSegmentWords(
        text: String,
        rawWords: Any?,
        segStartMs: Int,
        segEndMs: Int,
        defaultOrigin: WordOrigin
    ) -> [PlaybackWord] {
        guard let list = rawWords as? [[String: Any]], !list.isEmpty else { return [] }
        let nsText = text as NSString
        var words: [PlaybackWord] = []
        words.reserveCapacity(list.count)
        var prevEndMs = -1
        var cursorUtf16 = 0

        for item in list {
            guard let rawText = item["text"] as? String else { return [] }
            let wordText = rawText.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !wordText.isEmpty else { return [] }

            guard let startMs = secToMs(item["start"]),
                  let endMs = secToMs(item["end"]),
                  endMs > startMs,
                  startMs >= prevEndMs,
                  startMs >= segStartMs - segmentEnvelopeToleranceMs else { return [] }
            if segEndMs > segStartMs && endMs > segEndMs + segmentEnvelopeToleranceMs {
                return []
            }

            guard let span = findWordSpan(in: nsText, needle: wordText, cursorUtf16: cursorUtf16) else {
                return []
            }
            let fromUtf16 = span.location
            let toUtf16 = span.location + span.length
            guard toUtf16 > fromUtf16 else { return [] }

            let origin = (item["origin"] as? String).flatMap(WordOrigin.init(rawValue:)) ?? defaultOrigin
            words.append(
                PlaybackWord(
                    startMs: startMs,
                    endMs: endMs,
                    fromUtf16: fromUtf16,
                    toUtf16: toUtf16,
                    origin: origin
                )
            )
            prevEndMs = endMs
            cursorUtf16 = toUtf16
        }
        return words
    }
}

// MARK: - Streaming timeline_chunk protocol assembly

/// One `timeline_chunk` protocol event.
public struct TimelineChunk: Equatable, Sendable {
    public let fileIndex: Int
    public let seq: Int
    public let segments: [PlaybackSegment]
    public let last: Bool

    public init(fileIndex: Int, seq: Int, segments: [PlaybackSegment], last: Bool) {
        self.fileIndex = fileIndex
        self.seq = seq
        self.segments = segments
        self.last = last
    }
}

/// Strictly validates and reassembles `timeline_chunk` sequences per `fileIndex`.
/// Incomplete, out-of-order, duplicate, or cancelled sequences are rejected and
/// can never leak across files.
public struct TimelineChunkAssembler: Sendable {
    private struct SequenceState: Sendable {
        var nextSeq = 0
        var segments: [PlaybackSegment] = []
        var complete = false
        var invalidated = false
    }

    private var states: [Int: SequenceState] = [:]

    public init() {}

    /// Accepts one chunk. Returns `false` and invalidates that file's sequence if
    /// chunks arrive out of order, repeat, or continue after `last == true`.
    @discardableResult
    public mutating func accept(_ chunk: TimelineChunk) -> Bool {
        var state = states[chunk.fileIndex] ?? SequenceState()
        guard !state.invalidated, !state.complete, chunk.seq == state.nextSeq else {
            state.invalidated = true
            state.segments.removeAll()
            states[chunk.fileIndex] = state
            return false
        }
        state.segments.append(contentsOf: chunk.segments)
        state.nextSeq += 1
        if chunk.last { state.complete = true }
        states[chunk.fileIndex] = state
        return true
    }

    /// Consumes and returns the assembled timeline for `fileIndex` only when a
    /// complete, valid sequence (`seq 0...N`, ending with `last == true`) arrived.
    public mutating func takeTimeline(forFileIndex fileIndex: Int) -> PlaybackTimeline? {
        guard let state = states.removeValue(forKey: fileIndex),
              state.complete, !state.invalidated else { return nil }
        return PlaybackTimeline.fromChunkedSegments(state.segments)
    }

    /// Discards any buffered chunks for `fileIndex` (e.g. on file start or cancel).
    public mutating func discard(fileIndex: Int) {
        states.removeValue(forKey: fileIndex)
    }

    /// Discards any incomplete sequences from earlier file indices when a new file begins.
    public mutating func discardIncompleteBefore(fileIndex: Int) {
        for (key, state) in states where key < fileIndex && !state.complete {
            states.removeValue(forKey: key)
        }
    }

    /// Discards all buffered chunks across all files.
    public mutating func reset() {
        states.removeAll()
    }
}

// MARK: - Readable transcript UTF-16 layout binding

/// Maps a `PlaybackSegment` to its exact UTF-16 `NSRange` inside the rendered transcript text.
public struct TranscriptDocumentSpan: Equatable, Sendable {
    public let segmentId: Int
    public let textRange: NSRange

    public init(segmentId: Int, textRange: NSRange) {
        self.segmentId = segmentId
        self.textRange = textRange
    }
}

/// Renders a readable transcript string from a `PlaybackTimeline` without altering
/// segment text and records exact UTF-16 `NSRange`s for every segment and word.
/// Speaker headers live outside segment spans so clicking a speaker label never
/// maps to a word inside the utterance.
public struct TranscriptDocumentLayout: Equatable, Sendable {
    public let timeline: PlaybackTimeline
    public let text: String
    public let spans: [TranscriptDocumentSpan]
    private let spanBySegmentId: [Int: TranscriptDocumentSpan]

    public init(timeline: PlaybackTimeline) {
        self.timeline = timeline
        let buffer = NSMutableString()
        var builtSpans: [TranscriptDocumentSpan] = []
        builtSpans.reserveCapacity(timeline.segments.count)
        var byId: [Int: TranscriptDocumentSpan] = [:]
        byId.reserveCapacity(timeline.segments.count)

        var previousSpeaker: String?
        var hasContent = false

        for segment in timeline.segments {
            guard !segment.text.isEmpty else { continue }
            let speaker = segment.speaker
            let speakerChanged = speaker != nil && speaker != previousSpeaker

            if hasContent {
                buffer.append(speakerChanged ? "\n\n" : "\n")
            }
            if let speaker, speakerChanged {
                buffer.append("[\(speaker)]\n")
                previousSpeaker = speaker
            }

            let startUtf16 = buffer.length
            buffer.append(segment.text)
            let lengthUtf16 = buffer.length - startUtf16
            let span = TranscriptDocumentSpan(
                segmentId: segment.id,
                textRange: NSRange(location: startUtf16, length: lengthUtf16)
            )
            builtSpans.append(span)
            byId[segment.id] = span
            hasContent = true
        }

        self.text = buffer as String
        self.spans = builtSpans
        self.spanBySegmentId = byId
    }

    public static func == (lhs: TranscriptDocumentLayout, rhs: TranscriptDocumentLayout) -> Bool {
        lhs.timeline == rhs.timeline && lhs.text == rhs.text && lhs.spans == rhs.spans
    }

    /// Resolves a UTF-16 character offset in `text` to a playback target.
    /// Returns `nil` for speaker headings and blank separator lines.
    public func target(atDocumentUtf16 offset: Int) -> PlaybackTarget? {
        guard offset >= 0, !spans.isEmpty else { return nil }
        var lo = 0
        var hi = spans.count - 1
        while lo <= hi {
            let mid = (lo + hi) / 2
            let span = spans[mid]
            if offset < span.textRange.location {
                hi = mid - 1
            } else if offset >= NSMaxRange(span.textRange) {
                lo = mid + 1
            } else {
                let localOffset = offset - span.textRange.location
                return timeline.targetAtUtf16(segmentId: span.segmentId, utf16Offset: localOffset)
            }
        }
        return nil
    }

    /// Select whole intersecting words, or whole utterances without word marks.
    /// The rendered header and separators have no time of their own.
    public func playbackRange(for selection: NSRange) -> Range<Int>? {
        guard selection.location != NSNotFound, selection.location >= 0,
              selection.length > 0, selection.length <= Int.max - selection.location else { return nil }
        var lo = 0
        var hi = spans.count
        while lo < hi {
            let mid = (lo + hi) / 2
            if NSMaxRange(spans[mid].textRange) <= selection.location { lo = mid + 1 }
            else { hi = mid }
        }
        var start = Int.max
        var end = 0
        for span in spans.dropFirst(lo) {
            if span.textRange.location >= NSMaxRange(selection) { break }
            guard let segment = timeline.segment(id: span.segmentId) else { continue }
            let overlap = NSIntersectionRange(selection, span.textRange)
            let from = overlap.location - span.textRange.location
            let to = from + overlap.length
            let body = segment.text as NSString
            func hasSpeech(_ a: Int, _ b: Int) -> Bool {
                a < b && body.rangeOfCharacter(from: .alphanumerics, options: [],
                                               range: NSRange(location: a, length: b - a)).location != NSNotFound
            }
            guard hasSpeech(from, to) else { continue }
            // Word alignment may skip an unrecognised word in the middle.
            // Expand to the utterance only if the selection includes that gap.
            var covered = from
            for word in segment.words {
                if word.fromUtf16 >= to { break }
                if word.toUtf16 <= from { continue }
                if hasSpeech(covered, word.fromUtf16) { break }
                covered = word.toUtf16
                start = min(start, word.startMs)
                end = max(end, word.endMs)
            }
            if hasSpeech(covered, to), segment.endMs > segment.startMs {
                start = min(start, segment.startMs)
                end = max(end, segment.endMs)
            }
        }
        return start < end ? start..<end : nil
    }

    /// Returns the UTF-16 range to highlight in `NSTextView` for an active playback position.
    public func highlightRange(for active: PlaybackActive) -> NSRange? {
        guard let span = spanBySegmentId[active.segmentId],
              let segment = timeline.segment(id: active.segmentId) else { return nil }
        if let wordIndex = active.wordIndex, segment.words.indices.contains(wordIndex) {
            let word = segment.words[wordIndex]
            let loc = span.textRange.location + word.fromUtf16
            let len = max(0, word.toUtf16 - word.fromUtf16)
            let docEnd = NSMaxRange(span.textRange)
            guard loc >= span.textRange.location, loc + len <= docEnd, len > 0 else {
                return span.textRange
            }
            return NSRange(location: loc, length: len)
        }
        return span.textRange
    }

    /// Returns the UTF-16 range of the segment active at or nearest to `positionMs`
    /// (used by «К воспроизведению» when paused during silence between utterances).
    public func nearestRange(forPositionMs positionMs: Int) -> NSRange? {
        if let active = timeline.active(positionMs: positionMs),
           let range = highlightRange(for: active) {
            return range
        }
        var best: PlaybackSegment?
        for seg in timeline.segments where spanBySegmentId[seg.id] != nil {
            if seg.startMs <= positionMs {
                best = seg
            } else {
                if best == nil { best = seg }
                break
            }
        }
        return best.flatMap { spanBySegmentId[$0.id]?.textRange }
    }
}
