package mini.pic

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Checkable
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import mini.ui.MiniTokens
import mini.ui.MiniTransitions
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Motion-token-driven switch row ensuring consistent thumb slide and color transitions
 * across every page and Android/OEM build (Flyme, ColorOS Watch, AOSP).
 */
internal class MotionSwitchRow(
    context: Context,
    private val tokens: MiniTokens,
    title: CharSequence,
    initialChecked: Boolean,
    private val onChange: (Boolean) -> Unit,
) : LinearLayout(context), Checkable {
    private val labelView: TextView
    private val trackView: SwitchTrackView
    private var checkedState = initialChecked
    private var progress = if (initialChecked) 1f else 0f
    private var progressAnimator: ValueAnimator? = null
    private var handlingUserToggle = false
    private var notifying = false

    val titleText: CharSequence
        get() = labelView.text

    init {
        val d = tokens.dimensions
        val c = tokens.colors
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumWidth = dp(d.touchMin)
        minimumHeight = dp(d.touchMin)
        isClickable = true
        isFocusable = true
        setPaddingRelative(dp(d.spaceMd), dp(d.spaceSm), dp(d.spaceMd), dp(d.spaceSm))
        background = buildRowBackground(tokens)

        val textState = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(c.muted, c.onSurface),
        )
        labelView = TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, d.bodySp.toFloat())
            setTextColor(textState)
            letterSpacing = 0f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isDuplicateParentStateEnabled = true
        }
        addView(labelView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        trackView = SwitchTrackView(context, tokens).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setProgress(progress)
        }
        addView(
            trackView,
            LayoutParams(dp(44), dp(24)).apply {
                marginStart = dp(d.spaceSm)
            },
        )
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            isForceDarkAllowed = false
        }
    }

    fun setTitle(title: CharSequence) {
        if (labelView.text != title) labelView.text = title
    }

    override fun isChecked(): Boolean = checkedState

    override fun setChecked(checked: Boolean) {
        setChecked(checked, animate = false)
    }

    fun setChecked(checked: Boolean, animate: Boolean) {
        if (checkedState == checked) return
        checkedState = checked
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
        animateTo(if (checked) 1f else 0f, animate)
        if (handlingUserToggle && !notifying) {
            notifying = true
            try {
                onChange(checked)
            } finally {
                notifying = false
            }
        }
    }

    override fun toggle() {
        setChecked(!checkedState, animate = true)
    }

    override fun performClick(): Boolean {
        if (!isEnabled) return false
        val old = handlingUserToggle
        handlingUserToggle = true
        try {
            toggle()
        } finally {
            handlingUserToggle = old
        }
        super.performClick()
        return true
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        labelView.isEnabled = enabled
        trackView.alpha = if (enabled) 1f else 0.5f
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = Switch::class.java.name
        info.isCheckable = true
        info.isChecked = checkedState
        info.text = labelView.text
    }

    override fun onDetachedFromWindow() {
        cancelProgressAnimator()
        progress = if (checkedState) 1f else 0f
        trackView.setProgress(progress)
        super.onDetachedFromWindow()
    }

    private fun animateTo(target: Float, animate: Boolean) {
        cancelProgressAnimator()
        val motion = tokens.motion
        val duration = MiniTransitions.settleDuration(
            remaining = target - progress,
            span = 1f,
            fullMs = motion.stateFadeMs.toLong(),
            minMs = motion.minSettleMs.toLong(),
        )
        // Avoid isLaidOut: AOSP clears PFLAG3_IS_LAID_OUT on detach, and reattaching a cached page
        // (e.g. cachedSettingsPage) does not re-run descendant layout() until something triggers it.
        if (!animate || !isAttachedToWindow || trackView.width <= 0 || trackView.height <= 0 ||
            !MiniTransitions.isEnabled(context) || duration <= 0L || abs(target - progress) < 0.001f
        ) {
            progress = target
            trackView.setProgress(progress)
            return
        }
        val start = progress
        progressAnimator = ValueAnimator.ofFloat(start, target).apply {
            this.duration = duration
            interpolator = MiniTransitions.interpolator(motion.standardEasing)
            addUpdateListener { animator ->
                progress = animator.animatedValue as Float
                trackView.setProgress(progress)
            }
            start()
        }
    }

    private fun cancelProgressAnimator() {
        progressAnimator?.cancel()
        progressAnimator = null
    }

    private fun buildRowBackground(tokens: MiniTokens): RippleDrawable {
        val c = tokens.colors
        val radius = dp(tokens.dimensions.radius).toFloat()
        val stroke = dp(2).coerceAtLeast(1)
        val focusState = ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(android.R.attr.state_focused),
                intArrayOf(),
            ),
            intArrayOf(Color.TRANSPARENT, c.focus, Color.TRANSPARENT),
        )
        val content = GradientDrawable().apply {
            cornerRadius = radius
            setColor(c.surface)
            setStroke(stroke, focusState)
        }
        val mask = GradientDrawable().apply {
            cornerRadius = radius
            setColor(Color.WHITE)
        }
        val rippleState = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Color.TRANSPARENT, c.neutralRipple),
        )
        return RippleDrawable(rippleState, content, mask).apply { mutate() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private class SwitchTrackView(context: Context, tokens: MiniTokens) : View(context) {
        private val evaluator = ArgbEvaluator()
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1f, 1.5f * resources.displayMetrics.density)
        }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val trackRect = RectF()
        private val trackOffColor = withAlpha(tokens.colors.outline, 0x33)
        private val trackOnColor = withAlpha(tokens.colors.accent, 0x4D)
        private val strokeOffColor = tokens.colors.outline
        private val strokeOnColor = tokens.colors.accent
        private val thumbOffColor = tokens.colors.muted
        private val thumbOnColor = tokens.colors.accent
        private var progress = 0f

        fun setProgress(value: Float) {
            val clamped = value.coerceIn(0f, 1f)
            if (progress == clamped) return
            progress = clamped
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0) return
            val inset = strokePaint.strokeWidth / 2f
            trackRect.set(inset, inset, width - inset, height - inset)
            val trackRadius = trackRect.height() / 2f
            trackPaint.color = evaluator.evaluate(progress, trackOffColor, trackOnColor) as Int
            strokePaint.color = evaluator.evaluate(progress, strokeOffColor, strokeOnColor) as Int
            thumbPaint.color = evaluator.evaluate(progress, thumbOffColor, thumbOnColor) as Int
            canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackPaint)
            canvas.drawRoundRect(trackRect, trackRadius, trackRadius, strokePaint)

            val thumbRadius = height * 0.34f
            val minCx = height / 2f
            val maxCx = width - height / 2f
            val cx = minCx + (maxCx - minCx) * progress
            val cy = height / 2f
            canvas.drawCircle(cx, cy, thumbRadius, thumbPaint)
        }

        private fun withAlpha(argb: Int, alpha: Int): Int =
            (argb and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
    }
}
