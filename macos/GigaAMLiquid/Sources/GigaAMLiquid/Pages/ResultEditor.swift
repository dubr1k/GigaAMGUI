import AppKit
import GigaAMLiquidCore
import UniformTypeIdentifiers

/// A sheet owns its audio session: rebuilding the underlying page must never
/// redirect an open draft to another file or scroll its insertion point.
final class ResultEditor: NSObject, NSTextStorageDelegate {
    let panel: ApplicationWindow
    let text: NSTextView
    private let result: NativeTranscriptionResult
    private let layout: TranscriptDocumentLayout?
    private let player: TranscriptPlaybackControlling
    private let fromCursor: NSButton
    private let pause: NSButton
    private let clock: NSTextField
    private let mode: NSTextField
    private weak var media: TranscriptMediaView?
    private var saved: String
    private var edits: [(range: NSRange, delta: Int)] = []

    init(owner: AppController, result: NativeTranscriptionResult, layout: TranscriptDocumentLayout?,
         player: TranscriptPlaybackControlling = TranscriptPlayer()) {
        self.result = result
        self.layout = layout
        self.player = player
        saved = layout?.text ?? result.transcript
        let size = owner.window.contentLayoutRect.size
        let frame = NSRect(x: 0, y: 0, width: min(900, max(600, size.width - 64)),
                           height: min(700, max(320, size.height - 96)))
        panel = ApplicationWindow(contentRect: frame, styleMask: [.titled, .resizable], backing: .buffered, defer: false)
        panel.appearance = owner.window.appearance
        panel.title = result.displayName
        panel.contentMinSize = NSSize(width: 560, height: 280)
        let scroll = owner.textEditor(saved, key: nil, height: nil)
        text = scroll.documentView as! NSTextView
        text.font = owner.transcriptFont()
        text.allowsUndo = true
        text.identifier = NSUserInterfaceItemIdentifier("result.edit.text")
        text.setAccessibilityLabel(L10n.text("Редактировать стенограмму"))
        fromCursor = owner.button("С курсора", primary: true, height: 32)
        pause = owner.compactIconButton("play.fill", hint: "Воспроизвести", identifier: "result.edit.pause")
        clock = owner.label("", size: 13, color: Palette.body)
        mode = owner.label("", size: 12, color: Palette.muted)
        super.init()
        text.textStorage?.delegate = self
        fromCursor.target = self
        fromCursor.action = #selector(playFromCursor)
        fromCursor.toolTip = L10n.text("Воспроизвести с курсора (⌘↩). Если у слова нет метки, прозвучит вся реплика.")
        pause.target = self
        pause.action = #selector(togglePause)
        panel.keyEquivalentHandler = { [weak self] event in
            guard let self, self.panel.attachedSheet == nil else { return false }
            let flags = event.modifierFlags.intersection([.command, .shift, .control, .option])
            switch (flags, event.charactersIgnoringModifiers) {
            case (.command, "\r"): self.playFromCursor()
            case ([.command, .shift], "\r"): self.togglePause()
            case (.command, "s"): self.saveCopy()
            case (.command, "w"): self.closeEditor()
            default: return false
            }
            return true
        }
        let save = owner.button("Сохранить копию…", height: 32)
        save.target = self
        save.action = #selector(saveCopy)
        save.toolTip = "⌘S"
        let done = owner.button("Готово", height: 32)
        done.target = self
        done.action = #selector(closeEditor)
        done.keyEquivalent = "\u{1b}"
        done.keyEquivalentModifierMask = []
        let title = owner.label("Редактировать стенограмму", size: 17, weight: .medium, color: Palette.ink)
        let header = owner.horizontal([title, owner.flexibleSpace(), save, done], spacing: 10)
        let content: NSView
        var transport: [NSView] = [fromCursor, pause, clock]
        if !result.isPodcast, let concrete = player as? TranscriptPlayer {
            concrete.volume = (owner.resultPlayer as? TranscriptPlayer)?.volume ?? 1
            let viewer = TranscriptMediaView(owner: owner, scroll: scroll, player: concrete)
            viewer.selectedTime = { [weak self] in self?.selectedTime() }
            viewer.preferredTrack = { time in
                guard let id = layout?.timeline.active(positionMs: time)?.segmentId else { return nil }
                return result.segmentSources[id]
            }
            transport.append(viewer.volume)
            media = viewer
            content = viewer
        } else {
            content = scroll
        }
        let controls = owner.horizontal(transport + [owner.flexibleSpace(), mode], spacing: 10)
        controls.alignment = .centerY
        let rows: [NSView] = [header, owner.stretchy(content)] + (result.isPodcast ? [] : [controls])
        let body = owner.vertical(rows, spacing: 12)
        owner.embed(owner.stretchy(body), in: panel.contentView!, inset: 18, fillHeight: true)
        if result.isPodcast {
            fromCursor.isEnabled = false
            pause.isEnabled = false
            return
        }
        player.onStateChange = { [weak self] _ in self?.refresh() }
        player.onPositionChange = { [weak self] _, _ in self?.updateClock() }
        player.setRate(owner.resultPlayer.rate)
        player.loadRecording(result)
        if owner.resultPlayer.positionMs > 0 { player.seek(ms: owner.resultPlayer.positionMs) }
        refresh()
    }

