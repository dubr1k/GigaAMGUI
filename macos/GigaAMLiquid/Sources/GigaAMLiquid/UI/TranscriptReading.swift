import AppKit
import GigaAMLiquidCore

/// Transcript text scaling (`transcript_scale_percent`) and reading-view helpers
/// shared by Result and Live pages. Scale updates run in place without rebuilding
/// the page and preserve the currently visible paragraph / scroll position.
extension AppController {
    var transcriptScalePercent: Int {
        TranscriptScale.load(from: defaults)
    }

    func transcriptFont() -> NSFont {
        let size = TranscriptScale.pointSize(baseSystemSize: Double(NSFont.systemFontSize),
                                             percent: transcriptScalePercent)
        return NSFont.systemFont(ofSize: CGFloat(size))
    }

    @discardableResult
    func setTranscriptScalePercent(_ percent: Int) -> Int {
        let saved = TranscriptScale.save(percent, to: defaults)
        applyTranscriptScaleInPlace()
        return saved
    }

    @discardableResult
    func resetTranscriptScaleValue() -> Int {
        let saved = TranscriptScale.reset(in: defaults)
        applyTranscriptScaleInPlace()
        return saved
    }

    /// Updates transcript font attributes in place in Result and Live views,
    /// leaving exports, chrome, and the view hierarchy untouched.
    func applyTranscriptScaleInPlace() {
        applyTranscriptFont(to: resultTranscript, preserveScroll: true)
        applyTranscriptFont(to: liveTranscriptView, preserveScroll: true)
        refreshTranscriptScaleButtons()
    }

    func refreshTranscriptScaleButtons() {
        let percent = transcriptScalePercent
        let tip = L10n.format("Размер текста · %@%%", String(percent))
        let value = "\(percent)%"
        for button in [resultScaleButton, liveScaleButton].compactMap({ $0 }) {
            button.toolTip = tip
            button.setAccessibilityValue(value)
        }
    }

    func applyTranscriptFont(to textView: NSTextView?, preserveScroll: Bool) {
        guard let textView,
              let storage = textView.textStorage,
              let layoutManager = textView.layoutManager,
              let textContainer = textView.textContainer else { return }

        let font = transcriptFont()
        let scrollView = textView.enclosingScrollView
        var anchor: (charIndex: Int, intraLineFraction: CGFloat)? = nil
        var wasAtTop = true

        if preserveScroll, let scrollView, storage.length > 0 {
            let clipWidth = scrollView.contentSize.width
            if clipWidth > 0, abs(textView.frame.width - clipWidth) > 0.5 {
                textView.setFrameSize(NSSize(width: clipWidth, height: textView.frame.height))
            }
            layoutManager.ensureLayout(for: textContainer)
            let visibleRect = scrollView.documentVisibleRect
            let originY = textView.textContainerOrigin.y
            if visibleRect.minY > originY + 0.5, layoutManager.numberOfGlyphs > 0 {
                wasAtTop = false
                let containerY = visibleRect.minY - originY
                let probeY = containerY + 1.0
                let glyphIndex = layoutManager.glyphIndex(for: NSPoint(x: 0, y: probeY), in: textContainer)
                let clampedGlyph = min(glyphIndex, layoutManager.numberOfGlyphs - 1)
                let charIndex = min(layoutManager.characterIndexForGlyph(at: clampedGlyph), storage.length - 1)
                let lineRect = layoutManager.lineFragmentRect(forGlyphAt: clampedGlyph, effectiveRange: nil)
                let fraction: CGFloat = lineRect.height > 0
                    ? max(0, min(1, (containerY - lineRect.minY) / lineRect.height))
                    : 0
                anchor = (charIndex, fraction)
            }
        }

        let savedSelection = textView.selectedRanges
        storage.beginEditing()
        if storage.length > 0 {
            storage.addAttribute(.font, value: font, range: NSRange(location: 0, length: storage.length))
        }
        storage.endEditing()
        textView.font = font
        var typing = textView.typingAttributes
        typing[.font] = font
        if typing[.foregroundColor] == nil { typing[.foregroundColor] = Palette.ink }
        textView.typingAttributes = typing
        textView.selectedRanges = savedSelection

        guard preserveScroll, let scrollView else { return }
        let clipSize = scrollView.contentSize
        let targetWidth = clipSize.width > 0 ? clipSize.width : textView.frame.width
        if targetWidth > 0, abs(textView.frame.width - targetWidth) > 0.5 {
            textView.setFrameSize(NSSize(width: targetWidth, height: textView.frame.height))
        }
        layoutManager.ensureLayout(for: textContainer)
        let usedHeight = ceil(layoutManager.usedRect(for: textContainer).height + textView.textContainerInset.height * 2)
        let targetHeight = max(clipSize.height, usedHeight)
        if abs(textView.frame.height - targetHeight) > 0.5 {
            textView.setFrameSize(NSSize(width: targetWidth, height: targetHeight))
        }
        if wasAtTop {
            scrollView.contentView.scroll(to: .zero)
            scrollView.reflectScrolledClipView(scrollView.contentView)
        } else if let anchor, layoutManager.numberOfGlyphs > 0 {
            let newGlyph = min(layoutManager.glyphIndexForCharacter(at: anchor.charIndex), layoutManager.numberOfGlyphs - 1)
            let newLineRect = layoutManager.lineFragmentRect(forGlyphAt: newGlyph, effectiveRange: nil)
            let targetY = textView.textContainerOrigin.y + newLineRect.minY + anchor.intraLineFraction * newLineRect.height
            let maxScrollY = max(0, textView.frame.height - scrollView.contentView.bounds.height)
            let clampedY = max(0, min(maxScrollY, targetY))
            scrollView.contentView.scroll(to: NSPoint(x: 0, y: clampedY))
            scrollView.reflectScrolledClipView(scrollView.contentView)
        }
    }

