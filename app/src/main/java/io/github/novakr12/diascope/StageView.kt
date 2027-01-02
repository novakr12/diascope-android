package io.github.novakr12.diascope

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.os.CancellationSignal
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private const val DOUBLE_TAP_ZOOM = 2.5f
private const val LEAST_LARGEST_ZOOM = 4f
private const val NEARLY_FITTED = 1.15f
private const val TURN_TIME = 240L
private const val OPEN_TIME = 220L

private val pictureLoads = Dispatchers.IO.limitedParallelism(2)
private val sharpLoads = Dispatchers.IO.limitedParallelism(1)
private val cleaning = CoroutineScope(sharpLoads)

class StageView(context: Context, attributes: AttributeSet?) : View(context, attributes) {
    private class Page(val photo: Photo) {
        val signal = CancellationSignal()
        var picture: Bitmap? = null
        var job: Job? = null
        var isBroken = false
        var source: SharpSource? = null
        var isSharpImpossible = false
    }

    private enum class Drag { NONE, PAGE, PAN, CLOSE }

    lateinit var scope: CoroutineScope
    lateinit var thumbnails: Thumbnails
    var onTurned: (index: Int) -> Unit = {}
    var onTap: () -> Unit = {}
    var onClose: () -> Unit = {}
    var onMoved: () -> Unit = {}

    var index = -1
        private set
    var isVideoShown = false
        set(value) {
            field = value
            invalidate()
        }
    var offset = 0f
        private set
    var pullX = 0f
        private set
    var pullY = 0f
        private set
    var openness = 1f
        private set

    private var gallery: Gallery? = null
    private var photos: Photos? = null
    private val pages = arrayOfNulls<Page>(3)
    private val page get() = pages[1]

    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var sharpPart: SharpPart? = null
    private var sharpJob: Job? = null

