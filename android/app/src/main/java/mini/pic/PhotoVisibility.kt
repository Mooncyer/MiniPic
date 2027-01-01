package mini.pic

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.IOException

internal fun photoVisibilityName(name: String, hide: Boolean): String? {
    if (!validAlbumFolderName(name) || name.equals(GALLERY_SIGNATURE, ignoreCase = true) ||
        name.equals(".nomedia", ignoreCase = true) || hide == name.startsWith('.')) return null
    val next = if (hide) ".$name" else name.trimStart('.')
    return next.takeIf {
        validAlbumFolderName(it) && !it.equals(GALLERY_SIGNATURE, ignoreCase = true) &&
            !it.equals(".nomedia", ignoreCase = true)
    }
}

internal enum class PhotoVisibilityResult { DONE, CONFLICT, FAILED }

internal class PhotoVisibilityChange(
    val result: PhotoVisibilityResult,
    val photo: Pic? = null,
    val keepEmptyAlbum: Boolean = false,
)

internal class PhotoVisibilityFiles(private val storage: File) {
    class Target internal constructor(val source: File, val destination: File) {
        override fun equals(other: Any?): Boolean =
            other is Target && source == other.source && destination == other.destination

        override fun hashCode(): Int = 31 * source.hashCode() + destination.hashCode()
    }

    private fun hasDotSegment(path: String): Boolean {
        var start = 0
        while (start <= path.length) {
            val slash = path.indexOf('/', start).let { if (it < 0) path.length else it }
            val len = slash - start
            if ((len == 1 && path[start] == '.') || (len == 2 && path[start] == '.' && path[start + 1] == '.')) {
                return true
            }
            if (slash == path.length) break
            start = slash + 1
        }
        return false
    }

    // Lexical only: eligibility checks on the action page must not touch the filesystem.
    fun target(path: String, hide: Boolean): Target? {
        val source = File(path)
        if (!source.isAbsolute || !underStorage(source) || hasDotSegment(source.path)) return null
        val parent = source.parentFile ?: return null
        val destination = File(parent, photoVisibilityName(source.name, hide) ?: return null)
        return Target(source, destination)
    }

    // Lexical only: builds a validated same-directory rename target for a photo.
    fun renameTarget(path: String, newName: String): Target? {
        val source = File(path)
        if (!source.isAbsolute || !underStorage(source) || hasDotSegment(source.path)) return null
        val parent = source.parentFile ?: return null
        val validated = validPhotoRenameName(source.name, newName) ?: return null
        return Target(source, File(parent, validated))
    }

    fun change(target: Target): PhotoVisibilityChange = try {
        val checked = this.target(target.source.path, target.destination.name.startsWith('.'))
            ?: return PhotoVisibilityChange(PhotoVisibilityResult.FAILED)
        if (checked != target) return PhotoVisibilityChange(PhotoVisibilityResult.FAILED)
        changeChecked(target)
    } catch (_: IOException) {
        PhotoVisibilityChange(PhotoVisibilityResult.FAILED)
    } catch (_: ErrnoException) {
        PhotoVisibilityChange(PhotoVisibilityResult.FAILED)
    } catch (_: SecurityException) {
        PhotoVisibilityChange(PhotoVisibilityResult.FAILED)
    }

    fun rename(target: Target): PhotoVisibilityChange = try {
        val checked = renameTarget(target.source.path, target.destination.name)
            ?: return PhotoVisibilityChange(PhotoVisibilityResult.FAILED)
        if (checked != target) return PhotoVisibilityChange(PhotoVisibilityResult.FAILED)
        changeChecked(target)
    } catch (_: IOException) {
        PhotoVisibilityChange(PhotoVisibilityResult.FAILED)
    } catch (_: ErrnoException) {
        PhotoVisibilityChange(PhotoVisibilityResult.FAILED)
    } catch (_: SecurityException) {
        PhotoVisibilityChange(PhotoVisibilityResult.FAILED)
    }

