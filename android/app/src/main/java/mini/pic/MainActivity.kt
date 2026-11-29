package mini.pic

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.*
import android.provider.DocumentsContract
import androidx.exifinterface.media.ExifInterface
import java.io.InputStream
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.widget.*
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.graphics.drawable.ColorDrawable
import mini.ui.MiniButtonStyle
import mini.ui.MiniLayout
import mini.ui.MiniStatus
import mini.ui.MiniTokens
import mini.ui.MiniUi
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.*

private const val SIGNATURE = GALLERY_SIGNATURE
private const val REGION_OVERSCAN = 1.25f
private const val REGION_PIXEL_BUDGET = 4_000_000
internal const val DOUBLE_TAP_ZOOM_RATE = 0.005f
internal const val IMAGE_SWITCH_ANIM_DURATION_MS = 150L

data class DetailRequest(
    val token: Long,
    val sourceRect: Rect,
    val sample: Int
)

data class ImageMetadata(
    val width: Int,
    val height: Int,
    val orientation: Int = ExifInterface.ORIENTATION_NORMAL
)

enum class Page { ALBUMS, SETTINGS, VIEWER, ACTIONS, ALBUM_ACTIONS, PICK_ALBUM, SELECT_ALBUMS }

class MainActivity : Activity() {
    private enum class PhotoAction(val labelRes: Int) {
        COPY(R.string.action_copy), MOVE(R.string.action_move), DELETE(R.string.action_delete),
        ROTATE(R.string.action_rotate), SET_COVER(R.string.action_set_cover),
        HIDE(R.string.photo_hide), PUBLISH(R.string.photo_publish)
    }

    private enum class FileOpResult { COPIED, MOVED, SOURCE_DELETE_FAILED, FAILED }

    // ── stable page container ──────────────────────────────────────────
    private lateinit var stableRoot: GestureFrameLayout

