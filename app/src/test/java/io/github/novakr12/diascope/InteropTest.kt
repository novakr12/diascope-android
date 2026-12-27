package io.github.novakr12.diascope

import android.net.http.HttpResponseCache
import android.os.CancellationSignal
import android.os.Looper
import android.os.ParcelFileDescriptor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit

private const val DAY = 1_749_772_800L
private val LINK = Regex(":([0-9]+)/open#token=([0-9a-f]{32})&cert=([0-9a-f]{32})")

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class InteropTest {
    private val program = System.getenv("DIASCOPE_BIN")
    private val root = Files.createTempDirectory("diascope-interop").toFile()
    private val library = File(root, "library")
    private val sea = jpeg(1200, 800)
    private lateinit var gallery: ComputerGallery
    private lateinit var computer: Process

    @Before
    fun start() {
        assumeTrue("DIASCOPE_BIN is not set", program != null)
        save("trips/sea & sun/ü 100%.jpg", sea, DAY)
        save("trips/hill.jpg", jpeg(300, 400), DAY - 86_400)
        save("clip.mp4", ByteArray(5_000) { it.toByte() }, DAY - 3 * 86_400)
        val port = ServerSocket(0).use { it.localPort }
        val sharePort = generateSequence { ServerSocket(0).use { it.localPort } }.first { it != port }
        val serve = listOf("--serve", "--host", "127.0.0.1", "--port", "$port", "--cache-dir", "$root/cache")
        val arguments = serve + listOf("--share", "--share-port", "$sharePort", "$library")
        val builder = ProcessBuilder(listOf(program!!) + arguments)
            .redirectErrorStream(true)
            .redirectOutput(File(root, "log"))
        builder.environment().run {
            clear()
            put("PATH", "/usr/bin:/bin")
            put("HOME", "$root")
        }
        computer = builder.start()
        waitFor { LINK.containsMatchIn(File(root, "log").readText()) }
        val (shared, token, cert) = LINK.find(File(root, "log").readText())!!.destructured
        gallery = ComputerGallery(RuntimeEnvironment.getApplication(), Address("127.0.0.1", shared.toInt(), token, cert))
        waitFor { gallery.list(Query(), null).size == 3 }
    }

    @After
    fun stop() {
        if (::computer.isInitialized) computer.destroyForcibly().waitFor()
        HttpResponseCache.getInstalled()?.delete()
        root.deleteRecursively()
    }

    private fun save(path: String, content: ByteArray, time: Long) = File(library, path).run {
        parentFile!!.mkdirs()
        writeBytes(content)
        setLastModified(time * 1000)
    }

    private fun waitFor(isDone: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (true) {
            val isReady = try {
                isDone()
            } catch (_: IOException) {
                false
            }
            if (isReady) return
            val log = File(root, "log").readText()
            assertTrue("the computer stopped: $log", computer.isAlive)
            assertTrue("nothing happened: $log", System.nanoTime() < end)
            Thread.sleep(50)
        }
    }

    @Test
    fun theLibraryIsListedAndFiltered() {
        val photos = gallery.list(Query(), null)
        assertEquals(listOf(1200 to 800, 300 to 400), List(2) { photos.widths[it] to photos.heights[it] })
        assertEquals(listOf(false, false, true), List(3, photos::isVideo))
        assertSame(photos, gallery.list(Query(), photos))

        fun ids(query: Query) = gallery.list(query, null).ids.toList()
        val (first, second, video) = photos.ids.toList()
        assertEquals(listOf(first, second), ids(Query(kind = Kind.PHOTOS)))
        assertEquals(listOf(video), ids(Query(kind = Kind.VIDEOS)))
        assertEquals(listOf(first), ids(Query(folder = "trips/sea & sun")))
        assertEquals(listOf(first), ids(Query(search = "100%")))
        assertEquals(emptyList<Long>(), ids(Query(search = "nothing")))
        assertTrue(gallery.folders().any { it.path == "trips/sea & sun" })
        val status = gallery.status()
        assertEquals(2 to 1, status.photos to status.videos)
    }

    @Test
    fun onlyTheKeyOpensTheLibrary() {
        for (token in listOf("", "0".repeat(32))) {
            val stranger = ComputerGallery(RuntimeEnvironment.getApplication(), gallery.address.copy(token = token))
            val problem = assertThrows(AnswerProblem::class.java) { stranger.list(Query(), null) }
            assertEquals(401, problem.code)
        }
    }

    @Test
    fun anotherCertificateIsRefusedBeforeTheKeyIsSent() {
        val stranger = ComputerGallery(RuntimeEnvironment.getApplication(), gallery.address.copy(cert = "0".repeat(32)))
        val problem = assertThrows(IOException::class.java) { stranger.list(Query(), null) }
        assertTrue("$problem", generateSequence<Throwable>(problem) { it.cause }.any { it is CertificateException })
    }

    @Test
    fun aLinkThatEndedAsksForANewOne() {
        val model = GalleryModel(RuntimeEnvironment.getApplication())
        fun problem(): Problem? {
            shadowOf(Looper.getMainLooper()).idle()
            return model.shelf(Place.COMPUTER).state.value.problem
        }
        model.connect(gallery.address.copy(cert = "0".repeat(32)))
        waitFor { problem() != null }
        assertEquals(Problem.EXPIRED, problem())
        model.connect(gallery.address)
        waitFor { model.shelf(Place.COMPUTER).state.value.listing?.photos?.size == 3 || problem() != null }
        assertEquals(null, problem())
    }

    @Test
    fun picturesDetailsAndOriginalsArrive() {
        val photo = gallery.list(Query(), null)[0]
        val signal = CancellationSignal()
        val thumbnail = gallery.thumbnail(photo, 150, 100, signal)
        assertEquals(150 to 100, thumbnail.width to thumbnail.height)
        val picture = gallery.picture(photo, 900, 600, signal)
        assertEquals(900 to 600, picture.width to picture.height)
        val details = gallery.details(photo)
        assertEquals("trips/sea & sun/ü 100%.jpg", details.path)
        assertEquals(sea.size.toLong(), details.size)
        val original = gallery.original(photo, signal)
        assertArrayEquals(sea, ParcelFileDescriptor.AutoCloseInputStream(original).use { it.readBytes() })
    }

    @Test
    fun videosCanBeReadInParts() {
        val video = gallery.list(Query(), null)[2]
        val (address, headers) = gallery.video(video)
        val connection = URL("$address").openConnection() as HttpURLConnection
        headers.forEach(connection::setRequestProperty)
        connection.setRequestProperty("Range", "bytes=1000-1999")
        assertEquals(206, connection.responseCode)
        assertEquals("bytes 1000-1999/5000", connection.getHeaderField("Content-Range"))
        assertArrayEquals(ByteArray(1000) { (it + 1000).toByte() }, connection.inputStream.use { it.readBytes() })
    }

    @Test
    fun changesOnTheComputerShowUp() {
        val before = gallery.list(Query(), null)
        save("new.jpg", jpeg(500, 500), DAY + 60)
        waitFor { gallery.list(Query(), before).size == 4 }
        val after = gallery.list(Query(), before)
        assertNotSame(before, after)
        assertEquals(500, after.widths[0])
        File(library, "trips/hill.jpg").delete()
        waitFor { gallery.list(Query(), after).size == 3 }
        assertFalse(gallery.list(Query(), null).ids.contains(before.ids[1]))
    }

    @Test
    fun aPhotoThatIsGoneIsAProblem() {
        val gone = Photo(0xabc, DAY, 1, 10, 10, NOT_A_VIDEO)
        val problem = assertThrows(AnswerProblem::class.java) { gallery.details(gone) }
        assertEquals(404, problem.code)
        assertThrows(AnswerProblem::class.java) { gallery.thumbnail(gone, 10, 10, CancellationSignal()) }
    }
}
