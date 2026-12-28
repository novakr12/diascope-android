package io.github.novakr12.diascope

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private const val FALLBACK_ASPECT = 4f / 3
private const val UNDATED = -1L

class Spacing(private val density: Float, textScale: Float, private val scale: Float = 1f) {
    val gutter = pixels(3f)
    val dayHead = pixels(36f * textScale)
    val monthTitle = pixels(34f * textScale)
    val firstGap = pixels(8f)
    val monthGap = pixels(24f)
    val dayGap = pixels(12f)
    val bottomGap = pixels(24f)

    private fun pixels(dp: Float) = (dp * density).roundToInt()

    fun rowTarget(width: Int) =
        (width / 5.6f * scale).coerceIn(96 * density * scale, 232 * density * scale)
}

class Anchor(val id: Long, val takenAt: Long, val hidden: Float)

fun aspectOf(width: Int, height: Int): Float =
    if (width <= 0 || height <= 0) FALLBACK_ASPECT else (width.toFloat() / height).coerceIn(0.28f, 5.5f)

class Timeline(
    val photos: Photos,
    val width: Int,
    private val spacing: Spacing,
    private val fixedRowStart: Int = -1,
) {
    private var dayStarts = IntArray(16)
    private var dayTops = IntArray(16)
    private var monthTitles = BooleanArray(16)
    private var rowStarts = IntArray(photos.size / 2 + 16)
    private var rowTops = IntArray(rowStarts.size)
    private var rowHeights = FloatArray(rowStarts.size)

    var days = 0
        private set
    var rows = 0
        private set
    var height = 0
        private set

    init {
        var start = 0
        var lastMonth = -1
        while (start < photos.size) {
            val end = endOfDay(start)
            val month = monthNumber(photos.takenAt[start])
            val hasTitle = month != lastMonth
            height += when {
                days == 0 -> spacing.firstGap
                hasTitle -> spacing.monthGap
                else -> spacing.dayGap
            }
            lastMonth = month
            addDay(start, hasTitle)
            height = headTop(days - 1) + spacing.dayHead
            addRows(start, end)
            start = end
        }
        if (days > 0) height += spacing.bottomGap
        dayStarts = dayStarts.copyOf(days)
        dayTops = dayTops.copyOf(days)
        monthTitles = monthTitles.copyOf(days)
        rowStarts = rowStarts.copyOf(rows)
        rowTops = rowTops.copyOf(rows)
        rowHeights = rowHeights.copyOf(rows)
    }

    private fun dayNumber(index: Int): Long {
        val takenAt = photos.takenAt[index]
        return if (takenAt > 0) takenAt / SECONDS_PER_DAY else UNDATED
    }

    private fun endOfDay(start: Int): Int {
        val day = dayNumber(start)
        var end = start + 1
        while (end < photos.size && dayNumber(end) == day) end++
        return end
    }

    private fun addDay(start: Int, hasTitle: Boolean) {
        if (days == dayStarts.size) {
            dayStarts = dayStarts.copyOf(days * 2)
            dayTops = dayTops.copyOf(days * 2)
            monthTitles = monthTitles.copyOf(days * 2)
        }
        dayStarts[days] = start
        dayTops[days] = height
        monthTitles[days] = hasTitle
        days++
    }

    private fun addRows(from: Int, to: Int) {
        val target = spacing.rowTarget(width)
        val highest = target * 1.55f
        fun heightOf(count: Int, aspects: Float) =
            max(width - spacing.gutter * (count - 1), 1) / aspects

        var start = from
        var aspects = 0f
        for (index in from until to) {
            val aspect = aspectOf(index)
            val isFull = heightOf(index - start + 1, aspects + aspect) < target
            if (index > start && (isFull || index == fixedRowStart)) {
                addRow(start, heightOf(index - start, aspects).coerceAtMost(if (isFull) highest * 2 else highest))
                start = index
                aspects = 0f
            }
            aspects += aspect
        }
        val last = heightOf(to - start, aspects)
        addRow(start, if (last <= highest * 1.2f) last else highest)
        height -= spacing.gutter
    }

    private fun addRow(start: Int, rowHeight: Float) {
        if (rows == rowStarts.size) {
            rowStarts = rowStarts.copyOf(rows * 2)
            rowTops = rowTops.copyOf(rows * 2)
            rowHeights = rowHeights.copyOf(rows * 2)
        }
        rowStarts[rows] = start
        rowTops[rows] = height
        rowHeights[rows] = max(rowHeight, 1f)
        height = rowBottom(rows) + spacing.gutter
        rows++
    }

    fun aspectOf(index: Int) = aspectOf(photos.widths[index], photos.heights[index])

    fun dayStart(day: Int) = dayStarts[day]
    fun dayEnd(day: Int) = if (day + 1 < days) dayStarts[day + 1] else photos.size
    fun dayTop(day: Int) = dayTops[day]
    fun hasMonthTitle(day: Int) = monthTitles[day]
    fun headTop(day: Int) = dayTops[day] + if (monthTitles[day]) spacing.monthTitle else 0
    fun dayBottom(day: Int) = rowBottom(rowOf(dayEnd(day) - 1))

    fun rowStart(row: Int) = rowStarts[row]
    fun rowEnd(row: Int) = if (row + 1 < rows) rowStarts[row + 1] else photos.size
    fun rowTop(row: Int) = rowTops[row]
    fun rowHeight(row: Int) = rowHeights[row].roundToInt()
    fun rowBottom(row: Int) = rowTops[row] + rowHeight(row)

    fun rowOf(index: Int) = firstIndex(rows) { rowStarts[it] > index } - 1
    fun dayOf(index: Int) = firstIndex(days) { dayStarts[it] > index } - 1
    fun firstRowBelow(y: Int) = firstIndex(rows) { rowBottom(it) > y }
    fun dayAt(y: Int) = max(firstIndex(days) { dayTops[it] > y } - 1, 0)

    internal inline fun forEachTile(row: Int, action: (index: Int, left: Int, right: Int) -> Unit) {
        val height = rowHeights[row]
        var x = 0f
        for (index in rowStart(row) until rowEnd(row)) {
            val right = x + max(height * aspectOf(index), 1f)
            action(index, x.roundToInt(), right.roundToInt())
            x = right + spacing.gutter
        }
    }

    fun indexAt(x: Int, y: Int): Int {
        val row = firstRowBelow(y)
        if (row == rows || y < rowTops[row]) return -1
        forEachTile(row) { index, left, right -> if (x in left until right) return index }
        return -1
    }

    fun beside(index: Int, distance: Int): Int {
        val from = rowOf(index)
        val to = from + distance
        if (from < 0 || to !in 0 until rows) return -1
        var middle = 0
        forEachTile(from) { other, left, right -> if (other == index) middle = left + right }
        var nearest = -1
        var smallest = Int.MAX_VALUE
        forEachTile(to) { other, left, right ->
            val apart = abs(left + right - middle)
            if (apart < smallest) {
                smallest = apart
                nearest = other
            }
        }
        return nearest
    }

    fun anchorAt(scroll: Int): Anchor? {
        val top = scroll + spacing.dayHead
        if (rows == 0 || rowTops[0] >= top) return null
        val row = firstRowBelow(top).coerceAtMost(rows - 1)
        val hidden = (top - rowTops[row]).toFloat()
        val index = rowStarts[row]
        return Anchor(
            photos.ids[index],
            photos.takenAt[index],
            if (hidden > 0) hidden / rowHeight(row) else hidden,
        )
    }

    fun scrollTo(anchor: Anchor): Int {
        val index = photos.positionOrOlder(anchor.id, anchor.takenAt)
        if (index == photos.size) return height
        val row = rowOf(index)
        val hidden = if (anchor.hidden > 0) anchor.hidden * rowHeight(row) else anchor.hidden
        return rowTops[row] + hidden.roundToInt() - spacing.dayHead
    }
}
