package mini.pic

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

private const val ALBUM_CACHE_FILE = "album_cache.json"

internal fun cachedTimestampMatches(fileModified: Long, cachedModified: Long): Boolean =
    fileModified == cachedModified ||
        (cachedModified > 0L && cachedModified % 1000L == 0L && abs(fileModified - cachedModified) < 1000L)

internal class GalleryCache(
    private val directory: File,
    private val storageRoot: File? = null,
) {
    fun save(snapshot: Map<String, List<Pic>>) {
        var temp: File? = null
        try {
            val json = JSONArray()
            for ((folder, photos) in snapshot) {
                val album = JSONObject().put("folder", folder)
                val pics = JSONArray()
                for (pic in photos) {
                    pics.put(
                        JSONObject()
                            .put("path", pic.path)
                            .put("folder", pic.folder)
                            .put("modified", pic.modified)
                            .put("size", pic.size)
                    )
                }
                album.put("photos", pics)
                json.put(album)
            }
            val bytes = json.toString().toByteArray(Charsets.UTF_8)
            val tmpFile = File(directory, "$ALBUM_CACHE_FILE.tmp")
            temp = tmpFile
            FileOutputStream(tmpFile).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            val target = File(directory, ALBUM_CACHE_FILE)
            if (!tmpFile.renameTo(target)) {
                tmpFile.delete()
            } else {
                temp = null
            }
        } catch (_: Exception) {
            try { temp?.delete() } catch (_: Exception) {}
        }
    }

    fun cleanupOrphanedTemp() {
        try {
            val tmpFile = File(directory, "$ALBUM_CACHE_FILE.tmp")
            if (tmpFile.exists()) tmpFile.delete()
        } catch (_: Exception) {}
    }

    fun load(includeHidden: Boolean): LinkedHashMap<String, MutableList<Pic>> {
        val target = File(directory, ALBUM_CACHE_FILE)
        if (!target.isFile) return linkedMapOf()
        val nomediaMemo = if (includeHidden) null else hashMapOf<String, Boolean>()
        return try {
            val json = JSONArray(target.readText(Charsets.UTF_8))
            linkedMapOf<String, MutableList<Pic>>().apply {
                for (i in 0 until json.length()) {
                    val album = json.getJSONObject(i)
                    val folder = album.getString("folder")
                    if (!includeHidden &&
                        (hasHiddenPathComponent(folder) || hasNomediaInAncestors(File(folder), storageRoot, nomediaMemo))
                    ) continue
                    val photos = mutableListOf<Pic>()
                    val pics = album.getJSONArray("photos")
                    for (j in 0 until pics.length()) {
                        val p = pics.getJSONObject(j)
                        val path = p.getString("path")
                        if (path.startsWith("content:") || (!includeHidden && hasHiddenPathComponent(path))) continue
                        val file = File(path)
                        val cachedSize = p.optLong("size", -1L)
                        val cachedModified = p.optLong("modified", 0L)
                        if (file.isFile && (cachedSize == -1L ||
                                (file.length() == cachedSize && cachedTimestampMatches(file.lastModified(), cachedModified)))
                        ) {
                            photos += Pic(path, p.getString("folder"), cachedModified, file.length())
                        }
                    }
                    if (photos.isNotEmpty() || File(folder, GALLERY_SIGNATURE).exists()) {
                        put(folder, photos)
                    }
                }
            }
        } catch (_: Exception) {
            linkedMapOf()
        }
    }
}
