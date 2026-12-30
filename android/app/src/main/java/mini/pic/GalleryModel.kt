package mini.pic

import java.io.File
import java.util.Locale

const val GALLERY_SIGNATURE = ".MiniPicGallerySignature.png"
val SUPPORTED_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif")

data class Pic(val path: String, val folder: String, val modified: Long, val size: Long = 0L)

internal fun isSupportedImageName(name: String): Boolean {
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.lastIndex) return false
    return name.substring(dot + 1).lowercase(Locale.US) in SUPPORTED_IMAGE_EXTENSIONS
}

internal const val DEFAULT_MAX_SCAN_DEPTH = 32

internal class GalleryScanner(
    private val root: File,
    private val includeHidden: Boolean,
    private val maxDepth: Int = DEFAULT_MAX_SCAN_DEPTH,
) {
    fun scan(): LinkedHashMap<String, MutableList<Pic>> {
        val result = linkedMapOf<String, MutableList<Pic>>()
        val rootCanonical = try { root.canonicalPath.trimEnd(File.separatorChar) } catch (_: Exception) {
            root.absolutePath.trimEnd(File.separatorChar)
        }
        walk(root, rootCanonical, 0, result, hashSetOf())
        return result
    }

    private fun walk(
        dir: File,
        rootCanonical: String,
        depth: Int,
        result: LinkedHashMap<String, MutableList<Pic>>,
        visited: MutableSet<String>
    ) {
        if (depth > maxDepth || !dir.isDirectory || (!includeHidden && dir.name.startsWith("."))) return
        val canonical = try { dir.canonicalPath } catch (_: Exception) { dir.absolutePath }
        if (!includeHidden && isSkippedSharedFolder(rootCanonical, canonical)) return
        if (!visited.add(canonical)) return
        val files = try { dir.listFiles() } catch (_: Exception) { null } ?: return
        if (!includeHidden && files.any { it.isFile && it.name.equals(".nomedia", ignoreCase = true) }) {
            return
        }
        val photos = mutableListOf<Pic>()
        var hasSignature = false
        for (file in files) {
            if (file.isDirectory) {
                walk(file, rootCanonical, depth + 1, result, visited)
            } else if (file.name == GALLERY_SIGNATURE) {
                hasSignature = true
            } else if (isSupportedImageName(file.name) && (includeHidden || !file.name.startsWith("."))) {
                photos += Pic(file.absolutePath, dir.absolutePath, file.lastModified(), file.length())
            }
        }
        if (photos.isNotEmpty() || hasSignature) {
            photos.sortWith(compareByDescending<Pic> { it.modified }.thenBy { it.path })
            result[dir.absolutePath] = photos
        }
    }

    private fun isSkippedSharedFolder(rootCanonical: String, dirCanonical: String): Boolean {
        val prefix = rootCanonical + File.separator
        if (!dirCanonical.startsWith(prefix)) return false
        val relative = dirCanonical.removePrefix(prefix).replace(File.separatorChar, '/').lowercase(Locale.US)
        return relative == "android/data" || relative.startsWith("android/data/") ||
            relative == "android/obb" || relative.startsWith("android/obb/")
    }
}

internal fun hasNomediaFile(dir: File): Boolean = try {
    val files = dir.listFiles() ?: return false
    files.any { it.isFile && it.name.equals(".nomedia", ignoreCase = true) }
} catch (_: SecurityException) {
    false
}

internal fun hasNomediaInAncestors(
    dir: File,
    stopAt: File? = null,
    memo: MutableMap<String, Boolean>? = null,
): Boolean {
    val boundary = stopAt?.let {
        try { it.canonicalFile } catch (_: Exception) { it.absoluteFile }
    }
    var current: File? = try { dir.canonicalFile } catch (_: Exception) { dir.absoluteFile }
    while (current != null) {
        if (boundary != null && current != boundary && !current.path.startsWith(boundary.path + File.separator)) {
            break
        }
        val path = current.path
        val hasNomedia = memo?.get(path) ?: hasNomediaFile(current).also { memo?.set(path, it) }
        if (hasNomedia) return true
        if (boundary != null && current == boundary) break
        val parent = current.parentFile ?: break
        if (parent == current) break
        current = parent
    }
    return false
}

internal const val DEFAULT_CROWN_SENSITIVITY = 0.4f
internal const val MIN_CROWN_SENSITIVITY = 0.1f
internal const val MAX_CROWN_SENSITIVITY = 2f

