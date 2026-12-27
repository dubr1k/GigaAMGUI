import AVFoundation
import Foundation
import GigaAMLiquidCore

/// Playback lifecycle state exposed to the Result page controls.
enum TranscriptPlaybackState: Equatable {
    case idle
    case loading
    case ready
    case playing
    case paused
    case noAudio(String)
    case failed(String)
}

/// Interface between the Result page UI and the audio player (enables deterministic
/// unit tests without hardware audio dependencies).
protocol TranscriptPlaybackControlling: AnyObject {
    var state: TranscriptPlaybackState { get }
    var positionMs: Int { get }
    var durationMs: Int { get }
    var rate: Float { get }
    var sourceURL: URL? { get }
    var isObserverAttached: Bool { get }
    var onStateChange: ((TranscriptPlaybackState) -> Void)? { get set }
    var onPositionChange: ((Int, Int) -> Void)? { get set }

    func load(url: URL, fallbackDurationMs: Int)
    func loadManifest(_ manifest: LiveRecordingManifest, preferredTrack: String?, fallbackDurationMs: Int)
    func loadNoAudio(message: String, fallbackDurationMs: Int)
    func seekAndPlay(ms: Int)
    func seekAndPlay(ms: Int, preferredTrack: String?)
    func seek(ms: Int)
    func togglePlayPause()
    func pause()
    func stop()
    func setRate(_ newRate: Float)
    func detach()
}

extension TranscriptPlaybackControlling {
    func loadManifest(_ manifest: LiveRecordingManifest, preferredTrack: String?, fallbackDurationMs: Int) {
        if let resolved = manifest.resolve(positionMs: 0, preferredSource: preferredTrack) {
            load(url: URL(fileURLWithPath: resolved.path), fallbackDurationMs: max(fallbackDurationMs, manifest.totalDurationMs(preferredSource: preferredTrack)))
        } else {
            loadNoAudio(message: L10n.text("Звук не сохранялся"), fallbackDurationMs: fallbackDurationMs)
        }
    }

    func loadNoAudio(message: String, fallbackDurationMs: Int) {
        detach()
    }

    func seekAndPlay(ms: Int, preferredTrack: String?) {
        seekAndPlay(ms: ms)
    }
}

/// Short-lived worker round-trip that sends `prepare_playback_audio` to convert
/// unsupported containers to a playable MP4 or WAV without re-running ASR.
/// Before closing the worker, the resulting file is
/// hard-linked (or copied) into a Liquid-owned temporary directory so the file
/// survives worker shutdown and is cleaned up when the player detaches.
final class PlaybackAudioPrepJob {
    enum Outcome {
        case ready(ownedFileURL: URL, cleanupDirectory: URL)
        case failed(String)
    }

    private let sourceURL: URL
    private let preferVideo: Bool
    private let resolveRuntime: PythonRuntime.Provider
    private let onComplete: (Outcome) -> Void
    private let queue = DispatchQueue(label: "GigaAMLiquid.playback-audio", qos: .userInitiated)
    private var worker: WorkerProcess?
    private var finished = false
    private var secrets: [String] = []
    var onLog: ((String) -> Void)?

    init(sourceURL: URL,
         preferVideo: Bool = false,
         runtime: @escaping PythonRuntime.Provider = PythonRuntime.resolveDefault,
         onComplete: @escaping (Outcome) -> Void) {
        self.sourceURL = sourceURL.standardizedFileURL
        self.preferVideo = preferVideo
        self.resolveRuntime = runtime
        self.onComplete = onComplete
    }

    func start() {
        queue.async {
            guard self.worker == nil, !self.finished else { return }
            do { try self.launch() } catch { self.finish(.failed(error.localizedDescription)) }
        }
    }

    func cancel() {
        queue.async {
            guard !self.finished else { return }
            self.finished = true
            self.worker?.closeInput()
            self.worker?.terminateGracefully(after: 1)
        }
    }

