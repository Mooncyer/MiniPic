package mini.pic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class MangaProgressTest {
    @Test fun calculatesAndRestoresPagePathAndScrollRatio() {
        val pages = listOf(
            Pic("/storage/Manga/01.png", "/storage/Manga", 1L),
            Pic("/storage/Manga/02.png", "/storage/Manga", 2L),
            Pic("/storage/Manga/03.png", "/storage/Manga", 3L),
        )
        val tops = floatArrayOf(0f, 500f, 1500f, 2000f)

        val progress = calculateMangaProgress(pages, tops, contentOffset = 1800f, zoom = 2f)!!
        assertEquals(1, progress.pageIndex)
        assertEquals("/storage/Manga/02.png", progress.pagePath)
        assertEquals(0.4f, progress.pageOffsetRatio, 0.001f)

        val restored = resolveMangaRestore(pages, progress)
        assertEquals(1, restored.first)
        assertEquals(0.4f, restored.second, 0.001f)
    }

    @Test fun fallsBackToClampedIndexWhenSavedPathIsMissing() {
        val pages = listOf(
            Pic("/storage/Manga/01.png", "/storage/Manga", 1L),
            Pic("/storage/Manga/02.png", "/storage/Manga", 2L),
        )
        val saved = MangaReadingProgress("/storage/Manga/deleted.png", pageIndex = 9, pageOffsetRatio = 0.6f)
        assertEquals(1 to 0f, resolveMangaRestore(pages, saved))
    }

    private fun assertProgressEquals(expected: MangaReadingProgress, actual: MangaReadingProgress?) {
        assertEquals(expected.pagePath, actual?.pagePath)
        assertEquals(expected.pageIndex, actual?.pageIndex)
        assertEquals(expected.pageOffsetRatio, actual?.pageOffsetRatio ?: Float.NaN, 0f)
    }

    @Test fun encodeDecodeRoundTripsUnicodePathsAndRejectsCorruptValues() {
        val original = MangaReadingProgress("/storage/漫画 2026/第02话.webp", 12, 0.725f)
        assertProgressEquals(original, decodeMangaProgress(encodeMangaProgress(original)))
        assertNull(decodeMangaProgress(null))
        assertNull(decodeMangaProgress(""))
        assertNull(decodeMangaProgress("broken"))
        assertNull(decodeMangaProgress("-1\t0.2\t/a.png"))
        assertNull(decodeMangaProgress("1\tNaN\t/a.png"))
        assertNull(decodeMangaProgress("1\t0.5\t"))
    }

    @Test fun remapsProgressOnRenameMoveAndDeleteWithoutPrefixCollision() {
        val source = listOf("storage", "Manga").joinToString(File.separator, prefix = File.separator)
        val renamed = listOf("storage", "MangaRenamed").joinToString(File.separator, prefix = File.separator)
        val progress = MangaReadingProgress("$source${File.separator}05.png", 4, 0.35f)
        val sibling = MangaReadingProgress("${source}2${File.separator}05.png", 4, 0.35f)

        assertProgressEquals(
            MangaReadingProgress("$renamed${File.separator}05.png", 4, 0.35f),
            remapMangaProgress(progress, source, renamed),
        )
        assertProgressEquals(sibling, remapMangaProgress(sibling, source, renamed))
        assertNull(remapMangaProgress(progress, source, null))
    }

    @Test fun adjustsOffsetWhenRemovingMangaPage() {
        // Pages: [0..500], [500..1200], [1200..2000], [2000..2600]
        val tops = floatArrayOf(0f, 500f, 1200f, 2000f, 2600f)

        // Removing page 0 (0..500) strictly above offset 1000 keeps pixels frozen -> 500
        assertEquals(500f, mangaOffsetAfterPageRemoval(tops, removedIndex = 0, contentOffset = 1000f, zoom = 1f, viewportHeight = 400), 0.001f)
        // With zoom 2f: removed height is 1000, offset 1600 -> 600
        assertEquals(600f, mangaOffsetAfterPageRemoval(tops, removedIndex = 0, contentOffset = 1600f, zoom = 2f, viewportHeight = 400), 0.001f)
        // Removing page 1 (500..1200) containing viewport top 800 aligns to page 1's top (500)
        assertEquals(500f, mangaOffsetAfterPageRemoval(tops, removedIndex = 1, contentOffset = 800f, zoom = 1f, viewportHeight = 400), 0.001f)
        // Removing page 3 (2000..2600) below viewport top 600 keeps offset 600
        assertEquals(600f, mangaOffsetAfterPageRemoval(tops, removedIndex = 3, contentOffset = 600f, zoom = 1f, viewportHeight = 400), 0.001f)
        // Removing last page when scrolled near bottom clamps to new maxOffset (2000 - 400 = 1600)
        assertEquals(1600f, mangaOffsetAfterPageRemoval(tops, removedIndex = 3, contentOffset = 2200f, zoom = 1f, viewportHeight = 400), 0.001f)
        // Single remaining page returns 0
        assertEquals(0f, mangaOffsetAfterPageRemoval(floatArrayOf(0f, 500f), removedIndex = 0, contentOffset = 100f, zoom = 1f, viewportHeight = 400), 0.001f)
    }
}
