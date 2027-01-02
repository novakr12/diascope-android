package io.github.novakr12.diascope

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.CRC32

const val MAX_PHOTOS = 500_000
const val NOT_A_VIDEO = -1

private const val INDEX_BITS = 20
private const val FILE_VERSION = 1
private const val HEADER_BYTES = 24
private const val BYTES_PER_PHOTO = 3 * 8 + 3 * 4

class Photo(
    val id: Long,
    val takenAt: Long,
    val version: Long,
    val width: Int,
    val height: Int,
    val duration: Int,
) {
    val isVideo get() = duration != NOT_A_VIDEO
}

class Photos(
    val ids: LongArray,
    val takenAt: LongArray,
    val versions: LongArray,
    val widths: IntArray,
    val heights: IntArray,
    val durations: IntArray,
    val tag: String = "",
) {
    val size get() = ids.size

    fun isVideo(index: Int) = durations[index] != NOT_A_VIDEO

    operator fun get(index: Int) = Photo(
        ids[index],
        takenAt[index],
        versions[index],
        widths[index],
        heights[index],
        durations[index],
    )

    fun positionAtTime(id: Long, time: Long): Int {
        val first = firstIndex(size) { takenAt[it] <= time }
        var index = first
        while (index < size && takenAt[index] == time) {
            if (ids[index] == id) return index
            index++
        }
        return -1
    }

    fun positionOf(id: Long, time: Long): Int {
        val atTime = positionAtTime(id, time)
        return if (atTime >= 0) atTime else ids.indexOf(id)
    }

    fun positionOrOlder(id: Long, time: Long): Int {
        val index = positionOf(id, time)
        return if (index >= 0) index else firstIndex(size) { takenAt[it] < time }
    }

    fun hasSamePhotosAs(other: Photos) =
        ids.contentEquals(other.ids) &&
            takenAt.contentEquals(other.takenAt) &&
            versions.contentEquals(other.versions) &&
            widths.contentEquals(other.widths) &&
            heights.contentEquals(other.heights) &&
            durations.contentEquals(other.durations)

    fun filterByIds(selected: Set<String>): Photos {
        val wanted = parsePhotoIds(selected)
        if (wanted.isEmpty() || size == 0) {
            return Photos(LongArray(0), LongArray(0), LongArray(0), IntArray(0), IntArray(0), IntArray(0), tag)
        }
        var indices = IntArray(minOf(size, wanted.size))
        var count = 0
        for (i in 0 until size) {
            if (wanted.binarySearch(ids[i]) >= 0) {
                if (count == indices.size) indices = indices.copyOf(maxOf(indices.size * 2, 16))
                indices[count++] = i
            }
        }
        fun of(column: LongArray) = LongArray(count) { column[indices[it]] }
        fun of(column: IntArray) = IntArray(count) { column[indices[it]] }
        return Photos(
            of(ids),
            of(takenAt),
            of(versions),
            of(widths),
            of(heights),
            of(durations),
            tag,
        )
    }

    fun writeTo(file: File) {
        val tagBytes = tag.toByteArray()
        val body = ByteBuffer.allocate(size * BYTES_PER_PHOTO + tagBytes.size)
        for (column in arrayOf(ids, takenAt, versions)) {
            body.asLongBuffer().put(column)
            body.position(body.position() + size * 8)
        }
        for (column in arrayOf(widths, heights, durations)) {
            body.asIntBuffer().put(column)
            body.position(body.position() + size * 4)
        }
        body.put(tagBytes)
        body.flip()
        val header = ByteBuffer.allocate(HEADER_BYTES)
            .putInt(FILE_VERSION)
            .putInt(size)
            .putLong(tagBytes.size.toLong())
            .putLong(checksum(body))
        header.flip()
        val unfinished = File(file.path + ".new")
        RandomAccessFile(unfinished, "rw").use {
            it.setLength(0)
            it.channel.write(header)
            it.channel.write(body)
        }
        if (!unfinished.renameTo(file)) throw IOException("Cannot replace ${file.name}")
    }
}

fun readPhotos(file: File): Photos? = try {
    RandomAccessFile(file, "r").use { read(it.channel) }
} catch (_: IOException) {
    null
}

