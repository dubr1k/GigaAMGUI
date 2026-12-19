import AppKit
import Testing
@testable import GigaAMLiquid

@MainActor
struct PointerFeedbackTests {
    @Test func hoverPreservesSelectionAndIgnoresDisabledControls() throws {
        _ = NSApplication.shared
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 220, height: 44),
                              styleMask: .borderless, backing: .buffered, defer: false)
        let controller = AppController()
        let icon = controller.iconButton("moon", hint: "Переключить тему")
        let row = NavigationRowButton(title: "Live", target: nil, action: nil)
        row.isBordered = false
        row.wantsLayer = true
        row.layer?.cornerRadius = 12
        row.contentTintColor = Palette.body
        row.setButtonType(.pushOnPushOff)
        row.state = .on
        let popup = GlassPopupButton()
        popup.cell = GlassPopupCell(textCell: "", pullsDown: false)
        popup.addItem(withTitle: "GigaAM")
        for button in [icon, row, controller.button("Начать", primary: true), popup] {
            button.frame = NSRect(x: 0, y: 0, width: button === icon ? 38 : 200, height: 38)
            window.contentView?.addSubview(button)
            let state = button.state
            let feedback = try #require(button.trackingAreas.compactMap { $0.owner as? PointerFeedback }.first)
            func pointer(_ type: NSEvent.EventType) throws {
                let event = try #require(NSEvent.enterExitEvent(with: type, location: .zero, modifierFlags: [],
                    timestamp: 0, windowNumber: window.windowNumber, context: nil, eventNumber: 0,
                    trackingNumber: 0, userData: nil))
                if type == .mouseEntered { feedback.mouseEntered(with: event) }
                else { feedback.mouseExited(with: event) }
            }
            func pixels() throws -> Data {
                let rep = try #require(button.bitmapImageRepForCachingDisplay(in: button.bounds))
                button.cacheDisplay(in: button.bounds, to: rep)
                return try #require(rep.representation(using: .png, properties: [:]))
            }
            let idle = try pixels()
            try pointer(.mouseEntered)
            let hover = try pixels()
            #expect(hover != idle, "No hover feedback for \(type(of: button))")
            button.highlight(true)
            let pressed = try pixels()
            #expect(pressed != hover)
            button.highlight(false)
            #expect(button.state == state)
            try pointer(.mouseExited)
            #expect(try pixels() == idle)
            button.isEnabled = false
            let disabled = try pixels()
            try pointer(.mouseEntered)
            #expect(try pixels() == disabled)
            button.removeFromSuperview()
        }
    }
}
