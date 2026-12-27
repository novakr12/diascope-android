package io.github.novakr12.diascope

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class TimelineTest {
    private val spacing = Spacing(density = 2.625f, textScale = 1f)

    private class Tile(val index: Int, val left: Int, val right: Int)

    private fun timelineOf(photos: Photos, width: Int = 1080) = Timeline(photos, width, spacing)

    private fun Timeline.tiles(row: Int) = buildList {
        forEachTile(row) { index, left, right -> add(Tile(index, left, right)) }
    }

    private fun Timeline.topOf(id: Long) = rowTop(rowOf(photos.ids.indexOf(id)))

    private fun Photos.without(removed: Set<Int>) = PhotosBuilder().also { left ->
        for (index in 0 until size) {
            if (index in removed) continue
            left.add(ids[index], takenAt[index], versions[index], widths[index], heights[index], durations[index])
        }
    }.build()

    private fun Photos.withNewer(count: Int) = PhotosBuilder().also { more ->
        repeat(count) { more.add(10_000L + it, takenAt[0] + count - it, 1, 3000, 2000, NOT_A_VIDEO) }
        for (index in 0 until size) {
            more.add(ids[index], takenAt[index], versions[index], widths[index], heights[index], durations[index])
        }
    }.build()

    @Test
    fun everyPhotoIsInOneRowOfItsDayAndNothingOverlaps() {
        for (width in listOf(320, 1080, 2400, 3200)) {
            val timeline = timelineOf(library(3_000), width)
            var next = 0
            var bottom = 0
            var row = 0
            for (day in 0 until timeline.days) {
                assertEquals(next, timeline.dayStart(day))
                assertTrue(timeline.dayTop(day) >= bottom)
                bottom = timeline.headTop(day) + spacing.dayHead
                while (row < timeline.rows && timeline.rowStart(row) < timeline.dayEnd(day)) {
                    assertEquals(next, timeline.rowStart(row))
                    assertTrue(timeline.rowTop(row) >= bottom)
                    assertTrue(timeline.tiles(row).last().right <= width + 1)
                    next = timeline.rowEnd(row)
                    bottom = timeline.rowBottom(row)
                    row++
                }
                assertEquals(timeline.dayEnd(day), next)
                assertEquals(bottom, timeline.dayBottom(day))
            }
            assertEquals(3_000, next)
            assertTrue(timeline.height >= bottom)
        }
    }

    @Test
    fun rowsOfOrdinaryPhotosReachTheRightEdge() {
        val random = Random(1)
        val sizes = listOf(4000 to 3000, 3000 to 4000, 1920 to 1080, 3000 to 3000)
        val photos = photosOf(List(500) { 5_000 }) { sizes[random.nextInt(sizes.size)] }
        for (width in listOf(720, 1080, 1440, 2400)) {
            val timeline = timelineOf(photos, width)
            for (row in 0 until timeline.rows - 1) {
                assertTrue("$width: row $row", abs(timeline.tiles(row).last().right - width) <= 1)
            }
        }
    }

    @Test
    fun answersAreTheSameAsAFullSearchFinds() {
        val random = Random(11)
        repeat(20) { round ->
            val timeline = timelineOf(library(400, seed = round.toLong()), 300 + random.nextInt(2_000))
            val rows = 0 until timeline.rows
            repeat(200) {
                val y = random.nextInt(timeline.height + 200) - 100
                val x = random.nextInt(timeline.width)
                assertEquals(rows.firstOrNull { timeline.rowBottom(it) > y } ?: timeline.rows, timeline.firstRowBelow(y))
                assertEquals((0 until timeline.days).lastOrNull { timeline.dayTop(it) <= y } ?: 0, timeline.dayAt(y))
                val under = rows.filter { y >= timeline.rowTop(it) && y < timeline.rowBottom(it) }
                    .flatMap { timeline.tiles(it) }
                    .firstOrNull { x >= it.left && x < it.right }
                assertEquals(under?.index ?: -1, timeline.indexAt(x, y))
                val index = random.nextInt(400)
                assertEquals(rows.last { timeline.rowStart(it) <= index }, timeline.rowOf(index))
                assertEquals((0 until timeline.days).last { timeline.dayStart(it) <= index }, timeline.dayOf(index))
            }
        }
    }

    @Test
    fun anEmptyLibraryHasNoHeight() {
        val timeline = timelineOf(photosOf(emptyList()))
        assertEquals(0, timeline.height)
        assertEquals(0, timeline.rows)
        assertEquals(-1, timeline.indexAt(1, 1))
        assertEquals(-1, timeline.beside(0, 1))
        assertNull(timeline.anchorAt(0))
    }

    @Test
    fun aMonthTitleStandsOnlyAboveItsFirstDay() {
        val day = SECONDS_PER_DAY
        val timeline = timelineOf(photosOf(listOf(400 * day, 399 * day, 340 * day, 0)))
        assertEquals(listOf(true, false, true, true), (0 until 4).map(timeline::hasMonthTitle))
        assertEquals("Undated", dayLabel(timeline.photos.takenAt[timeline.dayStart(3)]))
    }

    @Test
    fun newPhotosAboveDoNotMoveWhatIsOnScreen() {
        val photos = library(1_000)
        val old = timelineOf(photos)
        for (index in listOf(40, 333, 900)) {
            val row = old.rowOf(index)
            val scroll = old.rowTop(row) - spacing.dayHead + 11
            val anchor = checkNotNull(old.anchorAt(scroll))
            val more = photos.withNewer(37)
            val new = Timeline(more, 1080, spacing, more.positionOf(anchor.id, anchor.takenAt))
            assertEquals(photos.ids[old.rowStart(row)], anchor.id)
            assertTrue(abs(new.topOf(anchor.id) - new.scrollTo(anchor) - (old.rowTop(row) - scroll)) <= 2)
        }
    }

    @Test
    fun staysNearWhenThePhotoOnScreenIsDeleted() {
        val photos = library(1_000)
        val old = timelineOf(photos)
        val row = old.rowOf(500)
        val anchor = checkNotNull(old.anchorAt(old.rowTop(row) - spacing.dayHead))
        val next = photos.ids[old.rowEnd(row)]
        val new = timelineOf(photos.without((old.rowStart(row) until old.rowEnd(row)).toSet()))
        assertEquals(new.topOf(next) - spacing.dayHead, new.scrollTo(anchor))
    }

    @Test
    fun aNewWidthKeepsThePhotoAtTheTop() {
        val photos = library(1_000)
        val old = timelineOf(photos)
        val row = old.rowOf(700)
        val anchor = checkNotNull(old.anchorAt(old.rowTop(row) - spacing.dayHead))
        val new = timelineOf(photos, 2400)
        val shown = new.firstRowBelow(new.scrollTo(anchor) + spacing.dayHead)
        assertTrue(old.rowStart(row) in new.rowStart(shown) until new.rowEnd(shown))
    }

    @Test
    fun atTheTopThereIsNothingToKeep() {
        assertNull(timelineOf(library(100)).anchorAt(0))
    }

    @Test
    fun arrowKeysMoveBetweenRows() {
        val timeline = timelineOf(library(300))
        for (row in 0 until timeline.rows - 1) {
            val below = timeline.beside(timeline.rowStart(row), 1)
            assertTrue(below in timeline.rowStart(row + 1) until timeline.rowEnd(row + 1))
            val above = timeline.beside(timeline.rowStart(row + 1), -1)
            assertTrue(above in timeline.rowStart(row) until timeline.rowEnd(row))
        }
        assertEquals(-1, timeline.beside(0, -1))
        assertEquals(-1, timeline.beside(299, 1))
    }

    @Test
    fun halfAMillionPhotosFitIntoOneTimeline() {
        val timeline = timelineOf(photosOf(List(MAX_PHOTOS) { (MAX_PHOTOS - it) * 7_200L }) { 9 to 16 }, 1440)
        val last = timeline.rows - 1
        assertTrue(timeline.height > timeline.rowBottom(last))
        assertEquals(timeline.rowStart(last), timeline.indexAt(1, timeline.rowTop(last) + 1))
    }
}
