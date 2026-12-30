package mini.pic

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import androidx.exifinterface.media.ExifInterface
import mini.ui.MiniMotion
import mini.ui.MiniTokens
import mini.ui.MiniTransitions
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

private const val REGION_OVERSCAN = 1.25f
private const val REGION_PIXEL_BUDGET = 4_000_000

/** Interactive single-photo canvas with preview scaling, region detail overlays, fling, reset, and vertical swipe paging. */
class PhotoView(context: Context) : View(context) {
    private val viewConfig = ViewConfiguration.get(context)
    private var drawable: Drawable? = null
    private var detailBitmap: Bitmap? = null
    private var detailSource = Rect()
    private var detailSample = Int.MAX_VALUE
    private var sourceWidth = 1
    private var sourceHeight = 1
    private var rawWidth = 1
    private var rawHeight = 1
    private var sourceOrientation = ExifInterface.ORIENTATION_NORMAL
    private var detailEnabled = false
    private var fitScale = 1f
    private var userScale = 1f
    private var tx = 0f
    private var ty = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var detailToken = 0L
    private var photoAngle = 0
    private val verticalSwipe = PhotoSwipe(viewConfig.scaledTouchSlop.toFloat())
    private var swipeAllowed = false
    private var velocityTracker: VelocityTracker? = null
    private val scroller = OverScroller(context)
    private var flinging = false
    private var resetAnimator: ValueAnimator? = null
    private val detailMatrix = Matrix()
    private val detailPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var detailMatrixValid = false

    var onPageDrag: ((Float) -> Unit)? = null
    var onPageRelease: ((Int) -> Unit)? = null
    var onPhotoTouch: ((Boolean) -> Unit)? = null
    var onSingleTap: (() -> Unit)? = null
    var motion: MiniMotion = MiniTokens.Dark.motion
    var preserveStateOnDetach: Boolean = false
    var pageEntryBias = 0f
        set(value) {
            if (field == value) return
            field = value
            postInvalidateOnAnimation()
        }
    var onViewportChanged: ((DetailRequest) -> Unit)? = null

    private val zoomGestures = ZoomGestureHelper(
        context = context,
        currentScale = { userScale },
        applyScale = ::applyScale,
        onDoubleTapReset = ::resetZoomAnimated,
        onSingleTap = { onSingleTap?.invoke() },
    )

    fun setPhotoRotation(degrees: Float) {
        cancelResetAnimation()
        stopFling()
        photoAngle = ((degrees.roundToInt() % 360) + 360) % 360
        updateFitScale()
        postInvalidateOnAnimation()
    }

    private val sideRotated get() = photoAngle == 90 || photoAngle == 270
    private val displayedWidth get() = if (sideRotated) sourceHeight else sourceWidth
    private val displayedHeight get() = if (sideRotated) sourceWidth else sourceHeight

    fun setImageSource(width: Int, height: Int, orientation: Int, enableDetail: Boolean) {
        sourceOrientation = orientation
        rawWidth = width.coerceAtLeast(1)
        rawHeight = height.coerceAtLeast(1)
        val oriented = orientedSize(rawWidth, rawHeight, orientation)
        sourceWidth = oriented.first.coerceAtLeast(1)
        sourceHeight = oriented.second.coerceAtLeast(1)
        detailEnabled = enableDetail
        updateFitScale()
    }

    fun setDrawable(value: Drawable?) {
        cancelResetAnimation()
        stopFling()
        (drawable as? Animatable)?.stop()
        drawable?.callback = null
        drawable = value
        drawable?.callback = this
        userScale = 1f
        tx = 0f
        ty = 0f
        clearDetailBitmap()
        updateFitScale()
        invalidate()
        updatePlayback()
    }

    override fun verifyDrawable(who: Drawable): Boolean = who === drawable || super.verifyDrawable(who)

    override fun invalidateDrawable(who: Drawable) {
        if (who === drawable) postInvalidateOnAnimation() else super.invalidateDrawable(who)
    }

    private var playbackActive = true

