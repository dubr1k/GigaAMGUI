import AppKit
import AVFoundation
import UniformTypeIdentifiers

/// The text view is never removed or re-created. Only the rendering layer moves;
/// the AVPlayer, its clock and the editor's undo/selection state stay in place.
final class TranscriptMediaView: NSView, NSSplitViewDelegate {
    private let defaults: UserDefaults
    private weak var owner: AppController?
    private weak var player: TranscriptPlayer?
    private weak var videoPlayer: AVPlayer?
    private let scroll: NSScrollView
    private let split = NSSplitView()
    private let canvas = TranscriptVideoCanvas()
    private let toolbar = NSStackView()
    private let mode = PillSelector(labels: ["Видео", "Только аудио"], target: nil, action: nil, compact: true)
    private let popOut: NSButton
    private let fullscreen: NSButton
    private let excerpt: NSButton
    private let save: NSButton
    private let hint: NSTextField
    let volume: NSButton
    private var volumePopover: NSPopover?
    private var selectionObserver: NSObjectProtocol?
    private(set) var separate: TranscriptVideoWindow?
    private var sideFraction: CGFloat = 0.43
    private var topFraction: CGFloat = 0.44
    private var selection: Range<Int>?
    private var exportJob: TranscriptClipExport?
    private static let preferenceKey = "playback.videoAudioOnly"
    var selectedTime: (() -> Range<Int>?)?
    var onSeek: (() -> Void)?
    var onVideoAvailabilityChange: (() -> Void)?
    var preferredTrack: ((Int) -> String?)?

