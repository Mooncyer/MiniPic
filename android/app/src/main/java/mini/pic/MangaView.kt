package mini.pic

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.OverScroller
import mini.ui.MiniMotion
import mini.ui.MiniTokens
import mini.ui.MiniTransitions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

internal const val MANGA_MIN_KEEP_RADIUS = 2
private const val MANGA_LOAD_PREFETCH_SCREENS = 1f
private const val MANGA_KEEP_PREFETCH_SCREENS = 1.25f

internal fun findFirstIntersectingMangaPage(pageTops: FloatArray, pageCount: Int, contentY: Float): Int {
    var low = 0
    var high = pageCount
    while (low < high) {
        val mid = (low + high) ushr 1
        if (pageTops[mid + 1] < contentY) low = mid + 1 else high = mid
    }
    return low.coerceAtMost(pageCount)
}

internal fun findLastIntersectingMangaPage(pageTops: FloatArray, pageCount: Int, contentY: Float): Int {
    var low = 0
    var high = pageCount - 1
    var result = 0
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (pageTops[mid] <= contentY) {
            result = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return result
}

internal fun mangaPageWindow(
    pageTops: FloatArray,
    pageCount: Int,
    contentOffset: Float,
    viewportHeight: Int,
    zoom: Float,
    prefetchAboveScreens: Float,
    prefetchBelowScreens: Float,
    centerPage: Int = -1,
    minRadius: Int = 0,
): IntRange {
    if (pageCount <= 0) return IntRange.EMPTY
    val safeZoom = zoom.coerceAtLeast(0.01f)
    val viewH = viewportHeight.coerceAtLeast(1).toFloat()
    val minTop = (contentOffset - viewH * prefetchAboveScreens).coerceAtLeast(0f) / safeZoom
    val maxBottom = (contentOffset + viewH * (1f + prefetchBelowScreens)) / safeZoom
    val firstInWindow = findFirstIntersectingMangaPage(pageTops, pageCount, minTop).coerceIn(0, pageCount - 1)
    val lastInWindow = findLastIntersectingMangaPage(pageTops, pageCount, maxBottom).coerceIn(firstInWindow, pageCount - 1)
    val low = if (centerPage >= 0 && minRadius > 0) minOf(firstInWindow, centerPage - minRadius) else firstInWindow
    val high = if (centerPage >= 0 && minRadius > 0) maxOf(lastInWindow, centerPage + minRadius) else lastInWindow
    return low.coerceIn(0, pageCount - 1)..high.coerceIn(0, pageCount - 1)
}

interface ViewerSurface {
    fun isAtFitScale(): Boolean
    fun zoomBy(delta: Float)
}

class MangaPageMetrics(val width: Int, val height: Int)

class MangaZoomState(val zoom: Float, val panX: Float, val contentOffset: Float)

internal fun mangaZoomState(
    state: MangaZoomState,
    viewportWidth: Float,
    targetZoom: Float,
    anchorX: Float,
    anchorY: Float,
    targetX: Float = anchorX,
    targetY: Float = anchorY
): MangaZoomState {
    val boundedZoom = targetZoom.coerceIn(.5f, 4f)
    val factor = boundedZoom / state.zoom
    if (!factor.isFinite() || factor <= 0f) return MangaZoomState(boundedZoom, state.panX, state.contentOffset)
    val contentX = (anchorX - viewportWidth / 2f - state.panX) / state.zoom + viewportWidth / 2f
    val contentY = (anchorY + state.contentOffset) / state.zoom
    return MangaZoomState(
        boundedZoom,
        targetX - viewportWidth / 2f - (contentX - viewportWidth / 2f) * boundedZoom,
        contentY * boundedZoom - targetY
    )
}

class MangaView(
    context: android.content.Context,
    private val pages: List<Pic>,
    private val executor: ExecutorService,
    private val readMetrics: (Pic) -> MangaPageMetrics?,
    private val loadBitmap: (Pic, Int) -> Bitmap?,
    private val initialPage: Int = 0,
    private val initialPageOffsetRatio: Float = 0f,
    private val motion: MiniMotion = MiniTokens.Dark.motion,
) : View(context), ViewerSurface {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val drawRect = RectF()
    private val pageList = pages.toMutableList()
    private val metrics = ArrayList<MangaPageMetrics?>(pages.size).apply { repeat(pages.size) { add(null) } }
    private var pageTops = FloatArray(pages.size + 1)
    private val bitmaps = hashMapOf<Int, Bitmap>()
    private val bitmapScales = hashMapOf<Int, Float>()
    private val loading = hashSetOf<Int>()
    private val metricsFutures = mutableListOf<Future<*>>()
    private val bitmapFutures = hashMapOf<Int, Future<*>>()
    private var contentOffset = 0f
    private var zoom = 1f
    private var panX = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var flinging = false
    private var velocityTracker: VelocityTracker? = null
    private val scroller = OverScroller(context)
    private var resetAnimator: ValueAnimator? = null
    private var generation = 0L
    private var pageMutationGeneration = 0L
    private var sizesRequested = false
    private var pendingMetrics = 0
    private var layoutReady = false
    private var restoredInitialPage = initialPage <= 0 && initialPageOffsetRatio <= 0f
    var onPageChanged: ((Int) -> Unit)? = null
    var onScrollIdle: (() -> Unit)? = null
    var preserveStateOnDetach: Boolean = false
    var onSingleTap: (() -> Unit)? = null
    private var currentPage = -1

    private val zoomGestures = ZoomGestureHelper(
        context = context,
        currentScale = { zoom },
        applyScale = ::applyScale,
        onDoubleTapReset = ::resetZoomAnimated,
        onSingleTap = { onSingleTap?.invoke() },
    )

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        requestMetrics()
        clampPosition()
        scheduleVisibleLoads()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        requestMetrics()
        if (!layoutReady) {
            paint.color = Color.WHITE
            paint.textSize = 16f * resources.displayMetrics.density
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(context.s(S.LOADING_MANGA), width / 2f, height / 2f, paint)
            paint.textAlign = Paint.Align.LEFT
            return
        }
        val loadRange = currentLoadRange()
        var visiblePage = -1
        for (index in loadRange) {
            val top = pageTops[index] * zoom
            val bottom = pageTops[index + 1] * zoom
            if (bottom >= contentOffset && visiblePage < 0) visiblePage = index
            bitmaps[index]?.let { bitmap ->
                if (!bitmap.isRecycled) {
                    val pageWidth = width * zoom
                    val left = (width - pageWidth) / 2f + panX
                    drawRect.set(left, top - contentOffset, left + pageWidth, bottom - contentOffset)
                    canvas.drawBitmap(bitmap, null, drawRect, paint)
                }
            }
        }
        if (visiblePage != currentPage) {
            currentPage = visiblePage
            if (visiblePage >= 0) post { onPageChanged?.invoke(visiblePage) }
        }
        evictFarBitmaps(visiblePage)
        scheduleVisibleLoads()
    }

    override fun isAtFitScale(): Boolean = false

    fun isAtRightEdge(): Boolean {
        if (zoom <= 1.015f) return true
        val maxPan = max(0f, (width * zoom - width) / 2f)
        return maxPan <= 1f || panX <= -maxPan + 1f
    }

    internal fun currentProgress(): MangaReadingProgress? {
        if (!layoutReady || pageList.isEmpty()) return null
        return calculateMangaProgress(pageList, pageTops, contentOffset, zoom)
    }

    internal fun currentPageIndex(): Int = currentPage.coerceIn(0, (pageList.size - 1).coerceAtLeast(0))

    internal fun replacePageAt(index: Int, updated: Pic): Boolean {
        if (index !in pageList.indices) return false
        pageList[index] = updated
        return true
    }

    /**
     * Removes a page in-place while preserving already-decoded bitmaps for remaining pages.
     * Returns false when the layout is not ready, index is invalid, or this was the last page.
     */
    internal fun removePageAt(index: Int): Boolean {
        if (!layoutReady || index !in pageList.indices || pageList.size <= 1) return false
        cancelResetAnimation()
        stopFling()
        pageMutationGeneration++
        bitmapFutures.values.forEach { it.cancel(true) }
        bitmapFutures.clear()
        loading.clear()
        val nextOffset = mangaOffsetAfterPageRemoval(pageTops, index, contentOffset, zoom, height)
        pageList.removeAt(index)
        metrics.removeAt(index)
        buildPageOffsets()

        val shiftedBitmaps = hashMapOf<Int, Bitmap>()
        for ((key, bitmap) in bitmaps) {
            if (key < index) shiftedBitmaps[key] = bitmap
            else if (key > index) shiftedBitmaps[key - 1] = bitmap
        }
        bitmaps.clear()
        bitmaps.putAll(shiftedBitmaps)

        val shiftedScales = hashMapOf<Int, Float>()
        for ((key, scale) in bitmapScales) {
            if (key < index) shiftedScales[key] = scale
            else if (key > index) shiftedScales[key - 1] = scale
        }
        bitmapScales.clear()
        bitmapScales.putAll(shiftedScales)

        contentOffset = nextOffset
        clampPosition()
        currentPage = findFirstIntersectingMangaPage(pageTops, pageList.size, contentOffset / zoom.coerceAtLeast(0.01f))
            .coerceIn(0, pageList.size - 1)
        evictFarBitmaps(currentPage)
        scheduleVisibleLoads()
        invalidate()
        return true
    }

    override fun zoomBy(delta: Float) {
        cancelResetAnimation()
        stopFling()
        applyScale(zoom * exp(delta * .055f), width / 2f, height / 2f, width / 2f, height / 2f)
    }

    private fun resetZoomAnimated() {
        if (abs(zoom - 1f) <= 0.015f && abs(panX) <= 0.5f) return
        cancelResetAnimation()
        stopFling()
        val startZoom = zoom
        val startPanX = panX
        val startOffset = contentOffset
        val targetState = mangaZoomState(
            MangaZoomState(startZoom, startPanX, startOffset),
            width.toFloat(),
            1f,
            width / 2f,
            height / 2f,
        )
        val maxTargetOffset = if (layoutReady) max(0f, pageTops.last() - height) else Float.MAX_VALUE
        val targetOffset = targetState.contentOffset.coerceIn(0f, maxTargetOffset)
        val scaleDelta = abs(ln(startZoom.coerceAtLeast(0.01f)))
        val panDelta = if (width > 0) abs(startPanX) / width.toFloat() else 0f
        val resetFraction = max(scaleDelta / ln(4f), panDelta).coerceIn(0f, 1f)
        val duration = MiniTransitions.settleDuration(
            remaining = resetFraction,
            span = 1f,
            fullMs = motion.pageEnterMs.toLong(),
            minMs = motion.minSettleMs.toLong(),
        )
        if (!MiniTransitions.isEnabled(context) || duration <= 0L) {
            zoom = 1f
            panX = 0f
            contentOffset = targetOffset
            clampPosition()
            invalidate()
            scheduleVisibleLoads()
            onScrollIdle?.invoke()
            return
        }
        var cancelled = false
        resetAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = MiniTransitions.interpolator(motion.enterEasing)
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                zoom = (startZoom * (1f / startZoom).pow(fraction)).coerceIn(.5f, 4f)
                panX = startPanX * (1f - fraction)
                contentOffset = startOffset + (targetOffset - startOffset) * fraction
                clampPosition()
                postInvalidateOnAnimation()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (resetAnimator === animation) resetAnimator = null
                    if (cancelled) return
                    zoom = 1f
                    panX = 0f
                    contentOffset = targetOffset
                    clampPosition()
                    postInvalidateOnAnimation()
                    scheduleVisibleLoads()
                    onScrollIdle?.invoke()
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
        targetZoom: Float,
        anchorX: Float,
        anchorY: Float,
        targetX: Float = anchorX,
        targetY: Float = anchorY
    ) {
        cancelResetAnimation()
        stopFling()
        val state = mangaZoomState(
            MangaZoomState(zoom, panX, contentOffset),
            width.toFloat(),
            targetZoom,
            anchorX,
            anchorY,
            targetX,
            targetY
        )
        zoom = state.zoom
        panX = state.panX
        contentOffset = state.contentOffset
        clampPosition()
        invalidate()
        scheduleVisibleLoads()
    }

    fun scrollByPixels(delta: Int) {
        scrollByDistance(delta.toFloat())
    }

    fun scrollByDistance(delta: Float) {
        if (delta == 0f) return
        cancelResetAnimation()
        stopFling()
        contentOffset += delta
        clampPosition()
        invalidate()
        scheduleVisibleLoads()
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
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                velocityTracker?.addMovement(event)
                lastX = event.x
                lastY = event.y
                dragging = !zoomGestures.doubleTapZooming
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                stopFling()
                cancelResetAnimation()
                zoomGestures.cancelDoubleTap()
                dragging = false
            }
            MotionEvent.ACTION_POINTER_UP -> {
                zoomGestures.cancelDoubleTap()
                velocityTracker?.clear()
                val remaining = if (event.actionIndex == 0) 1 else 0
                lastX = event.getX(remaining)
                lastY = event.getY(remaining)
                dragging = true
            }
            MotionEvent.ACTION_MOVE -> if (dragging && !zoomGestures.doubleTapZooming && !zoomGestures.isScaling && event.pointerCount == 1) {
                velocityTracker?.addMovement(event)
                val dx = event.x - lastX
                val dy = event.y - lastY
                panX += dx
                contentOffset -= dy
                lastX = event.x
                lastY = event.y
                clampPosition()
                invalidate()
                scheduleVisibleLoads()
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val velocityY = velocityTracker?.yVelocity?.toInt() ?: 0
                velocityTracker?.recycle()
                velocityTracker = null
                dragging = false
                if (!wasDoubleTap) {
                    val maxOffset = max(0f, totalHeight() - height).roundToInt()
                    if (abs(velocityY) > 200 && maxOffset > 0) {
                        flinging = true
                        scroller.fling(0, contentOffset.roundToInt(), 0, -velocityY, 0, 0, 0, maxOffset)
                        postInvalidateOnAnimation()
                    } else if (layoutReady) {
                        onScrollIdle?.invoke()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.recycle()
                velocityTracker = null
                dragging = false
                zoomGestures.cancelDoubleTap()
            }
        }
        return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            contentOffset = scroller.currY.toFloat()
            clampPosition()
            scheduleVisibleLoads()
            if (scroller.isFinished) {
                flinging = false
                onScrollIdle?.invoke()
            }
            postInvalidateOnAnimation()
        } else if (flinging) {
            flinging = false
            onScrollIdle?.invoke()
        }
    }

    private fun requestMetrics() {
        if (sizesRequested || pageList.isEmpty()) return
        sizesRequested = true
        pendingMetrics = pageList.size
        val token = generation
        val mutation = pageMutationGeneration
        pageList.forEachIndexed { index, page ->
            val future = executor.submit {
                if (token != generation || Thread.currentThread().isInterrupted) return@submit
                val value = try { readMetrics(page) } catch (_: Exception) { null }
                if (token != generation || Thread.currentThread().isInterrupted) return@submit
                post {
                    if (token != generation || mutation != pageMutationGeneration || !isAttachedToWindow) return@post
                    metrics[index] = value?.takeIf { it.width > 0 && it.height > 0 } ?: MangaPageMetrics(1, 1)
                    pendingMetrics--
                    if (pendingMetrics == 0) {
                        metricsFutures.clear()
                        buildPageOffsets()
                        layoutReady = true
                        if (!restoredInitialPage) {
                            restoredInitialPage = true
                            val clamped = initialPage.coerceIn(pageList.indices)
                            val pageTop = pageTops[clamped]
                            val pageSpan = pageTops[clamped + 1] - pageTop
                            contentOffset = (pageTop + initialPageOffsetRatio.coerceIn(0f, 0.999f) * pageSpan) * zoom
                            currentPage = clamped
                        }
                        clampPosition()
                        scheduleVisibleLoads()
                    }
                    invalidate()
                }
            }
            metricsFutures += future
        }
    }

    private fun buildPageOffsets() {
        if (pageTops.size != pageList.size + 1) pageTops = FloatArray(pageList.size + 1)
        pageTops[0] = 0f
        for (index in pageList.indices) pageTops[index + 1] = pageTops[index] + pageHeight(metrics[index])
    }

    private fun currentLoadRange(): IntRange = mangaPageWindow(
        pageTops = pageTops,
        pageCount = pageList.size,
        contentOffset = contentOffset,
        viewportHeight = height,
        zoom = zoom,
        prefetchAboveScreens = MANGA_LOAD_PREFETCH_SCREENS,
        prefetchBelowScreens = MANGA_LOAD_PREFETCH_SCREENS,
    )

    private fun currentKeepRange(center: Int = currentPage): IntRange = mangaPageWindow(
        pageTops = pageTops,
        pageCount = pageList.size,
        contentOffset = contentOffset,
        viewportHeight = height,
        zoom = zoom,
        prefetchAboveScreens = MANGA_KEEP_PREFETCH_SCREENS,
        prefetchBelowScreens = MANGA_KEEP_PREFETCH_SCREENS,
        centerPage = center,
        minRadius = MANGA_MIN_KEEP_RADIUS,
    )

    private fun scheduleVisibleLoads() {
        if (width <= 0 || pageList.isEmpty() || !layoutReady) return
        for (index in currentLoadRange()) {
            requestBitmap(index)
        }
    }

    private fun requestBitmap(index: Int) {
        val targetScale = zoom
        if (loading.contains(index)) return
        val existingScale = bitmapScales[index]
        if (bitmaps[index] != null && existingScale != null && existingScale >= targetScale * .85f) return
        loading += index
        val token = generation
        val mutation = pageMutationGeneration
        val page = pageList[index]
        val targetWidth = (width * targetScale).roundToInt().coerceIn(1, 2400)
        val future = executor.submit {
            if (token != generation || Thread.currentThread().isInterrupted) return@submit
            val bitmap = try { loadBitmap(page, targetWidth) } catch (_: Exception) { null }
            post {
                if (mutation != pageMutationGeneration) return@post
                loading -= index
                bitmapFutures.remove(index)
                if (token != generation || !isAttachedToWindow) return@post
                if (bitmap != null) {
                    if (index !in currentKeepRange()) {
                        return@post
                    }
                    bitmaps[index] = bitmap
                    bitmapScales[index] = targetScale
                    enforceBitmapBudget(currentPageIndex())
                    invalidate()
                }
            }
        }
        bitmapFutures[index] = future
    }

    private val maxCachedBitmapBytes = 24L * 1024L * 1024L

    private fun enforceBitmapBudget(keepCenter: Int) {
        var total = 0L
        bitmaps.values.forEach { total += it.allocationByteCount.toLong() }
        if (total <= maxCachedBitmapBytes) return
        val ordered = bitmaps.keys.sortedByDescending { kotlin.math.abs(it - keepCenter) }
        for (idx in ordered) {
            if (total <= maxCachedBitmapBytes) break
            if (idx == keepCenter) continue
            val removed = bitmaps.remove(idx)
            bitmapScales.remove(idx)
            if (removed != null) total -= removed.allocationByteCount.toLong()
        }
    }

    fun trimMemory(keepVisibleOnly: Boolean) {
        if (!layoutReady || pageList.isEmpty()) {
            bitmaps.clear()
            bitmapScales.clear()
            return
        }
        if (!keepVisibleOnly) {
            bitmaps.clear()
            bitmapScales.clear()
            invalidate()
            return
        }
        val center = currentPageIndex()
        val iterator = bitmaps.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key != center) {
                bitmapScales.remove(entry.key)
                iterator.remove()
            }
        }
        invalidate()
    }

    private fun evictFarBitmaps(center: Int) {
        if (!layoutReady || pageList.isEmpty()) return
        val keep = currentKeepRange(center)
        val iterator = bitmaps.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in keep) {
                bitmapScales.remove(entry.key)
                iterator.remove()
            }
        }
        enforceBitmapBudget(center)
    }

    private fun pageHeight(value: MangaPageMetrics?): Float {
        if (width <= 0) return 1f
        val ratio = if (value == null || value.width <= 0) 1f else value.height.toFloat() / value.width
        return max(1f, width * ratio)
    }

    private fun totalHeight(): Float = if (layoutReady) pageTops.last() * zoom else 0f

    private fun clampPosition() {
        val maxOffset = max(0f, totalHeight() - height)
        contentOffset = contentOffset.coerceIn(0f, maxOffset)
        val pageWidth = width * zoom
        val maxPan = max(0f, (pageWidth - width) / 2f)
        panX = panX.coerceIn(-maxPan, maxPan)
    }

    fun resumeLoads() {
        preserveStateOnDetach = false
        if (layoutReady) {
            scheduleVisibleLoads()
            invalidate()
        } else if (width > 0) {
            requestMetrics()
        }
    }

    override fun onDetachedFromWindow() {
        cancelResetAnimation()
        stopFling()
        generation++
        velocityTracker?.recycle()
        velocityTracker = null
        metricsFutures.forEach { it.cancel(true) }
        metricsFutures.clear()
        bitmapFutures.values.forEach { it.cancel(true) }
        bitmapFutures.clear()
        loading.clear()
        if (!layoutReady) sizesRequested = false
        if (!preserveStateOnDetach) release()
        super.onDetachedFromWindow()
    }

    fun release() {
        preserveStateOnDetach = false
        cancelResetAnimation()
        stopFling()
        generation++
        velocityTracker?.recycle()
        velocityTracker = null
        onPageChanged = null
        onScrollIdle = null
        onSingleTap = null
        metricsFutures.forEach { it.cancel(true) }
        metricsFutures.clear()
        bitmapFutures.values.forEach { it.cancel(true) }
        bitmapFutures.clear()
        // Drop bitmap references without synchronous recycle() to avoid racing HardwareRenderer frames.
        bitmaps.clear()
        bitmapScales.clear()
        loading.clear()
    }
}