    func focus(_ selection: NSRange?) {
        panel.makeFirstResponder(text)
        if let selection, NSMaxRange(selection) <= (text.textStorage?.length ?? 0) {
            text.setSelectedRange(selection)
            text.scrollRangeToVisible(selection)
        }
    }

    // Capture the character range before AppKit expands it to fix paragraph attributes.
    func textStorage(_ textStorage: NSTextStorage, willProcessEditing mask: NSTextStorageEditActions,
                     range: NSRange, changeInLength delta: Int) {
        guard mask.contains(.editedCharacters) else { return }
        if text.undoManager?.isUndoing == true {
            // AppKit can undo several keystrokes as one replacement. Compose
            // their inverse ranges until they account for the entire undo.
            var restored: NSRange?
            var restoredLength = 0
            for index in edits.indices.reversed() {
                let edit = edits[index]
                let touched = restored.map { NSUnionRange($0, edit.range) } ?? edit.range
                restored = NSRange(location: touched.location, length: touched.length - edit.delta)
                restoredLength -= edit.delta
                if restored == range && restoredLength == delta {
                    edits.removeSubrange(index...)
                    return
                }
            }
        }
        edits.append((range, delta))
    }

    /// Map both boundaries back through edits. New text alone has no timing;
    /// a replacement corresponds to the original words it replaced.
    func selectedTime() -> Range<Int>? {
        let selection = text.selectedRange()
        guard selection.length > 0, selection.location != NSNotFound else { return nil }
        var first = selection.location
        var last = NSMaxRange(selection)
        for edit in edits.reversed() {
            let start = edit.range.location, end = NSMaxRange(edit.range)
            if first >= end { first -= edit.delta }
            else if first > start { first = start }
            if last > start { last = max(end, last) - edit.delta }
        }
        guard first >= 0, last > first else { return nil }
        return layout?.playbackRange(for: NSRange(location: first, length: last - first))
    }

    /// Invert only the edits before the caret. No document diff or search for
    /// repeated words. A replacement has a segment anchor, not a word timestamp.
    func targetAtCursor() -> PlaybackTarget? {
        guard let layout, let length = text.textStorage?.length, length > 0 else { return nil }
        var offset = min(text.selectedRange().location, length - 1)
        var inserted = false
        for edit in edits.reversed() where offset >= edit.range.location {
            if offset < NSMaxRange(edit.range) {
                offset = edit.range.location
                inserted = true
            } else {
                offset -= edit.delta
            }
        }
        let hit = layout.target(atDocumentUtf16: offset)
        if !inserted, let hit, hit.wordIndex != nil { return hit }
        let previous = layout.target(atDocumentUtf16: offset - 1)
        if !inserted, let previous, previous.wordIndex != nil { return previous }
        guard let id = hit?.segmentId ?? previous?.segmentId ?? layout.spans.first(where: {
            $0.textRange.location > offset
        })?.segmentId else { return nil }
        return layout.timeline.target(segmentId: id)
    }