    private fun changeChecked(target: Target): PhotoVisibilityChange {
        val failure = PhotoVisibilityChange(PhotoVisibilityResult.FAILED)
        val source = target.source
        val destination = target.destination
        val root = storage.canonicalFile
        val lexicalRoot = if (source.path.startsWith(storage.absolutePath + "/")) storage.absoluteFile else File("/sdcard")
        val relative = source.path.removePrefix(lexicalRoot.path + "/")
        if (lexicalRoot.canonicalFile != root || relative.isEmpty()) return failure
        val direct = File(root, relative)
        val directDestination = File(direct.parentFile!!, destination.name)
        if (source.canonicalFile != direct || source.parentFile?.canonicalFile != direct.parentFile) return failure
        val before = Os.lstat(direct.path)
        if (!OsConstants.S_ISREG(before.st_mode) || before.st_nlink != 1L) return failure
        val keepEmptyAlbum = File(direct.parentFile!!, GALLERY_SIGNATURE).exists()

        // Reserve the destination atomically: never rename over a pre-existing entry,
        // including a directory or a dangling link. Only replace our own reservation.
        val reservation = try {
            Os.open(directDestination.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or
                OsConstants.O_EXCL or OsConstants.O_NOFOLLOW, 384) // 0600
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.EEXIST) return PhotoVisibilityChange(PhotoVisibilityResult.CONFLICT)
            throw e
        }
        var reserved: StructStat? = null
        var renamed = false
        try {
            reserved = Os.fstat(reservation)
            if (direct.canonicalFile != direct || directDestination.canonicalFile != directDestination ||
                direct.parentFile?.canonicalFile != direct.parentFile ||
                !samePhoto(before, Os.lstat(direct.path)) ||
                !sameEntry(reserved, Os.lstat(directDestination.path))) return failure
            Os.rename(direct.path, directDestination.path)
            renamed = true
            val galleryFolder = File(storage.absoluteFile, relative).parentFile!!
            val galleryPath = File(galleryFolder, destination.name)
            val photo = Pic(galleryPath.path, galleryFolder.path, directDestination.lastModified(), before.st_size)
            return PhotoVisibilityChange(PhotoVisibilityResult.DONE, photo, keepEmptyAlbum)
        } finally {
            if (!renamed && reserved != null) try {
                if (sameEntry(reserved, Os.lstat(directDestination.path))) directDestination.delete()
            } catch (_: Exception) {}
            try { Os.close(reservation) } catch (_: Exception) {}
        }
    }

    private fun underStorage(source: File): Boolean {
        val root = listOf(storage.absolutePath, "/sdcard").firstOrNull { source.path.startsWith("$it/") }
            ?: return false
        val relative = source.path.removePrefix("$root/").lowercase()
        return !relative.startsWith("android/data/") && !relative.startsWith("android/obb/") &&
            source.name.isNotEmpty()
    }

    private fun sameEntry(a: StructStat, b: StructStat): Boolean =
        a.st_dev == b.st_dev && a.st_ino == b.st_ino && a.st_mode == b.st_mode

    private fun samePhoto(a: StructStat, b: StructStat): Boolean =
        sameEntry(a, b) && a.st_nlink == b.st_nlink && a.st_size == b.st_size &&
            a.st_mtime == b.st_mtime && a.st_ctime == b.st_ctime
}

internal fun photoCoverIsDefinitelyMissing(path: String): Boolean = try {
    !OsConstants.S_ISREG(Os.lstat(path).st_mode)
} catch (e: ErrnoException) {
    e.errno == OsConstants.ENOENT || e.errno == OsConstants.ENOTDIR
} catch (_: SecurityException) {
    false
}

internal fun photoIndexAfterRemoval(index: Int, remainingCount: Int): Int? =
    if (remainingCount == 0) null else index.coerceAtMost(remainingCount - 1)