    /// Character index at the top of the visible transcript viewport.
    func topVisibleCharacterIndex(in textView: NSTextView) -> Int? {
        guard let storage = textView.textStorage, storage.length > 0,
              let layoutManager = textView.layoutManager,
              let textContainer = textView.textContainer,
              let scrollView = textView.enclosingScrollView else { return nil }
        layoutManager.ensureLayout(for: textContainer)
        guard layoutManager.numberOfGlyphs > 0 else { return nil }
        let visibleRect = scrollView.documentVisibleRect
        let originY = textView.textContainerOrigin.y
        if visibleRect.minY <= originY + 0.5 { return 0 }
        let probeY = visibleRect.minY - originY + 1.0
        let glyph = min(layoutManager.glyphIndex(for: NSPoint(x: 0, y: probeY), in: textContainer),
                        layoutManager.numberOfGlyphs - 1)
        return min(layoutManager.characterIndexForGlyph(at: glyph), storage.length - 1)
    }

    /// 0-based paragraph index (separated by `\n`) currently anchored at the top of the viewport.
    func topVisibleParagraphIndex(in textView: NSTextView) -> Int? {
        guard let charIndex = topVisibleCharacterIndex(in: textView) else { return nil }
        let prefix = (textView.string as NSString).substring(to: charIndex)
        return prefix.reduce(0) { $0 + ($1 == "\n" ? 1 : 0) }
    }

