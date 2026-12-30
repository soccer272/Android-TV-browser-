package tv.couchbrowser.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StereoDownmixTest {

    private val tolerance = 1e-6f

    private fun gains(channels: Int): FloatArray = requireNotNull(stereoDownmixGains(channels))
    private fun FloatArray.left(channel: Int) = this[channel * 2]
    private fun FloatArray.right(channel: Int) = this[channel * 2 + 1]

    @Test
    fun everyLayoutHasOnePairPerChannelAndCannotClip() {
        for (channels in 1..8) {
            val gains = stereoDownmixGains(channels)
            assertNotNull("$channels channels", gains)
            gains!!
            assertEquals(channels * 2, gains.size)
            assertTrue(gains.all { it >= 0f })
            val left = (0 until channels).map { gains.left(it) }.sum()
            val right = (0 until channels).map { gains.right(it) }.sum()
            assertTrue("$channels channels, left $left", left <= 1f + tolerance)
            assertTrue("$channels channels, right $right", right <= 1f + tolerance)
            assertEquals(left, right, tolerance)
        }
    }

    @Test
    fun leftAndRightMirrorEachOther() {
        val pairs = mapOf(
            2 to listOf(0 to 1),
            3 to listOf(0 to 1),
            4 to listOf(0 to 1, 2 to 3),
            5 to listOf(0 to 1, 3 to 4),
            6 to listOf(0 to 1, 4 to 5),
            7 to listOf(0 to 1, 4 to 5),
            8 to listOf(0 to 1, 4 to 5, 6 to 7),
        )
        for ((channels, mirrored) in pairs) {
            val gains = gains(channels)
            for ((l, r) in mirrored) {
                assertEquals(gains.left(l), gains.right(r), 0f)
                assertEquals(0f, gains.right(l), 0f)
                assertEquals(0f, gains.left(r), 0f)
                assertTrue(gains.left(l) > 0f)
            }
        }
    }

    @Test
    fun centreIsEqualInBothAnd3DbDown() {
        for ((channels, centre) in mapOf(3 to 2, 5 to 2, 6 to 2, 7 to 2, 8 to 2)) {
            val gains = gains(channels)
            assertEquals(gains.left(centre), gains.right(centre), 0f)
            assertEquals(0.7071f, gains.left(centre) / gains.left(0), 1e-4f)
        }
    }

    @Test
    fun surroundsAre3DbDown() {
        val gains = gains(6)
        assertEquals(0.7071f, gains.left(4) / gains.left(0), 1e-4f)
        assertEquals(0.7071f, gains.right(5) / gains.right(1), 1e-4f)
    }

    @Test
    fun backCentreIsSharedEqually() {
        val gains = gains(7)
        assertEquals(gains.left(6), gains.right(6), 0f)
        assertTrue(gains.left(6) > 0f)
    }

    @Test
    fun lfeIsDropped() {
        for (channels in 6..8) {
            assertEquals(0f, gains(channels).left(3), 0f)
            assertEquals(0f, gains(channels).right(3), 0f)
        }
    }

    @Test
    fun stereoIsUntouchedAndMonoGoesToBothSides() {
        assertEquals(listOf(1f, 0f, 0f, 1f), gains(2).toList())
        assertEquals(listOf(1f, 1f), gains(1).toList())
    }

    @Test
    fun unknownLayoutsHaveNoMapping() {
        assertNull(stereoDownmixGains(0))
        assertNull(stereoDownmixGains(9))
        assertNull(stereoDownmixGains(12))
    }
}
