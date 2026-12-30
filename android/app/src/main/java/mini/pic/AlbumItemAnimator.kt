package mini.pic

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import mini.ui.MiniMotion
import mini.ui.MiniTransitions

/** Lightweight RecyclerView item animator aligned with MiniUI motion duration and standard easing. */
internal class AlbumItemAnimator(private val motion: MiniMotion) : SimpleItemAnimator() {
    private val pendingRemovals = ArrayList<RecyclerView.ViewHolder>()
    private val pendingAdditions = ArrayList<RecyclerView.ViewHolder>()
    private val pendingMoves = ArrayList<MoveInfo>()
    private val pendingChanges = ArrayList<ChangeInfo>()

    private val removeAnimations = ArrayList<RecyclerView.ViewHolder>()
    private val addAnimations = ArrayList<RecyclerView.ViewHolder>()
    private val moveAnimations = ArrayList<RecyclerView.ViewHolder>()
    private val changeAnimations = ArrayList<RecyclerView.ViewHolder>()

    private data class MoveInfo(
        val holder: RecyclerView.ViewHolder,
        val fromX: Int,
        val fromY: Int,
        val toX: Int,
        val toY: Int,
    )

    private data class ChangeInfo(
        var oldHolder: RecyclerView.ViewHolder?,
        var newHolder: RecyclerView.ViewHolder?,
        val fromX: Int,
        val fromY: Int,
        val toX: Int,
        val toY: Int,
    )

    init {
        val duration = motion.stateFadeMs.toLong()
        addDuration = duration
        removeDuration = duration
        moveDuration = duration
        changeDuration = duration
        supportsChangeAnimations = false
    }

    override fun animateRemove(holder: RecyclerView.ViewHolder): Boolean {
        resetAnimation(holder)
        pendingRemovals += holder
        return true
    }

    override fun animateAdd(holder: RecyclerView.ViewHolder): Boolean {
        resetAnimation(holder)
        if (MiniTransitions.isEnabled(holder.itemView.context) && addDuration > 0L) {
            holder.itemView.alpha = 0f
        }
        pendingAdditions += holder
        return true
    }

    override fun animateMove(
        holder: RecyclerView.ViewHolder,
        fromX: Int,
        fromY: Int,
        toX: Int,
        toY: Int,
    ): Boolean {
        val view = holder.itemView
        val startX = fromX + view.translationX.toInt()
        val startY = fromY + view.translationY.toInt()
        resetAnimation(holder)
        val deltaX = toX - startX
        val deltaY = toY - startY
        if (deltaX == 0 && deltaY == 0) {
            dispatchMoveFinished(holder)
            return false
        }
        if (deltaX != 0) view.translationX = -deltaX.toFloat()
        if (deltaY != 0) view.translationY = -deltaY.toFloat()
        pendingMoves += MoveInfo(holder, startX, startY, toX, toY)
        return true
    }

    override fun animateChange(
        oldHolder: RecyclerView.ViewHolder,
        newHolder: RecyclerView.ViewHolder?,
        fromLeft: Int,
        fromTop: Int,
        toLeft: Int,
        toTop: Int,
    ): Boolean {
        if (oldHolder === newHolder) {
            return animateMove(oldHolder, fromLeft, fromTop, toLeft, toTop)
        }
        val prevTx = oldHolder.itemView.translationX
        val prevTy = oldHolder.itemView.translationY
        val prevAlpha = oldHolder.itemView.alpha
        resetAnimation(oldHolder)
        val deltaX = (toLeft - fromLeft - prevTx).toInt()
        val deltaY = (toTop - fromTop - prevTy).toInt()
        oldHolder.itemView.translationX = prevTx
        oldHolder.itemView.translationY = prevTy
        oldHolder.itemView.alpha = prevAlpha
        if (newHolder != null) {
            resetAnimation(newHolder)
            newHolder.itemView.translationX = -deltaX.toFloat()
            newHolder.itemView.translationY = -deltaY.toFloat()
            newHolder.itemView.alpha = 0f
        }
        pendingChanges += ChangeInfo(oldHolder, newHolder, fromLeft, fromTop, toLeft, toTop)
        return true
    }

