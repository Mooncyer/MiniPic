package mini.pic

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.provider.Settings
import android.text.TextUtils
import android.util.LruCache
import android.view.*
import android.widget.*
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import mini.ui.CrownDispatcher
import mini.ui.CrownMode
import mini.ui.MiniAction
import mini.ui.MiniBackDispatcher
import mini.ui.MiniButtonStyle
import mini.ui.MiniConfirmStyle
import mini.ui.MiniDialogHost
import mini.ui.MiniDialogSwipe
import mini.ui.MiniHaptics
import mini.ui.MiniHomeExit
import mini.ui.MiniLayout
import mini.ui.MiniMotionSwitchRow
import mini.ui.MiniPageScaffold
import mini.ui.MiniScrollState
import mini.ui.MiniStatus
import mini.ui.MiniSwipeBackCallbacks
import mini.ui.MiniSwipeBackLayout
import mini.ui.MiniThemeHelper
import mini.ui.MiniThemeMode
import mini.ui.MiniTokens
import mini.ui.MiniTransitions
import mini.ui.MiniUi
import mini.ui.MiniWindowBars
import java.io.File
import java.io.IOException
import org.json.JSONArray
import java.util.concurrent.Executors
import kotlin.math.*

private const val SIGNATURE = GALLERY_SIGNATURE
internal const val DOUBLE_TAP_ZOOM_RATE = 0.005f
private const val COVER_CACHE_MAX_BYTES = 4 * 1024 * 1024
private const val HOME_SEL_KEY = "home_sel"
private const val PINNED_ALBUMS_KEY = "pinned_albums"
private const val ALBUM_SORT_KEY = "albumSort"
private const val PHOTO_SORT_KEY = "photoSort"
private const val THEME_MODE_KEY = "themeMode"

private const val STATE_PAGE = "state_page"
private const val STATE_PREV_PAGE = "state_prev_page"
private const val STATE_SELECT_ALBUMS_FROM = "state_select_albums_from"
private const val STATE_VIEWER_FOLDER = "state_viewer_folder"
private const val STATE_VIEWER_PATH = "state_viewer_path"
private const val STATE_VIEWER_INDEX = "state_viewer_index"
private const val STATE_ROTATION = "state_rotation"
private const val STATE_ALBUM_ACTION_FOLDER = "state_album_action_folder"
private const val STATE_PENDING_OP = "state_pending_op"
private const val STATE_SETTINGS_SCROLL = "state_settings_scroll"

enum class Page {
    ALBUMS,
    SETTINGS,
    SETTINGS_APPEARANCE,
    SETTINGS_CROWN,
    SETTINGS_LANGUAGE,
    SETTINGS_GALLERY,
    SETTINGS_STORAGE,
    ABOUT,
    VIEWER,
    ACTIONS,
    ALBUM_ACTIONS,
    PICK_ALBUM,
    SELECT_ALBUMS,
}

class MainActivity : Activity() {
    private enum class PhotoAction(val labelRes: Int) {
        COPY(R.string.action_copy), MOVE(R.string.action_move), RENAME(R.string.action_rename),
        DELETE(R.string.action_delete), ROTATE(R.string.action_rotate), SET_COVER(R.string.action_set_cover),
        HIDE(R.string.photo_hide), PUBLISH(R.string.photo_publish)
    }

    private enum class FileOpResult { COPIED, MOVED, SOURCE_DELETE_FAILED, FAILED }

    // ── stable page container ──────────────────────────────────────────
    private lateinit var stableRoot: MiniSwipeBackLayout
    private val dialogHost = MiniDialogHost { syncCrownTarget() }
    private val backDispatcher by lazy {
        MiniBackDispatcher(
            activity = this,
            onBackInvoked = { onBackPressed() },
        )
    }
    private var pendingDeletePic: Pic? = null
    private val deleteConsentRequestCode = 44

    private val storageRoot: File by lazy { Environment.getExternalStorageDirectory() }
    private val mediaOps by lazy { MediaOperations(this, storageRoot) }
    private val galleryCache by lazy { GalleryCache(filesDir, storageRoot) }
    private val decoderHelper by lazy {
        ImageDecoderHelper(
            resources = resources,
            openImageStream = mediaOps::openImageStream,
            contentResolver = contentResolver,
            onMemoryPressure = { coverCache.evictAll() },
        )
    }