    private val io = Executors.newSingleThreadExecutor()
    private val fileIo = Executors.newSingleThreadExecutor()
    private val coverIo = Executors.newFixedThreadPool(2)
    private val viewerIo = Executors.newSingleThreadExecutor()
    private val imageIo = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>()
    )
    private val coverCache = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>): Boolean = size > 24
    }
    private val albums = linkedMapOf<String, MutableList<Pic>>()
    private var page = Page.ALBUMS
        set(value) {
            if (field != value) {
                cancelViewerLoads()
                if (field == Page.VIEWER) {
                    photoTouchActive = false
                    queuedViewerSteps = 0
                    cancelViewerTransition()
                    clearViewerPrefetch()
                }
                crownPages.reset()
                viewer?.onViewportChanged = null
            }
            field = value
        }
    private var previousPage = Page.ALBUMS
    private var albumGrid: RecyclerView? = null
    private var albumAdapter: AlbumAdapter? = null
    private var settingsScroll: ScrollView? = null
    private var actionsScroll: ScrollView? = null
    private var pickerScroll: ScrollView? = null
    private var selectScroll: ScrollView? = null
    private var viewer: PhotoView? = null
    private var mangaViewer: MangaView? = null
    private var viewerPics = listOf<Pic>()
    private var viewerIndex = 0
    private var rotation = 0f
    private var scanning = false
    private var animating = false
    private var pendingFileOp: PhotoAction? = null
    private val albumFolders by lazy { AlbumFolders(Environment.getExternalStorageDirectory()) }
    private var albumActionFolder: String? = null
    private var albumEditInProgress = false
    private val coverPrefs by lazy { getSharedPreferences("covers", MODE_PRIVATE) }

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val isExternal get() = intent?.action == Intent.ACTION_VIEW && intent?.data != null
    private val mangaMode get() = prefs.getBoolean("mangaMode", false)
    private val crownSensitivity get() = validCrownSensitivity(
        prefs.getFloat("crownSensitivity", DEFAULT_CROWN_SENSITIVITY)
    )
    private val dark get() = prefs.getBoolean("dark", true)
    private val tokens get() = if (dark) MiniTokens.Dark else MiniTokens.Light
    private val ui by lazy { MiniUi(this, tokens) }
    private val bg get() = tokens.colors.background
    private val animDuration = 220L
    private var cachedAlbumsPage: View? = null
    private var cachedSettingsPage: View? = null
    private val settingsWarmup = Runnable { prewarmSettingsPage() }
    private var horizontalDragView: View? = null
    private var horizontalGestureActive = false

    private fun scheduleSettingsWarmup() {
        if (!isExternal && cachedSettingsPage == null && !isFinishing && !isDestroyed) {
            stableRoot.removeCallbacks(settingsWarmup)
            stableRoot.postDelayed(settingsWarmup, 500L)
        }
    }

    private fun prewarmSettingsPage() {
        if (page != Page.ALBUMS || cachedSettingsPage != null || isFinishing || isDestroyed) return
        val prepared = buildSettingsPage(activate = false)
        cachedSettingsPage = prepared
        val width = stableRoot.width
        val height = stableRoot.height
        if (width > 0 && height > 0) {
            prepared.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            prepared.layout(0, 0, width, height)
        }
    }

    private fun settingsPage(): View {
        val cached = cachedSettingsPage
        if (cached != null) {
            page = Page.SETTINGS
            cached.translationX = 0f
            cached.translationY = 0f
            cached.alpha = 1f
            return cached
        }
        return buildSettingsPage().also { cachedSettingsPage = it }
    }

    // ══════════════════════════════════════════════════════════════════
    //  LIFECYCLE
    // ══════════════════════════════════════════════════════════════════

    override fun onCreate(state: Bundle?) {
        if (!dark) setTheme(R.style.AppThemeLight)
        super.onCreate(state)
        window.statusBarColor = bg
        window.navigationBarColor = bg

        stableRoot = GestureFrameLayout(this).apply {
            setBackgroundColor(bg)
            isFocusableInTouchMode = true
            requestFocus()
            canDragEdge = { left -> !animating && (left || page == Page.ALBUMS || page == Page.VIEWER) }
            onEdgeProgress = { dx ->
                val child = stableRoot.getChildAt(0)
                if (horizontalDragView == null) {
                    horizontalDragView = child
                    horizontalGestureActive = child != null
                }
                if (horizontalGestureActive && child != null && child.parent === stableRoot && stableRoot.getChildAt(0) === child) {
                    horizontalDrag.schedule(child, dx)
                }
            }
            onEdgeRelease = { dx, left, cancelled ->
                val child = horizontalDragView
                horizontalGestureActive = false
                horizontalDragView = null
                horizontalDrag.flush()
                if (child != null && child.parent === stableRoot && stableRoot.getChildAt(0) === child) {
                    if (cancelled || !onEdgeSwipe(dx, left)) settle(child, true, 0f, 110L)
                }
            }
            beforeTouchDown = ::prepareViewerForTouch
        }
        setContentView(stableRoot)

        if (isExternal) {
            showExternal(intent.data!!)
            return
        }
        showAlbums()
        loadCache()
        ensurePermissionAndScan()
        scheduleSettingsWarmup()
    }

    override fun onNewIntent(newIntent: Intent?) {
        super.onNewIntent(newIntent)
        if (newIntent == null) return
        intent = newIntent
        if (newIntent.action == Intent.ACTION_VIEW && newIntent.data != null) {
            showExternal(newIntent.data!!)
        } else if (newIntent.action == Intent.ACTION_MAIN) {
            showAlbums()
            loadCache()
            ensurePermissionAndScan()
        }
    }

    // ══════════════════════════════════════════════════════════════════
    //  PERMISSIONS & SCAN
    // ══════════════════════════════════════════════════════════════════

    private var permissionSettingsRequested = false
    private var pendingWriteAction: (() -> Unit)? = null
    private var permissionDenied = false

    private fun readImagesPermission(): String = if (Build.VERSION.SDK_INT >= 33)
        Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasGalleryReadAccess(): Boolean =
        (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) ||
            checkSelfPermission(readImagesPermission()) == PackageManager.PERMISSION_GRANTED

    private fun ensurePermissionAndScan() {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            val readPermission = readImagesPermission()
            if (checkSelfPermission(readPermission) == PackageManager.PERMISSION_GRANTED) {
                scan()
                return
            }
            showMiniDialog(
                R.string.gallery_permission_title,
                R.string.gallery_permission_message,
                actions = listOf(
                    DialogAction(R.string.full_access) { requestAllFilesAccess() },
                    DialogAction(R.string.browse_only, MiniButtonStyle.SECONDARY) {
                        requestPermissions(arrayOf(readPermission), 9)
                    },
                    DialogAction(R.string.not_now, MiniButtonStyle.SECONDARY, ::showPermissionHint),
                ),
                onCancel = ::showPermissionHint,
            )
            return
        }
        if (!hasGalleryReadAccess()) {
            requestPermissions(arrayOf(readImagesPermission()), 9)
            return
        }
        scan()
    }

    private fun showPermissionHint() {
        permissionDenied = true
        if (page == Page.ALBUMS && albums.isEmpty()) albumAdapter?.notifyItemChanged(0)
        toast(getString(R.string.gallery_permission_denied))
    }

    private var activityResumed = false

    override fun onResume() {
        super.onResume()
        activityResumed = true
        viewer?.setPlaybackActive(true)
        prefetchViewerNeighbors()
        if (permissionSettingsRequested) {
            permissionSettingsRequested = false
            if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
                scan()
                pendingWriteAction?.also { pendingWriteAction = null; it() }
            } else {
                pendingWriteAction = null
                showPermissionHint()
            }
        }
    }

    override fun onPause() {
        activityResumed = false
        if (page == Page.VIEWER) {
            photoTouchActive = false
            queuedViewerSteps = 0
            crownPages.reset()
            if (viewer?.hasImage() == true) cancelViewerLoads()
            cancelViewerTransition()
            clearViewerPrefetch()
        }
        viewer?.setPlaybackActive(false)
        super.onPause()
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, g: IntArray) {
        super.onRequestPermissionsResult(code, p, g)
        if (code == 9 && g.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            permissionDenied = false
            scan()
        } else if (code == 9) showPermissionHint()
        if (code == 10 && g.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            pendingWriteAction?.also { pendingWriteAction = null; it() }
        } else if (code == 10) {
            pendingWriteAction = null
            toast(getString(R.string.write_permission_denied))
        }
    }

    private fun hasWriteAccess(): Boolean {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager()
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureWriteAccess(onGranted: () -> Unit) {
        if (hasWriteAccess()) {
            onGranted()
        } else if (Build.VERSION.SDK_INT >= 30) {
            pendingWriteAction = onGranted
            ui.confirm(
                getString(R.string.file_permission_title), getString(R.string.file_permission_message),
                getString(R.string.open_settings), getString(R.string.cancel),
                onConfirm = ::requestAllFilesAccess,
            ).apply { setOnCancelListener { pendingWriteAction = null } }.show()
        } else {
            pendingWriteAction = onGranted
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 10)
        }
    }

    private fun galleryScanner(includeHidden: Boolean): GalleryScanner? {
        if (Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()) {
            return GalleryScanner(File("/storage/emulated/0"), includeHidden)
        }
        return null
    }

    private fun requestAllFilesAccess() {
        permissionSettingsRequested = true
        val packageIntent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            .setData(Uri.parse("package:$packageName"))
        val fallbackIntent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        try {
            startActivity(packageIntent)
        } catch (_: Exception) {
            try {
                startActivity(fallbackIntent)
            } catch (_: Exception) {
                permissionSettingsRequested = false
                pendingWriteAction = null
                showPermissionHint()
                toast(getString(R.string.file_permission_hint))
            }
        }
    }

    private fun scan() {
        if (!hasGalleryReadAccess()) {
            ensurePermissionAndScan()
            return
        }
        if (scanning || albumEditInProgress || photoVisibilityInProgress || isFinishing || isDestroyed) return
        permissionDenied = false
        scanning = true
        val includeHidden = prefs.getBoolean("hidden", false)
        val directScanner = galleryScanner(includeHidden)
        val savedCovers = coverPrefs.all
        io.execute {
            val found = directScanner?.scan() ?: scanMediaStoreImages(includeHidden)
            val missingCovers = savedCovers.mapNotNull { (folder, value) ->
                val saved = value as? String ?: return@mapNotNull null
                val photos = found[folder] ?: return@mapNotNull null
                if (photos.any { it.path == saved }) return@mapNotNull null
                // A hidden cover is not missing just because the current scan omitted it.
                if (!includeHidden && hasHiddenPathComponent(saved) &&
                    (directScanner == null || !photoCoverIsDefinitelyMissing(saved))) return@mapNotNull null
                folder to saved
            }
            saveCache(found)
            runOnUiThread {
                scanning = false
                val changed = !sameGallerySnapshot(albums, found)
                albums.clear()
                albums.putAll(found)
                coverPrefs.edit().apply {
                    for ((folder, saved) in missingCovers) {
                        if (getCoverPath(folder) == saved) remove(folder)
                    }
                    apply()
                }
                if (changed) replaceAlbumsGrid()
                else if (albumAdapter?.itemCount == 1) albumAdapter?.notifyItemChanged(0)
                if (page == Page.PICK_ALBUM) {
                    rebuildAlbumPicker()
                } else if (page == Page.SELECT_ALBUMS) {
                    rebuildAlbumSelection()
                }
            }
        }
    }


    private fun scanMediaStoreImages(includeHidden: Boolean): LinkedHashMap<String, MutableList<Pic>> {
        val all = mutableListOf<Pic>()
        val projection = arrayOf(
            MediaStore.Images.Media.DATA,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.MIME_TYPE
        )
        val cursor = try {
            contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection, null, null, "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
            )
        } catch (_: Exception) { null } ?: return linkedMapOf()
        cursor.use {
            val dataIndex = it.getColumnIndex(MediaStore.Images.Media.DATA)
            val relativeIndex = it.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            val nameIndex = it.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
            val modifiedIndex = it.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
            val sizeIndex = it.getColumnIndex(MediaStore.Images.Media.SIZE)
            val mimeIndex = it.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
            while (it.moveToNext()) {
                val name = if (nameIndex >= 0) it.getString(nameIndex) ?: continue else continue
                if (!includeHidden && name.startsWith(".")) continue
                val mime = if (mimeIndex >= 0) it.getString(mimeIndex) ?: "" else ""
                if (!mime.startsWith("image/")) continue
                val path = if (dataIndex >= 0) it.getString(dataIndex) else null
                if (path.isNullOrBlank()) continue
                val folder = if (relativeIndex >= 0) {
                    val relative = it.getString(relativeIndex).orEmpty().trimEnd('/')
                    File("/storage/emulated/0", relative).absolutePath
                } else File(path).parentFile?.absolutePath ?: continue
                val modifiedSeconds = if (modifiedIndex >= 0) it.getLong(modifiedIndex) else 0L
                val size = if (sizeIndex >= 0) it.getLong(sizeIndex) else File(path).length()
                all += Pic(path, folder, modifiedSeconds * 1000L, size)
            }
        }
        return groupGalleryImages(all, includeHidden)
    }


    private val CACHE_FILE = "album_cache.json"

    private fun saveCache(snapshot: Map<String, List<Pic>>) {
        try {
            val json = JSONArray()
            for ((folder, photos) in snapshot) {
                val album = JSONObject().put("folder", folder)
                val pics = JSONArray()
                for (pic in photos) {
                    pics.put(JSONObject()
                        .put("path", pic.path)
                        .put("folder", pic.folder)
                        .put("modified", pic.modified)
                        .put("size", pic.size))
                }
                album.put("photos", pics)
                json.put(album)
            }
            val temp = File(filesDir, "$CACHE_FILE.tmp")
            temp.writeText(json.toString())
            val target = File(filesDir, CACHE_FILE)
            if (!temp.renameTo(target)) {
                target.writeText(temp.readText())
                temp.delete()
            }
        } catch (_: Exception) {}
    }

    private fun loadCache() {
        val includeHidden = prefs.getBoolean("hidden", false)
        io.execute {
            val cached = try {
                val json = JSONArray(openFileInput(CACHE_FILE).bufferedReader().use { it.readText() })
                linkedMapOf<String, MutableList<Pic>>().apply {
                    for (i in 0 until json.length()) {
                        val album = json.getJSONObject(i)
                        val folder = album.getString("folder")
                        val photos = mutableListOf<Pic>()
                        val pics = album.getJSONArray("photos")
                        for (j in 0 until pics.length()) {
                            val p = pics.getJSONObject(j)
                            val path = p.getString("path")
                            val file = File(path)
                            if (path.startsWith("content:") || (!includeHidden && hasHiddenPathComponent(path))) continue
                            if (file.isFile && (p.optLong("size", -1L) == -1L ||
                                    (file.length() == p.optLong("size") && file.lastModified() == p.optLong("modified")))) {
                                photos += Pic(path, p.getString("folder"), p.getLong("modified"), file.length())
                            }
                        }
                        if (!includeHidden && hasHiddenPathComponent(folder)) continue
                        if (photos.isNotEmpty() || File(folder, SIGNATURE).exists()) put(folder, photos)
                    }
                }
            } catch (_: Exception) { linkedMapOf() }
            if (isFinishing || isDestroyed) return@execute
            runOnUiThread {
                if (albums.isEmpty() && cached.isNotEmpty()) {
                    albums.putAll(cached)
                    replaceAlbumsGrid()
                }
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════
    //  EDGE SWIPE  (GestureFrameLayout → here)
    // ══════════════════════════════════════════════════════════════════

    /**
     *  user terminology:
     *    "左滑" = finger starts from LEFT edge, moves RIGHT → Android Back (global)
     *    "右滑" = finger starts from RIGHT edge, moves LEFT → enter sub-page with slide
     */
    private fun onEdgeSwipe(dx: Float, fromLeft: Boolean): Boolean {
        if (animating) return true
        val minSwipe = dp(42)

        // ── left edge → right → BACK ──────────────────────────────
        if (fromLeft && dx > minSwipe) {
            // Skip animation when back would exit the app (avoids flash)
            val willFinish = page == Page.ALBUMS || (page == Page.VIEWER && isExternal)
            if (willFinish) {
                onBackPressed()
            } else {
                animating = true
                if (page == Page.SETTINGS && animateReturnToAlbums(dx)) return true
                animateSlideOutToRight(dx) {
                    onBackPressed()
                    animating = false
                }
            }
            return true
        }

        // ── right edge → left → ENTER ─────────────────────────────
        if (!fromLeft && dx < -minSwipe) {
            animating = true
            when (page) {
                Page.ALBUMS -> animateSlideToSettings()
                Page.VIEWER -> animateSlideToActions()
                else -> { animating = false; return false }
            }
            return true
        }
        return false
    }

    // ══════════════════════════════════════════════════════════════════
    //  TOUCH OBSERVER  (for vertical swipes in viewer only)
    // ══════════════════════════════════════════════════════════════════

    private val horizontalDrag = DragFrame(horizontal = true)
    private val settleInterpolator = DecelerateInterpolator()
    private var draggingPhoto: PhotoView? = null
    private var dragDistance = 0f
    private var dragNeighbor: DragNeighbor? = null
    private var photoTouchActive = false
    private var viewerSlide: android.animation.ValueAnimator? = null
    private var queuedViewerSteps = 0
    private var crownLoad = false
    private var lastPageDirection = 1

    private data class DragNeighbor(val index: Int, val view: PhotoView, val preview: ViewerPreview)

    private fun trackPhotoDrag(photo: PhotoView, distance: Float) {
        if (page != Page.VIEWER || viewer !== photo || isExternal || pendingViewerIndex != null) return
        draggingPhoto = photo
        dragDistance = distance
        displayPhotoDrag(photo)
    }

    private fun displayPhotoDrag(photo: PhotoView) {
        val host = viewerHost ?: return
        if (host.height <= 0 || host.width <= 0) return
        val direction = if (dragDistance < 0f) 1 else -1
        val target = viewerIndex + direction
        if (dragDistance == 0f || dragNeighbor?.index != target) discardDragNeighbor(keep = true)
        if (dragDistance != 0f && dragNeighbor == null && target in viewerPics.indices) {
            val preview = takeViewerPreview(viewerPics[target], host.width, host.height)
            if (preview != null) {
                val neighbor = newViewerPhoto().apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setPlaybackActive(false)
                    setImageSource(preview.metadata.width, preview.metadata.height, preview.metadata.orientation, false)
                    setDrawable(preview.drawable)
                }
                preview.wasDrawn = true
                attachViewerPhoto(host, neighbor)
                dragNeighbor = DragNeighbor(target, neighbor, preview)
            }
        }
        val offset = if (dragNeighbor != null) dragDistance.coerceIn(-host.height.toFloat(), host.height.toFloat()) else 0f
        positionViewerPages(photo, dragNeighbor?.view, direction, offset)
    }

    private fun discardDragNeighbor(keep: Boolean = false) {
        val neighbor = dragNeighbor ?: return
        dragNeighbor = null
        viewerHost?.removeView(neighbor.view)
        if (keep) viewerPreviewCache[neighbor.preview.key.path] = neighbor.preview
    }

    private fun finishPhotoDrag(photo: PhotoView, step: Int) {
        if (page != Page.VIEWER || viewer !== photo || isExternal) return
        draggingPhoto = null
        dragDistance = 0f
        val target = viewerIndex + step
        if (step != 0 && target in viewerPics.indices && pendingViewerIndex == null) {
            crownPages.reset()
            loadViewerImage(photo, target, 0f)
        } else if (dragNeighbor != null) {
            bounceViewerDrag(photo)
        }
    }

    private fun bounceViewerDrag(photo: PhotoView) {
        val neighbor = dragNeighbor ?: return
        val direction = neighbor.index.compareTo(viewerIndex)
        animateViewerOffset(photo, neighbor.view, direction, 0f, 150L) {
            discardDragNeighbor(keep = true)
            drainViewerSteps()
        }
    }

    // ══════════════════════════════════════════════════════════════════
    //  PAGE NAVIGATION
    // ══════════════════════════════════════════════════════════════════

    override fun onBackPressed() {
        horizontalDrag.cancel()
        horizontalGestureActive = false
        horizontalDragView = null
        for (index in 0 until stableRoot.childCount) stableRoot.getChildAt(index).animate().cancel()
        animating = false
        when (page) {
            Page.VIEWER -> leaveViewer()
            Page.ACTIONS -> replaceContent(buildViewerPage())
            Page.ALBUM_ACTIONS -> {
                albumActionFolder = null
                showAlbums()
            }
            Page.PICK_ALBUM -> {
                pendingFileOp = null
                replaceContent(buildActionsPage())
            }
            Page.SELECT_ALBUMS -> replaceContent(settingsPage())
            Page.SETTINGS -> if (!animateReturnToAlbums(0f)) restoreAlbumsPage()
            else -> super.onBackPressed()
        }
        // page is updated inside the methods called above
    }

    private fun leaveViewer() {
        if (isExternal) finish()
        else if (previousPage == Page.ALBUMS) replaceContent(buildAlbumsPage())
        else replaceContent(settingsPage())
    }

    // ── helpers that also set `page` ──────────────────────────────────

    private fun showAlbums() {
        cachedAlbumsPage = null
        page = Page.ALBUMS
        mangaViewer = null
        updateSystemUi(false)
        replaceContent(buildAlbumsPage())
        scheduleSettingsWarmup()
    }

    private fun restoreAlbumsPage() {
        page = Page.ALBUMS
        updateSystemUi(false)
        val cached = cachedAlbumsPage
        cachedAlbumsPage = null
        if (cached != null) {
            cached.translationX = 0f
            cached.translationY = 0f
            cached.alpha = 1f
            replaceContent(cached)
            replaceAlbumsGrid()
            cached.requestLayout()
            albumGrid?.requestLayout()
        } else {
            replaceContent(buildAlbumsPage())
        }
    }

    private fun replaceContent(view: View) {
        horizontalDrag.cancel()
        horizontalGestureActive = false
        horizontalDragView = null
        for (index in 0 until stableRoot.childCount) stableRoot.getChildAt(index).animate().cancel()
        animating = false
        stableRoot.removeAllViews()
        stableRoot.addView(view, FrameLayout.LayoutParams(-1, -1))
    }

    private fun updateSystemUi(fullscreen: Boolean) {
        val flags = if (fullscreen)
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        else 0
        if (window.decorView.systemUiVisibility != flags) window.decorView.systemUiVisibility = flags
    }

    // ══════════════════════════════════════════════════════════════════
    //  ANIMATED TRANSITIONS
    // ══════════════════════════════════════════════════════════════════

    /** Right-edge → left swipe → new page slides in from the right. */
    private fun animateSlideToSettings() {
        // Detach the album tree before attaching Settings. This keeps the first
        // transition traversal to one full view hierarchy and preserves the
        // already-bound grid for the return path.
        cachedAlbumsPage = stableRoot.getChildAt(0)?.also { stableRoot.removeView(it) }
        page = Page.SETTINGS
        updateSystemUi(false)
        val newView = settingsPage()
        animateSlideInFromX(newView)
    }

    private fun animateSlideToActions() {
        page = Page.ACTIONS
        updateSystemUi(false)
        val newView = buildActionsPage()
        animateSlideInFromX(newView)
    }

    private fun motionEnabled() = Build.VERSION.SDK_INT < 26 || android.animation.ValueAnimator.areAnimatorsEnabled()

    private fun settle(view: View, horizontal: Boolean, target: Float, duration: Long, finished: (() -> Unit)? = null) {
        view.animate().cancel()
        val start = if (horizontal) view.translationX else view.translationY
        if (!motionEnabled() || abs(start - target) < .5f) {
            if (horizontal) view.translationX = target else view.translationY = target
            finished?.invoke()
            return
        }
        val animator = view.animate()
        if (horizontal) animator.translationX(target) else animator.translationY(target)
        animator.setInterpolator(settleInterpolator).setDuration(duration)
            .withEndAction(finished?.let { Runnable { it() } }).start()
    }

    private fun settleDuration(remaining: Float, span: Float, full: Long): Long =
        (abs(remaining) / span.coerceAtLeast(1f) * full).toLong().coerceIn(45L, full)

    private fun animateSlideInFromX(newView: View) {
        animating = true
        val old = stableRoot.getChildAt(0)
        val width = stableRoot.width.coerceAtLeast(1).toFloat()
        newView.translationX = width + (old?.translationX?.coerceIn(-width, 0f) ?: 0f)
        val duration = settleDuration(newView.translationX, width, animDuration)
        stableRoot.addView(newView, FrameLayout.LayoutParams(-1, -1))
        old?.let { settle(it, true, -width, duration) }
        settle(newView, true, 0f, duration) {
            old?.let(stableRoot::removeView)
            animating = false
        }
    }

    private fun animateReturnToAlbums(dx: Float): Boolean {
        val current = stableRoot.getChildAt(0) ?: return false
        val cached = cachedAlbumsPage ?: return false
        val width = stableRoot.width.coerceAtLeast(1).toFloat()
        val progress = dx.coerceIn(0f, width)
        cachedAlbumsPage = null
        animating = true
        current.animate().cancel()
        stableRoot.removeView(current)
        cached.translationY = 0f
        cached.alpha = 1f
        cached.translationX = -width + progress
        stableRoot.addView(cached, FrameLayout.LayoutParams(-1, -1))
        page = Page.ALBUMS
        updateSystemUi(false)
        cached.requestLayout()
        albumGrid?.requestLayout()
        val duration = settleDuration(width - progress, width, 155L)
        settle(cached, true, 0f, duration) { animating = false }
        return true
    }

    private fun animateSlideOutToRight(@Suppress("UNUSED_PARAMETER") _dx: Float, onDone: () -> Unit) {
        val current = stableRoot.getChildAt(0) ?: return
        val width = stableRoot.width.toFloat()
        settle(current, true, width, settleDuration(width - current.translationX, width, 155L), onDone)
    }


    private fun requestImageStep(step: Int) {
        if (page != Page.VIEWER || mangaViewer != null || isExternal || step == 0 || photoTouchActive) return
        val pending = pendingViewerIndex
        val base = pending ?: viewerIndex
        val intent = queuedViewerSteps.toLong() + step
        if (crownLoad && pending != null && intent != 0L && intent.compareTo(0L) != pending.compareTo(viewerIndex)) {
            val cancelledStep = pending.compareTo(viewerIndex)
            cancelViewerLoads()
            queuedViewerSteps = queuedPhotoSteps(0, (intent + cancelledStep).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(), viewerIndex, viewerPics.size)
        } else {
            queuedViewerSteps = queuedPhotoSteps(queuedViewerSteps, step, base, viewerPics.size)
        }
        drainViewerSteps()
    }

    private fun drainViewerSteps() {
        if (page != Page.VIEWER || photoTouchActive || pendingViewerIndex != null || viewerSlide != null) return
        val photo = viewer?.takeIf { it.hasImage() } ?: return
        val step = queuedViewerSteps.compareTo(0)
        if (step == 0) return
        val target = viewerIndex + step
        if (target !in viewerPics.indices) {
            queuedViewerSteps = 0
            return
        }
        queuedViewerSteps -= step
        loadViewerImage(photo, target, 0f, fromCrown = true)
    }

    private fun prepareViewerForTouch() {
        if (page != Page.VIEWER || mangaViewer != null || isExternal) return
        crownPages.reset()
        queuedViewerSteps = 0
        if (pendingViewerIndex != null && viewer?.hasImage() == true) {
            cancelViewerLoads()
            viewer?.requestDetailUpdate()
        }
        if (viewerTransitionDirection != 0 || viewerSlide != null || dragNeighbor != null) {
            cancelViewerTransition(keepPreview = true)
        }
    }

    private fun cancelViewerTransition(keepPreview: Boolean = false) {
        ++viewerTransitionGeneration
        viewerSlide?.cancel()
        viewerSlide = null
        draggingPhoto = null
        dragDistance = 0f
        discardDragNeighbor(keep = keepPreview)
        viewerTransitionDirection = 0
        val host = viewerHost ?: return
        val current = viewer ?: return
        current.translationY = 0f
        current.pageEntryBias = 0f
        for (i in host.childCount - 1 downTo 0) {
            if (host.getChildAt(i) !== current) host.removeViewAt(i)
        }
    }

    private fun newViewerPhoto() = PhotoView(this).apply { setBackgroundColor(Color.BLACK) }

    private fun attachViewerPhoto(host: FrameLayout, photo: PhotoView) {
        host.addView(photo, FrameLayout.LayoutParams(-1, -1))
        if (host.width > 0 && host.height > 0) {
            photo.measure(View.MeasureSpec.makeMeasureSpec(host.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(host.height, View.MeasureSpec.EXACTLY))
            photo.layout(0, 0, host.width, host.height)
        }
    }

    private fun positionViewerPages(oldPhoto: PhotoView, newPhoto: PhotoView?, direction: Int, offset: Float) {
        oldPhoto.translationY = offset
        val span = (viewerHost?.height ?: 0).coerceAtLeast(1).toFloat()
        newPhoto?.let {
            it.translationY = offset + direction * span
            it.pageEntryBias = -it.translationY / span
        }
    }

    private fun animateViewerOffset(oldPhoto: PhotoView, newPhoto: PhotoView, direction: Int,
                                    end: Float, fullDuration: Long, finished: () -> Unit) {
        val start = oldPhoto.translationY
        val span = (viewerHost?.height ?: 0).coerceAtLeast(1).toFloat()
        val generation = ++viewerTransitionGeneration
        viewerSlide?.cancel()
        viewerSlide = null
        positionViewerPages(oldPhoto, newPhoto, direction, start)
        if (!motionEnabled() || abs(end - start) < .5f) {
            positionViewerPages(oldPhoto, newPhoto, direction, end)
            finished()
            return
        }
        viewerSlide = android.animation.ValueAnimator.ofFloat(start, end).apply {
            duration = settleDuration(end - start, span, fullDuration)
            interpolator = settleInterpolator
            addUpdateListener { positionViewerPages(oldPhoto, newPhoto, direction, it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (generation != viewerTransitionGeneration) return
                    viewerSlide = null
                    finished()
                }
            })
            start()
        }
    }

    private fun animateViewerTransition(oldPhoto: PhotoView, newPhoto: PhotoView, direction: Int) {
        val host = viewerHost ?: return
        viewerTransitionDirection = direction
        oldPhoto.setPlaybackActive(false)
        animateViewerOffset(oldPhoto, newPhoto, direction, -direction * host.height.coerceAtLeast(1).toFloat(),
            IMAGE_SWITCH_ANIM_DURATION_MS) {
            host.removeView(oldPhoto)
            viewerTransitionDirection = 0
            drainViewerSteps()
        }
    }


    private fun cancelViewerLoads() {
        imageLoadGeneration++
        imageLoadFuture?.cancel(true)
        imageLoadFuture = null
        imageIo.purge()
        pendingViewerIndex = null
        crownLoad = false
        awaitingViewerPreview = null
        detailRequestGeneration++
        detailRequestFuture?.cancel(true)
        detailRequestFuture = null
        detailRequestHandler.removeCallbacksAndMessages(null)
    }

    private data class ViewerPreviewKey(
        val path: String, val modified: Long, val size: Long, val width: Int, val height: Int
    )

    private data class ViewerPreview(
        val key: ViewerPreviewKey, val metadata: ImageMetadata, val drawable: BitmapDrawable,
        val canPromote: Boolean, var wasDrawn: Boolean = false
    )

    private class PrefetchWork(val width: Int, val height: Int) {
        var future: java.util.concurrent.Future<*>? = null
    }

    // Cache and task ownership live on the UI thread; each worker owns its unpublished result.
    private val viewerPreviewCache = mutableMapOf<String, ViewerPreview>()
    private val viewerPrefetchWork = mutableMapOf<String, PrefetchWork>()
    private var awaitingViewerPreview: Pair<String, (ViewerPreview?) -> Unit>? = null
    private val viewerPrefetchIo = java.util.concurrent.ThreadPoolExecutor(
        2, 2, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>()
    ) { work ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            work.run()
        }, "MiniPic-preview-prefetch")
    }

    private fun dropViewerPreview(preview: ViewerPreview) {
        // A frame may still reference a bitmap that was handed to an attached View.
        if (!preview.wasDrawn) releasePreview(preview.drawable)
    }

    private fun clearViewerPrefetch() {
        viewerPrefetchWork.values.forEach { it.future?.cancel(true) }
        viewerPrefetchWork.clear()
        viewerPrefetchIo.purge()
        viewerPreviewCache.values.forEach(::dropViewerPreview)
        viewerPreviewCache.clear()
    }

    private fun viewerPreviewKey(path: String, width: Int, height: Int): ViewerPreviewKey? = try {
        val file = File(path)
        val size = file.length()
        if (!file.isFile || size <= 0L) null else ViewerPreviewKey(path, file.lastModified(), size, width, height)
    } catch (_: SecurityException) { null }

    private fun takeViewerPreview(pic: Pic, width: Int, height: Int): ViewerPreview? {
        val preview = viewerPreviewCache.remove(pic.path) ?: return null
        if (preview.key.width == width && preview.key.height == height &&
            (pic.modified <= 0L || preview.key.modified == pic.modified) &&
            (pic.size <= 0L || preview.key.size == pic.size)) return preview
        dropViewerPreview(preview)
        return null
    }

    private fun prefetchViewerNeighbors() {
        val host = viewerHost ?: return
        val width = host.width
        val height = host.height
        if (page != Page.VIEWER || isExternal || mangaViewer != null || !activityResumed ||
            viewer?.hasImage() != true || width <= 0 || height <= 0) return
        val pics = listOf(viewerIndex + lastPageDirection, viewerIndex - lastPageDirection)
            .mapNotNull { viewerPics.getOrNull(it) }.filter { File(it.path).isAbsolute }.distinctBy { it.path }
        val paths = pics.map { it.path }.toSet()
        val cached = viewerPreviewCache.values.iterator()
        while (cached.hasNext()) {
            val entry = cached.next()
            if (entry.key.path !in paths || entry.key.width != width || entry.key.height != height) {
                cached.remove()
                dropViewerPreview(entry)
            }
        }
        val tasks = viewerPrefetchWork.iterator()
        while (tasks.hasNext()) {
            val (path, work) = tasks.next()
            if (path !in paths || work.width != width || work.height != height) {
                tasks.remove()
                work.future?.cancel(true)
            }
        }
        viewerPrefetchIo.purge()
        for (pic in pics) {
            val path = pic.path
            if (path in viewerPreviewCache || path in viewerPrefetchWork || dragNeighbor?.preview?.key?.path == path) continue
            val work = PrefetchWork(width, height)
            viewerPrefetchWork[path] = work
            work.future = viewerPrefetchIo.submit {
                val preview = decodeViewerNeighbor(path, width, height)
                runOnUiThread {
                    if (viewerPrefetchWork[path] !== work || isFinishing || isDestroyed) {
                        preview?.let(::dropViewerPreview)
                        return@runOnUiThread
                    }
                    viewerPrefetchWork.remove(path)
                    if (preview != null) viewerPreviewCache[path] = preview
                    val waiting = awaitingViewerPreview
                    if (waiting?.first == path) {
                        awaitingViewerPreview = null
                        waiting.second(takeViewerPreview(pic, width, height))
                    } else {
                        draggingPhoto?.let(::displayPhotoDrag)
                    }
                }
            }
        }
    }

    private fun decodeViewerNeighbor(path: String, width: Int, height: Int): ViewerPreview? {
        val key = viewerPreviewKey(path, width, height) ?: return null
        val uri = Uri.fromFile(File(path))
        val metadata = readImageMetadata(uri)
        val budget = neighborPreviewBytes(width, height)
        var canPromote = false
        var target = width to height
        repeat(2) {
            if (Thread.currentThread().isInterrupted) return null
            val bitmap = try {
                if (Build.VERSION.SDK_INT >= 28) {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(path))) { decoder, info, _ ->
                        // GPU row padding can exceed the viewport budget even after a smaller retry.
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val fit = fittedPreviewSize(info.size.width, info.size.height, width, height)
                        val bounded = previewSizeWithinBytes(fit.first, fit.second, fit.first.toLong() * fit.second * 4L, budget)
                        val size = fittedPreviewSize(bounded.first, bounded.second, target.first, target.second)
                        canPromote = !info.isAnimated && size == fit
                        if (size.first != info.size.width || size.second != info.size.height) {
                            decoder.setTargetSize(size.first, size.second)
                        }
                    }
                } else {
                    (decodeLegacyPreview(uri, target.first, target.second, metadata.orientation) as? BitmapDrawable)?.bitmap
                }
            } catch (_: Exception) { null } ?: return null
            val bytes = bitmap.allocationByteCount.toLong()
            if (Thread.currentThread().isInterrupted || viewerPreviewKey(path, width, height) != key) {
                bitmap.recycle()
                return null
            }
            if (bytes in 1..budget) return ViewerPreview(key, metadata, BitmapDrawable(resources, bitmap), canPromote)
            target = previewSizeWithinBytes(bitmap.width, bitmap.height, bytes, budget)
            bitmap.recycle()
        }
        return null
    }

    private fun loadViewerImage(photo: PhotoView, target: Int, rotationForLoad: Float, fromCrown: Boolean = false) {
        cancelViewerLoads()
        val pic = viewerPics.getOrNull(target) ?: return
        val path = pic.path
        val host = viewerHost ?: return
        pendingViewerIndex = target
        crownLoad = fromCrown
        val generation = imageLoadGeneration
        val uri = if (path.startsWith("content:") || path.startsWith("file:")) Uri.parse(path)
            else Uri.fromFile(File(path))
        val width = host.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val height = host.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels.coerceAtLeast(1)
        fun commit(metadata: ImageMetadata, drawable: Drawable?, promoted: ViewerPreview? = null) {
            if (generation != imageLoadGeneration || photo !== viewer || viewerHost !== host || page != Page.VIEWER ||
                viewerPics.getOrNull(target)?.path != path || isFinishing || isDestroyed) {
                if (promoted != null) dropViewerPreview(promoted) else releasePreview(drawable)
                return
            }
            imageLoadFuture = null
            pendingViewerIndex = null
            crownLoad = false
            if (drawable == null) {
                queuedViewerSteps = 0
                crownPages.reset()
                bounceViewerDrag(photo)
                photo.requestDetailUpdate()
                toast(getString(R.string.image_load_failed))
                return
            }
            val oldPhoto = photo.takeIf { it.hasImage() && target != viewerIndex }
            val direction = target.compareTo(viewerIndex)
            val preparedView = dragNeighbor?.takeIf { it.index == target }?.view
            if (preparedView != null) dragNeighbor = null else discardDragNeighbor(keep = true)
            val incoming = preparedView ?: if (oldPhoto == null) photo else newViewerPhoto().also {
                attachViewerPhoto(host, it)
            }
            viewer = incoming
            viewerIndex = target
            rotation = rotationForLoad
            if (direction != 0) lastPageDirection = direction
            bindViewerImage(incoming, uri, metadata, drawable, rotationForLoad)
            incoming.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            incoming.contentDescription = File(path).name
            prefetchViewerNeighbors()
            if (oldPhoto != null) animateViewerTransition(oldPhoto, incoming, direction)
            else drainViewerSteps()
        }
        fun decodeForeground() {
            imageLoadFuture = imageIo.submit {
                val metadata = readImageMetadata(uri)
                if (Thread.currentThread().isInterrupted) return@submit
                val drawable = decodeDrawable(uri, width, height, metadata.orientation)
                if (Thread.currentThread().isInterrupted || isFinishing || isDestroyed) {
                    releasePreview(drawable)
                    return@submit
                }
                runOnUiThread { commit(metadata, drawable) }
            }
        }
        val prepared = dragNeighbor?.takeIf { it.index == target }?.preview
        val preview = prepared ?: takeViewerPreview(pic, width, height)
        if (preview?.canPromote == true) {
            commit(preview.metadata, preview.drawable, preview)
        } else {
            if (prepared == null && preview != null) dropViewerPreview(preview)
            val work = viewerPrefetchWork[path]
            if (work != null && work.width == width && work.height == height) {
                awaitingViewerPreview = path to { ready ->
                    if (ready?.canPromote == true) commit(ready.metadata, ready.drawable, ready)
                    else {
                        ready?.let(::dropViewerPreview)
                        decodeForeground()
                    }
                }
            } else decodeForeground()
        }
    }


    private fun releasePreview(drawable: Drawable?) {
        (drawable as? Animatable)?.stop()
        drawable?.callback = null
        (drawable as? BitmapDrawable)?.bitmap?.let { if (!it.isRecycled) it.recycle() }
    }


    // ══════════════════════════════════════════════════════════════════
    //  BUILD PAGE VIEWS
    // ══════════════════════════════════════════════════════════════════

    private fun buildAlbumsPage(): View {
        page = Page.ALBUMS
        updateSystemUi(false)
        previousPage = Page.ALBUMS
        // Keep two columns at the OWW211's 189dp width, respecting round-screen insets.
        val dimensions = tokens.dimensions
        val column = MiniUi(this, tokens.copy(dimensions = dimensions.copy(pageMargin = dimensions.spaceXs))).page()
        column.addView(ui.header(getString(R.string.albums)).apply {
            contentDescription = getString(R.string.albums_exit_description)
            isFocusable = true
            setOnClickListener { finishAndRemoveTask() }
        }, LinearLayout.LayoutParams(-1, -2))

        val manager = GridLayoutManager(this, 1)
        albumGrid = object : RecyclerView(this) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                // Resolve spans before RecyclerView measures and positions any cards.
                if (View.MeasureSpec.getMode(widthSpec) != View.MeasureSpec.UNSPECIFIED) {
                    val widthPx = View.MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
                    val widthDp = widthPx / resources.displayMetrics.density
                    val config = resources.configuration
                    val columns = MiniLayout.columns(widthDp, config.fontScale, config.isScreenRound)
                    if (manager.spanCount != columns) manager.spanCount = columns
                }
                super.onMeasure(widthSpec, heightSpec)
            }
        }.apply {
            layoutManager = manager
            overScrollMode = View.OVER_SCROLL_NEVER
            itemAnimator = null
            manager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (albumAdapter?.isEmpty == true) manager.spanCount else 1
            }
        }
        albumAdapter = AlbumAdapter().also { albumGrid!!.adapter = it }
        replaceAlbumsGrid()
        column.addView(albumGrid, LinearLayout.LayoutParams(-1, 0, 1f))

        return column
    }

    private fun visibleAlbums(): List<Pair<String, List<Pic>>> {
        val showFolders = homeSelectedFolders()
        return albums.entries
            .filter { it.key in showFolders }
            .map { it.key to it.value }
    }

    private fun replaceAlbumsGrid() {
        albumAdapter?.submitList(visibleAlbums())
    }

    private inner class AlbumAdapter : RecyclerView.Adapter<AlbumAdapter.Holder>() {
        private var items: List<Pair<String, List<Pic>>> = emptyList()
        val isEmpty get() = items.isEmpty()

        inner class Holder(val host: FrameLayout) : RecyclerView.ViewHolder(host)

        fun submitList(next: List<Pair<String, List<Pic>>>) {
            val previous = items
            val oldCount = max(1, previous.size)
            val newCount = max(1, next.size)
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldCount
                override fun getNewListSize(): Int = newCount
                override fun areItemsTheSame(oldPosition: Int, newPosition: Int): Boolean {
                    if (previous.isEmpty() || next.isEmpty()) return previous.isEmpty() && next.isEmpty()
                    return previous[oldPosition].first == next[newPosition].first
                }
                override fun areContentsTheSame(oldPosition: Int, newPosition: Int): Boolean {
                    if (previous.isEmpty() || next.isEmpty()) return true
                    return previous[oldPosition] == next[newPosition]
                }
            })
            items = next
            diff.dispatchUpdatesTo(this)
            if (items.isEmpty()) notifyItemChanged(0)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(FrameLayout(this@MainActivity).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -2)
                val gap = dp(tokens.dimensions.mediaGap)
                setPadding(gap / 2, 0, gap - gap / 2, gap)
            })

        override fun getItemCount(): Int = if (isEmpty) 1 else items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.host.removeAllViews()
            if (isEmpty) {
                val (kind, message) = when {
                    permissionDenied -> MiniStatus.ERROR to R.string.photo_access_required
                    scanning -> MiniStatus.LOADING to R.string.scanning
                    else -> MiniStatus.EMPTY to R.string.no_albums
                }
                holder.host.addView(ui.status(kind, getString(message)), FrameLayout.LayoutParams(-1, -2))
                return
            }
            val (folder, photos) = items[position]
            bindAlbumCard(holder.host, folder, photos)
        }
    }

    private fun buildSettingsPage(): View = buildSettingsPage(activate = true)

    private fun buildSettingsPage(activate: Boolean): View {
        if (activate) page = Page.SETTINGS
        val column = scrollPage(getString(R.string.settings)) { settingsScroll = it }
        column.addView(settingCard(getString(R.string.home_albums), getString(R.string.home_albums_summary)) { showAlbumSelection() })
        column.addView(settingCard(getString(R.string.new_album), getString(R.string.new_album_summary)) { ensureWriteAccess { newAlbum() } })
        column.addView(switchCard(getString(R.string.crown_zoom), prefs.getBoolean("crownZoom", true)) {
            prefs.edit().putBoolean("crownZoom", it).apply()
            crownPages.reset()
        })
        column.addView(crownSensitivityControl())
        column.addView(switchCard(getString(R.string.enable_manga_mode), mangaMode) { prefs.edit().putBoolean("mangaMode", it).apply() })
        column.addView(switchCard(getString(R.string.scan_hidden_files), prefs.getBoolean("hidden", false)) { prefs.edit().putBoolean("hidden", it).apply(); scan() })
        column.addView(themeCard())
        column.addView(settingCard(getString(R.string.rescan), getString(R.string.rescan_summary)) { scan(); toast(getString(R.string.scanning)) })
        column.addView(settingCard(getString(R.string.check_for_updates), getString(R.string.check_for_updates_summary)) { openReleases() })
        return column.page
    }

    private fun buildActionsPage(): View {
        page = Page.ACTIONS
        val actions = mutableListOf(PhotoAction.COPY, PhotoAction.MOVE, PhotoAction.DELETE)
        if (mangaViewer == null) actions += PhotoAction.ROTATE
        if (!isExternal) actions += PhotoAction.SET_COVER
        viewerPics.getOrNull(viewerIndex)?.let { pic ->
            if (photoVisibilityTarget(pic, hide = true) != null) actions += PhotoAction.HIDE
            else if (photoVisibilityTarget(pic, hide = false) != null) actions += PhotoAction.PUBLISH
        }
        return actionButtonsPage(actions.map { action ->
            val style = if (action == PhotoAction.DELETE) MiniButtonStyle.DANGER else MiniButtonStyle.SECONDARY
            DialogAction(action.labelRes, style) { runAction(action) }
        })
    }

    private fun actionButtonsPage(actions: List<DialogAction>): View {
        val column = ui.page().apply { gravity = Gravity.CENTER }
        val scroll = pageScroll().also { actionsScroll = it }
        val stack = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(stack, FrameLayout.LayoutParams(-1, -2))
        column.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        actions.forEach { action -> stack.addView(ui.button(getString(action.label), action.style, onClick = action.run).asRow()) }
        return column
    }

    private fun buildAlbumActionsPage(folder: String): View {
        page = Page.ALBUM_ACTIONS
        albumActionFolder = folder
        val source = File(folder)
        val hidden = source.name.startsWith('.')
        val actions = buildList {
            if (albumFolders.canEdit(source)) {
                add(DialogAction(R.string.action_delete, MiniButtonStyle.DANGER) { confirmAlbumDelete(source) })
                add(DialogAction(R.string.album_rename, MiniButtonStyle.SECONDARY) { promptAlbumRename(source) })
                add(DialogAction(if (hidden) R.string.album_publish else R.string.album_hide, MiniButtonStyle.SECONDARY) {
                    val name = if (hidden) source.name.trimStart('.') else ".${source.name}"
                    if (validAlbumFolderName(name)) runAlbumFolderEdit(source, File(source.parentFile, name))
                    else toast(getString(R.string.invalid_album_name))
                })
            }
            if (getCoverPath(folder) != null) {
                add(DialogAction(R.string.album_reset_cover, MiniButtonStyle.SECONDARY) {
                    coverPrefs.edit().remove(folder).apply()
                    albumActionFolder = null
                    showAlbums()
                })
            }
            if (albumFolders.canMoveToPictures(source)) {
                add(DialogAction(R.string.album_move_pictures, MiniButtonStyle.SECONDARY) {
                    runAlbumFolderEdit(source, File(albumFolders.pictures, source.name))
                })
            }
        }
        return actionButtonsPage(actions)
    }

    private fun confirmAlbumDelete(source: File) = showMiniDialog(
        R.string.album_delete_title,
        messageText = getString(R.string.album_delete_message, albumName(source.path)),
        actions = listOf(
            DialogAction(R.string.action_delete, MiniButtonStyle.DANGER) { runAlbumFolderEdit(source, null) },
            DialogAction(R.string.cancel, MiniButtonStyle.SECONDARY),
        ),
    )

    private fun promptAlbumRename(source: File) {
        val input = EditText(this).apply {
            setSingleLine()
            setTextColor(tokens.colors.onSurface)
            backgroundTintList = android.content.res.ColorStateList.valueOf(tokens.colors.accent)
            setText(source.name)
            selectAll()
        }
        showMiniDialog(R.string.album_rename, input = input, actions = listOf(
            DialogAction(R.string.album_rename) {
                val name = input.text.toString().trim()
                when {
                    name == source.name -> Unit
                    !validAlbumFolderName(name) -> toast(getString(R.string.invalid_album_name))
                    else -> runAlbumFolderEdit(source, File(source.parentFile, name))
                }
            },
            DialogAction(R.string.cancel, MiniButtonStyle.SECONDARY),
        ))
    }

    private fun runAlbumFolderEdit(source: File, destination: File?) {
        if (albumEditInProgress || photoVisibilityInProgress) return
        ensureWriteAccess {
            if (albumActionFolder != source.path || page != Page.ALBUM_ACTIONS ||
                albumEditInProgress || photoVisibilityInProgress) return@ensureWriteAccess
            albumEditInProgress = true
            // Serialize folder changes with scans so an older scan cannot replace the new snapshot.
            io.execute {
                val result = albumFolders.change(source, destination)
                runOnUiThread {
                    albumEditInProgress = false
                    if (result == AlbumEditResult.DONE) remapAlbumPreferences(source.path, destination?.path)
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    when (result) {
                        AlbumEditResult.DONE -> {
                            updateEditedAlbumSnapshot(source.path, destination?.path)
                            when (page) {
                                Page.ALBUM_ACTIONS -> if (albumActionFolder == source.path) {
                                    albumActionFolder = null
                                    showAlbums()
                                }
                                Page.ALBUMS -> replaceAlbumsGrid()
                                Page.PICK_ALBUM -> rebuildAlbumPicker()
                                Page.SELECT_ALBUMS -> rebuildAlbumSelection()
                                else -> Unit
                            }
                        }
                        AlbumEditResult.CONFLICT -> toast(getString(R.string.album_exists))
                        AlbumEditResult.FAILED -> {
                            toast(getString(if (destination == null) R.string.album_delete_failed else R.string.album_edit_failed))
                            scan()
                        }
                    }
                }
            }
        }
    }

    private fun updateEditedAlbumSnapshot(source: String, destination: String?) {
        val includeHidden = prefs.getBoolean("hidden", false)
        val snapshot = linkedMapOf<String, MutableList<Pic>>()
        for ((folder, photos) in albums) {
            val newFolder = relocatedAlbumPath(folder, source, destination) ?: continue
            if (!includeHidden && hasHiddenPathComponent(newFolder)) continue
            snapshot[newFolder] = if (newFolder == folder) photos.toMutableList() else photos.mapNotNullTo(mutableListOf()) { photo ->
                val newPath = relocatedAlbumPath(photo.path, source, destination) ?: return@mapNotNullTo null
                photo.copy(path = newPath, folder = newFolder)
            }
        }
        albums.clear()
        albums.putAll(snapshot)
        io.execute { saveCache(snapshot) }
    }

    private fun remapAlbumPreferences(source: String, destination: String?) {
        coverPrefs.edit().apply {
            for ((folder, value) in coverPrefs.all) {
                val newFolder = relocatedAlbumPath(folder, source, destination)
                if (newFolder == folder) continue
                remove(folder)
                val newCover = (value as? String)?.let { relocatedAlbumPath(it, source, destination) }
                if (newFolder != null && newCover != null) putString(newFolder, newCover)
            }
            apply()
        }
        if (prefs.contains(HOME_SEL_KEY)) {
            val old = homeSelectedFolders()
            val updated = old.mapNotNull { relocatedAlbumPath(it, source, destination) }.toSet()
            if (updated != old) prefs.edit().putString(HOME_SEL_KEY, JSONArray(updated.toList()).toString()).apply()
        }
    }

    private var viewerHost: FrameLayout? = null
    private var viewerTransitionGeneration = 0L
    private var viewerTransitionDirection = 0
    private var imageLoadGeneration = 0L
    private var imageLoadFuture: java.util.concurrent.Future<*>? = null
    private var pendingViewerIndex: Int? = null
    private var detailRequestGeneration = 0L
    private var detailRequestFuture: java.util.concurrent.Future<*>? = null
    private val detailRequestHandler = Handler(Looper.getMainLooper())
    private var detailRequestRunnable: Runnable? = null

    private fun buildViewerPage(): View {
        clearViewerPrefetch()
        cancelViewerTransition()
        viewerHost = null
        photoTouchActive = false
        queuedViewerSteps = 0
        lastPageDirection = 1
        crownPages.reset()
        if (mangaMode && !isExternal) return buildMangaViewerPage()
        mangaViewer = null
        page = Page.VIEWER
        updateSystemUi(true)
        val host = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        viewerHost = host
        val photo = newViewerPhoto()
        host.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (viewerHost === host && (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop)) {
                val waiting = awaitingViewerPreview
                awaitingViewerPreview = null
                cancelViewerTransition()
                prefetchViewerNeighbors()
                waiting?.second?.invoke(null)
            }
        }
        viewer = photo
        host.addView(photo, FrameLayout.LayoutParams(-1, -1))
        loadViewerImage(photo, viewerIndex, rotation)
        return host
    }

    private fun bindViewerImage(photo: PhotoView, uri: Uri, metadata: ImageMetadata, drawable: Drawable?, rotationForLoad: Float) {
        val supportsRegionDetail = drawable !is Animatable
        photo.setPlaybackActive(activityResumed)
        photo.setImageSource(metadata.width, metadata.height, metadata.orientation, supportsRegionDetail)
        photo.setDrawable(drawable)
        photo.setPhotoRotation(rotationForLoad)
        photo.onPageDrag = if (isExternal) null else { offset -> trackPhotoDrag(photo, offset) }
        photo.onPageRelease = if (isExternal) null else { step -> finishPhotoDrag(photo, step) }
        photo.onPhotoTouch = if (isExternal) null else { active ->
            photoTouchActive = active
            if (!active) drainViewerSteps()
        }
        photo.onViewportChanged = if (supportsRegionDetail) {
            { request -> requestDetailRegion(photo, uri, request) }
        } else null
        if (supportsRegionDetail) photo.requestDetailUpdate()
    }

    private fun readImageMetadata(uri: Uri): ImageMetadata {
        return try {
            openImageStream(uri)?.use { input ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(input, null, bounds)
                val orientation = try {
                    openImageStream(uri)?.use { stream ->
                        ExifInterface(stream).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                        )
                    } ?: ExifInterface.ORIENTATION_NORMAL
                } catch (_: Exception) { ExifInterface.ORIENTATION_NORMAL }
                ImageMetadata(bounds.outWidth.coerceAtLeast(1), bounds.outHeight.coerceAtLeast(1), orientation)
            } ?: ImageMetadata(1, 1)
        } catch (_: Exception) { ImageMetadata(1, 1) }
    }
    private fun requestDetailRegion(photo: PhotoView, uri: Uri, request: DetailRequest) {
        if (page != Page.VIEWER || pendingViewerIndex != null || photo !== viewer || photo.hasDetailFor(request)) return
        detailRequestGeneration++
        val generation = detailRequestGeneration
        detailRequestRunnable?.let(detailRequestHandler::removeCallbacks)
        detailRequestFuture?.cancel(true)
        val task = Runnable {
            detailRequestFuture = viewerIo.submit {
                val bitmap = decodeRegion(uri, request.sourceRect, request.sample)
                if (bitmap == null) return@submit
                if (isFinishing || isDestroyed) {
                    bitmap.recycle()
                    return@submit
                }
                runOnUiThread {
                    if (generation != detailRequestGeneration || photo !== viewer || isFinishing || isDestroyed) {
                        if (!bitmap.isRecycled) bitmap.recycle()
                        return@runOnUiThread
                    }
                    photo.setDetailBitmap(bitmap, request.sourceRect, request.sample)
                }
            }
        }
        detailRequestRunnable = task
        detailRequestHandler.postDelayed(task, 90L)
    }

    private fun decodeRegion(uri: Uri, requested: Rect, sample: Int): Bitmap? {
        val stream = openImageStream(uri) ?: return null
        var decoder: BitmapRegionDecoder? = null
        return try {
            decoder = BitmapRegionDecoder.newInstance(stream, false)
            val current = decoder ?: return null
            val source = Rect(
                requested.left.coerceIn(0, current.width - 1),
                requested.top.coerceIn(0, current.height - 1),
                requested.right.coerceIn(1, current.width),
                requested.bottom.coerceIn(1, current.height)
            )
            if (source.width() <= 0 || source.height() <= 0) null else {
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sample.coerceAtLeast(1)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                current.decodeRegion(source, options)
            }
        } catch (_: Exception) { null }
        finally {
            try { decoder?.recycle() } catch (_: Exception) {}
            try { stream.close() } catch (_: Exception) {}
        }
    }

    private fun decodeMangaBitmap(pic: Pic, targetWidth: Int): Bitmap? {
        val uri = Uri.fromFile(File(pic.path))
        val metadata = readImageMetadata(uri)
        val orientedSource = orientedSize(metadata.width, metadata.height, metadata.orientation)
        val targetHeight = max(1, (targetWidth.toFloat() * orientedSource.second / orientedSource.first).roundToInt())
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openImageStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val sample = bitmapSampleSize(bounds.outWidth, bounds.outHeight, targetWidth, targetHeight, 2_000_000)
        val raw = decodeSampled(uri, max(1, bounds.outWidth / sample), max(1, bounds.outHeight / sample)) ?: return null
        if (metadata.orientation == ExifInterface.ORIENTATION_NORMAL) return raw
        val orientedBitmap = orientedSize(raw.width, raw.height, metadata.orientation)
        val source = floatArrayOf(
            0f, 0f, raw.width.toFloat(), 0f,
            raw.width.toFloat(), raw.height.toFloat(), 0f, raw.height.toFloat()
        )
        val target = FloatArray(8)
        for (index in 0 until 4) {
            val point = mapRawPointToOriented(
                source[index * 2], source[index * 2 + 1], raw.width.toFloat(), raw.height.toFloat(), metadata.orientation
            )
            target[index * 2] = point.first
            target[index * 2 + 1] = point.second
        }
        val matrix = Matrix()
        if (!matrix.setPolyToPoly(source, 0, target, 0, 4)) return raw
        val result = Bitmap.createBitmap(orientedBitmap.first, orientedBitmap.second, Bitmap.Config.ARGB_8888)
        Canvas(result).drawBitmap(raw, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        raw.recycle()
        return result
    }

    private fun buildMangaViewerPage(): View {
        page = Page.VIEWER
        updateSystemUi(true)
        val host = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val pages = naturalImageOrder(viewerPics)
        viewerPics = pages
        viewerIndex = 0
        viewer = null
        val manga = MangaView(
            this,
            pages,
            viewerIo,
            readMetrics = { pic ->
                val metadata = readImageMetadata(Uri.fromFile(File(pic.path)))
                val oriented = orientedSize(metadata.width, metadata.height, metadata.orientation)
                MangaPageMetrics(oriented.first, oriented.second)
            },
            loadBitmap = { pic, targetWidth -> decodeMangaBitmap(pic, targetWidth) }
        )
        mangaViewer = manga
        manga.onPageChanged = { index ->
            if (index in viewerPics.indices) viewerIndex = index
        }
        host.addView(manga, FrameLayout.LayoutParams(-1, -1))
        return host
    }
    // ══════════════════════════════════════════════════════════════════

    private fun showExternal(uri: Uri) {
        previousPage = Page.ALBUMS
        viewerPics = listOf(Pic(uri.toString(), "", 0L, 0L))
        viewerIndex = 0
        rotation = 0f
        replaceContent(buildViewerPage())
    }

    private fun showViewer(list: List<Pic>, index: Int, from: Page) {
        previousPage = from
        viewerPics = list
        viewerIndex = index
        rotation = 0f
        replaceContent(buildViewerPage())
    }

    private fun showPhotoView() {
        if (page != Page.ACTIONS && page != Page.PICK_ALBUM) previousPage = page
        val building = buildViewerPage()
        replaceContent(building)
    }

    // ══════════════════════════════════════════════════════════════════
    //  ALBUM PICKER (for copy / move)
    // ══════════════════════════════════════════════════════════════════

    private fun showAlbumPicker() {
        scan()
        replaceContent(buildAlbumPickerPage())
    }

    private fun rebuildAlbumPicker() {
        if (page != Page.PICK_ALBUM) return
        replaceContent(buildAlbumPickerPage())
    }

    private fun rebuildAlbumSelection() {
        if (page != Page.SELECT_ALBUMS) return
        val y = selectScroll?.scrollY ?: 0
        replaceContent(buildAlbumSelectionPage())
        selectScroll?.let { scroll -> scroll.post { scroll.scrollTo(0, y) } }
    }

    private fun buildAlbumPickerPage(): View {
        page = Page.PICK_ALBUM
        val currentFolder = viewerPics.getOrNull(viewerIndex)?.folder
        val column = scrollPage(getString(R.string.choose_destination_album)) { pickerScroll = it }
        val destinations = albums.filterKeys { pendingFileOp != PhotoAction.MOVE || it != currentFolder }
        if (destinations.isEmpty()) {
            column.addView(ui.status(MiniStatus.EMPTY, getString(R.string.no_destination_albums)).asRow())
        } else {
            destinations.forEach { (folder, photos) -> column.addView(pickerAlbumRow(folder, photos)) }
        }
        return column.page
    }

    private fun pickerAlbumRow(folder: String, photos: List<Pic>): View {
        val size = dp(36)
        return FrameLayout(this).apply {
            val row = ui.row(albumName(folder)) { executeFileOp(folder) }.apply {
                setPaddingRelative(paddingStart + size + dp(tokens.dimensions.spaceSm), paddingTop, paddingEnd, paddingBottom)
            }
            addView(row, FrameLayout.LayoutParams(-1, -2))
            val thumbnail = ImageView(this@MainActivity).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(tokens.colors.outline)
            }
            addView(thumbnail, FrameLayout.LayoutParams(size, size, Gravity.START or Gravity.CENTER_VERTICAL).apply {
                marginStart = dp(tokens.dimensions.spaceMd)
            })
            loadCover(coverPath(folder, photos)) { thumbnail.setImageDrawable(it) }
        }.asRow()
    }

    private fun executeFileOp(targetFolder: String) {
        val op = pendingFileOp ?: return
        val pic = viewerPics.getOrNull(viewerIndex) ?: return
        pendingFileOp = null
        val srcPath = pic.path

        fileIo.execute {
            val (result, errorDetails) = try {
                val srcUri = Uri.parse(srcPath)
                val srcName = if (srcUri.scheme == "content") {
                    val cursor = contentResolver.query(srcUri, arrayOf("_display_name"), null, null, null)
                    cursor?.use { if (it.moveToFirst()) it.getString(0) ?: "image.jpg" else "image.jpg" }
                        ?: srcUri.lastPathSegment ?: "image.jpg"
                } else if (srcUri.scheme == "file") File(srcUri.path!!).name else File(srcPath).name

                check(op == PhotoAction.COPY || op == PhotoAction.MOVE)
                if (!mediaStoreCopy(targetFolder, srcPath, srcName)) {
                    throw IOException(getString(R.string.file_write_failed))
                }
                when {
                    op == PhotoAction.COPY -> FileOpResult.COPIED
                    mediaStoreDelete(srcPath) -> FileOpResult.MOVED
                    else -> FileOpResult.SOURCE_DELETE_FAILED
                } to null
            } catch (e: Exception) {
                FileOpResult.FAILED to e.localizedMessage
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val albumName = File(targetFolder).name.ifBlank { getString(R.string.storage) }
                when (result) {
                    FileOpResult.COPIED -> {
                        toast(getString(R.string.copied_to_album, albumName))
                        scan()
                        showPhotoView()
                    }
                    FileOpResult.MOVED -> {
                        toast(getString(R.string.moved_to_album, albumName))
                        if (isExternal) finish() else { scan(); showAlbums() }
                    }
                    FileOpResult.SOURCE_DELETE_FAILED -> {
                        toast(getString(R.string.move_source_delete_failed))
                        scan()
                        showPhotoView()
                    }
                    FileOpResult.FAILED -> {
                        val message = if (op == PhotoAction.COPY) R.string.copy_failed else R.string.move_failed
                        toast(getString(message, errorDetails ?: getString(R.string.unknown_error)))
                        showPhotoView()
                    }
                }
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════
    //  MediaStore helpers  (bypasses ColorOS UID file isolation)
    // ══════════════════════════════════════════════════════════════════

    private fun pathToRelative(p: String): String? {
        val base = Environment.getExternalStorageDirectory().absolutePath + "/"
        return if (p.startsWith(base)) p.removePrefix(base) else null
    }

    private fun fileToMediaUri(path: String): Uri? {
        try {
            // Try 1: DATA column (deprecated but still available on most devices)
            try {
                val projection = arrayOf(MediaStore.Images.Media._ID)
                val cursor = contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection, MediaStore.Images.Media.DATA + "=?", arrayOf(path), null)
                cursor?.use {
                    if (it.moveToFirst())
                        return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0))
                }
            } catch (_: Exception) {}

            // Try 2: DISPLAY_NAME + RELATIVE_PATH
            val relativePath = pathToRelative(path)?.let {
                val slash = it.lastIndexOf('/')
                if (slash >= 0) Pair(it.substring(0, slash), it.substring(slash + 1))
                else null
            }
            if (relativePath != null) {
                val (dir, name) = relativePath
                try {
                    val projection = arrayOf(MediaStore.Images.Media._ID)
                    val sel = "${MediaStore.Images.Media.DISPLAY_NAME}=? AND ${MediaStore.Images.Media.RELATIVE_PATH}=?"
                    val cursor = contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        projection, sel, arrayOf(name, if (dir.isBlank()) "" else "$dir/"), null)
                    cursor?.use {
                        if (it.moveToFirst())
                            return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0))
                    }
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        return null
    }

    private fun mimeFromName(name: String) = when {
        name.endsWith(".jpg", true) || name.endsWith(".jpeg", true) -> "image/jpeg"
        name.endsWith(".png", true) -> "image/png"
        name.endsWith(".webp", true) -> "image/webp"
        name.endsWith(".gif", true) -> "image/gif"
        else -> "image/jpeg"
    }

    private fun mediaStoreCopy(albumFolder: String, srcPath: String, fileName: String): Boolean {
        val relativeFolder = relativeFolderPath(
            Environment.getExternalStorageDirectory(), File(albumFolder)
        ) ?: return false
        val expectedLength = sourceLength(srcPath)
        val source = openSourceStream(srcPath) ?: return false
        if (Build.VERSION.SDK_INT >= 29) {
            var inserted: Uri? = null
            try {
                val safeName = uniqueMediaStoreName(relativeFolder, fileName)
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeFromName(safeName))
                    put(MediaStore.Images.Media.RELATIVE_PATH, relativeFolder)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                inserted = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException(getString(R.string.destination_create_image_failed))
                val output = contentResolver.openOutputStream(inserted, "w")
                    ?: throw IOException(getString(R.string.destination_open_image_failed))
                val copied = source.use { input -> output.use { input.copyTo(it, 64 * 1024) } }
                if (copied <= 0L || (expectedLength != null && copied != expectedLength))
                    throw IOException(getString(R.string.destination_size_mismatch))
                val committed = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                if (contentResolver.update(inserted, committed, null, null) <= 0)
                    throw IOException(getString(R.string.destination_commit_failed))
                return true
            } catch (_: Exception) {
                try { inserted?.let { contentResolver.delete(it, null, null) } } catch (_: Exception) {}
                try { source.close() } catch (_: Exception) {}
                return false
            }
        }

        var tempFile: File? = null
        return try {
            val dir = File(albumFolder)
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException(getString(R.string.destination_create_album_failed))
            val destination = resolveDestName(dir, fileName)
            val temp = File(dir, ".${destination.name}.${System.nanoTime()}.tmp")
            tempFile = temp
            val copied = source.use { input ->
                java.io.FileOutputStream(temp).use { output ->
                    val count = input.copyTo(output, 64 * 1024)
                    output.fd.sync()
                    count
                }
            }
            if (copied <= 0L || temp.length() != copied ||
                (expectedLength != null && copied != expectedLength) || !temp.renameTo(destination))
                throw IOException(getString(R.string.destination_write_failed))
            true
        } catch (_: Exception) {
            try { tempFile?.delete() } catch (_: Exception) {}
            try { source.close() } catch (_: Exception) {}
            false
        }
    }

    private fun sourceLength(source: String): Long? = try {
        val uri = Uri.parse(source)
        if (uri.scheme == "content") {
            val cursor = contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            val length = cursor?.use {
                val index = it.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && it.moveToFirst()) it.getLong(index) else -1L
            } ?: -1L
            length.takeIf { it >= 0L }
        } else {
            val path = if (uri.scheme == "file") uri.path!! else source
            File(path).takeIf { it.isFile }?.length()
        }
    } catch (_: Exception) { null }

    private fun openSourceStream(source: String) = try {
        val uri = Uri.parse(source)
        when (uri.scheme) {
            "file" -> File(uri.path!!).inputStream()
            null -> File(source).inputStream()
            else -> contentResolver.openInputStream(uri)
        }
    } catch (_: Exception) { null }

    private fun uniqueMediaStoreName(relativeFolder: String, requested: String): String =
        uniqueFileName(requested) { candidate ->
            try {
                val cursor = contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Images.Media._ID),
                    "${MediaStore.Images.Media.DISPLAY_NAME}=? AND ${MediaStore.Images.Media.RELATIVE_PATH}=?",
                    arrayOf(candidate, relativeFolder), null
                )
                cursor?.use { it.moveToFirst() } ?: false
            } catch (_: Exception) { false }
        }

    private fun resolveDestName(dir: File, name: String): File =
        File(dir, uniqueFileName(name) { File(dir, it).exists() })

    private fun contentUriToMediaId(contentUri: String): Long? {
        // content://media/external/images/media/123 → 123
        try {
            val last = Uri.parse(contentUri).lastPathSegment
            return last?.toLongOrNull()
        } catch (_: Exception) { return null }
    }

    /** Delete via MediaStore content URI (bypasses ColorOS UID isolation). */
    private fun mediaStoreDelete(path: String): Boolean {
        // 1) fileToMediaUri → contentResolver.delete (finds by DATA or DISPLAY_NAME+RELATIVE_PATH)
        val mediaUri = fileToMediaUri(path)
        if (mediaUri != null) {
            try { if (contentResolver.delete(mediaUri, null, null) > 0) return true } catch (_: Exception) {}
        }
        // 2) If the path itself is a content:// URI, try deleting it directly
        if (path.startsWith("content:")) {
            val parsed = Uri.parse(path)
            // 2a) content://media/external/images/media/N → rebuild proper URI
            if (parsed.authority == "media") {
                contentUriToMediaId(path)?.let { id ->
                    try {
                        val msUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                        if (contentResolver.delete(msUri, null, null) > 0) return true
                    } catch (_: Exception) {}
                }
            }
            // 2b) DocumentsContract content URIs
            try {
                if (DocumentsContract.isDocumentUri(this, parsed)) {
                    val deleteUri = DocumentsContract.buildDocumentUri(parsed.authority, DocumentsContract.getDocumentId(parsed))
                    if (contentResolver.delete(deleteUri, null, null) > 0) return true
                }
            } catch (_: Exception) {}
            // 2c) Try taking write permission then direct delete
            try {
                if (contentResolver.delete(parsed, null, null) > 0) return true
            } catch (_: Exception) {}
        }
        val parsed = Uri.parse(path)
        val filePath = if (parsed.scheme == "file") parsed.path ?: return false
            else if (parsed.scheme == null) path else return false
        if (filePath != path) {
            val fileUri = fileToMediaUri(filePath)
            if (fileUri != null) {
                try { if (contentResolver.delete(fileUri, null, null) > 0) return true } catch (_: Exception) {}
            }
        }
        return try {
            val file = File(filePath)
            file.isFile && file.delete()
        } catch (_: Exception) { false }
    }

    // ══════════════════════════════════════════════════════════════════
    //  HOME ALBUM SELECTION
    // ══════════════════════════════════════════════════════════════════

    private val HOME_SEL_KEY = "home_sel"

    /** Folders to show on home page (JSON in prefs). */
    private fun homeSelectedFolders(): Set<String> {
        val all = prefs.all
        val raw = try { all[HOME_SEL_KEY] as? String } catch (_: Exception) { null }
        if (raw != null) {
            try {
                val arr = JSONArray(raw)
                return (0 until arr.length()).map { arr.getString(it) }.toSet()
            } catch (_: Exception) {}
        }
        // Migrate old StringSet or return all
        return try {
            (all[HOME_SEL_KEY] as? Set<*>)?.filterIsInstance<String>()?.toSet() ?: albums.keys
        } catch (_: Exception) { albums.keys }
    }

    private fun showAlbumSelection() {
        replaceContent(buildAlbumSelectionPage())
    }

    private fun buildAlbumSelectionPage(): View {
        page = Page.SELECT_ALBUMS
        val currentSel = homeSelectedFolders().toMutableSet()
        val column = scrollPage(getString(R.string.choose_home_albums)) { selectScroll = it }
        if (albums.isEmpty()) column.addView(ui.status(MiniStatus.EMPTY, getString(R.string.no_albums)).asRow())
        for (folder in albums.keys) {
            column.addView(ui.switchRow(albumName(folder), folder in currentSel) { checked ->
                if (checked) currentSel.add(folder) else currentSel.remove(folder)
                prefs.edit().putString(HOME_SEL_KEY, JSONArray(currentSel.toList()).toString()).apply()
                replaceAlbumsGrid()
            }.asRow())
        }
        return column.page
    }

    private fun setAsCover() {
        val pic = viewerPics.getOrNull(viewerIndex) ?: return
        val folder = pic.folder
        coverPrefs.edit().putString(folder, pic.path).apply()
        toast(getString(R.string.cover_set))
    }

    private fun getCoverPath(folder: String): String? = coverPrefs.getString(folder, null)

    // ══════════════════════════════════════════════════════════════════
    //  currentUri()
    // ══════════════════════════════════════════════════════════════════

    private fun currentUri(): Uri {
        val path = viewerPics[viewerIndex].path
        val parsed = Uri.parse(path)
        return if (parsed.scheme != null) parsed else Uri.fromFile(File(path))
    }

    // ══════════════════════════════════════════════════════════════════
    //  ACTIONS
    // ══════════════════════════════════════════════════════════════════

    private fun runAction(action: PhotoAction) {
        if (photoVisibilityInProgress) return
        when (action) {
            PhotoAction.ROTATE -> { rotation = (rotation + 90f) % 360f; showPhotoView() }
            PhotoAction.DELETE -> ensureWriteAccess { confirmDelete() }
            PhotoAction.COPY, PhotoAction.MOVE -> {
                pendingFileOp = action
                ensureWriteAccess { showAlbumPicker() }
            }
            PhotoAction.SET_COVER -> setAsCover()
            PhotoAction.HIDE, PhotoAction.PUBLISH -> runPhotoVisibilityChange(hide = action == PhotoAction.HIDE)
        }
    }

    private val photoVisibilityFiles by lazy { PhotoVisibilityFiles(Environment.getExternalStorageDirectory()) }
    private var photoVisibilityInProgress = false

    private fun photoVisibilityTarget(pic: Pic, hide: Boolean): PhotoVisibilityFiles.Target? {
        val path = if (isExternal) {
            val source = Uri.parse(pic.path)
            if (source.scheme != "file" || !source.authority.isNullOrEmpty()) return null
            source.path ?: return null
        } else pic.path
        return photoVisibilityFiles.target(path, hide)
    }

    private fun runPhotoVisibilityChange(hide: Boolean) {
        val list = viewerPics
        val index = viewerIndex
        val pic = list.getOrNull(index) ?: return
        val target = photoVisibilityTarget(pic, hide) ?: return
        val actionView = stableRoot.getChildAt(0) ?: return
        val openedIntent = intent
        fun stillAtTarget(): Boolean = !isFinishing && !isDestroyed && page == Page.ACTIONS &&
            stableRoot.getChildAt(0) === actionView && viewerPics === list && viewerIndex == index &&
            viewerPics.getOrNull(index) === pic && intent === openedIntent

        ensureWriteAccess {
            if (!stillAtTarget() || photoVisibilityInProgress || albumEditInProgress) return@ensureWriteAccess
            photoVisibilityInProgress = true
            // Serialize the rename with filesystem scans; validate again if a scan delayed it.
            io.execute {
                val canChange = java.util.concurrent.FutureTask<Boolean> { stillAtTarget() && hasWriteAccess() }
                runOnUiThread(canChange)
                val result = if (runCatching { canChange.get() }.getOrDefault(false))
                    photoVisibilityFiles.change(target) else null
                runOnUiThread {
                    photoVisibilityInProgress = false
                    if (isFinishing || isDestroyed || result == null) return@runOnUiThread
                    when (result.result) {
                        PhotoVisibilityResult.DONE -> result.photo?.let { updated ->
                            val oldPath = File(updated.folder, target.source.name).path
                            updatePhotoVisibilitySnapshot(oldPath, updated, result.keepEmptyAlbum)
                            reconcilePhotoVisibilityViewer(oldPath, updated, openedIntent, stillAtTarget())
                            toast(getString(if (hide) R.string.photo_hidden else R.string.photo_published))
                        }
                        PhotoVisibilityResult.CONFLICT -> toast(getString(R.string.photo_visibility_conflict))
                        PhotoVisibilityResult.FAILED -> toast(getString(R.string.photo_visibility_failed))
                    }
                }
                result?.photo?.let { updated ->
                    runCatching {
                        android.media.MediaScannerConnection.scanFile(
                            applicationContext, arrayOf(File(updated.folder, target.source.name).path, updated.path), null, null,
                        )
                    }
                }
            }
        }
    }

    private fun updatePhotoVisibilitySnapshot(oldPath: String, updated: Pic, keepEmptyAlbum: Boolean) {
        coverPrefs.edit().apply {
            for ((folder, cover) in coverPrefs.all) {
                if (cover == oldPath) putString(folder, updated.path)
            }
            apply()
        }
        synchronized(coverCache) {
            coverCache.remove(oldPath)
            coverCache.remove(updated.path)
        }
        val includeHidden = prefs.getBoolean("hidden", false)
        val visibleAlbum = includeHidden || !hasHiddenPathComponent(updated.folder)
        val photos = albums[updated.folder].orEmpty().filterNotTo(mutableListOf()) {
            it.path == oldPath || it.path == updated.path
        }
        if (visibleAlbum && (includeHidden || !hasHiddenPathComponent(updated.path))) photos += updated
        photos.sortWith(compareByDescending<Pic> { it.modified }.thenBy { it.path })
        if (visibleAlbum && (photos.isNotEmpty() || keepEmptyAlbum)) {
            albums[updated.folder] = photos
        } else {
            albums.remove(updated.folder)
        }
        val snapshot = albums.mapValues { (_, items) -> items.toList() }
        io.execute { saveCache(snapshot) }
        when (page) {
            Page.ALBUMS -> replaceAlbumsGrid()
            Page.PICK_ALBUM -> rebuildAlbumPicker()
            Page.SELECT_ALBUMS -> rebuildAlbumSelection()
            else -> Unit
        }
    }

    private fun reconcilePhotoVisibilityViewer(oldPath: String, updated: Pic, openedIntent: Intent, returnFromActions: Boolean) {
        if (isExternal) {
            if (intent === openedIntent && (page == Page.ACTIONS || page == Page.VIEWER)) {
                val uri = Uri.fromFile(File(updated.path))
                intent = Intent(openedIntent).setDataAndType(uri, openedIntent.type)
                showExternal(uri)
            }
            return
        }
        val editedIndex = viewerPics.indexOfFirst { it.path == oldPath }
        if (editedIndex < 0) return
        val visible = prefs.getBoolean("hidden", false) || !hasHiddenPathComponent(updated.path)
        val selected = viewerIndex == editedIndex
        viewerPics = viewerPics.toMutableList().apply {
            if (visible) this[editedIndex] = updated else removeAt(editedIndex)
        }
        val nextIndex = when {
            visible -> viewerIndex
            selected -> photoIndexAfterRemoval(editedIndex, viewerPics.size)
            viewerIndex > editedIndex -> viewerIndex - 1
            else -> viewerIndex
        }
        viewerIndex = nextIndex ?: 0
        if (!visible && selected) rotation = 0f
        if (page == Page.VIEWER || page == Page.ACTIONS) {
            when {
                mangaViewer != null || nextIndex == null -> showAlbums()
                returnFromActions -> showPhotoView()
                page == Page.VIEWER && selected -> replaceContent(buildViewerPage())
                page == Page.ACTIONS && selected -> replaceContent(buildActionsPage())
            }
        }
    }

    private fun confirmDelete() {
        ui.confirm(
            getString(R.string.delete_photo_title), getString(R.string.delete_photo_message),
            getString(R.string.action_delete), getString(R.string.cancel), destructive = true,
        ) {
            val p = viewerPics[viewerIndex].path
            fileIo.execute {
                val ok = mediaStoreDelete(p)
                if (isFinishing || isDestroyed) return@execute
                runOnUiThread {
                    if (ok) {
                        toast(getString(R.string.photo_deleted))
                        if (isExternal) finish() else { scan(); showAlbums() }
                    } else toast(getString(R.string.photo_delete_failed))
                }
            }
        }.show()
    }

    // ══════════════════════════════════════════════════════════════════
    //  CROWN  (sensitivity halved: dp(7) → dp(3))
    // ══════════════════════════════════════════════════════════════════

    private val crownPages = CrownPageAccumulator(threshold = CROWN_PHOTO_PAGE_THRESHOLD)
    private var crownScrollRemainder = 0f



    @SuppressLint("InlinedApi")
    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL) return super.dispatchGenericMotionEvent(e)
        var raw = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (raw == 0f) raw = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (raw == 0f) raw = e.getAxisValue(MotionEvent.AXIS_HSCROLL)
        val delta = scaleCrownDelta(raw, crownSensitivity)
        if (delta == 0f) return true
        if (page == Page.VIEWER) {
            val manga = mangaViewer
            if (manga != null) {
                if (prefs.getBoolean("crownZoom", true)) manga.zoomBy(-delta * CROWN_ZOOM_FACTOR)
                else manga.scrollByDistance(-delta * dp(3f))
            } else if (prefs.getBoolean("crownZoom", true)) {
                viewer?.zoomBy(-delta * CROWN_ZOOM_FACTOR)
            } else if (!isExternal && !photoTouchActive) {
                val steps = crownPages.consume(delta, e.eventTime)
                if (!photoTouchActive && steps != 0) requestImageStep(steps)
            }
        } else {
            val pixels = -delta * dp(3f) + crownScrollRemainder
            val step = pixels.toInt()
            crownScrollRemainder = pixels - step
            when (page) {
                Page.ALBUMS -> albumGrid?.scrollBy(0, step)
                Page.SETTINGS -> settingsScroll?.scrollBy(0, step)
                Page.ACTIONS, Page.ALBUM_ACTIONS -> actionsScroll?.scrollBy(0, step)
                Page.PICK_ALBUM -> pickerScroll?.scrollBy(0, step)
                Page.SELECT_ALBUMS -> selectScroll?.scrollBy(0, step)
                else -> Unit
            }
        }
        // Non-standard OPPO REL_WHEEL events must not reach incompatible rotary handlers.
        return true
    }

    // ══════════════════════════════════════════════════════════════════
    //  UI BUILDERS
    // ══════════════════════════════════════════════════════════════════

    private fun albumName(folder: String): String = File(folder).name.ifBlank { getString(R.string.storage) }

    private fun coverPath(folder: String, photos: List<Pic>): String? =
        getCoverPath(folder)?.takeIf { saved ->
            (prefs.getBoolean("hidden", false) || !hasHiddenPathComponent(saved)) &&
                photos.any { it.path == saved } && File(saved).isFile
        } ?: photos.firstOrNull()?.path

    private fun bindAlbumCard(host: FrameLayout, folder: String, photos: List<Pic>) {
        val card = ui.mediaCard().apply { tag = folder }
        val title = albumName(folder)
        val open = {
            if (photos.isNotEmpty()) showViewer(photos, 0, Page.ALBUMS)
            else toast(getString(R.string.empty_album))
        }
        val longPress = View.OnLongClickListener {
            if (page != Page.ALBUMS || animating || albumEditInProgress) return@OnLongClickListener true
            replaceContent(buildAlbumActionsPage(folder))
            true
        }
        fun bind(image: Drawable) {
            card.bind(title, image, open)
            card.setOnLongClickListener(longPress)
        }
        bind(ColorDrawable(tokens.colors.outline))
        host.addView(card, FrameLayout.LayoutParams(-1, -2))
        loadCover(coverPath(folder, photos)) { image ->
            // The holder may have been rebound while decoding was queued.
            if (card.parent === host) bind(image)
        }
    }

    private fun loadCover(path: String?, show: (Drawable) -> Unit) {
        if (path == null) return
        val cached = synchronized(coverCache) { coverCache[path] }
        if (cached != null) {
            show(BitmapDrawable(resources, cached))
            return
        }
        coverIo.execute {
            val bitmap = decodeSampled(path, 180, 180) ?: return@execute
            synchronized(coverCache) { coverCache[path] = bitmap }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) show(BitmapDrawable(resources, bitmap))
            }
        }
    }

    private data class ScrollPage(val page: LinearLayout, val rows: LinearLayout) {
        fun addView(view: View) = rows.addView(view)
    }

    private fun pageScroll() = ScrollView(this).apply { overScrollMode = View.OVER_SCROLL_NEVER }

    private fun scrollPage(title: String, bindScroll: (ScrollView) -> Unit): ScrollPage {
        val page = ui.page()
        val scroll = pageScroll()
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rows.addView(ui.header(title), LinearLayout.LayoutParams(-1, -2))
        scroll.addView(rows, FrameLayout.LayoutParams(-1, -2))
        page.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        bindScroll(scroll)
        return ScrollPage(page, rows)
    }

    private fun <T : View> T.asRow(): T = apply {
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(tokens.dimensions.spaceXs) }
    }

    private fun settingCard(title: String, subtitle: String, action: () -> Unit): View =
        ui.row(title, subtitle, onClick = action).asRow()

    private fun switchCard(title: String, checked: Boolean, change: (Boolean) -> Unit): View =
        ui.switchRow(title, checked, change).asRow()

    private fun crownSensitivityControl(): View = ui.seekRow(
        getString(R.string.crown_sensitivity), 0..19,
        ((crownSensitivity - MIN_CROWN_SENSITIVITY) * 10f).roundToInt().coerceIn(0, 19),
        valueText = { getString(R.string.crown_sensitivity_percent, (it + 1) * 10) },
    ) { step ->
        prefs.edit().putFloat("crownSensitivity", (step + 1) / 10f).apply()
        crownPages.reset()
        crownScrollRemainder = 0f
    }.asRow()

    private fun themeCard(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@MainActivity).apply {
            text = getString(R.string.appearance)
            textSize = tokens.dimensions.captionSp.toFloat()
            setTextColor(tokens.colors.muted)
            setPaddingRelative(dp(tokens.dimensions.spaceMd), dp(tokens.dimensions.spaceSm), 0, dp(tokens.dimensions.spaceXs))
        })
        addView(ui.radioGroup(listOf(getString(R.string.theme_dark), getString(R.string.theme_light)), if (dark) 0 else 1) { index ->
            val nextDark = index == 0
            if (dark != nextDark) { prefs.edit().putBoolean("dark", nextDark).apply(); recreate() }
        })
    }.asRow()

    private data class DialogAction(
        val label: Int,
        val style: MiniButtonStyle = MiniButtonStyle.PRIMARY,
        val run: () -> Unit = {},
    )

    private fun showMiniDialog(
        title: Int,
        message: Int? = null,
        input: EditText? = null,
        actions: List<DialogAction>,
        messageText: CharSequence? = null,
        onCancel: () -> Unit = {},
    ) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val padding = dp(tokens.dimensions.spaceMd)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(tokens.colors.surface)
                cornerRadius = dp(tokens.dimensions.radius).toFloat()
            }
            addView(TextView(this@MainActivity).apply {
                text = getString(title)
                textSize = tokens.dimensions.titleSp.toFloat()
                setTextColor(tokens.colors.onSurface)
                setTypeface(typeface, Typeface.BOLD)
                if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }.asRow())
            (messageText ?: message?.let { getString(it) })?.let { description ->
                addView(TextView(this@MainActivity).apply {
                    text = description
                    textSize = tokens.dimensions.bodySp.toFloat()
                    setTextColor(tokens.colors.onSurface)
                }.asRow())
            }
            input?.let { addView(it.asRow()) }
            actions.forEach { action ->
                addView(ui.button(getString(action.label), action.style) {
                    dialog.dismiss()
                    action.run()
                }.asRow())
            }
        }
        dialog.setContentView(pageScroll().apply { addView(panel, FrameLayout.LayoutParams(-1, -2)) })
        dialog.setTitle(title)
        dialog.setOnCancelListener { onCancel() }
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()
    }

    private fun openReleases() {
        try {
            startActivity(releasesIntent())
        } catch (_: ActivityNotFoundException) {
            toast(getString(R.string.updates_no_handler))
        } catch (_: SecurityException) {
            toast(getString(R.string.updates_no_handler))
        }
    }

    private fun newAlbum() {
        val input = EditText(this).apply {
            hint = getString(R.string.album_name)
            setSingleLine()
            setTextColor(tokens.colors.onSurface)
            setHintTextColor(tokens.colors.muted)
            backgroundTintList = android.content.res.ColorStateList.valueOf(tokens.colors.accent)
        }
        showMiniDialog(R.string.new_album, input = input, actions = listOf(
            DialogAction(R.string.create) {
                val name = input.text.toString().trim()
                if (name.isBlank() || name.contains(Regex("[\\\\/:*?\"<>|]")))
                    return@DialogAction toast(getString(R.string.invalid_album_name))
                val dir = File("/storage/emulated/0/Pictures", name)
                if (!dir.mkdirs())
                    return@DialogAction toast(if (dir.exists()) getString(R.string.album_exists) else getString(R.string.album_create_failed))
                try {
                    resources.openRawResource(R.raw.minipic_gallery_signature).use { ins ->
                        File(dir, SIGNATURE).outputStream().use { ins.copyTo(it) }
                    }
                } catch (_: Exception) {}
                scan()
            },
            DialogAction(R.string.cancel, MiniButtonStyle.SECONDARY),
        ))
    }
    private fun decodeDrawable(uri: Uri, maxWidth: Int, maxHeight: Int, orientation: Int): Drawable? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            val source = if (uri.scheme == "file")
                ImageDecoder.createSource(File(uri.path!!))
            else ImageDecoder.createSource(contentResolver, uri)
            ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                val target = fittedPreviewSize(info.size.width, info.size.height, maxWidth, maxHeight)
                if (target.first != info.size.width || target.second != info.size.height) {
                    decoder.setTargetSize(target.first, target.second)
                }
                decoder.isMutableRequired = false
            }
        } else {
            decodeLegacyPreview(uri, maxWidth, maxHeight, orientation)
        }
    } catch (_: Exception) { null }

    private fun decodeLegacyPreview(uri: Uri, width: Int, height: Int, orientation: Int): Drawable? {
        val bitmap = decodeSampled(uri, width, height) ?: return null
        if (orientation == ExifInterface.ORIENTATION_NORMAL) return BitmapDrawable(resources, bitmap)
        val oriented = orientedSize(bitmap.width, bitmap.height, orientation)
        val sourcePoints = floatArrayOf(
            0f, 0f, bitmap.width.toFloat(), 0f,
            bitmap.width.toFloat(), bitmap.height.toFloat(), 0f, bitmap.height.toFloat()
        )
        val rawCorners = sourcePoints.copyOf()
        val targetPoints = FloatArray(8)
        for (i in 0 until 4) {
            val point = mapRawPointToOriented(
                rawCorners[i * 2], rawCorners[i * 2 + 1], bitmap.width.toFloat(), bitmap.height.toFloat(), orientation
            )
            targetPoints[i * 2] = point.first
            targetPoints[i * 2 + 1] = point.second
        }
        val transform = Matrix()
        if (!transform.setPolyToPoly(sourcePoints, 0, targetPoints, 0, 4))
            return BitmapDrawable(resources, bitmap)
        val output = Bitmap.createBitmap(oriented.first, oriented.second, Bitmap.Config.ARGB_8888)
        Canvas(output).drawBitmap(bitmap, transform, Paint(Paint.FILTER_BITMAP_FLAG))
        bitmap.recycle()
        return BitmapDrawable(resources, output)
    }

    private fun openImageStream(uri: Uri) = try {
        if (uri.scheme == "file") {
            val path = uri.path
            if (path == null) null else {
                val file = File(path)
                if (!file.isFile || !file.canRead()) null else file.inputStream()
            }
        } else {
            contentResolver.openInputStream(uri)
        }
    } catch (_: Exception) { null }

    private fun decodeSampled(uri: Uri, width: Int, height: Int): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openImageStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null else {
            val targetScale = minOf(
                width.toFloat() / bounds.outWidth,
                height.toFloat() / bounds.outHeight
            )
            var sample = 1
            while (1f / (sample * 2) >= targetScale) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            openImageStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }
    } catch (_: Throwable) { null }

    private fun decodeSampled(path: String, width: Int, height: Int): Bitmap? =
        decodeSampled(Uri.fromFile(File(path)), width, height)

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
    private fun dp(v: Float) = v * resources.displayMetrics.density

    override fun onDestroy() {
        super.onDestroy()
        cancelViewerLoads()
        clearViewerPrefetch()
        viewerPrefetchIo.shutdownNow()
        stableRoot.removeCallbacks(settingsWarmup)
        cachedSettingsPage = null
        cachedAlbumsPage = null
        crownPages.reset()
        viewer?.setPlaybackActive(false)
        io.shutdownNow()
        fileIo.shutdownNow()
        coverIo.shutdownNow()
        viewerIo.shutdownNow()
        imageIo.shutdownNow()
        synchronized(coverCache) { coverCache.clear() }
    }
}

