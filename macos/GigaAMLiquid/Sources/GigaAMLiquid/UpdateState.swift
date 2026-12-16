import Foundation

struct UpdateState {
    private let data: [String: Any]
    init(_ data: [String: Any] = [:]) { self.data = data }

    var mode: String { data["mode"] as? String ?? "manual" }
    var current: String { data["current"] as? String ?? "—" }
    var version: String { data["version"] as? String ?? "" }
    var checked: TimeInterval { data["checked_at"] as? TimeInterval ?? 0 }
    var notes: String { data["notes"] as? String ?? "" }
    var size: Int64 { data["size"] as? Int64 ?? 0 }
    var canInstall: Bool { data["can_install"] as? Bool == true }
    var available: Bool { data["available"] as? Bool == true && !version.isEmpty }
    var ready: Bool { available && data["ready"] as? Bool == true }
    var installIncomplete: Bool { available && data["install_incomplete"] as? Bool == true }
    var skipped: Bool { installIncomplete || data["skipped"] as? Bool == true }
    var installOnQuit: Bool { ready && !skipped && canInstall && mode == "install" }

    static func acknowledge(token: String, bundle: URL) {
        let files = FileManager.default
        guard token.range(of: #"^\.gigaam-update-[a-zA-Z0-9_-]+\z"#, options: .regularExpression) != nil else { return }
        let stage = bundle.deletingLastPathComponent().appendingPathComponent(token, isDirectory: true)
        guard (try? stage.resourceValues(forKeys: [.isSymbolicLinkKey]).isSymbolicLink) == false,
              files.fileExists(atPath: stage.appendingPathComponent("previous").path) else { return }
        try? Data().write(to: stage.appendingPathComponent("started"), options: .withoutOverwriting)
    }
}