    init(owner: AppController, scroll: NSScrollView, player: TranscriptPlayer) {
        self.owner = owner
        self.scroll = scroll
        defaults = owner.defaults
        self.player = player
        popOut = owner.compactIconButton("macwindow.on.rectangle", hint: "Открыть видео в отдельном окне", identifier: "result.video.detach")
        fullscreen = owner.compactIconButton("arrow.up.left.and.arrow.down.right", hint: "На весь экран", identifier: "result.video.fullscreen")
        volume = owner.compactIconButton("speaker.wave.2.fill", hint: "Громкость", identifier: "result.playback.volume", size: 28)
        excerpt = owner.button("Выделение", height: 28)
        save = owner.button("MP4…", height: 28)
        hint = owner.label("", size: 11, color: Palette.muted)
        super.init(frame: .zero)
        identifier = NSUserInterfaceItemIdentifier("result.media")
        autoresizesSubviews = false
        split.identifier = NSUserInterfaceItemIdentifier("result.video.split")
        split.dividerStyle = .thick
        split.addSubview(scroll)
        split.delegate = self
        addSubview(split)
        toolbar.orientation = .horizontal
        toolbar.alignment = .centerY
        toolbar.spacing = 6
        toolbar.detachesHiddenViews = true
        toolbar.identifier = NSUserInterfaceItemIdentifier("result.video.controls")
        mode.identifier = NSUserInterfaceItemIdentifier("result.video.mode")
        mode.setAccessibilityLabel(L10n.text("Режим просмотра"))
        mode.heightAnchor.constraint(equalToConstant: 30).isActive = true
        mode.target = self
        mode.action = #selector(videoModeChanged(_:))
        popOut.target = self
        popOut.action = #selector(toggleSeparate)
        fullscreen.target = self
        fullscreen.action = #selector(toggleFullScreen)
        volume.target = self
        volume.action = #selector(showVolume)
        configure(excerpt, symbol: "play.fill", label: "Воспроизвести выделение", id: "result.selection.play", action: #selector(playSelection))
        configure(save, symbol: "square.and.arrow.down", label: "Сохранить выделение в MP4…", id: "result.selection.save", action: #selector(saveSelection))
        hint.alignment = .right
        hint.setContentHuggingPriority(.defaultLow, for: .horizontal)
        hint.setContentCompressionResistancePriority(NSLayoutConstraint.Priority(1), for: .horizontal)
        for control in [mode, popOut, fullscreen, owner.flexibleSpace(), hint, excerpt, save] as [NSView] {
            control.translatesAutoresizingMaskIntoConstraints = false
            toolbar.addArrangedSubview(control)
        }
        addSubview(toolbar)
        canvas.togglePlayback = { [weak player] in player?.togglePlayPause() }
        canvas.toggleFullScreen = { [weak self] in self?.toggleFullScreen() }
        player.onVideoChange = { [weak self] av in
            self?.videoPlayer = av
            self?.onVideoAvailabilityChange?()
            self?.refreshMode()
        }
        selectionObserver = NotificationCenter.default.addObserver(
            forName: NSTextView.didChangeSelectionNotification, object: scroll.documentView, queue: .main
        ) { [weak self] _ in self?.refreshSelection() }
        refreshMode()
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    deinit {
        if let selectionObserver { NotificationCenter.default.removeObserver(selectionObserver) }
    }

    func detach() {
        player?.onVideoChange = nil
        exportJob?.cancel()
        volumePopover?.close()
        videoPlayer = nil
        closeSeparate()
        canvas.player = nil
        split.delegate = nil
    }

    private func configure(_ button: NSButton, symbol: String, label: String, id: String, action: Selector) {
        (button as? PaddedButton)?.horizontalPadding = 18
        button.font = .systemFont(ofSize: 12, weight: .medium)
        button.image = NSImage(systemSymbolName: symbol, accessibilityDescription: nil)
        button.imagePosition = .imageLeft
        button.imageHugsTitle = true
        button.identifier = NSUserInterfaceItemIdentifier(id)
        button.setAccessibilityLabel(L10n.text(label))
        button.toolTip = L10n.text(label)
        button.target = self
        button.action = action
    }

    override var isFlipped: Bool { true }
    override func layout() {
        super.layout()
        let barHeight: CGFloat = toolbar.isHidden ? 0 : 38
        let below = videoPlayer == nil
        let playStyle: NSControl.ImagePosition = bounds.width < 530 ? .imageOnly : .imageLeft
        let saveStyle: NSControl.ImagePosition = bounds.width < 410 ? .imageOnly : .imageLeft
        if excerpt.imagePosition != playStyle { excerpt.imagePosition = playStyle }
        if save.imagePosition != saveStyle { save.imagePosition = saveStyle }
        updateHint()
        toolbar.frame = NSRect(x: 0, y: below ? max(0, bounds.height - 30) : 0, width: bounds.width, height: 30)
        let frame = NSRect(x: 0, y: below ? 0 : barHeight, width: bounds.width, height: max(0, bounds.height - barHeight))
        let sideBySide = bounds.width >= 660 || (bounds.width >= 520 && frame.height < 210)
        if split.isVertical != sideBySide { split.isVertical = sideBySide }
        if split.frame != frame { split.frame = frame }
        arrangePanes()
    }

    private func arrangePanes() {
        // TextKit can shrink a short document towards the bottom before the
        // scroll view gets its first frame. Keep document and clip coordinates
        // aligned even when replacing a stacked preview with full-height text.
        defer {
            if let text = scroll.documentView as? NSTextView, text.frame.origin != .zero {
                let origin = scroll.documentVisibleRect.origin
                text.setFrameOrigin(.zero)
                scroll.contentView.scroll(to: NSPoint(x: 0, y: max(0, origin.y)))
                scroll.reflectScrolledClipView(scroll.contentView)
            }
        }
        let bounds = split.bounds
        guard canvas.superview === split else {
            if scroll.frame != bounds { scroll.frame = bounds }
            return
        }
        let side = split.isVertical
        let available = max(0, (side ? bounds.width : bounds.height) - split.dividerThickness)
        let preferred = available * (side ? sideFraction : topFraction)
        let cut = min(max(0, available - (side ? 290 : 90)), max(side ? 210 : 76, preferred.rounded()))
        let offset = cut + split.dividerThickness
        let movie = side ? NSRect(x: 0, y: 0, width: cut, height: bounds.height)
                         : NSRect(x: 0, y: 0, width: bounds.width, height: cut)
        let reading = side ? NSRect(x: offset, y: 0, width: available - cut, height: bounds.height)
                           : NSRect(x: 0, y: offset, width: bounds.width, height: available - cut)
        if canvas.frame != movie { canvas.frame = movie }
        if scroll.frame != reading { scroll.frame = reading }
    }

    func splitView(_ splitView: NSSplitView, resizeSubviewsWithOldSize oldSize: NSSize) { arrangePanes() }

    func splitView(_ splitView: NSSplitView, constrainSplitPosition proposed: CGFloat, ofSubviewAt index: Int) -> CGFloat {
        let side = splitView.isVertical
        let full = max(1, (side ? splitView.bounds.width : splitView.bounds.height) - splitView.dividerThickness)
        let cut = min(max(0, full - (side ? 290 : 90)), max(side ? 210 : 76, proposed))
        if side { sideFraction = cut / full } else { topFraction = cut / full }
        return cut
    }

    @objc private func videoModeChanged(_ sender: PillSelector) {
        guard videoPlayer != nil else { return }
        defaults.set(sender.selectedSegment == 1, forKey: Self.preferenceKey)
        refreshMode()
    }

    func refreshMode() {
        let show = videoPlayer != nil && !defaults.bool(forKey: Self.preferenceKey)
        if !show { separate?.close() }
        mode.selectedSegment = show ? 0 : 1
        mode.isHidden = videoPlayer == nil
        save.isHidden = videoPlayer == nil
        popOut.isHidden = !show
        fullscreen.isHidden = !show
        let embedded = show && separate == nil
        let top = (scroll.documentView as? NSTextView).flatMap { owner?.topVisibleCharacterIndex(in: $0) }
        if embedded && canvas.superview !== split {
            split.addSubview(canvas, positioned: .below, relativeTo: scroll)
        } else if !embedded && canvas.superview === split {
            canvas.removeFromSuperview()
        }
        canvas.player = embedded ? videoPlayer : nil
        refreshSelection()
        needsLayout = true
        layoutSubtreeIfNeeded()
        if let text = scroll.documentView as? NSTextView, let top,
           let manager = text.layoutManager, let container = text.textContainer,
           top < (text.textStorage?.length ?? 0) {
            manager.ensureLayout(for: container)
            let glyph = manager.glyphIndexForCharacter(at: top)
            let line = manager.lineFragmentRect(forGlyphAt: glyph, effectiveRange: nil)
            scroll.contentView.scroll(to: NSPoint(x: 0, y: top == 0 ? 0 : line.minY + text.textContainerOrigin.y))
            scroll.reflectScrolledClipView(scroll.contentView)
        }
    }

    func refreshSelection() {
        let playable = player?.state == .ready || player?.state == .playing || player?.state == .paused
        volume.isEnabled = playable
        selection = playable ? selectedTime?() : nil
        excerpt.isEnabled = selection != nil
        save.isEnabled = selection != nil && exportJob == nil
        toolbar.isHidden = videoPlayer == nil && selection == nil
        needsLayout = true
    }

    private func updateHint() {
        let detail: String
        let short: String
        if let selection {
            detail = "\(Self.time(selection.lowerBound)) – \(Self.time(selection.upperBound))"
            short = L10n.format("%@ с", String(format: "%.3f", Double(selection.count) / 1000))
        } else {
            detail = L10n.text("Выделите текст для фрагмента")
            short = L10n.text("Выделите текст")
        }
        let value = bounds.width >= 635 ? detail : (bounds.width >= 480 ? short : "")
        if hint.stringValue != value { hint.stringValue = value }
        if hint.toolTip != detail { hint.toolTip = detail }
    }

    private static func time(_ ms: Int) -> String {
        TranscriptPlayer.formatTime(ms: ms) + String(format: ".%03d", ms % 1000)
    }

    @objc private func playSelection() {
        guard let selection else { return }
        onSeek?()
        player?.playSelection(selection, preferredTrack: preferredTrack?(selection.lowerBound))
    }

    @objc private func saveSelection() {
        guard let window, window.attachedSheet == nil, let selection, let source = player?.sourceURL,
              let asset = videoPlayer?.currentItem?.asset, exportJob == nil else { return }
        let panel = NSSavePanel()
        panel.allowedContentTypes = [.mpeg4Movie]
        panel.nameFieldStringValue = source.deletingPathExtension().lastPathComponent + "-\(selection.lowerBound)-\(selection.upperBound).mp4"
        panel.beginSheetModal(for: window) { [weak self] response in
            guard let self, self.videoPlayer != nil, response == .OK, let url = panel.url else { return }
            do {
                let export = try TranscriptClipExport(asset: asset, source: source, destination: url, range: selection)
                self.exportJob = export
                self.refreshSelection()
                export.present(in: window) { [weak self] in
                    self?.exportJob = nil
                    self?.refreshSelection()
                }
            } catch { NSAlert(error: error).beginSheetModal(for: window) }
        }
    }

    @objc private func showVolume() {
        guard let player else { return }
        let slider = NSSlider(value: Double(player.volume), minValue: 0, maxValue: 1, target: self, action: #selector(changeVolume(_:)))
        slider.frame = NSRect(x: 12, y: 9, width: 140, height: 24)
        slider.isContinuous = true
        slider.setAccessibilityLabel(L10n.text("Громкость"))
        let panel = NSViewController()
        panel.view = NSView(frame: NSRect(x: 0, y: 0, width: 164, height: 42))
        panel.view.addSubview(slider)
        let popover = NSPopover()
        popover.behavior = .transient
        popover.contentViewController = panel
        volumePopover = popover
        popover.show(relativeTo: volume.bounds, of: volume, preferredEdge: .maxY)
    }

    @objc private func changeVolume(_ sender: NSSlider) {
        player?.volume = sender.floatValue
        volume.image = NSImage(systemSymbolName: sender.floatValue == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill", accessibilityDescription: nil)
    }

    @objc private func toggleSeparate() {
        if separate != nil { closeSeparate() } else { presentWindow(fullscreen: false) }
    }

    @objc private func toggleFullScreen() {
        if let separate { separate.toggleFullScreen(nil) } else { presentWindow(fullscreen: true) }
    }

    func closeSeparate() { separate?.close() }
    func updateTransport() { separate?.updateTransport() }

    private func presentWindow(fullscreen: Bool) {
        guard let owner, let videoPlayer, let player else { return }
        let window = TranscriptVideoWindow(owner: owner, player: player, video: videoPlayer, fullScreenOnly: fullscreen)
        window.onSeek = onSeek
        window.onClose = { [weak self] in
            guard let self else { return }
            self.separate = nil
            self.updatePopOutButton()
            self.refreshMode()
        }
        separate = window
        updatePopOutButton()
        refreshMode()
        window.center()
        window.makeKeyAndOrderFront(nil)
        if fullscreen { window.toggleFullScreen(nil) }
    }

    private func updatePopOutButton() {
        let label = L10n.text(separate == nil ? "Открыть видео в отдельном окне" : "Вернуть видео к стенограмме")
        popOut.image = NSImage(systemSymbolName: separate == nil ? "macwindow.on.rectangle" : "arrow.down.right.and.arrow.up.left", accessibilityDescription: label)
        popOut.toolTip = label
        popOut.setAccessibilityLabel(label)
    }
}
