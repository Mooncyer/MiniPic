package mini.pic

import java.io.File

internal enum class SortMode(val prefValue: String) {
    MODIFIED_DESC("modified_desc"),
    MODIFIED_ASC("modified_asc"),
    NAME_ASC("name_asc"),
    NAME_DESC("name_desc"),
    SIZE_DESC("size_desc"),
    SIZE_ASC("size_asc");

    fun next(): SortMode {
        val values = values()
        return values[(ordinal + 1) % values.size]
    }

    companion object {
        fun fromPref(value: String?): SortMode =
            values().firstOrNull { it.prefValue == value } ?: MODIFIED_DESC
    }
}

internal fun sortPhotos(photos: List<Pic>, mode: SortMode): List<Pic> = when (mode) {
    SortMode.NAME_ASC -> naturalImageOrder(photos)
    SortMode.NAME_DESC -> naturalImageOrder(photos).reversed()
    SortMode.MODIFIED_DESC -> photos.sortedWith(
        compareByDescending<Pic> { it.modified }
            .thenComparator { left, right -> naturalFileNameCompare(File(left.path).name, File(right.path).name) }
            .thenBy { it.path }
    )
    SortMode.MODIFIED_ASC -> photos.sortedWith(
        compareBy<Pic> { it.modified }
            .thenComparator { left, right -> naturalFileNameCompare(File(left.path).name, File(right.path).name) }
            .thenBy { it.path }
    )
    SortMode.SIZE_DESC -> photos.sortedWith(
        compareByDescending<Pic> { it.size.coerceAtLeast(0L) }
            .thenComparator { left, right -> naturalFileNameCompare(File(left.path).name, File(right.path).name) }
            .thenBy { it.path }
    )
    SortMode.SIZE_ASC -> photos.sortedWith(
        compareBy<Pic> { it.size.coerceAtLeast(0L) }
            .thenComparator { left, right -> naturalFileNameCompare(File(left.path).name, File(right.path).name) }
            .thenBy { it.path }
    )
}

internal fun sortAlbums(
    albums: Map<String, List<Pic>>,
    mode: SortMode,
    pinnedOrder: List<String>,
): List<Pair<String, List<Pic>>> {
    val pinRank = HashMap<String, Int>(pinnedOrder.size)
    pinnedOrder.forEachIndexed { index, folder ->
        if (folder !in pinRank) pinRank[folder] = index
    }
    fun albumModified(photos: List<Pic>, emptySentinel: Long): Long =
        photos.maxOfOrNull { it.modified } ?: emptySentinel
    fun albumSize(photos: List<Pic>): Long =
        photos.sumOf { it.size.coerceAtLeast(0L) }
    fun albumTitle(folder: String): String = File(folder).name

    return albums.entries
        .map { it.key to it.value }
        .sortedWith { left, right ->
            val leftPin = pinRank[left.first]
            val rightPin = pinRank[right.first]
            when {
                leftPin != null && rightPin != null -> leftPin.compareTo(rightPin)
                leftPin != null -> -1
                rightPin != null -> 1
                else -> {
                    val primary = when (mode) {
                        SortMode.MODIFIED_DESC -> albumModified(right.second, Long.MIN_VALUE)
                            .compareTo(albumModified(left.second, Long.MIN_VALUE))
                        SortMode.MODIFIED_ASC -> albumModified(left.second, Long.MAX_VALUE)
                            .compareTo(albumModified(right.second, Long.MAX_VALUE))
                        SortMode.NAME_ASC -> naturalFileNameCompare(albumTitle(left.first), albumTitle(right.first))
                        SortMode.NAME_DESC -> naturalFileNameCompare(albumTitle(right.first), albumTitle(left.first))
                        SortMode.SIZE_DESC -> albumSize(right.second).compareTo(albumSize(left.second))
                        SortMode.SIZE_ASC -> albumSize(left.second).compareTo(albumSize(right.second))
                    }
                    if (primary != 0) return@sortedWith primary
                    val nameTie = naturalFileNameCompare(albumTitle(left.first), albumTitle(right.first))
                    if (nameTie != 0) nameTie else left.first.compareTo(right.first)
                }
            }
        }
}

/** Toggle pin state; newly pinned albums are placed at index 0 (most-recently-pinned first). */
internal fun togglePinnedAlbum(current: List<String>, folder: String): List<String> =
    if (folder in current) {
        current.filterNot { it == folder }
    } else {
        ArrayList<String>(current.size + 1).apply {
            add(folder)
            for (item in current) if (item != folder) add(item)
        }
    }

/** Remap pinned album paths across rename/hide/publish/move/delete while preserving newest-first order. */
internal fun remapPinnedAlbums(current: List<String>, source: String, destination: String?): List<String> {
    val result = mutableListOf<String>()
    val seen = hashSetOf<String>()
    for (folder in current) {
        val next = relocatedAlbumPath(folder, source, destination) ?: continue
        if (seen.add(next)) result += next
    }
    return result
}