    private func launch() throws {
        let runtime = try resolveRuntime()
        secrets = WorkerRedaction.secrets(in: runtime.environment)
        let worker = try WorkerProcess(
            role: .playbackAudio,
            runtime: runtime,
            arguments: runtime.transcriptionArguments,
            environment: runtime.environment,
            queue: queue,
            onLine: { self.consume($0) },
            onStderr: { self.log($0) },
            onStdoutEnd: { self.finish(.failed(L10n.format("%@ закрыл вывод, не ответив.", WorkerRole.playbackAudio.name))) },
            onError: { self.finish(.failed($0)) },
            onExit: { status in
                self.finish(.failed(L10n.format("%@ завершился, не ответив (код %@).", WorkerRole.playbackAudio.name, String(status))))
                self.releaseWorker()
            }
        )
        self.worker = worker
        try worker.send(["type": "prepare_playback_audio", "path": sourceURL.path, "prefer_video": preferVideo])
    }

    private func consume(_ line: Data) {
        guard !finished else { return }
        switch PlaybackAudioDecoder.decode(line) {
        case nil:
            return
        case .text(let text):
            log(text)
        case .unknown(let type):
            log(L10n.format("Пропущено неизвестное событие воркера: %@", type))
        case .invalid:
            finish(.failed(L10n.text("Воркер прислал неверный ответ prepare_playback_audio.")))
        case .event(.ready(_, let playablePath)):
            do {
                let (ownedURL, cleanupDir) = try Self.claimPreparedFile(atPath: playablePath)
                finish(.ready(ownedFileURL: ownedURL, cleanupDirectory: cleanupDir))
            } catch {
                finish(.failed(WorkerRedaction.safeText(error.localizedDescription, secrets: secrets)))
            }
        case .event(.error(let message)):
            finish(.failed(WorkerRedaction.safeText(message ?? L10n.text("Не удалось подготовить звук для воспроизведения."), secrets: secrets)))
        case .event(.log(let text)):
            log(text)
        }
    }

    /// Hard-links (or copies across volumes) the worker's temporary media before the
    /// worker exits and deletes its own temp folder.
    private static func claimPreparedFile(atPath path: String) throws -> (URL, URL) {
        let source = URL(fileURLWithPath: path).standardizedFileURL
        let manager = FileManager.default
        let dir = manager.temporaryDirectory
            .appendingPathComponent("GigaAMLiquid-Playback-\(UUID().uuidString)", isDirectory: true)
        try manager.createDirectory(at: dir, withIntermediateDirectories: true)
        let ext = source.pathExtension.isEmpty ? "wav" : source.pathExtension
        let destination = dir.appendingPathComponent("playback.\(ext)")
        do {
            try manager.linkItem(at: source, to: destination)
        } catch {
            try manager.copyItem(at: source, to: destination)
        }
        return (destination, dir)
    }

    private func log(_ text: String) {
        let line = WorkerRedaction.safeText(text, secrets: secrets).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !line.isEmpty, let onLog else { return }
        DispatchQueue.main.async { onLog(line) }
    }

    private func finish(_ outcome: Outcome) {
        guard !finished else { return }
        finished = true
        worker?.closeInput()
        worker?.terminateGracefully(after: 1)
        DispatchQueue.main.async { self.onComplete(outcome) }
    }

    private func releaseWorker() {
        worker?.close()
        worker = nil
    }
}

/// AVPlayer-backed transcript playback controller.
///
/// Guarantees:
/// - Periodic time observer is always removed on `detach()`, file change, or `deinit`.
/// - A monotonic `loadToken` ignores any late AVPlayer/worker callbacks from an earlier file.
/// - `seekAndPlay(ms:)` starts playback from pause; `seek(ms:)` moves position without forcing play.
/// - Unsupported containers automatically fall back to `prepare_playback_audio` via the worker.
final class TranscriptPlayer: TranscriptPlaybackControlling {
    static let supportedRates: [Float] = [0.75, 1.0, 1.25, 1.5, 2.0]

    typealias FallbackHandler = (_ sourceURL: URL, _ completion: @escaping (PlaybackAudioPrepJob.Outcome) -> Void) -> PlaybackAudioPrepJob?

