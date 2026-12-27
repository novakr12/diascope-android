package io.github.novakr12.diascope

import android.app.Activity
import android.os.Looper
import android.view.Display
import android.view.View
import androidx.core.content.ContextCompat
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.shadows.ShadowDisplayManager.ModeBuilder
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class MotionTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun pass(time: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(time))

    @Test
    @Config(sdk = [35])
    fun `a bar that is shown again while it fades out stays`() {
        val bar = View(activity)
        activity.setContentView(bar)
        bar.fade(false)
        pass(60)
        bar.fade(true)
        pass(400)
        assertEquals(View.VISIBLE to 1f, bar.visibility to bar.alpha)
        bar.fade(false)
        pass(400)
        assertEquals(View.GONE, bar.visibility)
        bar.fade(true)
        pass(400)
        assertEquals(View.VISIBLE to 1f, bar.visibility to bar.alpha)
    }

    @Test
    @Config(sdk = [34])
    fun `older phones are asked for their fastest mode at the same resolution`() {
        val now = ContextCompat.getDisplayOrDefault(activity).mode
        fun mode(id: Int, width: Int, rate: Float) =
            ModeBuilder.modeBuilder(id).setWidth(width).setHeight(now.physicalHeight).setRefreshRate(rate).build()
        val modes = arrayOf(
            mode(now.modeId, now.physicalWidth, 60f),
            mode(71, now.physicalWidth, 120f),
            mode(72, now.physicalWidth, 90f),
            mode(73, now.physicalWidth / 2, 144f),
        )
        ShadowDisplayManager.setSupportedModes(Display.DEFAULT_DISPLAY, *modes)
        activity.useFullRefreshRate()
        assertEquals(71, activity.window.attributes.preferredDisplayModeId)
    }
}
