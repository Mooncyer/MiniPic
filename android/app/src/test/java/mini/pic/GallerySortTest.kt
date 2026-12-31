package mini.pic

import org.junit.Assert.assertEquals
import org.junit.Test

class GallerySortTest {
    private val p1 = Pic("/storage/A/10.jpg", "/storage/A", modified = 100L, size = 300L)
    private val p2 = Pic("/storage/A/2.jpg", "/storage/A", modified = 300L, size = 100L)
    private val p3 = Pic("/storage/A/1.jpg", "/storage/A", modified = 200L, size = 500L)

    @Test fun sortModeCyclesAllSixStatesAndDefaultsSafely() {
        assertEquals(SortMode.MODIFIED_DESC, SortMode.fromPref(null))
        assertEquals(SortMode.MODIFIED_DESC, SortMode.fromPref("unknown"))
        val sequence = buildList {
            var mode = SortMode.MODIFIED_DESC
            repeat(6) {
                add(mode)
                mode = mode.next()
            }
            add(mode)
        }
        assertEquals(
            listOf(
                SortMode.MODIFIED_DESC,
                SortMode.MODIFIED_ASC,
                SortMode.NAME_ASC,
                SortMode.NAME_DESC,
                SortMode.SIZE_DESC,
                SortMode.SIZE_ASC,
                SortMode.MODIFIED_DESC,
            ),
            sequence,
        )
        SortMode.values().forEach { assertEquals(it, SortMode.fromPref(it.prefValue)) }
    }

    @Test fun sortsPhotosByModifiedNameAndSizeInBothDirections() {
        val photos = listOf(p1, p2, p3)
        assertEquals(listOf(p2, p3, p1), sortPhotos(photos, SortMode.MODIFIED_DESC))
        assertEquals(listOf(p1, p3, p2), sortPhotos(photos, SortMode.MODIFIED_ASC))
        assertEquals(listOf(p3, p2, p1), sortPhotos(photos, SortMode.NAME_ASC))
        assertEquals(listOf(p1, p2, p3), sortPhotos(photos, SortMode.NAME_DESC))
        assertEquals(listOf(p3, p1, p2), sortPhotos(photos, SortMode.SIZE_DESC))
        assertEquals(listOf(p2, p1, p3), sortPhotos(photos, SortMode.SIZE_ASC))
    }

    @Test fun sortsAlbumsWithNewestPinnedFirstAndEmptyAlbumsLast() {
        val a = "/storage/Album2"
        val b = "/storage/Album10"
        val c = "/storage/Album1"
        val empty = "/storage/Empty"
        val albums = linkedMapOf(
            a to listOf(Pic("$a/1.jpg", a, modified = 200L, size = 100L)),
            b to listOf(Pic("$b/1.jpg", b, modified = 500L, size = 50L)),
            c to listOf(Pic("$c/1.jpg", c, modified = 100L, size = 400L)),
            empty to emptyList(),
        )

        assertEquals(listOf(b, a, c, empty), sortAlbums(albums, SortMode.MODIFIED_DESC, emptyList()).map { it.first })
        assertEquals(listOf(c, a, b, empty), sortAlbums(albums, SortMode.MODIFIED_ASC, emptyList()).map { it.first })
        assertEquals(listOf(c, a, b, empty), sortAlbums(albums, SortMode.NAME_ASC, emptyList()).map { it.first })
        assertEquals(listOf(b, a, c, empty), sortAlbums(albums, SortMode.NAME_DESC, emptyList()).map { it.first })
        assertEquals(listOf(c, a, b, empty), sortAlbums(albums, SortMode.SIZE_DESC, emptyList()).map { it.first })
        assertEquals(listOf(empty, b, a, c), sortAlbums(albums, SortMode.SIZE_ASC, emptyList()).map { it.first })

        // Pin A, then pin C -> newest-pinned C appears first (row-major: index 0=C, 1=A, 2=B, 3=Empty).
        var pinned = emptyList<String>()
        pinned = togglePinnedAlbum(pinned, a)
        pinned = togglePinnedAlbum(pinned, c)
        assertEquals(listOf(c, a), pinned)
        assertEquals(listOf(c, a, b, empty), sortAlbums(albums, SortMode.MODIFIED_DESC, pinned).map { it.first })
        assertEquals(listOf(c, a, b, empty), sortAlbums(albums, SortMode.NAME_DESC, pinned).map { it.first })

        // Unpin C -> A stays pinned at index 0.
        pinned = togglePinnedAlbum(pinned, c)
        assertEquals(listOf(a), pinned)
        assertEquals(listOf(a, b, c, empty), sortAlbums(albums, SortMode.MODIFIED_DESC, pinned).map { it.first })
    }

    @Test fun remapsPinnedAlbumsOnRenameAndDeleteWithoutPrefixCollision() {
        val src = "/storage/Pictures/Art"
        val renamed = "/storage/Pictures/ArtRenamed"
        val sibling = "/storage/Pictures/Art2"
        val pinned = listOf(sibling, src)
        assertEquals(listOf(sibling, renamed), remapPinnedAlbums(pinned, src, renamed))
        assertEquals(listOf(sibling), remapPinnedAlbums(pinned, src, null))
        assertEquals(listOf(renamed, sibling), remapPinnedAlbums(listOf(src, renamed, sibling), src, renamed))
    }
}
