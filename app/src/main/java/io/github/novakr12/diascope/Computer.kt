package io.github.novakr12.diascope

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.HttpResponseCache
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.util.JsonReader
import android.util.JsonToken
import android.util.MalformedJsonException
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

private const val CONNECT_TIMEOUT = 5_000
private const val READ_TIMEOUT = 15_000
private const val MB = 1024 * 1024L
private const val THUMBNAIL_CACHE = 128 * MB
private const val ORIGINALS_CACHE = 512 * MB
private const val LARGEST_LIST = 32 * MB
private const val LARGEST_ANSWER = 8 * MB
private const val LARGEST_THUMBNAIL = 8 * MB
private const val MOST_FOLDERS = 20_000
private const val LONGEST_TEXT = 1_000
private const val LONGEST_FILE_NAME = 80
private const val ID_LENGTH = 16
private const val JPEG = "image/jpeg"
private const val TOKEN_HEADER = "X-Diascope-Token"

class AnswerProblem(val code: Int) : IOException("The computer answered with $code")
class OddAnswer(cause: Throwable? = null) : IOException("The computer sent an odd answer", cause)
class TooLarge : IOException("The file is too large")

class ComputerStatus(val photos: Int, val videos: Int, val root: String)

class ComputerGallery(private val context: Context, val address: Address) : Gallery {
    private val originals by lazy { File(context.cacheDir, "originals") }
    private val pin by lazy { Pin(address.cert) }

    override fun list(query: Query, known: Photos?): Photos {
        val kind = when (query.kind) {
            Kind.ALL -> ""
            Kind.PHOTOS -> "&kind=photo"
            Kind.VIDEOS -> "&kind=video"
        }
        val path = "/api/timeline?folder=${Uri.encode(query.folder)}&q=${Uri.encode(query.search)}$kind"
        // Reuse the cached timeline on 304 Not Modified so refreshes skip re-parsing the full list.
        return request(path, tag = known?.tag.orEmpty()) { connection ->
            if (connection.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED && known != null) known
            else readTimeline(connection.body(LARGEST_LIST), connection.getHeaderField("ETag").orEmpty().take(LONGEST_TEXT))
        }
    }

    override fun folders(): List<Folder> =
        request("/api/folders") { readFolders(it.body(LARGEST_ANSWER)) }

    fun status(): ComputerStatus = request("/api/status") { connection ->
        val values = readValues(connection.body(LARGEST_ANSWER))
        ComputerStatus(
            photos = values.number("total_photos").toInt(),
            videos = values.number("total_videos").toInt(),
            root = values.text("root"),
        )
    }

    override fun details(photo: Photo): Details = request("/api/media/${idText(photo.id)}") { connection ->
        val values = readValues(connection.body(LARGEST_ANSWER))
        Details(
            name = values.text("filename"),
            path = values.text("rel_path"),
            size = values.number("size_bytes"),
            width = photo.width,
            height = photo.height,
            camera = cameraName(values.text("camera_make"), values.text("camera_model")),
            lens = values.text("lens_model"),
            focalLength = values.text("focal_length"),
            aperture = values.text("aperture"),
            exposure = values.text("exposure"),
            iso = values.number("iso").toInt(),
        )
    }

    override fun thumbnail(photo: Photo, width: Int, height: Int, signal: CancellationSignal) =
        jpeg(photo, "sm", signal, covering(width, height))

    override fun picture(photo: Photo, width: Int, height: Int, signal: CancellationSignal) =
        jpeg(photo, "lg", signal, fitting(width, height))

    private fun jpeg(
        photo: Photo,
        size: String,
        signal: CancellationSignal,
        scaleOf: (Int, Int) -> Float,
    ): Bitmap {
        startCache(context)
        val path = "/api/thumb/${idText(photo.id)}?size=$size&v=${photo.version}"
        val content = request(path, isCached = true, signal = signal) { connection ->
            if (connection.contentType?.substringBefore(';')?.trim() != JPEG) throw OddAnswer()
            connection.body(LARGEST_THUMBNAIL).use(InputStream::readBytes)
        }
        return decodeBytes(content, scaleOf)
    }

