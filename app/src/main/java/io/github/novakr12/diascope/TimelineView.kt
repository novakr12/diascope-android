package io.github.novakr12.diascope

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.TextPaint
import android.util.AttributeSet
import android.util.SparseArray
import android.util.TypedValue
import android.view.GestureDetector
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EdgeEffect
import android.widget.OverScroller
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val MOST_LABELS = 600
private const val KNOB_TIME = 1_500L
private const val KNOB_FADE = 200L

class TimelineView(context: Context, attributes: AttributeSet?) : View(context, attributes) {
    lateinit var scope: CoroutineScope
    lateinit var thumbnails: Thumbnails
    var onOpen: (index: Int) -> Unit = {}
    var onShown: (Photos) -> Unit = {}
    var onSelectionChanged: (count: Int) -> Unit = {}
    private var starredKeys = LongArray(0)
    var starredIds: Set<String> = emptySet()
        set(value) {
            if (field == value) return
            field = value
            starredKeys = parsePhotoIds(value)
            invalidate()
        }

    private val selectedIndices = linkedSetOf<Int>()
    val selectionCount get() = selectedIndices.size
    fun selectedSnapshot(): List<Int> = selectedIndices.toList()

    fun toggleSelection(index: Int) {
        if (!selectedIndices.remove(index)) selectedIndices.add(index)
        helper.invalidateVirtualView(index)
        invalidate()
        onSelectionChanged(selectedIndices.size)
    }

    fun clearSelection() {
        if (selectedIndices.isEmpty()) return
        val cleared = selectedIndices.toIntArray()
        selectedIndices.clear()
        for (index in cleared) helper.invalidateVirtualView(index)
        invalidate()
        onSelectionChanged(0)
    }

    var gallery: Gallery? = null
        private set
    var timeline: Timeline? = null
        private set
    val photos get() = timeline?.photos

    private var scroll = 0
    private var flingShift = 0
    private var lastDrawnScroll = 0
    private var wanted: Photos? = null
    private var wantedGallery: Gallery? = null
    private var wantedAnchor: Anchor? = null
    private var keepsPlace = false
    private var layoutJob: Job? = null

    private val density = resources.displayMetrics.density
    private val textScale = (sp(16f) / (16 * density)).coerceAtLeast(1f)
    private var spacing = Spacing(density, textScale)
    private var builtWith: Spacing? = null

    private val surface = color(R.color.surface)
    private val scroller = OverScroller(context)
    private val topEdge = EdgeEffect(context)
    private val bottomEdge = EdgeEffect(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val wheelStep = ViewConfiguration.get(context).scaledVerticalScrollFactor

    private val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3 * density
        color = color(R.color.focus)
    }
    private val monthPaint = textPaint(17f, R.color.text, "sans-serif-medium")
    private val dayPaint = textPaint(14f, R.color.muted, "sans-serif-medium")
    private val countPaint = textPaint(12f, R.color.faint, "sans-serif")
    private val badgePaint = textPaint(11f, R.color.on_badge, "sans-serif-medium")
    private val bubblePaint = textPaint(15f, R.color.text, "sans-serif-medium")
    private val playIcon = checkNotNull(ResourcesCompat.getDrawable(resources, R.drawable.ic_play, null))
    private val source = Rect()
    private val target = Rect()
    private val shape = RectF()

    private class DayText(val month: String, val day: String, val count: String, val dayWidth: Float)
    private class Badge(val text: String, val width: Float)

    private val dayTexts = SparseArray<DayText>()
    private val badges = SparseArray<Badge>()

    private var pressed = -1
    private var selected = -1
    private var isFirstDrag = false
    private var wasFlinging = false
    private var knobGrip = -1f
    private var knobShownAt = 0L
    private var bubbleMonth = 0
    private var bubbleText = ""
    private val exclusions = listOf(Rect())

    private val helper = Helper()
    private val detector = GestureDetector(context, Gestures())

    init {
        isFocusable = true
        defaultFocusHighlightEnabled = false
        moveAtFullRefreshRate()
        ViewCompat.setAccessibilityDelegate(this, helper)
    }

    private fun color(id: Int) = context.getColor(id)

    private fun sp(size: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, resources.displayMetrics)