    @objc func playFromCursor() {
        guard fromCursor.isEnabled, let target = targetAtCursor() else { return }
        mode.stringValue = target.wordIndex == nil ? L10n.text("По фрагментам") : ""
        player.seekAndPlay(ms: target.startMs, preferredTrack: result.segmentSources[target.segmentId])
        panel.makeFirstResponder(text)
    }

    @objc func togglePause() {
        guard pause.isEnabled else { return }
        player.togglePlayPause()
        panel.makeFirstResponder(text)
    }

    private func updateClock() {
        media?.updateTransport()
        switch player.state {
        case .ready, .playing, .paused:
            clock.stringValue = "\(TranscriptPlayer.formatTime(ms: player.positionMs)) / \(TranscriptPlayer.formatTime(ms: player.durationMs))"
        case .loading: clock.stringValue = L10n.text("Подготовка аудио…")
        case .noAudio(let message): clock.stringValue = message
        case .failed: clock.stringValue = L10n.text("Исходник недоступен")
        case .idle: clock.stringValue = ""
        }
    }

    private func refresh() {
        media?.refreshSelection()
        let playing = player.state == .playing
        pause.isEnabled = playing || player.state == .paused || player.state == .ready
        fromCursor.isEnabled = pause.isEnabled && layout != nil
        if layout == nil { mode.stringValue = L10n.text("Без меток времени") }
        let title = L10n.text(playing ? "Приостановить" : "Продолжить воспроизведение")
        pause.image = NSImage(systemSymbolName: playing ? "pause.fill" : "play.fill", accessibilityDescription: title)
        pause.toolTip = title + " (⇧⌘↩)"
        pause.setAccessibilityLabel(title)
        updateClock()
    }

    @objc private func saveCopy() {
        player.pause()
        let save = NSSavePanel()
        save.allowedContentTypes = [.plainText]
        save.nameFieldStringValue = result.isPodcast ? "podcast-edited.txt" : result.inputURL.deletingPathExtension().lastPathComponent + "-edited.txt"
        save.beginSheetModal(for: panel) { [weak self] response in
            guard let self, response == .OK, let url = save.url else { return }
            do { try self.writeCopy(to: url) }
            catch { NSAlert(error: error).beginSheetModal(for: self.panel) }
        }
    }

    func writeCopy(to url: URL) throws {
        let path = url.resolvingSymlinksInPath()
        guard !(result.sourceURLs + result.outputFiles.values).contains(where: { $0.resolvingSymlinksInPath() == path }) else {
            throw NSError(domain: NSCocoaErrorDomain, code: NSFileWriteFileExistsError,
                          userInfo: [NSLocalizedDescriptionKey: L10n.text("Для копии выберите другое имя файла.")])
        }
        let value = text.string
        try value.write(to: url, atomically: true, encoding: .utf8)
        saved = value
    }

    @objc func closeEditor() {
        guard panel.attachedSheet == nil else { return }
        player.pause()
        if text.string != saved {
            let alert = NSAlert()
            alert.messageText = L10n.text("Закрыть без сохранения правок?")
            alert.addButton(withTitle: L10n.text("Вернуться к тексту"))
            alert.addButton(withTitle: L10n.text("Не сохранять"))
            alert.beginSheetModal(for: panel) { [weak self] response in
                if response == .alertSecondButtonReturn { self?.finish() }
            }
        } else {
            finish()
        }
    }

    private func finish() {
        media?.detach()
        player.detach()
        panel.sheetParent?.endSheet(panel)
    }
}
