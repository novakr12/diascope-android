package io.github.novakr12.diascope

import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LabelsTest {
    @Test
    fun dateLabelShowsWeekdayDateAndTime() {
        val cases = listOf(
            1L to "Thu, Jan 1, 1970 · 0:00",
            86399L to "Thu, Jan 1, 1970 · 23:59",
            31535999L to "Thu, Dec 31, 1970 · 23:59",
            31536000L to "Fri, Jan 1, 1971 · 0:00",
            951782400L to "Tue, Feb 29, 2000 · 0:00",
            951868800L to "Wed, Mar 1, 2000 · 0:00",
            1709209800L to "Thu, Feb 29, 2024 · 12:30",
            1735689599L to "Tue, Dec 31, 2024 · 23:59",
            1735689600L to "Wed, Jan 1, 2025 · 0:00",
            4107542399L to "Sun, Feb 28, 2100 · 23:59",
            4107542400L to "Mon, Mar 1, 2100 · 0:00",
        )
        cases.forEach { (takenAt, label) ->
            assertEquals("takenAt=$takenAt", label, dateLabel(takenAt))
        }
    }

    @Test
    fun lateEveningPhotoKeepsItsMonthDayAndFullDate() {
        val takenAt = 1749771000L
        assertEquals(2025 * 12 + 6, monthNumber(takenAt))
        assertEquals("June 2025", monthLabel(takenAt))
        assertEquals("Thu, Jun 12", dayLabel(takenAt))
        assertEquals("Thursday, June 12, 2025 at 23:30:05", fullDate(1749771005L))
    }

    @Test
    fun missingDateFallsBackToUndatedLabels() {
        listOf(0L, -5L, Long.MIN_VALUE, Long.MAX_VALUE).forEach { takenAt ->
            assertEquals(0, monthNumber(takenAt))
            assertEquals("Undated", monthLabel(takenAt))
            assertEquals("Undated", dayLabel(takenAt))
            assertEquals("Undated", dateLabel(takenAt))
            assertEquals("Unknown", fullDate(takenAt))
        }
    }

    @Test
    fun labelsIgnorePhoneLanguageAndTimeZone() {
        val locale = Locale.getDefault()
        val zone = TimeZone.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
            assertEquals("Thu, Feb 29, 2024 · 12:30", dateLabel(1709209800))
            assertEquals("1,234", countLabel(1234))
            assertEquals("1.5 KB", sizeLabel(1536))
        } finally {
            Locale.setDefault(locale)
            TimeZone.setDefault(zone)
        }
    }

    @Test
    fun countLabelGroupsThousands() {
        assertEquals("0", countLabel(0))
        assertEquals("999", countLabel(999))
        assertEquals("1,234", countLabel(1234))
        assertEquals("1,234,567", countLabel(1234567))
    }

    @Test
    fun durationLabelRoundsToWholeSeconds() {
        assertEquals("0:00", durationLabel(0))
        assertEquals("1:00", durationLabel(59600))
        assertEquals("1:05", durationLabel(65000))
        assertEquals("1:02:03", durationLabel(3723000))
        assertEquals("596:31:24", durationLabel(Int.MAX_VALUE))
    }

    @Test
    fun sizeLabelPicksTheLargestFittingUnit() {
        assertEquals("0 B", sizeLabel(0))
        assertEquals("1023 B", sizeLabel(1023))
        assertEquals("1.0 KB", sizeLabel(1024))
        assertEquals("10 MB", sizeLabel(10L * 1024 * 1024))
        assertTrue(sizeLabel(Long.MAX_VALUE).endsWith(" TB"))
    }

    @Test
    fun resolutionLabelAddsMegapixelsForLargeImages() {
        assertEquals("4,080 × 3,060 · 12 MP", resolutionLabel(4080, 3060))
        assertEquals("1,500 × 1,500 · 2.3 MP", resolutionLabel(1500, 1500))
        assertEquals("100 × 100", resolutionLabel(100, 100))
    }

    @Test
    fun oneLineReplacesControlCharactersWithSpaces() {
        assertEquals("a b c.jpg", oneLine("a\nb\tc.jpg"))
        assertEquals("plain name.jpg", oneLine("plain name.jpg"))
    }
}
