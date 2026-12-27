package io.github.novakr12.diascope

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val WIDTH = 300f
private const val HEIGHT = 200f

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class DecodingTest {
    private fun upright(orientation: Int, x: Float, y: Float) = when (orientation) {
        2 -> floatArrayOf(WIDTH - x, y)
        3 -> floatArrayOf(WIDTH - x, HEIGHT - y)
        4 -> floatArrayOf(x, HEIGHT - y)
        5 -> floatArrayOf(y, x)
        6 -> floatArrayOf(HEIGHT - y, x)
        7 -> floatArrayOf(HEIGHT - y, WIDTH - x)
        8 -> floatArrayOf(y, WIDTH - x)
        else -> floatArrayOf(x, y)
    }

    @Test
    fun everyOrientationIsTurnedUpright() {
        for (orientation in 0..9) {
            for ((x, y) in listOf(0f to 0f, 70f to 20f, WIDTH to HEIGHT)) {
                val point = floatArrayOf(x, y)
                uprightMatrix(orientation, WIDTH.toInt(), HEIGHT.toInt()).mapPoints(point)
                assertArrayEquals("$orientation", upright(orientation, x, y), point, 0.01f)
            }
        }
    }
}
