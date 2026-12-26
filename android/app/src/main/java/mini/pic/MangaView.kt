package mini.pic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.OverScroller
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

private const val MANGA_BITMAP_KEEP_RADIUS = 2

interface ViewerSurface {
    fun isAtFitScale(): Boolean
    fun zoomBy(delta: Float)
}

data class MangaPageMetrics(val width: Int, val height: Int)

data class MangaZoomState(val zoom: Float, val panX: Float, val contentOffset: Float)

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
    if (!factor.isFinite() || factor <= 0f) return state.copy(zoom = boundedZoom)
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
) : View(context), ViewerSurface {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val drawRect = RectF()
    private val metrics = arrayOfNulls<MangaPageMetrics>(pages.size)
    private val pageTops = FloatArray(pages.size + 1)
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
    private var velocityTracker: VelocityTracker? = null
    private val scroller = OverScroller(context)
    private var generation = 0L
    private var sizesRequested = false
    private var pendingMetrics = 0
    private var layoutReady = false
    private var restoredInitialPage = initialPage <= 0
    var onPageChanged: ((Int) -> Unit)? = null
    private var currentPage = -1

    private val zoomGestures = ZoomGestureHelper(
        context = context,
        currentScale = { zoom },
        applyScale = ::applyScale,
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
            canvas.drawText(context.getString(R.string.loading_manga), width / 2f, height / 2f, paint)
            paint.textAlign = Paint.Align.LEFT
            return
        }
        val visibleTop = contentOffset - height
        val visibleBottom = contentOffset + height * 2f
        var visiblePage = -1
        val first = findFirstIntersecting((visibleTop / zoom).coerceAtLeast(0f))
        var index = first
        while (index < pages.size && pageTops[index] * zoom <= visibleBottom) {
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
            index++
        }
        if (visiblePage != currentPage) {
            currentPage = visiblePage
            if (visiblePage >= 0) post { onPageChanged?.invoke(visiblePage) }
        }
        evictFarBitmaps(visiblePage)
        scheduleVisibleLoads()
    }

    override fun isAtFitScale(): Boolean = false

    override fun zoomBy(delta: Float) {
        scroller.abortAnimation()
        applyScale(zoom * exp(delta * .055f), width / 2f, height / 2f, width / 2f, height / 2f)
    }

    private fun applyScale(
        targetZoom: Float,
        anchorX: Float,
        anchorY: Float,
        targetX: Float = anchorX,
        targetY: Float = anchorY
    ) {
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
        scroller.abortAnimation()
        contentOffset += delta
        clampPosition()
        invalidate()
        scheduleVisibleLoads()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        zoomGestures.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.abortAnimation()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                velocityTracker?.addMovement(event)
                lastX = event.x
                lastY = event.y
                dragging = !zoomGestures.doubleTapZooming
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                zoomGestures.cancelDoubleTap()
                dragging = false
            }
            MotionEvent.ACTION_POINTER_UP -> {
                zoomGestures.cancelDoubleTap()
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
                val maxOffset = max(0f, totalHeight() - height).roundToInt()
                if (abs(velocityY) > 200 && maxOffset > 0) {
                    scroller.fling(0, contentOffset.roundToInt(), 0, -velocityY, 0, 0, 0, maxOffset)
                    postInvalidateOnAnimation()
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
            postInvalidateOnAnimation()
        }
    }

    private fun requestMetrics() {
        if (sizesRequested || pages.isEmpty()) return
        sizesRequested = true
        pendingMetrics = pages.size
        val token = generation
        pages.forEachIndexed { index, page ->
            val future = executor.submit {
                if (token != generation || Thread.currentThread().isInterrupted) return@submit
                val value = try { readMetrics(page) } catch (_: Exception) { null }
                if (token != generation || Thread.currentThread().isInterrupted) return@submit
                post {
                    if (token != generation || !isAttachedToWindow) return@post
                    metrics[index] = value?.takeIf { it.width > 0 && it.height > 0 } ?: MangaPageMetrics(1, 1)
                    pendingMetrics--
                    if (pendingMetrics == 0) {
                        metricsFutures.clear()
                        buildPageOffsets()
                        layoutReady = true
                        if (!restoredInitialPage) {
                            restoredInitialPage = true
                            val clamped = initialPage.coerceIn(pages.indices)
                            contentOffset = pageTops[clamped] * zoom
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
        pageTops[0] = 0f
        for (index in pages.indices) pageTops[index + 1] = pageTops[index] + pageHeight(metrics[index])
    }

    private fun findFirstIntersecting(contentY: Float): Int {
        var low = 0
        var high = pages.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (pageTops[mid + 1] < contentY) low = mid + 1 else high = mid
        }
        return low.coerceAtMost(pages.size)
    }

    private fun scheduleVisibleLoads() {
        if (width <= 0 || pages.isEmpty() || !layoutReady) return
        val minTop = (contentOffset - height).coerceAtLeast(0f) / zoom
        val maxBottom = (contentOffset + height * 2f) / zoom
        val first = findFirstIntersecting(minTop)
        var index = first
        while (index < pages.size && pageTops[index] <= maxBottom) {
            requestBitmap(index)
            index++
        }
    }

    private fun requestBitmap(index: Int) {
        val targetScale = zoom
        if (loading.contains(index)) return
        val existingScale = bitmapScales[index]
        if (bitmaps[index] != null && existingScale != null && existingScale >= targetScale * .85f) return
        loading += index
        val token = generation
        val page = pages[index]
        val targetWidth = (width * targetScale).roundToInt().coerceIn(1, 2400)
        val future = executor.submit {
            if (token != generation || Thread.currentThread().isInterrupted) return@submit
            val bitmap = try { loadBitmap(page, targetWidth) } catch (_: Exception) { null }
            post {
                loading -= index
                bitmapFutures.remove(index)
                if (token != generation || !isAttachedToWindow) return@post
                if (bitmap != null) {
                    if (currentPage >= 0 && abs(index - currentPage) > MANGA_BITMAP_KEEP_RADIUS) {
                        return@post
                    }
                    bitmaps[index] = bitmap
                    bitmapScales[index] = targetScale
                    invalidate()
                }
            }
        }
        bitmapFutures[index] = future
    }

    private fun evictFarBitmaps(center: Int) {
        if (center < 0) return
        val iterator = bitmaps.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (abs(entry.key - center) > MANGA_BITMAP_KEEP_RADIUS) {
                bitmapScales.remove(entry.key)
                iterator.remove()
            }
        }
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

    override fun onDetachedFromWindow() {
        generation++
        velocityTracker?.recycle()
        velocityTracker = null
        metricsFutures.forEach { it.cancel(true) }
        metricsFutures.clear()
        bitmapFutures.values.forEach { it.cancel(true) }
        bitmapFutures.clear()
        // Drop bitmap references without synchronous recycle() to avoid racing HardwareRenderer frames.
        bitmaps.clear()
        bitmapScales.clear()
        loading.clear()
        super.onDetachedFromWindow()
    }
}