    private val density = resources.displayMetrics.density
    private val gap = 16 * density
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val emptyPaint = Paint().apply { color = context.getColor(R.color.viewer_panel) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.viewer_muted)
        textSize = 15 * density
        textAlign = Paint.Align.CENTER
    }
    private val place = RectF()
    private val smallPlace = RectF()
    private val visible = RectF()
    private val matrix = Matrix()

    private var animator: ValueAnimator? = null
    private val scroller = OverScroller(context)
    private var drag = Drag.NONE
    private var velocityX = 0f
    private var velocityY = 0f
    private val slowestFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity * 6
    private val detector = GestureDetector(context, Gestures())
    private val scaleDetector = ScaleGestureDetector(context, Pinch()).apply { isQuickScaleEnabled = false }

    init {
        isFocusable = true
        defaultFocusHighlightEnabled = false
        moveAtFullRefreshRate()
    }

    fun open(gallery: Gallery, photos: Photos, index: Int, from: RectF?) {
        this.gallery = gallery
        this.photos = photos
        turnTo(index)
        if (from != null) {
            smallPlace.set(from)
            openness = 0f
            animate(OPEN_TIME, { openness = it }) {}
        } else {
            openness = 1f
        }
    }

    fun replace(photos: Photos): Boolean {
        val shown = page?.photo ?: return false
        if (photos.size == 0) return false
        this.photos = photos
        turnTo(photos.positionOrOlder(shown.id, shown.takenAt).coerceAtMost(photos.size - 1))
        return true
    }

    fun closeTo(to: RectF?, onClosed: () -> Unit) {
        dropSharpPart()
        if (to != null) smallPlace.set(to) else smallPlace.set(place.centerX(), place.centerY(), place.centerX(), place.centerY())
        animate(OPEN_TIME, { openness = 1 - it }, onClosed)
    }

    fun release() {
        animator?.cancel()
        scroller.forceFinished(true)
        dropSharpPart()
        for (position in pages.indices) {
            pages[position]?.let(::release)
            pages[position] = null
        }
        index = -1
        isVideoShown = false
        offset = 0f
        pullX = 0f
        pullY = 0f
    }

    private fun release(page: Page) {
        page.job?.cancel()
        page.signal.cancel()
        page.picture?.recycle()
        page.picture = null
        cleaning.launch { page.source?.close() }
    }

    fun freeMemory() {
        dropSharpPart()
        for (page in pages) {
            page ?: continue
            page.job?.cancel()
            page.job = null
            page.picture?.recycle()
            page.picture = null
        }
    }

    fun loadMissing() = pages.forEach { page ->
        if (page == null) return@forEach
        if (page.source == null) page.isSharpImpossible = false
        load(page)
    }

    private fun dropSharpPart() {
        sharpJob?.cancel()
        sharpJob = null
        sharpPart?.bitmap?.recycle()
        sharpPart = null
    }

    private fun turnTo(index: Int) {
        val photos = photos ?: return
        val old = pages.copyOf()
        for (position in pages.indices) {
            val shown = index + position - 1
            val photo = if (shown in 0 until photos.size) photos[shown] else null
            pages[position] = photo?.let { new ->
                old.find { it?.photo?.id == new.id && it.photo.version == new.version } ?: Page(new)
            }
        }
        for (page in old) if (page != null && page !in pages) release(page)
        if (page !== old[1]) {
            dropSharpPart()
            zoom = 1f
            panX = 0f
            panY = 0f
            isVideoShown = false
        }
        this.index = index
        for (position in intArrayOf(1, 2, 0)) pages[position]?.let(::load)
        onTurned(index)
        invalidate()
    }

    private fun load(page: Page) {
        val gallery = gallery ?: return
        if (page.job != null || width == 0) return
        page.job = scope.launch {
            val picture = withContext(pictureLoads) {
                runCatching { gallery.picture(page.photo, width, height, page.signal) }.getOrNull()
            }
            page.picture?.recycle()
            page.picture = picture
            page.isBroken = picture == null
            if (picture == null) page.job = null
            invalidate()
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        dropSharpPart()
        zoom = 1f
        panX = 0f
        panY = 0f
        for (page in pages) {
            page ?: continue
            page.job?.cancel()
            page.job = null
            load(page)
        }
    }

    private fun fit(page: Page, place: RectF) {
        val picture = page.picture
        val aspect = if (picture != null) picture.width.toFloat() / picture.height else {
            aspectOf(page.photo.width, page.photo.height)
        }
        val shownWidth = minOf(width.toFloat(), height * aspect)
        val shownHeight = shownWidth / aspect
        val left = (width - shownWidth) / 2
        val top = (height - shownHeight) / 2
        place.set(left, top, left + shownWidth, top + shownHeight)
    }

    private fun placeCurrent(page: Page) {
        fit(page, place)
        val shrink = 1 - (abs(pullY) / height / 2).coerceAtMost(0.4f)
        val centerX = place.centerX() + panX + pullX
        val centerY = place.centerY() + panY + pullY
        val halfWidth = place.width() / 2 * zoom * shrink
        val halfHeight = place.height() / 2 * zoom * shrink
        place.set(centerX - halfWidth, centerY - halfHeight, centerX + halfWidth, centerY + halfHeight)
        if (openness < 1) {
            place.set(
                between(smallPlace.left, place.left),
                between(smallPlace.top, place.top),
                between(smallPlace.right, place.right),
                between(smallPlace.bottom, place.bottom),
            )
        }
        place.offset(offset, 0f)
    }

    private fun between(small: Float, large: Float) = small + (large - small) * openness

    override fun onDraw(canvas: Canvas) {
        for (position in pages.indices) {
            val page = pages[position] ?: continue
            val x = offset + (position - 1) * (width + gap)
            if (abs(x) >= width) continue
            if (position == 1) {
                placeCurrent(page)
            } else {
                fit(page, place)
                place.offset(x, 0f)
            }
            if (position != 1 || !isVideoShown) drawPage(canvas, page)
        }
        val page = page ?: return
        if (zoom > 1) {
            placeCurrent(page)
            drawSharpPart(canvas)
            sharpen(page)
        }
    }

    private fun drawPage(canvas: Canvas, page: Page) {
        val bitmap = page.picture ?: thumbnails.get(page.photo.id, page.photo.version)
        if (bitmap != null) {
            canvas.drawBitmap(bitmap, null, place, paint)
        } else {
            canvas.drawRect(place, emptyPaint)
            if (page.isBroken) {
                canvas.drawText(resources.getString(R.string.cannot_show), place.centerX(), place.centerY(), textPaint)
            }
        }
    }

    private fun drawSharpPart(canvas: Canvas) {
        val part = sharpPart ?: return
        matrix.set(part.toPhoto)
        matrix.postScale(place.width(), place.height())
        matrix.postTranslate(place.left, place.top)
        canvas.drawBitmap(part.bitmap, matrix, paint)
    }

    private fun sharpen(page: Page) {
        val picture = page.picture ?: return
        if (page.isSharpImpossible || page.photo.isVideo || scaleDetector.isInProgress) return
        if (sharpJob?.isActive == true || drag == Drag.CLOSE || animator?.isRunning == true) return
        if (picture.width >= place.width() * 0.95f) return
        visible.set(
            ((0 - place.left) / place.width()).coerceIn(0f, 1f),
            ((0 - place.top) / place.height()).coerceIn(0f, 1f),
            ((width - place.left) / place.width()).coerceIn(0f, 1f),
            ((height - place.top) / place.height()).coerceIn(0f, 1f),
        )
        val part = sharpPart
        val isSharpEnough = part != null && (part.isFullSize || place.width() < part.shownWidth * 1.3f)
        if (isSharpEnough && part.area.contains(visible)) return
        val area = RectF(visible)
        area.inset(-visible.width() * 0.08f, -visible.height() * 0.08f)
        area.intersect(0f, 0f, 1f, 1f)
        val shownWidth = place.width()
        sharpJob = scope.launch {
            val loaded = withContext(sharpLoads) { runCatching { sharpPart(page, picture, area, shownWidth) }.getOrNull() }
            sharpJob = null
            if (loaded == null) page.isSharpImpossible = true else {
                sharpPart?.bitmap?.recycle()
                sharpPart = loaded
            }
            invalidate()
        }
    }

    private fun sharpPart(page: Page, picture: Bitmap, area: RectF, shownWidth: Float): SharpPart? {
        val gallery = gallery ?: return null
        val source = page.source ?: SharpSource(gallery.original(page.photo, page.signal)).also { page.source = it }
        return if (source.isShapedLike(picture)) source.decode(area, shownWidth) else null
    }

    private fun largestZoom(): Float {
        val page = page ?: return 1f
        if (page.photo.isVideo) return 1f
        fit(page, place)
        return max(LEAST_LARGEST_ZOOM, 2 * page.photo.width / place.width())
    }

    private fun zoomTo(wanted: Float, x: Float, y: Float) {
        val new = wanted.coerceIn(1f, largestZoom())
        val change = new / zoom
        val fromCenterX = x - width / 2f
        val fromCenterY = y - height / 2f
        panX = fromCenterX - (fromCenterX - panX) * change
        panY = fromCenterY - (fromCenterY - panY) * change
        zoom = new
        limitPan()
        invalidate()
    }

    private fun mostPanX(): Float {
        page?.let { fit(it, place) }
        return max(0f, (place.width() * zoom - width) / 2)
    }

    private fun mostPanY(): Float {
        page?.let { fit(it, place) }
        return max(0f, (place.height() * zoom - height) / 2)
    }

    private fun limitPan() {
        val mostX = mostPanX()
        val mostY = mostPanY()
        panX = panX.coerceIn(-mostX, mostX)
        panY = panY.coerceIn(-mostY, mostY)
    }

    private fun animate(time: Long, update: (Float) -> Unit, onEnd: () -> Unit) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = time
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                update(it.animatedValue as Float)
                moved()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var isCancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    isCancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (isCancelled) return
                    animator = null
                    onEnd()
                    moved()
                }
            })
            start()
        }
        moved()
    }

    private fun moved() {
        onMoved()
        invalidate()
    }

    fun turn(step: Int): Boolean {
        val next = index + step
        if (openness < 1 || next !in 0 until (photos?.size ?: 0)) return false
        offset += step * (width + gap)
        turnTo(next)
        settle()
        return true
    }

    private fun settle() {
        val fromOffset = offset
        val fromX = pullX
        val fromY = pullY
        animate(TURN_TIME, {
            offset = fromOffset * (1 - it)
            pullX = fromX * (1 - it)
            pullY = fromY * (1 - it)
        }) {}
    }

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        panX = scroller.currX.toFloat()
        panY = scroller.currY.toFloat()
        limitPan()
        postInvalidateOnAnimation()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (openness < 1) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            velocityX = 0f
            velocityY = 0f
            drag = Drag.NONE
            scroller.forceFinished(true)
            animator?.cancel()
        }
        if (drag == Drag.NONE || drag == Drag.PAN) scaleDetector.onTouchEvent(event)
        detector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) lift()
        return true
    }

    private fun lift() {
        val finished = drag
        drag = Drag.NONE
        if (zoom > 1 && zoom < NEARLY_FITTED && offset == 0f && animator?.isRunning != true) {
            val from = zoom
            animate(TURN_TIME, { zoomTo(from + (1 - from) * it, width / 2f, height / 2f) }) {}
            return
        }
        when (finished) {
            Drag.PAGE -> {
                val step = when {
                    abs(velocityX) > slowestFling -> if (velocityX < 0) 1 else -1
                    abs(offset) > width / 3 -> if (offset < 0) 1 else -1
                    else -> 0
                }
                if (step == 0 || offset * step > 0 || !turn(step)) settle()
            }
            Drag.CLOSE ->
                if (pullY > height / 7 || velocityY > slowestFling * 2 && pullY > 0) onClose() else settle()
            Drag.PAN -> if (abs(velocityX) > slowestFling / 3 || abs(velocityY) > slowestFling / 3) {
                val mostX = mostPanX().roundToInt()
                val mostY = mostPanY().roundToInt()
                scroller.fling(
                    panX.roundToInt(), panY.roundToInt(), velocityX.roundToInt(), velocityY.roundToInt(),
                    -mostX, mostX, -mostY, mostY,
                )
            }
            Drag.NONE -> if (offset != 0f || pullX != 0f || pullY != 0f) settle()
        }
        invalidate()
    }

    private inner class Gestures : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true

        override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
            onTap()
            return true
        }

        override fun onDoubleTap(event: MotionEvent): Boolean {
            if (largestZoom() == 1f) return true
            val from = zoom
            val to = if (zoom > 1.05f) 1f else DOUBLE_TAP_ZOOM
            val x = event.x
            val y = event.y
            animate(TURN_TIME, { zoomTo(from + (to - from) * it, x, y) }) {}
            return true
        }

        override fun onScroll(start: MotionEvent?, event: MotionEvent, x: Float, y: Float): Boolean {
            if (drag == Drag.NONE) drag = chooseDrag(event, x, y)
            when (drag) {
                Drag.PAGE -> {
                    val isAtEnd = index == 0 && offset - x > 0 || index == (photos?.size ?: 0) - 1 && offset - x < 0
                    offset -= if (isAtEnd) x / 3 else x
                    moved()
                }
                Drag.PAN -> {
                    panX -= x
                    panY -= y
                    limitPan()
                    invalidate()
                }
                Drag.CLOSE -> {
                    pullX -= x
                    pullY -= y
                    moved()
                }
                Drag.NONE -> Unit
            }
            return true
        }

        private fun chooseDrag(event: MotionEvent, x: Float, y: Float): Drag {
            if (event.pointerCount > 1) return if (zoom > 1) Drag.PAN else Drag.NONE
            val isSideways = abs(x) > abs(y)
            if (zoom <= 1) return if (isSideways || offset != 0f) Drag.PAGE else Drag.CLOSE
            val most = mostPanX()
            val isBeyondEdge = x < 0 && panX >= most - 1 || x > 0 && panX <= 1 - most
            return if (isSideways && isBeyondEdge) Drag.PAGE else Drag.PAN
        }

        override fun onFling(start: MotionEvent?, event: MotionEvent, x: Float, y: Float): Boolean {
            velocityX = x
            velocityY = y
            return true
        }
    }

    private inner class Pinch : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector) = largestZoom() > 1f

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (drag == Drag.NONE) drag = Drag.PAN
            zoomTo(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) = invalidate()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> return turn(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> return turn(1)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_SPACE -> onTap()
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS -> zoomTo(zoom * 1.5f, width / 2f, height / 2f)
            KeyEvent.KEYCODE_MINUS -> zoomTo(zoom / 1.5f, width / 2f, height / 2f)
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = true
        if (index > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        if (index < (photos?.size ?: 0) - 1) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        }
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> turn(1)
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> turn(-1)
        AccessibilityNodeInfo.ACTION_CLICK -> {
            onTap()
            true
        }
        else -> super.performAccessibilityAction(action, arguments)
    }
}
