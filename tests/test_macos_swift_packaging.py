import re
from pathlib import Path

WORKFLOW = Path(".github/workflows/build.yml")
LIQUID_APP = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid")
LIQUID_CORE = Path("macos/GigaAMLiquid/Sources/GigaAMLiquidCore")


def _liquid_sources(*roots: Path) -> str:
    """Все .swift-файлы цели одной строкой (рекурсивно, в стабильном порядке).

    Тесты проверяют поведение клиента, а не файл, в котором живёт метод: после
    разбиения main.swift на страницы/расширения проверки не должны ломаться.
    Таблица переводов (Localization.swift) — не код интерфейса: в ней остаются
    ключи старых строк, поэтому её читают отдельно.
    """
    roots = roots or (LIQUID_APP,)
    return "\n".join(
        path.read_text(encoding="utf-8")
        for root in roots
        for path in sorted(root.rglob("*.swift"))
        if path.name != "Localization.swift"
    )


_ACCESS_WORDS = {"private", "fileprivate", "internal", "public", "open"}
_ACCESS = r"(?:(?:private|fileprivate|internal|public|open)\s+)?"


def _declaration_pattern(opener: str) -> str:
    """Regex для объявления `opener` с любым модификатором доступа (или без него).

    Разнесённые по файлам члены AppController приходится расширять с `private`
    до internal: `private` не виден из другого файла.
    """
    tokens = [token for token in opener.split() if token not in _ACCESS_WORDS]
    attributes = 0
    while attributes < len(tokens) and tokens[attributes].startswith("@"):
        attributes += 1
    head = [re.escape(token) + r"\s+" for token in tokens[:attributes]]
    tail = r"\s+".join(re.escape(token) for token in tokens[attributes:])
    return "".join(head) + _ACCESS + tail


def _has_declaration(source: str, opener: str) -> bool:
    return re.search(_declaration_pattern(opener), source) is not None


def _indented_block(source: str, match: re.Match) -> str:
    """Тело от конца `match` до закрывающей скобки на отступе строки объявления."""
    line_start = source.rfind("\n", 0, match.start()) + 1
    indent = re.match(r"[ \t]*", source[line_start:]).group(0)
    end = source.find("\n" + indent + "}", match.end())
    assert end != -1, f"no closing brace for {match.group(0)!r}"
    return source[match.end():end]


def _swift_block(source: str, opener: str) -> str:
    """Тело первого объявления `opener { … }` (метод, свойство, тип), где бы оно ни лежало."""
    match = re.search(_declaration_pattern(opener), source)
    assert match, f"declaration not found: {opener}"
    return _indented_block(source, match)


def _swift_type(source: str, name: str) -> str:
    """Тело объявления класса/структуры/перечисления `name`."""
    pattern = r"^[ \t]*" + _ACCESS + r"(?:final\s+)?(?:class|struct|enum)\s+" + re.escape(name) + r"\b[^\n]*\{"
    match = re.search(pattern, source, flags=re.MULTILINE)
    assert match, f"type not found: {name}"
    return _indented_block(source, match)


def _swift_case(source: str, label: str) -> str:
    """Ветка `case …:` до следующей ветки (или default) того же уровня."""
    start = source.index(label)
    line_start = source.rfind("\n", 0, start) + 1
    indent = source[line_start:start]
    following = re.compile(r"\n" + re.escape(indent) + r"(?:case\b|default\b)")
    match = following.search(source, start + len(label))
    return source[start + len(label):match.start() if match else len(source)]



def test_offline_smoke_uses_a_committed_clip_instead_of_say() -> None:
    # v2.1.1: `say` на раннере выдал почти пустой клип, батч-smoke пропустил пустой
    # текст, а live-гейт честно упал без единого final. Клип теперь фикстура в
    # репозитории, и оба smoke требуют непустой транскрипт.
    text = WORKFLOW.read_text(encoding="utf-8")
    offline = text.split("Assemble and verify offline native Swift archive", 1)[1].split("Upload offline native Swift artifact", 1)[0]
    assert "say -o" not in offline
    assert 'SMOKE_CLIP="tests/fixtures/liquid_smoke.wav"' in offline
    clip = Path("tests/fixtures/liquid_smoke.wav")
    assert clip.is_file() and 40_000 < clip.stat().st_size < 400_000
    source = Path("scripts/native_worker_smoke.py").read_text(encoding="utf-8")
    assert "transcript is empty" in source


def test_native_worker_smoke_has_live_mode() -> None:
    source = Path("scripts/native_worker_smoke.py").read_text(encoding="utf-8")
    assert "def run_live_smoke(" in source
    assert '"type": "live_start"' in source and '"type": "live_audio"' in source and '"type": "live_stop"' in source
    assert '"--live"' in source



def test_hugging_face_token_uses_keychain_instead_of_user_defaults() -> None:
    main = _liquid_sources()
    secure_store = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/SecureStore.swift").read_text(encoding="utf-8")
    assert 'SecureStore.string(for: "hfToken")' in main
    assert '"settings.hfToken": ("hfToken", ' in main
    commit = _swift_block(main, "func commitSecret(_ sender: NSTextField) {")
    assert "try SecureStore.set(value.trimmingCharacters(in: .whitespacesAndNewlines), for: secret.account)" in commit
    assert 'defaults.set(sender.stringValue, forKey: key)' in main
    assert "kSecClassGenericPassword" in secure_store


def test_native_client_blocks_colliding_output_stems_and_cleans_download_cache() -> None:
    main = _liquid_sources()
    # Same rule as the worker (find_output_collisions): per target folder.
    start = _swift_block(main, "@objc private func startProcessing(_ sender: Any?) {")
    assert "OutputNaming.collisions(selectedFileURLs, outputDirectory: destination.folder)" in start
    assert "перезапишут результаты друг друга" in main
    assert "rememberDownloadedMedia(files)" in main
    assert "cleanupDownloadedMedia()" in main



