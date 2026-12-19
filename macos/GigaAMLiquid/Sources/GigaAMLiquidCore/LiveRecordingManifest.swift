import Foundation

/// Contiguous sample span inside one recorded Live FLAC segment, mapping
/// session-timeline samples (at the track's native sample rate) to frames
/// written inside the segment file.
public struct LiveRecordingSpan: Equatable, Sendable {
    public let sessionStartSample: Int
    public let sessionEndSample: Int
    public let fileStartFrame: Int
    public let frames: Int

    public init(sessionStartSample: Int, sessionEndSample: Int, fileStartFrame: Int, frames: Int) {
        self.sessionStartSample = sessionStartSample
        self.sessionEndSample = sessionEndSample
        self.fileStartFrame = fileStartFrame
        self.frames = frames
    }

    public init?(_ raw: [String: Any]) {
        guard let sessionStartSample = WorkerJSON.integer(raw["session_start_sample"]),
              let sessionEndSample = WorkerJSON.integer(raw["session_end_sample"]),
              let fileStartFrame = WorkerJSON.integer(raw["file_start_frame"]),
              let frames = WorkerJSON.integer(raw["frames"]),
              sessionEndSample > sessionStartSample,
              frames > 0 else { return nil }
        self.init(
            sessionStartSample: sessionStartSample,
            sessionEndSample: sessionEndSample,
            fileStartFrame: fileStartFrame,
            frames: frames
        )
    }
}

/// One rolled-over FLAC part file of a recorded Live audio track.
public struct LiveRecordingSegment: Equatable, Sendable {
    public let path: String
    public let frames: Int
    public let bytes: Int
    public let startMs: Int
    public let endMs: Int
    public let spans: [LiveRecordingSpan]

    public init(path: String, frames: Int, bytes: Int = 0, startMs: Int = 0, endMs: Int = 0,
                spans: [LiveRecordingSpan] = []) {
        self.path = path
        self.frames = frames
        self.bytes = bytes
        self.startMs = startMs
        self.endMs = endMs
        self.spans = spans
    }

    public init?(_ raw: [String: Any]) {
        guard let path = raw["path"] as? String, !path.isEmpty else { return nil }
        let frames = WorkerJSON.integer(raw["frames"]) ?? 0
        let bytes = WorkerJSON.integer(raw["bytes"]) ?? 0
        let startMs = WorkerJSON.integer(raw["start_ms"]) ?? 0
        let endMs = WorkerJSON.integer(raw["end_ms"]) ?? startMs
        let rawSpans = raw["spans"] as? [[String: Any]] ?? []
        let spans = rawSpans.compactMap(LiveRecordingSpan.init)
        self.init(path: path, frames: frames, bytes: bytes, startMs: startMs, endMs: endMs, spans: spans)
    }
}

/// One recorded Live audio track (`mic`, `system`, or `mix`) with its native
/// sample rate and ordered part files.
public struct LiveRecordingTrack: Equatable, Sendable {
    public let rate: Int
    public let channels: Int
    public let frames: Int
    public let segments: [LiveRecordingSegment]

    public init(rate: Int, channels: Int = 1, frames: Int = 0, segments: [LiveRecordingSegment]) {
        self.rate = rate
        self.channels = channels
        self.frames = frames
        self.segments = segments
    }

    public init?(_ raw: [String: Any]) {
        guard let rate = WorkerJSON.integer(raw["rate"]), rate > 0 else { return nil }
        let channels = WorkerJSON.integer(raw["channels"]) ?? 1
        let frames = WorkerJSON.integer(raw["frames"]) ?? 0
        let rawSegments = raw["segments"] as? [[String: Any]] ?? []
        let segments = rawSegments.compactMap(LiveRecordingSegment.init)
        guard !segments.isEmpty else { return nil }
        self.init(rate: rate, channels: channels, frames: frames, segments: segments)
    }

