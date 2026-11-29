package mini.pic

import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.exp

internal const val PHOTO_PAGE_SWIPE_THRESHOLD_DP = 20f

internal fun photoSwipeVisualDistance(distance: Float, maxOffset: Float): Float {
    val limit = maxOffset.coerceAtLeast(0f)
    if (limit == 0f || distance == 0f) return 0f
    val magnitude = limit * (1f - exp(-abs(distance) / limit))
    return sign(distance) * magnitude
}

/** Receives only vertical motion left over after the image has panned. */
internal class PhotoSwipe(private val slop: Float) {
    private var x = 0f
    private var y = 0f
    private var axis = 0
    var distance = 0f
        private set

    fun drag(dx: Float, dy: Float, unconsumedY: Float): Float {
        x += dx
        y += dy
        if (axis == 0 && maxOf(abs(x), abs(y)) > slop) {
            axis = if (abs(y) > abs(x)) 1 else -1
        }
        if (axis < 0) return 0f
        if (dy != 0f) {
            distance = when {
                abs(unconsumedY) < 0.01f -> 0f
                distance != 0f && sign(distance) != sign(unconsumedY) -> unconsumedY
                else -> distance + unconsumedY
            }
        }
        return if (axis == 1) distance else 0f
    }

    fun step(threshold: Float): Int = when {
        axis != 1 -> 0
        distance < -threshold -> 1
        distance > threshold -> -1
        else -> 0
    }

    fun reset() {
        x = 0f
        y = 0f
        axis = 0
        distance = 0f
    }
}