def test_swift_client_installs_main_menu_with_standard_shortcuts() -> None:
    # SwiftPM-исполняемый файл не несёт MainMenu.nib: без программного меню в
    # menu bar только имя приложения, а ⌘Q/⌘W/⌘C/⌘V не имеют key equivalents.
    main = _liquid_sources()
    menu = _swift_block(main, "private func installMainMenu() {")
    assert "NSApp.mainMenu = " in menu
    assert "#selector(NSApplication.terminate(_:))" in menu and 'keyEquivalent: "q"' in menu
    assert "#selector(NSWindow.performClose(_:))" in menu and 'keyEquivalent: "w"' in menu
    assert "#selector(NSText.paste(_:))" in menu and 'keyEquivalent: "v"' in menu
    assert "NSApp.windowsMenu = " in menu
    assert "func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { true }" in main
    assert "installMainMenu()" in _swift_block(main, "func applicationDidFinishLaunching(_ notification: Notification) {").split("buildWindow()", 1)[0]
    assert "installMainMenu()" in _swift_block(main, "private func rebuildInterface(activate: Bool = true) {").split("show(page: page)", 1)[0]


def test_swift_window_accepts_dropped_media_files() -> None:
    main = _liquid_sources()
    background = _swift_type(main, "BlobBackgroundView")
    assert "registerForDraggedTypes([.fileURL])" in background
    assert "override func draggingEntered(_ sender: NSDraggingInfo) -> NSDragOperation" in background
    assert "override func performDragOperation(_ sender: NSDraggingInfo) -> Bool" in background
    drop = _swift_block(main, "private func acceptDroppedFiles(_ urls: [URL]) -> Bool {")
    assert "MediaScan.expand(urls)" in drop
    assert "appendSelectedFiles(" in drop
    # Тот же путь, что и у панели выбора: дедупликация и refreshSelectedFiles().
    chooser = _swift_block(main, "@objc private func chooseFiles(_ sender: Any?) {")
    assert "appendSelectedFiles(MediaScan.expand(panel.urls))" in chooser


def test_tauri_prototype_does_not_persist_hf_token() -> None:
    app = Path("desktop/ui/app.js").read_text(encoding="utf-8")
    assert 'restored.hfToken = ""' in app
    assert "const { hfToken: _secret, ...persisted } = settings" in app


def test_swift_batch_clears_previous_results_and_preserves_failed_keychain_migration():
    main = _liquid_sources()
    assert "transcriptionResults.removeAll()" in main
    assert "selectedResultURL = nil" in main
    launch = _swift_block(main, "func applicationDidFinishLaunching(_ notification: Notification) {")
    migration = launch.split('if let legacyToken = defaults.string(forKey: "settings.hfToken")', 1)[1].split("cleanupDownloadedMedia()", 1)[0]
    assert "try SecureStore.set" in migration
    assert migration.index("try SecureStore.set") < migration.index('defaults.removeObject(forKey: "settings.hfToken")')
    assert "catch" in migration


def test_theme_styles_2_0_page_widgets_from_the_palette():
    # The classic sheet is palette-driven, so the 2.0 pages (API, result tabs,
    # settings) must be styled with palette colours rather than a separate
    # dark-only override block of hard-coded hex values.
    theme = Path("src/gui/theme_mixin.py").read_text(encoding="utf-8")
    qss = Path("src/gui/qss.py").read_text(encoding="utf-8")
    assert 'if self._theme == "dark":' not in theme
    assert '_theme' not in qss
    for selector in ("QPlainTextEdit#api_code_editor", "QTabWidget#result_tabs::pane"):
        assert selector in qss, selector
    sheet = qss.split("def build_stylesheet(", 1)[1]
    assert 'c["input_bg"]' in sheet and 'c["border"]' in sheet
    assert "build_stylesheet(c," in theme.split("self.setStyleSheet(", 1)[1]


def test_downloaded_media_cleanup_retains_failed_roots_for_retry() -> None:
    main = _liquid_sources()
    cleanup = _swift_block(main, "private func cleanupDownloadedMedia() {")
    assert "var failed = Set<URL>()" in cleanup
    assert "failed.insert(root)" in cleanup
    assert "downloadedMediaRoots = failed" in cleanup
    assert "NSLog" in cleanup


def test_appkit_about_uses_bundle_release_version():
    main = _liquid_sources()
    about = _swift_case(_swift_block(main, "private func settingsPage(_ category: String) -> NSView {"), 'case "О приложении":')
    assert 'CFBundleShortVersionString' in about
    assert 'settingsField("Версия приложения"' in about
    assert 'label("1.3.0"' not in about


def test_swift_empty_output_path_keeps_the_start_button_enabled() -> None:
    # Поле пути сохраняется на каждое нажатие клавиши; стёртое поле оставляет в
    # defaults пустую строку. Раньше это молча выключало кнопку запуска; теперь
    # пустое поле — штатный режим «рядом с исходным файлом».
    main = _liquid_sources()
    text = _swift_block(main, "private var outputPathText: String {")
    assert 'defaults.string(forKey: "output.path")' in text
    assert "trimmingCharacters(in: .whitespacesAndNewlines)" in text
    directory = _swift_block(main, "private var outputDirectory: URL? {")
    assert "(outputPathText as NSString).expandingTildeInPath" in directory
    controls = _swift_block(main, "private func refreshProcessingControls() {")
    assert "outputDestination == nil" in controls


def test_swift_disabled_primary_button_is_visibly_dimmed() -> None:
    main = _liquid_sources()
    padded = _swift_type(main, "PaddedButton")
    assert "override var isEnabled: Bool" in padded
    assert "alphaValue = isEnabled ? 1 :" in padded


def test_swift_sortformer_never_sends_manual_speaker_count() -> None:
    # Sortformer определяет спикеров сам (до 4); ручное значение 5–6 роняло файл
    # с «Sortformer поддерживает не более 4 спикеров», а 1–4 молча игнорировалось.
    main = _liquid_sources()
    available = _swift_block(main, "private var manualSpeakerCountAvailable: Bool {")
    assert 'enabledOption("settings.diarization", defaultValue: false)' in available
    assert '!= "sortformer"' in available
    settings = _swift_block(main, "private func transcriptionSettings() -> NativeTranscriptionSettings {")
    assert "settings.numSpeakers = manualSpeakerCountAvailable ?" in settings
    controls = _swift_block(main, "private func refreshProcessingControls() {")
    assert 'key == "processing.speakers"' in controls
    assert "manualSpeakerCountAvailable" in controls
    assert 'if key == "processing.speakers" || key == "settings.diarizationEngine" { control.isEnabled = !busy && enabledOption' not in controls
    assert "Sortformer определяет спикеров автоматически" in main
    # Как в PyQt (_change_diarization_backend → setValue(0)): скрытое ручное
    # значение сбрасывается, а не всплывает позже при смене движка.
    reset = _swift_block(main, "private func resetManualSpeakerCountIfUnavailable() {")
    assert "guard !manualSpeakerCountAvailable" in reset
    assert 'defaults.removeObject(forKey: "processing.speakers")' in reset
    assert "resetManualSpeakerCountIfUnavailable()" in _swift_block(main, "@objc private func popupChanged(_ sender: NSPopUpButton) {")
    assert "resetManualSpeakerCountIfUnavailable()" in _swift_block(main, "@objc private func switchChanged(_ sender: NSButton) {")
    assert 'popup.selectItem(withTitle: "Авто")' in controls


