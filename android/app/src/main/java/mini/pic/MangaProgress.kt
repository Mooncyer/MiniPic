package mini.pic

internal data class MangaReadingProgress(
    val pagePath: String,
    val pageIndex: Int,
    val pageOffsetRatio: Float = 0f,
)

internal fun calculateMangaProgress(
    pages: List<Pic>,
    pageTops: FloatArray,
    contentOffset: Float,
    zoom: Float,
): MangaReadingProgress? {
    if (pages.isEmpty() || pageTops.size < pages.size + 1 || !zoom.isFinite() || zoom <= 0f) return null
    val unscaledY = (contentOffset / zoom).coerceIn(0f, pageTops[pages.size])
    var low = 0
    var high = pages.size - 1
    while (low < high) {
        val mid = (low + high) ushr 1
        if (pageTops[mid + 1] <= unscaledY) low = mid + 1 else high = mid
    }
    val index = low.coerceIn(pages.indices)
    val pageHeight = (pageTops[index + 1] - pageTops[index]).coerceAtLeast(1f)
    val ratio = ((unscaledY - pageTops[index]) / pageHeight).coerceIn(0f, 0.999f)
    return MangaReadingProgress(pages[index].path, index, if (ratio.isFinite()) ratio else 0f)
}

internal fun resolveMangaRestore(pages: List<Pic>, saved: MangaReadingProgress?): Pair<Int, Float> {
    if (pages.isEmpty() || saved == null) return 0 to 0f
    val pathMatch = pages.indexOfFirst { it.path == saved.pagePath }
    if (pathMatch >= 0) {
        val safeRatio = if (saved.pageOffsetRatio.isFinite()) saved.pageOffsetRatio.coerceIn(0f, 0.999f) else 0f
        return pathMatch to safeRatio
    }
    return saved.pageIndex.coerceIn(pages.indices) to 0f
}

internal fun remapMangaProgress(
    progress: MangaReadingProgress,
    source: String,
    destination: String?,
): MangaReadingProgress? {
    val newPath = relocatedAlbumPath(progress.pagePath, source, destination) ?: return null
    return progress.copy(pagePath = newPath)
}

internal fun encodeMangaProgress(progress: MangaReadingProgress): String =
    "${progress.pageIndex}\t${progress.pageOffsetRatio}\t${progress.pagePath}"

internal fun decodeMangaProgress(raw: String?): MangaReadingProgress? {
    if (raw.isNullOrEmpty()) return null
    val first = raw.indexOf('\t')
    if (first <= 0) return null
    val second = raw.indexOf('\t', first + 1)
    if (second <= first + 1) return null
    val index = raw.substring(0, first).toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val ratio = raw.substring(first + 1, second).toFloatOrNull()
        ?.takeIf { it.isFinite() }?.coerceIn(0f, 0.999f) ?: return null
    val path = raw.substring(second + 1)
    if (path.isEmpty()) return null
    return MangaReadingProgress(path, index, ratio)
}
