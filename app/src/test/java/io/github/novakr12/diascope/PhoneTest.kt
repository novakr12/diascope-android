package io.github.novakr12.diascope

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.TimeZone

private const val PHOTO = 1
private const val VIDEO = 3

class FakePhone : ContentProvider() {
    var rows: List<Map<String, Any?>>? = emptyList()
    var condition = ""
    var values = emptyList<String>()

    override fun query(uri: Uri, columns: Array<String>?, where: String?, args: Array<String>?, order: String?): Cursor? {
        condition = where.orEmpty()
        values = args.orEmpty().toList()
        val names = columns.orEmpty()
        return MatrixCursor(names).also { cursor ->
            for (row in rows ?: return null) cursor.addRow(names.map(row::get))
        }
    }

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, where: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0
}

fun fakePhone(): FakePhone = Robolectric.buildContentProvider(FakePhone::class.java).create("media").get()

fun phoneRow(id: Long, taken: Long, type: Int = PHOTO, turned: Int = 0, album: String = "1") = mapOf(
    "_id" to id,
    "media_type" to type,
    "datetaken" to taken,
    "date_modified" to 1_700_000_000L,
    "width" to 4000,
    "height" to 3000,
    "orientation" to turned,
    "duration" to if (type == VIDEO) 5_000 else null,
    "bucket_id" to album,
    "bucket_display_name" to "Album $album",
)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhoneTest {
    private lateinit var phone: FakePhone
    private lateinit var gallery: PhoneGallery

    @Before
    fun connect() {
        phone = fakePhone()
        gallery = PhoneGallery(RuntimeEnvironment.getApplication().contentResolver)
    }

    @Test
    fun photosHaveLocalTimeAndTheSizeTheyAreSeenIn() {
        val zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("GMT+2"))
        try {
            phone.rows = listOf(phoneRow(1, 0), phoneRow(2, 1_749_771_000_000, turned = 90), phoneRow(3, 1_749_771_001_000, VIDEO))
            val photos = gallery.list(Query(), null)
            assertArrayEquals(longArrayOf(3, 2, 1), photos.ids)
            assertArrayEquals(longArrayOf(1_749_778_201, 1_749_778_200, 1_700_007_200), photos.takenAt)
            assertArrayEquals(intArrayOf(4000, 3000, 4000), photos.widths)
            assertArrayEquals(intArrayOf(5_000, NOT_A_VIDEO, NOT_A_VIDEO), photos.durations)
            assertSame(photos, gallery.list(Query(), photos))
        } finally {
            TimeZone.setDefault(zone)
        }
    }

    @Test
    fun searchesTreatTheirTextAsText() {
        gallery.list(Query("42", "50%_a\\", Kind.PHOTOS), null)
        assertEquals("media_type = 1 AND bucket_id = ? AND _display_name LIKE ? ESCAPE '\\'", phone.condition)
        assertEquals(listOf("42", "%50\\%\\_a\\\\%"), phone.values)
    }

    @Test
    fun albumsAreCounted() {
        phone.rows = listOf(phoneRow(1, 5, album = "7"), phoneRow(2, 4, album = "8"), phoneRow(3, 3, album = "7"))
        val albums = gallery.folders().map { Triple(it.path, it.name, it.count) }
        assertEquals(listOf(Triple("", "", 3), Triple("7", "Album 7", 2), Triple("8", "Album 8", 1)), albums)
    }

    @Test
    fun aMissingAnswerIsAProblem() {
        phone.rows = null
        assertThrows(IOException::class.java) { gallery.list(Query(), null) }
        assertThrows(IOException::class.java) { gallery.folders() }
    }
}
