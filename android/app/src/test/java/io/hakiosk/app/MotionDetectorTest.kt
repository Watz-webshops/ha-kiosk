package io.hakiosk.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionDetectorTest {
    private val w = 320
    private val h = 240

    private fun frame(base: Int, block: Pair<Int, Int>? = null, blockSize: Int = 60, blockValue: Int = 250): ByteArray {
        val f = ByteArray(w * h) { base.toByte() }
        block?.let { (bx, by) ->
            for (y in by until (by + blockSize).coerceAtMost(h)) for (x in bx until (bx + blockSize).coerceAtMost(w)) {
                f[y * w + x] = blockValue.toByte()
            }
        }
        return f
    }

    @Test fun firstFrameIsNeverMotion() {
        assertFalse(MotionDetector().process(frame(100), w, h))
    }

    @Test fun identicalFramesAreNoMotion() {
        val d = MotionDetector()
        repeat(5) { assertFalse(d.process(frame(100), w, h)) }
    }

    @Test fun movingObjectIsMotionOnSecondChangedFrame() {
        val d = MotionDetector()
        d.process(frame(100, 10 to 10), w, h)
        assertFalse(d.process(frame(100, 120 to 60), w, h))   // first changed frame
        assertTrue(d.process(frame(100, 240 to 160), w, h))   // second in a row
    }

    @Test fun singleNoisyFrameIsNoMotion() {
        val d = MotionDetector()
        d.process(frame(100), w, h)
        assertFalse(d.process(frame(100, 100 to 100), w, h))  // a blip …
        assertFalse(d.process(frame(100, 100 to 100), w, h))  // … that stays: no further change
        assertFalse(d.process(frame(100, 100 to 100), w, h))
    }

    @Test fun lowLightNoiseIsIgnored() {
        val d = MotionDetector(sensitivity = 10)
        d.process(frame(20), w, h)
        // Large area, but only 10 levels of difference: below MIN_BLOCK_DIFF.
        assertFalse(d.process(frame(20, 0 to 0, blockSize = 200, blockValue = 30), w, h))
        assertFalse(d.process(frame(20), w, h))
    }

    @Test fun globalBrightnessChangeIsNoMotion() {
        val d = MotionDetector()
        d.process(frame(100), w, h)
        assertFalse(d.process(frame(140), w, h))
        assertFalse(d.process(frame(100), w, h))
    }

    @Test fun tinyChangeOnlyCountsAtHighSensitivity() {
        val low = MotionDetector(sensitivity = 1)
        val high = MotionDetector(sensitivity = 10)
        val seq = listOf(frame(100), frame(100, 150 to 100, 30, 140), frame(100, 200 to 150, 30, 140))
        var lowHit = false; var highHit = false
        for (f in seq) { lowHit = low.process(f, w, h) || lowHit; highHit = high.process(f, w, h) || highHit }
        assertFalse(lowHit)
        assertTrue(highHit)
    }

    @Test fun rowStridePaddingIsIgnored() {
        val stride = w + 64
        fun padded(src: ByteArray) = ByteArray(stride * h).also { dst ->
            for (y in 0 until h) {
                System.arraycopy(src, y * w, dst, y * stride, w)
                for (x in w until stride) dst[y * stride + x] = (y * 7 + x).toByte() // garbage
            }
        }
        val d = MotionDetector()
        repeat(3) { assertFalse(d.process(padded(frame(100)), w, h, stride)) }
    }
}
