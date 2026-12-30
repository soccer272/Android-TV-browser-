package tv.couchbrowser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.couchbrowser.ui.CursorMotion

class CursorMotionTest {
    private val motion = CursorMotion(density = 2f).apply { resize(1920f, 1080f) }

    private fun hold(x: Int, y: Int, seconds: Float) {
        repeat((seconds * 60).toInt()) { motion.step(x.toFloat(), y.toFloat(), 1 / 60f) }
    }

    @Test fun startsInTheMiddle() {
        assertEquals(960f, motion.x, 0f)
        assertEquals(540f, motion.y, 0f)
    }

    @Test fun aTapIsPrecise() {
        hold(1, 0, 0.1f)
        assertTrue("moved ${motion.x - 960}", motion.x - 960 in 8f..45f)
    }

    @Test fun crossesHalfTheScreenInAboutASecond() {
        hold(1, 0, 1f)
        assertTrue("at ${motion.x}", motion.x > 1700)
    }

    @Test fun diagonalIsNotFaster() {
        hold(1, 1, 0.2f)
        val diagonal = Math.hypot((motion.x - 960).toDouble(), (motion.y - 540).toDouble())
        val straight = CursorMotion(2f).apply { resize(1920f, 1080f) }
        repeat(12) { straight.step(1f, 0f, 1 / 60f) }
        assertEquals((straight.x - 960).toDouble(), diagonal, 1.0)
    }

    @Test fun aStickPushedHalfwayIsSlower() {
        repeat(30) { motion.step(0.5f, 0f, 1 / 60f) }
        val half = motion.x - 960
        val full = CursorMotion(2f).apply { resize(1920f, 1080f) }
        repeat(30) { full.step(1f, 0f, 1 / 60f) }
        assertEquals((full.x - 960) / 2, half, 1f)
    }

    @Test fun edgeTurnsIntoScrolling() {
        hold(0, 1, 2f)
        val step = motion.step(0f, 1f, 1 / 60f)
        assertEquals("part of the arrow stays in sight", 1068f, motion.y, 0f)
        assertTrue(step.scrollY > 0)
        assertEquals(0f, step.scrollX, 0f)
    }

    @Test fun droppedFramesDoNotJump() {
        val before = motion.x
        motion.step(1f, 0f, 3f)
        assertTrue(motion.x - before < 60)
    }
}