    override fun original(photo: Photo, signal: CancellationSignal): ParcelFileDescriptor =
        ParcelFileDescriptor.open(copyOf(photo, signal), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun share(photo: Photo, signal: CancellationSignal, together: List<Photo>): SharedFile {
        val file = copyOf(photo, signal, together)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        return SharedFile(uri, context.contentResolver.getType(uri) ?: "*/*")
    }

    override fun video(photo: Photo): Pair<Uri, Map<String, String>> {
        if (address.cert.isNotEmpty()) pin.checkVideos()
        return Uri.parse(address.url + originalPath(photo)) to buildMap {
            put("android-allow-cross-domain-redirect", "0")
            put("Cache-Control", "no-store")
            if (address.token.isNotEmpty()) put(TOKEN_HEADER, address.token)
        }
    }

    private fun originalPath(photo: Photo) = "/api/original/${idText(photo.id)}?v=${photo.version}"

    private fun folderName(photo: Photo) = "${idText(photo.id)}-${photo.version}"

    private fun copyOf(
        photo: Photo,
        signal: CancellationSignal,
        together: List<Photo> = emptyList(),
    ): File = synchronized(copying) {
        val folder = File(originals, folderName(photo))
        folder.listFiles()?.firstOrNull()?.let {
            folder.setLastModified(System.currentTimeMillis())
            return it
        }
        val name = safeFileName(details(photo).name)
        val unfinished = File(context.cacheDir, "unfinished")
        try {
            var knownSize = 0L
            val needed = together.mapTo(HashSet(), ::folderName)
            request(originalPath(photo), signal = signal) { connection ->
                knownSize = connection.contentLengthLong.coerceAtLeast(0)
                if (knownSize > ORIGINALS_CACHE || knownSize > context.cacheDir.usableSpace / 2) throw TooLarge()
                val budget = makeRoom(knownSize, needed)
                unfinished.outputStream().use { connection.body(budget).copyTo(it) }
            }
            if (knownSize == 0L) makeRoom(unfinished.length(), needed)
            folder.mkdirs()
            val file = File(folder, name)
            if (!unfinished.renameTo(file)) throw IOException("Cannot keep the file")
            file
        } finally {
            unfinished.delete()
        }
    }

    private fun makeRoom(size: Long, needed: Set<String>): Long {
        val (kept, others) = originals.listFiles().orEmpty().partition { it.name in needed }
        val keptBytes = kept.sumOf(::bytesIn)
        var used = size + keptBytes
        if (used > ORIGINALS_CACHE) throw TooLarge()
        for (folder in others.sortedByDescending(File::lastModified)) {
            used += bytesIn(folder)
            if (used > ORIGINALS_CACHE) folder.deleteRecursively()
        }
        return ORIGINALS_CACHE - keptBytes
    }

    private fun bytesIn(folder: File) = folder.listFiles().orEmpty().sumOf(File::length)

    fun forget() {
        synchronized(copying) { originals.deleteRecursively() }
        forgetThumbnails(context)
    }

    private fun <T> request(
        path: String,
        tag: String = "",
        isCached: Boolean = false,
        signal: CancellationSignal? = null,
        read: (HttpURLConnection) -> T,
    ): T {
        val connection = URL(address.url + path).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        if (connection is HttpsURLConnection) pin.check(connection)
        connection.connectTimeout = CONNECT_TIMEOUT
        connection.readTimeout = READ_TIMEOUT
        connection.instanceFollowRedirects = false
        connection.useCaches = isCached
        if (tag.isNotEmpty()) connection.setRequestProperty("If-None-Match", tag)
        if (address.token.isNotEmpty()) connection.setRequestProperty(TOKEN_HEADER, address.token)
        signal?.setOnCancelListener { closers.execute(connection::disconnect) }
        var isDone = false
        try {
            val code = connection.responseCode
            signal?.throwIfCanceled()
            if (code != HttpURLConnection.HTTP_OK && !(code == HttpURLConnection.HTTP_NOT_MODIFIED && tag.isNotEmpty())) {
                throw AnswerProblem(code)
            }
            return read(connection).also { isDone = true }
        } catch (problem: IOException) {
            signal?.throwIfCanceled()
            throw problem
        } catch (problem: RuntimeException) {
            signal?.throwIfCanceled()
            throw OddAnswer(problem)
        } finally {
            signal?.setOnCancelListener(null)
            if (!isDone) connection.disconnect()
        }
    }

    private fun HttpURLConnection.body(limit: Long): InputStream {
        if (contentLengthLong > limit) throw TooLarge()
        return WholeStream(inputStream, limit, contentLengthLong)
    }

    companion object {
        private val copying = Any()
        private val closers = Executors.newSingleThreadExecutor()

        fun clearCache(context: Context) = synchronized(copying) {
            synchronized(closers) {
                forgetThumbnails(context)
                context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
            }
        }

        private fun startCache(context: Context) = synchronized(closers) {
            if (HttpResponseCache.getInstalled() == null) {
                HttpResponseCache.install(File(context.cacheDir, "thumbnails"), THUMBNAIL_CACHE)
            }
        }

        private fun forgetThumbnails(context: Context) = synchronized(closers) {
            // Ensure the cache directory exists before delete() so Android's DiskLruCache does not throw.
            val dir = File(context.cacheDir, "thumbnails")
            runCatching {
                dir.mkdirs()
                startCache(context)
                HttpResponseCache.getInstalled()?.delete()
            }
            dir.deleteRecursively()
        }
    }
}

private class WholeStream(input: InputStream, private val limit: Long, private val length: Long) : FilterInputStream(input) {
    private var done = 0L

