import AppKit
import AVFoundation

final class TranscriptVideoCanvas: NSView {
    private let movie = AVPlayerLayer()
    var player: AVPlayer? {
        get { movie.player }
        set { if movie.player !== newValue { movie.player = newValue } }
    }
    var togglePlayback: (() -> Void)?
    var toggleFullScreen: (() -> Void)?

    init() {
        super.init(frame: .zero)
        identifier = NSUserInterfaceItemIdentifier("result.video.canvas")
        setAccessibilityLabel(L10n.text("Видео"))
        movie.videoGravity = .resizeAspect
        movie.backgroundColor = NSColor.black.cgColor
        movie.cornerRadius = 10
        movie.masksToBounds = true
        layer = movie
        wantsLayer = true
        toolTip = L10n.text("Щелчок — пауза или продолжение, двойной щелчок — на весь экран")
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func mouseDown(with event: NSEvent) {
        NSObject.cancelPreviousPerformRequests(withTarget: self, selector: #selector(singleClick), object: nil)
        if event.clickCount == 2 { toggleFullScreen?() }
        else if event.clickCount == 1 {
            perform(#selector(singleClick), with: nil, afterDelay: NSEvent.doubleClickInterval)
        }
    }

    @objc private func singleClick() {
        if player != nil { togglePlayback?() }
    }
}

/// The detached display drives the same transport as the transcript, including
/// speed and selection boundaries. Closing it only returns the picture inline.
final class TranscriptVideoWindow: NSWindow, NSWindowDelegate {
    private weak var transport: TranscriptPlayer?
    private let canvas = TranscriptVideoCanvas()
    private let play: NSButton
    private let clock: NSTextField
    private let seek: NSSlider
    private let fullScreenOnly: Bool
    var onClose: (() -> Void)?
    var onSeek: (() -> Void)?

    init(owner: AppController, player: TranscriptPlayer, video: AVPlayer, fullScreenOnly: Bool) {
        transport = player
        self.fullScreenOnly = fullScreenOnly
        play = owner.compactIconButton("play.fill", hint: "Воспроизвести", identifier: "result.video.play")
        clock = owner.label("", size: 12, color: Palette.body)
        seek = NSSlider(value: 0, minValue: 0, maxValue: 1, target: nil, action: nil)
        super.init(contentRect: NSRect(x: 0, y: 0, width: 720, height: 456),
                   styleMask: [.titled, .closable, .resizable, .miniaturizable], backing: .buffered, defer: false)
        isReleasedWhenClosed = false
        title = player.sourceURL?.lastPathComponent ?? L10n.text("Видео")
        appearance = owner.window.appearance
        contentMinSize = NSSize(width: 380, height: 206)
        collectionBehavior = .fullScreenPrimary
        delegate = self
        canvas.player = video
        canvas.togglePlayback = { [weak player] in player?.togglePlayPause() }
        canvas.toggleFullScreen = { [weak self] in self?.toggleFullScreen(nil) }
        play.target = self
        play.action = #selector(togglePlay)
        clock.font = .monospacedDigitSystemFont(ofSize: 12, weight: .regular)
        clock.setContentCompressionResistancePriority(.required, for: .horizontal)
        seek.target = self
        seek.action = #selector(scrub)
        seek.isContinuous = true
        seek.setContentHuggingPriority(.defaultLow, for: .horizontal)
        seek.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        seek.setAccessibilityLabel(L10n.text("Позиция воспроизведения"))
        let dock = owner.compactIconButton("arrow.down.right.and.arrow.up.left", hint: "Вернуть видео к стенограмме", identifier: "result.video.dock")
        dock.target = self
        dock.action = #selector(performClose(_:))
        let full = owner.compactIconButton("arrow.up.left.and.arrow.down.right", hint: "На весь экран", identifier: "result.video.zoom")
        full.target = self
        full.action = #selector(toggleFullScreen(_:))
        let bar = owner.horizontal([play, clock, seek, dock, full], spacing: 8)
        bar.alignment = .centerY
        let body = owner.vertical([owner.stretchy(canvas), bar], spacing: 8)
        owner.embed(owner.stretchy(body), in: contentView!, inset: 8, fillHeight: true)
        updateTransport()
    }

    func updateTransport() {
        guard let transport else { return }
        let playing = transport.state == .playing
        let label = L10n.text(playing ? "Приостановить" : "Воспроизвести")
        if label != play.toolTip {
            play.image = NSImage(systemSymbolName: playing ? "pause.fill" : "play.fill", accessibilityDescription: label)
            play.toolTip = label
            play.setAccessibilityLabel(label)
        }
        let time = "\(TranscriptPlayer.formatTime(ms: transport.positionMs)) / \(TranscriptPlayer.formatTime(ms: transport.durationMs))"
        if clock.stringValue != time { clock.stringValue = time }
        if seek.cell?.isHighlighted != true {
            seek.maxValue = Double(max(1, transport.durationMs))
            seek.doubleValue = Double(transport.positionMs)
        }
    }

    @objc private func togglePlay() { transport?.togglePlayPause() }
    @objc private func scrub() {
        onSeek?()
        transport?.seek(ms: Int(seek.doubleValue.rounded()))
    }

    override func performKeyEquivalent(with event: NSEvent) -> Bool {
        if event.modifierFlags.intersection([.command, .option, .control, .shift]).isEmpty {
            switch event.keyCode {
            case 49: togglePlay(); return true
            case 53:
                if styleMask.contains(.fullScreen) { toggleFullScreen(nil) } else { close() }
                return true
            case 123, 124:
                if let transport {
                    onSeek?()
                    transport.seek(ms: transport.positionMs + (event.keyCode == 123 ? -10000 : 10000))
                }
                return true
            default: break
            }
        }
        return super.performKeyEquivalent(with: event)
    }

    func windowDidExitFullScreen(_ notification: Notification) {
        if fullScreenOnly { close() }
    }

    func windowWillClose(_ notification: Notification) {
        canvas.player = nil
        let callback = onClose
        onClose = nil
        callback?()
    }
}
