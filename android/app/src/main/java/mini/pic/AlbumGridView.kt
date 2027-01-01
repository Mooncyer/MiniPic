package mini.pic

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import mini.ui.MiniLayout
import mini.ui.MiniMotion
import mini.ui.MiniTransitions

/** Lightweight ScrollView-backed responsive album grid replacing androidx RecyclerView. */
internal class AlbumGridView<E, H : AlbumGridView.Holder>(
    context: Context,
    private val motion: MiniMotion,
    private val gapPx: Int,
    private val keyOf: (E) -> String,
    private val sameContent: (E, E) -> Boolean,
    private val createHolder: () -> H,
    private val bindHolder: (H, E) -> Unit,
    private val unbindHolder: (H) -> Unit,
    private val emptyKey: () -> Int,
    private val createEmptyView: () -> View,
) : ScrollView(context) {

    open class Holder(val itemView: FrameLayout)

    val itemDurationMs: Long = motion.stateFadeMs.toLong()
    var columnCount: Int = 1
        private set
    private var items: List<E> = emptyList()
    private val holdersByKey = linkedMapOf<String, H>()
    private val holderItems = HashMap<String, E>()
    private val orderedHolders = ArrayList<H>()
    private var emptyView: View? = null
    private var lastEmptyKey: Int = -1

    private val grid = object : ViewGroup(context) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val widthPx = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) {
                resources.displayMetrics.widthPixels
            } else {
                MeasureSpec.getSize(widthSpec)
            }
            val innerW = (widthPx - paddingLeft - paddingRight).coerceAtLeast(1)
            val cfg = resources.configuration
            val cols = MiniLayout.columns(innerW / resources.displayMetrics.density, cfg.fontScale, cfg.isScreenRound)
                .coerceAtLeast(1)
            columnCount = cols
            if (items.isEmpty()) {
                val empty = emptyView
                val h = if (empty != null) {
                    empty.measure(
                        MeasureSpec.makeMeasureSpec(innerW, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                    )
                    empty.measuredHeight
                } else 0
                setMeasuredDimension(widthPx, paddingTop + h + paddingBottom)
                return
            }
            val colW = innerW / cols
            val count = orderedHolders.size
            var totalH = paddingTop
            var i = 0
            while (i < count) {
                var rowH = 0
                val rowEnd = minOf(i + cols, count)
                for (j in i until rowEnd) {
                    val child = orderedHolders[j].itemView
                    child.measure(
                        MeasureSpec.makeMeasureSpec(colW, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                    )
                    if (child.measuredHeight > rowH) rowH = child.measuredHeight
                }
                totalH += rowH
                i = rowEnd
            }
            setMeasuredDimension(widthPx, totalH + paddingBottom)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val innerW = (r - l - paddingLeft - paddingRight).coerceAtLeast(1)
            if (items.isEmpty()) {
                emptyView?.let { empty ->
                    empty.layout(paddingLeft, paddingTop, paddingLeft + empty.measuredWidth, paddingTop + empty.measuredHeight)
                }
                return
            }
            val cols = columnCount.coerceAtLeast(1)
            val colW = innerW / cols
            val count = orderedHolders.size
            var y = paddingTop
            var i = 0
            while (i < count) {
                var rowH = 0
                val rowEnd = minOf(i + cols, count)
                for (j in i until rowEnd) {
                    val h = orderedHolders[j].itemView.measuredHeight
                    if (h > rowH) rowH = h
                }
                for (j in i until rowEnd) {
                    val col = j - i
                    val x = paddingLeft + col * colW
                    val child = orderedHolders[j].itemView
                    child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
                }
                y += rowH
                i = rowEnd
            }
        }
    }

    init {
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        addView(grid, LayoutParams(-1, -2))
    }

    val isEmpty: Boolean get() = items.isEmpty()
    val itemCount: Int get() = if (items.isEmpty()) 1 else items.size

    fun itemViewAt(position: Int): View? = orderedHolders.getOrNull(position)?.itemView

    fun refreshEmptyStatusIfChanged() {
        if (items.isNotEmpty()) return
        val nextKey = emptyKey()
        if (nextKey != lastEmptyKey || emptyView == null) {
            lastEmptyKey = nextKey
            emptyView?.let { grid.removeView(it) }
            val nextView = createEmptyView()
            emptyView = nextView
            grid.addView(nextView)
            grid.requestLayout()
        }
    }

    fun submit(next: List<E>) {
        val animate = MiniTransitions.isEnabled(context) && itemDurationMs > 0L && grid.isLaidOut
        val easing = MiniTransitions.interpolator(motion.standardEasing)
        val prevEmpty = items.isEmpty()
        items = next

        if (next.isEmpty()) {
            for (holder in orderedHolders) {
                MiniTransitions.cancelAndReset(holder.itemView)
                unbindHolder(holder)
                grid.removeView(holder.itemView)
            }
            orderedHolders.clear()
            holdersByKey.clear()
            holderItems.clear()
            if (!prevEmpty || emptyView == null || emptyKey() != lastEmptyKey) {
                emptyView?.let { grid.removeView(it) }
                lastEmptyKey = emptyKey()
                val view = createEmptyView()
                emptyView = view
                grid.addView(view)
            }
            grid.requestLayout()
            return
        }

        emptyView?.let {
            grid.removeView(it)
            emptyView = null
        }
        lastEmptyKey = 0

        val nextKeys = HashSet<String>(next.size * 2)
        for (item in next) nextKeys.add(keyOf(item))

        val oldPositions = HashMap<String, Pair<Int, Int>>()
        if (animate) {
            for ((key, holder) in holdersByKey) {
                val v = holder.itemView
                if (v.isLaidOut) oldPositions[key] = v.left to v.top
            }
        }

        val removed = holdersByKey.entries.iterator()
        while (removed.hasNext()) {
            val (key, holder) = removed.next()
            if (key !in nextKeys) {
                MiniTransitions.cancelAndReset(holder.itemView)
                unbindHolder(holder)
                grid.removeView(holder.itemView)
                holderItems.remove(key)
                removed.remove()
            }
        }

        val addedKeys = HashSet<String>()
        orderedHolders.clear()
        for (item in next) {
            val key = keyOf(item)
            val existing = holdersByKey[key]
            val holder = if (existing != null) {
                val oldItem = holderItems[key]
                if (oldItem == null || !sameContent(oldItem, item)) {
                    bindHolder(existing, item)
                }
                existing
            } else {
                createHolder().also { created ->
                    created.itemView.setPadding(gapPx / 2, 0, gapPx - gapPx / 2, gapPx)
                    holdersByKey[key] = created
                    bindHolder(created, item)
                    grid.addView(created.itemView)
                    addedKeys.add(key)
                }
            }
            holderItems[key] = item
            orderedHolders.add(holder)
        }

        grid.requestLayout()

        if (animate && (addedKeys.isNotEmpty() || oldPositions.isNotEmpty())) {
            for (key in addedKeys) {
                val view = holdersByKey[key]?.itemView ?: continue
                view.alpha = 0f
                view.animate().alpha(1f).setDuration(itemDurationMs).setInterpolator(easing).start()
            }
            if (oldPositions.isNotEmpty()) {
                grid.post {
                    if (!grid.isAttachedToWindow) return@post
                    for ((key, oldPos) in oldPositions) {
                        val view = holdersByKey[key]?.itemView ?: continue
                        val dx = oldPos.first - view.left
                        val dy = oldPos.second - view.top
                        if (dx != 0 || dy != 0) {
                            view.translationX = dx.toFloat()
                            view.translationY = dy.toFloat()
                            view.animate().translationX(0f).translationY(0f)
                                .setDuration(itemDurationMs).setInterpolator(easing).start()
                        }
                    }
                }
            }
        }
    }
}