    private let resolveRuntime: PythonRuntime.Provider
    private let fallbackHandler: FallbackHandler?

    private var player: AVPlayer?
    private var timeObserver: Any?
    private var statusObservation: NSKeyValueObservation?
    private var videoObservation: NSKeyValueObservation?
    private var selectionEndMs: Int?
    var volume: Float = 1 {
        didSet { player?.volume = volume }
    }
    private(set) var hasVideo = false
    var onVideoChange: ((AVPlayer?) -> Void)?
    private var endObserver: NSObjectProtocol?
    private var failObserver: NSObjectProtocol?
    private var fallbackJob: PlaybackAudioPrepJob?
    private var ownedTempDirs: [URL] = []

    private var loadToken: UInt64 = 0
    private var seekToken: UInt64 = 0
    private var pendingSeekMs: Int?
    private var pendingPlayAfterLoad = false
    private enum PlaybackSource { case original, remuxed, audioOnly }
    private var playbackSource = PlaybackSource.original
    private var activeManifest: LiveRecordingManifest?
    private var activeTrackName: String?
    private var activePartPath: String?
    private var activePartIndex = 0
    private var activePartDurationMs = 0

    private(set) var sourceURL: URL?
    private(set) var positionMs = 0
    private(set) var durationMs = 0
    private(set) var rate: Float = 1.0
    private(set) var isObserverAttached = false
    private(set) var state: TranscriptPlaybackState = .idle {
        didSet {
            if state != oldValue {
                onStateChange?(state)
            }
        }
    }

    var onStateChange: ((TranscriptPlaybackState) -> Void)?
    var onPositionChange: ((Int, Int) -> Void)?
    var onLog: ((String) -> Void)?

    init(runtime: @escaping PythonRuntime.Provider = PythonRuntime.resolveDefault,
         fallbackHandler: FallbackHandler? = nil) {
        self.resolveRuntime = runtime
        self.fallbackHandler = fallbackHandler
    }

    deinit {
        fallbackJob?.cancel()
        fallbackJob = nil
        teardownAVPlayer()
        cleanupOwnedTempDirs()
    }

    func load(url: URL, fallbackDurationMs: Int = 0) {
        detach()
        let standardized = url.standardizedFileURL
        sourceURL = standardized
        durationMs = max(0, fallbackDurationMs)
        positionMs = 0
        playbackSource = .original

        guard standardized.isFileURL,
              FileManager.default.isReadableFile(atPath: standardized.path) else {
            state = .failed(L10n.text("Исходный файл недоступен. Текст и экспорт остаются доступны."))
            onPositionChange?(0, durationMs)
            return
        }

        let token = loadToken
        attachAVPlayer(to: standardized, token: token)
        onPositionChange?(0, durationMs)
    }

    func loadManifest(_ manifest: LiveRecordingManifest, preferredTrack: String? = nil, fallbackDurationMs: Int = 0) {
        detach()
        let totalMs = max(0, max(fallbackDurationMs, manifest.totalDurationMs(preferredSource: preferredTrack)))
        guard let trackName = manifest.preferredTrackName(forSource: preferredTrack),
              let track = manifest.tracks[trackName],
              let firstSegment = track.segments.first else {
            loadNoAudio(message: L10n.text("Звук не сохранялся"), fallbackDurationMs: totalMs)
            return
        }
        let firstURL = URL(fileURLWithPath: firstSegment.path).standardizedFileURL
        guard FileManager.default.isReadableFile(atPath: firstURL.path) else {
            durationMs = totalMs
            state = .failed(L10n.text("Исходный файл недоступен. Текст и экспорт остаются доступны."))
            onPositionChange?(0, durationMs)
            return
        }
        activeManifest = manifest
        activeTrackName = trackName
        activePartPath = firstSegment.path
        activePartIndex = 0
        sourceURL = firstURL
        durationMs = totalMs
        positionMs = 0
        playbackSource = .original
        let token = loadToken
        attachAVPlayer(to: firstURL, token: token)
        onPositionChange?(0, durationMs)
    }

