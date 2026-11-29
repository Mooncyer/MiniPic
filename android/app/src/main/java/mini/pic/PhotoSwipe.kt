package mini.pic

import kotlin.math.abs
import kotlin.math.sign

internal const val PHOTO_PAGE_SWIPE_THRESHOLD_DP = 20f

/** Tracks finger motion left over after panning, independently of the page's visual position. */
internal class PhotoSwipe(private val slop: Float) {
    private var x = 0f
    private var y = 0f
    private var axis = 0
    var distance = 0f
        private set

    /** Close the open page before applying the remaining reverse motion to the image. */
    fun closeBeforePan(dy: Float): Float {
        if (axis != 1 || distance == 0f || dy == 0f || sign(dy) == sign(distance)) return dy
        val consumed = sign(dy) * minOf(abs(dy), abs(distance))
        distance += consumed
        return dy - consumed
    }

    fun drag(dx: Float, dy: Float, unconsumedY: Float): Float {
        x += dx
        y += dy
        if (axis == 0) {
            axis = when {
                abs(y) > slop && abs(y) > abs(x) -> 1
                // A small diagonal wobble should not permanently steal a vertical swipe.
                abs(x) > slop && abs(x) > abs(y) * 1.25f -> -1
                else -> 0
            }
            if (axis < 0) distance = 0f
        }
        if (axis < 0) return 0f
        if (unconsumedY != 0f) {
            distance = if (axis == 0 && distance != 0f && sign(distance) != sign(unconsumedY))
                unconsumedY else distance + unconsumedY
        } else if (axis == 0 && dy != 0f) distance = 0f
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
