package io.github.lumi.viewer

import android.animation.TimeInterpolator
import kotlin.math.roundToLong
import kotlin.math.sqrt

// Distance and velocity are in screen widths and widths per second, respectively.
internal class PaperMotion(paired: Boolean, distance: Float = 1f, velocity: Float = 0f) : TimeInterpolator {
    private val speed = velocity.coerceAtLeast(0f)
    private val restingTime = (if (paired) 420f else 360f) * sqrt(distance)
    val duration = (if (speed > 0) minOf(restingTime, 2000f * distance / speed) else restingTime)
        .roundToLong().coerceAtLeast(64L)
    private val slope = (speed * duration / (1000f * distance)).coerceIn(0f, 3f)

    // Hermite easing continues a flick at release speed and lands at rest.
    // A tap or a stationary finger starts at rest too. Bound the slope to avoid overshoot.
    override fun getInterpolation(input: Float): Float {
        val remaining = 1f - input
        return input * input * (3f - 2f * input) + slope * input * remaining * remaining
    }
}