def test_swift_english_dictionary_has_no_duplicate_keys() -> None:
    # Swift traps on a dictionary literal with duplicate keys, and `english` is a
    # lazy static touched only when the UI language is English: 2.0.4 crashed at
    # launch for every English user with «Dictionary literal contains duplicate keys».
    import re

    source = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/Localization.swift").read_text(encoding="utf-8")
    literal = source.split("private static let english: [String: String] = [", 1)[1].split("\n    ]\n", 1)[0]
    keys = re.findall(r'^\s*"((?:[^"\\]|\\.)*)":', literal, flags=re.MULTILINE)
    assert len(keys) > 200
    duplicates = sorted({key for key in keys if keys.count(key) > 1})
    assert duplicates == []


def test_swift_worker_process_is_shared_between_jobs() -> None:
    worker = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/WorkerProcess.swift").read_text(encoding="utf-8")
    assert "final class WorkerProcess" in worker
    assert "F_SETNOSIGPIPE" in worker
    # One redaction for every job's diagnostics, unit-tested in GigaAMLiquidCore.
    redaction = (LIQUID_CORE / "WorkerRedaction.swift").read_text(encoding="utf-8")
    assert "public enum WorkerRedaction" in redaction
    assert "enum WorkerRedaction" not in _liquid_sources()
    # One line reader, unit-tested in GigaAMLiquidCore (LineFramingTests), for every job.
    reader = (LIQUID_CORE / "LineReader.swift").read_text(encoding="utf-8")
    assert "final class LineReader" in reader and "JSONLineFramer" in reader
    assert "final class LineReader" not in _liquid_sources()
    transcription = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/Transcription.swift").read_text(encoding="utf-8")
    assert "credentialPatterns" not in transcription
    assert "WorkerProcess(" in transcription


def test_swift_jobs_never_reenter_the_stdout_reader() -> None:
    # A failed file made NativeTranscriptionJob call worker.drain() from inside the
    # stdout callback: the nested drain overwrote the read buffer the outer one was
    # still cutting lines from, the next line came out garbled ("malformed JSON")
    # and the batch was aborted. Only stderr may be pulled in from a callback.
    sources = _liquid_sources()
    assert "worker?.drain()" not in sources and "worker.drain()" not in sources
    worker = _swift_type(sources, "WorkerProcess")
    assert "func drain()" not in worker
    assert "stderr?.drain()" in _swift_block(worker, "func drainDiagnostics() {")
    assert "worker?.drainDiagnostics()" in Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/Transcription.swift").read_text(encoding="utf-8")
    reader = (LIQUID_CORE / "LineReader.swift").read_text(encoding="utf-8")
    assert "guard source != nil, !draining else { return }" in reader


def test_swift_batch_negotiates_compact_completion_and_tolerates_new_events() -> None:
    # `completed` repeated every full file result (word lists of hour-long
    # recordings) and could pass the 8 MiB event cap after all outputs were saved.
    # Liquid asks for compact completion first; file_completed stays full. The
    # worker is shared with the TUI, so unknown events and stray stdout are logged.
    job = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/Transcription.swift").read_text(encoding="utf-8")
    assert (
        '["type": "hello", "client": "liquid", "features": ["compact_completed", "timeline_chunks_v1"]]'
        in job
    )
    launch = _swift_block(job, "private func launch() throws {")
    assert launch.index("try send(Self.hello)") < launch.index("try send(command)")
    assert "malformed JSON" not in job and "Unexpected transcription worker event" not in job
    assert 'case .ready:' in job


def test_swift_llm_job_uses_worker_protocol_and_redacts_api_key() -> None:
    job = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/LLMJob.swift").read_text(encoding="utf-8")
    assert '"type": "llm_start"' in job and '"type": "llm_cancel"' in job
    assert "LLMEventDecoder.decode(line)" in job
    decoders = (LIQUID_CORE / "WorkerEvents.swift").read_text(encoding="utf-8")
    for event in ('"llm_started"', '"llm_chunk"', '"llm_completed"'):
        assert event in decoders
    assert "WorkerProcess(" in job
    assert 'settings["api_key"]' in job  # secret collected for redaction
    assert "WorkerRedaction.safeText" in job


def test_swift_llm_page_is_wired_to_llm_job() -> None:
    main = _liquid_sources()
    page = _swift_block(main, "private func buildLLM(into content: NSStackView) {")
    assert "unavailableButton(" not in page
    assert "LLM-сервис не подключён" not in page
    assert "#selector(runLLM(_:))" in page and "#selector(cancelLLM(_:))" in page
    assert 'popup(Self.llmProviders, key: "llm.provider")' in page
    assert "refreshLLMTools(fresh: false)" in page and "llmProviderStatusLabel = providerStatus" in page
    settings = _swift_block(main, "private func llmSettings() throws -> [String: Any] {")
    assert 'SecureStore.string(for: "llmApiKey")' in settings
    assert '"temperature":' in settings and '"claude_path":' in settings and '"other_args":' in settings
    assert '"omp_path":' in settings and '"omp_provider":' in settings and '"llm_allow_tools":' in settings
    handler = _swift_block(main, "@objc private func runLLM(_ sender: Any?) {")
    assert "LLMJob(request:" in handler
    receive = _swift_block(main, "private func receiveLLMEvent(_ event: LLMJobEvent) {")
    assert "case .chunk" in receive and "case .completed" in receive and "case .failed" in receive
    assert "LLM-сервис не подключён" not in main


