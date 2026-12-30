package tv.couchbrowser.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import kotlin.math.abs

/** The arrow, driven by the direction keys. It sends real touch, hover and wheel events to the views below it. */
class CursorView(context: Context, attributes: AttributeSet?) : View(context, attributes) {
    var onLongPress: () -> Unit = {}

    /** In fullscreen the arrow gets out of the way when it isn't used. */
    var hidesWhenIdle = false
        set(value) {
            field = value
            wake()
        }

    private val density = resources.displayMetrics.density
    private val motion = CursorMotion(density)
    private val held = HashSet<Int>()

    // A game controller's sticks, from -1 to 1.
    private var stickX = 0f
    private var stickY = 0f
    private var wheelX = 0f
    private var wheelY = 0f
    private val moving get() = held.isNotEmpty() || stickX != 0f || stickY != 0f || wheelX != 0f || wheelY != 0f
    private val scrollStep = ViewConfiguration.get(context).scaledVerticalScrollFactor
    private var lastFrame = 0L
    private var running = false
    private var longPressed = false
    private var pressing = false

    private val arrow = Path().apply {
        moveTo(0f, 0f); lineTo(0f, 22f); lineTo(5.5f, 17f); lineTo(9.5f, 26f)
        lineTo(13.5f, 24.2f); lineTo(9.6f, 15.6f); lineTo(16.5f, 15f); close()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        strokeJoin = Paint.Join.ROUND
    }

    private val frame = Choreographer.FrameCallback(::onFrame)
    private val hide = Runnable { animate().alpha(0f).setDuration(200).start() }
    private val longPress = Runnable {
        longPressed = true
        stopMoving()
        onLongPress()
    }

    fun setSpeed(index: Int) {
        motion.speed = floatArrayOf(0.65f, 1f, 1.5f)[index]
    }

    fun attachTo(area: View) {
        area.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            motion.resize((right - left).toFloat(), (bottom - top).toFloat())
            place()
        }
    }

    /** Returns true if the key belongs to the cursor. */
    fun onKey(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            -> {
                if (down) held += event.keyCode else held -= event.keyCode
                wake()
                startMoving()
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                if (down && event.repeatCount == 0) {
                    longPressed = false
                    pressing = true
                    wake()
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                } else if (!down) {
                    removeCallbacks(longPress)
                    if (pressing && !longPressed) click()
                    pressing = false
                }
            }
            else -> return false
        }
        return true
    }

    /** The left stick or the controller's own cross moves the arrow, the right stick scrolls. */
    fun onSticks(event: MotionEvent) {
        fun read(axis: Int): Float {
            val value = event.getAxisValue(axis)
            // Sticks rarely rest at exactly zero.
            val rest = maxOf(event.device?.getMotionRange(axis, event.source)?.flat ?: 0f, 0.18f)
            return if (abs(value) < rest) 0f else value
        }
        fun either(first: Int, second: Int) = read(first).let { if (it != 0f) it else read(second) }
        stickX = either(MotionEvent.AXIS_X, MotionEvent.AXIS_HAT_X)
        stickY = either(MotionEvent.AXIS_Y, MotionEvent.AXIS_HAT_Y)
        wheelX = read(MotionEvent.AXIS_Z)
        wheelY = read(MotionEvent.AXIS_RZ)
        wake()
        startMoving()
    }

    private fun startMoving() {
        if (running || !moving) return
        running = true
        lastFrame = 0L
        Choreographer.getInstance().postFrameCallback(frame)
    }

    /** Call when keys go elsewhere, since their release won't arrive here. */
    fun stopMoving() {
        held.clear()
        stickX = 0f
        stickY = 0f
        wheelX = 0f
        wheelY = 0f
        motion.stop()
        removeCallbacks(longPress)
        pressing = false
    }

    private fun onFrame(time: Long) {
        if (!moving) {
            running = false
            motion.stop()
            return
        }
        val seconds = if (lastFrame == 0L) 0.016f else (time - lastFrame) / 1_000_000_000f
        lastFrame = time
        val step = motion.step(
            if (stickX != 0f) stickX else axis(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT),
            if (stickY != 0f) stickY else axis(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN),
            seconds,
        )
        if (step.moved) {
            place()
            sendMouse(MotionEvent.ACTION_HOVER_MOVE, 0f, 0f)
        }
        val wheel = WHEEL_SPEED * density * seconds.coerceAtMost(0.05f)
        val scrollX = step.scrollX + wheelX * wheel
        val scrollY = step.scrollY + wheelY * wheel
        if (scrollX != 0f || scrollY != 0f) sendMouse(MotionEvent.ACTION_SCROLL, scrollX, scrollY)
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun axis(minus: Int, plus: Int) = (if (plus in held) 1f else 0f) - (if (minus in held) 1f else 0f)

    private fun place() {
        translationX = motion.x
        translationY = motion.y
    }

    private fun wake() {
        removeCallbacks(hide)
        animate().cancel()
        alpha = 1f
        if (hidesWhenIdle) postDelayed(hide, 3_000)
    }

    private fun click() {
        val x = motion.x
        val y = motion.y
        val start = SystemClock.uptimeMillis()
        sendTouch(MotionEvent.ACTION_DOWN, start, start, x, y)
        postDelayed({ sendTouch(MotionEvent.ACTION_UP, start, SystemClock.uptimeMillis(), x, y) }, 60)
    }

    private fun sendTouch(action: Int, start: Long, time: Long, x: Float, y: Float) {
        val event = MotionEvent.obtain(start, time, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        send { it.dispatchTouchEvent(event) }
        event.recycle()
    }

    private fun sendMouse(action: Int, scrollX: Float, scrollY: Float) {
        val now = SystemClock.uptimeMillis()
        val pointer = MotionEvent.PointerProperties().apply { toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val at = MotionEvent.PointerCoords().apply {
            x = motion.x
            y = motion.y
            setAxisValue(MotionEvent.AXIS_HSCROLL, scrollX / scrollStep)
            setAxisValue(MotionEvent.AXIS_VSCROLL, -scrollY / scrollStep)
        }
        val event = MotionEvent.obtain(
            now, now, action, 1, arrayOf(pointer), arrayOf(at), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
        )
        send { it.dispatchGenericMotionEvent(event) }
        event.recycle()
    }

    private inline fun send(action: (ViewGroup) -> Unit) {
        (parent as? ViewGroup)?.let(action)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.translate(density, density)
        canvas.scale(density * 1.15f, density * 1.15f)
        canvas.drawPath(arrow, fill)
        canvas.drawPath(arrow, outline)
    }

    override fun onDetachedFromWindow() {
        stopMoving()
        removeCallbacks(hide)
        Choreographer.getInstance().removeFrameCallback(frame)
        running = false
        super.onDetachedFromWindow()
    }

    private companion object {
        /** Points per second with the right stick pushed all the way. */
        const val WHEEL_SPEED = 900f
    }
}
