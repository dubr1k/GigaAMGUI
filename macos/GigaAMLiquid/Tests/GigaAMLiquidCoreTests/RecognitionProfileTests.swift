import Foundation
import Testing
@testable import GigaAMLiquidCore

@Suite struct RecognitionProfileTests {
    @Test func explicitLiquidSelectionMigratesOnceAndHonoursLaterDesktopChanges() throws {
        let suite = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(suite)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer {
            defaults.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: directory)
        }
        let desktop = directory.appendingPathComponent("user_settings.json")
        let tui = directory.appendingPathComponent("tui_settings.json")
        try Data(#"{"asr_model":"v3_e2e_rnnt","theme":"dark"}"#.utf8).write(to: desktop)
        try Data(#"{"model":"multilingual_ctc","onnx_provider":"coreml"}"#.utf8).write(to: tui)
        defaults.set("v4_rnnt", forKey: "settings.model")
        defaults.set("mlx", forKey: "settings.backend")
        let profile = RecognitionProfile(directory: directory)
        try profile.restore(defaults)
        let saved = try #require(JSONSerialization.jsonObject(with: Data(contentsOf: desktop)) as? [String: String])
        #expect(saved["asr_model"] == "v4_rnnt")
        #expect(saved["asr_backend"] == "mlx")
        #expect(saved["theme"] == "dark")
        #expect(defaults.string(forKey: "settings.onnxProvider") == "coreml")
        try Data(#"{"asr_model":"tinyasr-en-ru-uk","asr_language":"uk"}"#.utf8).write(to: desktop)
        try profile.restore(defaults)
        #expect(defaults.string(forKey: "settings.model") == "tinyasr-en-ru-uk")
        #expect(defaults.string(forKey: "settings.asrLanguage") == "uk")
        try Data("broken".utf8).write(to: desktop)
        #expect(throws: (any Error).self) { try profile.save(["settings.model": "v4_rnnt"]) }
        #expect(try String(contentsOf: desktop, encoding: .utf8) == "broken")
    }
}
