import AppKit
import AVFoundation

/// Export to a sibling file so failure or cancellation cannot truncate an
/// existing destination. No recognition job or intermediate transcript is used.
final class TranscriptClipExport {
    private let session: AVAssetExportSession
    private let destination: URL
    private let temporary: URL
    private var task: Task<Void, Never>?

    init(asset: AVAsset, source: URL, destination: URL, range: Range<Int>) throws {
        let identity: Set<URLResourceKey> = [.fileResourceIdentifierKey]
        let original = try source.resourceValues(forKeys: identity).fileResourceIdentifier
        let target = try? destination.resourceValues(forKeys: identity).fileResourceIdentifier
        guard source.resolvingSymlinksInPath() != destination.resolvingSymlinksInPath(),
              !(original?.isEqual(target) ?? false) else {
            throw Self.failure("Для копии выберите другое имя файла.")
        }
        guard destination.pathExtension.lowercased() == "mp4", range.lowerBound >= 0, !range.isEmpty,
              let session = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetHighestQuality),
              session.supportedFileTypes.contains(.mp4) else {
            throw Self.failure("Не удалось подготовить видео для экспорта в MP4.")
        }
        self.session = session
        self.destination = destination
        temporary = destination.deletingLastPathComponent().appendingPathComponent(".gigaam-\(UUID().uuidString).mp4")
        session.shouldOptimizeForNetworkUse = true
        session.timeRange = CMTimeRange(start: CMTime(value: Int64(range.lowerBound), timescale: 1000),
                                        end: CMTime(value: Int64(range.upperBound), timescale: 1000))
    }

    private static func failure(_ text: String) -> NSError {
        NSError(domain: NSCocoaErrorDomain, code: NSFileWriteUnknownError,
                userInfo: [NSLocalizedDescriptionKey: L10n.text(text)])
    }

    func cancel() {
        task?.cancel()
        if #unavailable(macOS 15) { session.cancelExport() }
    }

    func start(completion: @escaping (Result<URL, Error>) -> Void) {
        task = Task { @MainActor in
            defer {
                self.task = nil
                try? FileManager.default.removeItem(at: self.temporary)
            }
            do {
                try Task.checkCancellation()
                if #available(macOS 15, *) {
                    try await self.session.export(to: self.temporary, as: .mp4)
                } else {
                    self.session.outputURL = self.temporary
                    self.session.outputFileType = .mp4
                    await self.session.export()
                    guard self.session.status == .completed else {
                        throw self.session.error ?? Self.failure("Не удалось сохранить фрагмент видео.")
                    }
                }
                try Task.checkCancellation()
                let files = FileManager.default
                if files.fileExists(atPath: self.destination.path) {
                    _ = try files.replaceItemAt(self.destination, withItemAt: self.temporary)
                } else {
                    try files.moveItem(at: self.temporary, to: self.destination)
                }
                completion(.success(self.destination))
            } catch {
                completion(.failure(Task.isCancelled ? CancellationError() : error))
            }
        }
    }

    @MainActor func present(in window: NSWindow, finished: @escaping () -> Void) {
        let progress = NSAlert()
        progress.messageText = L10n.text("Сохраняю фрагмент видео…")
        progress.informativeText = destination.lastPathComponent
        progress.addButton(withTitle: L10n.text("Прервать экспорт"))
        let indicator = NSProgressIndicator(frame: NSRect(x: 0, y: 0, width: 260, height: 12))
        indicator.isIndeterminate = true
        progress.accessoryView = indicator
        indicator.startAnimation(nil)
        progress.beginSheetModal(for: window) { response in
            if response == .alertFirstButtonReturn { self.cancel() }
        }
        start { result in
            indicator.stopAnimation(nil)
            if progress.window.sheetParent === window { window.endSheet(progress.window, returnCode: .OK) }
            finished()
            if case .failure(let error) = result, !(error is CancellationError) {
                NSAlert(error: error).beginSheetModal(for: window)
            }
        }
    }
}
