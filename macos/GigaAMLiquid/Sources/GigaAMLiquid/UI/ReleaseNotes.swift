import AppKit

/// Foundation разбирает Markdown. В NSTextView переносим только текст и явно
/// разрешённые атрибуты: без HTML-импорта, вложений и загрузки картинок.
final class ReleaseNotes: NSObject {
    let source: String
    let preview: NSScrollView
    private let content = NSMutableAttributedString()
    private var headings: [String: Int] = [:]

    private static func table(columns: Int) -> NSTextTable {
        let table = NSTextTable()
        table.numberOfColumns = columns
        table.layoutAlgorithm = .fixedLayoutAlgorithm
        table.setContentWidth(100, type: .percentageValueType)
        return table
    }

    init(markdown: String, preview: NSScrollView) {
        self.source = markdown
        self.preview = preview
        super.init()
        defer { configure(preview) }
        let source = markdown.trimmingCharacters(in: .whitespacesAndNewlines)
        let options = AttributedString.MarkdownParsingOptions(allowsExtendedAttributes: false,
            interpretedSyntax: .full, failurePolicy: .returnPartiallyParsedIfPossible)
        guard let parsed = try? AttributedString(markdown: source, options: options), !parsed.characters.isEmpty else {
            content.append(NSAttributedString(string: source, attributes: [.font: NSFont.systemFont(ofSize: 14),
                                                                          .foregroundColor: Palette.body]))
            return
        }
        var tables: [Int: NSTextTable] = [:]
        var listed = Set<Int>()
        for (intent, range) in parsed.runs[\.presentationIntent] {
            let block = parsed[range]
            let paragraph = NSMutableParagraphStyle()
            paragraph.lineSpacing = 3
            paragraph.paragraphSpacing = 9
            var size: CGFloat = 14
            var bold = false, code = false, ordered = false
            var row = 0, column = 0, depth = 0
            var item: (id: Int, number: Int)?
            // Компоненты идут от самого вложенного к внешнему. Вложенный список
            // использует номер и тип ближайшего родителя, а не всего раздела.
            for part in intent?.components ?? [] {
                switch part.kind {
                case let .header(level):
                    let title = String(block.characters)
                    let key = title.lowercased().filter { $0.isLetter || $0.isNumber || " -_".contains($0) }
                        .replacingOccurrences(of: " ", with: "-")
                    if !key.isEmpty, headings[key] == nil { headings[key] = content.length }
                    size = level == 1 ? 21 : level == 2 ? 18 : 16
                    bold = true
                    if content.length > 0 { paragraph.paragraphSpacingBefore = 9 }
                    paragraph.paragraphSpacing = 6
                case let .listItem(number):
                    if item == nil { item = (part.identity, number) }
                    depth += 1
                case .orderedList: if depth == 1 { ordered = true }
                case .blockQuote, .codeBlock:
                    if case .codeBlock = part.kind { code = true }
                    // Обычный NSTextBlock при изменении ширины редактора может
                    // ужаться до одного символа. Ячейка занимает всю строку.
                    let box = NSTextTableBlock(table: Self.table(columns: 1), startingRow: 0, rowSpan: 1,
                                               startingColumn: 0, columnSpan: 1)
                    paragraph.paragraphSpacing = 0
                    box.setWidth(9, type: .absoluteValueType, for: .padding)
                    box.backgroundColor = Palette.ink.withAlphaComponent(0.055)
                    if !code {
                        box.setWidth(3, type: .absoluteValueType, for: .border, edge: .minX)
                        box.setBorderColor(Palette.muted, for: .minX)
                    }
                    paragraph.textBlocks = [box]
                case let .tableCell(index): column = index
                case let .tableRow(index): row = index
                case .tableHeaderRow: bold = true
                case let .table(columns):
                    let table: NSTextTable
                    if let existing = tables[part.identity] {
                        table = existing
                    } else {
                        table = Self.table(columns: columns.count)
                        tables[part.identity] = table
                    }
                    let cell = NSTextTableBlock(table: table, startingRow: row, rowSpan: 1,
                                                startingColumn: column, columnSpan: 1)
                    cell.setWidth(7, type: .absoluteValueType, for: .padding)
                    cell.setWidth(0.5, type: .absoluteValueType, for: .border)
                    cell.setBorderColor(Palette.ink.withAlphaComponent(0.13))
                    if row == 0 { cell.backgroundColor = Palette.ink.withAlphaComponent(0.08) }
                    if columns.count == 2 { cell.setContentWidth(column == 0 ? 36 : 64, type: .percentageValueType) }
                    paragraph.textBlocks = [cell]
                    paragraph.paragraphSpacing = 0
                    paragraph.lineSpacing = 2
                    size = 13
                case .thematicBreak: paragraph.alignment = .center
                default: break
                }
            }
            if let item {
                let leading = CGFloat(min(depth - 1, 4)) * 16
                paragraph.headIndent = leading + (ordered ? 26 : 18)
                paragraph.firstLineHeadIndent = paragraph.headIndent
                paragraph.paragraphSpacing = 6
                if listed.insert(item.id).inserted {
                    paragraph.firstLineHeadIndent = leading
                    paragraph.tabStops = [NSTextTab(textAlignment: .left, location: paragraph.headIndent)]
                    content.append(NSAttributedString(string: ordered ? "\(item.number).\t" : "•\t",
                        attributes: [.paragraphStyle: paragraph, .font: NSFont.systemFont(ofSize: size, weight: .semibold),
                                     .foregroundColor: Palette.muted]))
                }
            }
            for run in block.runs {
                let inline = run.inlinePresentationIntent ?? []
                let strong = bold || inline.contains(.stronglyEmphasized)
                let weight: NSFont.Weight = strong ? .semibold : .regular
                let mono = code || inline.contains(.code)
                let font = mono ? NSFont.monospacedSystemFont(ofSize: size - 1, weight: weight)
                                : NSFont.systemFont(ofSize: size, weight: weight)
                var attrs: [NSAttributedString.Key: Any] = [
                    .paragraphStyle: paragraph, .font: font, .foregroundColor: strong || mono ? Palette.ink : Palette.body
                ]
                if inline.contains(.emphasized) { attrs[.obliqueness] = 0.18 }
                if inline.contains(.strikethrough) { attrs[.strikethroughStyle] = NSUnderlineStyle.single.rawValue }
                if mono && !code { attrs[.backgroundColor] = Palette.ink.withAlphaComponent(0.075) }
                if let url = run.link, url.absoluteString.hasPrefix("#") || Self.externalLink(url) {
                    attrs[.link] = url
                    attrs[.toolTip] = url.absoluteString.removingPercentEncoding ?? url.absoluteString
                }
                content.append(NSAttributedString(string: String(parsed[run.range].characters), attributes: attrs))
            }
            // Foundation выдаёт соседние абзацы без разделителя. Перенос внутри
            // fenced-блока уже есть в исходном тексте.
            if block.characters.last != "\n" {
                content.append(NSAttributedString(string: "\n", attributes: [.paragraphStyle: paragraph,
                                                                             .font: NSFont.systemFont(ofSize: size)]))
            }
        }
    }

