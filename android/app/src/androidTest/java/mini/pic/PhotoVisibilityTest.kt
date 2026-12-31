package mini.pic

import android.content.Intent
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PhotoVisibilityTest {
    @Test fun releasesUsesExactBrowsableViewIntent() {
        val intent = releasesIntent()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https://github.com/Mooncyer/MiniPic/releases", intent.dataString)
        assertEquals(setOf(Intent.CATEGORY_BROWSABLE), intent.categories)
        assertNull(intent.component)
        assertNull(intent.`package`)
    }

    @Test fun namesAndViewerFallbackFollowVisibilityRules() {
        assertEquals(".my.photo.PNG", photoVisibilityName("my.photo.PNG", hide = true))
        assertEquals("my.photo.PNG", photoVisibilityName("...my.photo.PNG", hide = false))
        assertNull(photoVisibilityName("photo.png", hide = false))
        assertNull(photoVisibilityName(".photo.png", hide = true))
        assertNull(photoVisibilityName("...", hide = false))
        assertNull(photoVisibilityName(GALLERY_SIGNATURE, hide = false))
        assertNull(photoVisibilityName(GALLERY_SIGNATURE.trimStart('.'), hide = true))
        assertEquals(1, photoIndexAfterRemoval(1, remainingCount = 2))
        assertEquals(1, photoIndexAfterRemoval(2, remainingCount = 2))
        assertNull(photoIndexAfterRemoval(0, remainingCount = 0))
    }

    @Test fun hideAndPublishKeepBytesAndNeverReplaceAnExistingEntry() = withStorage { root ->
        val store = PhotoVisibilityFiles(root)
        val source = File(root, "photo.png").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
        val bytes = source.readBytes()
        val hidden = File(root, ".photo.png").apply { writeText("already there") }
        File(root, GALLERY_SIGNATURE).writeText("album marker")
        val hiding = checkNotNull(store.target(source.path, hide = true))
        assertEquals(PhotoVisibilityResult.CONFLICT, store.change(hiding).result)
        assertArrayEquals(bytes, source.readBytes())
        assertEquals("already there", hidden.readText())
        assertTrue(hidden.delete())

        val done = store.change(hiding)
        assertEquals(PhotoVisibilityResult.DONE, done.result)
        assertEquals(hidden.path, done.photo?.path)
        assertTrue(done.keepEmptyAlbum)
        assertFalse(source.exists())
        assertArrayEquals(bytes, hidden.readBytes())
        assertFalse(photoCoverIsDefinitelyMissing(hidden.path))

        val extraDots = File(root, "...photo.png")
        assertTrue(hidden.renameTo(extraDots))
        assertTrue(photoCoverIsDefinitelyMissing(hidden.path))
        val publishing = checkNotNull(store.target(extraDots.path, hide = false))
        assertEquals(PhotoVisibilityResult.DONE, store.change(publishing).result)
        assertFalse(extraDots.exists())
        assertArrayEquals(bytes, source.readBytes())
    }

    @Test fun sourceLinksAndTraversalAreRefusedAndDanglingTargetsConflict() = withStorage { root ->
        val store = PhotoVisibilityFiles(root)
        val source = File(root, "photo.png").apply { writeText("source") }
        val symlink = File(root, "link.png")
        Os.symlink(source.path, symlink.path)
        val sourceLinkTarget = checkNotNull(store.target(symlink.path, hide = true))
        assertEquals(PhotoVisibilityResult.FAILED, store.change(sourceLinkTarget).result)
        assertEquals("source", source.readText())
        assertFalse(File(root, ".link.png").exists())

        val hidden = File(root, ".photo.png")
        val missing = File(root, "missing.png")
        Os.symlink(missing.path, hidden.path)
        val hiding = checkNotNull(store.target(source.path, hide = true))
        assertEquals(PhotoVisibilityResult.CONFLICT, store.change(hiding).result)
        assertEquals(missing.path, Os.readlink(hidden.path))
        assertEquals("source", source.readText())
        assertNull(store.target(File(root, "../outside.png").path, hide = true))
        assertNull(store.target(File(root.parentFile, "outside.png").path, hide = true))
        assertNotNull(store.target(File(root, "unopened.png").path, hide = true))
    }

    @Test fun renameSupportsNormalAndHiddenNamesAndRefusesConflicts() = withStorage { root ->
        val store = PhotoVisibilityFiles(root)
        val original = File(root, "alpha.png").apply { writeBytes(byteArrayOf(7, 8, 9)) }
        val existing = File(root, "beta.png").apply { writeText("keep me") }
        File(root, GALLERY_SIGNATURE).writeText("marker")

        assertNull(store.renameTarget(original.path, "alpha.png"))
        assertNull(store.renameTarget(original.path, ".hidden"))
        assertNull(store.renameTarget(original.path, GALLERY_SIGNATURE))
        assertNull(store.renameTarget(original.path, ".nomedia"))

        val conflictTarget = checkNotNull(store.renameTarget(original.path, "beta.png"))
        assertEquals(PhotoVisibilityResult.CONFLICT, store.rename(conflictTarget).result)
        assertArrayEquals(byteArrayOf(7, 8, 9), original.readBytes())
        assertEquals("keep me", existing.readText())

        val normalTarget = checkNotNull(store.renameTarget(original.path, "renamed.png"))
        val normalResult = store.rename(normalTarget)
        assertEquals(PhotoVisibilityResult.DONE, normalResult.result)
        assertTrue(normalResult.keepEmptyAlbum)
        assertEquals(File(root, "renamed.png").path, normalResult.photo?.path)
        assertFalse(original.exists())

        val hideTarget = checkNotNull(store.renameTarget(normalResult.photo!!.path, ".secret.png"))
        val hideResult = store.rename(hideTarget)
        assertEquals(PhotoVisibilityResult.DONE, hideResult.result)
        assertEquals(File(root, ".secret.png").path, hideResult.photo?.path)
        assertTrue(File(hideResult.photo!!.path).name.startsWith('.'))

        val unhideTarget = checkNotNull(store.renameTarget(hideResult.photo!!.path, "public.png"))
        val unhideResult = store.rename(unhideTarget)
        assertEquals(PhotoVisibilityResult.DONE, unhideResult.result)
        assertEquals(File(root, "public.png").path, unhideResult.photo?.path)
        assertArrayEquals(byteArrayOf(7, 8, 9), File(root, "public.png").readBytes())
    }

    private fun withStorage(test: (File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File.createTempFile("photo-visibility", null, context.cacheDir).canonicalFile
        check(root.delete() && root.mkdir())
        try {
            test(root)
        } finally {
            root.deleteRecursively()
        }
    }
}
