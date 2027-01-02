package io.github.novakr12.diascope

import android.net.http.HttpResponseCache
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowHttpResponseCache
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Random
import kotlin.concurrent.thread

private const val LIST =
    """{"items":[["ffffffffffffffff",1749771000,1749771000123456789,4000,3000,-1],["0000000000000001",0,5,0,0,0]]}"""
private const val TOKEN = "0123456789abcdef0123456789abcdef"

/** Fails like the real cache does while its folder does not exist. */
@Implements(HttpResponseCache::class)
class MissingFolderCache : ShadowHttpResponseCache() {
    @Implementation
    override fun delete() {
        super.delete()
        throw IOException("not a readable directory")
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ComputerTest {
    private val opened = mutableListOf<FakeComputer>()
    private val photo = Photo(0xabc, 1_749_771_000, 7, 4000, 3000, NOT_A_VIDEO)

    private fun computer(token: String = "", answer: (Question) -> Answer) = FakeComputer(answer, token).also(opened::add)

    private fun galleryOf(computer: FakeComputer) = ComputerGallery(RuntimeEnvironment.getApplication(), computer.address)

    private fun gallery(answer: (Question) -> Answer) = galleryOf(computer(answer = answer))

    private fun ComputerGallery.thumbnail() = thumbnail(photo, 100, 75, CancellationSignal())

    @After
    fun stop() {
        opened.forEach(FakeComputer::close)
        HttpResponseCache.getInstalled()?.delete()
        // FileProvider remembers the cache folder of the test before
        ReflectionHelpers.getStaticField<MutableMap<*, *>>(FileProvider::class.java, "sCache").clear()
    }

    @Test
    fun readsTheListAndKeepsItWhenNothingChanged() {
        val computer = computer { question ->
            val tag = "\"one\""
            if (question.headers["if-none-match"] == tag) Answer(code = 304)
            else Answer(LIST.toByteArray(), headers = mapOf("ETag" to tag))
        }
        val photos = galleryOf(computer).list(Query("a b/ü&c", "100%", Kind.VIDEOS), null)
        assertEquals("/api/timeline?folder=a%20b%2F%C3%BC%26c&q=100%25&kind=video", computer.questions[0].path)
        assertArrayEquals(longArrayOf(-1, 1), photos.ids)
        assertEquals("ffffffffffffffff", idText(photos.ids[0]))
        assertEquals(1_749_771_000_123_456_789, photos.versions[0])
        assertFalse(photos.isVideo(0))
        assertTrue(photos.isVideo(1))
        assertSame(photos, galleryOf(computer).list(Query(), photos))
    }

    @Test
    fun errorCodesAreReported() {
        for (code in listOf(204, 304, 403, 404, 500, 503)) {
            val problem = assertThrows(AnswerProblem::class.java) { gallery { Answer(code = code) }.list(Query(), null) }
            assertEquals(code, problem.code)
        }
    }

    @Test
    fun theShareTokenTravelsWithEveryRequest() {
        val computer = computer(TOKEN) { question ->
            when {
                question.path.startsWith("/api/timeline") -> Answer(LIST)
                question.path.startsWith("/api/status") -> Answer("""{"total_photos":7,"total_videos":2,"root":"/home/ana"}""")
                else -> Answer(jpeg(200, 150), "image/jpeg")
            }
        }
        val gallery = galleryOf(computer)
        gallery.list(Query(), null)
        assertEquals(7, gallery.status().photos)
        assertEquals(100 to 75, gallery.thumbnail().let { bitmap -> bitmap.width to bitmap.height })
        assertEquals(
            mapOf("/api/timeline" to TOKEN, "/api/status" to TOKEN, "/api/thumb/0000000000000abc" to TOKEN),
            computer.questions.associate { it.path.substringBefore('?') to it.token },
        )
        val (uri, headers) = gallery.video(photo)
        assertEquals("http://${computer.address}/api/original/0000000000000abc?v=7", uri.toString())
        assertEquals(TOKEN, headers["X-Diascope-Token"])

        val plain = computer { Answer(LIST) }
        galleryOf(plain).list(Query(), null)
        assertNull(plain.questions.single().token)
    }

    @Test
    fun aRefusedTokenIsA401Problem() {
        val gallery = gallery { Answer(code = 401) }
        assertEquals(401, assertThrows(AnswerProblem::class.java) { gallery.list(Query(), null) }.code)
        assertEquals(401, assertThrows(AnswerProblem::class.java) { gallery.status() }.code)
        assertEquals(401, assertThrows(AnswerProblem::class.java) { gallery.folders() }.code)
        assertEquals(401, assertThrows(AnswerProblem::class.java) { gallery.details(photo) }.code)
        assertEquals(401, assertThrows(AnswerProblem::class.java) { gallery.thumbnail() }.code)
    }

    @Test
    fun aRedirectIsNeverFollowed() {
        val other = computer { Answer(LIST) }
        for (code in listOf(301, 302, 303, 307, 308)) {
            val gallery = gallery { Answer(code = code, headers = mapOf("Location" to other.address.url + "/api/timeline")) }
            assertThrows(AnswerProblem::class.java) { gallery.list(Query(), null) }
            assertThrows(AnswerProblem::class.java) { gallery.thumbnail() }
            assertThrows(AnswerProblem::class.java) { gallery.original(photo, CancellationSignal()) }
        }
        assertTrue(other.questions.isEmpty())
    }

    @Test
    fun anAnswerThatIsCutOffIsAProblem() {
        val half = LIST.toByteArray().copyOf(LIST.length / 2)
        assertThrows(IOException::class.java) { gallery { Answer(half) }.list(Query(), null) }
        assertThrows(IOException::class.java) { gallery { Answer(half, length = 5_000) }.list(Query(), null) }
        assertThrows(IOException::class.java) { gallery { Answer(jpeg(80, 60), "image/jpeg", length = 90_000) }.thumbnail() }
    }

    @Test
    fun hugeAnswersAreRefused() {
        val lie = gallery { Answer(LIST.toByteArray(), length = 1L shl 40) }
        assertThrows(TooLarge::class.java) { lie.list(Query(), null) }
        val endless = gallery { Answer(ByteArray(9 shl 20), "image/jpeg", length = null) }
        assertThrows(TooLarge::class.java) { endless.thumbnail() }
        val original = gallery { if ("media" in it.path) Answer("{}") else Answer(length = 1L shl 40) }
        assertThrows(TooLarge::class.java) { original.original(photo, CancellationSignal()) }
    }

    @Test
    fun aComputerThatIsOffIsAProblem() {
        val computer = computer { Answer(LIST) }
        computer.close()
        assertThrows(IOException::class.java) { galleryOf(computer).list(Query(), null) }
    }

    @Test
    fun aSlowAnswerCanBeCancelled() {
        val gallery = gallery { Answer(jpeg(80, 60), "image/jpeg", delay = 10_000) }
        val signal = CancellationSignal()
        thread {
            Thread.sleep(300)
            signal.cancel()
        }
        val start = System.nanoTime()
        assertThrows(Exception::class.java) { gallery.thumbnail(photo, 100, 75, signal) }
        assertTrue(System.nanoTime() - start < 5_000_000_000)
    }

    @Test
    fun whatWasCancelledBeforeTheAnswerIsNotDownloaded() {
        val computer = computer { if ("media" in it.path) Answer("{}") else Answer(ByteArray(32 shl 20), "image/jpeg") }
        val signal = CancellationSignal().apply { cancel() }
        assertThrows(OperationCanceledException::class.java) { galleryOf(computer).original(photo, signal) }
        assertFalse(File(RuntimeEnvironment.getApplication().cacheDir, "originals/0000000000000abc-7").exists())
    }

    @Test
    fun onlyJpegIsAPicture() {
        val bitmap = gallery { Answer(jpeg(480, 360), "image/jpeg") }.thumbnail()
        assertEquals(100 to 75, bitmap.width to bitmap.height)
        assertThrows(OddAnswer::class.java) { gallery { Answer("<svg/>".toByteArray(), "image/svg+xml") }.thumbnail() }
        assertThrows(IOException::class.java) { gallery { Answer("no jpeg".toByteArray(), "image/jpeg") }.thumbnail() }
        assertThrows(IOException::class.java) { gallery { Answer(jpeg(5_000, 10), "image/jpeg") }.thumbnail() }
    }

    @Test
    fun anOriginalIsFetchedOnceAndKeepsASafeName() {
        val computer = computer {
            if ("media" in it.path) Answer("""{"filename":"../../evil\u0000/IMG 1.jpg","size_bytes":3}""")
            else Answer("jpg".toByteArray(), "image/jpeg")
        }
        val gallery = galleryOf(computer)
        repeat(2) {
            val file = gallery.original(photo, CancellationSignal())
            assertEquals("jpg", ParcelFileDescriptor.AutoCloseInputStream(file).use { it.reader().readText() })
        }
        assertEquals(1, computer.questions.count { it.path == "/api/original/0000000000000abc?v=7" })
        val shared = gallery.share(photo, CancellationSignal())
        assertEquals("image/jpeg", shared.type)
        assertEquals("_.._evil _IMG 1.jpg", shared.uri.lastPathSegment)
        gallery.forget()
        gallery.original(photo, CancellationSignal()).close()
        assertEquals(2, computer.questions.count { it.path.startsWith("/api/original") })
    }

    @Test
    fun filesSharedTogetherAreNotRemovedForEachOther() {
        val gallery = gallery { if ("media" in it.path) Answer("{}") else Answer("jpg".toByteArray(), "image/jpeg") }
        val photos = List(4) { Photo(it + 1L, 0, 1, 0, 0, 1) }
        val originals = File(RuntimeEnvironment.getApplication().cacheDir, "originals")
        val files = photos.take(3).mapIndexed { index, photo ->
            val folder = File(originals, "${idText(photo.id)}-1").apply { mkdirs() }
            val file = File(folder, "a.mp4")
            RandomAccessFile(file, "rw").use { it.setLength(if (index < 2) 256L shl 20 else 1) }
            folder.setLastModified(1_000_000L * (index + 1))
            file
        }
        val together = listOf(photos[0], photos[1], photos[3])
        assertThrows(TooLarge::class.java) { gallery.share(photos[3], CancellationSignal(), together) }
        assertEquals(listOf(true, true), files.take(2).map(File::exists))

        gallery.share(photos[3], CancellationSignal(), listOf(photos[1], photos[3]))
        assertEquals(listOf(false, true), files.take(2).map(File::exists))
    }

    @Test
    @Config(shadows = [MissingFolderCache::class])
    fun aComputerWithoutSavedThumbnailsCanBeForgotten() {
        gallery { Answer(code = 404) }.forget()
        assertNull(HttpResponseCache.getInstalled())
    }

    @Test
    fun clearingTheCacheClosesItAndWaitsForADownload() {
        val app = RuntimeEnvironment.getApplication()
        var clearing: Thread? = null
        var hasWaited = false
        val gallery = gallery {
            when {
                "media" in it.path -> Answer("{}")
                "thumb" in it.path -> Answer(jpeg(80, 60), "image/jpeg")
                else -> {
                    clearing = thread { ComputerGallery.clearCache(app) }.also { clear -> clear.join(300) }
                    hasWaited = clearing?.isAlive == true
                    Answer("jpg".toByteArray(), "image/jpeg")
                }
            }
        }
        gallery.thumbnail()
        gallery.share(photo, CancellationSignal())
        clearing?.join()
        assertTrue(hasWaited)
        assertNull(HttpResponseCache.getInstalled())
        assertEquals(emptyList<String>(), app.cacheDir.list().orEmpty().toList())
    }

    @Test
    fun detailsFoldersAndCountsAreRead() {
        val gallery = gallery {
            when (it.path) {
                "/api/folders" -> Answer("""[{"path":"","name":"/","count":9},{"path":"a","name":"a","count":3,"more":[1]},{"x":1}]""")
                "/api/status" -> Answer("""{"total_photos":7,"total_videos":2,"root":"/home/ana","version":"1"}""")
                else -> Answer("""{"filename":"a.jpg","rel_path":"b/a.jpg","size_bytes":5,"iso":200,"camera_make":"Fuji","camera_model":"Fuji X","aperture":null}""")
            }
        }
        assertEquals(listOf("" to 9, "a" to 3), gallery.folders().map { it.path to it.count })
        val status = gallery.status()
        assertEquals(listOf(7, 2, "/home/ana"), listOf(status.photos, status.videos, status.root))
        val details = gallery.details(photo)
        assertEquals(listOf("a.jpg", "b/a.jpg", "Fuji X", "", 200), listOf(details.name, details.path, details.camera, details.aperture, details.iso))
        val rows = detailRows(photo, details).toMap()
        assertEquals("b", rows[R.string.detail_path])
        assertFalse(R.string.detail_aperture in rows)
    }

    @Test
    fun oddListsAreAProblemAndNeverACrash() {
        val id = "0123456789abcdef"
        val odd = listOf(
            "", "null", "[]", "{}", "5", "<html>", """{"items":{}}""", """{"items":[5]}""", """{"items":[[]]}""",
            """{"items":[["$id"]]}""", """{"items":[["$id",1,2,3,4,"x"]]}""", """{"items":[["$id",1.5,2,3,4,-1]]}""",
            """{"items":[["$id",1e99,2,3,4,-1]]}""", """{"items":[["zzzzzzzzzzzzzzzz",1,2,3,4,-1]]}""",
            """{"items":[["$id",1,2,3,4,-1]""", "[".repeat(100_000), """{"items":[""" + "[".repeat(100_000),
        )
        for (text in odd) {
            assertThrows(text.take(60), IOException::class.java) { readTimeline(text.byteInputStream(), "") }
        }
        for (text in listOf("{}", "[5]", "[[]]", "[{", "[{\"path\":\"a\"")) {
            assertThrows(text, IOException::class.java) { readFolders(text.byteInputStream()) }
        }
        val strange = """{"new":{"a":[1]},"items":[["short",1,2,3,4,-1],["$id",-5,-1,-9,99999999999,-7,"more"]],"end":1}"""
        val photos = readTimeline(strange.byteInputStream(), "")
        assertEquals(1, photos.size)
        val item = photos[0]
        assertEquals(listOf(0L, 0, Int.MAX_VALUE, -1), listOf(item.takenAt, item.width, item.height, item.duration))
    }

    @Test
    fun randomDamageNeverCrashesTheReader() {
        val random = Random(5)
        repeat(5_000) {
            val bytes = LIST.toByteArray()
            repeat(1 + random.nextInt(4)) { bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte() }
            try {
                Timeline(readTimeline(bytes.inputStream(), ""), 1080, Spacing(2f, 1f))
            } catch (_: IOException) {
            } catch (problem: Throwable) {
                fail("$problem for ${bytes.decodeToString()}")
            }
        }
    }

    @Test
    fun fileNamesCannotLeaveTheirFolder() {
        for (name in listOf("", ".", "..", "/", "...", " ")) assertEquals("file", safeFileName(name).trim('_').ifEmpty { "file" })
        assertEquals("a_b.jpg", safeFileName("a/b.jpg"))
        for (letter in listOf("x", "\u0436", "\u5bb6", "\ud83c\udf05")) {
            val name = safeFileName(letter.repeat(300) + ".jpg")
            assertTrue(name.endsWith("$letter.jpg"))
            assertTrue(name.toByteArray().size <= 255)
        }
    }
}
