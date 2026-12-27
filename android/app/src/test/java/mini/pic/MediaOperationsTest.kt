package mini.pic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaOperationsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun sanitizesUntrustedProviderFileNames() {
        assertEquals("evil.jpg", sanitizeTransferFileName("../../evil.jpg"))
        assertEquals("photo.png", sanitizeTransferFileName("sub\\dir\\photo.png"))
        assertEquals("a_b_c.jpg", sanitizeTransferFileName("a:b*c.jpg"))
        assertEquals("a_b.jpg", sanitizeTransferFileName("a\u0000b.jpg"))
        assertEquals("image.jpg", sanitizeTransferFileName(".."))
        assertEquals("image.jpg", sanitizeTransferFileName("."))
        assertEquals("image.jpg", sanitizeTransferFileName("   "))
        assertEquals("image.jpg", sanitizeTransferFileName(null))
        assertEquals("copy_nomedia", sanitizeTransferFileName(".nomedia"))
        assertEquals("copy_${GALLERY_SIGNATURE.trimStart('.')}", sanitizeTransferFileName(GALLERY_SIGNATURE))
        assertEquals(".hidden.jpg", sanitizeTransferFileName(".hidden.jpg"))
        assertEquals("normal photo (1).webp", sanitizeTransferFileName("normal photo (1).webp"))
    }

    @Test fun verifiesDirectoryContainmentAndPrivateAppDirs() {
        val album = temp.newFolder("Pictures", "Album")
        val sibling = temp.newFolder("Pictures", "Album2")
        val inside = File(album, "photo.jpg")
        val escaped = File(album, "../Album2/photo.jpg")
        assertTrue(isWithinDirectory(album, inside))
        assertFalse(isWithinDirectory(album, escaped))
        assertFalse(isWithinDirectory(album, File(sibling, "photo.jpg")))

        val privateRoot = temp.newFolder("data", "mini.pic")
        val prefsFile = File(privateRoot, "shared_prefs/settings.xml")
        val publicFile = File(album, "public.jpg")
        assertTrue(isUnderPrivateAppDir(prefsFile, listOf(privateRoot)))
        assertTrue(isUnderPrivateAppDir(privateRoot, listOf(privateRoot)))
        assertFalse(isUnderPrivateAppDir(publicFile, listOf(privateRoot)))
        assertFalse(isUnderPrivateAppDir(File(temp.root, "data/mini.pic2/x.jpg"), listOf(privateRoot)))
    }

    @Test fun matchesOnlyExactExternalImageMediaUris() {
        assertEquals(42L, externalImageMediaId("content://media/external/images/media/42"))
        assertNull(externalImageMediaId("content://media/internal/images/media/42"))
        assertNull(externalImageMediaId("content://media/external/video/media/42"))
        assertNull(externalImageMediaId("content://media/external/downloads/42"))
        assertNull(externalImageMediaId("content://media/external/images/media/42/extra"))
        assertNull(externalImageMediaId("content://media/external/images/media/0"))
        assertNull(externalImageMediaId("content://media/external/images/media/abc"))
        assertNull(externalImageMediaId("content://com.example.provider/external/images/media/42"))
    }

    @Test fun mimeDetectionAndCacheTimestampTolerance() {
        assertEquals("image/jpeg", mimeFromImageName("A.JPG"))
        assertEquals("image/png", mimeFromImageName("a.png"))
        assertEquals("image/webp", mimeFromImageName("a.WEBP"))
        assertEquals("image/gif", mimeFromImageName("a.gif"))
        assertEquals("image/jpeg", mimeFromImageName("unknown.bin"))

        assertTrue(cachedTimestampMatches(12_345L, 12_345L))
        assertTrue(cachedTimestampMatches(12_345L, 12_000L))
        assertFalse(cachedTimestampMatches(13_000L, 12_000L))
        assertFalse(cachedTimestampMatches(12_345L, 12_344L))
        assertFalse(cachedTimestampMatches(500L, 0L))
    }

    @Test fun handlesControlCharsTrailingSeparatorsAndDotfileSuffixes() {
        assertEquals("image.jpg", sanitizeTransferFileName("folder/"))
        assertEquals("image.jpg", sanitizeTransferFileName("folder\\"))
        assertEquals("line_name.png", sanitizeTransferFileName("line\nname.png"))
        assertEquals("tab_name.webp", sanitizeTransferFileName("tab\tname.webp"))
        assertEquals(42L, externalImageMediaId("content://media/external/images/media/42?includePending=1"))
        assertNull(externalImageMediaId("content://media/external/images/media/-1"))
        assertEquals(".photo (1).jpg", uniqueFileName(".photo.jpg") { it == ".photo.jpg" })
        assertEquals(".jpg (1)", uniqueFileName(".jpg") { it == ".jpg" })
    }
}