// ══════════════════════════════════════════════════════════════════════
//  GESTURE FRAME LAYOUT  —  edge-swipe detection
// ══════════════════════════════════════════════════════════════════════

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

// ══════════════════════════════════════════════════════════════════════
//  PHOTO VIEW
// ══════════════════════════════════════════════════════════════════════

class PhotoView(context: Context) : View(context) {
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
    private var doubleTapZooming = false
    private var doubleTapAnchorX = 0f
    private var doubleTapAnchorY = 0f
    private var lastDoubleTapY = 0f
    private var pinchFocusX = 0f
    private var pinchFocusY = 0f
    private var detailToken = 0L
    private var photoAngle = 0
    private val verticalSwipe = PhotoSwipe(ViewConfiguration.get(context).scaledTouchSlop.toFloat())
    private var swipeAllowed = false
    private val detailMatrix = Matrix()
    private val detailPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var detailMatrixValid = false

    var onPageDrag: ((Float) -> Unit)? = null
    var onPageRelease: ((Int) -> Unit)? = null
    var onPhotoTouch: ((Boolean) -> Unit)? = null
    var pageEntryBias = 0f
        set(value) {
            if (field == value) return
            field = value
            postInvalidateOnAnimation()
        }
    var onViewportChanged: ((DetailRequest) -> Unit)? = null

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
                        applyScale(userScale * exp(logScale), doubleTapAnchorX, doubleTapAnchorY)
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
                userScale * detector.scaleFactor,
                pinchFocusX,
                pinchFocusY,
                detector.focusX,
                detector.focusY
            )
            pinchFocusX = detector.focusX
            pinchFocusY = detector.focusY
            return true
        }
    })

    fun setPhotoRotation(degrees: Float) {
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
        detailBitmap?.let { if (!it.isRecycled) it.recycle() }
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

    fun zoomBy(delta: Float) {
        val targetScale = (userScale * exp(delta * .055f)).coerceIn(.1f, 20f)
        applyScale(targetScale, width / 2f, height / 2f)
    }

    private fun applyScale(
        targetScale: Float,
        anchorX: Float,
        anchorY: Float,
        targetX: Float = anchorX,
        targetY: Float = anchorY
    ) {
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
            (centerY + overscanHeight / 2f).roundToInt().coerceIn(1, sourceHeight)
        )
        if (displayRect.width <= 0 || displayRect.height <= 0) return
        val rawRectModel = orientedRectToRaw(displayRect, rawWidth, rawHeight, sourceOrientation)
        val rawRect = Rect(
            rawRectModel.left.coerceIn(0, rawWidth - 1),
            rawRectModel.top.coerceIn(0, rawHeight - 1),
            rawRectModel.right.coerceIn(1, rawWidth),
            rawRectModel.bottom.coerceIn(1, rawHeight)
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
            bitmap.width.toFloat(), bitmap.height.toFloat(), 0f, bitmap.height.toFloat()
        )
        val rawPoints = floatArrayOf(
            detailSource.left.toFloat(), detailSource.top.toFloat(),
            detailSource.right.toFloat(), detailSource.top.toFloat(),
            detailSource.right.toFloat(), detailSource.bottom.toFloat(),
            detailSource.left.toFloat(), detailSource.bottom.toFloat()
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
        gestureDetector.onTouchEvent(event)
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.rawX
                lastY = event.rawY
                verticalSwipe.reset()
                onPhotoTouch?.invoke(true)
                swipeAllowed = !doubleTapZooming && event.pointerCount == 1 && onPageRelease != null
                dragging = userScale > 1f && !doubleTapZooming
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                doubleTapZooming = false
                dragging = false
                cancelPhotoSwipe()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                doubleTapZooming = false
                val remaining = if (event.actionIndex == 0) 1 else 0
                lastX = event.getX(remaining) + event.rawX - event.x
                lastY = event.getY(remaining) + event.rawY - event.y
                dragging = userScale > 1f
            }
            MotionEvent.ACTION_MOVE -> movePhoto(event)
            MotionEvent.ACTION_UP -> {
                if (swipeAllowed) {
                    movePhoto(event)
                    val threshold = PHOTO_PAGE_SWIPE_THRESHOLD_DP * resources.displayMetrics.density
                    onPageRelease?.invoke(verticalSwipe.step(threshold))
                }
                swipeAllowed = false
                verticalSwipe.reset()
                dragging = false
                onPhotoTouch?.invoke(false)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                doubleTapZooming = false
                cancelPhotoSwipe()
                onPhotoTouch?.invoke(false)
            }
        }
        return true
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
        if (doubleTapZooming || scaleDetector.isInProgress || event.pointerCount != 1) {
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
        animate().cancel()
        (drawable as? Animatable)?.stop()
        drawable?.let { unscheduleDrawable(it) }
        drawable?.callback = null
        drawable = null
        onViewportChanged = null
        clearDetailBitmap()
        super.onDetachedFromWindow()
    }
}
