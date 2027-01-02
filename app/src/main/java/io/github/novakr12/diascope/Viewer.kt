package io.github.novakr12.diascope

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.CancellationSignal
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.abs

private const val PROGRESS_TIME = 250L
private const val DIALOG_WAIT = 300L
private const val VIDEO_WAIT = 300L
private const val VIDEO_END_WAIT = 260L

class Viewer(
    private val activity: ComponentActivity,
    private val root: View,
    private val behind: View,
    thumbnails: Thumbnails,
    private val placeFor: (index: Int) -> RectF?,
    private val onTurned: (index: Int) -> Unit,
    private val onClosed: () -> Unit,
) {
    private val stage: StageView = root.findViewById(R.id.stage)
    private val videoHolder: FrameLayout = root.findViewById(R.id.videoHolder)
    private val topBar: View = root.findViewById(R.id.viewerBar)
    private val videoBar: View = root.findViewById(R.id.videoBar)
    private val title: TextView = root.findViewById(R.id.viewerTitle)
    private val playButton: ImageButton = root.findViewById(R.id.play)
    private val seekBar: SeekBar = root.findViewById(R.id.seekBar)
    private val videoTime: TextView = root.findViewById(R.id.videoTime)
    private val videoProblem: View = root.findViewById(R.id.videoProblem)
    private val favoriteButton: TextView = root.findViewById(R.id.favorite)
    private val favorites = FavoritesStore(activity)
    private val window = WindowCompat.getInsetsController(activity.window, root)

    private var gallery: Gallery? = null
    var photos: Photos? = null
        private set
    private var shown: Photo? = null
    private var video: VideoView? = null
    private var audioFocus: AudioFocusRequest? = null
    private var progressJob: Job? = null
    private var videoJob: Job? = null
    private var sendJob: Job? = null
    private var sendSignal = CancellationSignal()
    private var isSeeking = false
    private var areBarsShown = true
    private var resumeAt = -1
    private var favoriteShownId: Long? = null

    var isOpen = false
        private set
    var onFavoriteChanged: () -> Unit = {}
    val photo: Photo? get() = photos?.let { if (stage.index in 0 until it.size) it[stage.index] else null }
    val videoPosition get() = video?.takeIf { it.duration > 0 }?.currentPosition ?: maxOf(resumeAt, 0)

    init {
        root.background.mutate()
        stage.scope = activity.lifecycleScope
        stage.thumbnails = thumbnails
        stage.onTap = { showBars(!areBarsShown) }
        stage.onClose = ::close
        stage.onMoved = ::follow
        stage.onTurned = ::turned
        root.findViewById<View>(R.id.viewerBack).setOnClickListener { close() }
        root.findViewById<View>(R.id.share).setOnClickListener { send(isOpening = false) }
        root.findViewById<View>(R.id.openWith).setOnClickListener { send(isOpening = true) }
        root.findViewById<View>(R.id.info).setOnClickListener { showDetails() }
        favoriteButton.setOnClickListener { toggleFavorite() }
        playButton.setOnClickListener { togglePlaying() }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, isFromUser: Boolean) {
                if (!isFromUser) return
                video?.seekTo(progress)
                showTime(progress)
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                isSeeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                isSeeking = false
            }
        })
    }

    fun open(gallery: Gallery, photos: Photos, index: Int, from: RectF?, videoPosition: Int = -1) {
        isOpen = true
        this.gallery = gallery
        this.photos = photos
        resumeAt = videoPosition
        root.isVisible = true
        useDarkBars()
        window.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        showBars(true)
        stage.open(gallery, photos, index, from)
        stage.requestFocus()
        follow()
    }

    fun update(photos: Photos) {
        this.photos = photos
        if (!stage.replace(photos)) finish()
    }

    fun thumbnailLoaded() {
        if (isOpen) stage.invalidate()
    }

    fun close() {
        if (!isOpen || stage.openness < 1) return
        stopVideo()
        showBars(true)
        topBar.isVisible = false
        behind.isInvisible = false
        stage.closeTo(placeFor(stage.index), ::finish)
    }

    fun finish() {
        if (!isOpen) return
        isOpen = false
        stopVideo()
        stopSending()
        stage.release()
        root.isVisible = false
        behind.isInvisible = false
        activity.enableEdgeToEdge()
        window.show(WindowInsetsCompat.Type.systemBars())
        photos = null
        gallery = null
        shown = null
        onClosed()
    }

    fun applyInsets(left: Int, top: Int, right: Int, bottom: Int) {
        topBar.updatePadding(left, top, right)
        videoBar.updatePadding(left, videoBar.paddingTop, right, bottom)
        if (isOpen) useDarkBars()
    }

    private fun useDarkBars() {
        val style = SystemBarStyle.dark(Color.TRANSPARENT)
        activity.enableEdgeToEdge(style, style)
    }

    fun pause() {
        videoJob?.cancel()
        videoJob = null
        if (video == null) return
        resumeAt = videoPosition
        stopVideo()
    }

    fun resume() {
        if (!isOpen) return
        stage.loadMissing()
        if (video == null) startVideo(isPlaying = false)
    }

    fun loadMissing() = stage.loadMissing()

    fun freeMemory() = stage.freeMemory()

    private fun showBars(isShown: Boolean) {
        areBarsShown = isShown
        topBar.fade(isShown)
        videoBar.fade(isShown && photo?.isVideo == true)
        val bars = WindowInsetsCompat.Type.systemBars()
        if (isShown) window.show(bars) else window.hide(bars)
    }

    private fun turned(index: Int) {
        val photo = photos?.get(index) ?: return
        onTurned(index)
        if (photo.id == shown?.id && photo.version == shown?.version) return
        if (shown != null) resumeAt = -1
        shown = photo
        title.text = dateLabel(photo.takenAt)
        val description = if (photo.isVideo) R.string.video_from else R.string.photo_from
        stage.contentDescription = activity.getString(description, dateLabel(photo.takenAt))
        videoBar.fade(areBarsShown && photo.isVideo)
        stopVideo()
        if (!photo.isVideo) return
        videoJob = activity.lifecycleScope.launch {
            delay(VIDEO_WAIT)
            videoJob = null
            startVideo(isPlaying = resumeAt < 0)
        }
    }

    private fun follow() {
        val strength = stage.openness * (1 - abs(stage.pullY) / root.height.coerceAtLeast(1)).coerceIn(0f, 1f)
        root.background.alpha = (strength * 255).toInt()
        behind.isInvisible = isOpen && strength == 1f
        videoHolder.translationX = stage.offset + stage.pullX
        videoHolder.translationY = stage.pullY
        showFavorite()
    }

    private fun showFavorite() {
        val photo = photo ?: return
        if (photo.id == favoriteShownId) return
        favoriteShownId = photo.id
        val starred = favorites.isStarred(photo.id.toString())
        favoriteButton.text = if (starred) "★" else "☆"
        val color = if (starred) R.color.favorite else R.color.viewer_text
        favoriteButton.setTextColor(activity.getColor(color))
    }

    private fun toggleFavorite() {
        val photo = photo ?: return
        favorites.toggle(photo.id.toString())
        favoriteShownId = null
        showFavorite()
        onFavoriteChanged()
    }

    private fun startVideo(isPlaying: Boolean) {
        videoJob?.cancel()
        videoJob = null
        if (video != null) stopVideo()
        val photo = photo?.takeIf { it.isVideo } ?: return
        val (uri, headers) = gallery?.video(photo) ?: return
        val view = VideoView(activity)
        if (!isPlaying) view.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
        val position = maxOf(resumeAt, 0)
        videoProblem.isVisible = false
        view.setOnPreparedListener { player ->
            resumeAt = -1
            seekBar.max = view.duration.coerceAtLeast(0)
            if (position > 0) view.seekTo(position)
            if (isPlaying) view.start()
            player.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && video === view) stage.isVideoShown = true
                false
            }
            showPlaying()
        }
        view.setOnCompletionListener { showPlaying() }
        view.setOnErrorListener { _, _, _ ->
            stopVideo()
            videoProblem.isVisible = true
            true
        }
        video = view
        seekBar.progress = position
        showTime(position)
        videoHolder.addView(view, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        view.setVideoURI(uri, headers)
        showPlaying()
    }

    private fun stopVideo() {
        videoJob?.cancel()
        videoJob = null
        progressJob?.cancel()
        releaseAudio()
        videoProblem.isVisible = false
        stage.isVideoShown = false
        val view = video ?: return
        video = null
        view.pause()
        view.translationX = 2f * root.width
        videoHolder.postDelayed({
            view.stopPlayback()
            videoHolder.removeView(view)
        }, VIDEO_END_WAIT)
    }

    private fun togglePlaying() {
        val view = video ?: return startVideo(isPlaying = true)
        if (view.isPlaying) {
            view.pause()
        } else {
            takeAudio(view)
            view.start()
        }
        showPlaying()
    }

    // VideoView only requests audio focus during load, so request it explicitly when resuming from muted load.
    private fun takeAudio(view: VideoView) {
        view.setAudioFocusRequest(AudioManager.AUDIOFOCUS_GAIN)
        val request = audioFocus ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).build().also {
            audioFocus = it
        }
        activity.getSystemService(AudioManager::class.java)?.requestAudioFocus(request)
    }

    private fun releaseAudio() {
        val request = audioFocus ?: return
        audioFocus = null
        activity.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(request)
    }

    private fun showPlaying() {
        val isPlaying = video?.isPlaying == true
        playButton.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        playButton.contentDescription = activity.getString(if (isPlaying) R.string.pause else R.string.play)
        progressJob?.cancel()
        if (!isPlaying) return
        progressJob = activity.lifecycleScope.launch {
            while (true) {
                val position = video?.currentPosition ?: break
                if (!isSeeking) {
                    seekBar.progress = position
                    showTime(position)
                }
                delay(PROGRESS_TIME)
            }
        }
    }

    private fun showTime(position: Int) {
        val length = video?.duration?.takeIf { it > 0 } ?: photo?.duration ?: 0
        videoTime.text = activity.getString(R.string.video_time, durationLabel(position), durationLabel(length))
    }

    private fun send(isOpening: Boolean) {
        val gallery = gallery ?: return
        val photo = photo ?: return
        if (sendJob?.isActive == true) return
        val signal = CancellationSignal()
        sendSignal = signal
        sendJob = activity.lifecycleScope.launch {
            val waiting = showWaiting(activity, ::stopSending)
            try {
                val file = withContext(Dispatchers.IO) { gallery.share(photo, signal) }
                send(file, isOpening)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: Exception) {
                val text = if (problem is TooLarge) R.string.too_large else R.string.cannot_copy
                Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
            } finally {
                waiting.cancel()
            }
        }
    }

    private fun stopSending() {
        sendJob?.cancel()
        sendSignal.cancel()
    }

    private fun send(file: SharedFile, isOpening: Boolean) {
        val intent = if (isOpening) {
            Intent(Intent.ACTION_VIEW).setDataAndType(file.uri, file.type)
        } else {
            Intent(Intent.ACTION_SEND).setType(file.type).putExtra(Intent.EXTRA_STREAM, file.uri)
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri(null, file.uri)
        try {
            activity.startActivity(Intent.createChooser(intent, null))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.no_app, Toast.LENGTH_LONG).show()
        }
    }

    private fun showDetails() {
        val gallery = gallery ?: return
        val photo = photo ?: return
        activity.lifecycleScope.launch {
            val details = try {
                withContext(Dispatchers.IO) { gallery.details(photo) }
            } catch (_: IOException) {
                null
            }
            if (!isOpen || this@Viewer.photo?.id != photo.id) return@launch
            showDetails(photo, details)
        }
    }

    private fun showDetails(photo: Photo, details: Details?) {
        val panel = BottomPanel(activity, R.layout.panel_details)
        val rows = panel.view.findViewById<LinearLayout>(R.id.detailRows)
        for ((label, value) in detailRows(photo, details)) {
            val row = LayoutInflater.from(activity).inflate(R.layout.item_detail, rows, false) as ViewGroup
            row.findViewById<TextView>(R.id.detailLabel).setText(label)
            row.findViewById<TextView>(R.id.detailValue).text = value
            rows.addView(row)
        }
        panel.show()
    }
}

