package io.github.novakr12.diascope

import android.app.Activity
import android.os.Build
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible

private const val FADE_TIME = 150L

fun View.fade(isShown: Boolean) {
    animate().cancel()
    if (isShown) {
        if (!isVisible) alpha = 0f
        isVisible = true
        animate().alpha(1f).setDuration(FADE_TIME)
    } else if (isVisible) {
        animate().alpha(0f).setDuration(FADE_TIME).withEndAction { isVisible = false }
    }
}

fun View.moveAtFullRefreshRate() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
    }
}

fun Activity.useFullRefreshRate() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) return
    val display = ContextCompat.getDisplayOrDefault(this)
    val now = display.mode
    val fastest = display.supportedModes
        .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
        .maxByOrNull { it.refreshRate } ?: return
    window.attributes = window.attributes.apply { preferredDisplayModeId = fastest.modeId }
}
