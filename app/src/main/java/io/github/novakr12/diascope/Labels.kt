package io.github.novakr12.diascope

import java.time.LocalDate
import java.util.Locale

const val SECONDS_PER_DAY = 86_400L
const val LAST_SECOND = 253_402_300_799L

private val MONTHS = arrayOf(
    "January",
    "February",
    "March",
    "April",
    "May",
    "June",
    "July",
    "August",
    "September",
    "October",
    "November",
    "December",
)
private val WEEKDAYS =
    arrayOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
private val UNITS = arrayOf("KB", "MB", "GB", "TB")

private val LocalDate.monthName get() = MONTHS[monthValue - 1]
private val LocalDate.weekday get() = WEEKDAYS[dayOfWeek.value - 1]
private val LocalDate.short get() = "${weekday.take(3)}, ${monthName.take(3)} $dayOfMonth"

private fun dateOf(takenAt: Long): LocalDate? =
    if (takenAt in 1..LAST_SECOND) LocalDate.ofEpochDay(takenAt / SECONDS_PER_DAY) else null

private fun timeOf(takenAt: Long): String {
    val minutes = takenAt % SECONDS_PER_DAY / 60
    return "${minutes / 60}:${twoDigits(minutes % 60)}"
}

private fun twoDigits(number: Long) = number.toString().padStart(2, '0')

fun monthNumber(takenAt: Long): Int = dateOf(takenAt)?.let { it.year * 12 + it.monthValue } ?: 0

fun monthLabel(takenAt: Long): String =
    dateOf(takenAt)?.let { "${it.monthName} ${it.year}" } ?: "Undated"

fun dayLabel(takenAt: Long): String = dateOf(takenAt)?.short ?: "Undated"

fun dateLabel(takenAt: Long): String =
    dateOf(takenAt)?.let { "${it.short}, ${it.year} · ${timeOf(takenAt)}" } ?: "Undated"

fun fullDate(takenAt: Long): String = dateOf(takenAt)?.let {
    "${it.weekday}, ${it.monthName} ${it.dayOfMonth}, ${it.year} at " +
        "${timeOf(takenAt)}:${twoDigits(takenAt % 60)}"
} ?: "Unknown"

fun countLabel(number: Int): String {
    val digits = number.toString()
    return buildString {
        digits.forEachIndexed { index, digit ->
            if (index > 0 && (digits.length - index) % 3 == 0) append(',')
            append(digit)
        }
    }
}

fun durationLabel(milliseconds: Int): String {
    val seconds = (milliseconds + 500L) / 1_000
    val hours = seconds / 3_600
    val minutes = seconds / 60 % 60
    val rest = twoDigits(seconds % 60)
    return if (hours > 0) "$hours:${twoDigits(minutes)}:$rest" else "$minutes:$rest"
}

fun sizeLabel(bytes: Long): String {
    if (bytes < 1_024) return "$bytes B"
    var value = bytes / 1_024.0
    var unit = 0
    while (value >= 1_024 && unit < UNITS.lastIndex) {
        value /= 1_024
        unit++
    }
    return "%.${if (value < 10) 1 else 0}f %s".format(Locale.ROOT, value, UNITS[unit])
}

fun resolutionLabel(width: Int, height: Int): String {
    val size = "${countLabel(width)} × ${countLabel(height)}"
    val megapixels = width.toLong() * height / 1_000_000.0
    if (megapixels < 0.1) return size
    return "$size · %.${if (megapixels < 10) 1 else 0}f MP".format(Locale.ROOT, megapixels)
}

fun oneLine(name: String) = name.replace(Regex("\\p{Cntrl}"), " ")
