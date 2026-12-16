import AppKit
import Testing
@testable import GigaAMLiquid

@Suite struct MaintenanceTests {
    @Test func modelChoiceDoesNotSetVadAsTheSpeechModel() {
        let rows: [[String: Any]] = [
            ["id": "onnx:silero", "title": "Silero", "state": "local"],
            ["id": "tinyasr", "title": "TinyASR", "state": "bundled"],
            ["id": "mlx:multilingual_v2_rnnt", "title": "GigaAM", "state": "partial"]
        ]
        let items = rows.compactMap(LibraryModel.init)
        #expect(items.count == 3)
        #expect(items[0].asr == nil)
        #expect(items[1].asr?.backend == "auto")
        #expect(items[1].asr?.model == "tinyasr-en-ru-uk")
        #expect(items[2].asr == nil)
        #expect(!items[2].ready)
    }

    @MainActor @Test func downloadControlsRespectLocalFilesAndOfflineMode() throws {
        _ = NSApplication.shared
        let controller = AppController()
        let model = ["id": "onnx:multilingual_v2_rnnt", "title": "RNNT", "state": "missing"]
        for state in ["missing", "local", "partial"] {
            controller.library.read(["models": [model.merging(["state": state]) { _, new in new }],
                                     "offline": state == "partial", "directory": "/examples"])
            let body = controller.vertical([], spacing: 10)
            controller.buildModelLibrary(into: body)
            body.widthAnchor.constraint(equalToConstant: 525).isActive = true
            body.layoutSubtreeIfNeeded()
            let buttons = descendants(body).compactMap { $0 as? NSButton }
            let download = buttons.first { $0.identifier?.rawValue == "models.download" }
            if state == "local" {
                #expect(download == nil)
                #expect(buttons.contains { $0.identifier?.rawValue == "models.activate" })
            } else {
                #expect(download?.isEnabled == (state == "missing"))
            }
        }
    }

    @MainActor @Test func updateControlsReflectDownloadAndInstall() throws {
        _ = NSApplication.shared
        let controller = AppController()
        var state: [String: Any] = ["version": "3.4.0", "mode": "install", "available": true,
                                     "can_install": true, "ready": false, "size": 1_000_000]
        for ready in [false, true] {
            state["ready"] = ready
            controller.updates.state = UpdateState(state)
            let body = controller.vertical([], spacing: 10)
            controller.buildUpdates(into: body)
            body.widthAnchor.constraint(equalToConstant: 525).isActive = true
            body.layoutSubtreeIfNeeded()
            let views = descendants(body)
            let mode = try #require(views.compactMap { $0 as? NSPopUpButton }.first)
            #expect(mode.numberOfItems == 4)
            #expect(mode.selectedItem?.representedObject as? String == "install")
            let titles = views.compactMap { ($0 as? NSButton)?.title }
            #expect(titles.contains(L10n.text("Проверить обновления")))
            #expect(titles.contains(L10n.text(ready ? "Установить и перезапустить" : "Скачать обновление")))
        }
    }

    @MainActor private func descendants(_ view: NSView) -> [NSView] {
        [view] + view.subviews.flatMap(descendants)
    }

    @Test func workerReportsProgressAndExactlyOneResult() async throws {
        let fake = try FakeWorker(replies: ["update_download": [
            #"{"type":"progress","done":4,"total":10}"#,
            #"{"type":"result","data":{"version":"3.4.0","available":true,"ready":true}}"#
        ]])
        #expect(fake.runtime.maintenanceArguments == ["--maintenance"])
        let log = EventLog<MaintenanceEvent>()
        weak var observed: MaintenanceJob? = nil
        do {
            let job = MaintenanceJob("update_download", fields: ["version": "3.4.0"],
                                     runtime: fake.provider, onEvent: log.append)
            observed = job
            job.start()
            try await log.wait { if case .result = $0 { return true }; return false }
        }
        #expect(try await eventually { observed == nil })
        #expect(log.events.count == 2)
        guard case let .progress(done, total, _) = log.events[0],
              case let .result(result) = log.events[1] else { Issue.record("Expected download and result"); return }
        #expect(done == 4 && total == 10)
        #expect(result["version"] as? String == "3.4.0")
        #expect(fake.received.first?["command"] as? String == "update_download")
    }

    @Test func workerErrorIsNotReportedAsSuccess() async throws {
        let fake = try FakeWorker(replies: ["update_check": [#"{"type":"error","message":"GitHub unavailable"}"#]])
        let log = EventLog<MaintenanceEvent>()
        let job = MaintenanceJob("update_check", runtime: fake.provider, onEvent: log.append)
        job.start()
        try await log.wait { if case .failure("GitHub unavailable") = $0 { return true }; return false }
    }

    @Test func onlyConfirmedAutoInstallCanRunOnQuit() {
        let rolledBack = UpdateState(["version": "3.4.0", "mode": "install", "available": true,
                                      "can_install": true, "ready": true, "install_incomplete": true])
        #expect(!rolledBack.installOnQuit)
        var result: [String: Any] = ["version": "3.4.0", "mode": "install", "available": true,
                                     "can_install": true, "ready": true, "skipped": false]
        #expect(UpdateState(result).installOnQuit)
        for key in ["ready", "can_install", "available", "skipped"] {
            var modified = result
            modified[key] = key == "skipped"
            #expect(!UpdateState(modified).installOnQuit)
        }
        result["mode"] = "download"
        #expect(!UpdateState(result).installOnQuit)
    }

    @Test func acknowledgeOnlyOurStagedUpdate() throws {
        let files = FileManager.default
        let root = files.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let app = root.appendingPathComponent("GigaAMLiquid.app")
        let stage = root.appendingPathComponent(".gigaam-update-abc")
        try files.createDirectory(at: stage, withIntermediateDirectories: true)
        defer { try? files.removeItem(at: root) }
        UpdateState.acknowledge(token: stage.lastPathComponent, bundle: app)
        let marker = stage.appendingPathComponent("started")
        #expect(!files.fileExists(atPath: marker.path))
        try files.createDirectory(at: stage.appendingPathComponent("previous"), withIntermediateDirectories: true)
        UpdateState.acknowledge(token: "./.gigaam-update-abc", bundle: app)
        #expect(!files.fileExists(atPath: marker.path))
        UpdateState.acknowledge(token: stage.lastPathComponent, bundle: app)
        #expect(files.fileExists(atPath: marker.path))
    }
}
