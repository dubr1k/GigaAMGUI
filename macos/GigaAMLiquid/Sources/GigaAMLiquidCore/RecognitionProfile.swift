import Foundation

/// Same per-field precedence as tui/src/settings/desktop_sync.rs. Only these
/// selectors cross the boundary; credentials and UI preferences stay local.
public struct RecognitionProfile {
    private static let fields: [String: (desktop: String, tui: String, choices: [String])] = [
        "settings.model": ("asr_model", "model", SettingsSchema.availableModels),
        "settings.backend": ("asr_backend", "backend", SettingsSchema.backends),
        "settings.onnxProvider": ("onnx_provider", "onnx_provider", SettingsSchema.onnxProviders),
        "settings.asrLanguage": ("asr_language", "asr_language", SettingsSchema.asrLanguages),
        "settings.diarizationEngine": ("diarization_backend", "diarization_backend", SettingsSchema.diarizationEngines)
    ]
    private let desktop: URL
    private let tui: URL

    public init(directory: URL) {
        desktop = directory.appendingPathComponent("user_settings.json")
        tui = directory.appendingPathComponent("tui_settings.json")
    }

    public static func standard() throws -> Self {
        if let path = ProcessInfo.processInfo.environment["GIGAAM_CONFIG_DIR"], !path.isEmpty {
            return Self(directory: URL(fileURLWithPath: path, isDirectory: true))
        }
        let base = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                               appropriateFor: nil, create: true)
        return Self(directory: base.appendingPathComponent("GigaAMTranscriber", isDirectory: true))
    }

    private func read(_ file: URL) throws -> [String: Any] {
        guard FileManager.default.fileExists(atPath: file.path) else { return [:] }
        guard let object = try JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any] else {
            throw CocoaError(.fileReadCorruptFile)
        }
        return object
    }

    /// Migrate explicit choices from an older Liquid once. On later launches
    /// the selections saved by PyQt or the terminal win over our last snapshot.
    public func restore(_ defaults: UserDefaults, migrate: Bool = true) throws {
        let marker = "settings.sharedRecognitionMigrated"
        if migrate && !defaults.bool(forKey: marker) {
            var previous: [String: String] = [:]
            for key in Self.fields.keys { previous[key] = defaults.string(forKey: key) }
            try save(previous)
            defaults.set(true, forKey: marker)
        }
        let primary = try read(desktop)
        let fallback = (try? read(tui)) ?? [:]
        for (key, field) in Self.fields {
            guard var value = primary[field.desktop] as? String ?? fallback[field.tui] as? String else { continue }
            if key == "settings.diarizationEngine", value == "pyannote" { value = "pyannote-community" }
            if field.choices.contains(value) { defaults.set(value, forKey: key) }
        }
    }

    public func save(_ changes: [String: String]) throws {
        let valid = changes.filter { Self.fields[$0.key]?.choices.contains($0.value) == true }
        guard !valid.isEmpty else { return }
        // A terminal-only installation keeps its settings in tui_settings.json.
        // Creating a desktop profile there would also change its API key store.
        let files = FileManager.default
        let terminalOnly = !files.fileExists(atPath: desktop.path) && files.fileExists(atPath: tui.path)
        let target = terminalOnly ? tui : desktop
        var object = try read(target)
        for (key, value) in valid {
            guard let field = Self.fields[key] else { continue }
            object[terminalOnly ? field.tui : field.desktop] = value
        }
        let data = try JSONSerialization.data(withJSONObject: object, options: [.prettyPrinted, .sortedKeys])
        try files.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: target, options: .atomic)
    }
}