fun CoroutineScope.showWaiting(activity: Activity, onCancel: () -> Unit): Job = launch {
    delay(DIALOG_WAIT)
    val dialog = AlertDialog.Builder(activity)
        .setView(R.layout.dialog_waiting)
        .setNegativeButton(R.string.cancel) { _, _ -> onCancel() }
        .setOnCancelListener { onCancel() }
        .show()
    try {
        delay(Long.MAX_VALUE)
    } finally {
        dialog.dismiss()
    }
}

fun detailRows(photo: Photo, details: Details?): List<Pair<Int, String>> = buildList {
    add(R.string.detail_taken to fullDate(photo.takenAt))
    if (photo.width > 0 && photo.height > 0) add(R.string.detail_resolution to resolutionLabel(photo.width, photo.height))
    if (photo.duration > 0) add(R.string.detail_length to durationLabel(photo.duration))
    if (details == null) return@buildList
    if (details.size > 0) add(R.string.detail_size to sizeLabel(details.size))
    add(R.string.detail_camera to details.camera)
    add(R.string.detail_lens to details.lens)
    add(R.string.detail_focal_length to details.focalLength)
    add(R.string.detail_aperture to details.aperture)
    add(R.string.detail_exposure to details.exposure)
    if (details.iso > 0) add(R.string.detail_iso to details.iso.toString())
    add(R.string.detail_name to details.name)
    add(R.string.detail_path to details.path.removeSuffix(details.name).trimEnd('/'))
}.filter { it.second.isNotEmpty() }
