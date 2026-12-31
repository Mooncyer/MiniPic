package mini.pic

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.SeekBar
import kotlin.math.abs

internal const val EDGE_SWIPE_MAX_THRESHOLD_DP = 56f
internal const val EDGE_SWIPE_MIN_THRESHOLD_DP = 40f
internal const val EDGE_SWIPE_FLING_VELOCITY_DP = 320f
internal const val EDGE_SWIPE_FLING_MIN_DISTANCE_DP = 12f
internal const val EDGE_SWIPE_CANCEL_VELOCITY_DP = 200f

internal fun shouldTriggerEdgeSwipe(
    dx: Float,
    velocityX: Float,
    fromLeft: Boolean,
    distanceThreshold: Float,
    flingVelocity: Float = Float.MAX_VALUE,
    minFlingDistance: Float = 0f,
    cancelVelocity: Float = Float.MAX_VALUE,
): Boolean {
    val signedDx = if (fromLeft) dx else -dx
    val signedVelocity = if (fromLeft) velocityX else -velocityX
    if (signedVelocity <= -cancelVelocity) return false
    if (signedDx > distanceThreshold) return true
    return signedDx >= minFlingDistance && signedVelocity >= flingVelocity
}

/** Edge-swipe and full-screen horizontal-swipe container with velocity tracking and control protection. */
class GestureFrameLayout(context: Context) : FrameLayout(context) {
    var canDragEdge: ((Boolean) -> Boolean)? = null
    var canDragLeftFullScreen: (() -> Boolean)? = null
    var canDragRightFullScreen: (() -> Boolean)? = null
    var onEdgeProgress: ((Float) -> Unit)? = null
    var onEdgeRelease: ((Float, Float, Boolean, Boolean) -> Unit)? = null
    var beforeTouchDown: (() -> Unit)? = null

    private var downX = 0f
    private var downY = 0f
    private var edge = 0
    private var fullScreenLeft = false
    private var fullScreenRight = false
    private var dragging = false
    private var velocityTracker: VelocityTracker? = null
    private val location = IntArray(2)
    private val edgeWidth get() = 24 * resources.displayMetrics.density
    private val config get() = ViewConfiguration.get(context)
    private val slop get() = config.scaledTouchSlop

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                beforeTouchDown?.invoke()
                resetVelocity()
                downX = event.x
                downY = event.y
                dragging = false
                fullScreenLeft = false
                fullScreenRight = false
                edge = when {
                    event.x < edgeWidth && canDragEdge?.invoke(true) == true -> 1
                    event.x > width - edgeWidth && canDragEdge?.invoke(false) == true -> -1
                    !hitsProtectedControl(this, event.rawX, event.rawY) && canDragRightFullScreen?.invoke() == true -> {
                        fullScreenRight = true
                        1
                    }
                    !hitsProtectedControl(this, event.rawX, event.rawY) && canDragLeftFullScreen?.invoke() == true -> {
                        fullScreenLeft = true
                        -1
                    }
                    else -> 0
                }
                if (edge != 0) {
                    velocityTracker = VelocityTracker.obtain().also { it.addMovement(event) }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (edge != 0) velocityTracker?.addMovement(event)
            }
            MotionEvent.ACTION_CANCEL -> {
                if (!dragging) {
                    edge = 0
                    fullScreenLeft = false
                    fullScreenRight = false
                    resetVelocity()
                }
            }
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP && !dragging) {
            edge = 0
            fullScreenLeft = false
            fullScreenRight = false
            resetVelocity()
        }
        return handled
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> if (!dragging) {
                edge = 0
                fullScreenLeft = false
                fullScreenRight = false
                resetVelocity()
            }
            MotionEvent.ACTION_MOVE -> if (edge != 0) {
                val signedDx = (event.x - downX) * edge
                val absDx = abs(event.x - downX)
                val dy = abs(event.y - downY)
                val fullScreen = fullScreenLeft || fullScreenRight
                val horizontalRatio = if (fullScreen) 1.4f else 1.25f
                if ((fullScreen && signedDx < -slop) ||
                    (dy > slop && absDx <= dy * (if (fullScreen) 1.1f else 1.0f))
                ) {
                    edge = 0
                    fullScreenLeft = false
                    fullScreenRight = false
                    resetVelocity()
                } else if (signedDx > slop && absDx > dy * horizontalRatio) {
                    dragging = true
                    onEdgeProgress?.invoke(edgeOffset(event))
                    return true
                }
            }
        }
        return false
    }

    private fun edgeOffset(event: MotionEvent): Float =
        ((event.x - downX) * edge).coerceIn(0f, width.toFloat()) * edge

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && edge != 0) onInterceptTouchEvent(event)
                if (dragging) onEdgeProgress?.invoke(edgeOffset(event))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                val velocityX = if (dragging && event.actionMasked == MotionEvent.ACTION_UP) {
                    velocityTracker?.addMovement(event)
                    velocityTracker?.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
                    velocityTracker?.xVelocity ?: 0f
                } else 0f
                if (dragging) {
                    val cancelled = event.actionMasked != MotionEvent.ACTION_UP
                    if (!cancelled) onEdgeProgress?.invoke(edgeOffset(event))
                    onEdgeRelease?.invoke(edgeOffset(event), velocityX, edge > 0, cancelled)
                }
                edge = 0
                fullScreenLeft = false
                fullScreenRight = false
                dragging = false
                resetVelocity()
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
        }
        return true
    }

    private fun resetVelocity() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun hitsProtectedControl(view: View, rawX: Float, rawY: Float): Boolean {
        if (!view.isShown) return false
        if (view is SeekBar || view is EditText) {
            view.getLocationOnScreen(location)
            return rawX >= location[0] && rawX <= location[0] + view.width &&
                rawY >= location[1] && rawY <= location[1] + view.height
        }
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                if (hitsProtectedControl(view.getChildAt(i), rawX, rawY)) return true
            }
        }
        return false
    }

    override fun onDetachedFromWindow() {
        resetVelocity()
        super.onDetachedFromWindow()
    }
}
