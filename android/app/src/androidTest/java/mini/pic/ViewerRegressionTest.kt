package mini.pic

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.StrictMode
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ViewerRegressionTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val target get() = ins.targetContext
    private lateinit var activity: MainActivity
    private lateinit var dir: File
    private lateinit var prefs: SharedPreferences
    private lateinit var savedPrefs: Map<String, *>
    private lateinit var savedVmPolicy: StrictMode.VmPolicy
    private lateinit var pics: List<Pic>
    private val started = mutableListOf<Activity>()

    @Before fun setUp() {
        prefs = target.getSharedPreferences("settings", 0)
        savedPrefs = HashMap(prefs.all)
        savedVmPolicy = StrictMode.getVmPolicy()
        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build())
        prefs.edit().putBoolean("mangaMode", false).putBoolean("crownZoom", false)
            .putFloat("crownSensitivity", .4f).commit()
        dir = File(target.cacheDir, "viewer-regression-${UUID.randomUUID()}")
        assertTrue(dir.mkdirs())
        val colors = intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW, Color.CYAN, Color.MAGENTA)
        pics = colors.mapIndexed { i, color ->
            val file = File(dir, "frame-$i.png")
            Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).also { bitmap ->
                bitmap.eraseColor(color)
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                bitmap.recycle()
            }
            Pic(file.absolutePath, dir.absolutePath, 0L, file.length())
        }
        listOf("fit-small.gif", "fit-large.gif").forEach { name ->
            ins.context.assets.open(name).use { input ->
                File(dir, name).outputStream().use { input.copyTo(it) }
            }
        }
        activity = ins.startActivitySync(
            Intent(target, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setData(Uri.fromFile(File(pics[0].path))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        started += activity
        main { activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        await { field("pendingViewerIndex") == null && photo().hasImage() }
        main { activity.intent = Intent(Intent.ACTION_MAIN); show(pics, 0) }
        awaitImage(0, pics)
        await { field("animating") == false }
    }

    @After fun tearDown() {
        started.asReversed().forEach { launched -> main { launched.finish() } }
        ins.waitForIdleSync()
        if (::prefs.isInitialized) {
            val editor = prefs.edit().clear()
            savedPrefs.forEach { (key, value) -> when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Float -> editor.putFloat(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            } }
            assertTrue(editor.commit())
        }
        if (::savedVmPolicy.isInitialized) StrictMode.setVmPolicy(savedVmPolicy)
        if (::dir.isInitialized) {
            assertEquals(target.cacheDir.canonicalFile, dir.canonicalFile.parentFile)
            assertTrue(dir.name.startsWith("viewer-regression-"))
            dir.deleteRecursively()
        }
    }

    @Test fun coldCrownRequestsDisplayEachPageInOrder() {
        val gif = File(dir, "fit-small.gif")
        val list = listOf(pics[0], Pic(gif.absolutePath, dir.absolutePath, 0L, gif.length()), pics[2])
        main { show(list, 0) }
        awaitImage(0, list)
        val executor = main { field("imageIo") as java.util.concurrent.ThreadPoolExecutor }
        val poolSize = executor.maximumPoolSize
        val blocker = java.util.concurrent.CountDownLatch(1)
        val started = java.util.concurrent.CountDownLatch(poolSize)
        main { invoke("clearViewerPrefetch") }
        repeat(poolSize) { executor.submit { started.countDown(); blocker.await(5, java.util.concurrent.TimeUnit.SECONDS) } }
        try {
            assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS))
            main {
                dispatchScroll(MotionEvent.AXIS_VSCROLL, -400f)
                assertEquals(1, field("viewerIndex"))
                assertNull(field("pendingViewerIndex"))
                assertEquals(1, field("queuedViewerSteps"))
                assertFalse(photo().hasImage())
                assertEquals(Uri.fromFile(File(list[1].path)), invoke("currentUri"))
            }
        } finally { blocker.countDown() }
        awaitImage(2, list)
    }

    @Test fun imageTransitionsSlideWithDirectionAndCanBeInterrupted() {
        await { previewReady(pics[1]) }
        main {
            step(1)
            assertEquals(1, field("viewerTransitionDirection"))
            assertTrue(photo().translationY > 0f)
            step(1)
            assertEquals(1, field("viewerIndex"))
        }
        awaitImage(2, pics)
        await { field("viewerTransitionDirection") == 0 && previewReady(pics[1]) }
        main {
            step(-1)
            assertEquals(-1, field("viewerTransitionDirection"))
            assertTrue(photo().translationY < 0f)
        }
        awaitImage(1, pics)
        await { field("viewerTransitionDirection") == 0 }
    }

    @Test fun crownUsesEightyThresholdAndSwitchesImmediately() {
        await { previewReady(pics[1]) }
        main {
            dispatchScroll(MotionEvent.AXIS_VSCROLL, -199f)
            assertEquals(0, field("viewerIndex"))
            assertNull(field("pendingViewerIndex"))
            dispatchScroll(MotionEvent.AXIS_VSCROLL, -1f)
            assertEquals(1, field("viewerIndex"))
            assertEquals(1, field("viewerTransitionDirection"))
        }
        await { field("viewerTransitionDirection") == 0 && previewReady(pics[2]) }
        main { dispatchScroll(MotionEvent.AXIS_VSCROLL, -200f) }
        awaitImage(2, pics)
    }

    @Test fun crownAndTouchUseSameImmediateSwitchPath() {
        main { dispatchScroll(MotionEvent.AXIS_VSCROLL, -200f) }
        awaitImage(1, pics)
        main { swipe() }
        awaitImage(2, pics)
    }

    @Suppress("DEPRECATION")
    @Test fun nearViewportWebpFitsBudgetAndFollowsFinger() {
        val file = File(dir, "tall-neighbor.webp")
        val bitmap = Bitmap.createBitmap(700, 992, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.GREEN)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.WEBP, 90, it)) }
        } finally { bitmap.recycle() }
        val list = listOf(pics[0], Pic(file.absolutePath, dir.absolutePath, file.lastModified(), file.length()))
        main { show(list, 0) }
        awaitImage(0, list)
        await { previewReady(list[1]) }
        val now = SystemClock.uptimeMillis()
        main {
            val current = photo()
            val h = current.height.toFloat()
            val host = field("viewerHost") as android.view.ViewGroup
            touch(MotionEvent.ACTION_DOWN, now, h * .65f)
            touch(MotionEvent.ACTION_MOVE, now, h * .25f)
            assertEquals(2, host.childCount)
            val neighbor = host.getChildAt(1) as PhotoView
            val preview = (drawable(neighbor) as android.graphics.drawable.BitmapDrawable).bitmap
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                assertTrue(preview.config != Bitmap.Config.HARDWARE)
            }
            assertTrue(preview.allocationByteCount <= neighborPreviewBytes(host.width, host.height))
            assertEquals(-h * .4f, current.translationY, .05f)
            assertEquals(h, neighbor.translationY - current.translationY, .05f)
            assertEquals(0, field("viewerIndex"))
            touch(MotionEvent.ACTION_UP, now, h * .25f)
            if (android.os.Build.VERSION.SDK_INT >= 28) assertSame(neighbor, photo())
        }
        awaitImage(1, list)
    }

    @Test fun warmNeighborFollowsFingerAndIsReusedOnRelease() {
        await { previewReady(pics[1]) }
        val now = SystemClock.uptimeMillis()
        main {
            val outgoing = photo()
            val h = outgoing.height.toFloat()
            val host = field("viewerHost") as android.view.ViewGroup
            touch(MotionEvent.ACTION_DOWN, now, h * .65f)
            touch(MotionEvent.ACTION_MOVE, now, h * .25f)
            assertEquals(2, host.childCount)
            val neighbor = host.getChildAt(1) as PhotoView
            assertTrue(neighbor.hasImage())
            assertEquals(-.4f * h, outgoing.translationY, .05f)
            assertEquals(h, neighbor.translationY - outgoing.translationY, .05f)
            assertEquals(0, field("viewerIndex"))
            assertEquals(Uri.fromFile(File(pics[0].path)), invoke("currentUri"))
            touch(MotionEvent.ACTION_UP, now, h * .25f)
            assertSame(neighbor, photo())
            assertEquals(h, neighbor.translationY - outgoing.translationY, .05f)
        }
        awaitImage(1, pics)
    }

    @Test fun touchCancelsQueuedCrownSteps() {
        val gif = File(dir, "fit-small.gif")
        val list = listOf(pics[0], Pic(gif.absolutePath, dir.absolutePath, 0L, gif.length()), pics[2])
        main { show(list, 0) }
        awaitImage(0, list)
        val executor = main { field("imageIo") as java.util.concurrent.ThreadPoolExecutor }
        val poolSize = executor.maximumPoolSize
        val blocker = java.util.concurrent.CountDownLatch(1)
        main { invoke("clearViewerPrefetch") }
        repeat(poolSize) { executor.submit { blocker.await(5, java.util.concurrent.TimeUnit.SECONDS) } }
        try {
            main {
                dispatchScroll(MotionEvent.AXIS_VSCROLL, -400f)
                assertEquals(1, field("viewerIndex"))
                assertEquals(1, field("queuedViewerSteps"))
                val now = SystemClock.uptimeMillis()
                touch(MotionEvent.ACTION_DOWN, now, 250f)
                dispatchScroll(MotionEvent.AXIS_VSCROLL, -200f)
                touch(MotionEvent.ACTION_CANCEL, now, 250f)
                assertEquals(0, field("queuedViewerSteps"))
                assertNull(field("pendingViewerIndex"))
            }
        } finally { blocker.countDown() }
        await { field("viewerIndex") == 1 && drawable(photo()) is Animatable }
    }

    private fun previewReady(pic: Pic): Boolean = (field("viewerPreviewCache") as Map<*, *>).containsKey(pic.path)

    @Test fun cancelledSwipeDoesNotNavigate() {
        main {
            val now = SystemClock.uptimeMillis()
            touch(MotionEvent.ACTION_DOWN, now, 350f)
            touch(MotionEvent.ACTION_CANCEL, now, 150f)
            touch(MotionEvent.ACTION_UP, now, 150f)
        }
        assertEquals(0, main { field("viewerIndex") })
        assertNull(main { field("pendingViewerIndex") })
    }

    @Test fun zoomedPhotoPagesOnlyAfterDraggingBeyondEitherEdge() {
        main { show(pics, 2) }
        awaitImage(2, pics)
        fun zoomTall() = main {
            photo().setImageSource(80, 480, 1, false)
            photo().setPhotoRotation(0f)
            photo().zoomBy((kotlin.math.ln(2f)) / .055f)
        }
        fun dragThroughEdge(up: Boolean, expected: Int) {
            val h = main { photo().height }.toFloat()
            val now = SystemClock.uptimeMillis()
            fun y(fraction: Float) = if (up) h * fraction else h * (1f - fraction)
            main {
                touch(MotionEvent.ACTION_DOWN, now, y(.87f))
                touch(MotionEvent.ACTION_MOVE, now, y(.42f))
                assertEquals(0f, photo().translationY, .01f)
                assertNull(field("pendingViewerIndex"))
                touch(MotionEvent.ACTION_MOVE, now, y(.07f))
            }
            await { if (up) photo().translationY < -1f else photo().translationY > 1f }
            main { touch(MotionEvent.ACTION_UP, now, y(.07f)) }
            awaitImage(expected, pics)
            await { field("viewerTransitionDirection") == 0 }
        }
        zoomTall()
        dragThroughEdge(up = true, expected = 3)
        zoomTall()
        dragThroughEdge(up = false, expected = 2)
    }

    @Test fun zoomedPhotoReversingAtTheEdgeDoesNotPage() {
        main { show(pics, 2) }
        awaitImage(2, pics)
        main {
            photo().setImageSource(500, 80, 1, false)
            photo().setPhotoRotation(90f)
            photo().zoomBy(kotlin.math.ln(2f) / .055f)
        }
        val h = main { photo().height }.toFloat()
        val now = SystemClock.uptimeMillis()
        main {
            touch(MotionEvent.ACTION_DOWN, now, h * .87f)
            touch(MotionEvent.ACTION_MOVE, now, h * .07f)
        }
        await { photo().translationY < -1f }
        main {
            touch(MotionEvent.ACTION_MOVE, now, h * .43f)
            touch(MotionEvent.ACTION_UP, now, h * .43f)
            assertEquals(2, field("viewerIndex"))
            assertNull(field("pendingViewerIndex"))
        }
        await { photo().translationY == 0f }
    }

    @Test fun edgeSwipeFollowsFingerAndCancelsCleanly() {
        main { invoke("showAlbums") }
        val root = main { field("stableRoot") as android.view.ViewGroup }
        val width = main { root.width.toFloat() }
        val height = main { root.height.toFloat() }
        fun send(action: Int, down: Long, x: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, height * .5f, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { root.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        var now = SystemClock.uptimeMillis()
        main {
            send(MotionEvent.ACTION_DOWN, now, width - 3f)
            send(MotionEvent.ACTION_MOVE, now, width * .60f)
        }
        await { root.getChildAt(0).translationX < -1f && field("page") == Page.ALBUMS }
        main { send(MotionEvent.ACTION_CANCEL, now, width * .60f) }
        await { root.getChildAt(0).translationX == 0f && root.childCount == 1 }
        now = SystemClock.uptimeMillis()
        main {
            send(MotionEvent.ACTION_DOWN, now, width - 3f)
            send(MotionEvent.ACTION_MOVE, now, width * .55f)
            send(MotionEvent.ACTION_UP, now, width * .55f)
        }
        await { field("page") == Page.SETTINGS && root.childCount == 1 && root.getChildAt(0).translationX == 0f }
    }

    private fun touch(action: Int, time: Long, y: Float) {
        val event = MotionEvent.obtain(time, time + 10, action, activity.resources.displayMetrics.widthPixels / 2f, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { activity.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun swipe() {
        val now = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, now, 350f)
        touch(MotionEvent.ACTION_MOVE, now, 150f)
        touch(MotionEvent.ACTION_UP, now, 150f)
    }

    @Test fun failedLoadShowsPlaceholderAndAllowsSteppingBack() {
        val list = pics + Pic(File(dir, "missing.png").absolutePath, dir.absolutePath, 0L)
        main { show(list, 5) }
        awaitImage(5, list)
        main { step(1) }
        await { field("viewerIndex") == 6 && field("viewerTransitionDirection") == 0 && (field("parallelDecodes") as Map<*, *>).isEmpty() }
        assertEquals(6, main { field("viewerIndex") })
        assertFalse(main { photo().hasImage() })
        assertEquals("missing.png", main { photo().contentDescription })
        main { step(-1) }
        awaitImage(5, list)
    }

    @Test fun leavingDuringLoadRejectsLateCommit() {
        main { show(pics, 0); activity.onBackPressed() }
        val executor = main { field("imageIo") as java.util.concurrent.ThreadPoolExecutor }
        executor.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
        ins.waitForIdleSync()
        await { field("pendingViewerIndex") == null && field("page") == Page.ALBUMS }
        assertEquals(Page.ALBUMS, main { field("page") })
    }

    @Test fun mouseScrollAxesNavigateByDefaultScaledDelta() {
        // AXIS_HSCROLL fallback removed per MiniUI 0.2.1+ crown guidelines; test AXIS_VSCROLL and rotary AXIS_SCROLL.
        listOf(MotionEvent.AXIS_VSCROLL, MotionEvent.AXIS_SCROLL)
            .forEachIndexed { index, axis ->
                assertTrue(main { dispatchScroll(axis, -200f) })
                awaitImage(index + 1, pics)
            }
    }

    @Test fun crownZoomKeepsViewportCenterAnchored() {
        main {
            configurePhotoForZoom()
            val view = photo()
            view.zoomBy(12f)
            val now = SystemClock.uptimeMillis()
            val x = view.width / 2f
            val y = view.height / 2f
            sendPhotoTouch(MotionEvent.ACTION_DOWN, now, now, x, y)
            sendPhotoTouch(MotionEvent.ACTION_MOVE, now, now + 30, x + 32f, y + 24f)
            sendPhotoTouch(MotionEvent.ACTION_UP, now, now + 50, x + 32f, y + 24f)
        }
        val center = main { photo().width / 2f to photo().height / 2f }
        val before = imagePointAt(center.first, center.second)
        val startScale = main { photoFieldFloat("userScale") }
        main {
            prefs.edit().putBoolean("crownZoom", true).commit()
            dispatchScroll(MotionEvent.AXIS_VSCROLL, -20f)
        }
        assertEquals(startScale * kotlin.math.exp(8f * .055f * .75f), main { photoFieldFloat("userScale") }, .001f)
        val after = imagePointAt(center.first, center.second)
        assertEquals(before.first, after.first, .01f)
        assertEquals(before.second, after.second, .01f)
    }

    @Test fun doubleTapSlideZoomAnchorsAtSecondPress() {
        main { configurePhotoForZoom() }
        val x = main { photo().width * .28f }
        val y = main { photo().height * .32f }
        val firstDown = SystemClock.uptimeMillis()
        val secondDown = firstDown + 100
        val secondX = x + 3f
        val secondY = y + 3f
        main {
            sendPhotoTouch(MotionEvent.ACTION_DOWN, firstDown, firstDown, x, y)
            sendPhotoTouch(MotionEvent.ACTION_UP, firstDown, firstDown + 40, x, y)
            sendPhotoTouch(MotionEvent.ACTION_DOWN, secondDown, secondDown, secondX, secondY)
        }
        val before = imagePointAt(secondX, secondY)
        main {
            sendPhotoTouch(MotionEvent.ACTION_MOVE, secondDown, secondDown + 80, secondX, secondY - 80f)
        }
        val after = imagePointAt(secondX, secondY)
        assertTrue(main { photoFieldFloat("userScale") } > 1f)
        assertEquals(before.first, after.first, .01f)
        assertEquals(before.second, after.second, .01f)
        main { sendPhotoTouch(MotionEvent.ACTION_UP, secondDown, secondDown + 100, secondX, secondY - 80f) }
    }

    @Test fun pinchZoomAnchorsAtAndTracksFingerMidpoint() {
        main { configurePhotoForZoom() }
        val downTime = SystemClock.uptimeMillis()
        val oldFocusX = 140f
        val oldFocusY = 220f
        val before = imagePointAt(oldFocusX, oldFocusY)
        val configuration = android.view.ViewConfiguration.get(target)
        val minimumSpan = if (android.os.Build.VERSION.SDK_INT >= 29)
            configuration.scaledMinimumScalingSpan.toFloat() else 0f
        val spanSlop = configuration.scaledTouchSlop * 2f
        val triggerSpan = maxOf(120f, minimumSpan + spanSlop + 32f, 80f + spanSlop + 32f)
        val finalSpan = triggerSpan * 1.5f
        main {
            sendMultiTouch(
                MotionEvent.ACTION_DOWN, downTime, downTime,
                listOf((oldFocusX - 40f) to oldFocusY)
            )
            sendMultiTouch(
                MotionEvent.ACTION_POINTER_DOWN, downTime, downTime + 10,
                pinchPoints(oldFocusX, oldFocusY, 80f), actionIndex = 1
            )
            sendMultiTouch(
                MotionEvent.ACTION_MOVE, downTime, downTime + 40,
                pinchPoints(oldFocusX, oldFocusY, triggerSpan)
            )
            sendMultiTouch(
                MotionEvent.ACTION_MOVE, downTime, downTime + 50,
                pinchPoints(oldFocusX + 10f, oldFocusY + 10f, finalSpan)
            )
            sendMultiTouch(
                MotionEvent.ACTION_POINTER_UP, downTime, downTime + 60,
                pinchPoints(oldFocusX + 10f, oldFocusY + 10f, finalSpan), actionIndex = 1
            )
            sendMultiTouch(
                MotionEvent.ACTION_UP, downTime, downTime + 70,
                listOf((oldFocusX + 10f - finalSpan / 2f) to (oldFocusY + 10f))
            )
        }
        val after = imagePointAt(oldFocusX + 10f, oldFocusY + 10f)
        assertTrue(main { photoFieldFloat("userScale") } > 1.2f)
        assertEquals(before.first, after.first, .05f)
        assertEquals(before.second, after.second, .05f)
    }

    @Test fun mangaZoomKeepsCrownDoubleTapAndPinchAnchors() {
        val view = showManga()
        await { view.width > 0 && mangaFieldBoolean("layoutReady") }
        val viewportWidth = main { view.width.toFloat() }
        val viewportHeight = main { view.height.toFloat() }
        main {
            setMangaField("zoom", 1.5f)
            setMangaField("contentOffset", 400f)
            setMangaField("panX", -20f)
        }
        val centerX = viewportWidth / 2f
        val centerY = viewportHeight / 2f
        val beforeCrown = mangaContentPoint(mangaState(), viewportWidth, centerX, centerY)
        main {
            prefs.edit().putBoolean("crownZoom", true).commit()
            dispatchScroll(MotionEvent.AXIS_SCROLL, -2f)
        }
        assertEquals(1.5f * kotlin.math.exp(.8f * .055f * .75f), main { mangaFieldFloat("zoom") }, .001f)
        val afterCrown = mangaScreenPoint(mangaState(), viewportWidth, beforeCrown.first, beforeCrown.second)
        assertEquals(centerX, afterCrown.first, .05f)
        assertEquals(centerY, afterCrown.second, .05f)

        val anchorX = 90f
        val anchorY = 320f
        val firstDown = SystemClock.uptimeMillis()
        val secondDown = firstDown + 100
        val beforeDoubleTap = mangaContentPoint(mangaState(), viewportWidth, anchorX, anchorY)
        main {
            sendViewTouch(view, MotionEvent.ACTION_DOWN, firstDown, firstDown, anchorX, anchorY)
            sendViewTouch(view, MotionEvent.ACTION_UP, firstDown, firstDown + 40, anchorX, anchorY)
            sendViewTouch(view, MotionEvent.ACTION_DOWN, secondDown, secondDown, anchorX, anchorY)
            sendViewTouch(view, MotionEvent.ACTION_MOVE, secondDown, secondDown + 80, anchorX, anchorY - 60f)
        }
        val afterDoubleTap = mangaScreenPoint(mangaState(), viewportWidth, beforeDoubleTap.first, beforeDoubleTap.second)
        assertTrue(main { mangaFieldFloat("zoom") } > 1.5f)
        assertEquals(anchorX, afterDoubleTap.first, .1f)
        assertEquals(anchorY, afterDoubleTap.second, .1f)
        main { sendViewTouch(view, MotionEvent.ACTION_UP, secondDown, secondDown + 100, anchorX, anchorY - 60f) }

        val oldMidpoint = 112f to 184f
        val newMidpoint = 154f to 231f
        val beforePinch = mangaContentPoint(mangaState(), viewportWidth, oldMidpoint.first, oldMidpoint.second)
        val downTime = SystemClock.uptimeMillis()
        val configuration = android.view.ViewConfiguration.get(target)
        val minimumSpan = if (android.os.Build.VERSION.SDK_INT >= 29)
            configuration.scaledMinimumScalingSpan.toFloat() else 0f
        val triggerSpan = maxOf(120f, minimumSpan + configuration.scaledTouchSlop * 2f + 32f)
        val finalSpan = triggerSpan * 1.5f
        main {
            sendMultiTouch(view, MotionEvent.ACTION_DOWN, downTime, downTime,
                listOf((oldMidpoint.first - 40f) to oldMidpoint.second))
            sendMultiTouch(view, MotionEvent.ACTION_POINTER_DOWN, downTime, downTime + 10,
                pinchPoints(oldMidpoint.first, oldMidpoint.second, 80f), actionIndex = 1)
            sendMultiTouch(view, MotionEvent.ACTION_MOVE, downTime, downTime + 40,
                pinchPoints(oldMidpoint.first, oldMidpoint.second, triggerSpan))
            sendMultiTouch(view, MotionEvent.ACTION_MOVE, downTime, downTime + 50,
                pinchPoints(newMidpoint.first, newMidpoint.second, finalSpan))
            sendMultiTouch(view, MotionEvent.ACTION_POINTER_UP, downTime, downTime + 60,
                pinchPoints(newMidpoint.first, newMidpoint.second, finalSpan), actionIndex = 1)
            sendMultiTouch(view, MotionEvent.ACTION_UP, downTime, downTime + 70,
                listOf((newMidpoint.first - finalSpan / 2f) to newMidpoint.second))
        }
        val afterPinch = mangaScreenPoint(mangaState(), viewportWidth, beforePinch.first, beforePinch.second)
        assertTrue(main { mangaFieldFloat("zoom") } > 2f)
        assertEquals(newMidpoint.first, afterPinch.first, .1f)
        assertEquals(newMidpoint.second, afterPinch.second, .1f)
    }

    @Test fun gifFramesFitAndPlaybackPauseResume() {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 28)
        listOf("fit-small.gif" to 0.5f, "fit-large.gif" to (2f / 3f)).forEach { (name, heightRatio) ->
            val list = listOf(Pic(File(dir, name).absolutePath, dir.absolutePath, 0L))
            main { show(list, 0) }
            awaitImage(0, list)
            val view = main { photo() }
            val drawable = main { drawable(view) }
            assertTrue(drawable is Animatable)
            val animation = drawable as Animatable
            assertSame(view, main { drawable.callback })
            assertTrue(drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0)
            assertEquals(1f / heightRatio, drawable.intrinsicWidth.toFloat() / drawable.intrinsicHeight, .05f)
            await { animation.isRunning }
            val first = screenshotCenter()
            val deadline = SystemClock.uptimeMillis() + 3000L
            var changed = false
            while (!changed && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(50)
                changed = screenshotCenter() != first
            }
            assertTrue("$name did not change frames", changed)
            val shot = ins.uiAutomation.takeScreenshot()
            val expectedHeight = (shot.width * heightRatio).toInt()
            val rows = (0 until shot.height).filter { !black(shot.getPixel(shot.width / 2, it)) }
            assertTrue(rows.isNotEmpty())
            assertTrue("GIF fit height ${rows.size}, expected $expectedHeight", kotlin.math.abs(expectedHeight - rows.size) <= 5)
            assertFalse(black(shot.getPixel(1, shot.height / 2)))
            assertFalse(black(shot.getPixel(shot.width - 2, shot.height / 2)))
            assertTrue(black(shot.getPixel(shot.width / 2, (rows.first() - 1).coerceAtLeast(0))))
            shot.recycle()
            main { view.setPlaybackActive(false) }
            assertFalse(main { animation.isRunning })
            main { view.setPlaybackActive(true) }
            await { animation.isRunning }
        }
    }

    @Test fun settingsSliderPersistsUserInputAcrossRebuild() {
        val first = main { invoke("buildSettingsPage") as View }
        val slider = findSeekBar(first)
        main {
            fun press(keyCode: Int) {
                assertTrue(slider.onKeyDown(keyCode, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, keyCode)))
            }
            assertEquals(3, slider.progress)
            repeat(3) { press(android.view.KeyEvent.KEYCODE_DPAD_LEFT) }
            assertEquals(.1f, prefs.getFloat("crownSensitivity", 0f), .001f)
            repeat(19) { press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT) }
            assertEquals(2f, prefs.getFloat("crownSensitivity", 0f), .001f)
            repeat(7) { press(android.view.KeyEvent.KEYCODE_DPAD_LEFT) }
            assertEquals(12, slider.progress)
        }
        assertEquals(1.3f, prefs.getFloat("crownSensitivity", 0f), .001f)
        val rebuilt = main { invoke("buildSettingsPage") as View }
        assertEquals(12, findSeekBar(rebuilt).progress)
    }

    @Test fun warmedSettingsPageIsReusedAcrossNavigation() {
        main { invoke("showAlbums") }
        await { field("cachedSettingsPage") != null }
        val settings = main { field("cachedSettingsPage") as View }
        repeat(3) {
            main { invoke("animateSlideToSettings") }
            await { field("page") == Page.SETTINGS && field("animating") == false }
            assertSame(settings, main { (field("stableRoot") as android.view.ViewGroup).getChildAt(0) })
            main { activity.onBackPressed() }
            await { field("page") == Page.ALBUMS }
            assertNotNull(main { field("albumGrid") as? androidx.recyclerview.widget.RecyclerView })
        }
    }

    @Test fun settingsEdgeBackContinuesWithCachedAlbumPage() {
        main { invoke("showAlbums") }
        await { field("cachedSettingsPage") != null }
        main { invoke("animateSlideToSettings") }
        await { field("page") == Page.SETTINGS && field("animating") == false }
        val root = main { field("stableRoot") as android.view.ViewGroup }
        val width = main { root.width.toFloat() }
        val height = main { root.height.toFloat() }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, height * .5f, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { root.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        main {
            send(MotionEvent.ACTION_DOWN, 3f)
            send(MotionEvent.ACTION_MOVE, width * .55f)
            send(MotionEvent.ACTION_UP, width * .55f)
        }
        await { field("page") == Page.ALBUMS && field("animating") == false && root.childCount == 1 && root.getChildAt(0).translationX == 0f }
        assertNull(main { field("cachedAlbumsPage") })
        assertNotNull(main { field("albumGrid") as? androidx.recyclerview.widget.RecyclerView })
    }

    @Test fun settingsSystemBackInvalidatesTheOldEdgeGesture() {
        main { invoke("showAlbums") }
        await { field("cachedSettingsPage") != null }
        main { invoke("animateSlideToSettings") }
        await { field("page") == Page.SETTINGS && field("animating") == false }
        val root = main { field("stableRoot") as android.view.ViewGroup }
        val width = main { root.width.toFloat() }
        val height = main { root.height.toFloat() }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, height * .5f, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { root.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        main {
            send(MotionEvent.ACTION_DOWN, 3f)
            send(MotionEvent.ACTION_MOVE, width * .55f)
        }
        await { root.childCount == 2 && root.getChildAt(root.childCount - 1).translationX > 1f && root.getChildAt(0).translationX < 0f }
        main { activity.onBackPressed() }
        val albumPage = main {
            assertEquals(Page.ALBUMS, field("page"))
            assertTrue(field("animating") as Boolean)
            root.getChildAt(0)
        }
        main { send(MotionEvent.ACTION_CANCEL, width * .55f) }
        main {
            assertSame(albumPage, root.getChildAt(0))
            assertTrue(field("animating") as Boolean)
        }
        await { field("animating") == false && root.getChildAt(0).translationX == 0f }
    }

    @Test fun albumSelectionReturnsToOriginPage() {
        val showSel = MainActivity::class.java.getDeclaredMethod("showAlbumSelection", Page::class.java)
            .apply { isAccessible = true }
        main { invoke("showAlbums") }
        main { showSel.invoke(activity, Page.ALBUMS) }
        await { field("page") == Page.SELECT_ALBUMS && field("animating") == false }
        main { activity.onBackPressed() }
        await { field("page") == Page.ALBUMS && field("animating") == false }

        main { invoke("animateSlideToSettings") }
        await { field("page") == Page.SETTINGS && field("animating") == false }
        main { showSel.invoke(activity, Page.SETTINGS) }
        await { field("page") == Page.SELECT_ALBUMS && field("animating") == false }
        main { activity.onBackPressed() }
        await { field("page") == Page.SETTINGS && field("animating") == false }
    }

    @Test fun actionsBackReusesViewerPhotoViewAndZoom() {
        val original = main { photo() }
        val scaleField = PhotoView::class.java.getDeclaredField("userScale").apply { isAccessible = true }
        main { scaleField.setFloat(original, 2f) }
        main { invoke("animateSlideToActions") }
        await { field("page") == Page.ACTIONS && field("animating") == false }
        main { activity.onBackPressed() }
        await { field("page") == Page.VIEWER && field("animating") == false }
        main {
            assertSame(original, photo())
            assertTrue(photo().hasImage())
            assertNotNull(PhotoView::class.java.getDeclaredField("onSingleTap").apply { isAccessible = true }.get(photo()))
            assertEquals(2f, scaleField.getFloat(photo()), 0.001f)
        }
    }

    @Test fun settingsBackAnimatesWhenAlbumsCacheIsMissing() {
        val cachedAlbumsField = MainActivity::class.java.getDeclaredField("cachedAlbumsPage")
            .apply { isAccessible = true }
        main { invoke("showAlbums") }
        main { invoke("animateSlideToSettings") }
        await { field("page") == Page.SETTINGS && field("animating") == false }
        main {
            cachedAlbumsField.set(activity, null)
            activity.onBackPressed()
            assertEquals(Page.ALBUMS, field("page"))
            assertTrue(field("animating") as Boolean)
        }
        val root = main { field("stableRoot") as android.view.ViewGroup }
        await { field("animating") == false && root.childCount == 1 && root.getChildAt(0).translationX == 0f }
    }

    @Test fun cancelledEdgeBackRemovesUnderlayAndRestoresCache() {
        main { invoke("showAlbums") }
        main { invoke("animateSlideToSettings") }
        await { field("page") == Page.SETTINGS && field("animating") == false }
        val root = main { field("stableRoot") as android.view.ViewGroup }
        val height = main { root.height.toFloat() }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, height * .5f, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { root.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        main {
            send(MotionEvent.ACTION_DOWN, 3f)
            send(MotionEvent.ACTION_MOVE, dp(24f))
        }
        await { root.childCount == 2 && field("edgeUnderlayView") != null }
        main { send(MotionEvent.ACTION_UP, dp(24f)) }
        await {
            field("page") == Page.SETTINGS &&
                field("edgeUnderlayView") == null &&
                root.childCount == 1 &&
                root.getChildAt(0).translationX == 0f &&
                field("cachedAlbumsPage") != null
        }
    }

    @Test fun slideOutToRightCallsDoneWhenRootIsEmpty() {
        val root = main { field("stableRoot") as android.view.ViewGroup }
        val method = MainActivity::class.java.getDeclaredMethod(
            "animateSlideOutToRight", Float::class.javaPrimitiveType, Function0::class.java
        ).apply { isAccessible = true }
        var called = false
        main {
            root.removeAllViews()
            method.invoke(activity, 0f, { called = true })
        }
        assertTrue(called)
    }

    private fun dp(value: Float): Float = value * activity.resources.displayMetrics.density

    @Test fun homeAlbumSwitchPersistsAndFilteredEmptyStateSpansGrid() {
        main {
            val albums = activityAlbums()
            albums.clear()
            albums[pics.first().folder] = pics.toMutableList()
            prefs.edit().remove("home_sel").apply()
            val selection = invoke("buildAlbumSelectionPage") as View
            val toggle = findView(selection) { it is mini.ui.MiniMotionSwitchRow } as mini.ui.MiniMotionSwitchRow
            assertTrue(toggle.isChecked)
            toggle.performClick()
            assertFalse(toggle.isChecked)
            val rebuilt = invoke("buildAlbumSelectionPage") as View
            assertFalse((findView(rebuilt) { it is mini.ui.MiniMotionSwitchRow } as mini.ui.MiniMotionSwitchRow).isChecked)
            invoke("showAlbums")
        }
        await {
            val grid = field("albumGrid") as androidx.recyclerview.widget.RecyclerView
            val manager = grid.layoutManager as androidx.recyclerview.widget.GridLayoutManager
            grid.width > 0 && grid.adapter?.itemCount == 1 &&
                manager.spanSizeLookup.getSpanSize(0) == manager.spanCount &&
                findView(grid) { it is android.widget.TextView && it.text == activity.getString(R.string.no_home_albums) } != null
        }
    }

    @Test fun rebuildAlbumSelectionPreservesExistingSwitchInstances() {
        val folder = pics.first().folder
        main {
            val albums = activityAlbums()
            albums.clear()
            albums[folder] = pics.toMutableList()
            prefs.edit().remove("home_sel").apply()
            val root = field("stableRoot") as android.view.ViewGroup
            val selection = invoke("buildAlbumSelectionPage") as View
            root.removeAllViews()
            root.addView(selection)
            val before = findView(selection) { it is mini.ui.MiniMotionSwitchRow } as mini.ui.MiniMotionSwitchRow
            invoke("rebuildAlbumSelection")
            val after = findView(selection) { it is mini.ui.MiniMotionSwitchRow } as mini.ui.MiniMotionSwitchRow
            assertSame(before, after)
            assertEquals(android.widget.Switch::class.java.name,
                android.view.accessibility.AccessibilityNodeInfo.obtain().also { info ->
                    after.onInitializeAccessibilityNodeInfo(info)
                }.className?.toString())
        }
    }

    @Test fun settingsSwitchStillAnimatesAfterDetachAndReattach() {
        assumeTrue(mini.ui.MiniTransitions.isEnabled(activity))
        val initialCrownZoom = prefs.getBoolean("crownZoom", true)
        val progressField = mini.ui.MiniMotionSwitchRow::class.java.getDeclaredField("progress").apply { isAccessible = true }
        val animatorField = mini.ui.MiniMotionSwitchRow::class.java.getDeclaredField("progressAnimator").apply { isAccessible = true }
        val showSel = MainActivity::class.java.getDeclaredMethod("showAlbumSelection", Page::class.java)
            .apply { isAccessible = true }

        fun assertAnimatesAfterReattach(label: String, expected: mini.ui.MiniMotionSwitchRow) {
            main {
                val root = field("stableRoot") as android.view.ViewGroup
                val actual = findView(root) { it is mini.ui.MiniMotionSwitchRow } as mini.ui.MiniMotionSwitchRow
                assertSame(label, expected, actual)
                assertTrue("$label should be attached", actual.isAttachedToWindow)
                val wasChecked = actual.isChecked
                val startProgress = progressField.getFloat(actual)
                actual.performClick()
                val targetProgress = if (!wasChecked) 1f else 0f
                val animator = animatorField.get(actual) as? android.animation.ValueAnimator
                assertTrue("$label should start progressAnimator", animator != null && animator.isStarted)
                assertTrue("$label should not snap immediately", progressField.getFloat(actual) == startProgress && startProgress != targetProgress)
                animator?.cancel()
                progressField.setFloat(actual, targetProgress)
            }
            main {
                val root = field("stableRoot") as android.view.ViewGroup
                val actual = findView(root) { it is mini.ui.MiniMotionSwitchRow } as mini.ui.MiniMotionSwitchRow
                actual.setChecked(initialCrownZoom, animate = false)
                prefs.edit().putBoolean("crownZoom", initialCrownZoom).apply()
            }
        }

        main { invoke("showAlbums") }
        main { invoke("animateSlideToSettings") }
        await { field("page") == Page.SETTINGS && field("animating") == false }
        main {
            val galleryView = invoke("buildGallerySettingsPage") as View
            val openSub = MainActivity::class.java.getDeclaredMethod("openSettingsSubpage", Page::class.java, View::class.java)
                .apply { isAccessible = true }
            openSub.invoke(activity, Page.SETTINGS_GALLERY, galleryView)
        }
        await { field("page") == Page.SETTINGS_GALLERY && field("animating") == false }
        val settingsSwitch = main {
            val root = field("stableRoot") as android.view.ViewGroup
            findView(root) { it is mini.ui.MiniMotionSwitchRow } as mini.ui.MiniMotionSwitchRow
        }

        main { showSel.invoke(activity, Page.SETTINGS) }
        await { field("page") == Page.SELECT_ALBUMS && field("animating") == false }
        main { assertFalse(settingsSwitch.isAttachedToWindow) }
        main { activity.onBackPressed() }
        await { field("page") == Page.SETTINGS && field("animating") == false }
        main {
            val galleryView = invoke("buildGallerySettingsPage") as View
            val openSub = MainActivity::class.java.getDeclaredMethod("openSettingsSubpage", Page::class.java, View::class.java)
                .apply { isAccessible = true }
            openSub.invoke(activity, Page.SETTINGS_GALLERY, galleryView)
        }
        await { field("page") == Page.SETTINGS_GALLERY && field("animating") == false }
        val rebuiltSwitch = main {
            val root = field("stableRoot") as android.view.ViewGroup
            findView(root) { it is mini.ui.MiniMotionSwitchRow } as mini.ui.MiniMotionSwitchRow
        }
        assertAnimatesAfterReattach("after SELECT_ALBUMS return", rebuiltSwitch)
    }

    @Test fun albumSelectionToggleDefersGridDiffUntilReturn() {
        val folder = pics.first().folder
        main {
            val albums = activityAlbums()
            albums.clear()
            albums[folder] = pics.toMutableList()
            prefs.edit().remove("home_sel").apply()
            invoke("showAlbums")
        }
        val showSel = MainActivity::class.java.getDeclaredMethod("showAlbumSelection", Page::class.java)
            .apply { isAccessible = true }
        main { showSel.invoke(activity, Page.ALBUMS) }
        await { field("page") == Page.SELECT_ALBUMS && field("animating") == false }
        main {
            val root = field("stableRoot") as android.view.ViewGroup
            val toggle = findView(root) { it is mini.ui.MiniMotionSwitchRow } as mini.ui.MiniMotionSwitchRow
            assertTrue(toggle.isChecked)
            toggle.performClick()
            assertFalse(toggle.isChecked)
            assertTrue(field("albumsSelectionDirty") as Boolean)
            activity.onBackPressed()
        }
        await { field("page") == Page.ALBUMS && field("animating") == false }
        main {
            assertFalse(field("albumsSelectionDirty") as Boolean)
            val grid = field("albumGrid") as androidx.recyclerview.widget.RecyclerView
            assertEquals(1, grid.adapter?.itemCount)
            assertTrue((grid.adapter as? Any) != null)
        }
    }

    @Test fun albumGridItemAnimatorUsesMotionTokens() {
        main { invoke("showAlbums") }
        main {
            val grid = field("albumGrid") as androidx.recyclerview.widget.RecyclerView
            val animator = grid.itemAnimator
            assertTrue(animator is AlbumItemAnimator)
            val expected = mini.ui.MiniTokens.Dark.motion.stateFadeMs.toLong()
            assertEquals(expected, animator!!.addDuration)
            assertEquals(expected, animator.removeDuration)
            assertEquals(expected, animator.moveDuration)
            assertEquals(expected, animator.changeDuration)
        }
    }

    @Test fun cancelledEdgeBackAnimatesBothLayersInSync() {
        main { invoke("showAlbums") }
        main { invoke("animateSlideToSettings") }
        await { field("page") == Page.SETTINGS && field("animating") == false }
        val root = main { field("stableRoot") as android.view.ViewGroup }
        val height = main { root.height.toFloat() }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, height * .5f, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { root.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        main {
            send(MotionEvent.ACTION_DOWN, 3f)
            send(MotionEvent.ACTION_MOVE, dp(24f))
        }
        await { root.childCount == 2 && field("edgeUnderlayView") != null }
        main { send(MotionEvent.ACTION_UP, dp(24f)) }
        await { field("edgeSettleAnimator") == null && root.childCount == 1 && root.getChildAt(0).translationX == 0f }
    }

    @Test fun galleryKeepsTwoRenderedColumnsAfterReturningFromSettings() {
        val config = activity.resources.configuration
        assumeTrue(!config.isScreenRound && config.fontScale <= 1.3f && config.screenWidthDp >= 184)
        fun assertTwoColumns() {
            await {
                val grid = field("albumGrid") as androidx.recyclerview.widget.RecyclerView
                grid.findViewHolderForAdapterPosition(0)?.itemView?.isLaidOut == true &&
                    grid.findViewHolderForAdapterPosition(1)?.itemView?.isLaidOut == true
            }
            main {
                val grid = field("albumGrid") as androidx.recyclerview.widget.RecyclerView
                val first = grid.findViewHolderForAdapterPosition(0)!!.itemView
                val second = grid.findViewHolderForAdapterPosition(1)!!.itemView
                assertEquals("Cards must start on the same row", first.top, second.top)
                assertTrue("Cards must occupy distinct columns",
                    first.right <= second.left || second.right <= first.left)
            }
        }
        main {
            prefs.edit().remove("home_sel").apply()
            activityAlbums().apply {
                clear()
                repeat(2) { index ->
                    val folder = File(dir, "album-$index").absolutePath
                    put(folder, mutableListOf(pics[index].copy(folder = folder)))
                }
            }
            invoke("showAlbums")
        }
        repeat(3) {
            main { invoke("animateSlideToSettings") }
            await { field("page") == Page.SETTINGS && field("animating") == false }
            main { activity.onBackPressed() }
            assertTwoColumns()
        }
    }

    @Test fun photoActionsHideAndPublishOnSharedStorage() {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 30 && android.os.Environment.isExternalStorageManager())
        val storage = android.os.Environment.getExternalStorageDirectory()
        val folder = File(storage, "MiniPic-photo-test-${UUID.randomUUID()}")
        val original = File(folder, "main.png")
        val hidden = File(folder, ".main.png")
        val other = File(folder, "next.png")
        val covers = target.getSharedPreferences("covers", 0)
        fun openAction(res: Int) {
            main { invoke("animateSlideToActions") }
            fun button() = findView(field("stableRoot") as View) {
                it is android.widget.TextView && it.text == activity.getString(res)
            }
            assertTrue("Photo action not available: ${activity.getString(res)}", waitUntil(5000) {
                field("page") == Page.ACTIONS && field("animating") == false && button() != null
            })
            main { assertTrue(button()!!.performClick()) }
        }
        try {
            assertTrue(folder.mkdir())
            File(pics[0].path).copyTo(original)
            File(pics[1].path).copyTo(other)
            val expected = original.readBytes()
            val initial = GalleryScanner(folder, false).scan().getValue(folder.path)
            prefs.edit().putBoolean("hidden", false).commit()
            covers.edit().putString(folder.path, original.path).commit()
            main {
                activityAlbums().apply { clear(); put(folder.path, initial.toMutableList()) }
                show(initial, initial.indexOfFirst { it.path == original.path })
            }
            awaitImage(initial.indexOfFirst { it.path == original.path }, initial)
            openAction(R.string.photo_hide)
            assertTrue("Hidden file not created", waitUntil(7000) { hidden.exists() && !original.exists() })
            awaitImage(0, initial.filter { it.path == other.path })
            assertArrayEquals(expected, hidden.readBytes())
            assertEquals(hidden.path, covers.getString(folder.path, null))
            main { assertEquals(listOf(other.path), activityAlbums().getValue(folder.path).map { it.path }) }
            prefs.edit().putBoolean("hidden", true).commit()
            val withHidden = GalleryScanner(folder, true).scan().getValue(folder.path)
            val hiddenIndex = withHidden.indexOfFirst { it.path == hidden.path }
            main { show(withHidden, hiddenIndex) }
            awaitImage(hiddenIndex, withHidden)
            openAction(R.string.photo_publish)
            assertTrue("Published file not created", waitUntil(7000) { original.exists() && !hidden.exists() })
            val published = withHidden.map { if (it.path == hidden.path) it.copy(path = original.path) else it }
            awaitImage(hiddenIndex, published)
            assertArrayEquals(expected, original.readBytes())
            assertEquals(original.path, covers.getString(folder.path, null))
        } finally {
            folder.deleteRecursively()
            covers.edit().remove(folder.path).commit()
        }
    }

    @Test fun albumActionsEditFolderAndPreserveGalleryPreferences() {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 30 && android.os.Environment.isExternalStorageManager())
        val storage = android.os.Environment.getExternalStorageDirectory()
        val name = "MiniPic-edit-test-${UUID.randomUUID()}"
        val original = File(storage, name)
        val renamed = File(storage, "$name-renamed")
        val hidden = File(storage, ".${renamed.name}")
        val moved = File(File(storage, "Pictures"), renamed.name)
        val covers = target.getSharedPreferences("covers", 0)
        fun button(res: Int): View? = findView(field("stableRoot") as View) {
            it is android.widget.TextView && it.text == activity.getString(res)
        }
        fun open(folder: File) {
            assertTrue("Album card missing: ${folder.name}; directory exists=${folder.isDirectory}",
                waitUntil(5000) { field("page") == Page.ALBUMS &&
                    findView(field("stableRoot") as View) { it.tag == folder.path } != null })
            main { assertTrue(findView(field("stableRoot") as View) { it.tag == folder.path }!!.performLongClick()) }
            assertEquals(Page.ALBUM_ACTIONS, main { field("page") })
        }
        fun press(res: Int) = main { assertTrue(button(res)!!.performClick()) }
        fun dialogButton(res: Int) {
            val label = activity.getString(res)
            val deadline = SystemClock.uptimeMillis() + 5000L
            while (SystemClock.uptimeMillis() < deadline) {
                val match = ins.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)
                    ?.firstOrNull { it.text?.toString() == label && it.isClickable }
                if (match?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true) return
                SystemClock.sleep(50L)
            }
            fail("Dialog button not found: $label")
        }
        try {
            assertTrue(original.mkdir())
            File(original, "nested").mkdir()
            File(original, "nested/payload.bin").writeText("keep me")
            val oldPhoto = File(original, "older.png")
            val latest = File(original, "latest.png")
            File(pics[0].path).copyTo(oldPhoto)
            File(pics[1].path).copyTo(latest)
            assertTrue(oldPhoto.setLastModified(System.currentTimeMillis() - 10_000L))
            prefs.edit().putBoolean("hidden", true).putString("home_sel", org.json.JSONArray(listOf(original.path)).toString()).commit()
            covers.edit().putString(original.path, oldPhoto.path).commit()
            val fixtureAlbums = GalleryScanner(original, true).scan()
            main {
                activityAlbums().apply { clear(); putAll(fixtureAlbums) }
                invoke("showAlbums")
            }
            open(original)
            main {
                assertNotNull(button(R.string.album_hide))
                assertNotNull(button(R.string.album_reset_cover))
                assertNotNull(button(R.string.album_move_pictures))
            }
            press(R.string.album_rename)
            val typeDeadline = SystemClock.uptimeMillis() + 5000L
            var textSet = false
            while (!textSet && SystemClock.uptimeMillis() < typeDeadline) {
                val field = ins.uiAutomation.rootInActiveWindow?.let { node ->
                    fun input(n: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? {
                        if (n.isEditable && n.className == "android.widget.EditText") return n
                        for (index in 0 until n.childCount) n.getChild(index)?.let { input(it)?.let { child -> return child } }
                        return null
                    }
                    input(node)
                }
                val args = android.os.Bundle().apply {
                    putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, renamed.name)
                }
                textSet = field?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true
                if (!textSet) SystemClock.sleep(50L)
            }
            assertTrue("Rename input not found", textSet)
            dialogButton(R.string.album_rename)
            try {
                open(renamed)
            } catch (failure: AssertionError) {
                val details = main { "page=${field("page")} scanning=${field("scanning")} selected=${prefs.getString("home_sel", null)}" }
                throw AssertionError("Rename state: sourceExists=${original.exists()}, targetExists=${renamed.exists()}, $details", failure)
            }
            assertFalse(original.exists())
            assertEquals(File(renamed, oldPhoto.name).path, covers.getString(renamed.path, null))
            press(R.string.album_hide)
            open(hidden)
            main { assertNotNull(button(R.string.album_publish)); assertNull(button(R.string.album_hide)) }
            press(R.string.album_publish)
            open(renamed)
            press(R.string.album_move_pictures)
            open(moved)
            main { assertNull(button(R.string.album_move_pictures)) }
            assertEquals(File(moved, oldPhoto.name).path, covers.getString(moved.path, null))
            assertEquals("keep me", File(moved, "nested/payload.bin").readText())
            press(R.string.album_reset_cover)
            open(moved)
            main {
                assertNull(button(R.string.album_reset_cover))
                val photos = activityAlbums().getValue(moved.path)
                val coverPath = MainActivity::class.java
                    .getDeclaredMethod("coverPath", String::class.java, List::class.java).apply { isAccessible = true }
                assertEquals(File(moved, latest.name).path, coverPath.invoke(activity, moved.path, photos))
            }
            press(R.string.action_delete)
            dialogButton(R.string.cancel)
            assertTrue(moved.isDirectory)
            press(R.string.action_delete)
            dialogButton(R.string.action_delete)
            await { field("page") == Page.ALBUMS && !activityAlbums().containsKey(moved.path) }
            assertFalse(moved.exists())
            assertEquals("[]", prefs.getString("home_sel", null))
        } finally {
            listOf(original, renamed, hidden, moved).forEach { it.deleteRecursively() }
            covers.edit().apply { listOf(original, renamed, hidden, moved).forEach { remove(it.path) } }.commit()
        }
    }

    @Test fun movePickerExcludesSourceAndShowsEmptyState() = main {
        val source = pics.first().folder
        val destination = File(dir, "destination").absolutePath
        val albums = activityAlbums()
        albums.clear()
        albums[source] = pics.toMutableList()
        albums[destination] = mutableListOf()
        val action = MainActivity::class.java.getDeclaredField("pendingFileOp").apply { isAccessible = true }
        action.set(activity, action.type.enumConstants.first { (it as Enum<*>).name == "MOVE" })
        val picker = invoke("buildAlbumPickerPage") as View
        assertTrue(findView(picker) { it.contentDescription == "destination" }?.isClickable == true)
        assertTrue(findView(picker) { it.contentDescription == File(source).name } == null)
        albums.remove(destination)
        val empty = invoke("buildAlbumPickerPage") as View
        assertNotNull(findView(empty) {
            it is android.widget.TextView && it.text == activity.getString(R.string.no_destination_albums)
        })
    }

    @Suppress("UNCHECKED_CAST")
    private fun activityAlbums() = field("albums") as MutableMap<String, MutableList<Pic>>

    @Test fun albumsTitleFinishesOwnActivity() {
        main { invoke("showAlbums") }
        val title = findView(main { field("stableRoot") as View }) {
            it.contentDescription == activity.getString(R.string.albums_exit_description)
        }
        assertNotNull(title)
        main { title!!.performClick() }
        await { activity.isFinishing || activity.isDestroyed }
    }

    @Test fun homeSettingsButtonOpensSettingsWithoutExiting() {
        main { invoke("showAlbums") }
        val settingsButton = findView(main { field("stableRoot") as View }) {
            it.contentDescription == activity.getString(R.string.settings)
        }
        assertNotNull(settingsButton)
        main { assertTrue(settingsButton!!.performClick()) }
        await { field("page") == Page.SETTINGS && field("animating") == false }
        assertFalse(activity.isFinishing)
    }

    @Test fun coldNeighborStillFollowsFingerWhenPreviewMissing() {
        val blocker = java.util.concurrent.CountDownLatch(1)
        val prefetchPool = main { field("viewerPrefetchIo") as java.util.concurrent.ExecutorService }
        main {
            invoke("clearViewerPrefetch")
            prefetchPool.submit { blocker.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        }
        try {
            val h = main { photo().height.toFloat() }
            val now = SystemClock.uptimeMillis()
            main {
                touch(MotionEvent.ACTION_DOWN, now, h * .65f)
                touch(MotionEvent.ACTION_MOVE, now, h * .25f)
                assertTrue(photo().translationY < -1f)
                touch(MotionEvent.ACTION_CANCEL, now, h * .25f)
            }
            await { photo().translationY == 0f }
        } finally {
            blocker.countDown()
        }
    }

    @Test fun doubleTapResetsZoomedPhotoAndRespectsRightEdgeGate() {
        main { configurePhotoForZoom() }
        val x = main { photo().width * .5f }
        val y = main { photo().height * .5f }
        main {
            photo().zoomBy(kotlin.math.ln(2.5f) / .055f)
            assertTrue(photoFieldFloat("userScale") > 2f)
            assertFalse(photo().isAtRightEdge())
        }
        val firstDown = SystemClock.uptimeMillis()
        val secondDown = firstDown + 100
        main {
            sendPhotoTouch(MotionEvent.ACTION_DOWN, firstDown, firstDown, x, y)
            sendPhotoTouch(MotionEvent.ACTION_UP, firstDown, firstDown + 40, x, y)
            sendPhotoTouch(MotionEvent.ACTION_DOWN, secondDown, secondDown, x, y)
            sendPhotoTouch(MotionEvent.ACTION_UP, secondDown, secondDown + 40, x, y)
        }
        await { kotlin.math.abs(photoFieldFloat("userScale") - 1f) < 0.02f }
        main {
            assertEquals(0f, photoFieldFloat("tx"), .5f)
            assertEquals(0f, photoFieldFloat("ty"), .5f)
            assertTrue(photo().isAtRightEdge())
        }
    }

    @Test fun singleTapTogglesViewerOverlayBar() {
        val bar = main { field("viewerOverlayBar") as View }
        assertEquals(View.GONE, main { bar.visibility })
        val x = main { photo().width * .5f }
        val y = main { photo().height * .5f }
        val now = SystemClock.uptimeMillis()
        main {
            sendPhotoTouch(MotionEvent.ACTION_DOWN, now, now, x, y)
            sendPhotoTouch(MotionEvent.ACTION_UP, now, now + 40, x, y)
        }
        await { bar.visibility == View.VISIBLE }
    }

    @Test fun letterboxedAndZoomedPagesTranslateRigidlyWithoutRelativeDrift() {
        val wideList = listOf(Color.RED, Color.BLUE).mapIndexed { i, color ->
            val file = File(dir, "wide-$i.png")
            Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).also { bitmap ->
                bitmap.eraseColor(color)
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                bitmap.recycle()
            }
            Pic(file.absolutePath, dir.absolutePath, file.lastModified(), file.length())
        }
        main { show(wideList, 0) }
        awaitImage(0, wideList)
        await { previewReady(wideList[1]) }
        val now = SystemClock.uptimeMillis()
        main {
            val outgoing = photo()
            outgoing.zoomBy(kotlin.math.ln(2f) / .055f)
            val savedScale = photoFieldFloat("userScale")
            val savedTx = photoFieldFloat("tx")
            val h = outgoing.height.toFloat()
            val host = field("viewerHost") as android.view.ViewGroup
            // Pan slightly toward the bottom edge first so the zoomed photo is off-center, then drag past the edge.
            touch(MotionEvent.ACTION_DOWN, now, h * .85f)
            touch(MotionEvent.ACTION_MOVE, now, h * .15f)
            assertEquals(2, host.childCount)
            val neighbor = host.getChildAt(1) as PhotoView
            assertTrue(outgoing.translationY < -1f)
            assertEquals(h, neighbor.translationY - outgoing.translationY, .05f)
            assertEquals(savedScale, photoFieldFloat("userScale"), .001f)
            assertEquals(savedTx, photoFieldFloat("tx"), .001f)
            assertTrue(runCatching { PhotoView::class.java.getDeclaredField("pageEntryBias") }.isFailure)
            touch(MotionEvent.ACTION_CANCEL, now, h * .15f)
        }
        await { photo().translationY == 0f }
    }

    @Test fun mediaStoreTimestampMatchesPreviewAndOutgoingBitmapIsReused() {
        val file1 = File(pics[1].path)
        assertTrue(file1.setLastModified((System.currentTimeMillis() / 1000L) * 1000L + 432L))
        val truncatedModified = (file1.lastModified() / 1000L) * 1000L
        val mediaStoreList = listOf(
            pics[0],
            pics[1].copy(modified = truncatedModified, size = file1.length()),
            pics[2],
        )
        main { show(mediaStoreList, 0) }
        awaitImage(0, mediaStoreList)
        await { previewReady(mediaStoreList[1]) }
        val takePreview = MainActivity::class.java.getDeclaredMethod(
            "takeViewerPreview", Pic::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        ).apply { isAccessible = true }
        val hostSize = main {
            val host = field("viewerHost") as View
            host.width to host.height
        }
        main {
            val hit = takePreview.invoke(activity, mediaStoreList[1], hostSize.first, hostSize.second)
            assertNotNull("MediaStore second-precision timestamp should hit preview cache", hit)
            // Rebuild to repopulate cache cleanly before verifying outgoing reuse.
            show(mediaStoreList, 0)
        }
        awaitImage(0, mediaStoreList)
        await { previewReady(mediaStoreList[1]) }
        val blocker = java.util.concurrent.CountDownLatch(1)
        val prefetchPool = main { field("viewerPrefetchIo") as java.util.concurrent.ExecutorService }
        repeat(2) { prefetchPool.submit { blocker.await(5, java.util.concurrent.TimeUnit.SECONDS) } }
        try {
            main {
                step(1)
                assertEquals(1, field("viewerIndex"))
                assertTrue("Outgoing bitmap should be reused immediately in preview cache", previewReady(mediaStoreList[0]))
            }
        } finally {
            blocker.countDown()
        }
    }

    @Test fun slowDecodeCommitsPlaceholderImmediatelyAndDecodesInParallel() {
        val blocker = java.util.concurrent.CountDownLatch(1)
        val imagePool = main { field("imageIo") as java.util.concurrent.ThreadPoolExecutor }
        val poolSize = imagePool.maximumPoolSize
        val started = java.util.concurrent.CountDownLatch(poolSize)
        val prefetchPool = main { field("viewerPrefetchIo") as java.util.concurrent.ExecutorService }
        main {
            invoke("clearViewerPrefetch")
            repeat(2) { prefetchPool.submit { blocker.await(5, java.util.concurrent.TimeUnit.SECONDS) } }
            repeat(poolSize) { imagePool.submit { started.countDown(); blocker.await(5, java.util.concurrent.TimeUnit.SECONDS) } }
        }
        var placeholder1: PhotoView? = null
        var placeholder2: PhotoView? = null
        try {
            assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS))
            val h = main { photo().height.toFloat() }
            var now = SystemClock.uptimeMillis()
            main {
                val outgoing = photo()
                touch(MotionEvent.ACTION_DOWN, now, h * .70f)
                touch(MotionEvent.ACTION_MOVE, now, h * .25f)
                touch(MotionEvent.ACTION_UP, now, h * .25f)
                placeholder1 = photo()
                assertNotSame(outgoing, placeholder1)
                assertEquals(1, field("viewerIndex"))
                assertNull(field("pendingViewerIndex"))
                assertFalse(placeholder1!!.hasImage())
                assertEquals(1, field("viewerTransitionDirection"))
            }
            now = SystemClock.uptimeMillis()
            main {
                touch(MotionEvent.ACTION_DOWN, now, h * .85f)
                touch(MotionEvent.ACTION_MOVE, now, h * .35f)
                touch(MotionEvent.ACTION_UP, now, h * .35f)
                placeholder2 = photo()
                assertNotSame(placeholder1, placeholder2)
                assertEquals(2, field("viewerIndex"))
                assertFalse(placeholder2!!.hasImage())
                val inFlight = field("parallelDecodes") as Map<*, *>
                assertTrue(inFlight.containsKey(pics[1].path))
                assertTrue(inFlight.containsKey(pics[2].path))
            }
        } finally {
            blocker.countDown()
        }
        await { photo() === placeholder2 && placeholder2!!.hasImage() && placeholder2!!.alpha == 1f }
        awaitImage(2, pics)
    }

    @Test fun settingsSwipeShowsLivePreviewAndMatchesButtonPush() {
        main { invoke("showAlbums") }
        await { field("cachedSettingsPage") != null }
        val settings = main { field("cachedSettingsPage") as View }
        val root = main { field("stableRoot") as android.view.ViewGroup }
        val width = main { root.width.toFloat() }
        val height = main { root.height.toFloat() }
        fun send(action: Int, down: Long, x: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, height * .5f, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { root.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        var now = SystemClock.uptimeMillis()
        main {
            send(MotionEvent.ACTION_DOWN, now, width - 3f)
            send(MotionEvent.ACTION_MOVE, now, width * .55f)
        }
        await {
            root.childCount == 2 &&
                root.getChildAt(1) === settings &&
                kotlin.math.abs(settings.translationX - (width + root.getChildAt(0).translationX)) < 1f
        }
        main { send(MotionEvent.ACTION_CANCEL, now, width * .55f) }
        await { root.childCount == 1 && root.getChildAt(0).translationX == 0f && field("cachedSettingsPage") === settings }
        now = SystemClock.uptimeMillis()
        main {
            send(MotionEvent.ACTION_DOWN, now, width - 3f)
            send(MotionEvent.ACTION_MOVE, now, width * .50f)
            send(MotionEvent.ACTION_UP, now, width * .50f)
        }
        await { field("page") == Page.SETTINGS && root.childCount == 1 && root.getChildAt(0) === settings && settings.translationX == 0f }
    }

    @Test fun viewerLeftSwipeShowsActionsLivePreviewAndReusesCache() {
        await { field("cachedActionsPage") != null }
        val actions = main { field("cachedActionsPage") as View }
        val root = main { field("stableRoot") as android.view.ViewGroup }
        val width = main { root.width.toFloat() }
        val height = main { root.height.toFloat() }
        fun send(action: Int, down: Long, x: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, height * .5f, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { root.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        var now = SystemClock.uptimeMillis()
        main {
            send(MotionEvent.ACTION_DOWN, now, width - 3f)
            send(MotionEvent.ACTION_MOVE, now, width * .55f)
        }
        await {
            root.childCount == 2 &&
                root.getChildAt(1) === actions &&
                kotlin.math.abs(actions.translationX - (width + root.getChildAt(0).translationX)) < 1f
        }
        main { send(MotionEvent.ACTION_CANCEL, now, width * .55f) }
        await { root.childCount == 1 && field("page") == Page.VIEWER && field("cachedActionsPage") === actions }
        now = SystemClock.uptimeMillis()
        main {
            send(MotionEvent.ACTION_DOWN, now, width - 3f)
            send(MotionEvent.ACTION_MOVE, now, width * .50f)
            send(MotionEvent.ACTION_UP, now, width * .50f)
        }
        await { field("page") == Page.ACTIONS && root.childCount == 1 && root.getChildAt(0) === actions && actions.translationX == 0f }
    }

    @Test fun inPlacePhotoRemovalKeepsViewerOpenAndRetainsNeighborPreview() {
        val list = pics.take(3)
        val folder = dir.absolutePath
        val reconcile = MainActivity::class.java.getDeclaredMethod(
            "reconcileRemovedPhotoInViewer",
            String::class.java,
            String::class.java,
            Boolean::class.javaPrimitiveType,
            Pic::class.java,
        ).apply { isAccessible = true }
        main {
            activityAlbums().apply {
                clear()
                put(folder, list.toMutableList())
            }
            show(list, 0)
        }
        awaitImage(0, list)
        await { previewReady(list[1]) && field("animating") == false }

        // Entering ACTIONS must keep prefetched neighbor previews for instant replacement on delete/move.
        main { invoke("animateSlideToActions") }
        await { field("page") == Page.ACTIONS && field("animating") == false }
        main { assertTrue(previewReady(list[1])) }

        // Remove first photo (index 0): viewer stays open on list[1] at index 0.
        main { reconcile.invoke(activity, list[0].path, folder, false, null) }
        await { field("page") == Page.VIEWER && field("animating") == false }
        main {
            assertEquals(0, field("viewerIndex"))
            assertEquals(listOf(list[1], list[2]), field("viewerPics"))
            assertEquals(listOf(list[1], list[2]), activityAlbums()[folder])
            assertEquals(true, field("albumsSelectionDirty"))
            assertTrue(photo().hasImage())
        }

        // Remove last photo while viewing it: clamps back to index 0 (list[1]).
        main {
            show(listOf(list[1], list[2]), 1)
        }
        awaitImage(1, listOf(list[1], list[2]))
        await { field("animating") == false }
        main { reconcile.invoke(activity, list[2].path, folder, false, null) }
        await { field("page") == Page.VIEWER && field("animating") == false }
        main {
            assertEquals(0, field("viewerIndex"))
            assertEquals(listOf(list[1]), field("viewerPics"))
        }

        // Remove final remaining photo: gracefully returns to ALBUMS and removes empty unsigned album.
        main { reconcile.invoke(activity, list[1].path, folder, false, null) }
        await { field("page") == Page.ALBUMS && field("animating") == false }
        main { assertFalse(activityAlbums().containsKey(folder)) }
    }

    @Test fun mangaViewRemovePageAtShiftsBitmapsAndReturnsFalseForLastPage() {
        val list = pics.take(3)
        prefs.edit().putBoolean("mangaMode", true).commit()
        main { show(list, 0) }
        await { field("mangaViewer") != null && field("animating") == false && mangaFieldBoolean("layoutReady") }
        val bitmapsField = MangaView::class.java.getDeclaredField("bitmaps").apply { isAccessible = true }
        val pageListField = MangaView::class.java.getDeclaredField("pageList").apply { isAccessible = true }
        await { (bitmapsField.get(manga()) as Map<*, *>).containsKey(1) }
        val originalPage1Bitmap = main { (bitmapsField.get(manga()) as Map<*, *>)[1] }
        main {
            assertTrue(manga().removePageAt(0))
            val pages = pageListField.get(manga()) as List<*>
            val bitmaps = bitmapsField.get(manga()) as Map<*, *>
            assertEquals(2, pages.size)
            assertSame(originalPage1Bitmap, bitmaps[0])
            assertTrue(manga().removePageAt(0))
            assertEquals(1, (pageListField.get(manga()) as List<*>).size)
            assertFalse(manga().removePageAt(0))
        }
    }

    @Test fun photoActionsPlaceRenameBetweenMoveAndRotate() {
        val prevPics = main { field("viewerPics") as List<*> }
        val prevIndex = main { field("viewerIndex") as Int }
        val storageRoot = android.os.Environment.getExternalStorageDirectory()
        val fakeFolder = File(storageRoot, "Pictures/MiniPicTest")
        val fakePic = Pic(File(fakeFolder, "sample.jpg").absolutePath, fakeFolder.absolutePath, 0L, 0L)
        try {
            val actionTypes = main {
                MainActivity::class.java.getDeclaredField("viewerPics").apply { isAccessible = true }
                    .set(activity, listOf(fakePic))
                MainActivity::class.java.getDeclaredField("viewerIndex").apply { isAccessible = true }
                    .setInt(activity, 0)
                val method = MainActivity::class.java.getDeclaredMethod("photoActionTypes").apply { isAccessible = true }
                (method.invoke(activity) as List<*>).map { (it as Enum<*>).name }
            }
            val moveIndex = actionTypes.indexOf("MOVE")
            val renameIndex = actionTypes.indexOf("RENAME")
            val rotateIndex = actionTypes.indexOf("ROTATE")
            assertTrue(moveIndex >= 0)
            assertEquals(moveIndex + 1, renameIndex)
            assertEquals(renameIndex + 1, rotateIndex)
        } finally {
            main {
                MainActivity::class.java.getDeclaredField("viewerPics").apply { isAccessible = true }
                    .set(activity, prevPics)
                MainActivity::class.java.getDeclaredField("viewerIndex").apply { isAccessible = true }
                    .setInt(activity, prevIndex)
            }
        }
    }

    @Test fun albumPinOrderingAndSortSettingsCycle() {
        val a = File(dir, "AlbumA").absolutePath
        val b = File(dir, "AlbumB").absolutePath
        val c = File(dir, "AlbumC").absolutePath
        main {
            activityAlbums().apply {
                clear()
                put(a, mutableListOf(Pic("$a/1.jpg", a, modified = 100L, size = 10L)))
                put(b, mutableListOf(Pic("$b/1.jpg", b, modified = 300L, size = 30L)))
                put(c, mutableListOf(Pic("$c/1.jpg", c, modified = 200L, size = 20L)))
            }
            prefs.edit()
                .putString("home_sel", org.json.JSONArray(listOf(a, b, c)).toString())
                .remove("pinned_albums")
                .putString("albumSort", SortMode.MODIFIED_DESC.prefValue)
                .putString("photoSort", SortMode.MODIFIED_DESC.prefValue)
                .commit()
            invoke("showAlbums")
        }
        val visibleFolders = {
            val method = MainActivity::class.java.getDeclaredMethod("visibleAlbums").apply { isAccessible = true }
            (method.invoke(activity) as List<*>).map { entry ->
                entry!!.javaClass.getDeclaredField("folder").apply { isAccessible = true }.get(entry) as String
            }
        }
        assertEquals(listOf(b, c, a), main(visibleFolders))

        // Pin A then C -> newest-pinned C is first (row-major 1=C, 2=A, 3=B).
        main {
            val buildAlbumActions = MainActivity::class.java.getDeclaredMethod("buildAlbumActionsPage", String::class.java)
                .apply { isAccessible = true }
            val pageA = buildAlbumActions.invoke(activity, a) as View
            findView(pageA) { it is android.widget.Button && it.text == activity.getString(R.string.album_pin) }!!
                .performClick()
        }
        await { field("page") == Page.ALBUMS && field("animating") == false }
        main {
            val buildAlbumActions = MainActivity::class.java.getDeclaredMethod("buildAlbumActionsPage", String::class.java)
                .apply { isAccessible = true }
            val pageC = buildAlbumActions.invoke(activity, c) as View
            findView(pageC) { it is android.widget.Button && it.text == activity.getString(R.string.album_pin) }!!
                .performClick()
        }
        await { field("page") == Page.ALBUMS && field("animating") == false }
        assertEquals(listOf(c, a, b), main(visibleFolders))

        // Unpin C -> A stays pinned at index 0.
        main {
            val buildAlbumActions = MainActivity::class.java.getDeclaredMethod("buildAlbumActionsPage", String::class.java)
                .apply { isAccessible = true }
            val pageC = buildAlbumActions.invoke(activity, c) as View
            findView(pageC) { it is android.widget.Button && it.text == activity.getString(R.string.album_unpin) }!!
                .performClick()
        }
        await { field("page") == Page.ALBUMS && field("animating") == false }
        assertEquals(listOf(a, b, c), main(visibleFolders))

        // Verify sort summary uses newline separator, sort dialog has no Done button, and swipe-back cancels it.
        main {
            val summary = invoke("sortSummaryText") as String
            assertTrue("Expected newline in sort summary: $summary", summary.contains('\n'))
            invoke("showSortDialog")
            val dialog = (field("dialogHost") as mini.ui.MiniDialogHost).activeDialog!!
            val root = dialog.window!!.decorView
            val contentHost = dialog.findViewById<android.view.ViewGroup>(android.R.id.content)
            assertTrue(contentHost.getChildAt(0) is mini.ui.MiniSwipeBackLayout)
            val buttons = mutableListOf<android.widget.Button>()
            fun collectButtons(view: View) {
                if (view is android.widget.Button) buttons += view
                if (view is android.view.ViewGroup) {
                    for (i in 0 until view.childCount) collectButtons(view.getChildAt(i))
                }
            }
            collectButtons(root)
            assertEquals(2, buttons.size)
            val albumBtn = buttons.first {
                it.text.toString().startsWith(activity.getString(R.string.sort_albums_label, ""))
            }
            albumBtn.performClick() // MODIFIED_DESC -> MODIFIED_ASC
            assertEquals(SortMode.MODIFIED_ASC.prefValue, prefs.getString("albumSort", null))
        }
        assertEquals(listOf(a, c, b), main(visibleFolders))
        val dialog = main { (field("dialogHost") as mini.ui.MiniDialogHost).activeDialog!! }
        val gesture = main { dialog.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as mini.ui.MiniSwipeBackLayout }
        await { gesture.width > 0 && gesture.height > 0 }
        val width = main { gesture.width.toFloat() }
        val height = main { gesture.height.toFloat() }
        val now = SystemClock.uptimeMillis()
        main {
            fun send(action: Int, x: Float) {
                val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, x, height * 0.5f, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { gesture.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            send(MotionEvent.ACTION_DOWN, width * 0.05f)
            send(MotionEvent.ACTION_MOVE, width * 0.35f)
            send(MotionEvent.ACTION_MOVE, width * 0.8f)
            send(MotionEvent.ACTION_UP, width * 0.8f)
        }
        await { !dialog.isShowing && (field("dialogHost") as mini.ui.MiniDialogHost).activeDialog == null }
    }

    private fun dispatchScroll(axis: Int, value: Float): Boolean {
        val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val coords = MotionEvent.PointerCoords().apply { x = 1f; y = 1f; setAxisValue(axis, value) }
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1,
            arrayOf(properties), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        return try { activity.dispatchGenericMotionEvent(event) } finally { event.recycle() }
    }

    private fun configurePhotoForZoom() {
        photo().setImageSource(48, 64, 1, false)
        photo().setDrawable(android.graphics.drawable.ColorDrawable(Color.WHITE))
    }

    private fun sendPhotoTouch(action: Int, downTime: Long, eventTime: Long, x: Float, y: Float) {
        val event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { photo().dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun pinchPoints(centerX: Float, centerY: Float, span: Float): List<Pair<Float, Float>> =
        listOf((centerX - span / 2f) to centerY, (centerX + span / 2f) to centerY)

    private fun sendMultiTouch(
        action: Int,
        downTime: Long,
        eventTime: Long,
        points: List<Pair<Float, Float>>,
        actionIndex: Int = 0
    ) = sendMultiTouch(photo(), action, downTime, eventTime, points, actionIndex)

    private fun sendMultiTouch(
        view: View,
        action: Int,
        downTime: Long,
        eventTime: Long,
        points: List<Pair<Float, Float>>,
        actionIndex: Int = 0
    ) {
        val properties = Array(points.size) { index ->
            MotionEvent.PointerProperties().apply {
                id = index
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(points.size) { index ->
            MotionEvent.PointerCoords().apply {
                x = points[index].first
                y = points[index].second
                pressure = 1f
                size = 1f
            }
        }
        val encodedAction = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)
            action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else action
        val event = MotionEvent.obtain(
            downTime, eventTime, encodedAction, points.size, properties, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        try {
            assertEquals(action, event.actionMasked)
            assertEquals(points.size, event.pointerCount)
            if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
                assertEquals(actionIndex, event.actionIndex)
            }
            view.dispatchTouchEvent(event)
        } finally { event.recycle() }
    }

    private fun imagePointAt(x: Float, y: Float): Pair<Float, Float> = main {
        val view = photo()
        val scale = photoFieldFloat("fitScale") * photoFieldFloat("userScale")
        ((x - view.width / 2f - photoFieldFloat("tx")) / scale + photoFieldInt("sourceWidth") / 2f) to
            ((y - view.height / 2f - photoFieldFloat("ty")) / scale + photoFieldInt("sourceHeight") / 2f)
    }

    private fun photoFieldFloat(name: String): Float = PhotoView::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.getFloat(photo())

    private fun photoFieldInt(name: String): Int = PhotoView::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.getInt(photo())

    private fun mangaState(): MangaZoomState = main {
        MangaZoomState(mangaFieldFloat("zoom"), mangaFieldFloat("panX"), mangaFieldFloat("contentOffset"))
    }

    private fun mangaContentPoint(
        state: MangaZoomState,
        viewportWidth: Float,
        screenX: Float,
        screenY: Float
    ): Pair<Float, Float> =
        ((screenX - viewportWidth / 2f - state.panX) / state.zoom + viewportWidth / 2f) to
            ((screenY + state.contentOffset) / state.zoom)

    private fun mangaScreenPoint(
        state: MangaZoomState,
        viewportWidth: Float,
        contentX: Float,
        contentY: Float
    ): Pair<Float, Float> =
        (viewportWidth / 2f - viewportWidth * state.zoom / 2f + state.panX + contentX * state.zoom) to
            (contentY * state.zoom - state.contentOffset)

    private fun mangaFieldFloat(name: String): Float = MangaView::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.getFloat(manga())

    private fun mangaFieldBoolean(name: String): Boolean = MangaView::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.getBoolean(manga())

    private fun setMangaField(name: String, value: Any) {
        MangaView::class.java.getDeclaredField(name).apply { isAccessible = true }.set(manga(), value)
    }

    private fun sendViewTouch(view: View, action: Int, downTime: Long, eventTime: Long, x: Float, y: Float) {
        val event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun screenshotCenter(): Int {
        val image = ins.uiAutomation.takeScreenshot()
        return try { image.getPixel(image.width / 2, image.height / 2) } finally { image.recycle() }
    }
    private fun black(pixel: Int) = Color.red(pixel) < 20 && Color.green(pixel) < 20 && Color.blue(pixel) < 20

    private fun showManga(): MangaView = main {
        val container = invoke("buildMangaViewerPage") as View
        val root = field("stableRoot") as android.view.ViewGroup
        root.removeAllViews()
        root.addView(container, android.view.ViewGroup.LayoutParams(-1, -1))
        findView(container) { it is MangaView } as MangaView
    }

    private fun manga() = field("mangaViewer") as MangaView
    private fun show(list: List<Pic>, index: Int) = invoke("showViewer", list, index, Page.ALBUMS)
    private fun step(value: Int) = invoke("requestImageStep", value)
    private fun photo() = field("viewer") as PhotoView
    private fun drawable(view: PhotoView): Drawable = PhotoView::class.java.getDeclaredField("drawable")
        .apply { isAccessible = true }.get(view) as Drawable
    private fun field(name: String): Any? = MainActivity::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.get(activity)
    private fun invoke(name: String, vararg args: Any?): Any? {
        val method = when (name) {
            "showViewer" -> MainActivity::class.java.getDeclaredMethod(name, List::class.java,
                Int::class.javaPrimitiveType, Page::class.java)
            "requestImageStep" -> MainActivity::class.java.getDeclaredMethod(name, Int::class.javaPrimitiveType)
            else -> MainActivity::class.java.getDeclaredMethod(name)
        }
        return method.apply { isAccessible = true }.invoke(activity, *args)
    }
    private fun awaitImage(index: Int, list: List<Pic>) = await {
        field("pendingViewerIndex") == null && field("viewerIndex") == index && photo().hasImage() &&
            photo().contentDescription == File(list[index].path).name
    }
    private fun await(condition: () -> Boolean) {
        assertTrue(waitUntil(5000, condition))
    }
    private fun waitUntil(timeout: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < end) {
            ins.waitForIdleSync()
            if (main(condition)) return true
            SystemClock.sleep(20)
        }
        return false
    }
    private fun <T> main(action: () -> T): T {
        var result: Any? = null
        var failure: Throwable? = null
        ins.runOnMainSync {
            try { result = action() } catch (error: Throwable) { failure = error }
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
    private fun findSeekBar(view: View): SeekBar = findView(view) { it is SeekBar } as SeekBar
    private fun findView(view: View, predicate: (View) -> Boolean): View? {
        if (predicate(view)) return view
        if (view is android.view.ViewGroup) for (i in 0 until view.childCount)
            findView(view.getChildAt(i), predicate)?.let { return it }
        return null
    }
}
