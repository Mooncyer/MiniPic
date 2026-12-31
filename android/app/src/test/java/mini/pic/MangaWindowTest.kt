package mini.pic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaWindowTest {
    @Test
    fun tallScreenLandscapePanelsKeepAllVisibleAndPrefetchPages() {
        val pageCount = 12
        val panelHeight = 608f // 16:9 panel on 1080px width
        val pageTops = FloatArray(pageCount + 1) { it * panelHeight }
        val load = mangaPageWindow(
            pageTops = pageTops,
            pageCount = pageCount,
            contentOffset = 0f,
            viewportHeight = 2400,
            zoom = 1f,
            prefetchAboveScreens = 1f,
            prefetchBelowScreens = 1f,
        )
        val keep = mangaPageWindow(
            pageTops = pageTops,
            pageCount = pageCount,
            contentOffset = 0f,
            viewportHeight = 2400,
            zoom = 1f,
            prefetchAboveScreens = 1.25f,
            prefetchBelowScreens = 1.25f,
            centerPage = 0,
            minRadius = MANGA_MIN_KEEP_RADIUS,
        )
        assertTrue("Expected bottom visible panel (index 3) in load window, got $load", 3 in load)
        assertEquals(0..7, load)
        assertEquals(0..8, keep)
        assertTrue(load.first >= keep.first && load.last <= keep.last)
    }

    @Test
    fun zoomedOutWindowExpandsDynamicallyWithoutEvictingVisiblePages() {
        val pageCount = 20
        val pageTops = FloatArray(pageCount + 1) { it * 600f }
        val load = mangaPageWindow(
            pageTops = pageTops,
            pageCount = pageCount,
            contentOffset = 1200f,
            viewportHeight = 2400,
            zoom = 0.5f,
            prefetchAboveScreens = 1f,
            prefetchBelowScreens = 1f,
        )
        val keep = mangaPageWindow(
            pageTops = pageTops,
            pageCount = pageCount,
            contentOffset = 1200f,
            viewportHeight = 2400,
            zoom = 0.5f,
            prefetchAboveScreens = 1.25f,
            prefetchBelowScreens = 1.25f,
            centerPage = 4,
            minRadius = MANGA_MIN_KEEP_RADIUS,
        )
        // Visible content range is [2400, 7200], spanning indices 4..12.
        assertTrue(4 in load && 12 in load)
        assertTrue(load.first >= keep.first && load.last <= keep.last)
    }

    @Test
    fun smallWatchScreenRetainsMinimumRadiusFloor() {
        val pageCount = 10
        val pageTops = FloatArray(pageCount + 1) { it * 800f }
        val keep = mangaPageWindow(
            pageTops = pageTops,
            pageCount = pageCount,
            contentOffset = 4000f,
            viewportHeight = 496,
            zoom = 1f,
            prefetchAboveScreens = 1.25f,
            prefetchBelowScreens = 1.25f,
            centerPage = 5,
            minRadius = MANGA_MIN_KEEP_RADIUS,
        )
        assertTrue(3 in keep && 7 in keep)
    }

    @Test
    fun emptyPageListReturnsEmptyRange() {
        assertTrue(
            mangaPageWindow(FloatArray(1), 0, 0f, 1920, 1f, 1f, 1f, centerPage = 0, minRadius = 2).isEmpty()
        )
    }
}
