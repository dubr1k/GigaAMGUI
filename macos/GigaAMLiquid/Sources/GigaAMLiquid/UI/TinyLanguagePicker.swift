import AppKit
import GigaAMLiquidCore

/// Поиск не меняет профиль. Сохраняем код только после подтверждения.
@MainActor
final class TinyLanguagePicker: NSObject, NSTableViewDataSource, NSTableViewDelegate, NSSearchFieldDelegate {
    private let alert = NSAlert()
    private let search = NSSearchField(frame: NSRect(x: 0, y: 272, width: 410, height: 26))
    private let table = NSTableView()
    private var codes = SettingsSchema.asrLanguages

    nonisolated static func title(_ code: String) -> String {
        guard let row = TinyLanguages.rows.first(where: { $0.code == code }) else {
            return L10n.text("Автоматически") + " · RU / EN / UK"
        }
        return (L10n.isEnglish ? row.en : row.ru) + " · " + code
    }

    func choose(current: String) -> String? {
        alert.messageText = L10n.text("Язык речи (TinyASR)")
        alert.informativeText = L10n.text("Авто определяет RU, EN или UK. Другие пакеты скачиваются при первом запуске.")
        alert.addButton(withTitle: "OK")
        alert.addButton(withTitle: L10n.text("Отмена"))
        let view = NSView(frame: NSRect(x: 0, y: 0, width: 410, height: 300))
        search.placeholderString = L10n.text("Название или код языка")
        search.delegate = self
        view.addSubview(search)
        let scroll = NSScrollView(frame: NSRect(x: 0, y: 0, width: 410, height: 260))
        scroll.hasVerticalScroller = true
        table.addTableColumn(NSTableColumn(identifier: NSUserInterfaceItemIdentifier("language")))
        table.tableColumns[0].width = 385
        table.headerView = nil
        table.rowHeight = 28
        table.delegate = self
        table.dataSource = self
        table.target = self
        table.doubleAction = #selector(confirm)
        table.allowsEmptySelection = false
        scroll.documentView = table
        view.addSubview(scroll)
        alert.accessoryView = view
        alert.window.initialFirstResponder = search
        table.reloadData()
        let index = codes.firstIndex(of: current) ?? 0
        table.selectRowIndexes(IndexSet(integer: index), byExtendingSelection: false)
        table.scrollRowToVisible(index)
        guard alert.runModal() == .alertFirstButtonReturn, codes.indices.contains(table.selectedRow) else { return nil }
        return codes[table.selectedRow]
    }

    @objc private func confirm() { alert.buttons[0].performClick(nil) }

    func controlTextDidChange(_ notification: Notification) {
        let query = search.stringValue.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        codes = TinyLanguages.rows.filter {
            query.isEmpty || [$0.code, $0.ru, $0.en, $0.native].contains { $0.lowercased().contains(query) }
        }.map(\.code)
        if query.isEmpty || ["auto", "Авто".lowercased()].contains(where: { $0.contains(query) }) { codes.insert("auto", at: 0) }
        table.reloadData()
        alert.buttons[0].isEnabled = !codes.isEmpty
        if !codes.isEmpty {
            let index = codes.firstIndex(of: query) ?? 0
            table.selectRowIndexes(IndexSet(integer: index), byExtendingSelection: false)
            table.scrollRowToVisible(index)
        }
    }

    func numberOfRows(in tableView: NSTableView) -> Int { codes.count }

    func tableView(_ tableView: NSTableView, viewFor tableColumn: NSTableColumn?, row: Int) -> NSView? {
        let code = codes[row]
        var title = Self.title(code)
        if let item = TinyLanguages.rows.first(where: { $0.code == code }) {
            title += "   " + item.native + "   ·   " + item.mb + " MB"
        }
        return NSTextField(labelWithString: title)
    }
}
