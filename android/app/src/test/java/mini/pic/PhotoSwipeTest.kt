package mini.pic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoSwipeTest {
    @Test fun onlyOverflowCountsTowardPageSwitch() {
        val swipe = PhotoSwipe(4f)
        assertEquals(0f, swipe.drag(0f, -120f, 0f), 0f)
        assertEquals(-15f, swipe.drag(0f, -40f, -15f), 0f)
        assertEquals(0, swipe.step(20f))
        assertEquals(-45f, swipe.drag(2f, -30f, -30f), 0f)
        assertEquals(1, swipe.step(20f))
        swipe.reset()
        swipe.drag(0f, 48f, 48f)
        assertEquals(-1, swipe.step(20f))
    }

    @Test fun thresholdIsTwentyPixelsAndRequiresContinuedOutwardMotion() {
        val swipe = PhotoSwipe(4f)
        swipe.drag(0f, -30f, -19.9f)
        assertEquals(0, swipe.step(20f))
        swipe.drag(0f, -1f, -0.2f)
        assertEquals(1, swipe.step(20f))
    }

    @Test fun visualOverscrollUsesNonlinearResistance() {
        val swipe = PhotoSwipe(4f)
        swipe.drag(0f, -100f, -20f)
        val eased = photoSwipeVisualDistance(swipe.distance, 60f)
        assertTrue(kotlin.math.abs(eased) < 20f)
        assertTrue(eased < 0f)
        swipe.reset()
        assertEquals(0f, photoSwipeVisualDistance(swipe.distance, 60f), 0f)
    }

    @Test fun inwardMotionAndHorizontalGesturesDoNotFlipThePage() {
        val swipe = PhotoSwipe(4f)
        swipe.drag(0f, 63f, 63f)
        swipe.drag(0f, -10f, 0f)
        assertEquals(0, swipe.step(20f))
        swipe.reset()
        swipe.drag(70f, 5f, 5f)
        swipe.drag(0f, 70f, 70f)
        assertEquals(0, swipe.step(20f))
        swipe.reset()
        assertEquals(0, swipe.step(20f))
    }
}
