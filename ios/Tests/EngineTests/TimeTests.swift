import XCTest
@testable import Engine

final class TimeTests: XCTestCase {
    private let paris = ZoneId.of("Europe/Paris")!

    func testMomentsAreReadAndWritten() {
        XCTAssertEqual(Instant.parse("1970-01-01T00:00:00Z")?.epochMilli, 0)
        XCTAssertEqual(Instant.parse("2026-12-17T13:00:00+01:00"), Instant.parse("2026-12-17T12:00:00Z"))
        XCTAssertEqual(Instant.parse("2026-12-17T13:00+01:00"), Instant.parse("2026-12-17T12:00:00Z"))
        XCTAssertEqual(Instant.parse("2026-12-17T12:00:00.250Z")?.epochMilli, Instant.parse("2026-12-17T12:00:00Z")!.epochMilli + 250)
        XCTAssertEqual(Instant.parse("2026-12-17T12:00:00.123456789Z")?.epochMilli, Instant.parse("2026-12-17T12:00:00Z")!.epochMilli + 123)
        XCTAssertEqual(Instant.parse("2026-12-17T07:00:00-0500"), Instant.parse("2026-12-17T12:00:00Z"))
        for bad in ["", "2026-12-17", "2026-12-17T12:00:00", "2026-13-17T12:00:00Z", "2026-02-30T12:00:00Z", "2026-12-17T25:00:00Z", "2026-12-17T12:00:00Zx", "yesterday"] { XCTAssertNil(Instant.parse(bad), bad) }
        XCTAssertEqual(Instant.parse("2026-12-17T12:00:00Z")?.epochSecond, 1_797_508_800)
        XCTAssertEqual(Instant.ofEpochSecond(1_797_508_800).toString(), "2026-12-17T12:00:00Z")
        XCTAssertEqual(Instant.ofEpochMilli(1_797_508_800_042).toString(), "2026-12-17T12:00:00.042Z")
        XCTAssertEqual(Instant.ofEpochMilli(-1).toString(), "1969-12-31T23:59:59.999Z")
        XCTAssertEqual(Instant.ofEpochMilli(-1).epochSecond, -1)
    }

    func testDaysOfTheCalendar() {
        XCTAssertEqual(LocalDate.of(1970, 1, 1).toEpochDay(), 0)
        XCTAssertEqual(LocalDate.of(2026, 12, 17).toEpochDay(), 20_804)
        XCTAssertEqual(LocalDate.ofEpochDay(20_804), .of(2026, 12, 17))
        for day in stride(from: -800_000, to: 800_000, by: 997) { XCTAssertEqual(LocalDate.ofEpochDay(day).toEpochDay(), day) }
        XCTAssertEqual(LocalDate.of(2026, 12, 17).dayOfWeek, .THURSDAY)
        XCTAssertEqual(LocalDate.of(2024, 2, 29).dayOfYear, 60)
        XCTAssertEqual(LocalDate.of(2026, 12, 31).plusDays(1), .of(2027, 1, 1))
        XCTAssertEqual(LocalDate.of(2026, 1, 31).plusMonths(1), .of(2026, 2, 28))
        XCTAssertEqual(LocalDate.of(2024, 2, 29).plusYears(1), .of(2025, 2, 28))
        XCTAssertEqual(LocalDate.of(2026, 3, 15).minusMonths(4), .of(2025, 11, 15))
        XCTAssertEqual(LocalDate.parse("2026-12-17"), .of(2026, 12, 17))
        XCTAssertNil(LocalDate.parse("2026-02-30"))
        XCTAssertNil(LocalDate.ofOrNil(2026, 13, 1))
        XCTAssertEqual(LocalDate.of(2026, 5, 4).toString(), "2026-05-04")
        XCTAssertEqual(YearMonth.of(2026, 12).plusMonths(2), .of(2027, 2))
        XCTAssertEqual(YearMonth.of(2026, 1).minusMonths(1), .of(2025, 12))
        XCTAssertEqual(YearMonth.of(2024, 2).lengthOfMonth(), 29)
        XCTAssertEqual(YearMonth.of(2100, 2).lengthOfMonth(), 28)
        XCTAssertEqual(YearMonth.of(2026, 5).toString(), "2026-05")
        XCTAssertEqual(YearMonth.parse("2026-05"), .of(2026, 5))
        XCTAssertTrue(LocalDate.of(2026, 12, 17) < LocalDate.of(2027, 1, 1))
        XCTAssertEqual(DayOfWeek.SUNDAY.plus(1), .MONDAY)
        XCTAssertEqual(DayOfWeek.of(7), .SUNDAY)
        XCTAssertEqual(DayOfWeek.MONDAY.name(Locale(identifier: "fr_FR")), "lundi")
        XCTAssertEqual(DayOfWeek.SUNDAY.name(Locale(identifier: "en_US"), short: true), "Sun")
    }