internal fun validCrownSensitivity(value: Float): Float =
    if (value.isFinite()) value.coerceIn(MIN_CROWN_SENSITIVITY, MAX_CROWN_SENSITIVITY)
    else DEFAULT_CROWN_SENSITIVITY

internal fun scaleCrownDelta(delta: Float, sensitivity: Float = DEFAULT_CROWN_SENSITIVITY): Float =
    if (delta.isFinite()) delta * validCrownSensitivity(sensitivity) else 0f

internal class CrownPageAccumulator(private val threshold: Float = 8f) {
    private var remainder = 0f

    fun reset() {
        remainder = 0f
    }

    @Suppress("UNUSED_PARAMETER")
    fun consume(delta: Float, eventTime: Long): Int {
        if (!delta.isFinite() || delta == 0f) return 0
        if (remainder != 0f && (delta > 0f) != (remainder > 0f)) remainder = 0f
        remainder += delta
        val steps = (remainder / threshold).toInt()
        remainder -= steps * threshold
        return -steps
    }
}

internal fun requestedPageIndex(index: Int, steps: Int, size: Int): Int =
    if (size <= 0) 0 else (index.toLong() + steps).coerceIn(0L, size.toLong() - 1).toInt()

internal const val CROWN_PHOTO_PAGE_THRESHOLD = 80f
internal const val CROWN_ZOOM_FACTOR = .75f
private const val MAX_QUEUED_PHOTO_PAGES = 3

internal fun queuedPhotoSteps(queued: Int, input: Int, base: Int, size: Int): Int {
    val steps = (queued.toLong() + input).coerceIn(-MAX_QUEUED_PHOTO_PAGES.toLong(), MAX_QUEUED_PHOTO_PAGES.toLong()).toInt()
    return requestedPageIndex(base, steps, size) - base
}

internal const val MAX_PREVIEW_BITMAP_PIXELS = 8_000_000L

internal fun neighborPreviewBytes(width: Int, height: Int): Long =
    minOf(width.coerceAtLeast(1).toLong() * height.coerceAtLeast(1), MAX_PREVIEW_BITMAP_PIXELS) * 4L

internal fun previewSizeWithinBytes(width: Int, height: Int, bytes: Long, budget: Long): Pair<Int, Int> {
    if (bytes <= budget) return width to height
    val scale = kotlin.math.sqrt(budget.toDouble() / bytes)
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}