    func loadNoAudio(message: String, fallbackDurationMs: Int = 0) {
        detach()
        durationMs = max(0, fallbackDurationMs)
        positionMs = 0
        state = .noAudio(message)
        onPositionChange?(0, durationMs)
    }

    func seekAndPlay(ms: Int) {
        seekAndPlay(ms: ms, preferredTrack: nil)
    }

    /// AVPlayer stops at the actual media boundary, not on the next UI tick.
    /// A pause keeps the bound; a new click or a manual seek clears it.
    func playSelection(_ range: Range<Int>, preferredTrack: String? = nil) {
        guard state == .ready || state == .paused || state == .playing,
              clampMs(range.lowerBound) < clampMs(range.upperBound) else { return }
        pause()
        seekAndPlay(ms: range.lowerBound, preferredTrack: preferredTrack)
        selectionEndMs = clampMs(range.upperBound)
        applySelectionEnd()
    }

    private func applySelectionEnd() {
        guard let item = player?.currentItem else { return }
        guard var localMs = selectionEndMs else {
            if item.forwardPlaybackEndTime.isValid { item.forwardPlaybackEndTime = .invalid }
            return
        }
        if let manifest = activeManifest {
            guard let last = manifest.resolve(positionMs: localMs - 1, preferredSource: activeTrackName),
                  last.path == activePartPath, last.track == activeTrackName else { return }
            localMs = last.offsetMs + 1
        }
        item.forwardPlaybackEndTime = CMTime(value: Int64(localMs), timescale: 1000)
    }

    private func clearSelectionEnd() {
        guard selectionEndMs != nil else { return }
        selectionEndMs = nil
        applySelectionEnd()
    }

    func seekAndPlay(ms: Int, preferredTrack: String?) {
        clearSelectionEnd()
        if case .failed = state { return }
        if case .noAudio = state { return }
        if let manifest = activeManifest {
            seekManifest(manifest, toSessionMs: ms, preferredTrack: preferredTrack, autoPlay: true)
            return
        }
        guard sourceURL != nil else { return }
        let target = clampMs(ms)
        positionMs = target
        onPositionChange?(target, durationMs)

        guard let player, player.currentItem?.status == .readyToPlay else {
            pendingSeekMs = target
            pendingPlayAfterLoad = true
            return
        }

        playAfterSeek(player, localMs: target)
    }

