import Foundation

/// Choices of the processing settings, shared by every page that shows them
/// (Обработка, Live, Настройки) and by the code that reads them back. The first
/// value is the default. The Python worker validates the same sets
/// (src/config.py, src/tui_worker.py); pytest compares them.
public enum SettingsSchema {
    public static let backends = ["auto", "mlx", "onnx", "pytorch"]
    public static let models = ["v3_e2e_rnnt", "multilingual_ctc", "multilingual_large_ctc", "v4_rnnt", "multilingual_v2_rnnt", "v4_ctc", "tinyasr-en-ru-uk"]
    /// Intel's bundled worker has neither PyTorch nor MLX.
    public static var availableModels: [String] {
        #if arch(arm64)
        return models
        #else
        return models.filter { $0 != "v4_rnnt" && $0 != "multilingual_v2_rnnt" }
        #endif
    }
    public static let asrLanguages = ["auto"] + TinyLanguages.rows.map(\.code)
    public static let tinyASRModel = "tinyasr-en-ru-uk"
    public static let onnxProviders = ["auto", "cpu", "cuda", "tensorrt", "coreml", "directml"]
    public static let diarizationEngines = ["pyannote-community", "pyannote-3.1", "onnx", "sortformer"]
    /// The automatic Community-1 runtime install is not supported on Intel macOS.
    public static var availableDiarizationEngines: [String] {
        #if arch(x86_64)
        return ["onnx"] + diarizationEngines.filter { $0 != "onnx" && $0 != "pyannote-3.1" }
        #else
        return diarizationEngines
        #endif
    }

    /// Old pyannote settings now select Community-1; explicit other choices survive.
    public static func diarizationEngine(stored: String?, offline: Bool = false) -> String {
        if stored == "pyannote" { return "pyannote-community" }
        if let stored, diarizationEngines.contains(stored) { return stored }
        if offline { return "onnx" }
        return availableDiarizationEngines[0]
    }
    public static let audioPreprocessing = ["auto", "off", "light", "denoise"]
    /// Subtitle block lines and characters per line, as popup titles.
    public static let subtitleLines = ["2", "1", "3", "4"]
    public static let subtitleCharacters = ["64", "42", "80"]

    /// Live diarization modes Liquid offers: the popup title (a translation key,
    /// and what UserDefaults stores) and the worker value. DiarizationMode in
    /// src/live/types.py also has "live_estimate", which is left out: no
    /// diarization backend implements live estimates, and the worker reports the
    /// mode unavailable as soon as a session starts.
    public static let liveDiarizationModes: [(title: String, value: String)] = [
        ("Выкл.", "off"),
        ("После остановки", "after_stop"),
    ]

    /// The worker value for a stored live diarization choice (title or value).
    /// Anything not offered — «Оценка вживую» saved by an older build — is off.
    public static func liveDiarizationMode(stored: String?) -> String {
        (liveDiarizationModes.first { $0.title == stored || $0.value == stored } ?? liveDiarizationModes[0]).value
    }

    /// `value` when it is one of `choices`, otherwise the default (the first choice).
    public static func choice(_ value: String?, in choices: [String]) -> String {
        guard let value, choices.contains(value) else { return choices[0] }
        return value
    }
}