    override fun runPendingAnimations() {
        val easing = MiniTransitions.interpolator(motion.standardEasing)

        val removals = pendingRemovals.toList()
        pendingRemovals.clear()
        for (holder in removals) {
            val view = holder.itemView
            if (!MiniTransitions.isEnabled(view.context) || removeDuration <= 0L) {
                dispatchRemoveStarting(holder)
                view.alpha = 1f
                dispatchRemoveFinished(holder)
                continue
            }
            removeAnimations += holder
            dispatchRemoveStarting(holder)
            view.animate()
                .alpha(0f)
                .setDuration(removeDuration)
                .setInterpolator(easing)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        view.alpha = 1f
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        view.animate().setListener(null)
                        view.alpha = 1f
                        dispatchRemoveFinished(holder)
                        removeAnimations.remove(holder)
                        dispatchFinishedWhenDone()
                    }
                })
                .start()
        }

        val moves = pendingMoves.toList()
        pendingMoves.clear()
        for (move in moves) {
            val holder = move.holder
            val view = holder.itemView
            if (!MiniTransitions.isEnabled(view.context) || moveDuration <= 0L) {
                dispatchMoveStarting(holder)
                view.translationX = 0f
                view.translationY = 0f
                dispatchMoveFinished(holder)
                continue
            }
            moveAnimations += holder
            dispatchMoveStarting(holder)
            view.animate()
                .translationX(0f)
                .translationY(0f)
                .setDuration(moveDuration)
                .setInterpolator(easing)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        view.translationX = 0f
                        view.translationY = 0f
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        view.animate().setListener(null)
                        view.translationX = 0f
                        view.translationY = 0f
                        dispatchMoveFinished(holder)
                        moveAnimations.remove(holder)
                        dispatchFinishedWhenDone()
                    }
                })
                .start()
        }

        val changes = pendingChanges.toList()
        pendingChanges.clear()
        for (change in changes) {
            val oldHolder = change.oldHolder
            val newHolder = change.newHolder
            if (oldHolder != null) {
                val view = oldHolder.itemView
                if (!MiniTransitions.isEnabled(view.context) || changeDuration <= 0L) {
                    dispatchChangeStarting(oldHolder, true)
                    view.alpha = 1f
                    view.translationX = 0f
                    view.translationY = 0f
                    dispatchChangeFinished(oldHolder, true)
                } else {
                    changeAnimations += oldHolder
                    dispatchChangeStarting(oldHolder, true)
                    view.animate()
                        .alpha(0f)
                        .translationX((change.toX - change.fromX).toFloat())
                        .translationY((change.toY - change.fromY).toFloat())
                        .setDuration(changeDuration)
                        .setInterpolator(easing)
                        .setListener(object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) {
                                view.animate().setListener(null)
                                view.alpha = 1f
                                view.translationX = 0f
                                view.translationY = 0f
                                dispatchChangeFinished(oldHolder, true)
                                changeAnimations.remove(oldHolder)
                                dispatchFinishedWhenDone()
                            }
                        })
                        .start()
                }
            }
            if (newHolder != null) {
                val view = newHolder.itemView
                if (!MiniTransitions.isEnabled(view.context) || changeDuration <= 0L) {
                    dispatchChangeStarting(newHolder, false)
                    view.alpha = 1f
                    view.translationX = 0f
                    view.translationY = 0f
                    dispatchChangeFinished(newHolder, false)
                } else {
                    changeAnimations += newHolder
                    dispatchChangeStarting(newHolder, false)
                    view.animate()
                        .alpha(1f)
                        .translationX(0f)
                        .translationY(0f)
                        .setDuration(changeDuration)
                        .setInterpolator(easing)
                        .setListener(object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) {
                                view.animate().setListener(null)
                                view.alpha = 1f
                                view.translationX = 0f
                                view.translationY = 0f
                                dispatchChangeFinished(newHolder, false)
                                changeAnimations.remove(newHolder)
                                dispatchFinishedWhenDone()
                            }
                        })
                        .start()
                }
            }
        }

        val additions = pendingAdditions.toList()
        pendingAdditions.clear()
        for (holder in additions) {
            val view = holder.itemView
            if (!MiniTransitions.isEnabled(view.context) || addDuration <= 0L) {
                dispatchAddStarting(holder)
                view.alpha = 1f
                dispatchAddFinished(holder)
                continue
            }
            addAnimations += holder
            dispatchAddStarting(holder)
            view.animate()
                .alpha(1f)
                .setDuration(addDuration)
                .setInterpolator(easing)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        view.alpha = 1f
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        view.animate().setListener(null)
                        view.alpha = 1f
                        dispatchAddFinished(holder)
                        addAnimations.remove(holder)
                        dispatchFinishedWhenDone()
                    }
                })
                .start()
        }
        dispatchFinishedWhenDone()
    }

    override fun endAnimation(item: RecyclerView.ViewHolder) {
        val view = item.itemView
        view.animate().cancel()
        resetView(view)
        if (pendingRemovals.remove(item)) dispatchRemoveFinished(item)
        if (pendingAdditions.remove(item)) dispatchAddFinished(item)
        for (i in pendingMoves.size - 1 downTo 0) {
            if (pendingMoves[i].holder === item) {
                pendingMoves.removeAt(i)
                dispatchMoveFinished(item)
            }
        }
        for (i in pendingChanges.size - 1 downTo 0) {
            val change = pendingChanges[i]
            if (endChangeAnimationIfNecessary(change, item) && change.oldHolder == null && change.newHolder == null) {
                pendingChanges.removeAt(i)
            }
        }
        removeAnimations.remove(item)
        addAnimations.remove(item)
        moveAnimations.remove(item)
        changeAnimations.remove(item)
        dispatchFinishedWhenDone()
    }

    override fun endAnimations() {
        for (i in pendingMoves.size - 1 downTo 0) {
            val item = pendingMoves.removeAt(i).holder
            resetView(item.itemView)
            dispatchMoveFinished(item)
        }
        for (i in pendingRemovals.size - 1 downTo 0) {
            val item = pendingRemovals.removeAt(i)
            resetView(item.itemView)
            dispatchRemoveFinished(item)
        }
        for (i in pendingAdditions.size - 1 downTo 0) {
            val item = pendingAdditions.removeAt(i)
            resetView(item.itemView)
            dispatchAddFinished(item)
        }
        for (i in pendingChanges.size - 1 downTo 0) {
            val change = pendingChanges.removeAt(i)
            change.oldHolder?.let {
                resetView(it.itemView)
                dispatchChangeFinished(it, true)
            }
            change.newHolder?.let {
                resetView(it.itemView)
                dispatchChangeFinished(it, false)
            }
        }
        cancelAll(removeAnimations)
        cancelAll(moveAnimations)
        cancelAll(addAnimations)
        cancelAll(changeAnimations)
        dispatchAnimationsFinished()
    }

    override fun isRunning(): Boolean =
        pendingAdditions.isNotEmpty() ||
            pendingChanges.isNotEmpty() ||
            pendingMoves.isNotEmpty() ||
            pendingRemovals.isNotEmpty() ||
            moveAnimations.isNotEmpty() ||
            removeAnimations.isNotEmpty() ||
            addAnimations.isNotEmpty() ||
            changeAnimations.isNotEmpty()

    private fun resetAnimation(holder: RecyclerView.ViewHolder) {
        endAnimation(holder)
    }

    private fun endChangeAnimationIfNecessary(change: ChangeInfo, item: RecyclerView.ViewHolder): Boolean {
        val oldItem = when {
            change.newHolder === item -> {
                change.newHolder = null
                false
            }
            change.oldHolder === item -> {
                change.oldHolder = null
                true
            }
            else -> return false
        }
        resetView(item.itemView)
        dispatchChangeFinished(item, oldItem)
        return true
    }

    private fun cancelAll(list: List<RecyclerView.ViewHolder>) {
        for (i in list.size - 1 downTo 0) {
            list[i].itemView.animate().cancel()
        }
    }

    private fun resetView(view: View) {
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
    }

    private fun dispatchFinishedWhenDone() {
        if (!isRunning) dispatchAnimationsFinished()
    }
}
