package io.github.novakr12.diascope

import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

private const val SIDE = 100
private const val BITMAP_BYTES = SIDE * SIDE * 4

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThumbnailsTest {
    private class Request(val id: Long, val width: Int, val height: Int, val signal: CancellationSignal)

    private class RecordingGallery : Gallery {
        val requests = mutableListOf<Request>()
        val bitmaps = mutableListOf<Bitmap>()
        val broken = mutableSetOf<Long>()

        override fun thumbnail(photo: Photo, width: Int, height: Int, signal: CancellationSignal): Bitmap {
            requests += Request(photo.id, width, height, signal)
            if (photo.id in broken) throw IOException()
            return Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888).also { bitmaps += it }
        }

        override fun list(query: Query, known: Photos?): Photos = throw IOException()
        override fun folders(): List<Folder> = throw IOException()
        override fun picture(photo: Photo, width: Int, height: Int, signal: CancellationSignal) = throw IOException()
        override fun original(photo: Photo, signal: CancellationSignal): ParcelFileDescriptor = throw IOException()
        override fun details(photo: Photo): Details = throw IOException()
        override fun video(photo: Photo): Pair<Uri, Map<String, String>> = throw IOException()
        override fun share(photo: Photo, signal: CancellationSignal, together: List<Photo>): SharedFile = throw IOException()
    }

    private val work = ArrayDeque<Runnable>()
    private val gallery = RecordingGallery()
    private val timeline = Timeline(photosOf(List(200) { 5_000L }), 1080, Spacing(2f, 1f))
    private var loaded = 0

    private fun thumbnails(limit: Int = 100 * BITMAP_BYTES) =
        Thumbnails(limit, work::add, Runnable::run).also { it.onFinished = { loaded++ } }

    private fun Thumbnails.show(first: Int, last: Int) = show(gallery, timeline, first, last)

    private fun finishAll() {
        while (work.isNotEmpty()) work.removeFirst().run()
    }

    private fun Thumbnails.shown(ids: IntRange) = ids.count { get(it.toLong(), 1) != null }

    @Test
    fun visiblePhotosComeFirstThenTheNearestOnBothSides() {
        thumbnails().show(20, 26)
        finishAll()
        val expected = (21L..26L) + listOf(27L, 20L, 28L, 19L, 29L, 18L, 30L, 17L, 31L, 16L, 32L, 15L)
        assertEquals(expected, gallery.requests.map(Request::id))
        assertEquals(expected.size, loaded)
    }

    @Test
    fun onlyFourAreLoadedAtATime() {
        val thumbnails = thumbnails()
        thumbnails.show(0, 12)
        assertEquals(4, work.size)
        work.removeFirst().run()
        assertEquals(4, work.size)
    }

    @Test
    fun whatScrolledAwayIsCancelledAndNeverDecoded() {
        val thumbnails = thumbnails()
        thumbnails.show(0, 4)
        thumbnails.show(100, 104)
        finishAll()
        assertTrue(gallery.requests.all { it.id in 97..108 })
        assertEquals(0, thumbnails.shown(1..10))
        assertEquals(4, thumbnails.shown(101..104))
    }

    @Test
    fun aThumbnailThatComesTooLateIsReleased() {
        val late = mutableListOf<Runnable>()
        val thumbnails = Thumbnails(100 * BITMAP_BYTES, work::add, late::add)
        thumbnails.show(0, 1)
        work.removeFirst().run()
        thumbnails.show(100, 101)
        late.removeAt(0).run()
        assertTrue(gallery.bitmaps.single().isRecycled)
        assertNull(thumbnails.get(1, 1))
        assertEquals(0, thumbnails.bytes)
    }

    @Test
    fun theCacheStaysBelowItsLimitAndKeepsTheVisibleOnes() {
        val thumbnails = thumbnails(20 * BITMAP_BYTES)
        for (first in 0..150 step 5) {
            thumbnails.show(first, first + 10)
            finishAll()
            assertTrue(thumbnails.bytes <= 20 * BITMAP_BYTES)
            assertEquals(10, thumbnails.shown(first + 1..first + 10))
        }
        assertEquals(gallery.bitmaps.count { !it.isRecycled } * BITMAP_BYTES, thumbnails.bytes)
    }

    @Test
    fun aFullCacheDoesNotLoadInCircles() {
        val thumbnails = thumbnails(5 * BITMAP_BYTES)
        thumbnails.show(50, 60)
        finishAll()
        assertTrue(gallery.requests.size < 20)
        assertTrue(thumbnails.bytes <= 5 * BITMAP_BYTES)
    }

    @Test
    fun aBrokenPhotoIsTriedAgainOnlyWhenAsked() {
        gallery.broken += 3
        val thumbnails = thumbnails()
        thumbnails.show(0, 5)
        finishAll()
        thumbnails.show(1, 6)
        finishAll()
        assertEquals(1, gallery.requests.count { it.id == 3L })
        assertNull(thumbnails.get(3, 1))
        gallery.broken.clear()
        thumbnails.forgetFailures()
        thumbnails.show(1, 6)
        finishAll()
        assertNotNull(thumbnails.get(3, 1))
    }

    @Test
    fun aFailureIsReportedAndForgottenOnceItScrolledAway() {
        gallery.broken += 3
        val thumbnails = thumbnails()
        var failed = 0
        thumbnails.onFinished = { isBroken -> if (isBroken) failed++ }
        thumbnails.show(0, 5)
        finishAll()
        assertEquals(1, failed)
        gallery.broken.clear()
        thumbnails.show(100, 105)
        finishAll()
        thumbnails.show(0, 5)
        finishAll()
        assertNotNull(thumbnails.get(3, 1))
    }

    @Test
    fun trimmingEmptiesTheCacheAndTheNextLookFillsItAgain() {
        val thumbnails = thumbnails()
        thumbnails.show(0, 5)
        finishAll()
        thumbnails.trimTo(0)
        assertEquals(0, thumbnails.bytes)
        assertTrue(gallery.bitmaps.all(Bitmap::isRecycled))
        thumbnails.show(0, 5)
        finishAll()
        assertEquals(5, thumbnails.shown(1..5))
    }

    @Test
    fun aChangedPhotoGetsANewThumbnail() {
        val thumbnails = thumbnails()
        thumbnails.show(0, 1)
        finishAll()
        assertNotNull(thumbnails.get(1, 1))
        assertNull(thumbnails.get(1, 2))
    }

    @Test
    fun thumbnailsAreAskedForInTheSizeOfTheirTile() {
        thumbnails().show(0, 1)
        finishAll()
        val request = gallery.requests.first()
        assertEquals(timeline.rowHeight(0).coerceAtMost(512), request.height)
        assertTrue(request.width <= 512)
        assertFalse(request.signal.isCanceled)
    }
}
