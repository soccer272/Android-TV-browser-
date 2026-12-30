package tv.couchbrowser.ui

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Where the cursor goes while direction keys are held or a stick is pushed. Starts slow enough to hit a small
 * link and speeds up to cross the screen in about a second. All distances in pixels, times in seconds.
 */
class CursorMotion(private val density: Float) {
    var x = 0f
        private set
    var y = 0f
        private set
    private var width = 0f
    private var height = 0f
    private var held = 0f

    /** Set by the speed setting. */
    var speed = 1f

    class Step(val moved: Boolean, val scrollX: Float, val scrollY: Float)

    fun resize(newWidth: Float, newHeight: Float) {
        if (width == 0f) {
            x = newWidth / 2
            y = newHeight / 2
        }
        width = newWidth
        height = newHeight
        x = insideX(x)
        y = insideY(y)
    }

    // The arrow hangs down and to the right of its tip, so there it stops while some of it can still be seen.
    private fun insideX(value: Float) = value.coerceIn(1f, maxOf(1f, width - EDGE * density))
    private fun insideY(value: Float) = value.coerceIn(1f, maxOf(1f, height - EDGE * density))

    fun stop() {
        held = 0f
    }

    /** Moves by one frame. What doesn't fit on the screen comes back as scrolling. */
    fun step(directionX: Float, directionY: Float, rawSeconds: Float): Step {
        val length = hypot(directionX, directionY)
        if (length == 0f || width == 0f) {
            held = 0f
            return Step(false, 0f, 0f)
        }
        // A dropped frame must not make the cursor jump.
        val seconds = rawSeconds.coerceIn(0f, 0.05f)
        held += seconds
        val ramp = (held / RAMP_SECONDS).coerceAtMost(1f)
        val velocity = (SLOWEST + (FASTEST - SLOWEST) * ramp * ramp) * density * speed
        // A key counts as a stick pushed all the way. Diagonal keys must not be faster than that.
        val scale = velocity * seconds / length.coerceAtLeast(1f)
        val wantedX = x + directionX * scale
        val wantedY = y + directionY * scale
        val newX = insideX(wantedX)
        val newY = insideY(wantedY)
        val moved = abs(newX - x) > 0.01f || abs(newY - y) > 0.01f
        x = newX
        y = newY
        return Step(moved, wantedX - newX, wantedY - newY)
    }

    private companion object {
        const val SLOWEST = 140f
        const val FASTEST = 1150f
        const val RAMP_SECONDS = 0.8f
        const val EDGE = 6f
    }
}