def test_swift_llm_providers_mirror_python_registry() -> None:
    from src.services import cli_tools

    main = _liquid_sources()
    expected = ", ".join(f'"{name}"' for name in cli_tools.canonical_provider_names())
    assert _has_declaration(main, f"private static let llmProviders = [{expected}]")
    for spec in cli_tools.cli_specs():
        assert f'("{spec.name}", "{spec.settings_prefix}", "{spec.binary}", {str(spec.has_provider_field).lower()})' in main


def test_swift_llm_tools_query_uses_worker_protocol() -> None:
    query = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/LLMToolsQuery.swift").read_text(encoding="utf-8")
    assert '"type": "llm_tools"' in query and '"type": "llm_tool_check"' in query
    assert "LLMToolsDecoder.decode(line)" in query
    decoders = (LIQUID_CORE / "WorkerEvents.swift").read_text(encoding="utf-8")
    assert 'case "llm_tools":' in decoders and 'case "llm_tool_check":' in decoders
    assert "WorkerProcess(" in query
    main = _liquid_sources()
    settings_llm = _swift_case(_swift_block(main, "private func settingsPage(_ category: String) -> NSView {"), 'case "LLM":')
    assert "#selector(rescanLLMTools(_:))" in settings_llm
    assert 'key: "llm.allowTools"' in settings_llm
    assert "llmToolRow(tool)" in settings_llm
    assert 'llm.piPath' not in settings_llm  # per-provider path rows are generated from llmCliProviders


def test_swift_llm_api_key_uses_keychain() -> None:
    main = _liquid_sources()
    assert '"llm.apiKey": ("llmApiKey", ' in main
    assert 'defaults.set(sender.stringValue, forKey: "llm.apiKey")' not in main
    # A secret is written when its editing ends (or on Return), not per keystroke:
    # each keystroke was a Keychain write and, on failure, an alert.
    record = _swift_block(main, "func recordText(_ sender: NSTextField) {")
    assert "pendingSecrets[key] = sender.stringValue" in record
    assert record.index("pendingSecrets[key] = sender.stringValue") < record.index("defaults.set(sender.stringValue, forKey: key)")
    assert "SecureStore.set" not in record
    assert "commitSecret(sender)" in _swift_block(main, "@objc private func textChanged(_ sender: NSTextField) {")
    end_editing = _swift_block(main, "func controlTextDidEndEditing(_ notification: Notification) {")
    assert "commitSecret(control)" in end_editing and "defaults.set" not in end_editing
    # Only what was typed in this field is written (the stale-field rule).
    assert "let value = pendingSecrets.removeValue(forKey: key)" in _swift_block(main, "func commitSecret(_ sender: NSTextField) {")
    assert "window.makeFirstResponder(nil)" in _swift_block(main, "private func show(page: Page) {")
    terminate = _swift_block(main, "func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {")
    assert "llmJob?.terminate()" in terminate


def test_swift_live_capture_uses_avaudioengine_and_screencapturekit() -> None:
    capture = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/LiveCapture.swift").read_text(encoding="utf-8")
    assert "import AVFoundation" in capture and "import ScreenCaptureKit" in capture
    assert "final class MicrophoneCapture" in capture and "final class SystemAudioCapture" in capture
    assert "AVAudioEngine()" in capture and "installTap(onBus: 0" in capture
    assert "SCStreamConfiguration()" in capture and "capturesAudio = true" in capture
    assert "AVAudioConverter(" in capture
    assert "CGRequestScreenCaptureAccess()" in capture and "AVCaptureDevice.requestAccess(for: .audio" in capture
    assert "chunkFrames: Int = 1600" in capture  # 100 ms at 16 kHz
    assert "Int16" in capture


def test_swift_live_session_job_streams_pcm_and_handles_events() -> None:
    job = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/LiveSessionJob.swift").read_text(encoding="utf-8")
    for command in ('"live_start"', '"live_audio"', '"live_pause"', '"live_resume"', '"live_stop"', '"live_ask"', '"live_ask_cancel"', '"live_capture_event"'):
        assert command in job
    assert "LiveEventDecoder.decode(line)" in job
    decoders = (LIQUID_CORE / "WorkerEvents.swift").read_text(encoding="utf-8")
    for event in ('"live_status"', '"live_partial"', '"live_final"', '"live_stopped"', '"live_answer_chunk"', '"live_answer"'):
        assert event in decoders
    assert "base64EncodedString()" in job
    assert "maxBufferedChunks" in job  # 5 s backlog guard → overflow
    assert "WorkerProcess(" in job


def test_swift_live_page_is_wired_to_live_session_job() -> None:
    main = _liquid_sources()
    page = _swift_block(main, "private func buildLive(into content: NSStackView) {")
    assert "unavailableButton(" not in page and "unavailableIcon(" not in page
    assert "Захват аудио не подключён" not in page
    assert "#selector(startLive(_:))" in page and "#selector(pauseLive(_:))" in page and "#selector(stopLive(_:))" in page
    assert "#selector(askLive(_:))" in page
    assert "MicrophoneCapture.devices()" in page
    assert 'popup(SettingsSchema.availableDiarizationEngines, key: "live.diarizationEngine")' in page
    assert '"live.speakers"' not in main  # live diarization never takes a manual speaker count
    # Diarization titles are too long for a half-width column of the 270 pt
    # parameters card ("Диар. + таймкоды" rendered as "Диар. +"): full rows only.
    for key in ("live.diarize", "live.diarizeTimestamps"):
        row = page.split(f'key: "{key}"', 1)[0].rsplit("\n", 1)[1]
        assert row.strip().startswith("parametersBody.addArrangedSubview(checkbox("), key
    start = _swift_block(main, "@objc private func startLive(_ sender: Any?) {")
    assert "MicrophoneCapture.requestAccess" in start
    assert "SystemAudioCapture.requestAccess()" in start
    launch = _swift_block(main, "private func launchLive(root: URL, withSystem: Bool) {")
    assert "LiveSessionJob(settings:" in launch
    assert "SystemAudioCapture(onEvent:" in launch and "MicrophoneCapture(deviceID:" in launch
    assert "Live и LLM пока не подключены" not in main
    receive = _swift_block(main, "private func receiveLiveEvent(_ event: LiveSessionEvent) {")
    assert "case .partial" in receive and "case .final" in receive and "case .stopped" in receive and "case .failed" in receive
    # A stop whose stage failed next to saved files is a warning, not a failed stop.
    assert "case .savedWithWarning(let message):" in _swift_case(receive, "case .stopped(")
    terminate = _swift_block(main, "func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {")
    # Quitting stops and saves the session (live_stop); the kill is the bounded fallback.
    assert "stopLiveForExit" in terminate and "liveJob?.terminate()" not in terminate
    assert "self?.liveJob?.terminate()" in _swift_block(main, "func stopLiveForExit(then done: @escaping () -> Void) {")
    controls = _swift_block(main, "private func refreshProcessingControls() {")
    assert "liveJob != nil" in controls  # batch and live exclude each other in one worker
    # Первый final включает «Спросить»: кнопка гейтится на liveFinals, а статус
    # после начала записи больше не меняется — без refresh она оставалась выключенной.
    assert "if firstFinal { refreshLiveControls() }" in receive
    job = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/LiveSessionJob.swift").read_text(encoding="utf-8")
    # Текущий воркер называет команду ошибки (`command`): job завершают только
    # live_start/live_stop. У старого воркера ошибка до первого live_status
    # (например, companion без live_*) завершает job, иначе UI навсегда остаётся в
    # «Запуск…»; после него ошибки — отказы отдельных команд, в том числе во время
    # остановки: live_stopped за ними не выбрасывается.
    assert "switch LiveErrorPolicy.disposition(of: raw, command: command, sessionReported: sessionReported) {" in job
    assert "case .fatal: finish(.failed(message))" in job
    policy = (LIQUID_CORE / "LiveErrorPolicy.swift").read_text(encoding="utf-8")
    assert "guard sessionReported else { return .fatal }" in policy


