import AppKit
import GigaAMLiquidCore

/// One bar per result view. No query or selection is persisted across files.
final class TranscriptFindBar: NSObject, NSTextFieldDelegate {
    private weak var text: TranscriptTextView?
    let row: NSStackView
    let field = NSTextField()
    private let count: NSTextField
    private let previous: NSButton
    private let next: NSButton
    private(set) var find = TranscriptFind(text: "", query: "")

    init(owner: AppController, text: TranscriptTextView, button: NSButton) {
        self.text = text
        count = owner.label("", size: 12, color: Palette.body)
        previous = owner.compactIconButton("chevron.up", hint: "Предыдущее совпадение", identifier: "result.find.previous", size: 26)
        next = owner.compactIconButton("chevron.down", hint: "Следующее совпадение", identifier: "result.find.next", size: 26)
        let done = owner.compactIconButton("xmark", hint: "Закрыть поиск", identifier: "result.find.close", size: 26)
        row = owner.horizontal([field, count, previous, next, done], spacing: 6)
        super.init()
        row.alignment = .centerY
        field.identifier = NSUserInterfaceItemIdentifier("result.find.query")
        field.placeholderString = L10n.text("Поиск по стенограмме")
        field.setAccessibilityLabel(L10n.text("Поиск по стенограмме"))
        field.setContentHuggingPriority(.defaultLow, for: .horizontal)
        field.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        field.cell?.usesSingleLineMode = true
        field.delegate = self
        count.identifier = NSUserInterfaceItemIdentifier("result.find.count")
        count.font = .monospacedDigitSystemFont(ofSize: 12, weight: .regular)
        for control in [button, previous, next, done] { control.target = self }
        button.action = #selector(open)
        button.toolTip = L10n.text("Поиск по стенограмме") + " (⌘F)"
        previous.action = #selector(move(_:))
        next.action = #selector(move(_:))
        done.action = #selector(close)
        refresh()
    }

    @objc func open() {
        row.isHidden = false
        text?.window?.contentView?.layoutSubtreeIfNeeded()
        field.selectText(nil)
    }

    @objc func close() {
        guard !row.isHidden else { return }
        if field.currentEditor() != nil { text?.window?.makeFirstResponder(text) }
        field.stringValue = ""
        row.isHidden = true
        find = TranscriptFind(text: "", query: "")
        refresh()
    }

    func controlTextDidChange(_ notification: Notification) {
        guard let text, !row.isHidden else { return }
        find = TranscriptFind(text: text.string, query: field.stringValue)
        refresh()
    }

    @objc private func move(_ sender: NSButton) {
        find.advance(backwards: sender === previous)
        refresh()
    }

    private func refresh() {
        previous.isEnabled = find.current != nil
        next.isEnabled = previous.isEnabled
        count.stringValue = field.stringValue.isEmpty ? "" : (find.current == nil
            ? L10n.text("Ничего не найдено") : "\(find.index + 1) / \(find.matches.count)")
        text?.needsDisplay = true
        if let hit = find.current { text?.scrollRangeToVisible(hit) }
    }

    func handleKey(_ event: NSEvent) -> Bool {
        let flags = event.modifierFlags.intersection([.command, .shift, .control, .option])
        let key = event.charactersIgnoringModifiers?.lowercased()
        if flags == .command, key == "f" || event.keyCode == 3 {
            open()
            return true
        }
        guard !row.isHidden, (field.currentEditor() as? NSTextView)?.hasMarkedText() != true else { return false }
        if flags.isEmpty, key == "\u{1b}" { close(); return true }
        if flags.isEmpty || flags == .shift, key == "\r" || key == "\u{3}" {
            move(flags.contains(.shift) ? previous : next)
            return true
        }
        return false
    }

    // Plain Return/Escape may go directly to the shared field editor.
    func control(_ control: NSControl, textView: NSTextView, doCommandBy command: Selector) -> Bool {
        if command == #selector(NSResponder.cancelOperation(_:)) { close(); return true }
        if command == #selector(NSResponder.insertNewline(_:)) || command == #selector(NSResponder.insertLineBreak(_:)) {
            move(NSApp.currentEvent?.modifierFlags.contains(.shift) == true ? previous : next)
            return true
        }
        return false
    }

    func drawMatches(in dirtyRect: NSRect) {
        guard let current = find.current, let text, let manager = text.layoutManager,
              let container = text.textContainer else { return }
        let origin = text.textContainerOrigin
        let bounds = dirtyRect.offsetBy(dx: -origin.x, dy: -origin.y)
        let glyphs = manager.glyphRange(forBoundingRect: bounds, in: container)
        guard glyphs.length > 0 else { return }
        let visible = manager.characterRange(forGlyphRange: glyphs, actualGlyphRange: nil)
        NSGraphicsContext.saveGraphicsState()
        defer { NSGraphicsContext.restoreGraphicsState() }
        for hit in find.intersecting(visible) {
            let range = manager.glyphRange(forCharacterRange: hit, actualCharacterRange: nil)
            let color = hit == current ? NSColor.systemOrange.withAlphaComponent(0.7)
                                       : NSColor.systemYellow.withAlphaComponent(0.34)
            manager.enumerateEnclosingRects(forGlyphRange: range,
                                            withinSelectedGlyphRange: NSRange(location: NSNotFound, length: 0),
                                            in: container) { rect, _ in
                color.setFill()
                rect.offsetBy(dx: origin.x, dy: origin.y).fill()
            }
        }
    }
}
