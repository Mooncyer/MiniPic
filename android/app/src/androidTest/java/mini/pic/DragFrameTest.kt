package mini.pic

import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import mini.ui.MiniDragFrame
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DragFrameTest {
    @Test fun flushAppliesLatestOffsetAndCancelPreventsUpdate() {
        val ins = InstrumentationRegistry.getInstrumentation()
        ins.runOnMainSync {
            val view = View(ins.targetContext)
            val horizontal = MiniDragFrame(horizontal = true)
            horizontal.schedule(view, 12f)
            horizontal.schedule(view, 48f)
            horizontal.flush()
            assertEquals(48f, view.translationX, 0f)

            val vertical = MiniDragFrame(horizontal = false)
            vertical.schedule(view, -30f)
            vertical.cancel()
            vertical.flush()
            assertEquals(0f, view.translationY, 0f)

            val second = View(ins.targetContext)
            horizontal.schedule(view, 10f)
            horizontal.schedule(second, 25f)
            horizontal.flush()
            assertEquals(48f, view.translationX, 0f)
            assertEquals(25f, second.translationX, 0f)
        }
    }
}