private fun read(channel: FileChannel): Photos? {
    val length = channel.size()
    if (length !in HEADER_BYTES..Int.MAX_VALUE) return null
    val content = channel.map(FileChannel.MapMode.READ_ONLY, 0, length)
    val version = content.getInt()
    val count = content.getInt()
    val tagSize = content.getLong()
    val expected = content.getLong()
    val isWhole = version == FILE_VERSION &&
        count in 0..MAX_PHOTOS &&
        tagSize == length - HEADER_BYTES - count * BYTES_PER_PHOTO.toLong() &&
        checksum(content.slice()) == expected
    if (!isWhole) return null
    val longs = Array(3) {
        LongArray(count).also { column ->
            content.asLongBuffer().get(column)
            content.position(content.position() + count * 8)
        }
    }
    val ints = Array(3) {
        IntArray(count).also { column ->
            content.asIntBuffer().get(column)
            content.position(content.position() + count * 4)
        }
    }
    val tag = ByteArray(tagSize.toInt()).also(content::get).decodeToString()
    return Photos(longs[0], longs[1], longs[2], ints[0], ints[1], ints[2], tag)
}

private fun checksum(content: ByteBuffer) = CRC32().apply { update(content.duplicate()) }.value

class PhotosBuilder(capacity: Int = 1_024) {
    private var ids = LongArray(capacity)
    private var takenAt = LongArray(capacity)
    private var versions = LongArray(capacity)
    private var widths = IntArray(capacity)
    private var heights = IntArray(capacity)
    private var durations = IntArray(capacity)
    private var isNewestFirst = true
    var size = 0
        private set

    val isFull get() = size == MAX_PHOTOS

    fun add(id: Long, time: Long, version: Long, width: Int, height: Int, duration: Int) {
        if (isFull) return
        if (size == ids.size) grow()
        ids[size] = id
        takenAt[size] = if (time in 1..LAST_SECOND) time else 0
        versions[size] = version
        widths[size] = maxOf(width, 0)
        heights[size] = maxOf(height, 0)
        durations[size] = maxOf(duration, NOT_A_VIDEO)
        if (size > 0 && takenAt[size] > takenAt[size - 1]) isNewestFirst = false
        size++
    }

    private fun grow() {
        val capacity = maxOf(ids.size * 2, 16)
        ids = ids.copyOf(capacity)
        takenAt = takenAt.copyOf(capacity)
        versions = versions.copyOf(capacity)
        widths = widths.copyOf(capacity)
        heights = heights.copyOf(capacity)
        durations = durations.copyOf(capacity)
    }

    fun build(tag: String = ""): Photos {
        if (isNewestFirst) {
            return Photos(
                ids.copyOf(size),
                takenAt.copyOf(size),
                versions.copyOf(size),
                widths.copyOf(size),
                heights.copyOf(size),
                durations.copyOf(size),
                tag,
            )
        }
        val order = LongArray(size) { ((LAST_SECOND - takenAt[it]) shl INDEX_BITS) or it.toLong() }
        order.sort()
        val mask = (1L shl INDEX_BITS) - 1
        fun of(column: LongArray) = LongArray(size) { column[(order[it] and mask).toInt()] }
        fun of(column: IntArray) = IntArray(size) { column[(order[it] and mask).toInt()] }
        return Photos(of(ids), of(takenAt), of(versions), of(widths), of(heights), of(durations), tag)
    }
}

inline fun firstIndex(size: Int, matches: (Int) -> Boolean): Int {
    var low = 0
    var high = size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (matches(middle)) high = middle else low = middle + 1
    }
    return low
}

fun parsePhotoIds(rawIds: Set<String>): LongArray {
    if (rawIds.isEmpty()) return LongArray(0)
    val parsed = LongArray(rawIds.size)
    var count = 0
    for (text in rawIds) {
        val value = text.toLongOrNull() ?: continue
        if (value.toString() == text) parsed[count++] = value
    }
    return if (count == parsed.size) parsed.apply { sort() } else parsed.copyOf(count).apply { sort() }
}
