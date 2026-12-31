package io.github.novakr12.diascope

import android.graphics.Bitmap
import android.os.CancellationSignal
import android.util.LongSparseArray
import java.util.concurrent.Executor

private const val PARALLEL_LOADS = 4
private const val LARGEST_SIDE = 512

class Thumbnails(
    private val limitBytes: Int,
    private val workers: Executor,
    private val main: Executor,
) {
    private class Thumbnail(val version: Long, val bitmap: Bitmap?, var lastUsed: Long) {
        val bytes = bitmap?.allocationByteCount ?: 0
    }

    private class Load(val photos: Photos, val index: Int) {
        val id = photos.ids[index]
        val signal = CancellationSignal()
    }

    var onFinished: (isBroken: Boolean) -> Unit = {}
    var bytes = 0
        private set

    private val thumbnails = LongSparseArray<Thumbnail>()
    private val loads = ArrayList<Load>(PARALLEL_LOADS)
    private var gallery: Gallery? = null
    private var timeline: Timeline? = null
    private var first = 0
    private var last = 0
    private var window = 0L
    private var isFull = false

    fun get(id: Long, version: Long): Bitmap? = find(id, version)?.bitmap

    private fun find(id: Long, version: Long): Thumbnail? =
        thumbnails.get(id)?.takeIf { it.version == version }

    fun show(gallery: Gallery, timeline: Timeline, first: Int, last: Int) {
        if (gallery === this.gallery && timeline === this.timeline && first == this.first && last == this.last) return
        if (gallery !== this.gallery) forgetFailures()
        this.gallery = gallery
        this.timeline = timeline
        this.first = first
        this.last = last
        isFull = false
        // Bump by 2 so visible tiles get window + 1 and prefetched neighbors get window,
        // ensuring LRU trimming evicts off-screen thumbnails before visible ones.
        window += 2
        val ahead = last - first
        val from = maxOf(first - ahead, 0)
        val until = minOf(last + ahead, timeline.photos.size)
        for (load in loads) {
            if (load.photos !== timeline.photos || load.index !in from until until) load.signal.cancel()
        }
        for (index in from until until) {
            val isVisible = index in first until last
            find(timeline.photos.ids[index], timeline.photos.versions[index])?.lastUsed =
                if (isVisible) window + 1 else window
        }
        forgetFailuresBefore(window)
        loadMissing()
    }

    fun forgetFailures() {
        forgetFailuresBefore(Long.MAX_VALUE)
        timeline = null
    }

    private fun forgetFailuresBefore(limit: Long) {
        for (position in thumbnails.size() - 1 downTo 0) {
            val thumbnail = thumbnails.valueAt(position)
            if (thumbnail.bitmap == null && thumbnail.lastUsed < limit) thumbnails.removeAt(position)
        }
    }

    fun trimTo(limit: Int) {
        trim(limit)
        timeline = null
    }

    private fun loadMissing() {
        while (loads.size < PARALLEL_LOADS && !isFull) {
            val index = nextMissing()
            if (index < 0) return
            start(index)
        }
    }

    // Prioritize visible tiles first, then alternate outward below and above the viewport.
    private fun nextMissing(): Int {
        for (index in first until last) if (isMissing(index)) return index
        for (step in 0 until last - first) {
            if (isMissing(last + step)) return last + step
            if (isMissing(first - 1 - step)) return first - 1 - step
        }
        return -1
    }

    private fun isMissing(index: Int): Boolean {
        val photos = timeline?.photos ?: return false
        if (index !in 0 until photos.size || find(photos.ids[index], photos.versions[index]) != null) return false
        for (position in loads.indices) {
            val load = loads[position]
            if (load.id == photos.ids[index] && !load.signal.isCanceled) return false
        }
        return true
    }

    private fun start(index: Int) {
        val gallery = gallery ?: return
        val timeline = timeline ?: return
        val photo = timeline.photos[index]
        val height = timeline.rowHeight(timeline.rowOf(index))
        val width = (height * timeline.aspectOf(index)).toInt()
        val scale = minOf(1f, LARGEST_SIDE.toFloat() / maxOf(width, height))
        val load = Load(timeline.photos, index)
        loads += load
        workers.execute {
            val bitmap = runCatching {
                load.signal.throwIfCanceled()
                gallery.thumbnail(
                    photo,
                    (width * scale).toInt().coerceAtLeast(1),
                    (height * scale).toInt().coerceAtLeast(1),
                    load.signal,
                )
            }.getOrNull()
            main.execute { finish(load, photo.version, bitmap) }
        }
    }

    private fun finish(load: Load, version: Long, bitmap: Bitmap?) {
        loads.remove(load)
        if (load.signal.isCanceled) {
            bitmap?.recycle()
        } else {
            remove(thumbnails.indexOfKey(load.id))
            val isVisible = load.index in first until last
            val thumbnail = Thumbnail(version, bitmap, if (isVisible) window + 1 else window)
            thumbnails.put(load.id, thumbnail)
            bytes += thumbnail.bytes
            trim(limitBytes)
            onFinished(bitmap == null)
        }
        loadMissing()
    }

    private fun trim(limit: Int) {
        while (bytes > limit) {
            var oldest = 0
            for (position in 1 until thumbnails.size()) {
                if (thumbnails.valueAt(position).lastUsed < thumbnails.valueAt(oldest).lastUsed) oldest = position
            }
            if (thumbnails.valueAt(oldest).lastUsed >= window) isFull = true
            remove(oldest)
        }
    }

    private fun remove(position: Int) {
        if (position < 0) return
        val removed = thumbnails.valueAt(position)
        thumbnails.removeAt(position)
        bytes -= removed.bytes
        removed.bitmap?.recycle()
    }
}
