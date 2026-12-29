package mini.pic

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GalleryCacheTest {
    @Test fun roundTripsFiltersHiddenAndRecoversFromCorruptJson() = withCacheDir { cacheDir, storageDir ->
        val cache = GalleryCache(cacheDir, storageDir)
        assertTrue(cache.load(includeHidden = true).isEmpty())

        val publicAlbum = File(storageDir, "Public").apply { mkdirs() }
        val hiddenAlbum = File(storageDir, ".Private").apply { mkdirs() }
        val nomediaAlbum = File(storageDir, "NoMedia").apply { mkdirs() }
        val nomediaChild = File(nomediaAlbum, "Child").apply { mkdirs() }
        File(nomediaAlbum, ".nomedia").writeBytes(byteArrayOf())
        val emptyAlbum = File(storageDir, "Empty").apply { mkdirs() }
        File(emptyAlbum, GALLERY_SIGNATURE).writeBytes(byteArrayOf(1))

        val visiblePhoto = File(publicAlbum, "a.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val hiddenPhoto = File(publicAlbum, ".secret.jpg").apply { writeBytes(byteArrayOf(4, 5)) }
        val privatePhoto = File(hiddenAlbum, "p.png").apply { writeBytes(byteArrayOf(6, 7, 8)) }
        val nomediaPhoto = File(nomediaChild, "n.jpg").apply { writeBytes(byteArrayOf(9, 10)) }
        val mediaStoreTimestamp = (visiblePhoto.lastModified() / 1000L) * 1000L

        val snapshot = linkedMapOf(
            publicAlbum.absolutePath to listOf(
                Pic(visiblePhoto.absolutePath, publicAlbum.absolutePath, mediaStoreTimestamp, visiblePhoto.length()),
                Pic(hiddenPhoto.absolutePath, publicAlbum.absolutePath, hiddenPhoto.lastModified(), hiddenPhoto.length()),
                Pic(File(publicAlbum, "missing.jpg").absolutePath, publicAlbum.absolutePath, 1000L, 10L),
            ),
            hiddenAlbum.absolutePath to listOf(
                Pic(privatePhoto.absolutePath, hiddenAlbum.absolutePath, privatePhoto.lastModified(), privatePhoto.length()),
            ),
            nomediaChild.absolutePath to listOf(
                Pic(nomediaPhoto.absolutePath, nomediaChild.absolutePath, nomediaPhoto.lastModified(), nomediaPhoto.length()),
            ),
            emptyAlbum.absolutePath to emptyList(),
        )
        cache.save(snapshot)

        val visibleOnly = cache.load(includeHidden = false)
        assertEquals(setOf(publicAlbum.absolutePath, emptyAlbum.absolutePath), visibleOnly.keys)
        assertEquals(listOf(visiblePhoto.absolutePath), visibleOnly[publicAlbum.absolutePath]?.map { it.path })
        assertTrue(visibleOnly[emptyAlbum.absolutePath]?.isEmpty() == true)

        val withHidden = cache.load(includeHidden = true)
        assertTrue(withHidden.containsKey(hiddenAlbum.absolutePath))
        assertTrue(withHidden.containsKey(nomediaChild.absolutePath))
        assertEquals(2, withHidden[publicAlbum.absolutePath]?.size)

        // Size mismatch invalidates the cached photo entry.
        visiblePhoto.writeBytes(byteArrayOf(1, 2, 3, 4))
        assertFalse(cache.load(includeHidden = false).containsKey(publicAlbum.absolutePath))

        // Corrupt JSON degrades to an empty map without throwing.
        File(cacheDir, "album_cache.json").writeText("{broken-json")
        assertTrue(cache.load(includeHidden = true).isEmpty())
    }

    private fun withCacheDir(test: (cacheDir: File, storageDir: File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "gallery-cache-test-${UUID.randomUUID()}")
        val cacheDir = File(root, "cache").apply { assertTrue(mkdirs()) }
        val storageDir = File(root, "storage").apply { assertTrue(mkdirs()) }
        try {
            test(cacheDir, storageDir)
        } finally {
            root.deleteRecursively()
        }
    }
}
