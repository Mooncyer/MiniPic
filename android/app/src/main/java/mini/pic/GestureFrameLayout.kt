package mini.pic

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/** Edge-swipe container handling left-edge back and right-edge sub-page entry gestures. */
class GestureFrameLayout(context: Context) : FrameLayout(context) {
    var canDragEdge: ((Boolean) -> Boolean)? = null
    var onEdgeProgress: ((Float) -> Unit)? = null
    var onEdgeRelease: ((Float, Boolean, Boolean) -> Unit)? = null
    var beforeTouchDown: (() -> Unit)? = null

    private var downX = 0f
    private var downY = 0f
    private var edge = 0
    private var dragging = false
    private val edgeWidth get() = 24 * resources.displayMetrics.density
    private val slop get() = ViewConfiguration.get(context).scaledTouchSlop

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            beforeTouchDown?.invoke()
            downX = event.x
            downY = event.y
            dragging = false
            edge = when {
                event.x < edgeWidth && canDragEdge?.invoke(true) == true -> 1
                event.x > width - edgeWidth && canDragEdge?.invoke(false) == true -> -1
                else -> 0
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> if (!dragging) edge = 0
            MotionEvent.ACTION_MOVE -> if (edge != 0) {
                val dx = (event.x - downX) * edge
                val dy = abs(event.y - downY)
                if (dy > slop && dy >= abs(dx)) edge = 0
                else if (dx > slop) {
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
                if (dragging) {
                    val cancelled = event.actionMasked != MotionEvent.ACTION_UP
                    if (!cancelled) onEdgeProgress?.invoke(edgeOffset(event))
                    onEdgeRelease?.invoke(edgeOffset(event), edge > 0, cancelled)
                }
                edge = 0
                dragging = false
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
        }
        return true
    }
}