    func configure(_ scroll: NSScrollView) {
        let text = scroll.documentView as! NSTextView
        text.identifier = .init("updates.notes")
        text.setAccessibilityLabel(L10n.text("Что изменилось"))
        text.isEditable = false
        text.isSelectable = true
        text.isRichText = true
        text.importsGraphics = false
        text.isAutomaticLinkDetectionEnabled = false
        text.isAutomaticDataDetectionEnabled = false
        text.linkTextAttributes = [.foregroundColor: NSColor.linkColor, .underlineStyle: NSUnderlineStyle.single.rawValue]
        text.delegate = self
        text.textStorage?.setAttributedString(content)
        text.setSelectedRange(NSRange(location: 0, length: 0))
    }

    // В развёрнутом окне строки переносятся иначе. Сохраняем место по
    // первому видимому символу, а не по высоте прокрутки в пикселях.
    func resume(from source: NSScrollView, in destination: NSScrollView) {
        guard let from = source.documentView as? NSTextView, let to = destination.documentView as? NSTextView,
              let container = from.textContainer, let layout = from.layoutManager else { return }
        let origin = from.textContainerOrigin
        let rect = source.documentVisibleRect.offsetBy(dx: -origin.x, dy: -origin.y)
        let visible = layout.glyphRange(forBoundingRect: rect, in: container)
        if visible.length > 0 { reveal(layout.characterIndexForGlyph(at: visible.location), in: to) }
    }

    private func reveal(_ offset: Int, in text: NSTextView) {
        guard let layout = text.layoutManager, let scroll = text.enclosingScrollView else { return }
        let glyph = layout.glyphIndexForCharacter(at: offset)
        let y = layout.lineFragmentRect(forGlyphAt: glyph, effectiveRange: nil).minY
        let clip = scroll.contentView
        clip.scroll(to: NSPoint(x: 0, y: max(0, min(y, text.bounds.height - clip.bounds.height))))
        scroll.reflectScrolledClipView(clip)
    }

    private static func externalLink(_ url: URL) -> Bool {
        url.scheme?.lowercased() == "https" && url.host?.isEmpty == false && url.user == nil && url.password == nil
    }
}

extension ReleaseNotes: NSTextViewDelegate {
    func textView(_ textView: NSTextView, clickedOnLink link: Any, at charIndex: Int) -> Bool {
        guard let url = link as? URL else { return true }
        if url.absoluteString.hasPrefix("#"), let fragment = url.fragment,
           let offset = headings[(fragment.removingPercentEncoding ?? fragment).lowercased()] {
            reveal(offset, in: textView)
        } else if Self.externalLink(url) {
            NSWorkspace.shared.open(url)
        }
        return true
    }
}
