package mini.pic

import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import kotlin.math.exp
import kotlin.math.hypot

/** Shared double-tap-reset, double-tap-and-slide, single-tap, and pinch-zoom gesture helper. */
internal class ZoomGestureHelper(
    context: Context,
    private val currentScale: () -> Float,
    private val applyScale: (targetScale: Float, anchorX: Float, anchorY: Float, targetX: Float, targetY: Float) -> Unit,
    private val onDoubleTapReset: (() -> Unit)? = null,
    private val onSingleTap: (() -> Unit)? = null,
) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    var doubleTapZooming: Boolean = false
        private set
    private var doubleTapMoved = false
    private var doubleTapStartX = 0f
    private var doubleTapStartY = 0f
    private var doubleTapAnchorX = 0f
    private var doubleTapAnchorY = 0f
    private var lastDoubleTapY = 0f
    private var pinchFocusX = 0f
    private var pinchFocusY = 0f

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean = true

        override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
            if (doubleTapZooming || scaleDetector.isInProgress) return false
            onSingleTap?.invoke()
            return true
        }

        override fun onDoubleTap(event: MotionEvent): Boolean {
            if (scaleDetector.isInProgress) return false
            doubleTapZooming = true
            doubleTapMoved = false
            doubleTapStartX = event.x
            doubleTapStartY = event.y
            doubleTapAnchorX = event.x
            doubleTapAnchorY = event.y
            lastDoubleTapY = event.y
            return true
        }

        override fun onDoubleTapEvent(event: MotionEvent): Boolean {
            if (!doubleTapZooming) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    doubleTapMoved = false
                    doubleTapStartX = event.x
                    doubleTapStartY = event.y
                    doubleTapAnchorX = event.x
                    doubleTapAnchorY = event.y
                    lastDoubleTapY = event.y
                }
                MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1) {
                    if (!doubleTapMoved) {
                        val dyFromStart = doubleTapStartY - event.y
                        if (hypot(event.x - doubleTapStartX, dyFromStart) <= touchSlop) {
                            return true
                        }
                        doubleTapMoved = true
                        lastDoubleTapY = if (dyFromStart == 0f) {
                            event.y
                        } else {
                            doubleTapStartY - kotlin.math.sign(dyFromStart) * minOf(kotlin.math.abs(dyFromStart), touchSlop)
                        }
                    }
                    val logScale = (lastDoubleTapY - event.y) * DOUBLE_TAP_ZOOM_RATE
                    lastDoubleTapY = event.y
                    if (logScale != 0f) {
                        applyScale(
                            currentScale() * exp(logScale),
                            doubleTapAnchorX,
                            doubleTapAnchorY,
                            doubleTapAnchorX,
                            doubleTapAnchorY,
                        )
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val wasPureDoubleTap = !doubleTapMoved && !scaleDetector.isInProgress
                    doubleTapZooming = false
                    doubleTapMoved = false
                    if (wasPureDoubleTap) onDoubleTapReset?.invoke()
                }
                MotionEvent.ACTION_CANCEL -> {
                    doubleTapZooming = false
                    doubleTapMoved = false
                }
            }
            return true
        }
    })

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            doubleTapZooming = false
            doubleTapMoved = false
            pinchFocusX = detector.focusX
            pinchFocusY = detector.focusY
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            applyScale(
                currentScale() * detector.scaleFactor,
                pinchFocusX,
                pinchFocusY,
                detector.focusX,
                detector.focusY,
            )
            pinchFocusX = detector.focusX
            pinchFocusY = detector.focusY
            return true
        }
    })

    val isScaling: Boolean get() = scaleDetector.isInProgress

    fun onTouchEvent(event: MotionEvent) {
        gestureDetector.onTouchEvent(event)
        scaleDetector.onTouchEvent(event)
    }

    fun cancelDoubleTap() {
        doubleTapZooming = false
        doubleTapMoved = false
    }
}
