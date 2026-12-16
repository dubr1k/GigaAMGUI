import Foundation

enum MaintenanceEvent {
    case progress(Int64, Int64, String)
    case result([String: Any])
    case failure(String)
    case cancelled
}

/// Каждая команда работает в своём процессе. Поток распознавания остаётся свободен.
final class MaintenanceJob {
    private let queue = DispatchQueue(label: "GigaAMLiquid.maintenance", qos: .utility)
    private let runtime: PythonRuntime.Provider
    private let fields: [String: Any]
    private let onEvent: (MaintenanceEvent) -> Void
    private var worker: WorkerProcess?
    private var result: MaintenanceEvent?
    private var finished = false
    let command: String

    init(_ command: String, fields: [String: Any] = [:],
         runtime: @escaping PythonRuntime.Provider = PythonRuntime.resolveDefault,
         onEvent: @escaping (MaintenanceEvent) -> Void) {
        self.command = command
        self.fields = fields
        self.runtime = runtime
        self.onEvent = onEvent
    }

    func start() {
        queue.async {
            guard self.worker == nil, !self.finished else { return }
            do {
                let runtime = try self.runtime()
                self.worker = try WorkerProcess(
                    role: .maintenance, runtime: runtime, arguments: runtime.maintenanceArguments,
                    environment: runtime.maintenanceEnvironment(for: self.command), queue: self.queue, onLine: { self.consume($0) },
                    onStderr: { _ in }, onStdoutEnd: {}, onError: { self.result = .failure($0) },
                    onExit: { status in
                        if let result = self.result, case .failure = result { self.complete(result) }
                        else if status == 0, let result = self.result { self.complete(result) }
                        else { self.complete(.failure(L10n.text("Воркер не вернул результат."))) }
                    })
                var request = self.fields
                request["command"] = self.command
                try self.worker?.send(request)
                self.worker?.closeInput()
            } catch {
                self.worker?.kill()
                self.complete(.failure(error.localizedDescription))
            }
        }
    }

    func cancel() {
        guard command != "update_install" else { return }
        queue.sync {
            self.worker?.kill()
            self.complete(.cancelled)
        }
    }

    private func consume(_ data: Data) {
        guard !finished, result == nil, let event = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else { return }
        switch event["type"] as? String {
        case "progress":
            let done = event["done"] as? Int64 ?? 0, total = event["total"] as? Int64 ?? 0
            let detail = event["detail"] as? String ?? ""
            DispatchQueue.main.async { self.onEvent(.progress(done, total, detail)) }
        case "result":
            if let data = event["data"] as? [String: Any] { result = .result(data) }
        case "error":
            if let message = event["message"] as? String {
                let parts = message.components(separatedBy: " / ")
                result = .failure(parts.count == 2 ? parts[L10n.isEnglish ? 1 : 0] : message)
            }
        default: break
        }
    }

    private func complete(_ event: MaintenanceEvent) {
        guard !finished else { return }
        finished = true
        worker?.close()
        worker = nil
        DispatchQueue.main.async { self.onEvent(event) }
    }
}
