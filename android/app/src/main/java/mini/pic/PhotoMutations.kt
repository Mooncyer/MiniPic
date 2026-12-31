package mini.pic

internal data class AlbumMutationResult(
    val snapshot: LinkedHashMap<String, MutableList<Pic>>,
    val staleCoverPaths: Set<String>,
)

/**
 * Pure JVM-testable helper to remove a photo (delete / move-out / hide) and optionally
 * insert a destination photo (copy / move-in / visibility rename) in one atomic snapshot copy.
 */
internal fun applyPhotoMutation(
    current: Map<String, List<Pic>>,
    removedPath: String? = null,
    removedFolder: String? = null,
    addedPic: Pic? = null,
    includeHidden: Boolean,
    keepEmptySourceAlbum: Boolean = false,
): AlbumMutationResult {
    val snapshot = linkedMapOf<String, MutableList<Pic>>()
    val staleCovers = linkedSetOf<String>()
    for ((folder, photos) in current) {
        if (removedPath != null && (removedFolder == null || folder == removedFolder)) {
            val filtered = photos.filterNotTo(mutableListOf()) { it.path == removedPath }
            val removedHere = filtered.size != photos.size
            if (removedHere) staleCovers += removedPath
            val isSourceFolder = removedHere || folder == removedFolder
            if (filtered.isNotEmpty() || (isSourceFolder && keepEmptySourceAlbum) || !isSourceFolder) {
                snapshot[folder] = filtered
            }
        } else {
            snapshot[folder] = photos.toMutableList()
        }
    }
    if (addedPic != null) {
        val visibleAlbum = includeHidden || !hasHiddenPathComponent(addedPic.folder)
        val visibleFile = includeHidden || !hasHiddenPathComponent(addedPic.path)
        if (visibleAlbum && visibleFile) {
            val target = snapshot.getOrPut(addedPic.folder) { mutableListOf() }
            target.removeAll { it.path == addedPic.path }
            target += addedPic
            target.sortWith(compareByDescending<Pic> { it.modified }.thenBy { it.path })
            staleCovers += addedPic.path
        }
    }
    return AlbumMutationResult(snapshot, staleCovers)
}
