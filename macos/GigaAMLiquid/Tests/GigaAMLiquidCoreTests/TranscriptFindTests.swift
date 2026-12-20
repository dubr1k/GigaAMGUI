import Foundation
import XCTest
@testable import GigaAMLiquidCore

final class TranscriptFindTests: XCTestCase {
    func testLiteralFragmentsAndPhrasesUseOriginalUTF16Offsets() {
        let text = "🎧 ПрИвет мир! СУПЕРпривет Мир."
        var find = TranscriptFind(text: text, query: "привет МИР")
        XCTAssertEqual(find.matches, [NSRange(location: 3, length: 10), NSRange(location: 20, length: 10)])
        XCTAssertEqual(find.current, find.matches.first)
        find.advance(backwards: true)
        XCTAssertEqual(find.current, find.matches.last)
        find.advance(backwards: false)
        XCTAssertEqual(find.current, find.matches.first)
        XCTAssertEqual(TranscriptFind(text: text, query: "РИВ").matches.count, 2)
        XCTAssertEqual(TranscriptFind(text: text, query: ".").matches.count, 1)
    }

    func testOnlyHitsTouchingVisibleTextAreDrawn() {
        let find = TranscriptFind(text: "abc abc abc", query: "abc")
        XCTAssertEqual(Array(find.intersecting(NSRange(location: 2, length: 3))), Array(find.matches.prefix(2)))
        XCTAssertTrue(find.intersecting(NSRange(location: 3, length: 1)).isEmpty)
        XCTAssertTrue(find.intersecting(NSRange(location: 10, length: 0)).isEmpty)
        XCTAssertTrue(find.intersecting(NSRange(location: 11, length: 1)).isEmpty)
    }

    func testEmptyMissingAndSingle() {
        for query in ["", "absent"] {
            var find = TranscriptFind(text: "text", query: query)
            find.advance(backwards: true)
            XCTAssertNil(find.current)
        }
        var find = TranscriptFind(text: "Test", query: "TEST")
        find.advance(backwards: false)
        XCTAssertEqual(find.current, NSRange(location: 0, length: 4))
    }
}
