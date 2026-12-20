import Foundation

/// NSTextView, selection and playback all use offsets in the original UTF-16 text.
public struct TranscriptFind {
    public private(set) var matches: [NSRange] = []
    public private(set) var index = 0
    public var current: NSRange? { matches.isEmpty ? nil : matches[index] }

    public init(text: String, query: String) {
        guard !query.isEmpty else { return }
        let source = text as NSString
        var start = 0
        while start < source.length {
            let remaining = NSRange(location: start, length: source.length - start)
            let hit = source.range(of: query, options: .caseInsensitive, range: remaining)
            guard hit.location != NSNotFound, hit.length > 0 else { break }
            matches.append(hit)
            start = NSMaxRange(hit)
        }
    }

    public mutating func advance(backwards: Bool) {
        guard !matches.isEmpty else { return }
        index = (index + (backwards ? matches.count - 1 : 1)) % matches.count
    }

    /// Only lay out visible hits, including phrases straddling a viewport edge.
    public func intersecting(_ range: NSRange) -> ArraySlice<NSRange> {
        guard range.length > 0 else { return [] }
        var low = 0
        var high = matches.count
        while low < high {
            let mid = (low + high) / 2
            if NSMaxRange(matches[mid]) <= range.location { low = mid + 1 }
            else { high = mid }
        }
        return matches[low...].prefix { $0.location < NSMaxRange(range) }
    }
}