    /// Resolves a session-timeline position (ms) into `(path, localOffsetMs, partIndex)`.
    /// Returns `nil` for unrecorded capture gaps or out-of-range positions.
    public func resolve(positionMs: Int) -> (path: String, offsetMs: Int, partIndex: Int)? {
        guard rate > 0, positionMs >= 0, !segments.isEmpty else { return nil }
        let targetSample = Int((Double(positionMs) * Double(rate) / 1000.0).rounded())
        for (partIndex, segment) in segments.enumerated() {
            if !segment.spans.isEmpty {
                for span in segment.spans {
                    if span.sessionStartSample <= targetSample && targetSample < span.sessionEndSample {
                        let fileFrame = span.fileStartFrame + (targetSample - span.sessionStartSample)
                        let offsetMs = Int((Double(fileFrame) * 1000.0 / Double(rate)).rounded())
                        return (segment.path, offsetMs, partIndex)
                    }
                }
            } else if segment.startMs <= positionMs && positionMs < segment.endMs {
                return (segment.path, positionMs - segment.startMs, partIndex)
            }
        }
        return nil
    }

    /// Reverse maps a local offset inside one part file back to session-timeline ms.
    public func sessionPositionMs(partPath: String, localOffsetMs: Int) -> Int {
        guard rate > 0, localOffsetMs >= 0 else { return max(0, localOffsetMs) }
        guard let segment = segments.first(where: { $0.path == partPath }) else {
            return max(0, localOffsetMs)
        }
        if !segment.spans.isEmpty {
            let targetFrame = Int((Double(localOffsetMs) * Double(rate) / 1000.0).rounded())
            for span in segment.spans {
                let spanEndFrame = span.fileStartFrame + span.frames
                if span.fileStartFrame <= targetFrame && targetFrame <= spanEndFrame {
                    let sessionSample = span.sessionStartSample + (targetFrame - span.fileStartFrame)
                    return Int((Double(sessionSample) * 1000.0 / Double(rate)).rounded())
                }
            }
            if let lastSpan = segment.spans.last {
                return Int((Double(lastSpan.sessionEndSample) * 1000.0 / Double(rate)).rounded())
            }
        }
        return segment.startMs + localOffsetMs
    }

    /// Total session duration covered by this track (ms).
    public var totalSessionDurationMs: Int {
        guard rate > 0 else { return 0 }
        var maxMs = 0
        for segment in segments {
            if let lastSpan = segment.spans.last {
                let ms = Int((Double(lastSpan.sessionEndSample) * 1000.0 / Double(rate)).rounded())
                if ms > maxMs { maxMs = ms }
            } else if segment.endMs > maxMs {
                maxMs = segment.endMs
            }
        }
        if maxMs == 0 && frames > 0 {
            maxMs = Int((Double(frames) * 1000.0 / Double(rate)).rounded())
        }
        return maxMs
    }
}

/// Resolved playback target inside a multi-part Live recording.
public struct LiveResolvedPosition: Equatable, Sendable {
    public let track: String
    public let path: String
    public let offsetMs: Int
    public let partIndex: Int

    public init(track: String, path: String, offsetMs: Int, partIndex: Int) {
        self.track = track
        self.path = path
        self.offsetMs = offsetMs
        self.partIndex = partIndex
    }
}

/// Complete recording manifest for a finished Live session (all recorded tracks).
public struct LiveRecordingManifest: Equatable, Sendable {
    public let tracks: [String: LiveRecordingTrack]

    public var isEmpty: Bool { tracks.isEmpty }

    public init(tracks: [String: LiveRecordingTrack] = [:]) {
        self.tracks = tracks
    }

    public init(raw: [String: Any]) {
        var parsed: [String: LiveRecordingTrack] = [:]
        for (name, value) in raw {
            if let obj = value as? [String: Any], let track = LiveRecordingTrack(obj) {
                parsed[name] = track
            }
        }
        self.tracks = parsed
    }

    /// Picks the preferred track name for an optional event source (`mic` / `system`),
    /// falling back to `mix`, then `mic`, then `system`, then any available track.
    public func preferredTrackName(forSource source: String? = nil) -> String? {
        if let source, tracks[source] != nil { return source }
        if tracks["mix"] != nil { return "mix" }
        if tracks["mic"] != nil { return "mic" }
        if tracks["system"] != nil { return "system" }
        return tracks.keys.sorted().first
    }