def test_swift_live_status_line_keeps_capture_noise_in_the_log() -> None:
    # Every capture event goes to the log; the status line, which shows the
    # recording state, takes only what the user should see. A silent loopback's
    # "idle gap=…" DISCONTINUITY replaced it on every resume.
    receive = _swift_block(_liquid_sources(), "private func receiveLiveEvent(_ event: LiveSessionEvent) {")
    capture = _swift_case(receive, "case .captureEvent(")
    assert "LiveCaptureNotice.classify(kind: kind, detail: detail)" in capture
    assert 'appendLogLine("[live/\\(kind)] \\(detail)")' in capture
    notice = (LIQUID_CORE / "LiveCaptureNotice.swift").read_text(encoding="utf-8")
    assert 'case "status", "discontinuity":' in notice
    # The overflow detail Liquid shortens to seconds is the worker's wording.
    assert '"dropped_frames="' in notice
    for path in ("src/live/capture/common.py", "src/live/capture/queue.py"):
        assert "dropped_frames=" in Path(path).read_text(encoding="utf-8"), path
    assert "CaptureEventKind.DISCONTINUITY" in Path("src/live/timeline.py").read_text(encoding="utf-8")


def test_swift_live_error_commands_match_the_worker() -> None:
    # A current worker names the command an `error` answers; LiveErrorPolicy
    # decides by that name. A renamed command in Python would silently turn a
    # rejected question into a log line, or a failed start into a hung page.
    service = Path("src/services/live_worker_service.py").read_text(encoding="utf-8")
    worker = Path("src/tui_worker.py").read_text(encoding="utf-8")
    policy = (LIQUID_CORE / "LiveErrorPolicy.swift").read_text(encoding="utf-8")
    named = _swift_block(policy, "public static func disposition(of message: String, command: String?, sessionReported: Bool) -> LiveErrorDisposition {")
    commands = set(re.findall(r'case ((?:"live_[a-z_]+",?\s*)+):', named))
    names = {name for group in commands for name in re.findall(r'"(live_[a-z_]+)"', group)}
    assert names == {"live_start", "live_stop", "live_ask", "live_ask_cancel"}
    for name in names:
        assert f'self._error("{name}"' in service, name
        assert f'"{name}"' in worker, name
    # Both start commands must fail the matching job rather than leave it busy.
    batch = (LIQUID_CORE / "BatchErrorPolicy.swift").read_text(encoding="utf-8")
    fatal = re.findall(r'case ([^:]+):\s*return \.fatal', batch)
    batch_names = {name for case in fatal for name in re.findall(r'"([a-z_]+)"', case)}
    assert batch_names == {"start", "podcast_start"}
    assert 'command = "podcast_start" if podcast else "start"' in worker


def test_swift_live_error_texts_match_the_worker() -> None:
    # An older live worker's `error` carries no command id, so for it Liquid
    # recognises per-command rejections by their exact text; a reworded message
    # in Python would silently turn a rejected question into a fatal or ignored
    # error.
    service = Path("src/services/live_worker_service.py").read_text(encoding="utf-8")
    policy = (LIQUID_CORE / "LiveErrorPolicy.swift").read_text(encoding="utf-8")
    messages = re.findall(r'"([A-Z][^"\\]+)"', policy.split("public enum LiveErrorPolicy", 1)[1])
    assert len(messages) >= 5
    localization = (LIQUID_APP / "Localization.swift").read_text(encoding="utf-8")
    shown = localization.split("private static let workerMessages", 1)[1].split("\n    ]\n", 1)[0]
    messages += re.findall(r'^\s*"([^"]+)":', shown, flags=re.MULTILINE)
    for message in messages:
        assert f'"{message}"' in service, message


def test_swift_diarization_formats_are_selectable_and_gated_by_toggle() -> None:
    main = _liquid_sources()
    processing = _swift_block(main, "private func buildProcessing(into content: NSStackView) {")
    assert 'checkbox("Диаризация (.txt)", key: "output.diarize", defaultValue: false)' in processing
    assert 'checkbox("Диар. + таймкоды", key: "output.diarizeTimestamps", defaultValue: false)' in processing
    formats = _swift_block(main, "private var outputFormats: [String] {")
    assert '("output.diarize", "txt_diarize", false)' in formats
    assert '("output.diarizeTimestamps", "txt_diarize_timecodes", false)' in formats
    assert 'enabledOption("settings.diarization", defaultValue: false)' in formats
    controls = _swift_block(main, "private func refreshProcessingControls() {")
    assert '"output.diarize"' in controls and '"output.diarizeTimestamps"' in controls
    english = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/Localization.swift").read_text(encoding="utf-8")
    assert '"Диаризация (.txt)":' in english and '"Диар. + таймкоды":' in english


