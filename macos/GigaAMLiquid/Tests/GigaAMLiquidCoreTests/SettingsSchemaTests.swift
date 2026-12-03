import Testing
@testable import GigaAMLiquidCore

@Suite struct SettingsSchemaTests {
    @Test func storedChoiceIsKeptOnlyWhenItIsOneOfTheChoices() {
        #expect(SettingsSchema.choice("onnx", in: SettingsSchema.backends) == "onnx")
        #expect(SettingsSchema.choice("gpu", in: SettingsSchema.backends) == "auto")
        #expect(SettingsSchema.choice(nil, in: SettingsSchema.diarizationEngines) == "pyannote-community")
    }

    @Test func diarizationChoiceMigratesLegacySettingsAndKeepsOtherBackends() {
        #expect(!SettingsSchema.diarizationEngines.contains("pyannote"))
        #expect(SettingsSchema.diarizationEngine(stored: "pyannote") == "pyannote-community")
        #expect(SettingsSchema.diarizationEngine(stored: "pyannote-community") == "pyannote-community")
        #expect(SettingsSchema.diarizationEngine(stored: "pyannote-3.1") == "pyannote-3.1")
        #expect(SettingsSchema.diarizationEngine(stored: "onnx") == "onnx")
        #expect(SettingsSchema.diarizationEngine(stored: "sortformer") == "sortformer")
        #expect(SettingsSchema.diarizationEngine(stored: nil, offline: true) == "onnx")
        #expect(SettingsSchema.diarizationEngine(stored: "unknown", offline: true) == "onnx")
        #expect(SettingsSchema.diarizationEngine(stored: "pyannote", offline: true) == "pyannote-community")
        #if arch(x86_64)
        #expect(!SettingsSchema.availableDiarizationEngines.contains("pyannote-3.1"))
        #expect(SettingsSchema.diarizationEngine(stored: nil) == "onnx")
        #else
        #expect(SettingsSchema.availableDiarizationEngines.contains("pyannote-3.1"))
        #expect(SettingsSchema.diarizationEngine(stored: nil) == "pyannote-community")
        #endif
    }

    /// No diarization backend implements live estimates; the worker reports the
    /// mode unavailable at once, so the session simply had no speakers.
    @Test func liveEstimateIsNotOffered() {
        #expect(SettingsSchema.liveDiarizationModes.map(\.value) == ["off", "after_stop"])
        #expect(SettingsSchema.liveDiarizationModes.map(\.title) == ["Выкл.", "После остановки"])
    }

    /// The popup stores its title; a choice saved before estimates were hidden
    /// (or a raw value) reads back as off.
    @Test func storedLiveEstimateFallsBackToOff() {
        #expect(SettingsSchema.liveDiarizationMode(stored: "После остановки") == "after_stop")
        #expect(SettingsSchema.liveDiarizationMode(stored: "after_stop") == "after_stop")
        #expect(SettingsSchema.liveDiarizationMode(stored: "Оценка вживую") == "off")
        #expect(SettingsSchema.liveDiarizationMode(stored: "live_estimate") == "off")
        #expect(SettingsSchema.liveDiarizationMode(stored: nil) == "off")
    }

    @Test func defaultsComeFirst() {
        #expect(SettingsSchema.models.first == "v3_e2e_rnnt")
        #expect(SettingsSchema.subtitleLines.first == "2")
        #expect(SettingsSchema.subtitleCharacters.first == "64")
        #expect(SettingsSchema.onnxProviders.first == "auto")
    }

    @Test func newModelsAreOfferedOnlyWhereTheBundledWorkerCanRunPyTorch() {
        #if arch(arm64)
        #expect(SettingsSchema.availableModels.contains("v4_rnnt"))
        #expect(SettingsSchema.availableModels.contains("multilingual_v2_rnnt"))
        #else
        #expect(!SettingsSchema.availableModels.contains("v4_rnnt"))
        #expect(!SettingsSchema.availableModels.contains("multilingual_v2_rnnt"))
        #endif
        #expect(SettingsSchema.availableModels.first == "v3_e2e_rnnt")
    }
}