    fun setPlaybackActive(active: Boolean) {
        playbackActive = active
        updatePlayback()
    }

    private fun updatePlayback() {
        val animation = drawable as? Animatable ?: return
        if (playbackActive && isShown && isAttachedToWindow && windowVisibility == View.VISIBLE) animation.start()
        else animation.stop()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updatePlayback()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updatePlayback()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        drawable?.callback = this
        updatePlayback()
    }

    fun hasDetailFor(request: DetailRequest): Boolean =
        detailBitmap != null && detailSample <= request.sample &&
            detailSource.left <= request.sourceRect.left && detailSource.top <= request.sourceRect.top &&
            detailSource.right >= request.sourceRect.right && detailSource.bottom >= request.sourceRect.bottom

    fun setDetailBitmap(value: Bitmap, sourceRect: Rect, sample: Int) {
        clearDetailBitmap()
        detailBitmap = value
        detailSource = Rect(sourceRect)
        detailSample = sample.coerceAtLeast(1)
        updateDetailMatrix(value)
        postInvalidateOnAnimation()
    }

    private fun clearDetailBitmap() {
        // Release reference without synchronous recycle() to avoid racing HardwareRenderer frames.
        detailBitmap = null
        detailSource.setEmpty()
        detailMatrixValid = false
        detailSample = Int.MAX_VALUE
    }