internal fun fittedPreviewSize(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Pair<Int, Int> {
    val w = width.coerceAtLeast(1)
    val h = height.coerceAtLeast(1)
    val factor = minOf(1f, maxWidth.coerceAtLeast(1).toFloat() / w, maxHeight.coerceAtLeast(1).toFloat() / h)
    return maxOf(1, kotlin.math.round(w * factor).toInt()) to
        maxOf(1, kotlin.math.round(h * factor).toInt())
}

internal fun groupGalleryImages(images: List<Pic>, includeHidden: Boolean): LinkedHashMap<String, MutableList<Pic>> {
    val grouped = linkedMapOf<String, MutableList<Pic>>()
    for (image in images) {
        if (!includeHidden && (hasHiddenPathComponent(image.path) || hasHiddenPathComponent(image.folder))) continue
        grouped.getOrPut(image.folder) { mutableListOf() }.add(image)
    }
    for (photos in grouped.values) {
        photos.sortWith(compareByDescending<Pic> { it.modified }.thenBy { it.path })
    }
    return grouped
}


internal fun bitmapSampleSize(
    sourceWidth: Int,
    sourceHeight: Int,
    targetWidth: Int,
    targetHeight: Int,
    pixelBudget: Int? = null
): Int {
    if (sourceWidth <= 0 || sourceHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) return 1
    val targetScale = minOf(targetWidth.toFloat() / sourceWidth, targetHeight.toFloat() / sourceHeight)
    var sample = 1
    while (1f / (sample * 2) >= targetScale) sample *= 2
    if (pixelBudget != null && pixelBudget > 0) {
        while (true) {
            val width = (sourceWidth.toLong() + sample - 1L) / sample
            val height = (sourceHeight.toLong() + sample - 1L) / sample
            if (width * height <= pixelBudget) break
            val next = sample shl 1
            if (next <= 0) break
            sample = next
        }
    }
    return sample
}

internal fun gallerySampleSize(sourceWidth: Int, sourceHeight: Int, pixelBudget: Int = 4_000_000): Int {
    if (sourceWidth <= 0 || sourceHeight <= 0) return 1
    var sample = 1
    while (true) {
        val width = (sourceWidth.toLong() + sample - 1L) / sample
        val height = (sourceHeight.toLong() + sample - 1L) / sample
        if (width * height <= pixelBudget) return sample
        val next = sample shl 1
        if (next <= 0) return sample
        sample = next
    }
}

internal fun mapRawPointToOriented(
    x: Float,
    y: Float,
    rawWidth: Float,
    rawHeight: Float,
    orientation: Int
): Pair<Float, Float> = when (orientation) {
    2 -> rawWidth - x to y
    3 -> rawWidth - x to rawHeight - y
    4 -> x to rawHeight - y
    5 -> y to x
    6 -> rawHeight - y to x
    7 -> rawHeight - y to rawWidth - x
    8 -> y to rawWidth - x
    else -> x to y
}

internal data class ImageRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

internal fun orientedSize(width: Int, height: Int, orientation: Int): Pair<Int, Int> =
    if (orientation in 5..8) height to width else width to height

internal fun orientedRectToRaw(
    rect: ImageRect,
    rawWidth: Int,
    rawHeight: Int,
    orientation: Int
): ImageRect = when (orientation) {
    2 -> ImageRect(rawWidth - rect.right, rect.top, rawWidth - rect.left, rect.bottom)
    3 -> ImageRect(rawWidth - rect.right, rawHeight - rect.bottom,
        rawWidth - rect.left, rawHeight - rect.top)
    4 -> ImageRect(rect.left, rawHeight - rect.bottom, rect.right, rawHeight - rect.top)
    5 -> ImageRect(rect.top, rect.left, rect.bottom, rect.right)
    6 -> ImageRect(rect.top, rawHeight - rect.right, rect.bottom, rawHeight - rect.left)
    7 -> ImageRect(rawWidth - rect.bottom, rawHeight - rect.right,
        rawWidth - rect.top, rawHeight - rect.left)
    8 -> ImageRect(rawWidth - rect.bottom, rect.left, rawWidth - rect.top, rect.right)
    else -> rect
}

internal fun sameGallerySnapshot(
    first: Map<String, List<Pic>>,
    second: Map<String, List<Pic>>
): Boolean = first == second

internal fun relativeFolderPath(storageRoot: File, folder: File): String? {
    val rootPath = (try { storageRoot.canonicalPath } catch (_: Exception) { storageRoot.absolutePath })
        .trimEnd(File.separatorChar)
    val folderPath = try { folder.canonicalPath } catch (_: Exception) { folder.absolutePath }
    if (folderPath == rootPath) return ""
    val prefix = rootPath + File.separator
    if (!folderPath.startsWith(prefix)) return null
    return folderPath.removePrefix(prefix).replace(File.separatorChar, '/') + "/"
}

internal fun naturalFileNameCompare(left: String, right: String): Int {
    var a = 0
    var b = 0
    while (a < left.length && b < right.length) {
        val ca = left[a]
        val cb = right[b]
        if (ca.isDigit() && cb.isDigit()) {
            val aStart = a
            val bStart = b
            while (a < left.length && left[a].isDigit()) a++
            while (b < right.length && right[b].isDigit()) b++
            val aDigits = left.substring(aStart, a).trimStart('0').ifEmpty { "0" }
            val bDigits = right.substring(bStart, b).trimStart('0').ifEmpty { "0" }
            if (aDigits.length != bDigits.length) return aDigits.length - bDigits.length
            val numeric = aDigits.compareTo(bDigits)
            if (numeric != 0) return numeric
            val aRawLength = a - aStart
            val bRawLength = b - bStart
            if (aRawLength != bRawLength) return aRawLength - bRawLength
        } else {
            val aLower = ca.lowercaseChar()
            val bLower = cb.lowercaseChar()
            if (aLower != bLower) return aLower.code - bLower.code
            a++
            b++
        }
    }
    return (left.length - a) - (right.length - b)
}

internal fun naturalImageOrder(photos: List<Pic>): List<Pic> = photos.sortedWith { left, right ->
    val nameCompare = naturalFileNameCompare(File(left.path).name, File(right.path).name)
    if (nameCompare != 0) nameCompare else left.path.compareTo(right.path)
}

internal fun uniqueFileName(requested: String, exists: (String) -> Boolean): String {
    val dot = requested.lastIndexOf('.')
    val base = if (dot > 0) requested.substring(0, dot) else requested
    val extension = if (dot > 0) requested.substring(dot) else ""
    var candidate = requested
    var suffix = 1
    while (exists(candidate)) {
        candidate = "$base ($suffix)$extension"
        suffix++
    }
    return candidate
}