    private val io = Executors.newSingleThreadExecutor()
    private val fileIo get() = AppExecutors.fileIo
    private val coverIo = Executors.newFixedThreadPool(2)
    private val viewerIo = Executors.newSingleThreadExecutor()
    private val parallelDecodeThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    private val imageIo = java.util.concurrent.ThreadPoolExecutor(
        parallelDecodeThreads, parallelDecodeThreads, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>()
    )
    private val coverCache = object : LruCache<String, Bitmap>(COVER_CACHE_MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    private val albums = linkedMapOf<String, MutableList<Pic>>()
    private var page = Page.ALBUMS
        set(value) {
            if (field != value) {
                if (field == Page.VIEWER) {
                    saveCurrentMangaProgress()
                    photoTouchActive = false
                    queuedViewerSteps = 0
                    cancelViewerTransition()
                    if (value != Page.ACTIONS && value != Page.PICK_ALBUM) {
                        clearViewerPrefetch()
                    }
                }
                cancelViewerLoads(abortInFlight = true)
                crownPages.reset()
                viewer?.onViewportChanged = null
                crownDispatcher.target = null
            }
            field = value
            syncBackCallback()
        }
    private var previousPage = Page.ALBUMS
    private var selectAlbumsFrom = Page.SETTINGS
    private var albumGrid: RecyclerView? = null
    private var albumAdapter: AlbumAdapter? = null
    private var settingsScroll: ScrollView? = null
    private var actionsScroll: ScrollView? = null
    private var pickerScroll: ScrollView? = null
    private var selectScroll: ScrollView? = null
    private var viewer: PhotoView? = null
    private var mangaViewer: MangaView? = null
    private var viewerUri: Uri? = null
    private var viewerSupportsDetail = false
    private var viewerPics = listOf<Pic>()
    private var viewerIndex = 0
    private var rotation = 0f
    private var scanning = false
    private var animating = false
    private var pendingFileOp: PhotoAction? = null
    private val albumFolders by lazy { AlbumFolders(storageRoot) }
    private val photoVisibilityFiles by lazy { PhotoVisibilityFiles(storageRoot) }
    private var albumActionFolder: String? = null
    private var albumEditInProgress = false
    private var photoVisibilityInProgress = false
    private var photoFileOpInProgress = false
    private val coverPrefs by lazy { getSharedPreferences("covers", MODE_PRIVATE) }
    private val mangaProgressPrefs by lazy { getSharedPreferences("manga_progress", MODE_PRIVATE) }
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val isExternal get() = intent?.action == Intent.ACTION_VIEW && intent?.data != null
    private val mangaMode get() = prefs.getBoolean("mangaMode", false)
    private val motionEnabled get() = prefs.getBoolean("motionEnabled", true)
    private val homeSwipePreview get() = prefs.getBoolean("homeSwipePreview", true)
    private val crownMode: CrownMode
        get() = when (prefs.getString("crownMode", "standard")?.lowercase()) {
            "vertical_wheel", "oppo" -> CrownMode.VERTICAL_WHEEL
            "rotary_encoder" -> CrownMode.ROTARY_ENCODER
            else -> CrownMode.STANDARD
        }
    private val languageTag: String get() = prefs.getString("language", "system") ?: "system"
    private val crownSensitivity get() = validCrownSensitivity(
        prefs.getFloat("crownSensitivity", DEFAULT_CROWN_SENSITIVITY)
    )
    private val themeMode: MiniThemeMode
        get() = MiniThemeMode.fromPref(prefs.getString(THEME_MODE_KEY, MiniThemeMode.DARK.prefValue), MiniThemeMode.DARK)
    private val dark: Boolean
        get() = MiniThemeHelper.resolveDark(themeMode, resources.configuration)
    private val tokens get() = if (dark) MiniTokens.Dark else MiniTokens.Light
    private val widgetContext: Context by lazy { MiniThemeHelper.wrapWidgetContext(this, dark) }
    private val ui by lazy { MiniUi(widgetContext, tokens) }
    private val bg get() = tokens.colors.background
    private var cachedAlbumsPage: View? = null
    private var cachedSettingsPage: View? = null
    private var cachedViewerPage: View? = null
    private var cachedActionsPage: View? = null
    private var cachedActionsScaffold: MiniPageScaffold? = null
    private var cachedActionsTitleView: TextView? = null
    private var cachedActionsSignature: List<PhotoAction>? = null
    private var albumsSelectionDirty = false
    private var selectBody: LinearLayout? = null
    private var selectRows = linkedMapOf<String, MiniMotionSwitchRow>()
    private var selectEmptyView: View? = null
    private var pickerBody: LinearLayout? = null
    private var pickerRows = linkedMapOf<String, View>()
    private var pickerEmptyView: View? = null
    private var actionsBody: LinearLayout? = null
    private val settingsWarmup = Runnable { prewarmSettingsPage() }
    private val actionsWarmup = Runnable { prewarmActionsPage() }
    private var pendingActionsPopulate: Runnable? = null
    private var edgeUnderlayView: View? = null
    private var edgeUnderlayPage: Page? = null
    private var edgeUnderlayFromCache = false
    private var edgeUnderlayForward = false
    private var pendingRestoreState: PendingRestore? = null

    private data class PendingRestore(
        val page: Page,
        val previousPage: Page,
        val selectAlbumsFrom: Page,
        val viewerFolder: String?,
        val viewerPath: String?,
        val viewerIndex: Int,
        val rotation: Float,
        val albumActionFolder: String?,
        val pendingFileOp: PhotoAction?,
        val settingsScrollY: Int,
    )

    private fun scheduleSettingsWarmup() {
        if (!isExternal && cachedSettingsPage == null && !isFinishing && !isDestroyed) {
            stableRoot.removeCallbacks(settingsWarmup)
            stableRoot.postDelayed(settingsWarmup, 500L)
        }
    }

    private fun prewarmSettingsPage() {
        if (page != Page.ALBUMS || cachedSettingsPage != null || isFinishing || isDestroyed) return
        cachedSettingsPage = buildSettingsPage(activate = false)
    }

    private fun settingsPage(activate: Boolean = true): View {
        val cached = cachedSettingsPage
        if (cached != null) {
            if (activate) page = Page.SETTINGS
            MiniTransitions.cancelAndReset(cached)
            if (activate) syncCrownTarget()
            return cached
        }
        return buildSettingsPage(activate = activate).also { cachedSettingsPage = it }
    }

    private fun scheduleActionsWarmup() {
        if (cachedActionsPage == null && !isFinishing && !isDestroyed) {
            stableRoot.removeCallbacks(actionsWarmup)
            stableRoot.postDelayed(actionsWarmup, 300L)
        }
    }

    private fun prewarmActionsPage() {
        if (page != Page.VIEWER || cachedActionsPage != null || isFinishing || isDestroyed) return
        actionsPage(activate = false, deferButtonsIfCold = false)
    }

    private fun discardActionsCache() {
        stableRoot.removeCallbacks(actionsWarmup)
        pendingActionsPopulate?.let { callback ->
            cachedActionsPage?.removeCallbacks(callback)
            pendingActionsPopulate = null
        }
        cachedActionsPage = null
        cachedActionsScaffold = null
        cachedActionsTitleView = null
        cachedActionsSignature = null
    }

    private fun flushPendingActionsPopulate() {
        val pending = pendingActionsPopulate ?: return
        cachedActionsPage?.removeCallbacks(pending)
        pendingActionsPopulate = null
        pending.run()
    }

    private fun actionsPage(activate: Boolean = true, deferButtonsIfCold: Boolean = false): View {
        val cached = cachedActionsPage
        val scaffold = cachedActionsScaffold
        if (cached != null && scaffold != null) {
            if (!deferButtonsIfCold) flushPendingActionsPopulate()
            cachedActionsTitleView?.text = currentPhotoTitle()
            if (pendingActionsPopulate == null) {
                val types = photoActionTypes()
                if (cachedActionsSignature != types) populateActionsBody(scaffold.body, types)
            }
            actionsScroll = scaffold.scroll
            actionsBody = scaffold.body
            scaffold.scroll.scrollTo(0, 0)
            if (activate) page = Page.ACTIONS
            MiniTransitions.cancelAndReset(cached)
            if (activate) syncCrownTarget()
            return cached
        }
        if (activate) page = Page.ACTIONS
        val built = ui.actionPage(
            actions = emptyList(),
            title = currentPhotoTitle(),
            leadingAction = backButton(),
        )
        cachedActionsPage = built.page
        cachedActionsScaffold = built
        cachedActionsTitleView = (built.header as? ViewGroup)?.getChildAt(1) as? TextView
        cachedActionsSignature = null
        actionsScroll = built.scroll
        actionsBody = built.body
        if (deferButtonsIfCold) {
            val populate = Runnable {
                if (cachedActionsScaffold === built && !isFinishing && !isDestroyed) {
                    cachedActionsTitleView?.text = currentPhotoTitle()
                    populateActionsBody(built.body, photoActionTypes())
                    pendingActionsPopulate = null
                }
            }
            pendingActionsPopulate = populate
            built.page.postOnAnimation(populate)
        } else {
            populateActionsBody(built.body, photoActionTypes())
        }
        if (activate) syncCrownTarget()
        return built.page
    }

    private fun dismissActiveDialog() {
        dialogHost.dismiss()
    }

    private fun syncApplicationNightMode(mode: MiniThemeMode) {
        if (Build.VERSION.SDK_INT >= 31) {
            val manager = getSystemService(UiModeManager::class.java)
            val nightMode = when (mode) {
                MiniThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
                MiniThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                MiniThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
            }
            runCatching { manager?.setApplicationNightMode(nightMode) }
        }
    }

    private fun syncBackCallback() {
        val shouldHandle = page != Page.ALBUMS && !(page == Page.VIEWER && isExternal)
        backDispatcher.sync(shouldHandle)
    }

    private fun unregisterBackCallback() {
        backDispatcher.unregister()
    }

    override fun attachBaseContext(newBase: Context) {
        val sp = newBase.getSharedPreferences("settings", MODE_PRIVATE)
        super.attachBaseContext(MiniThemeHelper.wrapLocaleContext(newBase, sp.getString("language", "system")))
    }

    // ══════════════════════════════════════════════════════════════════
    //  LIFECYCLE
    // ══════════════════════════════════════════════════════════════════

    override fun onCreate(state: Bundle?) {
        val initialTheme = themeMode
        when (initialTheme) {
            MiniThemeMode.DARK -> setTheme(R.style.AppThemeDark)
            MiniThemeMode.LIGHT -> setTheme(R.style.AppThemeLight)
            MiniThemeMode.SYSTEM -> Unit
        }
        syncApplicationNightMode(initialTheme)
        super.onCreate(state)

        stableRoot = MiniSwipeBackLayout(this, tokens).apply {
            setBackgroundColor(Color.TRANSPARENT)
            fullScreenSwipeEnabled = true
            hapticFeedbackEnabledOnCommit = true
            isFocusableInTouchMode = true
            requestFocus()
            callbacks = object : MiniSwipeBackCallbacks {
                override fun beforeTouchDown() = prepareViewerForTouch()

                override fun canSwipeBack(): Boolean = !animating && backTargetPage() != null

                override fun resolveBackPreview(): View? {
                    val target = backTargetPage() ?: return null
                    val (view, fromCache) = obtainBackPreviewView(target) ?: return null
                    edgeUnderlayView = view
                    edgeUnderlayPage = target
                    edgeUnderlayFromCache = fromCache
                    edgeUnderlayForward = false
                    return view
                }

                override fun onSwipeBackCommitted(dragOffsetX: Float, previewView: View?) {
                    animating = true
                    if (!popCurrentPage(dragOffsetX)) {
                        animateSlideOutToRight(dragOffsetX) {
                            onBackPressed()
                            animating = false
                        }
                    }
                }

                override fun canSwipeToHome(): Boolean =
                    !animating && backTargetPage() == null && homeSwipePreview &&
                        (page == Page.ALBUMS || (page == Page.VIEWER && isExternal))

                override fun onSwipeToHomeCommitted(dragOffsetX: Float) {
                    MiniHomeExit.finishWithoutTransition(this@MainActivity, removeTask = true)
                }

                override fun canSwipeForward(): Boolean = !animating && (page == Page.ALBUMS || page == Page.VIEWER)

                override fun resolveForwardPreview(): View? {
                    val target = forwardTargetPage() ?: return null
                    val (view, fromCache) = obtainForwardPreviewView(target) ?: return null
                    edgeUnderlayView = view
                    edgeUnderlayPage = target
                    edgeUnderlayFromCache = fromCache
                    edgeUnderlayForward = true
                    return view
                }

                override fun onSwipeForwardCommitted(dragOffsetX: Float, previewView: View?, outgoingView: View?) {
                    val expectedTarget = forwardTargetPage()
                    val reusedForward = if (edgeUnderlayForward && edgeUnderlayView != null && edgeUnderlayPage == expectedTarget) {
                        val v = edgeUnderlayView!!
                        edgeUnderlayView = null
                        edgeUnderlayPage = null
                        edgeUnderlayFromCache = false
                        edgeUnderlayForward = false
                        v
                    } else {
                        clearEdgeUnderlay(returnToCache = true)
                        null
                    }
                    animating = true
                    val activeTop = (outgoingView?.takeIf { it !== reusedForward })
                        ?: stableRoot.findTopContentView(excluding = reusedForward)
                    when (page) {
                        Page.ALBUMS -> animateSlideToSettings(outgoingView = activeTop, preattachedView = reusedForward)
                        Page.VIEWER -> animateSlideToActions(outgoingView = activeTop, preattachedView = reusedForward)
                        else -> {
                            animating = false
                            if (reusedForward != null && expectedTarget != null) restoreCacheView(expectedTarget, reusedForward)
                        }
                    }
                }

                override fun onSwipeCancelled() {
                    clearEdgeUnderlay(returnToCache = true)
                }

                override fun isControlProtected(view: View, rawX: Float, rawY: Float): Boolean = when (view) {
                    is MangaView -> !view.isAtRightEdge()
                    is PhotoView -> !view.isAtRightEdge()
                    else -> false
                }
            }
        }
        setContentView(stableRoot)
        applySystemBars(fullscreen = false)
        galleryCache.cleanupOrphanedTemp()

        if (isExternal) {
            showExternal(intent.data!!)
            syncBackCallback()
            return
        }

        val restored = state?.let(::readPendingRestore)
        if (restored != null) {
            applyRestoredState(restored)
        } else {
            showAlbums()
            scheduleSettingsWarmup()
        }
        syncBackCallback()
        loadCache()
        ensurePermissionAndScan()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        saveCurrentMangaProgress()
        outState.putString(STATE_PAGE, page.name)
        outState.putString(STATE_PREV_PAGE, previousPage.name)
        outState.putString(STATE_SELECT_ALBUMS_FROM, selectAlbumsFrom.name)
        outState.putInt(STATE_VIEWER_INDEX, viewerIndex)
        val currentPic = viewerPics.getOrNull(viewerIndex)
        if (currentPic != null && !isExternal) {
            outState.putString(STATE_VIEWER_FOLDER, currentPic.folder)
            outState.putString(STATE_VIEWER_PATH, currentPic.path)
        }
        outState.putFloat(STATE_ROTATION, rotation)
        albumActionFolder?.let { outState.putString(STATE_ALBUM_ACTION_FOLDER, it) }
        pendingFileOp?.let { outState.putString(STATE_PENDING_OP, it.name) }
        settingsScroll?.scrollY?.let { outState.putInt(STATE_SETTINGS_SCROLL, it) }
        super.onSaveInstanceState(outState)
    }

    private fun readPendingRestore(state: Bundle): PendingRestore? {
        val restoredPage = state.getString(STATE_PAGE)?.let { name ->
            Page.values().firstOrNull { it.name == name }
        } ?: return null
        val restoredPrev = state.getString(STATE_PREV_PAGE)?.let { name ->
            Page.values().firstOrNull { it.name == name }
        } ?: Page.ALBUMS
        val restoredSelectFrom = state.getString(STATE_SELECT_ALBUMS_FROM)?.let { name ->
            Page.values().firstOrNull { it.name == name }
        }?.takeIf { it == Page.ALBUMS || it == Page.SETTINGS } ?: Page.SETTINGS
        val restoredOp = state.getString(STATE_PENDING_OP)?.let { name ->
            PhotoAction.values().firstOrNull { it.name == name }
        }
        return PendingRestore(
            page = restoredPage,
            previousPage = restoredPrev,
            selectAlbumsFrom = restoredSelectFrom,
            viewerFolder = state.getString(STATE_VIEWER_FOLDER),
            viewerPath = state.getString(STATE_VIEWER_PATH),
            viewerIndex = state.getInt(STATE_VIEWER_INDEX, 0),
            rotation = state.getFloat(STATE_ROTATION, 0f),
            albumActionFolder = state.getString(STATE_ALBUM_ACTION_FOLDER),
            pendingFileOp = restoredOp,
            settingsScrollY = state.getInt(STATE_SETTINGS_SCROLL, 0),
        )
    }

    private fun applyRestoredState(restored: PendingRestore) {
        previousPage = restored.previousPage
        selectAlbumsFrom = restored.selectAlbumsFrom
        rotation = restored.rotation
        pendingFileOp = restored.pendingFileOp
        albumActionFolder = restored.albumActionFolder
        when (restored.page) {
            Page.SETTINGS -> {
                applySystemBars(false)
                replaceContent(settingsPage())
                val scrollY = restored.settingsScrollY
                settingsScroll?.let { scroll ->
                    MiniScrollState.restore(scroll, scrollY) { page == Page.SETTINGS }
                }
            }
            Page.SETTINGS_APPEARANCE, Page.SETTINGS_CROWN, Page.SETTINGS_LANGUAGE,
            Page.SETTINGS_GALLERY, Page.SETTINGS_STORAGE, Page.ABOUT -> {
                applySystemBars(false)
                replaceContent(settingsPage())
            }
            Page.SELECT_ALBUMS -> {
                applySystemBars(false)
                replaceContent(buildAlbumSelectionPage())
            }
            Page.ALBUM_ACTIONS -> {
                val folder = restored.albumActionFolder
                if (folder != null) {
                    applySystemBars(false)
                    replaceContent(buildAlbumActionsPage(folder))
                } else showAlbums()
            }
            Page.VIEWER, Page.ACTIONS, Page.PICK_ALBUM -> {
                pendingRestoreState = restored
                showAlbums()
            }
            Page.ALBUMS -> {
                showAlbums()
                scheduleSettingsWarmup()
            }
        }
    }

    private fun maybeCompletePendingRestore() {
        val pending = pendingRestoreState ?: return
        if (isExternal || page != Page.ALBUMS) {
            pendingRestoreState = null
            return
        }
        val folder = pending.viewerFolder ?: run {
            pendingRestoreState = null
            return
        }
        val photos = albums[folder] ?: return
        if (photos.isEmpty()) {
            pendingRestoreState = null
            return
        }
        pendingRestoreState = null
        val index = pending.viewerPath?.let { path -> photos.indexOfFirst { it.path == path } }
            ?.takeIf { it >= 0 }
            ?: pending.viewerIndex.coerceIn(photos.indices)
        previousPage = pending.previousPage
        viewerPics = photos
        viewerIndex = index
        rotation = pending.rotation
        when (pending.page) {
            Page.ACTIONS -> replaceContent(buildActionsPage())
            Page.PICK_ALBUM -> {
                pendingFileOp = pending.pendingFileOp
                if (pendingFileOp != null) replaceContent(buildAlbumPickerPage())
                else replaceContent(buildViewerPage())
            }
            else -> replaceContent(buildViewerPage())
        }
    }

    override fun onNewIntent(newIntent: Intent?) {
        super.onNewIntent(newIntent)
        if (newIntent == null) return
        dismissActiveDialog()
        pendingFileOp = null
        albumActionFolder = null
        pendingRestoreState = null
        clearEdgeUnderlay(returnToCache = false)
        discardViewerCache()
        discardActionsCache()
        stableRoot.removeCallbacks(settingsWarmup)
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

    private fun hasLimitedVisualMediaAccess(): Boolean =
        Build.VERSION.SDK_INT >= 34 &&
            checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED

    private fun hasGalleryReadAccess(): Boolean =
        (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) ||
            checkSelfPermission(readImagesPermission()) == PackageManager.PERMISSION_GRANTED ||
            hasLimitedVisualMediaAccess()

    private fun ensurePermissionAndScan() {
        if (hasGalleryReadAccess()) {
            scan()
            return
        }
        val permissions = if (Build.VERSION.SDK_INT >= 34) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        } else {
            arrayOf(readImagesPermission())
        }
        showMiniDialog(
            title = R.string.gallery_permission_title,
            message = R.string.gallery_permission_message,
            actions = listOf(
                MiniAction(getString(R.string.browse_only), MiniButtonStyle.PRIMARY) {
                    requestPermissions(permissions, 9)
                },
                MiniAction(getString(R.string.not_now), MiniButtonStyle.SECONDARY, onClick = ::showPermissionHint),
            ),
            onCancel = ::showPermissionHint,
        )
    }

    private fun showPermissionHint() {
        permissionDenied = true
        if (page == Page.ALBUMS && albums.isEmpty()) albumAdapter?.refreshEmptyStatusIfChanged()
        toast(getString(R.string.gallery_permission_denied))
    }

    private var activityResumed = false

    override fun onResume() {
        super.onResume()
        activityResumed = true
        viewer?.setPlaybackActive(true)
        if (page == Page.VIEWER && !isExternal && mangaViewer == null &&
            viewer?.hasImage() == false && viewerIndex in viewerPics.indices
        ) {
            val activePath = viewerPics[viewerIndex].path
            if (activePath !in parallelDecodes && activePath !in awaitingViewerPreviews) {
                loadViewerImage(viewer!!, viewerIndex, rotation)
            }
        }
        prefetchViewerNeighbors()
        syncCrownTarget()
        if (permissionSettingsRequested) {
            permissionSettingsRequested = false
            val hadWriteRequest = pendingWriteAction != null
            if ((Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) || hasGalleryReadAccess()) {
                permissionDenied = false
                scan()
                val canExecuteWrite = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
                if (canExecuteWrite) {
                    pendingWriteAction?.also { pendingWriteAction = null; it() }
                } else {
                    pendingWriteAction = null
                    if (hadWriteRequest) toast(getString(R.string.write_permission_denied))
                }
            } else {
                pendingWriteAction = null
                if (hadWriteRequest) toast(getString(R.string.write_permission_denied))
                else showPermissionHint()
            }
        }
    }

    override fun onPause() {
        activityResumed = false
        crownDispatcher.target = null
        stableRoot.removeCallbacks(settingsWarmup)
        stableRoot.removeCallbacks(actionsWarmup)
        detailRequestRunnable?.let(detailRequestHandler::removeCallbacks)
        detailRequestRunnable = null
        if (page == Page.VIEWER) {
            saveCurrentMangaProgress()
            photoTouchActive = false
            queuedViewerSteps = 0
            crownPages.reset()
            cancelViewerLoads(abortInFlight = true)
            cancelViewerTransition()
            clearViewerPrefetch()
        }
        viewer?.setPlaybackActive(false)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        stableRoot.cancelActiveDrag()
        if (page != Page.VIEWER && page != Page.ACTIONS && page != Page.PICK_ALBUM) {
            clearViewerPrefetch()
        }
        viewer?.clearDetailBitmap()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN || level >= TRIM_MEMORY_RUNNING_LOW) {
            coverCache.evictAll()
            mangaViewer?.trimMemory(keepVisibleOnly = page == Page.VIEWER)
            if (page != Page.ALBUMS) cachedAlbumsPage = null
            if (page != Page.SETTINGS) cachedSettingsPage = null
            if (page != Page.ACTIONS && page != Page.PICK_ALBUM) cachedActionsPage = null
            if (page != Page.VIEWER && page != Page.ACTIONS && page != Page.PICK_ALBUM) clearViewerPrefetch()
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == deleteConsentRequestCode) {
            val targetPic = pendingDeletePic
            pendingDeletePic = null
            photoFileOpInProgress = false
            if (resultCode == RESULT_OK && targetPic != null) {
                val keepEmptyAlbum = targetPic.folder.isNotEmpty() && File(targetPic.folder, SIGNATURE).exists()
                toast(getString(R.string.photo_deleted))
                if (isExternal) {
                    MiniHomeExit.finishWithoutTransition(this, removeTask = true)
                } else {
                    reconcileRemovedPhotoInViewer(
                        removedPath = targetPic.path,
                        removedFolder = targetPic.folder,
                        keepEmptySourceAlbum = keepEmptyAlbum,
                    )
                }
            } else if (resultCode != RESULT_OK) {
                toast(getString(R.string.photo_delete_failed))
            }
        }
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, g: IntArray) {
        super.onRequestPermissionsResult(code, p, g)
        if (code == 9 && hasGalleryReadAccess()) {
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
            val cmd = getString(R.string.storage_permission_adb_cmd)
            val dialog = ui.dialog(
                title = getString(R.string.file_permission_title),
                message = getString(R.string.file_permission_message),
                actions = listOf(
                    MiniAction(getString(R.string.open_settings), MiniButtonStyle.PRIMARY) { requestAllFilesAccess() },
                    MiniAction(getString(R.string.copy_command), MiniButtonStyle.SECONDARY) {
                        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.file_permission_title), cmd))
                        toast(getString(R.string.copied))
                        pendingWriteAction = null
                    },
                    MiniAction(getString(R.string.cancel), MiniButtonStyle.SECONDARY) { pendingWriteAction = null },
                ),
                style = MiniConfirmStyle.CARD,
            ).apply {
                setOnCancelListener { pendingWriteAction = null }
            }
            MiniDialogSwipe.attach(dialog, tokens)
            dialogHost.show(dialog)
        } else {
            pendingWriteAction = onGranted
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 10)
        }
    }

    private fun galleryScanner(includeHidden: Boolean): GalleryScanner? {
        if (Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()) {
            return GalleryScanner(storageRoot, includeHidden)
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
        if (scanning || albumEditInProgress || photoVisibilityInProgress || photoFileOpInProgress || isFinishing || isDestroyed) return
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
            galleryCache.save(found)
            runOnUiThread {
                scanning = false
                if (isFinishing || isDestroyed) return@runOnUiThread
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
                else albumAdapter?.refreshEmptyStatusIfChanged()
                when (page) {
                    Page.PICK_ALBUM -> rebuildAlbumPicker()
                    Page.SELECT_ALBUMS -> rebuildAlbumSelection()
                    Page.ALBUMS -> maybeCompletePendingRestore()
                    else -> Unit
                }
            }
        }
    }

    private fun scanMediaStoreImages(includeHidden: Boolean): LinkedHashMap<String, MutableList<Pic>> {
        val all = mutableListOf<Pic>()
        val projection = buildList {
            add(MediaStore.Images.Media._ID)
            add(MediaStore.Images.Media.DATA)
            if (Build.VERSION.SDK_INT >= 29) add(MediaStore.Images.Media.RELATIVE_PATH)
            add(MediaStore.Images.Media.DISPLAY_NAME)
            add(MediaStore.Images.Media.DATE_MODIFIED)
            add(MediaStore.Images.Media.SIZE)
            add(MediaStore.Images.Media.MIME_TYPE)
        }.toTypedArray()
        val cursor = try {
            contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection, null, null, "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
            )
        } catch (_: Exception) { null } ?: return linkedMapOf()
        cursor.use {
            val idIndex = it.getColumnIndex(MediaStore.Images.Media._ID)
            val dataIndex = it.getColumnIndex(MediaStore.Images.Media.DATA)
            val relativeIndex = if (Build.VERSION.SDK_INT >= 29) {
                it.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            } else -1
            val nameIndex = it.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
            val modifiedIndex = it.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
            val sizeIndex = it.getColumnIndex(MediaStore.Images.Media.SIZE)
            val mimeIndex = it.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
            while (it.moveToNext()) {
                val id = if (idIndex >= 0) it.getLong(idIndex) else -1L
                val name = if (nameIndex >= 0) it.getString(nameIndex) ?: continue else continue
                if (!includeHidden && name.startsWith(".")) continue
                val mime = if (mimeIndex >= 0) it.getString(mimeIndex) ?: "" else ""
                val rawPath = if (dataIndex >= 0) it.getString(dataIndex) else null
                val uriFallback = if (id > 0L) {
                    ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id).toString()
                } else null
                val usablePath = when {
                    !rawPath.isNullOrBlank() && File(rawPath).canRead() -> rawPath
                    uriFallback != null -> uriFallback
                    !rawPath.isNullOrBlank() -> rawPath
                    else -> continue
                }
                if (!isSupportedImageName(name) && (rawPath == null || !isSupportedImageName(File(rawPath).name))) continue
                if (mime.isNotEmpty() && !mime.startsWith("image/")) continue
                val folder = when {
                    relativeIndex >= 0 -> {
                        val relative = it.getString(relativeIndex).orEmpty().trimEnd('/')
                        File(storageRoot, relative).absolutePath
                    }
                    rawPath != null -> File(rawPath).parentFile?.absolutePath ?: continue
                    else -> File(storageRoot, "Pictures").absolutePath
                }
                val modifiedSeconds = if (modifiedIndex >= 0) it.getLong(modifiedIndex) else 0L
                val size = if (sizeIndex >= 0) it.getLong(sizeIndex) else (rawPath?.let { p -> File(p).length() } ?: 0L)
                all += Pic(usablePath, folder, modifiedSeconds * 1000L, size)
            }
        }
        return groupGalleryImages(all, includeHidden)
    }

    private fun loadCache() {
        val includeHidden = prefs.getBoolean("hidden", false)
        io.execute {
            val cached = galleryCache.load(includeHidden)
            if (isFinishing || isDestroyed) return@execute
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (albums.isEmpty() && cached.isNotEmpty()) {
                    albums.putAll(cached)
                    replaceAlbumsGrid()
                    if (page == Page.ALBUMS) maybeCompletePendingRestore()
                }
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════
    //  EDGE SWIPE  (GestureFrameLayout → here)
    // ══════════════════════════════════════════════════════════════════

    private fun backTargetPage(): Page? = when (page) {
        Page.ALBUMS -> null
        Page.VIEWER -> if (isExternal) null else previousPage
        Page.SETTINGS -> Page.ALBUMS
        Page.SETTINGS_APPEARANCE, Page.SETTINGS_CROWN, Page.SETTINGS_LANGUAGE,
        Page.SETTINGS_GALLERY, Page.SETTINGS_STORAGE, Page.ABOUT -> Page.SETTINGS
        Page.ACTIONS -> Page.VIEWER
        Page.ALBUM_ACTIONS -> Page.ALBUMS
        Page.PICK_ALBUM -> Page.ACTIONS
        Page.SELECT_ALBUMS -> selectAlbumsFrom
    }

    private fun isViewerCacheValid(): Boolean =
        cachedViewerPage != null &&
            (mangaViewer != null || viewer?.hasImage() == true) &&
            viewerPics.isNotEmpty() &&
            viewerIndex in viewerPics.indices

    private fun restoreCacheView(target: Page, view: View) {
        when (target) {
            Page.ALBUMS -> cachedAlbumsPage = view
            Page.SETTINGS -> cachedSettingsPage = view
            Page.VIEWER -> cachedViewerPage = view
            Page.ACTIONS -> cachedActionsPage = view
            else -> Unit
        }
    }

    private fun obtainBackPreviewView(target: Page): Pair<View, Boolean>? = when (target) {
        Page.ALBUMS -> {
            val cached = cachedAlbumsPage
            if (cached != null) {
                cachedAlbumsPage = null
                cached to true
            } else {
                buildAlbumsPage(activate = false) to false
            }
        }
        Page.SETTINGS -> settingsPage(activate = false) to true
        Page.VIEWER -> cachedViewerPage?.takeIf { isViewerCacheValid() }?.let {
            cachedViewerPage = null
            it to true
        }
        Page.ACTIONS -> {
            val cached = cachedActionsPage
            if (cached != null) {
                flushPendingActionsPopulate()
                cachedActionsTitleView?.text = currentPhotoTitle()
                val types = photoActionTypes()
                if (cachedActionsSignature != types) cachedActionsScaffold?.body?.let { populateActionsBody(it, types) }
                cached to true
            } else {
                actionsPage(activate = false, deferButtonsIfCold = false) to true
            }
        }
        Page.SELECT_ALBUMS -> obtainBackPreviewView(selectAlbumsFrom)
        else -> null
    }

    private fun findPhotoView(view: View): PhotoView? {
        if (view is PhotoView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findPhotoView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun findMangaView(view: View): MangaView? {
        if (view is MangaView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findMangaView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun discardViewerCache(clearPreviews: Boolean = true) {
        currentPhotoPreview = null
        if (clearPreviews) clearViewerPrefetch()
        val cached = cachedViewerPage ?: return
        cachedViewerPage = null
        findPhotoView(cached)?.release()
        findMangaView(cached)?.release()
    }

    private fun restoreViewerBindings() {
        viewer?.let { photo ->
            photo.preserveStateOnDetach = false
            photo.setPlaybackActive(activityResumed)
            val uri = viewerUri
            photo.onViewportChanged = if (viewerSupportsDetail && uri != null) {
                { request -> requestDetailRegion(photo, uri, request) }
            } else null
            if (viewerSupportsDetail) photo.requestDetailUpdate()
        }
        mangaViewer?.resumeLoads()
        updateViewerCounter()
        prefetchViewerNeighbors()
    }

    private fun forwardTargetPage(): Page? = when (page) {
        Page.ALBUMS -> Page.SETTINGS
        Page.VIEWER -> Page.ACTIONS
        else -> null
    }

    private fun obtainForwardPreviewView(target: Page): Pair<View, Boolean>? = when (target) {
        Page.SETTINGS -> settingsPage(activate = false) to true
        Page.ACTIONS -> actionsPage(activate = false, deferButtonsIfCold = true) to true
        else -> null
    }

    private fun clearEdgeUnderlay(returnToCache: Boolean) {
        val underlay = edgeUnderlayView
        val target = edgeUnderlayPage
        val fromCache = edgeUnderlayFromCache
        edgeUnderlayView = null
        edgeUnderlayPage = null
        edgeUnderlayFromCache = false
        edgeUnderlayForward = false
        if (underlay == null) return
        MiniTransitions.cancelAndReset(underlay)
        if (underlay.parent === stableRoot) stableRoot.removeView(underlay)
        if (returnToCache && target != null && (fromCache || target == Page.ALBUMS)) {
            restoreCacheView(target, underlay)
        } else if (target == Page.VIEWER) {
            findPhotoView(underlay)?.release()
            findMangaView(underlay)?.release()
        }
    }

    // ══════════════════════════════════════════════════════════════════
    //  TOUCH OBSERVER  (for vertical swipes in viewer only)
    // ══════════════════════════════════════════════════════════════════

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
        val span = host.height.toFloat()
        val hasTarget = target in viewerPics.indices
        val offset = when {
            dragDistance == 0f -> 0f
            hasTarget -> dragDistance.coerceIn(-span, span)
            else -> {
                val absDist = abs(dragDistance)
                sign(dragDistance) * (span * 0.2f * (absDist / (absDist + span * 0.5f)))
            }
        }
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
            loadViewerImage(photo, target, 0f, fromCrown = false)
        } else if (dragNeighbor != null || abs(photo.translationY) > 0.5f) {
            bounceViewerDrag(photo)
        }
    }

    private fun bounceViewerDrag(photo: PhotoView) {
        val neighbor = dragNeighbor
        val exitMs = tokens.motion.pageExitMs.toLong()
        if (neighbor == null) {
            val span = (viewerHost?.height ?: 0).coerceAtLeast(1).toFloat()
            val duration = MiniTransitions.settleDuration(
                photo.translationY,
                span,
                exitMs,
                tokens.motion.minSettleMs.toLong(),
            )
            MiniTransitions.settle(
                photo,
                horizontal = false,
                target = 0f,
                durationMs = duration,
                interpolator = MiniTransitions.interpolator(tokens.motion.enterEasing),
            ) {
                drainViewerSteps()
            }
            return
        }
        val direction = neighbor.index.compareTo(viewerIndex)
        animateViewerOffset(photo, neighbor.view, direction, 0f, exitMs) {
            discardDragNeighbor(keep = true)
            drainViewerSteps()
        }
    }

    // ══════════════════════════════════════════════════════════════════
    //  PAGE NAVIGATION
    // ══════════════════════════════════════════════════════════════════

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val wasDragging = edgeUnderlayView != null
        val activeTop = stableRoot.findTopContentView()
        val dragOffset = if (wasDragging) activeTop?.translationX?.coerceAtLeast(0f) ?: 0f else 0f
        stableRoot.cancelActiveDrag()
        if (!wasDragging) {
            for (index in 0 until stableRoot.childCount) {
                MiniTransitions.cancelAndReset(stableRoot.getChildAt(index))
            }
        }
        animating = false
        val target = backTargetPage()
        if (target == null) {
            clearEdgeUnderlay(returnToCache = true)
            if (page == Page.VIEWER) {
                leaveViewer()
            } else if (!backDispatcher.handleLegacyBack(false)) {
                MiniHomeExit.finishWithoutTransition(this, removeTask = true)
            }
            return
        }
        if (!popCurrentPage(dragOffset)) {
            clearEdgeUnderlay(returnToCache = true)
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
                Page.SELECT_ALBUMS -> if (selectAlbumsFrom == Page.ALBUMS) restoreAlbumsPage() else replaceContent(settingsPage())
                Page.SETTINGS_APPEARANCE, Page.SETTINGS_CROWN, Page.SETTINGS_LANGUAGE,
                Page.SETTINGS_GALLERY, Page.SETTINGS_STORAGE, Page.ABOUT -> replaceContent(settingsPage())
                Page.SETTINGS -> restoreAlbumsPage()
                else -> MiniHomeExit.finishWithoutTransition(this, removeTask = true)
            }
        }
    }

    private fun leaveViewer() {
        discardViewerCache()
        discardActionsCache()
        if (isExternal) MiniHomeExit.finishWithoutTransition(this, removeTask = true)
        else if (previousPage == Page.ALBUMS) restoreAlbumsPage()
        else replaceContent(settingsPage())
    }

    private fun showAlbums() {
        clearEdgeUnderlay(returnToCache = false)
        cachedAlbumsPage = null
        albumsSelectionDirty = false
        discardViewerCache()
        discardActionsCache()
        page = Page.ALBUMS
        mangaViewer = null
        viewerUri = null
        viewerSupportsDetail = false
        applySystemBars(false)
        replaceContent(buildAlbumsPage())
        scheduleSettingsWarmup()
    }

    private fun returnToAlbums() {
        albumActionFolder = null
        pendingFileOp = null
        discardViewerCache()
        discardActionsCache()
        mangaViewer = null
        viewerUri = null
        viewerSupportsDetail = false
        if (page == Page.ALBUMS || stableRoot.childCount == 0) {
            showAlbums()
            return
        }
        popToPage(Page.ALBUMS)
        scheduleSettingsWarmup()
    }

    private fun returnToViewer(
        invalidateCache: Boolean,
        preservePreviews: Boolean = false,
        fallbackHostSize: Pair<Int, Int>? = null,
    ) {
        if (invalidateCache) {
            discardActionsCache()
            discardViewerCache(clearPreviews = !preservePreviews)
        }
        if (page == Page.VIEWER || stableRoot.childCount == 0) {
            replaceContent(buildViewerPage(preservePreviews = preservePreviews, fallbackHostSize = fallbackHostSize))
            return
        }
        popToPage(Page.VIEWER, preservePreviews = preservePreviews, fallbackHostSize = fallbackHostSize)
    }

    private fun restoreAlbumsPage() {
        page = Page.ALBUMS
        applySystemBars(false)
        val cached = cachedAlbumsPage
        cachedAlbumsPage = null
        if (cached != null) {
            MiniTransitions.cancelAndReset(cached)
            replaceContent(cached)
            if (albumsSelectionDirty) {
                albumsSelectionDirty = false
                replaceAlbumsGrid()
            }
            cached.requestLayout()
            albumGrid?.requestLayout()
        } else {
            albumsSelectionDirty = false
            replaceContent(buildAlbumsPage())
        }
    }

    private fun replaceContent(view: View) {
        dismissActiveDialog()
        stableRoot.cancelActiveDrag()
        clearEdgeUnderlay(returnToCache = true)
        for (index in 0 until stableRoot.childCount) {
            MiniTransitions.cancelAndReset(stableRoot.getChildAt(index))
        }
        animating = false
        stableRoot.removeAllViews()
        stableRoot.addView(view, FrameLayout.LayoutParams(-1, -1))
        syncCrownTarget()
    }

    private fun applySystemBars(fullscreen: Boolean) {
        if (!fullscreen) {
            MiniWindowBars.configure(window, dark)
            MiniWindowBars.updateAppearance(window, dark)
            if (Build.VERSION.SDK_INT >= 30) {
                window.insetsController?.show(WindowInsets.Type.systemBars())
            }
            return
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.setSystemBarsAppearance(
                    0,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                )
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            val flags = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            @Suppress("DEPRECATION")
            if (window.decorView.systemUiVisibility != flags) window.decorView.systemUiVisibility = flags
        }
    }

    // ══════════════════════════════════════════════════════════════════
    //  ANIMATED TRANSITIONS
    // ══════════════════════════════════════════════════════════════════

    private fun animateSlideToSettings() = animateSlideToSettings(outgoingView = null, preattachedView = null)

    private fun animateSlideToSettings(outgoingView: View?, preattachedView: View?) {
        val newView = preattachedView ?: settingsPage()
        val outgoing = (outgoingView?.takeIf { it !== newView })
            ?: stableRoot.findTopContentView(excluding = newView)
        if (outgoing != null) cachedAlbumsPage = outgoing
        page = Page.SETTINGS
        applySystemBars(false)
        cachedSettingsPage = newView
        animateSlideInFromX(newView, oldOverride = outgoing)
    }

    private fun animateSlideToActions() = animateSlideToActions(outgoingView = null, preattachedView = null)

    private fun animateSlideToActions(outgoingView: View?, preattachedView: View?) {
        val newView = preattachedView ?: actionsPage(activate = false, deferButtonsIfCold = false)
        val outgoing = (outgoingView?.takeIf { it !== newView })
            ?: stableRoot.findTopContentView(excluding = newView)
        if (page == Page.VIEWER && outgoing != null) {
            viewer?.preserveStateOnDetach = true
            mangaViewer?.preserveStateOnDetach = true
            cachedViewerPage = outgoing
        }
        flushPendingActionsPopulate()
        cachedActionsTitleView?.text = currentPhotoTitle()
        val types = photoActionTypes()
        if (cachedActionsSignature != types) cachedActionsScaffold?.body?.let { populateActionsBody(it, types) }
        page = Page.ACTIONS
        animateSlideInFromX(newView, oldOverride = outgoing) {
            if (page == Page.ACTIONS) applySystemBars(false)
        }
    }

    private fun animateSlideToAlbumActions(folder: String) {
        if (page == Page.ALBUMS) {
            cachedAlbumsPage = stableRoot.findTopContentView()
        }
        applySystemBars(false)
        val newView = buildAlbumActionsPage(folder)
        animateSlideInFromX(newView)
    }

    private fun animateSlideInFromX(newView: View, oldOverride: View? = null, onEnd: (() -> Unit)? = null) {
        val old = (oldOverride?.takeIf { it !== newView })
            ?: stableRoot.findTopContentView(excluding = newView)
        if (old == null) {
            replaceContent(newView)
            onEnd?.invoke()
            return
        }
        clearEdgeUnderlay(returnToCache = true)
        animating = true
        MiniTransitions.pushHorizontal(stableRoot, old, newView, tokens) {
            animating = false
            syncCrownTarget()
            onEnd?.invoke()
        }
    }

    private fun popCurrentPage(dragOffsetX: Float): Boolean {
        val target = backTargetPage() ?: return false
        return popToPage(target, dragOffsetX)
    }

    private fun popToPage(
        target: Page,
        dragOffsetX: Float = 0f,
        preservePreviews: Boolean = false,
        fallbackHostSize: Pair<Int, Int>? = null,
    ): Boolean {
        val current = stableRoot.findTopContentView() ?: return false
        val fromPage = page
        if (fromPage == Page.PICK_ALBUM && target != Page.PICK_ALBUM) pendingFileOp = null
        if (fromPage == Page.ALBUM_ACTIONS && target != Page.ALBUM_ACTIONS) albumActionFolder = null
        if (fromPage == Page.ACTIONS && target != Page.PICK_ALBUM && target != Page.VIEWER) discardActionsCache()
        if (fromPage == Page.VIEWER && target != Page.ACTIONS) {
            discardViewerCache()
            discardActionsCache()
            mangaViewer = null
            viewerUri = null
            viewerSupportsDetail = false
        }
        val reusedUnderlay = edgeUnderlayPage == target && edgeUnderlayView != null
        val reusedViewer = target == Page.VIEWER && (reusedUnderlay || isViewerCacheValid())
        val cachedIncoming: View? = if (reusedUnderlay) {
            val view = edgeUnderlayView!!
            edgeUnderlayView = null
            edgeUnderlayPage = null
            edgeUnderlayFromCache = false
            edgeUnderlayForward = false
            if (target == Page.SETTINGS) cachedSettingsPage = view
            if (target == Page.ALBUMS) cachedAlbumsPage = null
            view
        } else {
            clearEdgeUnderlay(returnToCache = true)
            when (target) {
                Page.ALBUMS -> cachedAlbumsPage.also { cachedAlbumsPage = null }
                Page.SETTINGS -> cachedSettingsPage
                Page.VIEWER -> {
                    val candidate = cachedViewerPage
                    if (candidate != null && isViewerCacheValid()) {
                        cachedViewerPage = null
                        candidate
                    } else {
                        discardViewerCache(clearPreviews = !preservePreviews)
                        null
                    }
                }
                Page.ACTIONS -> cachedActionsPage?.also {
                    flushPendingActionsPopulate()
                    cachedActionsTitleView?.text = currentPhotoTitle()
                    val types = photoActionTypes()
                    if (cachedActionsSignature != types) cachedActionsScaffold?.body?.let { populateActionsBody(it, types) }
                }
                else -> null
            }?.also(MiniTransitions::cancelAndReset)
        }
        val safeCachedIncoming = cachedIncoming?.takeIf { it !== current }
        if (cachedIncoming === current) {
            when (target) {
                Page.ALBUMS -> cachedAlbumsPage = null
                Page.SETTINGS -> cachedSettingsPage = null
                Page.VIEWER -> discardViewerCache(clearPreviews = !preservePreviews)
                Page.ACTIONS -> discardActionsCache()
                else -> Unit
            }
        }
        animating = true
        page = target
        val incoming = safeCachedIncoming ?: when (target) {
            Page.ALBUMS -> buildAlbumsPage(activate = false)
            Page.SETTINGS -> settingsPage(activate = false)
            Page.VIEWER -> buildViewerPage(
                activate = false,
                applyBars = false,
                preservePreviews = preservePreviews,
                fallbackHostSize = fallbackHostSize,
            )
            Page.ACTIONS -> buildActionsPage(activate = false)
            else -> buildAlbumsPage(activate = false)
        }
        when (target) {
            Page.ALBUMS -> {
                if (fromPage != Page.VIEWER) applySystemBars(false)
                if (albumsSelectionDirty || fromPage == Page.ALBUM_ACTIONS || fromPage == Page.PICK_ALBUM) {
                    albumsSelectionDirty = false
                    replaceAlbumsGrid()
                }
            }
            Page.SETTINGS, Page.ACTIONS -> if (fromPage != Page.VIEWER) applySystemBars(false)
            Page.VIEWER -> if (reusedViewer) restoreViewerBindings()
            else -> if (fromPage != Page.VIEWER) applySystemBars(false)
        }
        MiniTransitions.popHorizontal(stableRoot, current, incoming, dragOffsetX = dragOffsetX, tokens = tokens) {
            animating = false
            if (page == target) {
                if (target == Page.VIEWER) applySystemBars(true)
                else if (fromPage == Page.VIEWER) applySystemBars(false)
            }
            syncCrownTarget()
        }
        if (target == Page.ALBUMS) {
            incoming.requestLayout()
            albumGrid?.requestLayout()
        }
        return true
    }

    private fun animateSlideOutToRight(@Suppress("UNUSED_PARAMETER") _dx: Float, onDone: () -> Unit) {
        val current = stableRoot.getChildAt(stableRoot.childCount - 1) ?: run {
            onDone()
            return
        }
        val width = stableRoot.width.coerceAtLeast(1).toFloat()
        val duration = MiniTransitions.settleDuration(
            remaining = width - current.translationX,
            span = width,
            fullMs = tokens.motion.pageExitMs.toLong(),
            minMs = tokens.motion.minSettleMs.toLong(),
        )
        MiniTransitions.settle(
            current,
            horizontal = true,
            target = width,
            durationMs = duration,
            interpolator = MiniTransitions.interpolator(tokens.motion.enterEasing),
            onEnd = onDone,
        )
    }

    private fun requestImageStep(step: Int) {
        if (page != Page.VIEWER || mangaViewer != null || isExternal || step == 0 || photoTouchActive) return
        val pending = pendingViewerIndex
        val base = pending ?: viewerIndex
        val intent = queuedViewerSteps.toLong() + step
        if (crownLoad && pending != null && intent != 0L && intent.compareTo(0L) != pending.compareTo(viewerIndex)) {
            val cancelledStep = pending.compareTo(viewerIndex)
            cancelViewerLoads()
            queuedViewerSteps = queuedPhotoSteps(
                0, (intent + cancelledStep).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
                viewerIndex, viewerPics.size
            )
        } else {
            queuedViewerSteps = queuedPhotoSteps(queuedViewerSteps, step, base, viewerPics.size)
        }
        drainViewerSteps()
    }

    private fun drainViewerSteps() {
        if (page != Page.VIEWER || photoTouchActive || pendingViewerIndex != null || viewerSlide != null) return
        val photo = viewer ?: return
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
            cancelViewerLoads(abortInFlight = false)
            viewer?.requestDetailUpdate()
        }
        if (viewerTransitionDirection != 0 || viewerSlide != null || dragNeighbor != null ||
            abs(viewer?.translationY ?: 0f) > 0f
        ) {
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
        current.animate().cancel()
        current.translationY = 0f
        for (i in host.childCount - 1 downTo 0) {
            if (host.getChildAt(i) !== current) host.removeViewAt(i)
        }
    }

    private fun newViewerPhoto() = PhotoView(this).apply {
        setBackgroundColor(Color.BLACK)
        motion = tokens.motion
    }

    private fun attachViewerPhoto(host: FrameLayout, photo: PhotoView) {
        host.addView(photo, FrameLayout.LayoutParams(-1, -1))
        if (host.width > 0 && host.height > 0) {
            photo.measure(
                View.MeasureSpec.makeMeasureSpec(host.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(host.height, View.MeasureSpec.EXACTLY)
            )
            photo.layout(0, 0, host.width, host.height)
        }
    }

    private fun positionViewerPages(oldPhoto: PhotoView, newPhoto: PhotoView?, direction: Int, offset: Float) {
        oldPhoto.translationY = offset
        val span = (viewerHost?.height ?: 0).coerceAtLeast(1).toFloat()
        newPhoto?.translationY = offset + direction * span
    }

    private fun animateViewerOffset(
        oldPhoto: PhotoView, newPhoto: PhotoView, direction: Int,
        end: Float, fullDuration: Long, finished: () -> Unit
    ) {
        oldPhoto.animate().cancel()
        newPhoto.animate().cancel()
        val start = oldPhoto.translationY
        val span = (viewerHost?.height ?: 0).coerceAtLeast(1).toFloat()
        val generation = ++viewerTransitionGeneration
        viewerSlide?.cancel()
        viewerSlide = null
        positionViewerPages(oldPhoto, newPhoto, direction, start)
        if (!MiniTransitions.isEnabled(this) || abs(end - start) < .5f) {
            positionViewerPages(oldPhoto, newPhoto, direction, end)
            finished()
            return
        }
        viewerSlide = android.animation.ValueAnimator.ofFloat(start, end).apply {
            duration = MiniTransitions.settleDuration(
                remaining = end - start,
                span = span,
                fullMs = fullDuration,
                minMs = tokens.motion.minSettleMs.toLong(),
            )
            interpolator = MiniTransitions.interpolator(tokens.motion.enterEasing)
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
        animateViewerOffset(
            oldPhoto, newPhoto, direction, -direction * host.height.coerceAtLeast(1).toFloat(),
            tokens.motion.pageEnterMs.toLong()
        ) {
            host.removeView(oldPhoto)
            viewerTransitionDirection = 0
            drainViewerSteps()
        }
    }

    private fun cancelDetailRequests() {
        detailRequestGeneration++
        detailRequestFuture?.cancel(true)
        detailRequestFuture = null
        detailRequestHandler.removeCallbacksAndMessages(null)
    }

    private fun cancelViewerLoads(abortInFlight: Boolean = false) {
        imageLoadGeneration++
        pendingViewerIndex = null
        crownLoad = false
        if (abortInFlight) {
            awaitingViewerPreviews.clear()
            parallelDecodes.values.forEach { work ->
                work.callback = null
                work.targetPhoto = null
                work.future?.cancel(true)
            }
            parallelDecodes.clear()
            imageIo.purge()
        }
        cancelDetailRequests()
    }

    private data class ViewerPreviewKey(
        val path: String, val modified: Long, val size: Long, val width: Int, val height: Int
    )

    private data class ViewerPreview(
        val key: ViewerPreviewKey, val metadata: ImageMetadata, val drawable: BitmapDrawable,
        val canPromote: Boolean, var wasDrawn: Boolean = false
    )

    private data class ActivePhotoPreview(
        val photo: PhotoView,
        val key: ViewerPreviewKey,
        val metadata: ImageMetadata,
        val drawable: BitmapDrawable,
        val canPromote: Boolean,
    )

    private class ForegroundDecodeWork(
        val path: String,
        val width: Int,
        val height: Int,
        val picModified: Long,
        val picSize: Long,
        var targetIndex: Int = -1,
        var targetPhoto: java.lang.ref.WeakReference<PhotoView>? = null,
        var future: java.util.concurrent.Future<*>? = null,
        var callback: ((ImageMetadata, Drawable?, String, ViewerPreviewKey?, Boolean) -> Unit)? = null,
        var uiCompleted: Boolean = false,
    )

    private class PrefetchWork(val width: Int, val height: Int) {
        var future: java.util.concurrent.Future<*>? = null
    }

    private val viewerPreviewCache = mutableMapOf<String, ViewerPreview>()
    private val viewerPrefetchWork = mutableMapOf<String, PrefetchWork>()
    private val parallelDecodes = mutableMapOf<String, ForegroundDecodeWork>()
    private val awaitingViewerPreviews = mutableMapOf<String, (ViewerPreview?) -> Unit>()
    private val viewerPrefetchIo = java.util.concurrent.ThreadPoolExecutor(
        2, 2, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>()
    ) { work ->
        Thread({
            android.os.Process.setThreadPriority(
                android.os.Process.THREAD_PRIORITY_DEFAULT + android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE
            )
            work.run()
        }, "MiniPic-preview-prefetch")
    }

    private fun dropViewerPreview(preview: ViewerPreview) {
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
            (pic.modified <= 0L || cachedTimestampMatches(preview.key.modified, pic.modified)) &&
            (pic.size <= 0L || preview.key.size == pic.size)) return preview
        dropViewerPreview(preview)
        return null
    }

    private fun isHardwareBitmap(bitmap: Bitmap): Boolean =
        Build.VERSION.SDK_INT >= 26 && bitmap.config == Bitmap.Config.HARDWARE

    private fun isAdjacentViewerPath(path: String): Boolean =
        viewerPics.getOrNull(viewerIndex + 1)?.path == path ||
            viewerPics.getOrNull(viewerIndex - 1)?.path == path

    private fun cacheOutgoingViewerPreview(
        oldPhoto: PhotoView?,
        oldIndex: Int,
        target: Int,
        outgoingPreview: ActivePhotoPreview?,
        width: Int,
        height: Int,
    ) {
        if (oldPhoto == null || outgoingPreview == null || outgoingPreview.photo !== oldPhoto) return
        if (isExternal || abs(oldIndex - target) != 1) return
        val oldPath = viewerPics.getOrNull(oldIndex)?.path ?: return
        if (oldPath != outgoingPreview.key.path) return
        if (outgoingPreview.key.width != width || outgoingPreview.key.height != height) return
        val bitmap = outgoingPreview.drawable.bitmap
        if (bitmap.isRecycled || isHardwareBitmap(bitmap)) return
        if (bitmap.allocationByteCount.toLong() !in 1..neighborPreviewBytes(width, height)) return
        viewerPrefetchWork.remove(oldPath)?.future?.cancel(true)
        viewerPreviewCache.remove(oldPath)?.let(::dropViewerPreview)
        // Wrap the immutable bitmap in a fresh drawable so the leaving view and cached neighbor do not share callbacks.
        viewerPreviewCache[oldPath] = ViewerPreview(
            key = outgoingPreview.key,
            metadata = outgoingPreview.metadata,
            drawable = BitmapDrawable(resources, bitmap),
            canPromote = outgoingPreview.canPromote,
            wasDrawn = true,
        )
    }

    private fun stashOrReleaseOrphan(
        work: ForegroundDecodeWork,
        metadata: ImageMetadata,
        drawable: Drawable?,
        previewKey: ViewerPreviewKey?,
        previewCanPromote: Boolean,
    ) {
        val bitmapDrawable = drawable as? BitmapDrawable
        val bitmap = bitmapDrawable?.bitmap
        val host = viewerHost
        if (bitmapDrawable != null && bitmap != null && !bitmap.isRecycled &&
            !isHardwareBitmap(bitmap) && previewKey != null &&
            page == Page.VIEWER && !isExternal && !isFinishing && !isDestroyed &&
            host != null && host.width == work.width && host.height == work.height &&
            isAdjacentViewerPath(work.path) && work.path !in viewerPreviewCache &&
            dragNeighbor?.preview?.key?.path != work.path &&
            bitmap.allocationByteCount.toLong() in 1..neighborPreviewBytes(work.width, work.height)
        ) {
            viewerPrefetchWork.remove(work.path)?.future?.cancel(true)
            viewerPreviewCache[work.path] = ViewerPreview(
                key = previewKey,
                metadata = metadata,
                drawable = bitmapDrawable,
                canPromote = previewCanPromote,
                wasDrawn = false,
            )
            draggingPhoto?.let(::displayPhotoDrag)
        } else {
            releasePreview(drawable)
        }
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
            if ((path !in paths && path !in awaitingViewerPreviews) || work.width != width || work.height != height) {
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
                    val waiting = awaitingViewerPreviews.remove(path)
                    if (waiting != null) {
                        waiting(takeViewerPreview(pic, width, height))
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
        val metadata = decoderHelper.readImageMetadata(uri)
        val budget = neighborPreviewBytes(width, height)
        var canPromote = false
        var target = width to height
        repeat(2) {
            if (Thread.currentThread().isInterrupted) return null
            val bitmap = try {
                if (Build.VERSION.SDK_INT >= 28) {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(path))) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                        val fit = fittedPreviewSize(info.size.width, info.size.height, width, height)
                        val bounded = previewSizeWithinBytes(fit.first, fit.second, fit.first.toLong() * fit.second * 4L, budget)
                        val size = fittedPreviewSize(bounded.first, bounded.second, target.first, target.second)
                        canPromote = !info.isAnimated && size == fit
                        if (size.first != info.size.width || size.second != info.size.height) {
                            decoder.setTargetSize(size.first, size.second)
                        }
                    }
                } else {
                    val oriented = orientedSize(metadata.width, metadata.height, metadata.orientation)
                    val fit = fittedPreviewSize(oriented.first, oriented.second, width, height)
                    val decoded = (decoderHelper.decodeLegacyPreview(uri, target.first, target.second, metadata.orientation) as? BitmapDrawable)?.bitmap
                    canPromote = decoded != null && target.first == width && target.second == height &&
                        decoded.width >= fit.first && decoded.height >= fit.second
                    decoded
                }
            } catch (_: OutOfMemoryError) {
                coverCache.evictAll()
                null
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

    private fun loadViewerImage(
        photo: PhotoView,
        target: Int,
        rotationForLoad: Float,
        fromCrown: Boolean = false,
        fallbackHostSize: Pair<Int, Int>? = null,
    ) {
        val pic = viewerPics.getOrNull(target) ?: return
        val path = pic.path
        val host = viewerHost ?: return
        val uri = if (path.startsWith("content:") || path.startsWith("file:")) Uri.parse(path)
            else Uri.fromFile(File(path))
        val width = host.width.takeIf { it > 0 }
            ?: fallbackHostSize?.first?.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val height = host.height.takeIf { it > 0 }
            ?: fallbackHostSize?.second?.takeIf { it > 0 }
            ?: resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val initialDisplayName = if (uri.scheme == "content") path else File(uri.path ?: path).name

        fun cacheDecodedForCurrent(
            bitmapDrawable: BitmapDrawable,
            key: ViewerPreviewKey?,
            metadata: ImageMetadata,
            canPromote: Boolean,
            wasDrawn: Boolean,
        ) {
            val bitmap = bitmapDrawable.bitmap
            if (key == null || bitmap.isRecycled || isHardwareBitmap(bitmap) ||
                !isAdjacentViewerPath(path) || path in viewerPreviewCache ||
                dragNeighbor?.preview?.key?.path == path ||
                bitmap.allocationByteCount.toLong() !in 1..neighborPreviewBytes(width, height)
            ) {
                if (!wasDrawn) releasePreview(bitmapDrawable)
                return
            }
            viewerPrefetchWork.remove(path)?.future?.cancel(true)
            viewerPreviewCache[path] = ViewerPreview(
                key = key,
                metadata = metadata,
                drawable = if (wasDrawn) BitmapDrawable(resources, bitmap) else bitmapDrawable,
                canPromote = canPromote,
                wasDrawn = wasDrawn,
            )
            draggingPhoto?.let(::displayPhotoDrag)
        }

        fun submitParallelDecode(
            targetPhotoRef: java.lang.ref.WeakReference<PhotoView>?,
            callback: (ImageMetadata, Drawable?, String, ViewerPreviewKey?, Boolean) -> Unit,
        ) {
            val existing = parallelDecodes[path]
            if (existing != null && !existing.uiCompleted &&
                existing.width == width && existing.height == height &&
                existing.picModified == pic.modified && existing.picSize == pic.size
            ) {
                existing.targetIndex = target
                existing.targetPhoto = targetPhotoRef
                existing.callback = callback
                return
            }
            if (existing != null) {
                existing.callback = null
                existing.targetPhoto = null
                existing.future?.cancel(true)
                parallelDecodes.remove(path)
                imageIo.purge()
            }
            val budget = neighborPreviewBytes(width, height)
            val work = ForegroundDecodeWork(
                path = path,
                width = width,
                height = height,
                picModified = pic.modified,
                picSize = pic.size,
                targetIndex = target,
                targetPhoto = targetPhotoRef,
                callback = callback,
            )
            parallelDecodes[path] = work
            work.future = imageIo.submit {
                if (!mediaOps.isAllowedFileUri(uri)) {
                    runOnUiThread {
                        work.uiCompleted = true
                        if (parallelDecodes[path] === work) parallelDecodes.remove(path)
                        val cb = work.callback
                        work.callback = null
                        work.targetPhoto = null
                        cb?.invoke(ImageMetadata(1, 1), null, getString(R.string.image_load_failed), null, false)
                    }
                    return@submit
                }
                val displayName = if (uri.scheme == "content") mediaOps.resolveDisplayName(path) else File(uri.path ?: path).name
                val metadata = decoderHelper.readImageMetadata(uri)
                if (Thread.currentThread().isInterrupted) return@submit
                val localPath = if (uri.scheme == "file") uri.path else if (uri.scheme == null) path else null
                val previewKey = localPath?.let { viewerPreviewKey(it, width, height) }
                val drawable = decoderHelper.decodeDrawable(
                    uri, width, height, metadata.orientation, preferSoftwareWithinBytes = budget
                )
                if (Thread.currentThread().isInterrupted || isFinishing || isDestroyed) {
                    releasePreview(drawable)
                    return@submit
                }
                val previewCanPromote = if (drawable is BitmapDrawable && !drawable.bitmap.isRecycled &&
                    !isHardwareBitmap(drawable.bitmap)
                ) {
                    val oriented = orientedSize(metadata.width, metadata.height, metadata.orientation)
                    val fit = fittedPreviewSize(oriented.first, oriented.second, width, height)
                    if (Build.VERSION.SDK_INT >= 28) {
                        drawable.bitmap.width == fit.first && drawable.bitmap.height == fit.second
                    } else {
                        drawable.bitmap.width >= fit.first && drawable.bitmap.height >= fit.second
                    }
                } else false
                runOnUiThread {
                    work.uiCompleted = true
                    if (parallelDecodes[path] === work) parallelDecodes.remove(path)
                    val cb = work.callback
                    work.callback = null
                    work.targetPhoto = null
                    if (cb != null) cb(metadata, drawable, displayName, previewKey, previewCanPromote)
                    else stashOrReleaseOrphan(work, metadata, drawable, previewKey, previewCanPromote)
                }
            }
        }

        val prepared = dragNeighbor?.takeIf { it.index == target }?.preview
        val preview = prepared ?: takeViewerPreview(pic, width, height)
        if (preview?.canPromote == true) {
            imageLoadGeneration++
            pendingViewerIndex = null
            crownLoad = false
            cancelDetailRequests()
            val oldIndex = viewerIndex
            val outgoingPreview = currentPhotoPreview
            val oldPhoto = photo.takeIf { target != oldIndex }
            val direction = target.compareTo(oldIndex)
            cacheOutgoingViewerPreview(oldPhoto, oldIndex, target, outgoingPreview, width, height)
            val preparedView = dragNeighbor?.takeIf { it.index == target }?.view
            if (preparedView != null) dragNeighbor = null else discardDragNeighbor(keep = true)
            val incoming = preparedView ?: if (oldPhoto == null) photo else newViewerPhoto().also {
                attachViewerPhoto(host, it)
            }
            viewer = incoming
            viewerIndex = target
            rotation = rotationForLoad
            currentPhotoPreview = if (rotationForLoad == 0f &&
                !preview.drawable.bitmap.isRecycled && !isHardwareBitmap(preview.drawable.bitmap) &&
                preview.drawable.bitmap.allocationByteCount.toLong() in 1..neighborPreviewBytes(width, height)
            ) {
                ActivePhotoPreview(incoming, preview.key, preview.metadata, preview.drawable, preview.canPromote)
            } else null
            if (direction != 0) lastPageDirection = direction
            bindViewerImage(incoming, uri, preview.metadata, preview.drawable, rotationForLoad)
            incoming.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            incoming.contentDescription = File(path).name
            prefetchViewerNeighbors()
            incoming.animate().cancel()
            incoming.alpha = 1f
            if (oldPhoto != null) {
                animateViewerTransition(oldPhoto, incoming, direction)
            } else {
                drainViewerSteps()
            }
            return
        }

        // Switching pages (by touch or crown) always commits immediately to a placeholder ("棍母") and fills on decode completion.
        if (target != viewerIndex && host.width > 0 && host.height > 0 && !isExternal) {
            imageLoadGeneration++
            pendingViewerIndex = null
            crownLoad = false
            cancelDetailRequests()
            val oldIndex = viewerIndex
            val outgoingPreview = currentPhotoPreview
            val oldPhoto = photo
            val direction = target.compareTo(oldIndex)
            cacheOutgoingViewerPreview(oldPhoto, oldIndex, target, outgoingPreview, width, height)
            val preparedView = dragNeighbor?.takeIf { it.index == target }?.view
            if (preparedView != null) {
                dragNeighbor = null
            } else {
                discardDragNeighbor(keep = true)
                if (preview != null) dropViewerPreview(preview)
            }
            val placeholder = preparedView ?: newViewerPhoto().also { attachViewerPhoto(host, it) }
            viewer = placeholder
            viewerIndex = target
            rotation = rotationForLoad
            currentPhotoPreview = null
            viewerUri = uri
            viewerSupportsDetail = false
            if (direction != 0) lastPageDirection = direction
            placeholder.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            placeholder.contentDescription = initialDisplayName
            placeholder.setPlaybackActive(activityResumed)
            bindViewerInteractions(placeholder)
            updateViewerCounter()
            placeholder.animate().cancel()
            placeholder.alpha = 1f
            animateViewerTransition(oldPhoto, placeholder, direction)

            val targetRef = java.lang.ref.WeakReference(placeholder)
            val deliver: (ImageMetadata, Drawable?, String, ViewerPreview?, ViewerPreviewKey?, Boolean) -> Unit =
                { metadata, drawable, displayName, promoted, previewKey, previewCanPromote ->
                    if (page != Page.VIEWER || viewerHost !== host || isFinishing || isDestroyed ||
                        viewerPics.getOrNull(target)?.path != path
                    ) {
                        if (promoted != null) dropViewerPreview(promoted) else releasePreview(drawable)
                    } else {
                        val targetPhoto = targetRef.get()
                        val activeKey = promoted?.key ?: previewKey
                        val activeCanPromote = promoted?.canPromote ?: previewCanPromote
                        if (targetPhoto != null && targetPhoto === viewer && viewerIndex == target) {
                            if (drawable == null) {
                                toast(getString(R.string.image_load_failed))
                            } else {
                                currentPhotoPreview = if (rotation == 0f && drawable is BitmapDrawable &&
                                    !drawable.bitmap.isRecycled && !isHardwareBitmap(drawable.bitmap) &&
                                    activeKey != null && drawable.bitmap.allocationByteCount.toLong() in 1..neighborPreviewBytes(width, height)
                                ) {
                                    ActivePhotoPreview(targetPhoto, activeKey, metadata, drawable, activeCanPromote)
                                } else null
                                bindViewerImage(targetPhoto, uri, metadata, drawable, rotation)
                                targetPhoto.contentDescription = displayName
                                targetPhoto.animate().cancel()
                                targetPhoto.alpha = 1f
                                prefetchViewerNeighbors()
                                drainViewerSteps()
                            }
                        } else if (targetPhoto != null && targetPhoto.parent === host && drawable != null) {
                            // Still sliding off screen: render into the leaving view immediately without touching active state.
                            targetPhoto.setPlaybackActive(false)
                            targetPhoto.setImageSource(metadata.width, metadata.height, metadata.orientation, false)
                            targetPhoto.setDrawable(drawable)
                            targetPhoto.setPhotoRotation(0f)
                            targetPhoto.alpha = 1f
                            if (drawable is BitmapDrawable) {
                                cacheDecodedForCurrent(drawable, activeKey, metadata, activeCanPromote, wasDrawn = true)
                            }
                        } else if (promoted != null) {
                            dropViewerPreview(promoted)
                        } else if (drawable is BitmapDrawable) {
                            cacheDecodedForCurrent(drawable, activeKey, metadata, activeCanPromote, wasDrawn = false)
                        } else {
                            releasePreview(drawable)
                        }
                    }
                }
            val work = viewerPrefetchWork[path]
            if (work != null && work.width == width && work.height == height) {
                awaitingViewerPreviews[path] = { ready ->
                    if (ready?.canPromote == true) {
                        deliver(ready.metadata, ready.drawable, File(path).name, ready, ready.key, true)
                    } else {
                        ready?.let(::dropViewerPreview)
                        submitParallelDecode(targetRef) { metadata, drawable, displayName, key, canPromote ->
                            deliver(metadata, drawable, displayName, null, key, canPromote)
                        }
                    }
                }
            } else {
                submitParallelDecode(targetRef) { metadata, drawable, displayName, key, canPromote ->
                    deliver(metadata, drawable, displayName, null, key, canPromote)
                }
            }
            return
        }

        // Initial cold open (target == viewerIndex, external URI, or before first host layout).
        if (prepared == null && preview != null) dropViewerPreview(preview)
        cancelViewerLoads(abortInFlight = false)
        pendingViewerIndex = target
        crownLoad = fromCrown
        val generation = imageLoadGeneration
        fun commitCold(
            metadata: ImageMetadata,
            drawable: Drawable?,
            displayName: String,
            promoted: ViewerPreview? = null,
            previewKey: ViewerPreviewKey? = null,
            previewCanPromote: Boolean = false,
        ) {
            if (generation != imageLoadGeneration || photo !== viewer || viewerHost !== host || page != Page.VIEWER ||
                viewerPics.getOrNull(target)?.path != path || isFinishing || isDestroyed
            ) {
                if (promoted != null) dropViewerPreview(promoted) else releasePreview(drawable)
                return
            }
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
            val activeKey = promoted?.key ?: previewKey
            val activeCanPromote = promoted?.canPromote ?: previewCanPromote
            currentPhotoPreview = if (rotationForLoad == 0f && drawable is BitmapDrawable &&
                !drawable.bitmap.isRecycled && !isHardwareBitmap(drawable.bitmap) &&
                activeKey != null && drawable.bitmap.allocationByteCount.toLong() in 1..neighborPreviewBytes(width, height)
            ) {
                ActivePhotoPreview(photo, activeKey, metadata, drawable, activeCanPromote)
            } else null
            viewerIndex = target
            rotation = rotationForLoad
            bindViewerImage(photo, uri, metadata, drawable, rotationForLoad)
            photo.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            photo.contentDescription = displayName
            prefetchViewerNeighbors()
            photo.animate().cancel()
            if (promoted == null && MiniTransitions.isEnabled(this) && tokens.motion.stateFadeMs > 0) {
                photo.alpha = 0f
                photo.animate()
                    .alpha(1f)
                    .setDuration(tokens.motion.stateFadeMs.toLong())
                    .setInterpolator(MiniTransitions.interpolator(tokens.motion.standardEasing))
                    .start()
            } else {
                photo.alpha = 1f
            }
            drainViewerSteps()
        }
        val targetRef = java.lang.ref.WeakReference(photo)
        val work = viewerPrefetchWork[path]
        if (work != null && work.width == width && work.height == height) {
            awaitingViewerPreviews[path] = { ready ->
                if (ready?.canPromote == true) {
                    commitCold(ready.metadata, ready.drawable, File(path).name, ready)
                } else {
                    ready?.let(::dropViewerPreview)
                    submitParallelDecode(targetRef) { metadata, drawable, displayName, key, canPromote ->
                        commitCold(metadata, drawable, displayName, previewKey = key, previewCanPromote = canPromote)
                    }
                }
            }
        } else {
            submitParallelDecode(targetRef) { metadata, drawable, displayName, key, canPromote ->
                commitCold(metadata, drawable, displayName, previewKey = key, previewCanPromote = canPromote)
            }
        }
    }

    private fun releasePreview(drawable: Drawable?) {
        (drawable as? Animatable)?.stop()
        drawable?.callback = null
    }

    // ══════════════════════════════════════════════════════════════════
    //  BUILD PAGE VIEWS
    // ══════════════════════════════════════════════════════════════════

    private fun backButton(): View = ui.iconButton(
        checkNotNull(getDrawable(R.drawable.ic_back)),
        getString(R.string.back),
    ) { onBackPressed() }

    private fun buildAlbumsPage(activate: Boolean = true): View {
        if (activate) {
            page = Page.ALBUMS
            applySystemBars(false)
            previousPage = Page.ALBUMS
        }
        // Follow MiniUI full-width rectangular layout; round screens keep safe insets.
        val column = ui.page()
        val settingsButton = ui.iconButton(
            checkNotNull(getDrawable(R.drawable.ic_settings)),
            getString(R.string.settings),
        ) {
            if (!animating && page == Page.ALBUMS) animateSlideToSettings()
        }
        val headerView = ui.header(
            title = getString(R.string.albums),
            action = settingsButton,
            onTitleClick = { MiniHomeExit.finishWithoutTransition(this, removeTask = true) },
        )
        (headerView as ViewGroup).getChildAt(0).contentDescription = getString(R.string.albums_exit_description)
        column.addView(headerView, LinearLayout.LayoutParams(-1, -2))

        val manager = GridLayoutManager(this, 1)
        albumGrid = object : RecyclerView(this) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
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
            itemAnimator = AlbumItemAnimator(tokens.motion)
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

    private data class AlbumEntry(val folder: String, val photos: List<Pic>, val pinned: Boolean)

    private var sortSummaryView: TextView? = null

    private val albumSortMode: SortMode
        get() = SortMode.fromPref(prefs.getString(ALBUM_SORT_KEY, SortMode.MODIFIED_DESC.prefValue))

    private val photoSortMode: SortMode
        get() = SortMode.fromPref(prefs.getString(PHOTO_SORT_KEY, SortMode.MODIFIED_DESC.prefValue))

    private fun pinnedAlbums(): List<String> {
        val raw = try { prefs.getString(PINNED_ALBUMS_KEY, null) } catch (_: Exception) { null } ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i)
                    if (value.isNotEmpty() && value !in this) add(value)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun savePinnedAlbums(pinned: List<String>) {
        prefs.edit().putString(PINNED_ALBUMS_KEY, JSONArray(pinned).toString()).apply()
    }

    private fun sortModeLabel(mode: SortMode, isAlbum: Boolean): String = getString(
        when (mode) {
            SortMode.MODIFIED_DESC -> R.string.sort_mode_modified_desc
            SortMode.MODIFIED_ASC -> R.string.sort_mode_modified_asc
            SortMode.NAME_ASC -> if (isAlbum) R.string.sort_album_name_asc else R.string.sort_mode_name_asc
            SortMode.NAME_DESC -> if (isAlbum) R.string.sort_album_name_desc else R.string.sort_mode_name_desc
            SortMode.SIZE_DESC -> R.string.sort_mode_size_desc
            SortMode.SIZE_ASC -> R.string.sort_mode_size_asc
        }
    )

    private fun sortSummaryText(): String = getString(
        R.string.sort_summary,
        sortModeLabel(albumSortMode, isAlbum = true),
        sortModeLabel(photoSortMode, isAlbum = false),
    )

    private fun findTextViewByText(view: View, text: CharSequence): TextView? {
        if (view is TextView && view.text == text) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findTextViewByText(view.getChildAt(i), text)?.let { return it }
            }
        }
        return null
    }

    private val elevatedBarColor get() = if (dark) 0xFF313E50.toInt() else 0xFFDCE4F0.toInt()
    private val elevatedBarTextColor get() = if (dark) 0xFFFFFFFF.toInt() else 0xFF141C26.toInt()

    private fun applyDialogOptionStyle(button: Button) {
        val fill = elevatedBarColor
        val radius = dp(tokens.dimensions.radius).toFloat()
        val focusStroke = dp(2).coerceAtLeast(1)
        val focusState = ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_focused),
                intArrayOf(),
            ),
            intArrayOf(tokens.colors.focus, Color.TRANSPARENT),
        )
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(fill)
            setStroke(focusStroke, focusState)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(Color.WHITE)
        }
        button.background = RippleDrawable(
            ColorStateList.valueOf(tokens.colors.neutralRipple),
            content,
            mask,
        )
        button.setTextColor(elevatedBarTextColor)
    }

    private fun showSortDialog() {
        var currentAlbumSort = albumSortMode
        var currentPhotoSort = photoSortMode
        lateinit var albumButton: Button
        lateinit var photoButton: Button
        fun refreshLabels() {
            albumButton.text = getString(R.string.sort_albums_label, sortModeLabel(currentAlbumSort, isAlbum = true))
            photoButton.text = getString(R.string.sort_photos_label, sortModeLabel(currentPhotoSort, isAlbum = false))
            sortSummaryView?.text = sortSummaryText()
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val space = dp(tokens.dimensions.spaceSm)
            albumButton = ui.button(
                getString(R.string.sort_albums_label, sortModeLabel(currentAlbumSort, isAlbum = true)),
                MiniButtonStyle.SECONDARY,
            ) {
                currentAlbumSort = currentAlbumSort.next()
                prefs.edit().putString(ALBUM_SORT_KEY, currentAlbumSort.prefValue).apply()
                refreshLabels()
                albumsSelectionDirty = true
                replaceAlbumsGrid()
            }.also(::applyDialogOptionStyle)
            photoButton = ui.button(
                getString(R.string.sort_photos_label, sortModeLabel(currentPhotoSort, isAlbum = false)),
                MiniButtonStyle.SECONDARY,
            ) {
                currentPhotoSort = currentPhotoSort.next()
                prefs.edit().putString(PHOTO_SORT_KEY, currentPhotoSort.prefValue).apply()
                refreshLabels()
                albumsSelectionDirty = true
                replaceAlbumsGrid()
            }.also(::applyDialogOptionStyle)
            addView(albumButton, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = space })
            addView(photoButton, LinearLayout.LayoutParams(-1, -2))
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.sort_manga_note)
                textSize = tokens.dimensions.captionSp.toFloat()
                setTextColor(tokens.colors.muted)
                setPadding(dp(tokens.dimensions.spaceXs), space, dp(tokens.dimensions.spaceXs), 0)
            })
        }
        showMiniDialog(
            title = R.string.sort_order,
            content = body,
            actions = emptyList(),
        )
    }

    private fun visibleAlbums(): List<AlbumEntry> {
        val showFolders = homeSelectedFolders()
        val pinned = pinnedAlbums()
        val pinnedSet = pinned.toSet()
        val filtered = albums.filterKeys { it in showFolders }
        return sortAlbums(filtered, albumSortMode, pinned).map { (folder, photos) ->
            AlbumEntry(folder, photos, pinned = folder in pinnedSet)
        }
    }

    private fun replaceAlbumsGrid() {
        albumAdapter?.submitList(visibleAlbums())
    }

    private inner class AlbumAdapter : RecyclerView.Adapter<AlbumAdapter.Holder>() {
        private var items: List<AlbumEntry> = emptyList()
        private var lastEmptyKey: Int = -1
        val isEmpty get() = items.isEmpty()

        private fun currentEmptyKey(): Int = when {
            !isEmpty -> 0
            permissionDenied -> 1
            scanning -> 2
            albums.isNotEmpty() -> 3
            else -> 4
        }

        fun refreshEmptyStatusIfChanged() {
            if (!isEmpty) return
            val nextKey = currentEmptyKey()
            if (nextKey != lastEmptyKey) {
                lastEmptyKey = nextKey
                notifyItemChanged(0)
            }
        }

        inner class Holder(val host: FrameLayout) : RecyclerView.ViewHolder(host) {
            val card = ui.mediaCard().also { mediaCard ->
                // Apply Option A high-contrast title bar without any card border stroke.
                val barColor = elevatedBarColor
                val titleColor = elevatedBarTextColor
                val radius = dp(tokens.dimensions.mediaRadius).toFloat()
                mediaCard.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = radius
                    setColor(barColor)
                }
                (mediaCard.getChildAt(1) as? TextView)?.apply {
                    setBackgroundColor(barColor)
                    setTextColor(titleColor)
                }
                host.addView(mediaCard, FrameLayout.LayoutParams(-1, -2))
            }
            val pinDot = View(this@MainActivity).apply {
                val dotSize = dp(8)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(tokens.colors.accent)
                    setStroke(dp(1).coerceAtLeast(1), bg)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                visibility = View.GONE
                val lp = FrameLayout.LayoutParams(dotSize, dotSize, Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(6)
                    marginEnd = dp(6)
                }
                host.addView(this, lp)
            }
            val statusHost = FrameLayout(this@MainActivity).also {
                host.addView(it, FrameLayout.LayoutParams(-1, -2))
            }
            var boundFolder: String? = null
        }

        fun submitList(next: List<AlbumEntry>) {
            val previous = items
            val prevEmptyKey = lastEmptyKey
            val oldCount = max(1, previous.size)
            val newCount = max(1, next.size)
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldCount
                override fun getNewListSize(): Int = newCount
                override fun areItemsTheSame(oldPosition: Int, newPosition: Int): Boolean {
                    if (previous.isEmpty() || next.isEmpty()) return previous.isEmpty() && next.isEmpty()
                    return previous[oldPosition].folder == next[newPosition].folder
                }
                override fun areContentsTheSame(oldPosition: Int, newPosition: Int): Boolean {
                    if (previous.isEmpty() || next.isEmpty()) return true
                    return previous[oldPosition] == next[newPosition]
                }
            })
            items = next
            val nextEmptyKey = currentEmptyKey()
            lastEmptyKey = nextEmptyKey
            diff.dispatchUpdatesTo(this)
            if (items.isEmpty() && prevEmptyKey != nextEmptyKey) notifyItemChanged(0)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(FrameLayout(this@MainActivity).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -2)
                val gap = dp(tokens.dimensions.mediaGap)
                setPadding(gap / 2, 0, gap - gap / 2, gap)
            })

        override fun getItemCount(): Int = if (isEmpty) 1 else items.size

        override fun onViewRecycled(holder: Holder) {
            holder.boundFolder = null
            holder.card.tag = null
            holder.card.bind("", null, null)
            holder.card.setOnLongClickListener(null)
            holder.pinDot.visibility = View.GONE
            MiniTransitions.cancelAndReset(holder.card)
            super.onViewRecycled(holder)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            if (isEmpty) {
                holder.boundFolder = null
                holder.card.tag = null
                holder.card.visibility = View.GONE
                holder.card.bind("", null, null)
                holder.card.setOnLongClickListener(null)
                holder.pinDot.visibility = View.GONE
                holder.statusHost.visibility = View.VISIBLE
                holder.statusHost.removeAllViews()
                val statusView = when {
                    permissionDenied -> ui.status(
                        MiniStatus.ERROR,
                        getString(R.string.photo_access_required),
                        action = ui.button(getString(R.string.grant_access), MiniButtonStyle.PRIMARY) {
                            ensurePermissionAndScan()
                        },
                    )
                    scanning -> ui.status(MiniStatus.LOADING, getString(R.string.scanning))
                    albums.isNotEmpty() -> ui.status(
                        MiniStatus.EMPTY,
                        getString(R.string.no_home_albums),
                        action = ui.button(getString(R.string.home_albums), MiniButtonStyle.SECONDARY) {
                            showAlbumSelection(Page.ALBUMS)
                        },
                    )
                    else -> ui.status(MiniStatus.EMPTY, getString(R.string.no_albums))
                }
                holder.statusHost.addView(statusView, FrameLayout.LayoutParams(-1, -2))
                return
            }
            holder.statusHost.visibility = View.GONE
            holder.statusHost.removeAllViews()
            holder.card.visibility = View.VISIBLE
            val entry = items[position]
            holder.boundFolder = entry.folder
            holder.pinDot.visibility = if (entry.pinned) View.VISIBLE else View.GONE
            bindAlbumCard(holder, entry.folder, entry.photos)
        }
    }

    private fun settingsEntryRow(title: CharSequence, summary: CharSequence, onClick: () -> Unit): View {
        val chevron = ImageView(widgetContext).apply {
            val size = dp(18)
            layoutParams = LinearLayout.LayoutParams(size, size)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageResource(R.drawable.ic_forward)
            imageTintList = ColorStateList.valueOf(tokens.colors.muted)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        return ui.itemRow(
            title = title,
            subtitle = summary,
            trailing = chevron,
            onClick = {
                MiniHaptics.tap(chevron)
                onClick()
            },
        )
    }

    private fun openSettingsSubpage(target: Page, view: View) {
        if (page == Page.SETTINGS) cachedSettingsPage = stableRoot.getChildAt(stableRoot.childCount - 1)
        page = target
        applySystemBars(false)
        animateSlideInFromX(view)
    }

    private fun storageStatusText(): String = when {
        Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager() -> getString(R.string.storage_status_full)
        checkSelfPermission(readImagesPermission()) == PackageManager.PERMISSION_GRANTED -> getString(R.string.storage_status_standard)
        hasLimitedVisualMediaAccess() -> getString(R.string.storage_status_limited)
        else -> getString(R.string.storage_status_none)
    }

    private fun currentVersionLabel(): String = runCatching {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        getString(R.string.about_version_code, info.versionName.orEmpty(), code)
    }.getOrDefault("")

    private fun buildSettingsPage(): View = buildSettingsPage(activate = true)

    private fun buildSettingsPage(activate: Boolean): View {
        if (activate) page = Page.SETTINGS
        val scaffold = ui.scrollPage(
            title = getString(R.string.settings),
            leadingAction = backButton(),
        )
        settingsScroll = scaffold.scroll
        val themeSummary = getString(
            when (themeMode) {
                MiniThemeMode.DARK -> R.string.theme_dark
                MiniThemeMode.LIGHT -> R.string.theme_light
                MiniThemeMode.SYSTEM -> R.string.theme_system
            },
        )
        val crownShort = getString(
            when (crownMode) {
                CrownMode.STANDARD -> R.string.crown_mode_standard_short
                CrownMode.VERTICAL_WHEEL -> R.string.crown_mode_wheel_short
                CrownMode.ROTARY_ENCODER -> R.string.crown_mode_rotary_short
            },
        )
        val crownSummary = getString(R.string.crown_summary, crownShort, (crownSensitivity * 100f).roundToInt())
        val langSummary = when (languageTag) {
            "zh" -> getString(R.string.lang_zh)
            "en" -> getString(R.string.lang_en)
            else -> getString(R.string.lang_system)
        }
        scaffold.body.apply {
            addView(settingsEntryRow(getString(R.string.section_albums), sortSummaryText()) {
                openSettingsSubpage(Page.SETTINGS_GALLERY, buildGallerySettingsPage())
            })
            addView(settingsEntryRow(getString(R.string.section_interaction), crownSummary) {
                openSettingsSubpage(Page.SETTINGS_CROWN, buildCrownSettingsPage())
            })
            addView(settingsEntryRow(getString(R.string.appearance), themeSummary) {
                openSettingsSubpage(Page.SETTINGS_APPEARANCE, buildAppearanceSettingsPage())
            })
            addView(settingsEntryRow(getString(R.string.section_language), langSummary) {
                openSettingsSubpage(Page.SETTINGS_LANGUAGE, buildLanguageSettingsPage())
            })
            addView(settingsEntryRow(getString(R.string.storage), storageStatusText()) {
                openSettingsSubpage(Page.SETTINGS_STORAGE, buildStorageSettingsPage())
            })
            addView(settingsEntryRow(getString(R.string.section_about), currentVersionLabel()) {
                openSettingsSubpage(Page.ABOUT, buildAboutPage())
            })
        }
        return scaffold.page
    }

    private fun buildGallerySettingsPage(): View {
        val scaffold = ui.scrollPage(title = getString(R.string.section_albums), leadingAction = backButton())
        scaffold.body.apply {
            addView(settingCard(getString(R.string.home_albums), getString(R.string.home_albums_summary)) { showAlbumSelection(Page.SETTINGS) })
            addView(settingCard(getString(R.string.new_album), getString(R.string.new_album_summary)) { ensureWriteAccess { newAlbum() } })
            addView(switchCard(getString(R.string.enable_manga_mode), mangaMode) {
                prefs.edit().putBoolean("mangaMode", it).apply()
            })
            addView(switchCard(getString(R.string.scan_hidden_files), prefs.getBoolean("hidden", false)) {
                prefs.edit().putBoolean("hidden", it).apply()
                scan()
            })
            addView(TextView(widgetContext).apply {
                text = getString(R.string.scan_hidden_files_summary)
                textSize = tokens.dimensions.captionSp.toFloat()
                setTextColor(tokens.colors.muted)
                setPaddingRelative(dp(tokens.dimensions.spaceMd), 0, dp(tokens.dimensions.spaceMd), dp(tokens.dimensions.spaceXs))
            })
            val initialSortSummary = sortSummaryText()
            val sortRow = settingCard(getString(R.string.sort_order), initialSortSummary) { showSortDialog() }
            sortSummaryView = findTextViewByText(sortRow, initialSortSummary)
            addView(sortRow)
            addView(settingCard(getString(R.string.rescan), getString(R.string.rescan_summary)) { scan(); toast(getString(R.string.scanning)) })
        }
        return scaffold.page
    }

    private fun buildCrownSettingsPage(): View {
        val scaffold = ui.scrollPage(title = getString(R.string.section_interaction), leadingAction = backButton())
        val modes = listOf(CrownMode.STANDARD, CrownMode.VERTICAL_WHEEL, CrownMode.ROTARY_ENCODER)
        scaffold.body.apply {
            addView(switchCard(getString(R.string.crown_zoom), prefs.getBoolean("crownZoom", true)) {
                prefs.edit().putBoolean("crownZoom", it).apply()
                crownPages.reset()
            })
            addView(ui.radioGroup(
                listOf(
                    getString(R.string.crown_mode_standard),
                    getString(R.string.crown_mode_wheel),
                    getString(R.string.crown_mode_rotary),
                ),
                modes.indexOf(crownMode).coerceAtLeast(0),
            ) { idx ->
                prefs.edit().putString("crownMode", modes[idx].name.lowercase()).apply()
                crownDispatcher = CrownDispatcher(mode = crownMode, pixelsPerUnit = currentCrownPixelsPerUnit())
                syncCrownTarget()
            })
            addView(crownSensitivityControl())
        }
        return scaffold.page
    }

    private fun buildAppearanceSettingsPage(): View {
        val scaffold = ui.scrollPage(title = getString(R.string.appearance), leadingAction = backButton())
        scaffold.body.apply {
            addView(themeCard())
            addView(switchCard(getString(R.string.motion_enabled), motionEnabled) {
                prefs.edit().putBoolean("motionEnabled", it).apply()
            })
            addView(switchCard(getString(R.string.home_swipe_preview), homeSwipePreview) {
                prefs.edit().putBoolean("homeSwipePreview", it).apply()
            })
        }
        return scaffold.page
    }

    private fun buildLanguageSettingsPage(): View {
        val scaffold = ui.scrollPage(title = getString(R.string.section_language), leadingAction = backButton())
        val options = listOf("system", "zh", "en")
        scaffold.body.addView(ui.radioGroup(
            listOf(getString(R.string.lang_system), getString(R.string.lang_zh), getString(R.string.lang_en)),
            options.indexOf(languageTag).coerceAtLeast(0),
        ) { idx ->
            val next = options[idx]
            if (next != languageTag) {
                prefs.edit().putString("language", next).apply()
                recreate()
            }
        })
        return scaffold.page
    }

    private fun buildStorageSettingsPage(): View {
        val scaffold = ui.scrollPage(title = getString(R.string.storage), leadingAction = backButton())
        scaffold.body.apply {
            addView(settingCard(getString(R.string.storage), storageStatusText()) {
                if (!hasGalleryReadAccess()) ensurePermissionAndScan()
            })
            if (Build.VERSION.SDK_INT >= 30) {
                addView(ui.sectionHeader(getString(R.string.storage_optional_all_files)))
                addView(settingCard(
                    getString(R.string.full_access),
                    if (Environment.isExternalStorageManager()) getString(R.string.storage_status_full) else getString(R.string.open_settings),
                ) { requestAllFilesAccess() })
                addView(TextView(widgetContext).apply {
                    text = "${getString(R.string.storage_optional_tip)}\n${getString(R.string.storage_permission_adb_cmd)}"
                    textSize = tokens.dimensions.captionSp.toFloat()
                    setTextColor(tokens.colors.muted)
                    setPaddingRelative(dp(tokens.dimensions.spaceMd), 0, dp(tokens.dimensions.spaceMd), dp(tokens.dimensions.spaceXs))
                })
                addView(ui.button(getString(R.string.copy_command), MiniButtonStyle.SECONDARY) {
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.storage_optional_all_files), getString(R.string.storage_permission_adb_cmd)))
                    toast(getString(R.string.copied))
                })
            }
        }
        return scaffold.page
    }

    private fun buildAboutPage(): View {
        val scaffold = ui.scrollPage(title = getString(R.string.section_about), leadingAction = backButton())
        val d = tokens.dimensions
        val pad = dp(d.spaceMd)
        val card = ui.column(d.spaceXs).apply {
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = dp(d.radius).toFloat()
                setColor(tokens.colors.surface)
            }
            addView(TextView(widgetContext).apply {
                text = getString(R.string.app_name)
                textSize = d.bodySp.toFloat()
                setTextColor(tokens.colors.onSurface)
                setTypeface(typeface, Typeface.BOLD)
            })
            listOf(
                currentVersionLabel(),
                getString(R.string.about_framework),
                getString(R.string.about_package, packageName),
                getString(R.string.about_license),
                getString(R.string.about_privacy),
            ).forEach { line ->
                addView(TextView(widgetContext).apply {
                    text = line
                    textSize = d.captionSp.toFloat()
                    setTextColor(tokens.colors.muted)
                })
            }
        }
        scaffold.body.addView(card)
        scaffold.body.addView(ui.button(getString(R.string.check_for_updates)) { openReleases() })
        return scaffold.page
    }

    private fun currentPhotoTitle(): String {
        val pic = viewerPics.getOrNull(viewerIndex) ?: return getString(R.string.more_actions)
        return if (pic.path.startsWith("content:")) {
            viewer?.contentDescription?.toString()?.takeIf { it.isNotBlank() } ?: getString(R.string.more_actions)
        } else {
            File(pic.path).name.ifBlank { getString(R.string.more_actions) }
        }
    }

    private fun photoActionTypes(): List<PhotoAction> = buildList {
        add(PhotoAction.COPY)
        add(PhotoAction.MOVE)
        viewerPics.getOrNull(viewerIndex)?.let { pic ->
            if (canRenamePhoto(pic)) add(PhotoAction.RENAME)
        }
        if (mangaViewer == null) add(PhotoAction.ROTATE)
        if (!isExternal) add(PhotoAction.SET_COVER)
        viewerPics.getOrNull(viewerIndex)?.let { pic ->
            if (photoVisibilityTarget(pic, hide = true) != null) add(PhotoAction.HIDE)
            else if (photoVisibilityTarget(pic, hide = false) != null) add(PhotoAction.PUBLISH)
        }
        add(PhotoAction.DELETE)
    }

    private fun populateActionsBody(body: LinearLayout, types: List<PhotoAction>) {
        body.removeAllViews()
        val pic = viewerPics.getOrNull(viewerIndex)
        val deleteCap = pic?.let { mediaOps.deleteCapability(it.path) }
        val readOnlyExternal = isExternal && (
            deleteCap == ExternalDeleteCapability.UNSUPPORTED_READ_ONLY ||
                deleteCap == ExternalDeleteCapability.UNSAFE
        )
        types.forEach { action ->
            val style = if (action == PhotoAction.DELETE) MiniButtonStyle.DANGER else MiniButtonStyle.SECONDARY
            val disabled = readOnlyExternal && (action == PhotoAction.DELETE || action == PhotoAction.MOVE)
            body.addView(
                ui.button(getString(action.labelRes), style) { runAction(action) }.apply { isEnabled = !disabled },
                LinearLayout.LayoutParams(-1, -2),
            )
        }
        if (readOnlyExternal) {
            body.addView(TextView(widgetContext).apply {
                text = getString(R.string.delete_unsupported_readonly)
                textSize = tokens.dimensions.captionSp.toFloat()
                setTextColor(tokens.colors.muted)
                setPaddingRelative(dp(tokens.dimensions.spaceMd), dp(tokens.dimensions.spaceXs), dp(tokens.dimensions.spaceMd), 0)
            })
        }
        cachedActionsSignature = types
    }

    private fun buildActionsPage(activate: Boolean = true): View =
        actionsPage(activate = activate, deferButtonsIfCold = false)

    private fun actionButtonsPage(title: CharSequence, actions: List<MiniAction>): View {
        val scaffold = ui.actionPage(
            actions = actions,
            title = title,
            leadingAction = backButton(),
        )
        actionsScroll = scaffold.scroll
        actionsBody = scaffold.body
        return scaffold.page
    }

    private fun buildAlbumActionsPage(folder: String): View {
        page = Page.ALBUM_ACTIONS
        albumActionFolder = folder
        val source = File(folder)
        val hidden = source.name.startsWith('.')
        val isPinned = folder in pinnedAlbums()
        val actions = buildList {
            add(MiniAction(getString(if (isPinned) R.string.album_unpin else R.string.album_pin), MiniButtonStyle.SECONDARY) {
                val updated = togglePinnedAlbum(pinnedAlbums(), folder)
                savePinnedAlbums(updated)
                albumsSelectionDirty = true
                toast(getString(if (isPinned) R.string.album_unpinned else R.string.album_pinned))
                albumActionFolder = null
                returnToAlbums()
            })
            if (albumFolders.canEdit(source)) {
                add(MiniAction(getString(R.string.album_rename), MiniButtonStyle.SECONDARY) { promptAlbumRename(source) })
                add(MiniAction(getString(if (hidden) R.string.album_publish else R.string.album_hide), MiniButtonStyle.SECONDARY) {
                    val name = if (hidden) source.name.trimStart('.') else ".${source.name}"
                    if (validAlbumFolderName(name)) runAlbumFolderEdit(source, File(source.parentFile, name))
                    else toast(getString(R.string.invalid_album_name))
                })
            }
            if (getCoverPath(folder) != null) {
                add(MiniAction(getString(R.string.album_reset_cover), MiniButtonStyle.SECONDARY) {
                    coverPrefs.edit().remove(folder).apply()
                    albumActionFolder = null
                    returnToAlbums()
                })
            }
            if (albumFolders.canMoveToPictures(source)) {
                add(MiniAction(getString(R.string.album_move_pictures), MiniButtonStyle.SECONDARY) {
                    runAlbumFolderEdit(source, File(albumFolders.pictures, source.name))
                })
            }
            if (albumFolders.canEdit(source)) {
                add(MiniAction(getString(R.string.action_delete), MiniButtonStyle.DANGER) { confirmAlbumDelete(source) })
            }
        }
        return actionButtonsPage(albumName(folder), actions)
    }

    private fun confirmAlbumDelete(source: File) = showMiniDialog(
        title = R.string.album_delete_title,
        messageText = getString(R.string.album_delete_message, albumName(source.path)),
        actions = listOf(
            MiniAction(getString(R.string.action_delete), MiniButtonStyle.DANGER) { runAlbumFolderEdit(source, null) },
            MiniAction(getString(R.string.cancel), MiniButtonStyle.SECONDARY) {},
        ),
    )

    private fun promptAlbumRename(source: File) {
        val input = ui.textField(initialText = source.name, hint = getString(R.string.album_name)).apply {
            selectAll()
        }
        var dialogRef: Dialog? = null
        dialogRef = showMiniDialog(
            title = R.string.album_rename,
            content = input,
            actions = listOf(
                MiniAction(getString(R.string.album_rename), MiniButtonStyle.PRIMARY, dismissOnClick = false) {
                    val name = input.text.toString().trim()
                    when {
                        name == source.name -> dialogRef?.dismiss()
                        !validAlbumFolderName(name) -> input.error = getString(R.string.invalid_album_name)
                        else -> {
                            dialogRef?.dismiss()
                            runAlbumFolderEdit(source, File(source.parentFile, name))
                        }
                    }
                },
                MiniAction(getString(R.string.cancel), MiniButtonStyle.SECONDARY) {},
            ),
        )
    }

    private fun runAlbumFolderEdit(source: File, destination: File?) {
        if (albumEditInProgress || photoVisibilityInProgress || photoFileOpInProgress) return
        ensureWriteAccess {
            if (albumActionFolder != source.path || page != Page.ALBUM_ACTIONS ||
                albumEditInProgress || photoVisibilityInProgress || photoFileOpInProgress) return@ensureWriteAccess
            albumEditInProgress = true
            AppExecutors.submitWrite {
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
                                    returnToAlbums()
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
        val staleCoverKeys = mutableListOf<String>()
        for ((folder, photos) in albums) {
            val newFolder = relocatedAlbumPath(folder, source, destination)
            if (newFolder != folder) {
                photos.forEach { staleCoverKeys += it.path }
            }
            if (newFolder == null || (!includeHidden && hasHiddenPathComponent(newFolder))) continue
            snapshot[newFolder] = if (newFolder == folder) photos.toMutableList() else photos.mapNotNullTo(mutableListOf()) { photo ->
                val newPath = relocatedAlbumPath(photo.path, source, destination) ?: return@mapNotNullTo null
                photo.copy(path = newPath, folder = newFolder)
            }
        }
        staleCoverKeys.forEach { coverCache.remove(it) }
        albums.clear()
        albums.putAll(snapshot)
        AppExecutors.submitWrite { galleryCache.save(snapshot) }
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
        mangaProgressPrefs.edit().apply {
            for ((folder, value) in mangaProgressPrefs.all) {
                val newFolder = relocatedAlbumPath(folder, source, destination)
                if (newFolder == folder) continue
                remove(folder)
                val decoded = (value as? String)?.let(::decodeMangaProgress) ?: continue
                val remapped = remapMangaProgress(decoded, source, destination)
                if (newFolder != null && remapped != null) {
                    putString(newFolder, encodeMangaProgress(remapped))
                }
            }
            apply()
        }
        if (prefs.contains(HOME_SEL_KEY)) {
            val old = homeSelectedFolders()
            val updated = old.mapNotNull { relocatedAlbumPath(it, source, destination) }.toSet()
            if (updated != old) prefs.edit().putString(HOME_SEL_KEY, JSONArray(updated.toList()).toString()).apply()
        }
        if (prefs.contains(PINNED_ALBUMS_KEY)) {
            val oldPinned = pinnedAlbums()
            val updatedPinned = remapPinnedAlbums(oldPinned, source, destination)
            if (updatedPinned != oldPinned) savePinnedAlbums(updatedPinned)
        }
    }

    private var viewerHost: FrameLayout? = null
    private var viewerTransitionGeneration = 0L
    private var viewerTransitionDirection = 0
    private var imageLoadGeneration = 0L
    private var currentPhotoPreview: ActivePhotoPreview? = null
    private var pendingViewerIndex: Int? = null
    private var detailRequestGeneration = 0L
    private var detailRequestFuture: java.util.concurrent.Future<*>? = null
    private val detailRequestHandler = Handler(Looper.getMainLooper())
    private var detailRequestRunnable: Runnable? = null

    private var viewerOverlayVisible = false
    private var viewerOverlayBar: LinearLayout? = null
    private var viewerCounterView: TextView? = null

    private fun saveCurrentMangaProgress() {
        val manga = mangaViewer ?: return
        if (isExternal) return
        val folder = viewerPics.firstOrNull()?.folder?.takeIf { it.isNotBlank() } ?: return
        val progress = manga.currentProgress() ?: return
        mangaProgressPrefs.edit().putString(folder, encodeMangaProgress(progress)).apply()
    }

    private fun viewerOverlayIcon(iconRes: Int, descriptionRes: Int, onClick: () -> Unit): ImageButton =
        ImageButton(this).apply {
            val size = (dp(tokens.dimensions.touchMin) * 0.75f).roundToInt()
            val pad = (size - dp(24)).coerceAtLeast(0) / 2
            layoutParams = LinearLayout.LayoutParams(size, size)
            setPadding(pad, pad, pad, pad)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = getString(descriptionRes)
            if (Build.VERSION.SDK_INT >= 26) tooltipText = getString(descriptionRes)
            setImageDrawable(getDrawable(iconRes))
            imageTintList = ColorStateList.valueOf(0xFFF1F4F7.toInt())
            backgroundTintList = null
            val focusStroke = dp(2).coerceAtLeast(1)
            val focusState = ColorStateList(
                arrayOf(
                    intArrayOf(-android.R.attr.state_enabled),
                    intArrayOf(android.R.attr.state_focused),
                    intArrayOf(),
                ),
                intArrayOf(Color.TRANSPARENT, tokens.colors.focus, Color.TRANSPARENT),
            )
            val content = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(focusStroke, focusState)
            }
            background = RippleDrawable(
                ColorStateList.valueOf(0x33FFFFFF),
                content,
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.WHITE)
                },
            )
            stateListAnimator = null
            elevation = 0f
            isFocusable = true
            setOnClickListener { onClick() }
        }

    private fun wrapWithViewerOverlay(host: FrameLayout): View {
        val container = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        container.addView(host, FrameLayout.LayoutParams(-1, -1))
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(tokens.dimensions.touchMin)
            val horizontalPad = dp(tokens.dimensions.spaceSm)
            val verticalPad = dp(tokens.dimensions.spaceXs)
            setPaddingRelative(horizontalPad, verticalPad, horizontalPad, verticalPad)
            background = GradientDrawable().apply {
                setColor(Color.argb(0xCC, 0x10, 0x12, 0x14))
                cornerRadius = dp(tokens.dimensions.radius).toFloat()
            }
            addView(viewerOverlayIcon(R.drawable.ic_back, R.string.back) { onBackPressed() })
            val counter = TextView(this@MainActivity).apply {
                textSize = tokens.dimensions.captionSp.toFloat()
                setTextColor(0xFFF1F4F7.toInt())
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            viewerCounterView = counter
            addView(counter, LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginStart = dp(tokens.dimensions.spaceXs)
                marginEnd = dp(tokens.dimensions.spaceXs)
            })
            addView(viewerOverlayIcon(R.drawable.ic_more, R.string.more_actions) {
                if (!animating && page == Page.VIEWER) animateSlideToActions()
            })
            isClickable = true
            isFocusable = false
            visibility = if (viewerOverlayVisible) View.VISIBLE else View.GONE
            alpha = if (viewerOverlayVisible) 1f else 0f
        }
        viewerOverlayBar = bar
        val overlayLp = FrameLayout.LayoutParams(-1, -2, Gravity.TOP)
        container.addView(bar, overlayLp)
        container.setOnApplyWindowInsetsListener { _, insets ->
            val left: Int
            val top: Int
            val right: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                left = safe.left
                top = safe.top
                right = safe.right
            } else {
                @Suppress("DEPRECATION")
                val safeCutout = if (Build.VERSION.SDK_INT >= 28) {
                    insets.displayCutout?.let { Triple(it.safeInsetLeft, it.safeInsetTop, it.safeInsetRight) }
                } else null
                @Suppress("DEPRECATION")
                left = maxOf(insets.stableInsetLeft, safeCutout?.first ?: 0)
                @Suppress("DEPRECATION")
                top = maxOf(insets.stableInsetTop, safeCutout?.second ?: 0)
                @Suppress("DEPRECATION")
                right = maxOf(insets.stableInsetRight, safeCutout?.third ?: 0)
            }
            val cfg = resources.configuration
            val widthPx = container.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val heightPx = container.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            val shortSide = min(widthPx, heightPx)
            val baseX = if (cfg.isScreenRound) (shortSide * 0.14f).roundToInt() else dp(tokens.dimensions.spaceSm)
            val baseY = if (cfg.isScreenRound) (shortSide * 0.10f).roundToInt() else dp(tokens.dimensions.spaceSm)
            overlayLp.setMargins(max(left, baseX), max(top, baseY), max(right, baseX), 0)
            bar.layoutParams = overlayLp
            insets
        }
        updateViewerCounter()
        return container
    }

    private fun toggleViewerOverlay() {
        val bar = viewerOverlayBar ?: return
        viewerOverlayVisible = !viewerOverlayVisible
        bar.animate().cancel()
        val fadeMs = tokens.motion.stateFadeMs.toLong()
        if (!MiniTransitions.isEnabled(this) || fadeMs <= 0L) {
            bar.alpha = if (viewerOverlayVisible) 1f else 0f
            bar.visibility = if (viewerOverlayVisible) View.VISIBLE else View.GONE
            return
        }
        if (viewerOverlayVisible) {
            bar.visibility = View.VISIBLE
            bar.animate()
                .alpha(1f)
                .setDuration(fadeMs)
                .setInterpolator(MiniTransitions.interpolator(tokens.motion.standardEasing))
                .withEndAction(null)
                .start()
        } else {
            bar.animate()
                .alpha(0f)
                .setDuration(fadeMs)
                .setInterpolator(MiniTransitions.interpolator(tokens.motion.standardEasing))
                .withEndAction { if (!viewerOverlayVisible) bar.visibility = View.GONE }
                .start()
        }
    }

    private fun updateViewerCounter() {
        val counter = viewerCounterView ?: return
        if (isExternal || viewerPics.isEmpty()) {
            counter.text = ""
        } else {
            counter.text = getString(R.string.page_counter, viewerIndex + 1, viewerPics.size)
        }
    }

    private fun buildViewerPage(
        activate: Boolean = true,
        applyBars: Boolean = true,
        preservePreviews: Boolean = false,
        fallbackHostSize: Pair<Int, Int>? = null,
    ): View {
        cancelViewerLoads(abortInFlight = true)
        currentPhotoPreview = null
        if (!preservePreviews) clearViewerPrefetch()
        cancelViewerTransition()
        viewerHost = null
        viewerOverlayBar = null
        viewerCounterView = null
        viewerUri = null
        viewerSupportsDetail = false
        photoTouchActive = false
        queuedViewerSteps = 0
        lastPageDirection = 1
        crownPages.reset()
        if (mangaMode && !isExternal) return buildMangaViewerPage(activate = activate, applyBars = applyBars)
        mangaViewer = null
        if (activate) page = Page.VIEWER
        if (applyBars) applySystemBars(true)
        val host = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        viewerHost = host
        val photo = newViewerPhoto()
        host.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (viewerHost === host && (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop)) {
                val waiters = awaitingViewerPreviews.values.toList()
                awaitingViewerPreviews.clear()
                cancelViewerTransition()
                prefetchViewerNeighbors()
                waiters.forEach { it(null) }
            }
        }
        viewer = photo
        host.addView(photo, FrameLayout.LayoutParams(-1, -1))
        loadViewerImage(photo, viewerIndex, rotation, fallbackHostSize = fallbackHostSize)
        scheduleActionsWarmup()
        return wrapWithViewerOverlay(host)
    }

    private fun bindViewerInteractions(photo: PhotoView) {
        photo.onSingleTap = ::toggleViewerOverlay
        photo.onPageDrag = if (isExternal) null else { offset -> trackPhotoDrag(photo, offset) }
        photo.onPageRelease = if (isExternal) null else { step -> finishPhotoDrag(photo, step) }
        photo.onPhotoTouch = if (isExternal) null else { active ->
            photoTouchActive = active
            if (!active) drainViewerSteps()
        }
    }

    private fun bindViewerImage(photo: PhotoView, uri: Uri, metadata: ImageMetadata, drawable: Drawable?, rotationForLoad: Float) {
        val supportsRegionDetail = drawable !is Animatable
        viewerUri = uri
        viewerSupportsDetail = supportsRegionDetail
        photo.setPlaybackActive(activityResumed)
        photo.setImageSource(metadata.width, metadata.height, metadata.orientation, supportsRegionDetail)
        photo.setDrawable(drawable)
        photo.setPhotoRotation(rotationForLoad)
        bindViewerInteractions(photo)
        photo.onViewportChanged = if (supportsRegionDetail) {
            { request -> requestDetailRegion(photo, uri, request) }
        } else null
        updateViewerCounter()
        if (supportsRegionDetail) photo.requestDetailUpdate()
    }

    private fun requestDetailRegion(photo: PhotoView, uri: Uri, request: DetailRequest) {
        if (page != Page.VIEWER || pendingViewerIndex != null || photo !== viewer || photo.hasDetailFor(request)) return
        detailRequestGeneration++
        val generation = detailRequestGeneration
        detailRequestRunnable?.let(detailRequestHandler::removeCallbacks)
        detailRequestFuture?.cancel(true)
        val task = Runnable {
            detailRequestFuture = viewerIo.submit {
                if (Thread.currentThread().isInterrupted) return@submit
                val bitmap = decoderHelper.decodeRegion(uri, request.sourceRect, request.sample) ?: return@submit
                if (isFinishing || isDestroyed || Thread.currentThread().isInterrupted) return@submit
                runOnUiThread {
                    if (generation != detailRequestGeneration || photo !== viewer || isFinishing || isDestroyed) {
                        return@runOnUiThread
                    }
                    photo.setDetailBitmap(bitmap, request.sourceRect, request.sample)
                }
            }
        }
        detailRequestRunnable = task
        detailRequestHandler.postDelayed(task, 90L)
    }

    private fun buildMangaViewerPage(activate: Boolean = true, applyBars: Boolean = true): View {
        if (activate) page = Page.VIEWER
        if (applyBars) applySystemBars(true)
        val host = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        viewerHost = host
        val pages = naturalImageOrder(viewerPics)
        val folder = pages.firstOrNull()?.folder
        val saved = folder?.let { decodeMangaProgress(mangaProgressPrefs.getString(it, null)) }
        val (restoredIndex, restoredOffsetRatio) = if (saved != null) {
            resolveMangaRestore(pages, saved)
        } else {
            val previousPath = viewerPics.getOrNull(viewerIndex)?.path
            val fallback = previousPath?.let { p -> pages.indexOfFirst { it.path == p } }?.takeIf { it >= 0 } ?: 0
            fallback to 0f
        }
        viewerPics = pages
        viewerIndex = restoredIndex
        viewer = null
        viewerUri = null
        viewerSupportsDetail = false
        val manga = MangaView(
            this,
            pages,
            viewerIo,
            readMetrics = { pic ->
                val metadata = decoderHelper.readImageMetadata(Uri.fromFile(File(pic.path)))
                val oriented = orientedSize(metadata.width, metadata.height, metadata.orientation)
                MangaPageMetrics(oriented.first, oriented.second)
            },
            loadBitmap = { pic, targetWidth -> decoderHelper.decodeMangaBitmap(pic, targetWidth) },
            initialPage = restoredIndex,
            initialPageOffsetRatio = restoredOffsetRatio,
            motion = tokens.motion,
        )
        mangaViewer = manga
        manga.onSingleTap = ::toggleViewerOverlay
        manga.onPageChanged = { index ->
            if (index in viewerPics.indices) {
                viewerIndex = index
                updateViewerCounter()
                saveCurrentMangaProgress()
            }
        }
        manga.onScrollIdle = ::saveCurrentMangaProgress
        host.addView(manga, FrameLayout.LayoutParams(-1, -1))
        scheduleActionsWarmup()
        return wrapWithViewerOverlay(host)
    }

    private fun showExternal(uri: Uri) {
        discardViewerCache()
        discardActionsCache()
        previousPage = Page.ALBUMS
        viewerOverlayVisible = false
        viewerPics = listOf(Pic(uri.toString(), "", 0L, 0L))
        viewerIndex = 0
        rotation = 0f
        replaceContent(buildViewerPage())
    }

    private fun showViewer(list: List<Pic>, index: Int, from: Page) {
        val current = stableRoot.getChildAt(stableRoot.childCount - 1)
        if (current != null) {
            if (from == Page.ALBUMS && page == Page.ALBUMS) cachedAlbumsPage = current
            else if (from == Page.SETTINGS && page == Page.SETTINGS) cachedSettingsPage = current
        }
        discardViewerCache()
        discardActionsCache()
        previousPage = from
        viewerOverlayVisible = false
        viewerPics = list
        viewerIndex = index
        rotation = 0f
        animateSlideInFromX(buildViewerPage(applyBars = false)) {
            if (page == Page.VIEWER) applySystemBars(true)
        }
    }

    private fun showPhotoView() {
        if (page != Page.ACTIONS && page != Page.PICK_ALBUM) previousPage = page
        replaceContent(buildViewerPage())
    }

    // ══════════════════════════════════════════════════════════════════
    //  ALBUM PICKER (for copy / move)
    // ══════════════════════════════════════════════════════════════════

    private fun showAlbumPicker() {
        if (page == Page.ACTIONS) {
            cachedActionsPage = stableRoot.getChildAt(stableRoot.childCount - 1)
        }
        scan()
        applySystemBars(false)
        animateSlideInFromX(buildAlbumPickerPage())
    }

    private fun rebuildAlbumPicker() {
        if (page != Page.PICK_ALBUM) return
        val body = pickerBody ?: run {
            replaceContent(buildAlbumPickerPage())
            return
        }
        val currentFolder = viewerPics.getOrNull(viewerIndex)?.folder
        val filtered = albums.filterKeys { pendingFileOp != PhotoAction.MOVE || it != currentFolder }
        val destinations = sortAlbums(filtered, albumSortMode, pinnedAlbums())
        val destinationKeys = destinations.map { it.first }.toSet()
        if (destinations.isEmpty()) {
            body.removeAllViews()
            pickerRows.clear()
            val empty = pickerEmptyView ?: ui.status(MiniStatus.EMPTY, getString(R.string.no_destination_albums))
                .also { pickerEmptyView = it }
            body.addView(empty)
            return
        }
        pickerEmptyView?.let { if (it.parent === body) body.removeView(it) }
        val stale = pickerRows.keys.filter { it !in destinationKeys }
        stale.forEach { folder ->
            pickerRows.remove(folder)?.let { if (it.parent === body) body.removeView(it) }
        }
        var insertIndex = 0
        for ((folder, photos) in destinations) {
            val row = pickerRows[folder] ?: pickerAlbumRow(folder, photos).also { pickerRows[folder] = it }
            if (row.parent !== body) {
                body.addView(row, insertIndex)
            } else if (body.indexOfChild(row) != insertIndex) {
                body.removeView(row)
                body.addView(row, insertIndex)
            }
            insertIndex++
        }
    }

    private fun rebuildAlbumSelection() {
        if (page != Page.SELECT_ALBUMS) return
        val body = selectBody ?: run {
            replaceContent(buildAlbumSelectionPage())
            return
        }
        val currentSel = homeSelectedFolders().toMutableSet()
        if (albums.isEmpty()) {
            body.removeAllViews()
            selectRows.clear()
            val empty = selectEmptyView ?: ui.status(MiniStatus.EMPTY, getString(R.string.no_albums))
                .also { selectEmptyView = it }
            body.addView(empty)
            return
        }
        selectEmptyView?.let { if (it.parent === body) body.removeView(it) }
        val stale = selectRows.keys.filter { it !in albums.keys }
        stale.forEach { folder ->
            selectRows.remove(folder)?.let { if (it.parent === body) body.removeView(it) }
        }
        val sortedFolders = sortAlbums(albums, albumSortMode, pinnedAlbums()).map { it.first }
        var insertIndex = 0
        for (folder in sortedFolders) {
            val existing = selectRows[folder]
            val row = if (existing != null) {
                existing.setTitle(albumName(folder))
                existing.isChecked = folder in currentSel
                existing
            } else {
                createAlbumSelectionRow(folder, currentSel).also { selectRows[folder] = it }
            }
            if (row.parent !== body) {
                body.addView(row, insertIndex)
            } else if (body.indexOfChild(row) != insertIndex) {
                body.removeView(row)
                body.addView(row, insertIndex)
            }
            insertIndex++
        }
    }

    private fun buildAlbumPickerPage(): View {
        page = Page.PICK_ALBUM
        val currentFolder = viewerPics.getOrNull(viewerIndex)?.folder
        val scaffold = ui.scrollPage(
            title = getString(R.string.choose_destination_album),
            leadingAction = backButton(),
        )
        pickerScroll = scaffold.scroll
        pickerBody = scaffold.body
        pickerRows.clear()
        pickerEmptyView = null
        val filtered = albums.filterKeys { pendingFileOp != PhotoAction.MOVE || it != currentFolder }
        val destinations = sortAlbums(filtered, albumSortMode, pinnedAlbums())
        if (destinations.isEmpty()) {
            val empty = ui.status(MiniStatus.EMPTY, getString(R.string.no_destination_albums))
            pickerEmptyView = empty
            scaffold.body.addView(empty)
        } else {
            destinations.forEach { (folder, photos) ->
                val row = pickerAlbumRow(folder, photos)
                pickerRows[folder] = row
                scaffold.body.addView(row)
            }
        }
        return scaffold.page
    }

    private fun pickerAlbumRow(folder: String, photos: List<Pic>): View {
        val size = dp(36)
        val placeholderColor = tokens.colors.outline
        val thumbnail = ImageView(this@MainActivity).apply {
            layoutParams = ViewGroup.LayoutParams(size, size)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(placeholderColor)
        }
        loadCover(coverPath(folder, photos)) { drawable, fromCache ->
            thumbnail.setImageDrawable(wrapCoverTransition(placeholderColor, drawable, fromCache))
        }
        return ui.itemRow(title = albumName(folder), leading = thumbnail) {
            if (!photoFileOpInProgress && !albumEditInProgress && !photoVisibilityInProgress) {
                executeFileOp(folder)
            }
        }
    }

    private fun executeFileOp(targetFolder: String) {
        if (photoFileOpInProgress || albumEditInProgress || photoVisibilityInProgress) return
        val op = pendingFileOp ?: return
        val pic = viewerPics.getOrNull(viewerIndex) ?: return
        if (op == PhotoAction.MOVE && targetFolder == pic.folder) return
        pendingFileOp = null
        photoFileOpInProgress = true
        val srcPath = pic.path
        val srcFolder = pic.folder

        fileIo.execute {
            var copiedPic: Pic? = null
            var keepEmptyAlbum = false
            val (result, errorDetails) = try {
                check(op == PhotoAction.COPY || op == PhotoAction.MOVE)
                val srcName = mediaOps.resolveDisplayName(srcPath)
                val dest = mediaOps.copy(targetFolder, srcPath, srcName)
                    ?: throw IOException(getString(R.string.file_write_failed))
                copiedPic = dest
                when {
                    op == PhotoAction.COPY -> FileOpResult.COPIED
                    mediaOps.delete(srcPath) -> {
                        keepEmptyAlbum = srcFolder.isNotEmpty() && File(srcFolder, SIGNATURE).exists()
                        FileOpResult.MOVED
                    }
                    else -> FileOpResult.SOURCE_DELETE_FAILED
                } to null
            } catch (e: Exception) {
                FileOpResult.FAILED to e.localizedMessage
            }
            runOnUiThread {
                photoFileOpInProgress = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                val albumLabel = File(targetFolder).name.ifBlank { getString(R.string.storage) }
                when (result) {
                    FileOpResult.COPIED -> {
                        toast(getString(R.string.copied_to_album, albumLabel))
                        if (copiedPic != null) {
                            applyAlbumPhotoMutation(addedPic = copiedPic)
                        } else {
                            scan()
                        }
                        if (page == Page.PICK_ALBUM || page == Page.ACTIONS) {
                            returnToViewer(invalidateCache = false)
                        }
                    }
                    FileOpResult.MOVED -> {
                        toast(getString(R.string.moved_to_album, albumLabel))
                        if (isExternal) {
                            finish()
                        } else {
                            reconcileRemovedPhotoInViewer(
                                removedPath = srcPath,
                                removedFolder = srcFolder,
                                keepEmptySourceAlbum = keepEmptyAlbum,
                                addedPic = copiedPic,
                            )
                        }
                    }
                    FileOpResult.SOURCE_DELETE_FAILED -> {
                        toast(getString(R.string.move_source_delete_failed))
                        if (copiedPic != null) {
                            applyAlbumPhotoMutation(addedPic = copiedPic)
                        } else {
                            scan()
                        }
                        if (page == Page.PICK_ALBUM || page == Page.ACTIONS) {
                            returnToViewer(invalidateCache = false)
                        }
                    }
                    FileOpResult.FAILED -> {
                        val message = if (op == PhotoAction.COPY) R.string.copy_failed else R.string.move_failed
                        toast(getString(message, errorDetails ?: getString(R.string.unknown_error)))
                        if (page == Page.PICK_ALBUM || page == Page.ACTIONS) {
                            returnToViewer(invalidateCache = false)
                        }
                    }
                }
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════
    //  HOME ALBUM SELECTION
    // ══════════════════════════════════════════════════════════════════

    private fun homeSelectedFolders(): Set<String> {
        val all = prefs.all
        val raw = try { all[HOME_SEL_KEY] as? String } catch (_: Exception) { null }
        if (raw != null) {
            try {
                val arr = JSONArray(raw)
                return (0 until arr.length()).map { arr.getString(it) }.toSet()
            } catch (_: Exception) {}
        }
        return try {
            (all[HOME_SEL_KEY] as? Set<*>)?.filterIsInstance<String>()?.toSet() ?: albums.keys
        } catch (_: Exception) { albums.keys }
    }

    private fun showAlbumSelection(from: Page = page) {
        selectAlbumsFrom = if (from == Page.ALBUMS) Page.ALBUMS else Page.SETTINGS
        val current = stableRoot.getChildAt(stableRoot.childCount - 1)
        if (current != null) {
            if (selectAlbumsFrom == Page.ALBUMS) cachedAlbumsPage = current
            else cachedSettingsPage = current
        }
        applySystemBars(false)
        animateSlideInFromX(buildAlbumSelectionPage())
    }

    private fun createAlbumSelectionRow(folder: String, currentSel: MutableSet<String>): MiniMotionSwitchRow =
        ui.motionSwitchRow(albumName(folder), folder in currentSel) { checked ->
            val updated = homeSelectedFolders().toMutableSet()
            if (checked) updated.add(folder) else updated.remove(folder)
            currentSel.clear()
            currentSel.addAll(updated)
            prefs.edit().putString(HOME_SEL_KEY, JSONArray(updated.toList()).toString()).apply()
            albumsSelectionDirty = true
        }

    private fun buildAlbumSelectionPage(): View {
        page = Page.SELECT_ALBUMS
        val currentSel = homeSelectedFolders().toMutableSet()
        val scaffold = ui.scrollPage(
            title = getString(R.string.choose_home_albums),
            leadingAction = backButton(),
        )
        selectScroll = scaffold.scroll
        selectBody = scaffold.body
        selectRows.clear()
        selectEmptyView = null
        if (albums.isEmpty()) {
            val empty = ui.status(MiniStatus.EMPTY, getString(R.string.no_albums))
            selectEmptyView = empty
            scaffold.body.addView(empty)
        }
        for (folder in sortAlbums(albums, albumSortMode, pinnedAlbums()).map { it.first }) {
            val row = createAlbumSelectionRow(folder, currentSel)
            selectRows[folder] = row
            scaffold.body.addView(row)
        }
        return scaffold.page
    }

    private fun setAsCover() {
        val pic = viewerPics.getOrNull(viewerIndex) ?: return
        coverPrefs.edit().putString(pic.folder, pic.path).apply()
        toast(getString(R.string.cover_set))
    }

    private fun getCoverPath(folder: String): String? = coverPrefs.getString(folder, null)

    private fun currentUri(): Uri {
        val path = viewerPics[viewerIndex].path
        val parsed = Uri.parse(path)
        return if (parsed.scheme != null) parsed else Uri.fromFile(File(path))
    }

    // ══════════════════════════════════════════════════════════════════
    //  ACTIONS
    // ══════════════════════════════════════════════════════════════════

    private fun runAction(action: PhotoAction) {
        if (photoVisibilityInProgress || photoFileOpInProgress) return
        when (action) {
            PhotoAction.ROTATE -> { rotation = (rotation + 90f) % 360f; returnToViewer(invalidateCache = true) }
            PhotoAction.DELETE -> confirmDelete()
            PhotoAction.COPY -> {
                pendingFileOp = action
                if (Build.VERSION.SDK_INT >= 29) showAlbumPicker() else ensureWriteAccess { showAlbumPicker() }
            }
            PhotoAction.MOVE -> {
                pendingFileOp = action
                val pic = viewerPics.getOrNull(viewerIndex)
                val cap = pic?.let { mediaOps.deleteCapability(it.path) }
                if (cap == ExternalDeleteCapability.DIRECT_FILE) ensureWriteAccess { showAlbumPicker() }
                else showAlbumPicker()
            }
            PhotoAction.RENAME -> ensureWriteAccess { promptPhotoRename() }
            PhotoAction.SET_COVER -> setAsCover()
            PhotoAction.HIDE, PhotoAction.PUBLISH -> runPhotoVisibilityChange(hide = action == PhotoAction.HIDE)
        }
    }

    private fun applyAlbumPhotoMutation(
        removedPath: String? = null,
        removedFolder: String? = null,
        addedPic: Pic? = null,
        keepEmptySourceAlbum: Boolean = false,
        replacementPic: Pic? = null,
        replacementIndex: Int? = null,
        refreshCurrentList: Boolean = true,
    ) {
        if (removedPath != null) {
            coverPrefs.edit().apply {
                for ((folder, cover) in coverPrefs.all) {
                    if (cover == removedPath) remove(folder)
                }
                apply()
            }
            if (!removedFolder.isNullOrEmpty()) {
                val savedProgress = decodeMangaProgress(mangaProgressPrefs.getString(removedFolder, null))
                if (savedProgress?.pagePath == removedPath) {
                    mangaProgressPrefs.edit().apply {
                        if (replacementPic != null && replacementIndex != null) {
                            putString(
                                removedFolder,
                                encodeMangaProgress(MangaReadingProgress(replacementPic.path, replacementIndex, 0f)),
                            )
                        } else {
                            remove(removedFolder)
                        }
                        apply()
                    }
                }
            }
        }
        val mutation = applyPhotoMutation(
            current = albums,
            removedPath = removedPath,
            removedFolder = removedFolder,
            addedPic = addedPic,
            includeHidden = prefs.getBoolean("hidden", false),
            keepEmptySourceAlbum = keepEmptySourceAlbum,
        )
        mutation.staleCoverPaths.forEach { coverCache.remove(it) }
        albums.clear()
        albums.putAll(mutation.snapshot)
        albumsSelectionDirty = true
        val snapshot = albums.mapValues { (_, items) -> items.toList() }
        AppExecutors.submitWrite { galleryCache.save(snapshot) }
        if (refreshCurrentList) {
            when (page) {
                Page.ALBUMS -> replaceAlbumsGrid()
                Page.PICK_ALBUM -> rebuildAlbumPicker()
                Page.SELECT_ALBUMS -> rebuildAlbumSelection()
                else -> Unit
            }
        }
    }

    private fun reconcileRemovedPhotoInViewer(
        removedPath: String,
        removedFolder: String,
        keepEmptySourceAlbum: Boolean,
        addedPic: Pic? = null,
    ) {
        val editedIndex = viewerPics.indexOfFirst { it.path == removedPath }
        if (editedIndex < 0) {
            applyAlbumPhotoMutation(
                removedPath = removedPath,
                removedFolder = removedFolder,
                addedPic = addedPic,
                keepEmptySourceAlbum = keepEmptySourceAlbum,
            )
            return
        }
        val selected = viewerIndex == editedIndex
        val updatedPics = viewerPics.toMutableList().apply { removeAt(editedIndex) }
        val nextIndex = when {
            updatedPics.isEmpty() -> null
            selected -> photoIndexAfterRemoval(editedIndex, updatedPics.size)
            viewerIndex > editedIndex -> viewerIndex - 1
            else -> viewerIndex.coerceIn(updatedPics.indices)
        }
        val replacementPic = nextIndex?.let { updatedPics[it] }
        viewerPics = updatedPics
        viewerIndex = nextIndex ?: 0
        if (selected) rotation = 0f

        val inViewerFlow = page == Page.VIEWER || page == Page.ACTIONS || page == Page.PICK_ALBUM
        applyAlbumPhotoMutation(
            removedPath = removedPath,
            removedFolder = removedFolder,
            addedPic = addedPic,
            keepEmptySourceAlbum = keepEmptySourceAlbum,
            replacementPic = replacementPic,
            replacementIndex = nextIndex,
            refreshCurrentList = !inViewerFlow,
        )
        if (!inViewerFlow) return

        if (nextIndex == null) {
            returnToAlbums()
            return
        }

        val manga = mangaViewer
        if (manga != null) {
            if (manga.removePageAt(editedIndex)) {
                viewerIndex = manga.currentPageIndex().coerceIn(viewerPics.indices)
                updateViewerCounter()
                saveCurrentMangaProgress()
                discardActionsCache()
                returnToViewer(invalidateCache = false)
            } else {
                mangaProgressPrefs.edit()
                    .putString(removedFolder, encodeMangaProgress(MangaReadingProgress(updatedPics[nextIndex].path, nextIndex, 0f)))
                    .apply()
                returnToViewer(invalidateCache = true)
            }
            return
        }

        viewerPrefetchWork.remove(removedPath)?.future?.cancel(true)
        viewerPreviewCache.remove(removedPath)?.let(::dropViewerPreview)
        if (!selected) {
            updateViewerCounter()
            prefetchViewerNeighbors()
            discardActionsCache()
            returnToViewer(invalidateCache = false)
            return
        }

        val hostSize = viewerHost?.let { host ->
            if (host.width > 0 && host.height > 0) host.width to host.height else null
        }
        returnToViewer(
            invalidateCache = true,
            preservePreviews = true,
            fallbackHostSize = hostSize,
        )
    }

    private fun photoLocalPath(pic: Pic): String? = if (isExternal) {
        val source = Uri.parse(pic.path)
        if (source.scheme != "file" || !source.authority.isNullOrEmpty()) null else source.path
    } else pic.path

    private fun photoVisibilityTarget(pic: Pic, hide: Boolean): PhotoVisibilityFiles.Target? {
        val path = photoLocalPath(pic) ?: return null
        return photoVisibilityFiles.target(path, hide)
    }

    private fun canRenamePhoto(pic: Pic): Boolean {
        val path = photoLocalPath(pic) ?: return false
        val name = File(path).name
        if (name.isEmpty()) return false
        val probe = if (name.equals("minipic_probe.jpg", ignoreCase = true)) "minipic_probe2.jpg" else "minipic_probe.jpg"
        return photoVisibilityFiles.renameTarget(path, probe) != null
    }

    private fun promptPhotoRename() {
        if (photoVisibilityInProgress || photoFileOpInProgress || albumEditInProgress) return
        val list = viewerPics
        val index = viewerIndex
        val pic = list.getOrNull(index) ?: return
        val path = photoLocalPath(pic) ?: return
        val currentName = File(path).name
        val actionView = stableRoot.getChildAt(0) ?: return
        val openedIntent = intent
        val lastDot = currentName.lastIndexOf('.')
        val input = ui.textField(initialText = currentName, hint = getString(R.string.photo_name)).apply {
            if (lastDot > 0) setSelection(0, lastDot) else selectAll()
        }
        var dialogRef: Dialog? = null
        dialogRef = showMiniDialog(
            title = R.string.action_rename,
            content = input,
            actions = listOf(
                MiniAction(getString(R.string.action_rename), MiniButtonStyle.PRIMARY, dismissOnClick = false) {
                    val trimmed = input.text.toString().trim()
                    when {
                        trimmed == currentName -> dialogRef?.dismiss()
                        else -> {
                            val target = photoVisibilityFiles.renameTarget(path, trimmed)
                            if (target == null) {
                                input.error = getString(R.string.invalid_photo_name)
                            } else {
                                dialogRef?.dismiss()
                                runPhotoRename(target, list, index, pic, actionView, openedIntent)
                            }
                        }
                    }
                },
                MiniAction(getString(R.string.cancel), MiniButtonStyle.SECONDARY) {},
            ),
        )
    }

    private fun runPhotoRename(
        target: PhotoVisibilityFiles.Target,
        list: List<Pic>,
        index: Int,
        pic: Pic,
        actionView: View,
        openedIntent: Intent,
    ) {
        fun stillAtTarget(): Boolean = !isFinishing && !isDestroyed && page == Page.ACTIONS &&
            stableRoot.getChildAt(0) === actionView && viewerPics === list && viewerIndex == index &&
            viewerPics.getOrNull(index) === pic && intent === openedIntent

        if (!stillAtTarget() || photoVisibilityInProgress || albumEditInProgress ||
            photoFileOpInProgress || !hasWriteAccess()
        ) {
            return
        }
        photoVisibilityInProgress = true
        AppExecutors.submitWrite {
            val result = if (hasWriteAccess()) photoVisibilityFiles.rename(target) else null
            runOnUiThread {
                photoVisibilityInProgress = false
                if (isFinishing || isDestroyed || result == null) return@runOnUiThread
                when (result.result) {
                    PhotoVisibilityResult.DONE -> result.photo?.let { updated ->
                        val oldPath = File(updated.folder, target.source.name).path
                        updatePhotoVisibilitySnapshot(oldPath, updated, result.keepEmptyAlbum)
                        reconcilePhotoVisibilityViewer(oldPath, updated, openedIntent, stillAtTarget())
                        val wasHidden = target.source.name.startsWith('.')
                        val isHidden = target.destination.name.startsWith('.')
                        val messageRes = when {
                            !wasHidden && isHidden -> R.string.photo_renamed_hidden
                            wasHidden && !isHidden -> R.string.photo_renamed_published
                            else -> R.string.photo_renamed
                        }
                        toast(getString(messageRes))
                    }
                    PhotoVisibilityResult.CONFLICT -> toast(getString(R.string.photo_visibility_conflict))
                    PhotoVisibilityResult.FAILED -> toast(getString(R.string.photo_rename_failed))
                }
            }
            result?.photo?.let { updated ->
                mediaOps.notifyMediaScanner(File(updated.folder, target.source.name).path, updated.path)
            }
        }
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
            if (!stillAtTarget() || photoVisibilityInProgress || albumEditInProgress ||
                photoFileOpInProgress || !hasWriteAccess()
            ) {
                return@ensureWriteAccess
            }
            photoVisibilityInProgress = true
            AppExecutors.submitWrite {
                val result = if (hasWriteAccess()) photoVisibilityFiles.change(target) else null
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
                    mediaOps.notifyMediaScanner(File(updated.folder, target.source.name).path, updated.path)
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
        val savedProgress = decodeMangaProgress(mangaProgressPrefs.getString(updated.folder, null))
        if (savedProgress?.pagePath == oldPath) {
            mangaProgressPrefs.edit()
                .putString(updated.folder, encodeMangaProgress(savedProgress.copy(pagePath = updated.path)))
                .apply()
        }
        coverCache.remove(oldPath)
        val mutation = applyPhotoMutation(
            current = albums,
            removedPath = oldPath,
            removedFolder = updated.folder,
            addedPic = updated,
            includeHidden = prefs.getBoolean("hidden", false),
            keepEmptySourceAlbum = keepEmptyAlbum,
        )
        mutation.staleCoverPaths.forEach { coverCache.remove(it) }
        albums.clear()
        albums.putAll(mutation.snapshot)
        albumsSelectionDirty = true
        val snapshot = albums.mapValues { (_, items) -> items.toList() }
        AppExecutors.submitWrite { galleryCache.save(snapshot) }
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
        if (visible && selected) {
            viewerUri = Uri.fromFile(File(updated.path))
            viewer?.contentDescription = File(updated.path).name
            currentPhotoPreview = currentPhotoPreview?.let { it.copy(key = it.key.copy(path = updated.path)) }
        }
        if (page == Page.VIEWER || page == Page.ACTIONS) {
            val manga = mangaViewer
            if (!visible && nextIndex != null) {
                viewerPrefetchWork.remove(oldPath)?.future?.cancel(true)
                viewerPreviewCache.remove(oldPath)?.let(::dropViewerPreview)
            }
            when {
                nextIndex == null -> returnToAlbums()
                manga != null && !visible -> {
                    if (manga.removePageAt(editedIndex)) {
                        viewerIndex = manga.currentPageIndex().coerceIn(viewerPics.indices)
                        updateViewerCounter()
                        saveCurrentMangaProgress()
                        discardActionsCache()
                        if (returnFromActions || page == Page.VIEWER) {
                            returnToViewer(invalidateCache = false)
                        }
                    } else {
                        val replacement = viewerPics[nextIndex]
                        mangaProgressPrefs.edit()
                            .putString(updated.folder, encodeMangaProgress(MangaReadingProgress(replacement.path, nextIndex, 0f)))
                            .apply()
                        returnToViewer(invalidateCache = true)
                    }
                }
                manga != null -> {
                    manga.replacePageAt(editedIndex, updated)
                    updateViewerCounter()
                    saveCurrentMangaProgress()
                    discardActionsCache()
                    if (returnFromActions) {
                        returnToViewer(invalidateCache = false)
                    } else if (page == Page.ACTIONS && selected) {
                        val body = cachedActionsScaffold?.body ?: actionsBody
                        if (body != null) {
                            cachedActionsTitleView?.text = currentPhotoTitle()
                            populateActionsBody(body, photoActionTypes())
                        } else {
                            replaceContent(buildActionsPage())
                        }
                    }
                }
                visible && returnFromActions -> {
                    discardActionsCache()
                    returnToViewer(invalidateCache = false)
                }
                returnFromActions -> {
                    val hostSize = viewerHost?.let { host ->
                        if (host.width > 0 && host.height > 0) host.width to host.height else null
                    }
                    returnToViewer(
                        invalidateCache = true,
                        preservePreviews = !visible,
                        fallbackHostSize = hostSize,
                    )
                }
                page == Page.VIEWER && selected -> {
                    if (visible) {
                        restoreViewerBindings()
                    } else {
                        val hostSize = viewerHost?.let { host ->
                            if (host.width > 0 && host.height > 0) host.width to host.height else null
                        }
                        replaceContent(buildViewerPage(preservePreviews = true, fallbackHostSize = hostSize))
                    }
                }
                page == Page.ACTIONS && selected -> {
                    val body = cachedActionsScaffold?.body ?: actionsBody
                    if (body != null) {
                        cachedActionsTitleView?.text = currentPhotoTitle()
                        populateActionsBody(body, photoActionTypes())
                    } else {
                        replaceContent(buildActionsPage())
                    }
                }
            }
        }
    }

    private fun confirmDelete() {
        if (photoFileOpInProgress || albumEditInProgress || photoVisibilityInProgress) return
        val targetPic = viewerPics.getOrNull(viewerIndex) ?: return
        val targetPath = targetPic.path
        val targetFolder = targetPic.folder
        val cap = mediaOps.deleteCapability(targetPath)
        if (cap == ExternalDeleteCapability.UNSUPPORTED_READ_ONLY || cap == ExternalDeleteCapability.UNSAFE) {
            toast(getString(R.string.delete_unsupported_readonly))
            return
        }
        val dialog = ui.confirm(
            getString(R.string.delete_photo_title), getString(R.string.delete_photo_message),
            getString(R.string.action_delete), getString(R.string.cancel), destructive = true,
        ) {
            if (photoFileOpInProgress || albumEditInProgress || photoVisibilityInProgress) return@confirm
            photoFileOpInProgress = true
            AppExecutors.submitWrite {
                val outcome = mediaOps.deleteWithOutcome(targetPath)
                val keepEmptyAlbum = outcome is DeleteOutcome.Deleted &&
                    targetFolder.isNotEmpty() && File(targetFolder, SIGNATURE).exists()
                if (isFinishing || isDestroyed) return@submitWrite
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    when (outcome) {
                        DeleteOutcome.Deleted -> {
                            photoFileOpInProgress = false
                            toast(getString(R.string.photo_deleted))
                            if (isExternal) {
                                MiniHomeExit.finishWithoutTransition(this, removeTask = true)
                            } else {
                                reconcileRemovedPhotoInViewer(
                                    removedPath = targetPath,
                                    removedFolder = targetFolder,
                                    keepEmptySourceAlbum = keepEmptyAlbum,
                                )
                            }
                        }
                        is DeleteOutcome.NeedsConfirmation -> {
                            pendingDeletePic = targetPic
                            try {
                                @Suppress("DEPRECATION")
                                startIntentSenderForResult(outcome.intentSender, deleteConsentRequestCode, null, 0, 0, 0)
                            } catch (_: Exception) {
                                pendingDeletePic = null
                                photoFileOpInProgress = false
                                toast(getString(R.string.photo_delete_failed))
                            }
                        }
                        DeleteOutcome.Failed -> {
                            photoFileOpInProgress = false
                            toast(getString(R.string.photo_delete_failed))
                        }
                    }
                }
            }
        }
        MiniDialogSwipe.attach(dialog, tokens)
        dialogHost.show(dialog)
    }

    // ══════════════════════════════════════════════════════════════════
    //  CROWN  (reuses MiniUI CrownDispatcher for scrollable pages)
    // ══════════════════════════════════════════════════════════════════

    private val crownPages = CrownPageAccumulator(threshold = CROWN_PHOTO_PAGE_THRESHOLD)
    private var crownDispatcher = CrownDispatcher(mode = CrownMode.STANDARD, pixelsPerUnit = 1f)

    private fun currentCrownPixelsPerUnit(): Float = (crownSensitivity * dp(3f)).coerceAtLeast(0.1f)

    private fun syncCrownTarget() {
        val targetMode = crownMode
        val ppu = currentCrownPixelsPerUnit()
        if (crownDispatcher.mode != targetMode) {
            crownDispatcher = CrownDispatcher(mode = targetMode, pixelsPerUnit = ppu)
        } else {
            crownDispatcher.pixelsPerUnit = ppu
        }
        crownDispatcher.target = if (!activityResumed || animating || dialogHost.isShowing) null else when (page) {
            Page.ALBUMS -> albumGrid
            Page.SETTINGS, Page.SETTINGS_APPEARANCE, Page.SETTINGS_CROWN, Page.SETTINGS_LANGUAGE,
            Page.SETTINGS_GALLERY, Page.SETTINGS_STORAGE, Page.ABOUT -> settingsScroll
            Page.ACTIONS, Page.ALBUM_ACTIONS -> actionsScroll
            Page.PICK_ALBUM -> pickerScroll
            Page.SELECT_ALBUMS -> selectScroll
            Page.VIEWER -> null
        }
        if (crownDispatcher.target == null) crownDispatcher.reset()
    }

    @SuppressLint("InlinedApi")
    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_SCROLL) return super.dispatchGenericMotionEvent(e)
        if (dialogHost.isShowing) return false
        if (page == Page.VIEWER) {
            val vertical = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
            val rotary = if (e.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
                e.getAxisValue(MotionEvent.AXIS_SCROLL)
            } else 0f
            val raw = when (crownMode) {
                CrownMode.VERTICAL_WHEEL -> if (vertical.isFinite() && vertical != 0f) vertical else 0f
                CrownMode.ROTARY_ENCODER -> if (rotary.isFinite() && rotary != 0f) rotary else 0f
                CrownMode.STANDARD -> when {
                    vertical.isFinite() && vertical != 0f -> vertical
                    rotary.isFinite() && rotary != 0f -> rotary
                    else -> 0f
                }
            }
            val delta = scaleCrownDelta(raw, crownSensitivity)
            if (delta == 0f) return false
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
            return true
        }
        syncCrownTarget()
        return crownDispatcher.dispatch(e) || super.dispatchGenericMotionEvent(e)
    }

    // ══════════════════════════════════════════════════════════════════
    //  UI BUILDERS
    // ══════════════════════════════════════════════════════════════════

    private fun albumName(folder: String): String = File(folder).name.ifBlank { getString(R.string.storage) }

    private fun coverPath(folder: String, photos: List<Pic>): String? =
        getCoverPath(folder)?.takeIf { saved ->
            (prefs.getBoolean("hidden", false) || !hasHiddenPathComponent(saved)) &&
                photos.any { it.path == saved } && File(saved).isFile
        } ?: sortPhotos(photos, photoSortMode).firstOrNull()?.path

    private fun bindAlbumCard(holder: AlbumAdapter.Holder, folder: String, photos: List<Pic>) {
        val card = holder.card
        card.tag = folder
        val title = albumName(folder)
        val open = {
            if (photos.isNotEmpty()) showViewer(sortPhotos(photos, photoSortMode), 0, Page.ALBUMS)
            else toast(getString(R.string.empty_album))
        }
        val longPress = View.OnLongClickListener {
            if (page != Page.ALBUMS || animating || albumEditInProgress || photoFileOpInProgress || photoVisibilityInProgress) {
                return@OnLongClickListener true
            }
            animateSlideToAlbumActions(folder)
            true
        }
        card.bind(title, ColorDrawable(tokens.colors.outline), open)
        card.setOnLongClickListener(longPress)
        val placeholderColor = tokens.colors.outline
        loadCover(coverPath(folder, photos)) { image, fromCache ->
            if (holder.boundFolder == folder) {
                card.bind(title, wrapCoverTransition(placeholderColor, image, fromCache), open)
                card.setOnLongClickListener(longPress)
            }
        }
    }

    private fun wrapCoverTransition(placeholderColor: Int, image: Drawable, fromCache: Boolean): Drawable {
        if (fromCache || !MiniTransitions.isEnabled(this) || tokens.motion.stateFadeMs <= 0) return image
        return android.graphics.drawable.TransitionDrawable(
            arrayOf(ColorDrawable(placeholderColor), image)
        ).apply {
            isCrossFadeEnabled = true
            startTransition(tokens.motion.stateFadeMs)
        }
    }

    private fun loadCover(path: String?, show: (Drawable, Boolean) -> Unit) {
        if (path == null) return
        val cached = coverCache.get(path)
        if (cached != null) {
            show(BitmapDrawable(resources, cached), true)
            return
        }
        coverIo.execute {
            val bitmap = decoderHelper.decodeCoverBitmap(path, 180, 180) ?: return@execute
            coverCache.put(path, bitmap)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) show(BitmapDrawable(resources, bitmap), false)
            }
        }
    }

    private fun settingCard(title: String, subtitle: String, action: () -> Unit): View =
        ui.row(title, subtitle, onClick = action)

    private fun switchCard(title: String, checked: Boolean, change: (Boolean) -> Unit): View =
        ui.motionSwitchRow(title, checked, change)

    private fun crownSensitivityControl(): View = ui.seekRow(
        getString(R.string.crown_sensitivity), 0..19,
        ((crownSensitivity - MIN_CROWN_SENSITIVITY) * 10f).roundToInt().coerceIn(0, 19),
        valueText = { getString(R.string.crown_sensitivity_percent, (it + 1) * 10) },
    ) { step ->
        prefs.edit().putFloat("crownSensitivity", (step + 1) / 10f).apply()
        crownPages.reset()
        crownDispatcher.pixelsPerUnit = currentCrownPixelsPerUnit()
    }

    private fun themeCard(): View {
        val modes = listOf(MiniThemeMode.DARK, MiniThemeMode.LIGHT, MiniThemeMode.SYSTEM)
        val labels = listOf(R.string.theme_dark, R.string.theme_light, R.string.theme_system)
        val currentIndex = modes.indexOf(themeMode).coerceAtLeast(0)
        return ui.radioGroup(
            options = labels.map { getString(it) },
            selectedIndex = currentIndex,
        ) { index ->
            val mode = modes.getOrNull(index) ?: return@radioGroup
            if (themeMode == mode) return@radioGroup
            val wasDark = dark
            prefs.edit().putString(THEME_MODE_KEY, mode.prefValue).apply()
            syncApplicationNightMode(mode)
            if (wasDark != dark) {
                recreate()
                @Suppress("DEPRECATION")
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            }
        }
    }

    private fun showMiniDialog(
        title: Int,
        message: Int? = null,
        content: View? = null,
        actions: List<MiniAction>,
        messageText: CharSequence? = null,
        onCancel: () -> Unit = {},
    ): Dialog {
        val dialog = ui.dialog(
            title = getString(title),
            content = content,
            message = messageText ?: message?.let(::getString),
            actions = actions,
            style = MiniConfirmStyle.CARD,
            canceledOnTouchOutside = false,
        ).apply {
            setOnCancelListener { onCancel() }
        }
        MiniDialogSwipe.attach(dialog, tokens)
        dialogHost.show(dialog)
        return dialog
    }

    private fun openReleases() {
        val url = getString(R.string.updates_url)
        try {
            startActivity(releasesIntent())
        } catch (_: ActivityNotFoundException) {
            showNoBrowserDialog(url)
        } catch (_: SecurityException) {
            showNoBrowserDialog(url)
        }
    }

    private fun showNoBrowserDialog(url: String) {
        showMiniDialog(
            title = R.string.check_for_updates,
            messageText = getString(R.string.updates_no_handler, url),
            actions = listOf(
                MiniAction(getString(R.string.copy_address), MiniButtonStyle.PRIMARY) {
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.check_for_updates), url))
                    toast(getString(R.string.copied))
                },
                MiniAction(getString(R.string.close), MiniButtonStyle.SECONDARY) {},
            ),
        )
    }

    private fun newAlbum() {
        val input = ui.textField(hint = getString(R.string.album_name))
        var dialogRef: Dialog? = null
        dialogRef = showMiniDialog(
            title = R.string.new_album,
            content = input,
            actions = listOf(
                MiniAction(getString(R.string.create), MiniButtonStyle.PRIMARY, dismissOnClick = false) {
                    val name = input.text.toString().trim()
                    if (!validAlbumFolderName(name)) {
                        input.error = getString(R.string.invalid_album_name)
                        return@MiniAction
                    }
                    dialogRef?.dismiss()
                    val dir = File(albumFolders.pictures, name)
                    AppExecutors.submitWrite {
                        val outcome = try {
                            if (!dir.mkdirs()) {
                                if (dir.exists()) R.string.album_exists else R.string.album_create_failed
                            } else {
                                resources.openRawResource(R.raw.minipic_gallery_signature).use { ins ->
                                    File(dir, SIGNATURE).outputStream().use { ins.copyTo(it) }
                                }
                                null
                            }
                        } catch (_: Exception) {
                            R.string.album_create_failed
                        }
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (outcome != null) toast(getString(outcome))
                            scan()
                        }
                    }
                },
                MiniAction(getString(R.string.cancel), MiniButtonStyle.SECONDARY) {},
            ),
        )
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
    private fun dp(v: Float) = v * resources.displayMetrics.density

    override fun onDestroy() {
        saveCurrentMangaProgress()
        dialogHost.release()
        cancelViewerLoads(abortInFlight = true)
        clearViewerPrefetch()
        viewerPrefetchIo.shutdownNow()
        stableRoot.removeCallbacks(settingsWarmup)
        stableRoot.removeCallbacks(actionsWarmup)
        detailRequestRunnable?.let(detailRequestHandler::removeCallbacks)
        detailRequestRunnable = null
        stableRoot.cancelActiveDrag()
        clearEdgeUnderlay(returnToCache = false)
        unregisterBackCallback()
        crownDispatcher.target = null
        cachedSettingsPage = null
        cachedAlbumsPage = null
        discardViewerCache()
        discardActionsCache()
        selectBody = null
        sortSummaryView = null
        selectRows.clear()
        selectEmptyView = null
        pickerBody = null
        pickerRows.clear()
        pickerEmptyView = null
        actionsBody = null
        crownPages.reset()
        viewer?.setPlaybackActive(false)
        io.shutdownNow()
        coverIo.shutdownNow()
        viewerIo.shutdownNow()
        imageIo.shutdownNow()
        coverCache.evictAll()
        super.onDestroy()
    }
}