def test_swift_empty_output_folder_means_next_to_the_source_file() -> None:
    """An empty folder field is a valid choice: the worker saves beside each input.

    src.tui_worker already treats an empty output_dir as "dirname(file)"; the
    client must not substitute ~/Documents/GigaAM behind the user's back.
    """
    main = _liquid_sources()
    assert "~/Documents/GigaAM\"" not in main
    path_text = _swift_block(main, "private var outputPathText: String {")
    assert "Documents/GigaAM" not in path_text
    destination = _swift_block(main, "private var outputDestination: OutputDestination? {")
    assert "outputPathText.isEmpty ? .besideSource" in destination
    start = _swift_block(main, "@objc private func startProcessing(_ sender: Any?) {")
    assert "let destination = outputDestination" in start
    assert "outputDirectory: destination.folder" in start
    assert 'placeholder: "Рядом с исходным файлом"' in main
    job = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/Transcription.swift").read_text(encoding="utf-8")
    assert "private let outputDirectory: URL?" in job
    assert '"output_dir": outputDirectory?.path ?? ""' in job
    assert "resolvedOutputDirectory ?? files[index].deletingLastPathComponent()" in job


def test_swift_processing_log_shows_worker_lines_and_keeps_stderr_in_diagnostics() -> None:
    # The worker logs in plain Russian at the source (see test_processing_log_messages);
    # the client shows every log event and keeps library stderr for failure reports.
    main = _liquid_sources()
    assert "import GigaAMLiquidCore" in main
    helper = _swift_block(main, "private func appendProcessingLog(_ message: String) {")
    assert "L10n.isEnglish ? LogTranslation.englishText(message) : message" in helper
    assert main.count("appendProcessingLog(message)") == 3, "batch, live and LLM logs share the sheet"
    job = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/Transcription.swift").read_text(encoding="utf-8")
    assert "onStderr: { self.recordDiagnostic($0) }" in job
    package = Path("macos/GigaAMLiquid/Package.swift").read_text(encoding="utf-8")
    assert '.testTarget(name: "GigaAMLiquidCoreTests"' in package
    # Worker jobs run end to end against a scripted stand-in (JobLifetimeTests, …).
    assert '.testTarget(name: "GigaAMLiquidTests", dependencies: ["GigaAMLiquid"])' in package
    ci = Path(".github/workflows/ci.yml").read_text(encoding="utf-8")
    assert "swift test --package-path macos/GigaAMLiquid" in ci


def test_swift_dropped_folders_are_scanned_like_the_pyqt_client() -> None:
    main = _liquid_sources()
    drop = _swift_block(main, "private func acceptDroppedFiles(_ urls: [URL]) -> Bool {")
    assert "MediaScan.expand(urls)" in drop
    chooser = _swift_block(main, "@objc private func chooseFiles(_ sender: Any?) {")
    assert "panel.canChooseDirectories = true" in chooser
    assert "MediaScan.expand(panel.urls)" in chooser
    scan = Path("macos/GigaAMLiquid/Sources/GigaAMLiquidCore/MediaScan.swift").read_text(encoding="utf-8")
    # src.config imports dotenv, which the lightweight CI job does not install.
    config = Path("src/config.py").read_text(encoding="utf-8")
    block = config.split("MEDIA_EXTENSIONS = (", 1)[1].split(")", 1)[0]
    extensions = re.findall(r"'\.([a-z0-9]+)'", block)
    assert len(extensions) >= 14
    for extension in extensions:
        assert f'"{extension}"' in scan, extension


def test_swift_progress_row_keeps_the_log_button_still() -> None:
    main = _liquid_sources()
    card = _swift_block(main, "private func progressCard() -> GlassView {")
    assert "percentage.widthAnchor.constraint(equalToConstant: 40)" in card
    assert "log.setContentHuggingPriority(.required, for: .horizontal)" in card
    assert "log.setContentCompressionResistancePriority(.required, for: .horizontal)" in card


def test_swift_stage_labels_cover_every_progress_stage() -> None:
    """Liquid показывал сырой id стадии («preprocessing») под прогрессом; таблица
    StageLabel обязана знать каждую стадию из src/core/progress.py, как PyQt."""
    progress = Path("src/core/progress.py").read_text(encoding="utf-8")
    literal = progress.split("ProgressStage = Literal[", 1)[1].split("]", 1)[0]
    stages = re.findall(r'"([a-z_]+)"', literal)
    assert stages, "ProgressStage literal not found"
    swift = Path("macos/GigaAMLiquid/Sources/GigaAMLiquidCore/StageLabel.swift").read_text(encoding="utf-8")
    for stage in stages:
        assert f'"{stage}": (' in swift, stage
    transcription = Path("macos/GigaAMLiquid/Sources/GigaAMLiquid/Transcription.swift").read_text(encoding="utf-8")
    assert "StageLabel.text(stage" in transcription


def test_swift_output_names_mirror_python_naming() -> None:
    # Liquid identifies saved files and refuses colliding batches with the
    # worker's own naming table; a new format in Python must be added here too.
    from src.utils import output_naming

    naming = (LIQUID_CORE / "OutputNaming.swift").read_text(encoding="utf-8")
    table = naming.split("public static let formatSuffix", 1)[1].split("\n    ]\n", 1)[0]
    entries = {key: (suffix, ext) for key, suffix, ext in re.findall(r'"(\w+)": \("([^"]*)", "(\w+)"\)', table)}
    assert entries == {key: tuple(value) for key, value in output_naming.FORMAT_SUFFIX.items()}
    transcription = (LIQUID_APP / "Transcription.swift").read_text(encoding="utf-8")
    assert "OutputNaming.format(ofOutputNamed:" in transcription
    assert '"_timecodes.txt"' not in transcription


