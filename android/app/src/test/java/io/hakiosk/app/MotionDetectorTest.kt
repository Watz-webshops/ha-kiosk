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
        d.process(frame(100), w, h)
        assertFalse(d.process(frame(100), w, h))
    }

    @Test fun movingObjectIsMotion() {
        val d = MotionDetector()
        d.process(frame(100, 10 to 10), w, h)
        assertTrue(d.process(frame(100, 200 to 120), w, h))
    }

    @Test fun globalBrightnessChangeIsNoMotion() {
        val d = MotionDetector()
        d.process(frame(100), w, h)
        assertFalse(d.process(frame(140), w, h))
    }

    @Test fun tinyChangeOnlyCountsAtHighSensitivity() {
        val low = MotionDetector(sensitivity = 1)
        val high = MotionDetector(sensitivity = 10)
        val a = frame(100)
        val b = frame(100, 150 to 100, blockSize = 30, blockValue = 140)
        low.process(a, w, h); high.process(a, w, h)
        assertFalse(low.process(b, w, h))
        assertTrue(high.process(b, w, h))
    }

    @Test fun rowStridePaddingIsIgnored() {
        val stride = w + 64
        fun padded(src: ByteArray) = ByteArray(stride * h).also { dst ->
            for (y in 0 until h) {
                System.arraycopy(src, y * w, dst, y * stride, w)
                for (x in w until stride) dst[y * stride + x] = (y * 7).toByte() // garbage
            }
        }
        val d = MotionDetector()
        d.process(padded(frame(100)), w, h, stride)
        assertFalse(d.process(padded(frame(100)), w, h, stride))
    }
}
