package mini.pic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun exactThresholdAndLastMotion() {
        val swipe = PhotoSwipe(4f)
        swipe.drag(0f, 45f, 20f)
        assertEquals(0, swipe.step(20f))
        swipe.drag(0f, .1f, .1f)
        assertEquals(-1, swipe.step(20f))
    }

    @Test fun reverseClosesThePageBeforePanning() {
        val swipe = PhotoSwipe(4f)
        swipe.drag(0f, -50f, -45f)
        assertEquals(0f, swipe.closeBeforePan(10f), 0f)
        assertEquals(-35f, swipe.drag(0f, 10f, 0f), 0f)
        assertEquals(1, swipe.step(20f))
        assertEquals(5f, swipe.closeBeforePan(40f), 0f)
        assertEquals(0f, swipe.drag(0f, 40f, 0f), 0f)
        assertEquals(0, swipe.step(20f))
    }

    @Test fun earlyDiagonalMoveDoesNotBlockVerticalSwipe() {
        val swipe = PhotoSwipe(4f)
        assertEquals(0f, swipe.drag(6f, -5f, -5f), 0f)
        assertEquals(-21f, swipe.drag(1f, -16f, -16f), 0f)
        assertEquals(1, swipe.step(20f))
        swipe.reset()
        assertEquals(0, swipe.step(20f))
    }

    @Test fun inwardMotionAndHorizontalGesturesDoNotFlipThePage() {
        val swipe = PhotoSwipe(4f)
        swipe.drag(0f, 63f, 63f)
        val remainder = swipe.closeBeforePan(-50f)
        swipe.drag(0f, -50f, remainder)
        assertEquals(0, swipe.step(20f))
        swipe.reset()
        swipe.drag(70f, 5f, 5f)
        swipe.drag(0f, 70f, 70f)
        assertEquals(0, swipe.step(20f))
        swipe.reset()
        assertEquals(0, swipe.step(20f))
    }

    @Test fun fastFlickTriggersPageSwitchAfterMinimumDistance() {
        val swipe = PhotoSwipe(4f)
        swipe.drag(0f, -14f, -14f)
        assertEquals(0, swipe.step(threshold = 36f, velocityY = -500f, flingVelocity = 320f, minFlingDistance = 15f))
        assertEquals(1, swipe.step(threshold = 36f, velocityY = -500f, flingVelocity = 320f, minFlingDistance = 10f))
        assertEquals(0, swipe.step(threshold = 36f, velocityY = -200f, flingVelocity = 320f, minFlingDistance = 10f))

        swipe.reset()
        swipe.drag(0f, 12f, 12f)
        assertEquals(-1, swipe.step(threshold = 36f, velocityY = 400f, flingVelocity = 320f, minFlingDistance = 10f))
    }

    @Test fun oppositeVelocityCancelsDistanceFlip() {
        val swipe = PhotoSwipe(4f)
        swipe.drag(0f, -60f, -60f)
        assertEquals(0, swipe.step(threshold = 36f, velocityY = 250f, flingVelocity = 320f, minFlingDistance = 10f, cancelVelocity = 200f))
        assertEquals(1, swipe.step(threshold = 36f, velocityY = 150f, flingVelocity = 320f, minFlingDistance = 10f, cancelVelocity = 200f))

        swipe.reset()
        swipe.drag(0f, 60f, 60f)
        assertEquals(0, swipe.step(threshold = 36f, velocityY = -220f, flingVelocity = 320f, minFlingDistance = 10f, cancelVelocity = 200f))
    }

    @Test fun edgeSwipeUsesDistanceVelocityAndCancelRules() {
        assertTrue(shouldTriggerEdgeSwipe(dx = 60f, velocityX = 0f, fromLeft = true, distanceThreshold = 48f, flingVelocity = 320f, minFlingDistance = 12f, cancelVelocity = 200f))
        assertTrue(shouldTriggerEdgeSwipe(dx = 16f, velocityX = 400f, fromLeft = true, distanceThreshold = 48f, flingVelocity = 320f, minFlingDistance = 12f, cancelVelocity = 200f))
        assertFalse(shouldTriggerEdgeSwipe(dx = 8f, velocityX = 500f, fromLeft = true, distanceThreshold = 48f, flingVelocity = 320f, minFlingDistance = 12f, cancelVelocity = 200f))
        assertFalse(shouldTriggerEdgeSwipe(dx = 80f, velocityX = -250f, fromLeft = true, distanceThreshold = 48f, flingVelocity = 320f, minFlingDistance = 12f, cancelVelocity = 200f))

        assertTrue(shouldTriggerEdgeSwipe(dx = -20f, velocityX = -380f, fromLeft = false, distanceThreshold = 48f, flingVelocity = 320f, minFlingDistance = 12f, cancelVelocity = 200f))
        assertFalse(shouldTriggerEdgeSwipe(dx = -70f, velocityX = 240f, fromLeft = false, distanceThreshold = 48f, flingVelocity = 320f, minFlingDistance = 12f, cancelVelocity = 200f))
        assertFalse(shouldTriggerEdgeSwipe(dx = 40f, velocityX = 400f, fromLeft = false, distanceThreshold = 48f, flingVelocity = 320f, minFlingDistance = 12f, cancelVelocity = 200f))
    }
}