    private func playAfterSeek(_ player: AVPlayer, localMs: Int) {
        // A successful seek can arrive on the main queue after pause or a newer seek.
        seekToken &+= 1
        let request = seekToken
        let time = CMTime(value: Int64(localMs), timescale: 1000)
        player.seek(to: time, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] finished in
            DispatchQueue.main.async {
                guard finished, let self, self.seekToken == request, self.player === player else { return }
                player.playImmediately(atRate: self.rate)
                self.state = .playing
            }
        }
    }

    func seek(ms: Int) {
        clearSelectionEnd()
        if case .failed = state { return }
        seekToken &+= 1
        if case .noAudio = state { return }
        if let manifest = activeManifest {
            seekManifest(manifest, toSessionMs: ms, preferredTrack: activeTrackName, autoPlay: false)
            return
        }
        guard sourceURL != nil else { return }
        let target = clampMs(ms)
        positionMs = target
        onPositionChange?(target, durationMs)

        guard let player, player.currentItem?.status == .readyToPlay else {
            pendingSeekMs = target
            return
        }
        let cmTime = CMTime(value: Int64(target), timescale: 1000)
        player.seek(to: cmTime, toleranceBefore: .zero, toleranceAfter: .zero)
    }

    private func seekManifest(_ manifest: LiveRecordingManifest, toSessionMs ms: Int,
                              preferredTrack: String?, autoPlay: Bool) {
        let targetSession = clampMs(ms)
        guard let resolved = manifest.resolve(positionMs: targetSession, preferredSource: preferredTrack ?? activeTrackName) else {
            pause()
            return
        }
        positionMs = targetSession
        onPositionChange?(targetSession, durationMs)

        if resolved.path == activePartPath, resolved.track == activeTrackName,
           let player, player.currentItem?.status == .readyToPlay {
            if autoPlay {
                playAfterSeek(player, localMs: resolved.offsetMs)
            } else {
                let time = CMTime(value: Int64(resolved.offsetMs), timescale: 1000)
                player.seek(to: time, toleranceBefore: .zero, toleranceAfter: .zero)
            }
            return
        }

        // Switch to another rolled-over segment or track file.
        let partURL = URL(fileURLWithPath: resolved.path).standardizedFileURL
        guard FileManager.default.isReadableFile(atPath: partURL.path) else {
            pause()
            state = .failed(L10n.text("Исходный файл недоступен. Текст и экспорт остаются доступны."))
            return
        }
        loadToken &+= 1
        let token = loadToken
        activeTrackName = resolved.track
        activePartPath = resolved.path
        activePartIndex = resolved.partIndex
        sourceURL = partURL
        playbackSource = .original
        pendingSeekMs = resolved.offsetMs
        pendingPlayAfterLoad = autoPlay
        attachAVPlayer(to: partURL, token: token)
    }

    func togglePlayPause() {
        if state == .playing {
            pause()
            return
        }
        guard sourceURL != nil else { return }
        if case .failed = state { return }
        if case .noAudio = state { return }
        if durationMs > 0 && positionMs >= durationMs {
            seekAndPlay(ms: 0)
            return
        }
        guard let player, player.currentItem?.status == .readyToPlay else {
            pendingPlayAfterLoad = true
            return
        }
        player.playImmediately(atRate: rate)
        state = .playing
    }

    func pause() {
        pendingPlayAfterLoad = false
        seekToken &+= 1
        player?.pause()
        if state == .playing {
            state = .paused
        }
    }

    func stop() {
        clearSelectionEnd()
        pendingPlayAfterLoad = false
        seekToken &+= 1
        pendingSeekMs = nil
        player?.pause()
        player?.seek(to: .zero)
        positionMs = 0
        if state == .playing || state == .paused {
            state = .ready
        }
        onPositionChange?(0, durationMs)
    }

    func setRate(_ newRate: Float) {
        let clamped = max(0.5, min(2.0, newRate))
        rate = clamped
        if state == .playing {
            player?.rate = clamped
        }
    }

    func detach() {
        selectionEndMs = nil
        loadToken &+= 1
        pendingSeekMs = nil
        pendingPlayAfterLoad = false
        playbackSource = .original
        activeManifest = nil
        activeTrackName = nil
        activePartPath = nil
        activePartIndex = 0
        activePartDurationMs = 0
        fallbackJob?.cancel()
        fallbackJob = nil
        teardownAVPlayer()
        cleanupOwnedTempDirs()
        sourceURL = nil
        positionMs = 0
        durationMs = 0
        state = .idle
    }

    /// Formats milliseconds as `MM:SS` or `H:MM:SS`.
    static func formatTime(ms: Int) -> String {
        let totalSeconds = max(0, ms / 1000)
        let hours = totalSeconds / 3600
        let minutes = (totalSeconds % 3600) / 60
        let seconds = totalSeconds % 60
        if hours > 0 {
            return String(format: "%d:%02d:%02d", hours, minutes, seconds)
        }
        return String(format: "%02d:%02d", minutes, seconds)
    }

    // MARK: - AVPlayer lifecycle

    private func attachAVPlayer(to mediaURL: URL, token: UInt64) {
        teardownAVPlayer()

        let asset = AVURLAsset(url: mediaURL)
        let item = AVPlayerItem(asset: asset)
        let avPlayer = AVPlayer(playerItem: item)
        avPlayer.actionAtItemEnd = .pause
        player = avPlayer
        avPlayer.volume = volume
        applySelectionEnd()
        state = .loading

        if activeManifest == nil && playbackSource != .audioOnly {
            videoObservation = item.observe(\.presentationSize, options: [.initial, .new]) { [weak self] item, _ in
                DispatchQueue.main.async { self?.updateVideoTrack(item) }
            }
        }

        statusObservation = item.observe(\.status, options: [.initial, .new]) { [weak self] observedItem, _ in
            DispatchQueue.main.async {
                self?.handleItemStatus(observedItem, token: token)
            }
        }

        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            guard let self, self.loadToken == token, self.player?.currentItem === item else { return }
            if let end = self.selectionEndMs, item.forwardPlaybackEndTime.isValid {
                self.clearSelectionEnd()
                self.positionMs = end
                self.state = .paused
                self.onPositionChange?(end, self.durationMs)
                return
            }
            if let manifest = self.activeManifest,
               let trackName = self.activeTrackName,
               let track = manifest.tracks[trackName],
               self.activePartIndex + 1 < track.segments.count {
                let nextIndex = self.activePartIndex + 1
                let nextSegment = track.segments[nextIndex]
                let nextURL = URL(fileURLWithPath: nextSegment.path).standardizedFileURL
                if FileManager.default.isReadableFile(atPath: nextURL.path) {
                    self.loadToken &+= 1
                    let nextToken = self.loadToken
                    self.activePartIndex = nextIndex
                    self.activePartPath = nextSegment.path
                    self.sourceURL = nextURL
                    self.playbackSource = .original
                    self.pendingSeekMs = 0
                    self.pendingPlayAfterLoad = true
                    self.attachAVPlayer(to: nextURL, token: nextToken)
                    return
                }
            }
            self.positionMs = self.durationMs
            self.state = .paused
            self.onPositionChange?(self.positionMs, self.durationMs)
        }

        failObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemFailedToPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            guard let self, self.loadToken == token else { return }
            self.handlePlaybackFailure(error: item.error, token: token)
        }

        // 40 ms periodic observer (25 Hz): responsive word highlight without excessive redraws.
        let interval = CMTime(value: 40, timescale: 1000)
        timeObserver = avPlayer.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] time in
            guard let self, self.loadToken == token else { return }
            let seconds = CMTimeGetSeconds(time)
            guard seconds.isFinite, seconds >= 0 else { return }
            let localMs = Int((seconds * 1000.0).rounded())
            let reportedMs: Int
            if let manifest = self.activeManifest, let trackName = self.activeTrackName, let partPath = self.activePartPath {
                reportedMs = manifest.sessionPositionMs(track: trackName, partPath: partPath, localOffsetMs: localMs)
            } else {
                reportedMs = localMs
            }
            self.positionMs = reportedMs
            self.onPositionChange?(reportedMs, self.durationMs)
        }
        isObserverAttached = true
    }

    private func updateVideoTrack(_ item: AVPlayerItem) {
        guard let player, player.currentItem === item, item.status == .readyToPlay,
              videoObservation != nil else { return }
        let visible = item.presentationSize.width > 0 && item.presentationSize.height > 0
        guard visible != hasVideo else { return }
        hasVideo = visible
        onVideoChange?(visible ? player : nil)
    }

    private func handleItemStatus(_ item: AVPlayerItem, token: UInt64) {
        guard loadToken == token, player?.currentItem === item else { return }
        switch item.status {
        case .unknown:
            break
        case .readyToPlay:
            updateVideoTrack(item)
            let sec = CMTimeGetSeconds(item.duration)
            if sec.isFinite && sec > 0 {
                let itemDurationMs = Int((sec * 1000.0).rounded())
                if activeManifest != nil {
                    activePartDurationMs = itemDurationMs
                    if durationMs == 0 { durationMs = itemDurationMs }
                } else {
                    durationMs = itemDurationMs
                }
            }
            let seekTarget = pendingSeekMs
            let shouldPlay = pendingPlayAfterLoad
            pendingSeekMs = nil
            pendingPlayAfterLoad = false
            if let player, activeManifest != nil {
                let localMs = max(0, seekTarget ?? 0)
                if shouldPlay {
                    playAfterSeek(player, localMs: localMs)
                } else if seekTarget != nil {
                    let cmTime = CMTime(value: Int64(localMs), timescale: 1000)
                    state = .paused
                    player.seek(to: cmTime, toleranceBefore: .zero, toleranceAfter: .zero)
                } else {
                    state = .ready
                    onPositionChange?(positionMs, durationMs)
                }
            } else if shouldPlay {
                seekAndPlay(ms: seekTarget ?? positionMs)
            } else if let seekTarget {
                state = .paused
                seek(ms: seekTarget)
            } else {
                state = .ready
                onPositionChange?(positionMs, durationMs)
            }
        case .failed:
            handlePlaybackFailure(error: item.error, token: token)
        @unknown default:
            break
        }
    }

    private func handlePlaybackFailure(error: Error?, token: UInt64) {
        guard loadToken == token else { return }
        if playbackSource != .audioOnly, let sourceURL {
            requestFallbackAudio(for: sourceURL, token: token)
            return
        }
        let message = error?.localizedDescription ?? L10n.text("Формат аудио не поддерживается плеером.")
        pendingPlayAfterLoad = false
        pendingSeekMs = nil
        teardownAVPlayer()
        state = .failed(message)
    }

    /// Preserve a compatible video track on the first attempt. If AVPlayer also
    /// rejects the prepared MP4, only request audio; never retry the same source.
    func requestFallbackAudio(for sourceURL: URL, token: UInt64) {
        guard loadToken == token, playbackSource != .audioOnly else { return }
        let preferVideo = activeManifest == nil && playbackSource == .original
        playbackSource = .audioOnly
        teardownAVPlayer()
        state = .loading

        let completion: (PlaybackAudioPrepJob.Outcome) -> Void = { [weak self] outcome in
            guard let self, self.loadToken == token else {
                if case .ready(_, let dir) = outcome {
                    try? FileManager.default.removeItem(at: dir)
                }
                return
            }
            self.fallbackJob = nil
            switch outcome {
            case .ready(let ownedURL, let cleanupDir):
                self.ownedTempDirs.append(cleanupDir)
                if preferVideo && ownedURL.pathExtension.lowercased() == "mp4" { self.playbackSource = .remuxed }
                self.attachAVPlayer(to: ownedURL, token: token)
            case .failed(let message):
                self.pendingPlayAfterLoad = false
                self.pendingSeekMs = nil
                self.state = .failed(message)
            }
        }

        if let fallbackHandler {
            fallbackJob = fallbackHandler(sourceURL, completion)
        } else {
            let job = PlaybackAudioPrepJob(sourceURL: sourceURL, preferVideo: preferVideo, runtime: resolveRuntime, onComplete: completion)
            job.onLog = onLog
            fallbackJob = job
            job.start()
        }
    }

    private func teardownAVPlayer() {
        videoObservation?.invalidate()
        videoObservation = nil
        if hasVideo {
            hasVideo = false
            onVideoChange?(nil)
        }
        if let avPlayer = player {
            avPlayer.pause()
            if let observer = timeObserver {
                avPlayer.removeTimeObserver(observer)
                timeObserver = nil
            }
            avPlayer.replaceCurrentItem(with: nil)
        } else {
            timeObserver = nil
        }
        isObserverAttached = false
        statusObservation?.invalidate()
        statusObservation = nil
        if let endObserver {
            NotificationCenter.default.removeObserver(endObserver)
            self.endObserver = nil
        }
        if let failObserver {
            NotificationCenter.default.removeObserver(failObserver)
            self.failObserver = nil
        }
        player = nil
    }

    private func cleanupOwnedTempDirs() {
        let dirs = ownedTempDirs
        ownedTempDirs.removeAll()
        for dir in dirs {
            try? FileManager.default.removeItem(at: dir)
        }
    }

    private func clampMs(_ ms: Int) -> Int {
        let lower = max(0, ms)
        return durationMs > 0 ? min(lower, durationMs) : lower
    }
}
