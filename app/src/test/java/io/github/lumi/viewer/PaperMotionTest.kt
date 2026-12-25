package io.github.lumi.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperMotionTest {
    @Test fun tapAndReleaseTravelMonotonicallyAndLandAtRest() {
        for (paired in listOf(false, true)) {
            for (distance in listOf(0.02f, 0.2f, 0.6f, 1f)) {
                for (velocity in listOf(-3f, 0f, 1.5f, 6f, 40f)) {
                    val motion = PaperMotion(paired, distance, velocity)
                    val path = (0..100).map { motion.getInterpolation(it / 100f) }
                    assertEquals(0f, path.first(), 0f)
                    assertEquals(1f, path.last(), 0f)
                    assertTrue(path.zipWithNext().all { (a, b) -> a <= b })
                    assertTrue(1f - path[99] < 0.001f)
                    if (velocity <= 0f) assertTrue(path[1] < 0.001f)
                }
            }
        }
    }

    @Test fun releaseCarriesFingerSpeedAndFlicksFinishSooner() {
        val slow = PaperMotion(true, 0.6f, 1.5f)
        val quick = PaperMotion(true, 0.6f, 6f)
        for ((motion, expected) in listOf(slow to 1.5f, quick to 6f)) {
            val initially = 0.6f * motion.getInterpolation(0.001f)
            assertEquals(expected, initially * 1_000_000f / motion.duration, 0.02f)
        }
        assertTrue(quick.duration < slow.duration)
    }
}