    private fun updateFitScale() {
        if (width > 0 && height > 0 && sourceWidth > 0 && sourceHeight > 0) {
            fitScale = min(width.toFloat() / displayedWidth, height.toFloat() / displayedHeight)
            clamp()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateFitScale()
        requestDetailUpdate()
    }

    fun hasImage() = drawable != null

    fun isAtFitScale() = userScale <= 1.015f

    fun isAtRightEdge(): Boolean {
        if (isAtFitScale()) return true
        val scale = fitScale * userScale
        val maxX = max(0f, (displayedWidth * scale - width) / 2f)
        return maxX <= 1f || tx <= -maxX + 1f
    }

    fun zoomBy(delta: Float) {
        cancelResetAnimation()
        stopFling()
        val targetScale = (userScale * exp(delta * .055f)).coerceIn(.1f, 20f)
        applyScale(targetScale, width / 2f, height / 2f, width / 2f, height / 2f)
    }

    private fun resetZoomAnimated() {
        if (abs(userScale - 1f) <= 0.015f && abs(tx) <= 0.5f && abs(ty) <= 0.5f) return
        cancelResetAnimation()
        stopFling()
        val startScale = userScale
        val startTx = tx
        val startTy = ty
        val scaleDelta = abs(ln(startScale.coerceAtLeast(0.01f)))
        val panSpan = max(width, height).coerceAtLeast(1).toFloat()
        val panDelta = hypot(startTx, startTy) / panSpan
        val resetFraction = max(scaleDelta / ln(4f), panDelta).coerceIn(0f, 1f)
        val duration = MiniTransitions.settleDuration(
            remaining = resetFraction,
            span = 1f,
            fullMs = motion.pageEnterMs.toLong(),
            minMs = motion.minSettleMs.toLong(),
        )
        if (!MiniTransitions.isEnabled(context) || duration <= 0L) {
            userScale = 1f
            tx = 0f
            ty = 0f
            clamp()
            invalidate()
            requestDetailUpdate()
            return
        }
        var cancelled = false
        resetAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = MiniTransitions.interpolator(motion.enterEasing)
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                userScale = (startScale * (1f / startScale).pow(fraction)).coerceIn(.1f, 20f)
                tx = startTx * (1f - fraction)
                ty = startTy * (1f - fraction)
                clamp()
                postInvalidateOnAnimation()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (resetAnimator === animation) resetAnimator = null
                    if (cancelled) return
                    userScale = 1f
                    tx = 0f
                    ty = 0f
                    clamp()
                    postInvalidateOnAnimation()
                    requestDetailUpdate()
                }
            })
            start()
        }
    }

    private fun cancelResetAnimation() {
        resetAnimator?.cancel()
        resetAnimator = null
    }

    private fun stopFling() {
        flinging = false
        scroller.abortAnimation()
    }

    private fun applyScale(
        targetScale: Float,
        anchorX: Float,
        anchorY: Float,
        targetX: Float = anchorX,
        targetY: Float = anchorY,
    ) {
        cancelResetAnimation()
        stopFling()
        val boundedScale = targetScale.coerceIn(.1f, 20f)
        val factor = boundedScale / userScale
        if (factor.isFinite() && factor > 0f) {
            tx = targetX - width / 2f - (anchorX - width / 2f - tx) * factor
            ty = targetY - height / 2f - (anchorY - height / 2f - ty) * factor
        }
        userScale = boundedScale
        clamp()
        invalidate()
        requestDetailUpdate()
    }

    fun requestDetailUpdate() {
        if (!detailEnabled || sourceWidth <= 1 || sourceHeight <= 1 || width <= 0 || height <= 0) return
        if (userScale <= 1.12f) {
            if (detailBitmap != null) {
                clearDetailBitmap()
                invalidate()
            }
            return
        }
        val totalScale = (fitScale * userScale).coerceAtLeast(.0001f)
        val viewportWidth = (if (sideRotated) height else width) / totalScale
        val viewportHeight = (if (sideRotated) width else height) / totalScale
        val localX = when (photoAngle) { 90 -> ty; 180 -> -tx; 270 -> -ty; else -> tx }
        val localY = when (photoAngle) { 90 -> -tx; 180 -> -ty; 270 -> tx; else -> ty }
        val centerX = sourceWidth / 2f - localX / totalScale
        val centerY = sourceHeight / 2f - localY / totalScale
        val overscanWidth = viewportWidth * REGION_OVERSCAN
        val overscanHeight = viewportHeight * REGION_OVERSCAN
        val displayRect = ImageRect(
            (centerX - overscanWidth / 2f).roundToInt().coerceIn(0, sourceWidth - 1),
            (centerY - overscanHeight / 2f).roundToInt().coerceIn(0, sourceHeight - 1),
            (centerX + overscanWidth / 2f).roundToInt().coerceIn(1, sourceWidth),
            (centerY + overscanHeight / 2f).roundToInt().coerceIn(1, sourceHeight),
        )
        if (displayRect.width <= 0 || displayRect.height <= 0) return
        val rawRectModel = orientedRectToRaw(displayRect, rawWidth, rawHeight, sourceOrientation)
        val rawRect = Rect(
            rawRectModel.left.coerceIn(0, rawWidth - 1),
            rawRectModel.top.coerceIn(0, rawHeight - 1),
            rawRectModel.right.coerceIn(1, rawWidth),
            rawRectModel.bottom.coerceIn(1, rawHeight),
        )
        val sample = gallerySampleSize(rawRect.width(), rawRect.height(), REGION_PIXEL_BUDGET)
        val request = DetailRequest(++detailToken, rawRect, sample)
        if (!hasDetailFor(request)) onViewportChanged?.invoke(request)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        val letterbox = (height - displayedHeight * fitScale * userScale).coerceAtLeast(0f) / 2f
        canvas.translate(width / 2f + tx, height / 2f + ty + letterbox * pageEntryBias)
        if (photoAngle != 0) canvas.rotate(photoAngle.toFloat())
        canvas.scale(fitScale * userScale, fitScale * userScale)
        drawPreview(canvas)
        drawDetail(canvas)
        canvas.restore()
    }

    private fun drawPreview(canvas: Canvas) {
        val preview = drawable ?: return
        val previewWidth = preview.intrinsicWidth.coerceAtLeast(1)
        val previewHeight = preview.intrinsicHeight.coerceAtLeast(1)
        canvas.save()
        canvas.translate(-sourceWidth / 2f, -sourceHeight / 2f)
        canvas.scale(sourceWidth.toFloat() / previewWidth, sourceHeight.toFloat() / previewHeight)
        preview.setBounds(0, 0, previewWidth, previewHeight)
        preview.draw(canvas)
        canvas.restore()
    }

    private fun updateDetailMatrix(bitmap: Bitmap) {
        val srcPoints = floatArrayOf(
            0f, 0f, bitmap.width.toFloat(), 0f,
            bitmap.width.toFloat(), bitmap.height.toFloat(), 0f, bitmap.height.toFloat(),
        )
        val rawPoints = floatArrayOf(
            detailSource.left.toFloat(), detailSource.top.toFloat(),
            detailSource.right.toFloat(), detailSource.top.toFloat(),
            detailSource.right.toFloat(), detailSource.bottom.toFloat(),
            detailSource.left.toFloat(), detailSource.bottom.toFloat(),
        )
        val displayPoints = FloatArray(8)
        for (i in 0 until 4) {
            val mapped = mapRawPointToOriented(
                rawPoints[i * 2], rawPoints[i * 2 + 1], rawWidth.toFloat(), rawHeight.toFloat(), sourceOrientation
            )
            displayPoints[i * 2] = mapped.first - sourceWidth / 2f
            displayPoints[i * 2 + 1] = mapped.second - sourceHeight / 2f
        }
        detailMatrixValid = detailMatrix.setPolyToPoly(srcPoints, 0, displayPoints, 0, 4)
    }

    private fun drawDetail(canvas: Canvas) {
        val bitmap = detailBitmap ?: return
        if (detailMatrixValid && !bitmap.isRecycled) canvas.drawBitmap(bitmap, detailMatrix, detailPaint)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val wasDoubleTap = zoomGestures.doubleTapZooming
        zoomGestures.onTouchEvent(event)
        if (zoomGestures.doubleTapZooming || zoomGestures.isScaling) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopFling()
                if (!zoomGestures.doubleTapZooming) cancelResetAnimation()
                resetVelocity()
                velocityTracker = VelocityTracker.obtain()
                addVelocityMovement(event)
                lastX = event.rawX
                lastY = event.rawY
                verticalSwipe.reset()
                onPhotoTouch?.invoke(true)
                swipeAllowed = !zoomGestures.doubleTapZooming && event.pointerCount == 1 && onPageRelease != null
                dragging = userScale > 1f && !zoomGestures.doubleTapZooming
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                stopFling()
                cancelResetAnimation()
                zoomGestures.cancelDoubleTap()
                dragging = false
                cancelPhotoSwipe()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                zoomGestures.cancelDoubleTap()
                velocityTracker?.clear()
                val remaining = if (event.actionIndex == 0) 1 else 0
                lastX = event.getX(remaining) + event.rawX - event.x
                lastY = event.getY(remaining) + event.rawY - event.y
                dragging = userScale > 1f
            }
            MotionEvent.ACTION_MOVE -> {
                addVelocityMovement(event)
                movePhoto(event)
            }
            MotionEvent.ACTION_UP -> {
                addVelocityMovement(event)
                velocityTracker?.computeCurrentVelocity(1000, viewConfig.scaledMaximumFlingVelocity.toFloat())
                val velocityX = velocityTracker?.xVelocity ?: 0f
                val velocityY = velocityTracker?.yVelocity ?: 0f
                resetVelocity()
                if (!wasDoubleTap && swipeAllowed) {
                    movePhoto(event)
                    val density = resources.displayMetrics.density
                    val threshold = photoPageThresholdPx(height, density)
                    val hadSwipeDistance = verticalSwipe.distance != 0f
                    val step = verticalSwipe.step(
                        threshold = threshold,
                        velocityY = velocityY,
                        flingVelocity = PHOTO_PAGE_FLING_VELOCITY_DP * density,
                        minFlingDistance = PHOTO_PAGE_FLING_MIN_DISTANCE_DP * density,
                        cancelVelocity = PHOTO_PAGE_CANCEL_VELOCITY_DP * density,
                    )
                    onPageRelease?.invoke(step)
                    if (step == 0 && !hadSwipeDistance && dragging && userScale > 1f) {
                        maybeFling(velocityX, velocityY)
                    }
                } else if (!wasDoubleTap && dragging && userScale > 1f) {
                    maybeFling(velocityX, velocityY)
                }
                swipeAllowed = false
                verticalSwipe.reset()
                dragging = false
                onPhotoTouch?.invoke(false)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                resetVelocity()
                dragging = false
                zoomGestures.cancelDoubleTap()
                cancelPhotoSwipe()
                onPhotoTouch?.invoke(false)
            }
        }
        return true
    }

    private fun maybeFling(velocityX: Float, velocityY: Float) {
        if (hypot(velocityX, velocityY) < viewConfig.scaledMinimumFlingVelocity) return
        val scale = fitScale * userScale
        val maxX = max(0f, (displayedWidth * scale - width) / 2f).roundToInt()
        val maxY = max(0f, (displayedHeight * scale - height) / 2f).roundToInt()
        if (maxX <= 0 && maxY <= 0) return
        flinging = true
        scroller.fling(
            tx.roundToInt(),
            ty.roundToInt(),
            velocityX.roundToInt(),
            velocityY.roundToInt(),
            -maxX,
            maxX,
            -maxY,
            maxY,
        )
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            tx = scroller.currX.toFloat()
            ty = scroller.currY.toFloat()
            clamp()
            if (scroller.isFinished) {
                flinging = false
                requestDetailUpdate()
            }
            postInvalidateOnAnimation()
        } else if (flinging) {
            flinging = false
            requestDetailUpdate()
        }
    }

    private fun addVelocityMovement(event: MotionEvent) {
        val tracker = velocityTracker ?: return
        val ox = event.rawX - event.x
        val oy = event.rawY - event.y
        event.offsetLocation(ox, oy)
        try {
            tracker.addMovement(event)
        } finally {
            event.offsetLocation(-ox, -oy)
        }
    }

    private fun resetVelocity() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun cancelPhotoSwipe() {
        if (swipeAllowed) onPageRelease?.invoke(0)
        swipeAllowed = false
        verticalSwipe.reset()
    }

    private fun movePhoto(event: MotionEvent) {
        val dx = event.rawX - lastX
        val dy = event.rawY - lastY
        lastX = event.rawX
        lastY = event.rawY
        if (zoomGestures.doubleTapZooming || zoomGestures.isScaling || event.pointerCount != 1) {
            cancelPhotoSwipe()
            return
        }
        if (dx == 0f && dy == 0f) return
        val panY = if (swipeAllowed) verticalSwipe.closeBeforePan(dy) else dy
        val priorTy = ty
        if (dragging) {
            val priorTx = tx
            tx += dx
            ty += panY
            clamp()
            if (priorTx != tx || priorTy != ty) {
                postInvalidateOnAnimation()
                requestDetailUpdate()
            }
        }
        if (swipeAllowed) onPageDrag?.invoke(verticalSwipe.drag(dx, dy, panY - (ty - priorTy)))
    }

    private fun clamp() {
        val scale = fitScale * userScale
        val maxX = max(0f, (displayedWidth * scale - width) / 2f)
        val maxY = max(0f, (displayedHeight * scale - height) / 2f)
        tx = tx.coerceIn(-maxX, maxX)
        ty = ty.coerceIn(-maxY, maxY)
    }

    override fun onDetachedFromWindow() {
        cancelResetAnimation()
        stopFling()
        resetVelocity()
        animate().cancel()
        (drawable as? Animatable)?.stop()
        drawable?.let { unscheduleDrawable(it) }
        if (!preserveStateOnDetach) release()
        super.onDetachedFromWindow()
    }

    fun release() {
        preserveStateOnDetach = false
        cancelResetAnimation()
        stopFling()
        resetVelocity()
        animate().cancel()
        (drawable as? Animatable)?.stop()
        drawable?.let { unscheduleDrawable(it) }
        drawable?.callback = null
        drawable = null
        onViewportChanged = null
        onSingleTap = null
        clearDetailBitmap()
    }
}
