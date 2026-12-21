import XCTest
@testable import Engine

/// The codes the site draws (web/shared/qr.ts) are the ones the phone reads: testdata/qr.json holds some as the site
/// writes them, square by square, and the tests of the web version hold the same file against what it draws. Here each
/// becomes a picture as a camera gives one, and is read back.
final class CodeReaderTests: XCTestCase {
    private lazy var drawn: [(String, [String])] = try! JSON.parse(Testdata.text("qr.json")).list.map { ($0["text"].str!, $0["rows"].list.map { r in r.str! }) }

    /// A picture of a code: `scale` points a square, a quiet edge around, rows `extra` bytes longer than the picture is wide.
    private struct Picture {
        let light: [UInt8]
        let stride: Int
        let width: Int
        let height: Int
    }

    private func picture(_ rows: [String], _ scale: Int, extra: Int = 0, turned: Bool = false, paper: Int = 235, ink: Int = 30) -> Picture {
        let edge = 4
        let side = (rows.count + 2 * edge) * scale
        let stride = side + extra
        var light = [UInt8](repeating: 0x55, count: stride * side)
        let cells = rows.map { Array($0) }
        for y in 0..<side {
            for x in 0..<side {
                let row = y / scale - edge
                let column = x / scale - edge
                let dark = cells.indices.contains(row) && cells.indices.contains(column) && (turned ? cells[cells.count - 1 - column][row] : cells[row][column]) == "1"
                // A screen seen by a camera is not even: lighter on one side than on the other.
                light[y * stride + x] = UInt8(truncatingIfNeeded: (dark ? ink : paper) - x * 20 / side)
            }
        }
        return Picture(light: light, stride: stride, width: side, height: side)
    }

    private func read(_ p: Picture) -> String? { CodeReader.read(p.light, p.stride, p.width, p.height) }

    func testReadsWhatTheSiteDraws() {
        XCTAssertEqual(5, drawn.count)
        for (text, rows) in drawn {
            XCTAssertEqual(text, read(picture(rows, 6)))
            // Rows longer than the picture is wide, as cameras give them.
            XCTAssertEqual(text, read(picture(rows, 5, extra: 24)))
            // The phone held on its side.
            XCTAssertEqual(text, read(picture(rows, 7, turned: true)))
            // Small in the picture, and dim.
            XCTAssertEqual(text, read(picture(rows, 3, paper: 170, ink: 60)))
        }
    }

    func testTheCodeOfAPairingIsOneOfThem() throws {
        let link = try XCTUnwrap(drawn.first { $0.0.contains("#pair:") })
        XCTAssertNotNil(PairCode.parse(try XCTUnwrap(read(picture(link.1, 4)))))
    }

    func testReadsNothingWhereThereIsNoCode() {
        XCTAssertNil(CodeReader.read([UInt8](repeating: 0x70, count: 320 * 240), 320, 320, 240))
        XCTAssertNil(CodeReader.read((0..<(320 * 240)).map { UInt8(truncatingIfNeeded: $0 * 31 % 251) }, 320, 320, 240))
        let p = picture(drawn[0].1, 6)
        // A picture that is not what its sizes say is not looked at.
        XCTAssertNil(CodeReader.read(p.light, p.stride, p.width, p.height + 1))
        XCTAssertNil(CodeReader.read(p.light, p.width - 1, p.width, p.height))
        XCTAssertNil(CodeReader.read([], 0, 0, 0))
        // Only its top half: no code to read.
        XCTAssertNil(CodeReader.read(p.light, p.stride, p.width, p.height / 2))
    }
}
