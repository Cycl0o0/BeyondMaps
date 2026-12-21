package org.beyondmaps

import org.beyondmaps.ui.yearInSeason
import org.beyondmaps.ui.yearToTell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The year's story has a season: from the sixth of November to the sixth of January, both included. */
class YearSeasonTest {
    @Test
    fun theSeasonOpensOnTheSixthOfNovemberAndClosesAfterTheSixthOfJanuary() {
        assertFalse(yearInSeason(LocalDate.of(2026, 11, 5)))
        assertTrue(yearInSeason(LocalDate.of(2026, 11, 6)))
        assertTrue(yearInSeason(LocalDate.of(2026, 11, 30)))
        assertTrue(yearInSeason(LocalDate.of(2026, 12, 1)))
        assertTrue(yearInSeason(LocalDate.of(2026, 12, 31)))
        assertTrue(yearInSeason(LocalDate.of(2027, 1, 1)))
        assertTrue(yearInSeason(LocalDate.of(2027, 1, 6)))
        assertFalse(yearInSeason(LocalDate.of(2027, 1, 7)))
    }

    @Test
    fun theRestOfTheYearHasNone() {
        for (month in 2..10) for (day in listOf(1, 15, 28)) assertFalse("$month-$day", yearInSeason(LocalDate.of(2027, month, day)))
        assertFalse(yearInSeason(LocalDate.of(2027, 1, 31)))
        // A leap day is a day like the others.
        assertFalse(yearInSeason(LocalDate.of(2028, 2, 29)))
    }

    @Test
    fun theYearToldIsTheOneThatEndsThenTheOneThatJustDid() {
        assertEquals(2026, yearToTell(LocalDate.of(2026, 11, 6)))
        assertEquals(2026, yearToTell(LocalDate.of(2026, 12, 31)))
        assertEquals(2026, yearToTell(LocalDate.of(2027, 1, 1)))
        assertEquals(2026, yearToTell(LocalDate.of(2027, 1, 6)))
        // Every day of the season tells the same year: it does not change when the calendar's does.
        var day = LocalDate.of(2026, 11, 6)
        while (yearInSeason(day)) {
            assertEquals(day.toString(), 2026, yearToTell(day))
            day = day.plusDays(1)
        }
        assertEquals(LocalDate.of(2027, 1, 7), day)
    }
}
