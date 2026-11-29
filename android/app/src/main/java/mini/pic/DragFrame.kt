package mini.pic

import android.view.View

/** Coalesce touch samples without retaining a detached view. */
internal class DragFrame(private val horizontal: Boolean) {
    private var view: View? = null
    private var offset = 0f
    private val callback = Runnable { apply() }

    fun schedule(target: View, value: Float) {
        if (view !== target) {
            cancel()
            view = target
            target.postOnAnimation(callback)
        }
        offset = value
    }

    fun flush() {
        view?.removeCallbacks(callback)
        apply()
    }

    fun cancel() {
        view?.removeCallbacks(callback)
        view = null
    }

    private fun apply() {
        val target = view ?: return
        view = null
        if (horizontal) target.translationX = offset else target.translationY = offset
    }
}