    private fun textPaint(size: Float, color: Int, family: String) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(size)
        this.color = color(color)
        typeface = Typeface.create(family, Typeface.NORMAL)
    }

    private val contentWidth get() = width - paddingLeft - paddingRight
    private val contentHeight get() = (timeline?.height ?: 0) + paddingBottom
    private val maxScroll get() = max(contentHeight - height, 0)

    val anchor: Anchor? get() = timeline?.anchorAt(scroll)

    fun show(gallery: Gallery, photos: Photos, keepsPlace: Boolean, anchor: Anchor?) {
        wanted = photos
        wantedGallery = gallery
        wantedAnchor = anchor ?: wantedAnchor.takeIf { keepsPlace }
        this.keepsPlace = this.keepsPlace && keepsPlace
        layOut()
    }

    fun setScale(scale: Float) {
        spacing = Spacing(density, textScale, scale)
        if (wanted != null && width > 0) {
            keepsPlace = true
            wantedAnchor = anchor
            layOut()
        }
    }

    fun clear() {
        clearSelection()
        layoutJob?.cancel()
        wanted = null
        timeline = null
        gallery = null
        invalidate()
    }

    override fun onLayout(isChanged: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        layOut()
    }

    private fun layOut() {
        val photos = wanted ?: return
        val gallery = wantedGallery ?: return
        val width = contentWidth
        val old = timeline
        if (width <= 0) return
        layoutJob?.cancel()
        if (old != null && old.photos === photos && old.width == width && builtWith === spacing) {
            if (this.gallery !== gallery) clearSelection()
            this.gallery = gallery
            invalidate()
            wantedAnchor = null
            keepsPlace = true
            return setScroll(scroll)
        }
        layoutJob = scope.launch {
            val place = wantedAnchor ?: if (keepsPlace) anchor else null
            val usedSpacing = spacing
            val rowStart =
                if (place != null && width == old?.width) photos.positionOrOlder(place.id, place.takenAt) else -1
            val timeline = withContext(Dispatchers.Default) { Timeline(photos, width, usedSpacing, rowStart) }
            builtWith = usedSpacing
            replace(gallery, timeline, wantedAnchor ?: if (keepsPlace) anchor else null)
        }
    }

    private fun replace(gallery: Gallery, new: Timeline, place: Anchor?) {
        val selectedPhoto = photos?.takeIf { selected in 0 until it.size }?.get(selected)
        selected = selectedPhoto?.let { new.photos.positionOf(it.id, it.takenAt) } ?: -1
        val oldCount = selectedIndices.size
        val oldPhotos = photos
        if (oldPhotos == null || this.gallery !== gallery) {
            selectedIndices.clear()
        } else if (selectedIndices.isNotEmpty()) {
            remapSelection(oldPhotos, new.photos)
        }
        val oldScroll = scroll
        if (isVisible && this.gallery != null && this.gallery !== gallery) {
            isVisible = false
            fade(true)
        }
        this.gallery = gallery
        timeline = new
        wantedAnchor = null
        keepsPlace = true
        pressed = -1
        dayTexts.clear()
        badges.clear()
        scroll = (place?.let(new::scrollTo) ?: if (oldScroll < spacing.dayHead) oldScroll else 0).coerceIn(0, maxScroll)
        if (place == null) scroller.forceFinished(true) else flingShift += scroll - oldScroll
        lastDrawnScroll = scroll
        helper.invalidateRoot()
        invalidate()
        if (selectedIndices.size != oldCount) onSelectionChanged(selectedIndices.size)
        onShown(new.photos)
    }

    private fun remapSelection(oldPhotos: Photos, newPhotos: Photos) {
        val resolved = IntArray(selectedIndices.size) { -1 }
        var unresolved: HashMap<Long, Int>? = null
        var slot = 0
        for (index in selectedIndices) {
            if (index in 0 until oldPhotos.size) {
                val id = oldPhotos.ids[index]
                val found = newPhotos.positionAtTime(id, oldPhotos.takenAt[index])
                if (found >= 0) {
                    resolved[slot] = found
                } else if (newPhotos.size > 0) {
                    val pending = unresolved ?: HashMap<Long, Int>().also { unresolved = it }
                    pending.putIfAbsent(id, slot)
                }
            }
            slot++
        }
        val pending = unresolved
        if (pending != null && pending.isNotEmpty()) {
            for (i in 0 until newPhotos.size) {
                val targetSlot = pending.remove(newPhotos.ids[i])
                if (targetSlot != null) {
                    resolved[targetSlot] = i
                    if (pending.isEmpty()) break
                }
            }
        }
        selectedIndices.clear()
        for (pos in resolved) {
            if (pos >= 0) selectedIndices.add(pos)
        }
    }

    private fun setScroll(value: Int) {
        val moved = value.coerceIn(0, maxScroll)
        if (moved == scroll) return
        scroll = moved
        showKnob()
        onScrollChanged(0, moved, 0, moved)
        invalidate()
    }

    override fun computeVerticalScrollOffset() = scroll
    override fun computeVerticalScrollRange() = contentHeight
    override fun computeVerticalScrollExtent() = height

    fun placeOf(index: Int, place: Rect): Boolean {
        val timeline = timeline ?: return false
        val row = timeline.rowOf(index)
        if (row < 0) return false
        timeline.forEachTile(row) { other, left, right ->
            if (other == index) {
                place.set(left, timeline.rowTop(row) - scroll, right, timeline.rowBottom(row) - scroll)
                place.offset(paddingLeft, 0)
            }
        }
        return true
    }

    fun reveal(index: Int) {
        val timeline = timeline ?: return
        val row = timeline.rowOf(index)
        if (row < 0) return
        val top = timeline.rowTop(row) - spacing.dayHead
        val bottom = timeline.rowBottom(row) + paddingBottom - height
        if (top < scroll) setScroll(top) else if (bottom > scroll) setScroll(min(bottom, top))
    }

    override fun onDraw(canvas: Canvas) {
        val timeline = timeline ?: return
        val gallery = gallery ?: return
        val firstRow = timeline.firstRowBelow(scroll)
        val bottom = scroll + height
        canvas.save()
        canvas.translate(paddingLeft.toFloat(), 0f)
        drawHeads(canvas, timeline, bottom)
        var row = firstRow
        while (row < timeline.rows && timeline.rowTop(row) < bottom) {
            drawRow(canvas, timeline, row)
            row++
        }
        drawStickyHead(canvas, timeline)
        canvas.restore()
        val isRushing = abs(scroll - lastDrawnScroll) > height / 3
        lastDrawnScroll = scroll
        if (isRushing) {
            postInvalidateOnAnimation()
        } else if (row > firstRow) {
            thumbnails.show(gallery, timeline, timeline.rowStart(firstRow), timeline.rowEnd(row - 1))
        }
        drawKnob(canvas, timeline)
        drawEdges(canvas)
    }

    private fun drawHeads(canvas: Canvas, timeline: Timeline, bottom: Int) {
        var day = timeline.dayAt(scroll)
        while (day < timeline.days && timeline.dayTop(day) < bottom) {
            if (timeline.hasMonthTitle(day)) {
                val top = timeline.dayTop(day) - scroll
                drawLine(canvas, textOf(timeline, day).month, 14 * density, top, spacing.monthTitle, monthPaint)
            }
            drawDay(canvas, timeline, day, timeline.headTop(day) - scroll)
            day++
        }
    }

    private fun drawDay(canvas: Canvas, timeline: Timeline, day: Int, top: Int) {
        val text = textOf(timeline, day)
        val left = 14 * density
        drawLine(canvas, text.day, left, top, spacing.dayHead, dayPaint)
        drawLine(canvas, text.count, left + text.dayWidth + 8 * density, top, spacing.dayHead, countPaint)
    }

    private fun drawLine(canvas: Canvas, text: String, x: Float, top: Int, height: Int, paint: Paint) {
        canvas.drawText(text, x, top + (height - paint.ascent() - paint.descent()) / 2, paint)
    }

    private fun textOf(timeline: Timeline, day: Int): DayText {
        dayTexts.get(day)?.let { return it }
        if (dayTexts.size() > MOST_LABELS) dayTexts.clear()
        val takenAt = timeline.photos.takenAt[timeline.dayStart(day)]
        val label = dayLabel(takenAt)
        val count = countLabel(timeline.dayEnd(day) - timeline.dayStart(day))
        return DayText(monthLabel(takenAt), label, count, dayPaint.measureText(label)).also { dayTexts.put(day, it) }
    }

    private fun drawRow(canvas: Canvas, timeline: Timeline, row: Int) {
        val photos = timeline.photos
        val top = timeline.rowTop(row) - scroll
        val bottom = timeline.rowBottom(row) - scroll
        timeline.forEachTile(row) { index, left, right ->
            target.set(left, top, right, bottom)
            val bitmap = thumbnails.get(photos.ids[index], photos.versions[index])
            if (bitmap == null) {
                fill.color = tileColor
                canvas.drawRect(target, fill)
            } else {
                crop(bitmap)
                canvas.drawBitmap(bitmap, source, target, picturePaint)
            }
            if (photos.isVideo(index)) drawBadge(canvas, index, photos.durations[index])
            if (index == pressed) {
                fill.color = pressedColor
                canvas.drawRect(target, fill)
            }
            if ((index == selected && isFocused) || index in selectedIndices) {
                shape.set(target)
                shape.inset(ring.strokeWidth / 2, ring.strokeWidth / 2)
                canvas.drawRect(shape, ring)
            }
            if (index in selectedIndices) {
                val radius = 7 * density
                val cx = target.right - 12 * density
                val cy = target.top + 12 * density
                fill.color = ring.color
                canvas.drawCircle(cx, cy, radius, fill)
            }
            if (starredKeys.isNotEmpty() && starredKeys.binarySearch(photos.ids[index]) >= 0) {
                fill.color = starColor
                canvas.drawCircle(target.left + 10 * density, target.top + 10 * density, 4 * density, fill)
            }
        }
    }

    private val tileColor = color(R.color.tile)
    private val pressedColor = color(R.color.pressed)
    private val badgeColor = color(R.color.badge)
    private val panelColor = color(R.color.panel)
    private val knobColor = color(R.color.muted)
    private val starColor = 0xFFFBBF24.toInt()

    private fun crop(bitmap: Bitmap) {
        val scale = max(target.width().toFloat() / bitmap.width, target.height().toFloat() / bitmap.height)
        val width = min((target.width() / scale).roundToInt(), bitmap.width)
        val height = min((target.height() / scale).roundToInt(), bitmap.height)
        val left = (bitmap.width - width) / 2
        val top = (bitmap.height - height) / 2
        source.set(left, top, left + width, top + height)
    }

    private fun drawBadge(canvas: Canvas, index: Int, duration: Int) {
        val badge = badges.get(index) ?: run {
            if (badges.size() > MOST_LABELS) badges.clear()
            val text = if (duration > 0) durationLabel(duration) else ""
            Badge(text, badgePaint.measureText(text)).also { badges.put(index, it) }
        }
        val icon = 12 * density * textScale
        val height = 18 * density * textScale
        val gap = 5 * density
        val width = icon + gap * 2 + if (badge.width > 0) badge.width + gap / 2 else 0f
        val right = target.right - gap
        val bottom = target.bottom - gap
        shape.set(right - width, bottom - height, right, bottom)
        fill.color = badgeColor
        canvas.drawRoundRect(shape, height / 2, height / 2, fill)
        val iconTop = (shape.centerY() - icon / 2).toInt()
        val iconLeft = (shape.left + gap).toInt()
        playIcon.setBounds(iconLeft, iconTop, iconLeft + icon.toInt(), iconTop + icon.toInt())
        playIcon.draw(canvas)
        if (badge.width > 0) {
            drawLine(canvas, badge.text, iconLeft + icon + gap / 2, shape.top.toInt(), height.toInt(), badgePaint)
        }
    }

    private fun stickyDay(timeline: Timeline): Int {
        if (timeline.days == 0) return -1
        val day = timeline.dayAt(scroll)
        return if (timeline.headTop(day) < scroll) day else -1
    }

    private fun drawStickyHead(canvas: Canvas, timeline: Timeline) {
        val day = stickyDay(timeline)
        if (day < 0) return
        val top = min(timeline.dayBottom(day) - scroll - spacing.dayHead, 0)
        fill.color = surface
        canvas.drawRect(0f, top.toFloat(), timeline.width.toFloat(), (top + spacing.dayHead).toFloat(), fill)
        drawDay(canvas, timeline, day, top)
    }

    private val knobHeight = 48 * density
    private val hasKnob get() = maxScroll > height * 2
    private val knobSpace get() = height - paddingBottom - knobHeight
    private val knobTop get() = knobSpace * scroll / maxScroll

    private var isKnobFadePlanned = false
    private val fadeKnob = Runnable {
        isKnobFadePlanned = false
        if (SystemClock.uptimeMillis() - knobShownAt < KNOB_TIME) planKnobFade() else invalidate()
    }

    private fun showKnob() {
        knobShownAt = SystemClock.uptimeMillis()
        planKnobFade()
    }

    private fun planKnobFade() {
        if (!isKnobFadePlanned) {
            isKnobFadePlanned = postDelayed(fadeKnob, KNOB_TIME + knobShownAt - SystemClock.uptimeMillis())
        }
    }

    private fun isKnobShown() =
        hasKnob && (knobGrip >= 0 || SystemClock.uptimeMillis() - knobShownAt < KNOB_TIME)

    private fun drawKnob(canvas: Canvas, timeline: Timeline) {
        if (!hasKnob) return
        val age = SystemClock.uptimeMillis() - knobShownAt
        val isHeld = knobGrip >= 0
        val strength = if (isHeld) 1f else ((KNOB_TIME + KNOB_FADE - age) / KNOB_FADE.toFloat()).coerceIn(0f, 1f)
        excludeKnob(strength > 0)
        if (strength == 0f) return
        if (!isHeld && age >= KNOB_TIME) postInvalidateOnAnimation()
        val right = width - paddingRight - 4 * density
        shape.set(right - (if (isHeld) 8 else 5) * density, knobTop, right, knobTop + knobHeight)
        fill.color = knobColor
        fill.alpha = (strength * 255).toInt()
        canvas.drawRoundRect(shape, 4 * density, 4 * density, fill)
        if (isHeld) drawBubble(canvas, timeline)
    }

    private fun drawBubble(canvas: Canvas, timeline: Timeline) {
        val takenAt = timeline.photos.takenAt[timeline.dayStart(timeline.dayAt(scroll + spacing.dayHead))]
        val month = monthNumber(takenAt)
        if (month != bubbleMonth || bubbleText.isEmpty()) {
            bubbleMonth = month
            bubbleText = monthLabel(takenAt)
        }
        val height = 40 * density * textScale
        val width = bubblePaint.measureText(bubbleText) + 32 * density
        val right = shape.left - 20 * density
        val top = (shape.centerY() - height / 2).coerceAtLeast(4 * density)
        shape.set(right - width, top, right, top + height)
        fill.color = panelColor
        canvas.drawRoundRect(shape, height / 2, height / 2, fill)
        drawLine(canvas, bubbleText, shape.left + 16 * density, top.toInt(), height.toInt(), bubblePaint)
    }

    private fun excludeKnob(isShown: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val area = exclusions[0]
        val top = if (isShown) knobTop.toInt() else 0
        val bottom = if (isShown) (knobTop + knobHeight).toInt() else 0
        if (area.top == top && area.bottom == bottom) return
        area.set(width - (40 * density).toInt(), top, width, bottom)
        systemGestureExclusionRects = exclusions
    }

    private fun drawEdges(canvas: Canvas) {
        var isMoving = false
        if (!topEdge.isFinished) {
            topEdge.setSize(width, height)
            isMoving = topEdge.draw(canvas)
        }
        if (!bottomEdge.isFinished) {
            canvas.save()
            canvas.rotate(180f, width / 2f, height / 2f)
            bottomEdge.setSize(width, height)
            isMoving = bottomEdge.draw(canvas) || isMoving
            canvas.restore()
        }
        if (isMoving) postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        val wantedScroll = scroller.currY + flingShift
        setScroll(wantedScroll)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            frameContentVelocity = scroller.currVelocity
        }
        if (wantedScroll != scroll) {
            val edge = if (wantedScroll < 0) topEdge else bottomEdge
            if (edge.isFinished) edge.onAbsorb(scroller.currVelocity.toInt())
            scroller.forceFinished(true)
        }
        if (scroller.isFinished) helper.invalidateRoot() else postInvalidateOnAnimation()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (timeline == null) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN && isKnobShown() && isOnKnob(event)) {
            scroller.forceFinished(true)
            knobGrip = event.y - knobTop
            parent.requestDisallowInterceptTouchEvent(true)
            invalidate()
            return true
        }
        if (knobGrip >= 0) {
            dragKnob(event)
            return true
        }
        detector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            topEdge.onRelease()
            bottomEdge.onRelease()
            press(-1)
            if (scroller.isFinished) helper.invalidateRoot()
        }
        return true
    }

    private fun isOnKnob(event: MotionEvent) =
        event.x > width - paddingRight - 40 * density &&
            event.y in knobTop - 12 * density..knobTop + knobHeight + 12 * density

    private fun dragKnob(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            knobGrip = -1f
            showKnob()
            helper.invalidateRoot()
            invalidate()
        } else {
            val share = ((event.y - knobGrip) / knobSpace).coerceIn(0f, 1f)
            setScroll((share.toDouble() * maxScroll).roundToInt())
        }
    }

    private fun press(index: Int) {
        if (pressed == index) return
        pressed = index
        invalidate()
    }

    private fun indexAt(x: Float, y: Float): Int {
        val timeline = timeline ?: return -1
        if (y < spacing.dayHead && stickyDay(timeline) >= 0) return -1
        return timeline.indexAt(x.toInt() - paddingLeft, y.toInt() + scroll)
    }

    private fun open(index: Int) {
        playSoundEffect(SoundEffectConstants.CLICK)
        if (selectedIndices.isNotEmpty()) toggleSelection(index) else onOpen(index)
    }

    private inner class Gestures : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean {
            wasFlinging = !scroller.isFinished
            scroller.forceFinished(true)
            isFirstDrag = true
            return true
        }

        override fun onShowPress(event: MotionEvent) {
            if (!wasFlinging) press(indexAt(event.x, event.y))
        }

        override fun onSingleTapUp(event: MotionEvent): Boolean {
            val index = indexAt(event.x, event.y)
            if (!wasFlinging && index >= 0) open(index)
            return true
        }

        override fun onLongPress(event: MotionEvent) {
            val index = indexAt(event.x, event.y)
            if (!wasFlinging && index >= 0) {
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                toggleSelection(index)
            }
        }

        override fun onScroll(start: MotionEvent?, event: MotionEvent, x: Float, y: Float): Boolean {
            press(-1)
            var distance = y
            if (isFirstDrag) {
                isFirstDrag = false
                distance -= distance.coerceIn(-touchSlop.toFloat(), touchSlop.toFloat())
            }
            drag(distance, event.x / width)
            return true
        }

        override fun onFling(start: MotionEvent?, event: MotionEvent, x: Float, y: Float): Boolean {
            flingShift = 0
            scroller.fling(0, scroll, 0, -y.roundToInt(), 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
            postInvalidateOnAnimation()
            return true
        }
    }

    private var dragRest = 0f

    private fun drag(distance: Float, x: Float) {
        var left = distance + dragRest
        if (left > 0 && !topEdge.isFinished) left -= pull(topEdge, -left, x)
        if (left < 0 && !bottomEdge.isFinished) left += pull(bottomEdge, left, 1 - x)
        val whole = left.toInt()
        dragRest = left - whole
        val wantedScroll = scroll + whole
        setScroll(wantedScroll)
        val beyond = wantedScroll - scroll
        if (beyond < 0) pull(topEdge, -beyond.toFloat(), x)
        if (beyond > 0) pull(bottomEdge, beyond.toFloat(), 1 - x)
        if (beyond != 0) invalidate()
    }

    private fun pull(edge: EdgeEffect, distance: Float, x: Float): Float {
        val share = distance / height
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return abs(edge.onPullDistance(share, x)) * height
        if (distance > 0) edge.onPull(share, x) else edge.onRelease()
        return 0f
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_SCROLL || !event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) {
            return super.onGenericMotionEvent(event)
        }
        scroller.forceFinished(true)
        setScroll(scroll - (event.getAxisValue(MotionEvent.AXIS_VSCROLL) * wheelStep).roundToInt())
        return true
    }

    override fun onFocusChanged(isGained: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(isGained, direction, previous)
        val timeline = timeline
        if (isGained && timeline != null && timeline.rows > 0 && !isShown(timeline, selected)) {
            val row = timeline.firstRowBelow(scroll + spacing.dayHead).coerceAtMost(timeline.rows - 1)
            selected = timeline.rowStart(row)
        }
        invalidate()
    }

    private fun isShown(timeline: Timeline, index: Int): Boolean {
        if (index !in 0 until timeline.photos.size) return false
        val row = timeline.rowOf(index)
        return timeline.rowBottom(row) > scroll && timeline.rowTop(row) < scroll + height
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val timeline = timeline ?: return super.onKeyDown(keyCode, event)
        val page = height - spacing.dayHead
        when (keyCode) {
            KeyEvent.KEYCODE_PAGE_UP -> setScroll(scroll - page)
            KeyEvent.KEYCODE_PAGE_DOWN -> setScroll(scroll + page)
            KeyEvent.KEYCODE_MOVE_HOME -> setScroll(0)
            KeyEvent.KEYCODE_MOVE_END -> setScroll(maxScroll)
            KeyEvent.KEYCODE_DPAD_LEFT -> return select(selected - 1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> return select(selected + 1)
            KeyEvent.KEYCODE_DPAD_UP -> return select(timeline.beside(selected, -1))
            KeyEvent.KEYCODE_DPAD_DOWN -> return select(timeline.beside(selected, 1))
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_SPACE -> {
                if (selected >= 0 && event.repeatCount == 0) {
                    if (event.isShiftPressed || event.isCtrlPressed) toggleSelection(selected) else open(selected)
                }
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    fun select(index: Int): Boolean {
        if (index !in 0 until (photos?.size ?: 0)) return false
        selected = index
        scroller.forceFinished(true)
        reveal(index)
        invalidate()
        return true
    }

    override fun dispatchHoverEvent(event: MotionEvent) =
        helper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.GridView"
        info.isScrollable = maxScroll > 0
        if (scroll > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        if (scroll < maxScroll) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val page = height - spacing.dayHead - paddingBottom
        val before = scroll
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> setScroll(scroll + page)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> setScroll(scroll - page)
            else -> return super.performAccessibilityAction(action, arguments)
        }
        helper.invalidateRoot()
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
        return scroll != before
    }

    private inner class Helper : ExploreByTouchHelper(this@TimelineView) {
        private val place = Rect()

        override fun getVirtualViewAt(x: Float, y: Float): Int {
            val index = indexAt(x, y)
            return if (index >= 0) index else HOST_ID
        }

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            val timeline = timeline ?: return
            var row = timeline.firstRowBelow(scroll)
            while (row < timeline.rows && timeline.rowTop(row) < scroll + height) {
                for (day in timeline.dayOf(timeline.rowStart(row)) until timeline.days) {
                    if (timeline.dayStart(day) != timeline.rowStart(row)) break
                    ids += timeline.photos.size + day
                }
                for (index in timeline.rowStart(row) until timeline.rowEnd(row)) ids += index
                row++
            }
        }

        @Suppress("DEPRECATION")
        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val timeline = timeline
            val photos = timeline?.photos
            if (photos == null || id >= photos.size + timeline.days) {
                node.contentDescription = ""
                node.setBoundsInParent(Rect(0, 0, 1, 1))
                return
            }
            if (id >= photos.size) {
                val day = id - photos.size
                val takenAt = photos.takenAt[timeline.dayStart(day)]
                node.contentDescription = if (takenAt > 0) "${dayLabel(takenAt)}, ${monthLabel(takenAt)}" else dayLabel(takenAt)
                node.isHeading = true
                val top = timeline.dayTop(day) - scroll
                node.setBoundsInParent(Rect(0, top, width, timeline.headTop(day) - scroll + spacing.dayHead))
                return
            }
            node.contentDescription = describe(photos[id])
            node.className = "android.widget.ImageView"
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
            node.addAction(AccessibilityNodeInfoCompat.ACTION_LONG_CLICK)
            node.isClickable = true
            node.isLongClickable = true
            node.isSelected = id in selectedIndices
            placeOf(id, place)
            node.setBoundsInParent(place)
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, arguments: Bundle?): Boolean {
            if (id !in 0 until (photos?.size ?: 0)) return false
            return when (action) {
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    open(id)
                    true
                }
                AccessibilityNodeInfo.ACTION_LONG_CLICK -> {
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    toggleSelection(id)
                    true
                }
                else -> false
            }
        }
    }

    private fun describe(photo: Photo): String = when {
        !photo.isVideo -> resources.getString(R.string.photo_from, dateLabel(photo.takenAt))
        photo.duration > 0 ->
            resources.getString(R.string.video_from_long, dateLabel(photo.takenAt), durationLabel(photo.duration))
        else -> resources.getString(R.string.video_from, dateLabel(photo.takenAt))
    }
}
