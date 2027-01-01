package mini.pic

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.Locale

private const val DEFAULT_TRANSFER_NAME = "image.jpg"
private const val EXTERNAL_IMAGE_MEDIA_PREFIX = "/external/images/media/"

/** Extract a single safe filename from untrusted provider metadata without path traversal. */
internal fun sanitizeTransferFileName(raw: String?): String {
    val leaf = raw
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.trim()
        .orEmpty()
    if (leaf.isEmpty() || leaf == "." || leaf == "..") return DEFAULT_TRANSFER_NAME
    val cleaned = buildString(leaf.length) {
        for (ch in leaf) {
            if (ch.code < 32 || ch in "\\/:*?\"<>|") append('_') else append(ch)
        }
    }.trim()
    if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return DEFAULT_TRANSFER_NAME
    if (cleaned.equals(GALLERY_SIGNATURE, ignoreCase = true) || cleaned.equals(".nomedia", ignoreCase = true)) {
        val visible = cleaned.trimStart('.')
        return if (visible.isEmpty() || !validAlbumFolderName(visible)) DEFAULT_TRANSFER_NAME else "copy_$visible"
    }
    return if (validAlbumFolderName(cleaned)) cleaned else DEFAULT_TRANSFER_NAME
}

internal fun isWithinDirectory(parentDir: File, candidate: File): Boolean = try {
    candidate.canonicalFile.parentFile == parentDir.canonicalFile
} catch (_: IOException) {
    false
} catch (_: SecurityException) {
    false
}

internal fun isUnderPrivateAppDir(candidate: File, privateDirs: List<File>): Boolean {
    val targetPath = try {
        candidate.canonicalPath
    } catch (_: IOException) {
        return true
    } catch (_: SecurityException) {
        return true
    }
    return privateDirs.any { dir ->
        val rootPath = try {
            dir.canonicalPath.trimEnd(File.separatorChar)
        } catch (_: IOException) {
            return@any false
        } catch (_: SecurityException) {
            return@any false
        }
        targetPath == rootPath || targetPath.startsWith(rootPath + File.separator)
    }
}

/** Return the numeric ID only for exact external MediaStore image URIs. */
internal fun externalImageMediaId(uriString: String): Long? {
    return try {
        val parsed = URI(uriString)
        if (parsed.scheme != "content" || parsed.authority != "media") return null
        val rawPath = parsed.rawPath.orEmpty()
        if (!rawPath.startsWith(EXTERNAL_IMAGE_MEDIA_PREFIX)) return null
        val idPart = rawPath.substring(EXTERNAL_IMAGE_MEDIA_PREFIX.length)
        if (idPart.isEmpty() || idPart.any { it !in '0'..'9' }) return null
        idPart.toLongOrNull()?.takeIf { it > 0L }
    } catch (_: Exception) {
        null
    }
}

internal enum class ExternalDeleteCapability {
    MEDIA_STORE,
    SAF_DELETE,
    DIRECT_FILE,
    UNSUPPORTED_READ_ONLY,
    UNSAFE,
}

internal sealed class DeleteOutcome {
    data object Deleted : DeleteOutcome()
    data class NeedsConfirmation(val intentSender: IntentSender) : DeleteOutcome()
    data object Failed : DeleteOutcome()
}