def test_swift_settings_choices_match_the_worker() -> None:
    # One table of choices for every page; the worker rejects anything else.
    # src.config imports dotenv, which the lightweight CI job does not install,
    # so its validators are read as text.
    schema = (LIQUID_CORE / "SettingsSchema.swift").read_text(encoding="utf-8")

    def swift_list(name: str) -> list[str]:
        literal = schema.split(f"public static let {name} = [", 1)[1].split("]", 1)[0]
        return re.findall(r'"([^"]+)"', literal)

    config = Path("src/config.py").read_text(encoding="utf-8")

    def python_set(anchor: str) -> set[str]:
        literal = config.split(anchor, 1)[1].split("{", 1)[1].split("}", 1)[0]
        return set(re.findall(r'"([^"]+)"', literal))

    # Списки бэкендов и провайдеров живут в src/core/runtime_options.py (его же
    # читает src.config); тоже как текст — импорт src.core тянет пакет целиком.
    options = Path("src/core/runtime_options.py").read_text(encoding="utf-8")

    def python_tuple(name: str) -> set[str]:
        literal = options.split(f"{name} = (", 1)[1].split(")", 1)[0]
        return set(re.findall(r'"([^"]+)"', literal))

    assert set(swift_list("backends")) == python_tuple("ASR_BACKENDS")
    assert set(swift_list("onnxProviders")) == python_tuple("ONNX_PROVIDERS")
    assert set(swift_list("audioPreprocessing")) == python_set("AUDIO_PREPROCESSING_MODE not in")
    diarization_names = Path("src/core/diarization/names.py").read_text(encoding="utf-8")
    canonical = diarization_names.split("DIARIZATION_BACKENDS = (", 1)[1].split(")", 1)[0]
    assert set(swift_list("diarizationEngines")) == set(re.findall(r'"([^"]+)"', canonical))
    worker = Path("src/tui_worker.py").read_text(encoding="utf-8")
    assert '{"auto", "off", "light", "denoise"}' in worker
    assert swift_list("backends")[0] == "auto" and swift_list("audioPreprocessing")[0] == "auto"
    # No page repeats a list by hand any more.
    sources = _liquid_sources()
    for name in ("backends", "models", "onnxProviders", "diarizationEngines", "audioPreprocessing"):
        literal = "[" + ", ".join(f'"{value}"' for value in swift_list(name)) + "]"
        assert literal not in sources, name


def test_swift_live_diarization_offers_only_modes_the_worker_runs() -> None:
    # "Live estimate" is a DiarizationMode the worker accepts but no backend
    # implements: it reports it unavailable at once and the session has no
    # speakers. Liquid does not offer it; PyQt shows it disabled.
    schema = (LIQUID_CORE / "SettingsSchema.swift").read_text(encoding="utf-8")
    literal = schema.split("public static let liveDiarizationModes", 1)[1].split("\n    ]\n", 1)[0]
    values = re.findall(r'\("[^"]+", "([a-z_]+)"\)', literal)
    types = Path("src/live/types.py").read_text(encoding="utf-8")
    modes = set(re.findall(r'^\s+[A-Z_]+ = "([a-z_]+)"', types.split("class DiarizationMode", 1)[1].split("\nclass ", 1)[0], flags=re.MULTILINE))
    assert values == ["off", "after_stop"]
    assert set(values) < modes and "live_estimate" in modes
    sources = _liquid_sources()
    assert '"live_estimate"' not in sources and '"Оценка вживую"' not in sources
    live = _swift_block(sources, "private func launchLive(root: URL, withSystem: Bool) {")
    assert 'SettingsSchema.liveDiarizationMode(stored: defaults.string(forKey: "live.diarizationMode"))' in live
    page = _swift_block(sources, "func buildLive(into content: NSStackView) {")
    assert 'popup(SettingsSchema.liveDiarizationModes.map(\\.title), key: "live.diarizationMode")' in page


def test_swift_decoder_fixtures_are_events_the_worker_emits() -> None:
    # WorkerFixtures.swift holds lines captured from a real worker run; if the
    # worker drops or renames an event, the fixtures (and the decoders) are stale.
    fixtures = (Path("macos/GigaAMLiquid/Tests/GigaAMLiquidCoreTests") / "WorkerFixtures.swift").read_text(encoding="utf-8")
    types = set(re.findall(r'"type": "([a-z_]+)"', fixtures))
    assert {"ready", "file_completed", "completed", "live_status", "live_stopped", "llm_tools"} <= types
    python = "\n".join(
        Path(path).read_text(encoding="utf-8")
        for path in ("src/tui_worker.py", "src/services/live_worker_service.py", "src/services/llm_worker_service.py")
    )
    for kind in sorted(types):
        assert f'"{kind}"' in python, kind


def _english_table() -> dict[str, str]:
    source = (LIQUID_APP / "Localization.swift").read_text(encoding="utf-8")
    literal = source.split("private static let english: [String: String] = [", 1)[1].split("\n    ]\n", 1)[0]
    return dict(re.findall(r'^\s*"((?:[^"\\]|\\.)*)":\s*"((?:[^"\\]|\\.)*)"', literal, flags=re.MULTILINE))


def test_swift_every_russian_ui_string_has_an_english_translation() -> None:
    # The English UI showed Russian wherever a key was missing (file state
    # «Готово», the model-loading status, Settings > LLM tools), and job errors
    # were English in the Russian UI. Every Russian literal in the app code is
    # now a translation key; format keys keep their placeholders.
    table = _english_table()
    allowed = {
        # Prefixes joined with the app name; the joined key is in the table.
        "О приложении ", "Скрыть ", "Завершить ",
        # Prompt templates sent to the model, not interface text.
        "Сделай краткое содержание транскрипции и выдели основные решения.",
        "Выдели задачи из транскрипции, ответственных и сроки, если они указаны.",
    }
    missing = set()
    for path in sorted(LIQUID_APP.rglob("*.swift")):
        if path.name == "Localization.swift":
            continue
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.strip().startswith("//"):
                continue
            for text in re.findall(r'"((?:[^"\\]|\\.)*)"', line):
                if re.search("[А-Яа-яЁё]", text) and text not in table and text not in allowed:
                    missing.add(f"{path.name}: {text}")
    assert sorted(missing) == []
    for key, value in table.items():
        assert key.count("%@") == value.count("%@"), key
    assert table["Отменить"] == "Undo"  # the Edit menu; the Live button has its own key
    assert table["Отменить вопрос"] == "Cancel question"


