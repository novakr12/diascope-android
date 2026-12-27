package io.github.novakr12.diascope

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random

class PhotosTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun mixedDatesAreSortedNewestFirstAndEqualOnesKeepTheirOrder() {
        val photos = photosOf(listOf(50, 90, 0, 90, -4, Long.MAX_VALUE, LAST_SECOND))
        assertArrayEquals(longArrayOf(LAST_SECOND, 90, 90, 50, 0, 0, 0), photos.takenAt)
        assertArrayEquals(longArrayOf(7, 2, 4, 1, 3, 5, 6), photos.ids)
    }

    @Test
    fun everyPhotoIsFoundAndOthersLeadToTheNextOlderOne() {
        val photos = photosOf(listOf(90, 90, 90, 50, 50, 10, 0, 0))
        for (index in 0 until photos.size) {
            assertEquals(index, photos.positionOf(photos.ids[index], photos.takenAt[index]))
        }
        assertEquals(-1, photos.positionOf(99, 50))
        assertEquals("the date changed", 1, photos.positionOf(photos.ids[1], 50))
        assertEquals(3, photos.positionOrOlder(99, 90))
        assertEquals(5, photos.positionOrOlder(99, 40))
        assertEquals(0, photos.positionOrOlder(99, 1_000))
        assertEquals(8, photos.positionOrOlder(99, 0))
    }

    @Test
    fun aSavedListComesBackAsItWas() {
        val file = File(folder.root, "phone.list")
        for (count in listOf(0, 1, 5_000)) {
            val saved = library(count).let {
                Photos(it.ids, it.takenAt, it.versions, it.widths, it.heights, it.durations, "\"tag-é\"")
            }
            saved.writeTo(file)
            val read = checkNotNull(readPhotos(file))
            assertTrue(read.hasSamePhotosAs(saved))
            assertEquals(saved.tag, read.tag)
        }
    }

    @Test
    fun aDamagedListIsIgnored() {
        val file = File(folder.root, "phone.list")
        library(200).writeTo(file)
        val whole = file.readBytes()
        val random = Random(3)
        assertNull(readPhotos(File(folder.root, "missing.list")))
        for (length in listOf(0, 5, 23, 24, whole.size / 2, whole.size - 1)) {
            file.writeBytes(whole.copyOf(length))
            assertNull("$length bytes", readPhotos(file))
        }
        repeat(300) {
            val damaged = whole.copyOf()
            val position = random.nextInt(damaged.size)
            damaged[position] = (damaged[position] + 1 + random.nextInt(255)).toByte()
            file.writeBytes(damaged)
            assertNull("byte $position", readPhotos(file))
        }
        file.writeBytes(whole)
        assertNotNull(readPhotos(file))
    }

    @Test
    fun theListStopsAtItsLimit() {
        val photos = PhotosBuilder()
        repeat(MAX_PHOTOS + 5) { photos.add(it.toLong(), 1, 1, 1, 1, NOT_A_VIDEO) }
        assertTrue(photos.isFull)
        assertEquals(MAX_PHOTOS, photos.build().size)
    }
}
