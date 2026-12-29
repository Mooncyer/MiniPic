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

    @Test fun encodeDecodeRoundTripsUnicodePathsAndRejectsCorruptValues() {
        val original = MangaReadingProgress("/storage/漫画 2026/第02话.webp", 12, 0.725f)
        assertEquals(original, decodeMangaProgress(encodeMangaProgress(original)))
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

        assertEquals(
            MangaReadingProgress("$renamed${File.separator}05.png", 4, 0.35f),
            remapMangaProgress(progress, source, renamed),
        )
        assertEquals(sibling, remapMangaProgress(sibling, source, renamed))
        assertNull(remapMangaProgress(progress, source, null))
    }
}