    override fun read(): Int = super.read().also { count(if (it < 0) -1 else 1) }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        super.read(buffer, offset, length).also(::count)

    private fun count(bytes: Int) {
        if (bytes < 0 && done < length) throw EOFException("The answer was cut off")
        done += bytes.coerceAtLeast(0)
        if (done > limit) throw TooLarge()
    }
}

fun idText(id: Long): String = java.lang.Long.toHexString(id).padStart(ID_LENGTH, '0')

fun safeFileName(name: String): String =
    name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim(' ', '.').takeLast(LONGEST_FILE_NAME).ifEmpty { "file" }

fun readTimeline(input: InputStream, tag: String): Photos = readJson(input) { json ->
    val photos = PhotosBuilder()
    var hasItems = false
    json.beginObject()
    while (json.hasNext()) {
        if (json.nextName() != "items") {
            json.skipValue()
            continue
        }
        hasItems = true
        json.beginArray()
        while (json.hasNext()) {
            if (photos.isFull) json.skipValue() else json.readPhoto(photos)
        }
        json.endArray()
    }
    json.endObject()
    if (!hasItems) throw OddAnswer()
    photos.build(tag)
}

private fun JsonReader.readPhoto(photos: PhotosBuilder) {
    beginArray()
    val id = nextString()
    val takenAt = nextLong()
    val version = nextLong()
    val width = nextLong()
    val height = nextLong()
    val duration = nextLong()
    while (hasNext()) skipValue()
    endArray()
    if (id.length != ID_LENGTH) return
    photos.add(java.lang.Long.parseUnsignedLong(id, 16), takenAt, version, width.short(), height.short(), duration.short())
}

private fun Long.short() = coerceIn(-1, Int.MAX_VALUE.toLong()).toInt()

fun readFolders(input: InputStream): List<Folder> = readJson(input) { json ->
    val folders = ArrayList<Folder>()
    json.beginArray()
    while (json.hasNext()) {
        val values = json.values()
        if (folders.size < MOST_FOLDERS) {
            folders += Folder(values["path"] as? String ?: continue, values.text("name"), values.number("count").toInt())
        }
    }
    json.endArray()
    folders
}

fun readValues(input: InputStream): Map<String, Any> = readJson(input) { it.values() }

private fun JsonReader.values(): Map<String, Any> {
    val values = HashMap<String, Any>()
    beginObject()
    while (hasNext()) {
        val name = nextName()
        when (peek()) {
            JsonToken.STRING -> values[name] = nextString()
            JsonToken.NUMBER -> values[name] = nextDouble().toLong()
            else -> skipValue()
        }
    }
    endObject()
    return values
}

fun Map<String, Any>.text(name: String) = oneLine((this[name] as? String).orEmpty().take(LONGEST_TEXT)).trim()

fun Map<String, Any>.number(name: String) = (this[name] as? Long ?: 0).coerceAtLeast(0)

private fun <T> readJson(input: InputStream, read: (JsonReader) -> T): T = try {
    JsonReader(input.reader().buffered()).use(read)
} catch (problem: MalformedJsonException) {
    throw OddAnswer(problem)
} catch (problem: RuntimeException) {
    throw OddAnswer(problem)
} catch (problem: OutOfMemoryError) {
    throw OddAnswer(problem)
}
