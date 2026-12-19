import Foundation

/// Reading text scale for transcript views (Result and Live).
/// Persisted locally in UserDefaults under `transcript_scale_percent`.
public enum TranscriptScale {
    public static let defaultsKey = "transcript_scale_percent"
    public static let defaultPercent = 100
    public static let allowedSteps = [85, 100, 115, 125, 150, 175, 200]

    /// Clamps and snaps a requested/stored percentage to one of `allowedSteps`.
    /// Missing or non-positive values fall back to `defaultPercent` (100).
    public static func normalized(_ value: Int?) -> Int {
        guard let value, value > 0 else { return defaultPercent }
        if allowedSteps.contains(value) { return value }
        if value <= allowedSteps[0] { return allowedSteps[0] }
        if value >= allowedSteps[allowedSteps.count - 1] { return allowedSteps[allowedSteps.count - 1] }
        var best = defaultPercent
        var bestDistance = Int.max
        for step in allowedSteps {
            let distance = abs(step - value)
            if distance < bestDistance || (distance == bestDistance && step > best) {
                best = step
                bestDistance = distance
            }
        }
        return best
    }

    public static func load(from defaults: UserDefaults = .standard) -> Int {
        guard let raw = defaults.object(forKey: defaultsKey) else { return defaultPercent }
        if let number = raw as? NSNumber {
            if CFGetTypeID(number) == CFBooleanGetTypeID() { return defaultPercent }
            return normalized(number.intValue)
        }
        if let text = raw as? String, let parsed = Int(text.trimmingCharacters(in: .whitespacesAndNewlines)) {
            return normalized(parsed)
        }
        return defaultPercent
    }

    @discardableResult
    public static func save(_ percent: Int, to defaults: UserDefaults = .standard) -> Int {
        let clamped = normalized(percent)
        defaults.set(clamped, forKey: defaultsKey)
        return clamped
    }

    @discardableResult
    public static func reset(in defaults: UserDefaults = .standard) -> Int {
        save(defaultPercent, to: defaults)
    }

    public static func stepped(from current: Int, delta: Int) -> Int {
        let currentStep = normalized(current)
        guard let index = allowedSteps.firstIndex(of: currentStep) else { return defaultPercent }
        let next = max(0, min(allowedSteps.count - 1, index + delta))
        return allowedSteps[next]
    }

    /// Computes transcript font point size relative to the system font size.
    public static func pointSize(baseSystemSize: Double, percent: Int) -> Double {
        baseSystemSize * Double(normalized(percent)) / 100.0
    }
}

/// Pure breakpoints governing automatic collapsing on narrow/compact windows.
public enum ReadingLayoutPolicy {
    public static let narrowSidebarWidth: Double = 960
    public static let narrowInspectorWidth: Double = 1040
    public static let compactLiveHeight: Double = 760
    public static let compactResultTabsWidth: Double = 880

    public static func shouldCollapseSidebar(windowWidth: Double) -> Bool {
        windowWidth < narrowSidebarWidth
    }

    public static func shouldCollapseInspector(windowWidth: Double) -> Bool {
        windowWidth < narrowInspectorWidth
    }

    public static func shouldCollapseLiveParameters(windowWidth: Double, windowHeight: Double) -> Bool {
        windowWidth < narrowInspectorWidth || windowHeight <= compactLiveHeight
    }

    public static func shouldUseCompactResultTabs(windowWidth: Double, tabCount: Int) -> Bool {
        if tabCount <= 1 { return false }
        return windowWidth < compactResultTabsWidth || (windowWidth < 1080 && tabCount > 4)
    }
}
