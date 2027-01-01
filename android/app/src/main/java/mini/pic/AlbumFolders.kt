package mini.pic

import java.io.File
import java.io.IOException
import java.util.Locale

internal enum class AlbumEditResult { DONE, CONFLICT, FAILED }

private val PROTECTED_TOP_LEVEL_DIRS = setOf(
    "android",
    "dcim",
    "pictures",
    "download",
    "documents",
    "movies",
    "music",
    "ringtones",
    "alarms",
    "notifications",
    "podcasts",
    "audiobooks",
)

internal fun validAlbumFolderName(name: String): Boolean =
    name.isNotBlank() && name != "." && name != ".." &&
        name.none { it.code < 32 || it in "\\/:*?\"<>|" }

internal fun hasHiddenPathComponent(path: String): Boolean {
    var start = 0
    while (start < path.length) {
        if (path[start] == '.') return true
        val slash = path.indexOf('/', start)
        if (slash < 0) return false
        start = slash + 1
    }
    return false
}

/** Protect Android system trees and top-level shared collections from album edits/deletion. */
internal fun isProtectedAlbumRelativePath(relative: String): Boolean {
    val normalized = relative.trimEnd('/').lowercase(Locale.ROOT)
    if (normalized.isEmpty()) return true
    if (normalized == "android" || normalized.startsWith("android/")) return true
    return normalized in PROTECTED_TOP_LEVEL_DIRS
}

/** Remap only a whole directory path or its descendants, never a shared name prefix. */
internal fun relocatedAlbumPath(path: String, source: String, destination: String?): String? = when {
    path == source || path.startsWith(source + File.separator) ->
        destination?.plus(path.removePrefix(source))
    else -> path
}

internal class AlbumFolders(private val storage: File) {
    val pictures: File get() = File(storage, "Pictures")

    fun canEdit(source: File): Boolean {
        val relative = relativeFolderPath(storage, source) ?: return false
        return !isProtectedAlbumRelativePath(relative)
    }

    fun canMoveToPictures(source: File): Boolean {
        val relative = relativeFolderPath(pictures, source)
        return canEdit(source) && relative == null
    }

    fun change(source: File, destination: File?): AlbumEditResult = try {
        changeChecked(source, destination)
    } catch (_: IOException) {
        AlbumEditResult.FAILED
    } catch (_: SecurityException) {
        AlbumEditResult.FAILED
    }

    private fun changeChecked(source: File, destination: File?): AlbumEditResult {
        if (!canEdit(source) || !source.isDirectory || !isDirectEntry(source)) return AlbumEditResult.FAILED
        val canonicalSource = source.canonicalFile
        if (destination == null) {
            return if (deleteTree(canonicalSource)) AlbumEditResult.DONE else AlbumEditResult.FAILED
        }
        if (!validAlbumFolderName(destination.name) || !canEdit(destination) ||
            relocatedAlbumPath(destination.canonicalPath, canonicalSource.path, null) == null ||
            !isDirectEntry(destination)) return AlbumEditResult.FAILED
        val parent = destination.parentFile ?: return AlbumEditResult.FAILED
        if (destination.exists()) return AlbumEditResult.CONFLICT
        if (!parent.isDirectory && (parent.canonicalFile != pictures.canonicalFile || !parent.mkdir())) {
            return AlbumEditResult.FAILED
        }
        if (!isDirectEntry(source) || !isDirectEntry(destination) || source.canonicalFile != canonicalSource) {
            return AlbumEditResult.FAILED
        }
        if (destination.exists()) return AlbumEditResult.CONFLICT
        return if (source.renameTo(destination)) AlbumEditResult.DONE
        else if (destination.exists()) AlbumEditResult.CONFLICT else AlbumEditResult.FAILED
    }

    private fun isDirectEntry(file: File): Boolean {
        val parent = file.parentFile ?: return false
        return file.canonicalFile == File(parent.canonicalFile, file.name)
    }

    private fun deleteTree(entry: File): Boolean {
        if (entry.isDirectory && isDirectEntry(entry)) {
            val children = entry.listFiles() ?: return false
            for (child in children) {
                if (!deleteTree(child)) return false
            }
        }
        return entry.delete()
    }
}