def test_swift_cli_path_edits_check_the_latest_path() -> None:
    # Each keystroke in a CLI path field started a check with the partial path,
    # and the one-check-at-a-time guard dropped the later ones: the badge kept
    # the verdict for "/opt". Checks now wait for typing to pause, and a newer
    # check replaces one still running.
    main = _liquid_sources()
    record = _swift_block(main, "func recordText(_ sender: NSTextField) {")
    assert "scheduleLLMToolCheck(tool.name)" in record and "checkLLMTool(" not in record
    schedule = _swift_block(main, "func scheduleLLMToolCheck(_ provider: String) {")
    assert "pendingToolChecks[provider]?.cancel()" in schedule and "asyncAfter" in schedule
    check = _swift_block(main, "func checkLLMTool(_ provider: String) {")
    assert "llmToolChecks.removeValue(forKey: provider)?.cancel()" in check
    assert "guard llmToolChecks[provider] == nil" not in check
    assert "self.llmToolChecks[provider] === current" in check


def test_swift_system_theme_follows_macos() -> None:
    # «Системная» (the popup's first entry, also shown before any choice) was
    # always light: Palette checked only «Тёмная» and the window was forced to aqua.
    main = _liquid_sources()
    palette = _swift_type(main, "Palette")
    assert "ThemeChoice.isDark(setting: themeSetting, systemIsDark: systemIsDark)" in palette
    content = _swift_block(main, "private func buildWindowContent() {")
    assert "window.appearance = Palette.followsSystem ? nil :" in content
    assert "NSApp.observe(\\.effectiveAppearance" in _swift_block(main, "func applicationDidFinishLaunching(_ notification: Notification) {")


def test_swift_live_controls_follow_every_job_that_gates_them() -> None:
    # The record button is disabled while a batch, a media import or an LLM
    # request runs, but it was only refreshed from Live's own code paths: after
    # such a job finished it stayed disabled until the page was rebuilt.
    main = _liquid_sources()
    gate = _swift_block(main, "private func refreshLiveControls() {")
    assert "transcriptionJob == nil && mediaDownloadJob == nil && llmJob == nil" in gate
    assert "refreshLiveControls()" in _swift_block(main, "private func refreshProcessingControls() {")
    assert "refreshLiveControls()" in _swift_block(main, "private func finishLLM() {")
    assert "refreshLiveControls()" in _swift_block(main, "@objc private func runLLM(_ sender: Any?) {")


def test_swift_processing_log_has_one_capped_writer() -> None:
    # Seven places appended to the log string directly and skipped its size cap;
    # every line now goes through appendLogLine (LogBuffer keeps the newest lines).
    main = _liquid_sources()
    assert "transcriptionLog" not in main
    assert main.count("processingLog.append(") == 1
    assert "processingLog.append(line)" in _swift_block(main, "func appendLogLine(_ line: String) {")
    job = (LIQUID_APP / "LiveSessionJob.swift").read_text(encoding="utf-8")
    assert "switch backlog.admit() {" in job and "case .dropFirst:" in job



def test_swift_quitting_during_live_asks_and_saves_the_session() -> None:
    # Closing the window or ⌘Q during Live killed the worker at once, without a
    # question: the session's exports were never written.
    main = _liquid_sources()
    should_close = _swift_block(main, "func windowShouldClose(_ sender: NSWindow) -> Bool {")
    assert "confirmStoppingLive()" in should_close and "return false" in should_close
    assert "stopLiveForExit { [weak self] in self?.window.close() }" in should_close
    terminate = _swift_block(main, "func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {")
    assert "guard confirmStoppingLive() else { return .terminateCancel }" in terminate
    stop = _swift_block(main, "func stopLiveForExit(then done: @escaping () -> Void) {")
    assert "job.stop()" in stop and "Self.liveExitGrace" in stop
    finish = _swift_block(main, "private func finishLive(status: String) {")
    assert "defer { exitHandler?() }" in finish


def test_swift_llm_tools_are_scanned_once_per_run() -> None:
    # Each visit to the LLM page or Settings > LLM spawned a whole Python worker
    # to rescan the CLI providers.
    main = _liquid_sources()
    scan = _swift_block(main, "private func refreshLLMTools(fresh: Bool) {")
    assert "fresh || !llmToolsScanned" in scan and "self.llmToolsScanned = true" in scan
    assert "refreshLLMTools(fresh: true)" in _swift_block(main, "@objc private func rescanLLMTools(_ sender: Any?) {")


def test_no_liquid_swift_source_is_git_ignored() -> None:
    # `.gitignore` ignores `models/` (weights), and on a case-insensitive file
    # system git applies it to a `Models/` source folder too: such a file builds
    # locally and is missing from every checkout and from CI.
    import shutil
    import subprocess

    import pytest

    if shutil.which("git") is None or not Path(".git").exists():
        pytest.skip("not a git checkout")
    sources = [str(path) for path in Path("macos/GigaAMLiquid").rglob("*.swift") if ".build" not in path.parts]
    assert sources
    result = subprocess.run(["git", "check-ignore", "--stdin"], input="\n".join(sources), capture_output=True, text=True)
    assert result.stdout.split() == []


def test_liquid_branding_is_not_tied_to_asr_model_version() -> None:
    source = _liquid_sources()
    localization = (LIQUID_APP / "Localization.swift").read_text(encoding="utf-8")
    assert 'label("GigaAM GUI", size: 26' in source
    assert 'label("GigaAM GUI", size: 13' in source
    assert 'window.title = "GigaAM GUI"' in source
    assert 'let appName = "GigaAM GUI"' in source
    assert 'label("GigaAM GUI", size: 22' in source
    assert '"О приложении GigaAM GUI": "About GigaAM GUI"' in localization
    assert '"Скрыть GigaAM GUI": "Hide GigaAM GUI"' in localization
    assert '"Завершить GigaAM GUI": "Quit GigaAM GUI"' in localization
    assert 'wrappedLabel("Распознавание речи в аудио и видео с помощью GigaAM и TinyASR."' in source
    assert '"Распознавание речи в аудио и видео с помощью GigaAM и TinyASR.": "Audio and video transcription with GigaAM and TinyASR."' in localization

    # Такая же шапка у Rust Liquid; название конкретной модели остаётся.
    desktop = Path("desktop/ui/index.html").read_text(encoding="utf-8")
    assert desktop.count("<strong>GigaAM GUI</strong>") == 2
    assert "<title>GigaAM GUI</title>" in desktop
    assert "GigaAM v3 E2E RNNT" in desktop
