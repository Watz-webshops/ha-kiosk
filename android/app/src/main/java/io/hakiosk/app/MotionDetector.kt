package io.hakiosk.app

import kotlin.math.abs

/**
 * Frame-difference motion detection on a grayscale (luma) image.
 * The frame is reduced to a small grid of block averages; motion is reported when enough
 * blocks changed in two frames in a row. A global brightness shift (auto exposure, lights switched on) is
 * subtracted first, so it does not count as motion.
 */
class MotionDetector(sensitivity: Int = 5, private val gridW: Int = 32, private val gridH: Int = 24) {
    private var previous: IntArray? = null
    private var hits = 0

    var sensitivity: Int = sensitivity.coerceIn(1, 10)
        set(v) { field = v.coerceIn(1, 10) }

    /** Difference per block (0..255) above which a block counts as changed. */
    internal val blockThreshold: Int get() = (40 - sensitivity * 3).coerceAtLeast(MIN_BLOCK_DIFF)

    /** Fraction of blocks that must change. */
    internal val areaThreshold: Double get() = 0.02 * (11 - sensitivity) / 5.0

    fun reset() { previous = null; hits = 0 }

    /** [luma] holds [height] rows of [rowStride] bytes, of which the first [width] are pixels. */
    fun process(luma: ByteArray, width: Int, height: Int, rowStride: Int = width): Boolean {
        val grid = downsample(luma, width, height, rowStride)
        val prev = previous
        previous = grid
        if (prev == null) return false

        var meanShift = 0L
        for (i in grid.indices) meanShift += grid[i] - prev[i]
        val shift = (meanShift / grid.size).toInt()

        var changed = 0
        val threshold = blockThreshold
        for (i in grid.indices) {
            if (abs(grid[i] - prev[i] - shift) > threshold) changed++
        }
        // Two changed frames in a row: a single noisy frame (sensor noise, flicker) is ignored.
        hits = if (changed.toDouble() / grid.size >= areaThreshold) hits + 1 else 0
        return hits >= 2
    }

    private fun downsample(luma: ByteArray, width: Int, height: Int, rowStride: Int): IntArray {
        val out = IntArray(gridW * gridH)
        val bw = width / gridW
        val bh = height / gridH
        if (bw == 0 || bh == 0) return out
        // Sample every 2nd pixel in each direction: plenty for block averages.
        for (gy in 0 until gridH) {
            for (gx in 0 until gridW) {
                var sum = 0
                var n = 0
                var y = gy * bh
                while (y < (gy + 1) * bh) {
                    var x = gx * bw
                    val row = y * rowStride
                    while (x < (gx + 1) * bw) {
                        sum += luma[row + x].toInt() and 0xFF
                        n++
                        x += 2
                    }
                    y += 2
                }
                out[gy * gridW + gx] = if (n == 0) 0 else sum / n
            }
        }
        return out
    }

    companion object {
        /** Block differences below this are always noise (low light). */
        const val MIN_BLOCK_DIFF = 12
    }
}