    func testTheClocksOfAPlace() {
        let noon = Instant.parse("2026-12-17T12:00:00Z")!.atZone(paris)
        XCTAssertEqual([noon.year, noon.monthValue, noon.dayOfMonth, noon.hour, noon.minute, noon.second], [2026, 12, 17, 13, 0, 0])
        XCTAssertEqual(noon.offsetSeconds, 3600)
        XCTAssertEqual(noon.toOffsetString(), "2026-12-17T13:00:00+01:00")
        XCTAssertEqual(Instant.parse("2026-07-01T12:00:00Z")!.atZone(paris).toOffsetString(), "2026-07-01T14:00:00+02:00")
        XCTAssertEqual(Instant.parse("2026-07-01T12:00:00Z")!.atZone(.UTC).toOffsetString(), "2026-07-01T12:00:00Z")
        XCTAssertEqual(LocalDate.of(2026, 12, 17).atStartOfDay(paris).instant, Instant.parse("2026-12-16T23:00:00Z"))
        XCTAssertEqual(LocalDate.of(2026, 7, 1).atTime(8, 30, paris).instant, Instant.parse("2026-07-01T06:30:00Z"))
        XCTAssertEqual(noon.toLocalDate(), .of(2026, 12, 17))
        XCTAssertEqual(noon.toLocalTime(), .of(13, 0))
        XCTAssertEqual(noon.plusDays(1).toLocalDate(), .of(2026, 12, 18))
        // The night the clocks go back, the day after is 25 hours later.
        let before = LocalDate.of(2026, 10, 24).atTime(12, 0, paris)
        XCTAssertEqual(before.plusDays(1).instant.epochSecond - before.instant.epochSecond, 25 * 3600)
        XCTAssertEqual(LocalTime.parse("08:15"), .of(8, 15))
        XCTAssertEqual(LocalTime.parse("08:15:30")?.toSecondOfDay(), 8 * 3600 + 15 * 60 + 30)
        XCTAssertNil(LocalTime.parse("24:00"))
        XCTAssertNil(LocalTime.parse("8h15"))
    }

    func testHowTheyAreWritten() {
        let moment = Instant.parse("2026-12-17T12:05:00Z")!
        XCTAssertEqual(DateTimeFormatter.ofPattern("HH:mm", .ROOT).withZone(paris).format(moment), "13:05")
        XCTAssertEqual(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale(identifier: "fr_FR")).format(LocalDate.of(2026, 12, 17)), "jeudi 17 décembre")
        XCTAssertEqual(DateTimeFormatter.ofPattern("MMMM yyyy", Locale(identifier: "en_US")).format(YearMonth.of(2026, 12)), "December 2026")
        XCTAssertEqual(DateTimeFormatter.ofPattern("HH:mm", .ROOT).format(LocalTime.of(7, 5)), "07:05")
        XCTAssertEqual(DateTimeFormatter.ofPattern("HH:mm", .ROOT).format(moment.atZone(paris)), "13:05")
    }
}
