package mini.pic

import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import kotlin.math.exp

/** Shared double-tap-and-slide and pinch-zoom gesture detector for PhotoView and MangaView. */
internal class ZoomGestureHelper(
    context: Context,
    private val currentScale: () -> Float,
    private val applyScale: (targetScale: Float, anchorX: Float, anchorY: Float, targetX: Float, targetY: Float) -> Unit,
) {
    var doubleTapZooming: Boolean = false
        private set
    private var doubleTapAnchorX = 0f
    private var doubleTapAnchorY = 0f
    private var lastDoubleTapY = 0f
    private var pinchFocusX = 0f
    private var pinchFocusY = 0f

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean = true

        override fun onDoubleTap(event: MotionEvent): Boolean {
            if (scaleDetector.isInProgress) return false
            doubleTapZooming = true
            return true
        }

        override fun onDoubleTapEvent(event: MotionEvent): Boolean {
            if (!doubleTapZooming) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    doubleTapAnchorX = event.x
                    doubleTapAnchorY = event.y
                    lastDoubleTapY = event.y
                }
                MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1) {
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
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> doubleTapZooming = false
            }
            return true
        }
    })

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            doubleTapZooming = false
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
    }
}
