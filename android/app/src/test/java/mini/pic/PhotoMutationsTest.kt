package mini.pic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoMutationsTest {
    private val albumA = "/storage/Pictures/AlbumA"
    private val albumB = "/storage/Pictures/AlbumB"
    private val hiddenAlbum = "/storage/Pictures/.Secret"

    private fun pic(folder: String, name: String, modified: Long) =
        Pic("$folder/$name", folder, modified, size = 100L)

    @Test fun deleteRemovesPhotoAndDropsEmptyAlbumWhenNotSigned() {
        val p1 = pic(albumA, "1.jpg", 200L)
        val p2 = pic(albumA, "2.jpg", 100L)
        val other = pic(albumB, "b.jpg", 50L)
        val initial = linkedMapOf(
            albumA to listOf(p1, p2),
            albumB to listOf(other),
        )

        val afterFirst = applyPhotoMutation(
            current = initial,
            removedPath = p1.path,
            removedFolder = albumA,
            includeHidden = false,
            keepEmptySourceAlbum = false,
        )
        assertEquals(listOf(p2), afterFirst.snapshot[albumA])
        assertEquals(listOf(other), afterFirst.snapshot[albumB])
        assertEquals(setOf(p1.path), afterFirst.staleCoverPaths)

        val afterLast = applyPhotoMutation(
            current = afterFirst.snapshot,
            removedPath = p2.path,
            removedFolder = albumA,
            includeHidden = false,
            keepEmptySourceAlbum = false,
        )
        assertFalse(afterLast.snapshot.containsKey(albumA))
        assertEquals(listOf(other), afterLast.snapshot[albumB])
    }

    @Test fun deleteKeepsEmptySourceAlbumWhenSignaturePresentAndPreservesUnrelatedEmptyAlbums() {
        val only = pic(albumA, "only.jpg", 100L)
        val initial = linkedMapOf(
            albumA to listOf(only),
            albumB to emptyList(),
        )

        val result = applyPhotoMutation(
            current = initial,
            removedPath = only.path,
            removedFolder = albumA,
            includeHidden = false,
            keepEmptySourceAlbum = true,
        )
        assertTrue(result.snapshot.containsKey(albumA))
        assertTrue(result.snapshot[albumA]!!.isEmpty())
        assertTrue(result.snapshot.containsKey(albumB))
    }

    @Test fun moveRemovesFromSourceAndInsertsSortedIntoDestination() {
        val p1 = pic(albumA, "1.jpg", 300L)
        val p2 = pic(albumA, "2.jpg", 100L)
        val bOld = pic(albumB, "old.jpg", 50L)
        val bNew = pic(albumB, "new.jpg", 400L)
        val moved = pic(albumB, "1.jpg", 250L)
        val initial = linkedMapOf(
            albumA to listOf(p1, p2),
            albumB to listOf(bNew, bOld),
        )

        val result = applyPhotoMutation(
            current = initial,
            removedPath = p1.path,
            removedFolder = albumA,
            addedPic = moved,
            includeHidden = false,
            keepEmptySourceAlbum = false,
        )
        assertEquals(listOf(p2), result.snapshot[albumA])
        assertEquals(listOf(bNew, moved, bOld), result.snapshot[albumB])
        assertEquals(setOf(p1.path, moved.path), result.staleCoverPaths)
    }

    @Test fun copyKeepsSourceAndCreatesNewDestinationAlbumIfVisible() {
        val p1 = pic(albumA, "1.jpg", 300L)
        val copied = pic(albumB, "1.jpg", 350L)
        val hiddenCopy = pic(hiddenAlbum, ".1.jpg", 360L)
        val initial = linkedMapOf(albumA to listOf(p1))

        val visibleResult = applyPhotoMutation(
            current = initial,
            addedPic = copied,
            includeHidden = false,
        )
        assertEquals(listOf(p1), visibleResult.snapshot[albumA])
        assertEquals(listOf(copied), visibleResult.snapshot[albumB])

        val hiddenFiltered = applyPhotoMutation(
            current = initial,
            addedPic = hiddenCopy,
            includeHidden = false,
        )
        assertFalse(hiddenFiltered.snapshot.containsKey(hiddenAlbum))

        val hiddenIncluded = applyPhotoMutation(
            current = initial,
            addedPic = hiddenCopy,
            includeHidden = true,
        )
        assertEquals(listOf(hiddenCopy), hiddenIncluded.snapshot[hiddenAlbum])
    }

    @Test fun photoVisibilityRenameReplacesInSameFolderOrRemovesWhenHidden() {
        val pub = pic(albumA, "photo.jpg", 100L)
        val hidden = pic(albumA, ".photo.jpg", 100L)
        val initial = linkedMapOf(albumA to listOf(pub))

        val hideWithHiddenOff = applyPhotoMutation(
            current = initial,
            removedPath = pub.path,
            removedFolder = albumA,
            addedPic = hidden,
            includeHidden = false,
            keepEmptySourceAlbum = false,
        )
        assertFalse(hideWithHiddenOff.snapshot.containsKey(albumA))

        val hideWithHiddenOn = applyPhotoMutation(
            current = initial,
            removedPath = pub.path,
            removedFolder = albumA,
            addedPic = hidden,
            includeHidden = true,
            keepEmptySourceAlbum = false,
        )
        assertEquals(listOf(hidden), hideWithHiddenOn.snapshot[albumA])
    }

    @Test fun validatesPhotoRenameNamesIncludingHiddenDotPrefix() {
        assertEquals("renamed.jpg", validPhotoRenameName("a.jpg", "renamed.jpg"))
        assertEquals("renamed.JPG", validPhotoRenameName("a.jpg", "  renamed.JPG  "))
        assertEquals(".a.jpg", validPhotoRenameName("a.jpg", ".a.jpg"))
        assertEquals(".secret.webp", validPhotoRenameName("a.webp", ".secret.webp"))
        assertEquals("visible.jpg", validPhotoRenameName(".visible.jpg", "visible.jpg"))
        assertEquals(".multi.dot.png", validPhotoRenameName("a.png", ".multi.dot.png"))

        assertEquals(null, validPhotoRenameName("a.jpg", "a.jpg"))
        assertEquals(null, validPhotoRenameName("a.jpg", ""))
        assertEquals(null, validPhotoRenameName("a.jpg", "   "))
        assertEquals(null, validPhotoRenameName("a.jpg", "."))
        assertEquals(null, validPhotoRenameName("a.jpg", ".."))
        assertEquals(null, validPhotoRenameName("a.jpg", ".jpg"))
        assertEquals(null, validPhotoRenameName("a.jpg", ".hidden"))
        assertEquals(null, validPhotoRenameName("a.jpg", "notes.txt"))
        assertEquals(null, validPhotoRenameName("a.jpg", ".nomedia"))
        assertEquals(null, validPhotoRenameName("a.jpg", GALLERY_SIGNATURE))
        assertEquals(null, validPhotoRenameName("a.jpg", "../b.jpg"))
        assertEquals(null, validPhotoRenameName("a.jpg", "sub/b.jpg"))
        assertEquals(null, validPhotoRenameName("a.jpg", "a:b.jpg"))
    }
}
