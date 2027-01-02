package io.github.novakr12.diascope

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FavoritesAndSelectionTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun unstarredIdsAreNotFavoritesAndTogglingTwiceRemovesOne() {
        val store = FavoritesStore(context)
        assertFalse(store.isStarred("1"))
        assertEquals(emptySet<String>(), store.all())

        assertTrue(store.toggle("1"))
        assertTrue(store.isStarred("1"))
        assertEquals(setOf("1"), store.all())

        assertFalse(store.toggle("1"))
        assertFalse(store.isStarred("1"))
        assertEquals(emptySet<String>(), store.all())
    }

    @Test
    fun favoritesAreTrackedIndependently() {
        val store = FavoritesStore(context)
        assertTrue(store.toggle("1"))
        assertTrue(store.toggle("2"))
        assertTrue(store.toggle("3"))
        assertEquals(setOf("1", "2", "3"), store.all())

        assertFalse(store.toggle("2"))
        assertEquals(setOf("1", "3"), store.all())
        assertTrue(store.isStarred("1"))
        assertFalse(store.isStarred("2"))
        assertTrue(store.isStarred("3"))

        assertFalse(store.toggle("1"))
        assertFalse(store.toggle("3"))
        assertEquals(emptySet<String>(), store.all())
    }

    @Test
    fun filteringKeepsTheChosenPhotosInTheirOrderWithAlignedColumns() {
        val photos = samplePhotos()
        val kept = photos.filterByIds(setOf("40", "10"))

        assertEquals(2, kept.size)
        assertArrayEquals(longArrayOf(10, 40), kept.ids)
        assertArrayEquals(longArrayOf(4_000, 1_000), kept.takenAt)
        assertArrayEquals(longArrayOf(1, 4), kept.versions)
        assertArrayEquals(intArrayOf(4_000, 800), kept.widths)
        assertArrayEquals(intArrayOf(3_000, 600), kept.heights)
        assertArrayEquals(intArrayOf(NOT_A_VIDEO, 5_000), kept.durations)
        assertFalse(kept.isVideo(0))
        assertTrue(kept.isVideo(1))
        assertEquals("sample", kept.tag)
    }

    @Test
    fun filteringWithoutAMatchGivesAnEmptyList() {
        val photos = samplePhotos()
        for (chosen in listOf(emptySet<String>(), setOf("nope"), setOf("-10"), setOf("0010"))) {

            val kept = photos.filterByIds(chosen)
            assertEquals("chosen=$chosen", 0, kept.size)
            assertArrayEquals(LongArray(0), kept.ids)
            assertArrayEquals(LongArray(0), kept.takenAt)
            assertArrayEquals(LongArray(0), kept.versions)
            assertArrayEquals(IntArray(0), kept.widths)
            assertArrayEquals(IntArray(0), kept.heights)
            assertArrayEquals(IntArray(0), kept.durations)
        }
    }

    @Test
    fun selectedTilesAreCountedListedAndAnnounced() {
        val view = TimelineView(context, null)
        val counts = mutableListOf<Int>()
        view.onSelectionChanged = counts::add

        view.toggleSelection(0)
        view.toggleSelection(2)
        assertEquals(2, view.selectionCount)
        assertEquals(listOf(0, 2), view.selectedSnapshot())
        assertEquals(listOf(1, 2), counts)

        view.toggleSelection(0)
        assertEquals(1, view.selectionCount)
        assertEquals(listOf(2), view.selectedSnapshot())
        assertEquals(listOf(1, 2, 1), counts)
    }

    @Test
    fun clearingRemovesEverySelectedTile() {
        val view = TimelineView(context, null)
        val counts = mutableListOf<Int>()
        view.onSelectionChanged = counts::add
        view.toggleSelection(0)
        view.toggleSelection(2)
        counts.clear()

        view.clearSelection()
        assertEquals(0, view.selectionCount)
        assertEquals(emptyList<Int>(), view.selectedSnapshot())
        assertEquals(listOf(0), counts)

        view.clearSelection()
        assertEquals(listOf(0), counts)
    }

    private fun samplePhotos() = Photos(
        longArrayOf(10, 20, 30, 40),
        longArrayOf(4_000, 3_000, 2_000, 1_000),
        longArrayOf(1, 2, 3, 4),
        intArrayOf(4_000, 3_000, 1_920, 800),
        intArrayOf(3_000, 4_000, 1_080, 600),
        intArrayOf(NOT_A_VIDEO, 60_000, NOT_A_VIDEO, 5_000),
        "sample",
    )
}
