import Foundation
import Testing
@testable import GigaAMLiquid

@Test func movedOfflinePackStillDisablesNetworkAccessForWorker() throws {
    let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let root = dir.appendingPathComponent("GigaAMLiquid.app/Contents/Resources")
    let worker = root.appendingPathComponent("GigaAMWorker.app/Contents/MacOS/GigaAMWorker")
    try FileManager.default.createDirectory(at: worker.deletingLastPathComponent(), withIntermediateDirectories: true)
    try Data().write(to: worker)
    try FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: worker.path)
    let env = ["GIGAAM_PROJECT_ROOT": root.path]
    #expect(try PythonRuntime.resolve(environment: env).environment["HF_HUB_OFFLINE"] == nil)
    try FileManager.default.createDirectory(
        at: dir.appendingPathComponent("GigaAMLiquid.models/hf/hub"), withIntermediateDirectories: true)
    #expect(try PythonRuntime.resolve(environment: env).environment["HF_HUB_OFFLINE"] == "1")
    let runtime = try PythonRuntime.resolve(environment: env)
    #expect(runtime.maintenanceEnvironment(for: "model_download")["HF_HUB_OFFLINE"] == nil)
    #expect(runtime.maintenanceEnvironment(for: "update_check")["HF_HUB_OFFLINE"] == "1")
    let forced = try PythonRuntime.resolve(environment: env.merging(["HF_HUB_OFFLINE": "1"]) { _, rhs in rhs })
    #expect(forced.maintenanceEnvironment(for: "model_download")["HF_HUB_OFFLINE"] == "1")
}