internal fun isExternalDeleteCapable(
    context: Context,
    path: String,
    privateDirs: List<File>,
): ExternalDeleteCapability {
    val parsed = Uri.parse(path)
    return when (parsed.scheme?.lowercase(Locale.ROOT)) {
        "content" -> {
            if (externalImageMediaId(path) != null) return ExternalDeleteCapability.MEDIA_STORE
            if (DocumentsContract.isDocumentUri(context, parsed)) {
                val hasWrite = context.checkUriPermission(
                    parsed,
                    Process.myPid(),
                    Process.myUid(),
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                ) == PackageManager.PERMISSION_GRANTED ||
                    context.contentResolver.persistedUriPermissions.any { it.uri == parsed && it.isWritePermission }
                val supportsDelete = try {
                    context.contentResolver.query(
                        parsed,
                        arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        cursor.moveToFirst() && !cursor.isNull(0) &&
                            (cursor.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0
                    } ?: false
                } catch (_: Exception) {
                    false
                }
                return if (hasWrite && supportsDelete) ExternalDeleteCapability.SAF_DELETE
                else ExternalDeleteCapability.UNSUPPORTED_READ_ONLY
            }
            ExternalDeleteCapability.UNSUPPORTED_READ_ONLY
        }
        "file", null -> {
            val filePath = if (parsed.scheme == "file") {
                if (!parsed.authority.isNullOrEmpty()) return ExternalDeleteCapability.UNSAFE
                parsed.path ?: return ExternalDeleteCapability.UNSAFE
            } else path
            val file = File(filePath)
            if (isUnderPrivateAppDir(file, privateDirs)) return ExternalDeleteCapability.UNSAFE
            ExternalDeleteCapability.DIRECT_FILE
        }
        else -> ExternalDeleteCapability.UNSAFE
    }
}

internal fun mimeFromImageName(name: String): String {
    val lower = name.lowercase(Locale.ROOT)
    return when {
        lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
        lower.endsWith(".png") -> "image/png"
        lower.endsWith(".webp") -> "image/webp"
        lower.endsWith(".gif") -> "image/gif"
        else -> "image/jpeg"
    }
}

internal class MediaOperations(
    private val context: Context,
    private val storage: File,
) {
    private val resolver get() = context.contentResolver

    private fun privateAppDirs(): List<File> {
        val dirs = ArrayList<File>(8)
        context.filesDir?.let { files ->
            dirs.add(files)
            files.parentFile?.let(dirs::add)
        }
        context.cacheDir?.let(dirs::add)
        context.codeCacheDir?.let(dirs::add)
        context.noBackupFilesDir?.let(dirs::add)
        if (Build.VERSION.SDK_INT >= 24) {
            context.dataDir?.let(dirs::add)
        }
        context.externalCacheDir?.let(dirs::add)
        context.getExternalFilesDir(null)?.let(dirs::add)
        return dirs.distinct()
    }

    fun isAllowedFileUri(uri: Uri): Boolean {
        if (uri.scheme != "file") return true
        if (!uri.authority.isNullOrEmpty()) return false
        val path = uri.path ?: return false
        return !isUnderPrivateAppDir(File(path), privateAppDirs())
    }

    fun resolveDisplayName(source: String): String {
        val uri = Uri.parse(source)
        val raw = when (uri.scheme) {
            "content" -> try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: uri.lastPathSegment
            } catch (_: Exception) {
                uri.lastPathSegment
            }
            "file" -> uri.path?.let { File(it).name }
            else -> File(source).name
        }
        return sanitizeTransferFileName(raw)
    }

    fun openImageStream(uri: Uri): InputStream? {
        return try {
            if (uri.scheme == "file") {
                if (!isAllowedFileUri(uri)) null else {
                    val path = uri.path ?: return null
                    val file = File(path)
                    if (!file.isFile || !file.canRead()) null else file.inputStream()
                }
            } else {
                resolver.openInputStream(uri)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun openSourceStream(source: String): InputStream? = try {
        val uri = Uri.parse(source)
        when (uri.scheme) {
            "file" -> {
                if (!isAllowedFileUri(uri)) null else uri.path?.let { File(it).inputStream() }
            }
            null -> {
                val file = File(source)
                if (isUnderPrivateAppDir(file, privateAppDirs())) null else file.inputStream()
            }
            else -> resolver.openInputStream(uri)
        }
    } catch (_: Exception) {
        null
    }

    fun copy(albumFolder: String, srcPath: String, fileName: String): Pic? {
        val relativeFolder = relativeFolderPath(storage, File(albumFolder)) ?: return null
        val safeRequestedName = sanitizeTransferFileName(fileName)
        val expectedLength = sourceLength(srcPath)
        val source = openSourceStream(srcPath) ?: return null
        if (Build.VERSION.SDK_INT >= 29) {
            var inserted: Uri? = null
            try {
                val safeName = uniqueMediaStoreName(relativeFolder, safeRequestedName)
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeFromImageName(safeName))
                    put(MediaStore.Images.Media.RELATIVE_PATH, relativeFolder)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                inserted = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException(context.s(S.DESTINATION_CREATE_IMAGE_FAILED))
                val output = resolver.openOutputStream(inserted, "w")
                    ?: throw IOException(context.s(S.DESTINATION_OPEN_IMAGE_FAILED))
                val copied = source.use { input -> output.use { input.copyTo(it, 64 * 1024) } }
                if (copied <= 0L || (expectedLength != null && copied != expectedLength)) {
                    throw IOException(context.s(S.DESTINATION_SIZE_MISMATCH))
                }
                val committed = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                if (resolver.update(inserted, committed, null, null) <= 0) {
                    throw IOException(context.s(S.DESTINATION_COMMIT_FAILED))
                }
                val destFile = File(albumFolder, safeName)
                val modified = destFile.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis()
                val size = destFile.length().takeIf { it > 0L } ?: copied
                return Pic(destFile.absolutePath, albumFolder, modified, size)
            } catch (_: Exception) {
                try { inserted?.let { resolver.delete(it, null, null) } } catch (_: Exception) {}
                try { source.close() } catch (_: Exception) {}
                return null
            }
        }

        var tempFile: File? = null
        return try {
            val dir = File(albumFolder)
            if (!dir.isDirectory && !dir.mkdirs()) {
                throw IOException(context.s(S.DESTINATION_CREATE_ALBUM_FAILED))
            }
            val destination = resolveDestName(dir, safeRequestedName)
            if (!isWithinDirectory(dir, destination)) {
                throw IOException(context.s(S.DESTINATION_WRITE_FAILED))
            }
            val temp = File(dir, ".${destination.name}.${System.nanoTime()}.tmp")
            tempFile = temp
            val copied = source.use { input ->
                FileOutputStream(temp).use { output ->
                    val count = input.copyTo(output, 64 * 1024)
                    output.fd.sync()
                    count
                }
            }
            if (copied <= 0L || temp.length() != copied ||
                (expectedLength != null && copied != expectedLength) || !temp.renameTo(destination)
            ) {
                throw IOException(context.s(S.DESTINATION_WRITE_FAILED))
            }
            notifyMediaScanner(destination.absolutePath)
            Pic(destination.absolutePath, dir.absolutePath, destination.lastModified(), copied)
        } catch (_: Exception) {
            try { tempFile?.delete() } catch (_: Exception) {}
            try { source.close() } catch (_: Exception) {}
            null
        }
    }

    fun deleteCapability(path: String): ExternalDeleteCapability =
        isExternalDeleteCapable(context, path, privateAppDirs())

    /**
     * Delete via MediaStore consent (API 29 RecoverableSecurityException / API 30+ createDeleteRequest),
     * SAF DocumentsContract.deleteDocument (preserving tree authority), or permitted raw File delete.
     */
    fun deleteWithOutcome(path: String): DeleteOutcome {
        val mediaUri = fileToMediaUri(path) ?: externalImageMediaId(path)?.let {
            ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it)
        }
        if (mediaUri != null) {
            try {
                if (resolver.delete(mediaUri, null, null) > 0) return DeleteOutcome.Deleted
            } catch (sec: SecurityException) {
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        val pending = MediaStore.createDeleteRequest(resolver, listOf(mediaUri))
                        return DeleteOutcome.NeedsConfirmation(pending.intentSender)
                    } catch (_: Exception) {}
                } else if (Build.VERSION.SDK_INT == 29 && sec is RecoverableSecurityException) {
                    return DeleteOutcome.NeedsConfirmation(sec.userAction.actionIntent.intentSender)
                }
                return DeleteOutcome.Failed
            } catch (_: Exception) {
                // Fall through to SAF/raw checks below when not deleted via MediaStore.
            }
        }
        if (path.startsWith("content:")) {
            val parsed = Uri.parse(path)
            if (DocumentsContract.isDocumentUri(context, parsed)) {
                return try {
                    if (DocumentsContract.deleteDocument(resolver, parsed)) DeleteOutcome.Deleted
                    else DeleteOutcome.Failed
                } catch (_: Exception) {
                    DeleteOutcome.Failed
                }
            }
            return try {
                if (resolver.delete(parsed, null, null) > 0) DeleteOutcome.Deleted else DeleteOutcome.Failed
            } catch (_: Exception) {
                DeleteOutcome.Failed
            }
        }
        val parsed = Uri.parse(path)
        val filePath = when (parsed.scheme) {
            "file" -> if (!isAllowedFileUri(parsed)) return DeleteOutcome.Failed else parsed.path ?: return DeleteOutcome.Failed
            null -> path
            else -> return DeleteOutcome.Failed
        }
        if (filePath != path) {
            fileToMediaUri(filePath)?.let { fileUri ->
                try {
                    if (resolver.delete(fileUri, null, null) > 0) return DeleteOutcome.Deleted
                } catch (sec: SecurityException) {
                    if (Build.VERSION.SDK_INT >= 30) {
                        try {
                            val pending = MediaStore.createDeleteRequest(resolver, listOf(fileUri))
                            return DeleteOutcome.NeedsConfirmation(pending.intentSender)
                        } catch (_: Exception) {}
                    } else if (Build.VERSION.SDK_INT == 29 && sec is RecoverableSecurityException) {
                        return DeleteOutcome.NeedsConfirmation(sec.userAction.actionIntent.intentSender)
                    }
                } catch (_: Exception) {}
            }
        }
        val file = File(filePath)
        if (isUnderPrivateAppDir(file, privateAppDirs())) return DeleteOutcome.Failed
        val canRawDelete = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
        if (!canRawDelete) return DeleteOutcome.Failed
        return try {
            val deleted = file.isFile && file.delete()
            if (deleted) {
                notifyMediaScanner(file.absolutePath)
                DeleteOutcome.Deleted
            } else {
                DeleteOutcome.Failed
            }
        } catch (_: Exception) {
            DeleteOutcome.Failed
        }
    }

    /** Convenience boolean delete wrapper used by unit/integration callers. */
    fun delete(path: String): Boolean = deleteWithOutcome(path) is DeleteOutcome.Deleted

    fun notifyMediaScanner(vararg paths: String) {
        if (paths.isEmpty()) return
        try {
            MediaScannerConnection.scanFile(context.applicationContext, paths, null, null)
        } catch (_: Exception) {}
    }

    private fun pathToRelative(path: String): String? {
        val base = storage.absolutePath.trimEnd(File.separatorChar) + File.separator
        return if (path.startsWith(base)) path.removePrefix(base) else null
    }

    private fun fileToMediaUri(path: String): Uri? {
        try {
            try {
                val projection = arrayOf(MediaStore.Images.Media._ID)
                resolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection, MediaStore.Images.Media.DATA + "=?", arrayOf(path), null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0))
                    }
                }
            } catch (_: Exception) {}

            val relativePath = pathToRelative(path)?.let {
                val slash = it.lastIndexOf('/')
                if (slash >= 0) Pair(it.substring(0, slash), it.substring(slash + 1)) else null
            }
            if (relativePath != null && Build.VERSION.SDK_INT >= 29) {
                val (dir, name) = relativePath
                try {
                    val projection = arrayOf(MediaStore.Images.Media._ID)
                    val sel = "${MediaStore.Images.Media.DISPLAY_NAME}=? AND ${MediaStore.Images.Media.RELATIVE_PATH}=?"
                    resolver.query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        projection, sel, arrayOf(name, if (dir.isBlank()) "" else "$dir/"), null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0))
                        }
                    }
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        return null
    }

    private fun sourceLength(source: String): Long? {
        return try {
            val uri = Uri.parse(source)
            if (uri.scheme == "content") {
                val length = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && cursor.moveToFirst()) cursor.getLong(index) else -1L
                } ?: -1L
                length.takeIf { it >= 0L }
            } else {
                if (!isAllowedFileUri(uri)) return null
                val path = if (uri.scheme == "file") uri.path ?: return null else source
                val file = File(path)
                if (isUnderPrivateAppDir(file, privateAppDirs())) null else file.takeIf { it.isFile }?.length()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun uniqueMediaStoreName(relativeFolder: String, requested: String): String =
        uniqueFileName(requested) { candidate ->
            try {
                resolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Images.Media._ID),
                    "${MediaStore.Images.Media.DISPLAY_NAME}=? AND ${MediaStore.Images.Media.RELATIVE_PATH}=?",
                    arrayOf(candidate, relativeFolder), null
                )?.use { it.moveToFirst() } ?: false
            } catch (_: Exception) {
                false
            }
        }

    private fun resolveDestName(dir: File, name: String): File =
        File(dir, uniqueFileName(sanitizeTransferFileName(name)) { File(dir, it).exists() })
}