    func transcriptScaleButton(identifier: String) -> NSButton {
        let control = PaddedButton(title: L10n.text("Аа"), target: self, action: #selector(showTranscriptScaleMenu(_:)))
        control.horizontalPadding = 16
        control.font = NSFont.systemFont(ofSize: 13, weight: .medium)
        control.contentTintColor = Palette.ink
        control.isBordered = false
        control.bezelStyle = .regularSquare
        control.wantsLayer = true
        control.layer?.cornerRadius = 15
        control.layer?.backgroundColor = NSColor.white.withAlphaComponent(Palette.isDark ? 0.06 : 0.42).cgColor
        control.layer?.borderWidth = 0.5
        control.layer?.borderColor = Palette.line.cgColor
        control.identifier = NSUserInterfaceItemIdentifier(identifier)
        control.setAccessibilityLabel(L10n.text("Размер текста"))
        control.setAccessibilityValue("\(transcriptScalePercent)%")
        control.toolTip = L10n.format("Размер текста · %@%%", String(transcriptScalePercent))
        control.heightAnchor.constraint(equalToConstant: 30).isActive = true
        control.setContentHuggingPriority(.required, for: .horizontal)
        control.setContentCompressionResistancePriority(.required, for: .horizontal)
        return control
    }

    func compactIconButton(_ name: String, hint: String, identifier: String, action: Selector? = nil, size: CGFloat = 30) -> NSButton {
        let control = CircularIconButton(
            image: NSImage(systemSymbolName: name, accessibilityDescription: L10n.text(hint)) ?? NSImage(),
            target: self,
            action: action
        )
        control.isBordered = false
        control.identifier = NSUserInterfaceItemIdentifier(identifier)
        control.setAccessibilityLabel(L10n.text(hint))
        control.toolTip = L10n.text(hint)
        control.contentTintColor = Palette.ink
        control.imageScaling = .scaleProportionallyDown
        control.widthAnchor.constraint(equalToConstant: size).isActive = true
        control.heightAnchor.constraint(equalToConstant: size).isActive = true
        control.setContentHuggingPriority(.required, for: .horizontal)
        control.setContentCompressionResistancePriority(.required, for: .horizontal)
        return control
    }

    func makeTranscriptScaleMenu() -> NSMenu {
        let menu = NSMenu(title: L10n.text("Размер текста"))
        let current = transcriptScalePercent
        for step in TranscriptScale.allowedSteps {
            let item = NSMenuItem(title: "\(step)%", action: #selector(selectTranscriptScale(_:)), keyEquivalent: "")
            item.tag = step
            item.target = self
            item.state = step == current ? .on : .off
            menu.addItem(item)
        }
        menu.addItem(.separator())
        let reset = NSMenuItem(title: L10n.text("Сбросить (100%)"), action: #selector(resetTranscriptScale(_:)), keyEquivalent: "")
        reset.tag = TranscriptScale.defaultPercent
        reset.target = self
        menu.addItem(reset)
        return menu
    }

    @objc func showTranscriptScaleMenu(_ sender: NSButton) {
        let menu = makeTranscriptScaleMenu()
        menu.popUp(positioning: nil, at: NSPoint(x: 0, y: sender.bounds.height + 4), in: sender)
    }

    @objc func selectTranscriptScale(_ sender: NSMenuItem) {
        setTranscriptScalePercent(sender.tag)
    }

    @objc func increaseTranscriptScale(_ sender: Any?) {
        setTranscriptScalePercent(TranscriptScale.stepped(from: transcriptScalePercent, delta: 1))
    }

    @objc func decreaseTranscriptScale(_ sender: Any?) {
        setTranscriptScalePercent(TranscriptScale.stepped(from: transcriptScalePercent, delta: -1))
    }

    @objc func resetTranscriptScale(_ sender: Any?) {
        resetTranscriptScaleValue()
    }

    func handleWindowKeyEquivalent(_ event: NSEvent) -> Bool {
        let flags = event.modifierFlags.intersection(.deviceIndependentFlagsMask)
        if currentPage == .result, window.attachedSheet == nil,
           let bar = (resultTranscript as? TranscriptTextView)?.findBar,
           bar.handleKey(event) { return true }
        guard flags.contains(.command), !flags.contains(.control), !flags.contains(.option) else { return false }
        let chars = event.characters ?? ""
        let raw = event.charactersIgnoringModifiers ?? ""
        if chars == "+" || chars == "=" || raw == "+" || raw == "=" {
            increaseTranscriptScale(nil)
            return true
        }
        if chars == "-" || raw == "-" {
            decreaseTranscriptScale(nil)
            return true
        }
        if !flags.contains(.shift), chars == "0" || raw == "0" {
            resetTranscriptScale(nil)
            return true
        }
        return false
    }
}