    /// Resolves a session-timeline position (ms) into the exact part file and local
    /// offset (ms). Only a mix can substitute for an event's missing source.
    public func resolve(positionMs: Int, preferredSource: String? = nil) -> LiveResolvedPosition? {
        guard !tracks.isEmpty, positionMs >= 0 else { return nil }
        let candidates: [String]
        if let preferredSource {
            candidates = preferredSource == "mix" ? ["mix"] : [preferredSource, "mix"]
        } else {
            let priority = ["mix", "mic", "system"]
            candidates = priority + tracks.keys.filter { !priority.contains($0) }.sorted()
        }
        for name in candidates {
            if let track = tracks[name], let hit = track.resolve(positionMs: positionMs) {
                return LiveResolvedPosition(track: name, path: hit.path, offsetMs: hit.offsetMs, partIndex: hit.partIndex)
            }
        }
        return nil
    }

    /// Maps a local position inside a track's part file back to session ms.
    public func sessionPositionMs(track name: String, partPath: String, localOffsetMs: Int) -> Int {
        guard let track = tracks[name] else { return max(0, localOffsetMs) }
        return track.sessionPositionMs(partPath: partPath, localOffsetMs: localOffsetMs)
    }

    /// Total duration of the preferred track (or maximum across all tracks).
    public func totalDurationMs(preferredSource: String? = nil) -> Int {
        if let name = preferredTrackName(forSource: preferredSource), let track = tracks[name] {
            return track.totalSessionDurationMs
        }
        return tracks.values.map(\.totalSessionDurationMs).max() ?? 0
    }
}

/// Payload decoded from `live_stopped` for synchronized playback after stop.
public struct LiveStoppedPlayback: Equatable, Sendable {
    public let recordingManifest: LiveRecordingManifest
    public let timeline: PlaybackTimeline?
    public let segmentSources: [Int: String]
    public let audioRecorded: Bool
    public let canAlignWords: Bool

    public init(
        recordingManifest: LiveRecordingManifest = LiveRecordingManifest(),
        timeline: PlaybackTimeline? = nil,
        segmentSources: [Int: String] = [:],
        audioRecorded: Bool = false,
        canAlignWords: Bool = false
    ) {
        self.recordingManifest = recordingManifest
        self.timeline = timeline
        self.segmentSources = segmentSources
        self.audioRecorded = audioRecorded
        self.canAlignWords = canAlignWords
    }
}

/// Tracks active partial drafts per source by `(eventId, revision)` so stale
/// lower revisions never overwrite newer hypotheses and finalized IDs are cleared.
public struct LiveDraftTracker: Equatable, Sendable {
    public struct Draft: Equatable, Sendable {
        public let id: String
        public let revision: Int
        public let text: String

        public init(id: String, revision: Int, text: String) {
            self.id = id
            self.revision = revision
            self.text = text
        }
    }

    private var draftsBySource: [String: Draft] = [:]
    private var finalizedRevisions: [String: Int] = [:]

    public init() {}

    /// Applies an incoming partial update; returns `true` if the visible draft changed.
    @discardableResult
    public mutating func applyPartial(source: String, id: String, revision: Int, text: String) -> Bool {
        if !id.isEmpty, let settled = finalizedRevisions[id], revision <= settled {
            return false
        }
        if let current = draftsBySource[source], current.id == id, !id.isEmpty, revision < current.revision {
            return false
        }
        let next = Draft(id: id, revision: revision, text: text)
        if draftsBySource[source] == next { return false }
        draftsBySource[source] = next
        return true
    }

    /// Marks an event ID as finalized and clears that source's draft if it matches
    /// (or has no competing newer ID). Returns `false` for duplicate/stale finals.
    @discardableResult
    public mutating func applyFinal(source: String, id: String, revision: Int) -> Bool {
        if !id.isEmpty {
            if let settled = finalizedRevisions[id], revision <= settled {
                return false
            }
            finalizedRevisions[id] = revision
        }
        if let current = draftsBySource[source], current.id == id || id.isEmpty || current.id.isEmpty {
            draftsBySource.removeValue(forKey: source)
        }
        return true
    }

    public mutating func reset() {
        draftsBySource.removeAll()
        finalizedRevisions.removeAll()
    }

    public mutating func clearDrafts() {
        draftsBySource.removeAll()
    }

    public func draft(for source: String) -> Draft? {
        draftsBySource[source]
    }

    public var orderedDrafts: [(source: String, draft: Draft)] {
        draftsBySource.keys.sorted().compactMap { key in
            draftsBySource[key].map { (key, $0) }
        }
    }
}
