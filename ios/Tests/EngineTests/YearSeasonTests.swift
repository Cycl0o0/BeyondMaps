import XCTest
@testable import Engine

/// The year's story has a season: from the sixth of November to the sixth of January, both included.
final class YearSeasonTests: XCTestCase {
    func testTheSeasonOpensOnTheSixthOfNovemberAndClosesAfterTheSixthOfJanuary() {
        XCTAssertFalse(yearInSeason(.of(2026, 11, 5)))
        XCTAssertTrue(yearInSeason(.of(2026, 11, 6)))
        XCTAssertTrue(yearInSeason(.of(2026, 11, 30)))
        XCTAssertTrue(yearInSeason(.of(2026, 12, 1)))
        XCTAssertTrue(yearInSeason(.of(2026, 12, 31)))
        XCTAssertTrue(yearInSeason(.of(2027, 1, 1)))
        XCTAssertTrue(yearInSeason(.of(2027, 1, 6)))
        XCTAssertFalse(yearInSeason(.of(2027, 1, 7)))
    }

    func testTheRestOfTheYearHasNone() {
        for month in 2...10 { for day in [1, 15, 28] { XCTAssertFalse(yearInSeason(.of(2027, month, day)), "\(month)-\(day)") } }
        XCTAssertFalse(yearInSeason(.of(2027, 1, 31)))
        // A leap day is a day like the others.
        XCTAssertFalse(yearInSeason(.of(2028, 2, 29)))
    }

    func testTheYearToldIsTheOneThatEndsThenTheOneThatJustDid() {
        XCTAssertEqual(2026, yearToTell(.of(2026, 11, 6)))
        XCTAssertEqual(2026, yearToTell(.of(2026, 12, 31)))
        XCTAssertEqual(2026, yearToTell(.of(2027, 1, 1)))
        XCTAssertEqual(2026, yearToTell(.of(2027, 1, 6)))
        // Every day of the season tells the same year: it does not change when the calendar's does.
        var day = LocalDate.of(2026, 11, 6)
        while yearInSeason(day) {
            XCTAssertEqual(2026, yearToTell(day), "\(day)")
            day = day.plusDays(1)
        }
        XCTAssertEqual(LocalDate.of(2027, 1, 7), day)
    }
}
