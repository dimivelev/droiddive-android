package dev.droiddive.android.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import dev.droiddive.android.ui.design.FloodMotion
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.SpringCurve
import dev.droiddive.android.ui.design.SpringInterpolator
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A stone: a rounded surface in the color of a state, with its content in a column. Main thread only.
 *
 * - A new color floods from a point ([setGround]).
 * - A new height is animated inside the bounds. A stone that grows takes its final size at once and is revealed from
 *   [anchor]. One that shrinks keeps its old size until the movement ends, and then asks for a new layout. So a window
 *   that follows the measured size is resized once for each change.
 */
internal class StoneLayout(context: Context, ground: Ground) : LinearLayout(context) {
    /** The edge that stays in place while the height changes. */
    enum class Anchor { TOP, BOTTOM }

    private val flood = FloodMotion(ground)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillShape = Path()
    private val edgePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = StoneColor.White
        }

    /** The height the content needs, and the one that is moved to. -1 before the first layout. */
    private var neededHeight = 0
    private var goalHeight = -1
    private var shownHeight = 0f
    private var heightAnimator: ValueAnimator? = null
    private var contentAnimator: ValueAnimator? = null
    private var contentColor = ground.ints.content

    val ground: Ground get() = flood.ground

    var anchor: Anchor = Anchor.TOP
        set(value) {
            field = value
            gravity = if (value == Anchor.TOP) Gravity.TOP else Gravity.BOTTOM
            invalidateOutline()
        }

    /** The signal in this stone. Floods start from it, and its colors follow the ground. */
    var signalView: SignalMarkView? = null
        set(value) {
            field = value
            value?.setGround(ground)
        }

    /** The words the color of [onContentColor] belongs to: they change as the edge of the flood reaches them. */
    var wordsView: View? = null

    /** Gets the color for text on the ground: now, and in steps after each [setGround]. */
    var onContentColor: ((Int) -> Unit)? = null
        set(value) {
            field = value
            value?.invoke(contentColor)
        }

    /** The height that is visible now, inside the bounds. */
    val shownHeightPx: Int get() = shownSize()

    /**
     * Called after each step of [shownHeightPx], also during layout, so move neighbours by translation and do not ask
     * for a layout here.
     */
    var onShownHeight: (() -> Unit)? = null

    var cornerRadius: Float = dp(36f)
        set(value) {
            field = value
            invalidateOutline()
            invalidate()
        }

    /**
     * The white edge of a surface over another app, inside the bounds. It has no shadow: the bar's window ends where the
     * stone ends, so a shadow would be cut off in the corners.
     */
    var overApps: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    init {
        orientation = VERTICAL
        gravity = Gravity.TOP
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider =
            object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val top = shownTop()
                    val bottom = top + shownSize()
                    outline.setRoundRect(0, top, width, bottom, radiusFor(bottom - top))
                }
            }
    }

    // ---- Color ---------------------------------------------------------------------------------

    /** Changes the color. It grows from the middle of [from], such as the pressed button, or else from the signal. */
    fun setGround(next: Ground, from: View? = null) {
        if (next == flood.ground) return
        val calm = calmMotion() || !isLaidOut || !isShown
        val at = centerOf(from) ?: centerOf(signalView) ?: floatArrayOf(dp(39f), dp(38f))
        // Kept from the edge that stays in place, because the height may change in the next layout.
        flood.to(next, at[0], at[1] - anchorEdge(), frameSeconds(), calm)
        val words = centerOf(wordsView) ?: at
        val full = FloodMotion.fullRadius(at[0], at[1], width.toFloat(), height.toFloat())
        val share = if (full > 0f) hypot(words[0] - at[0], words[1] - at[1]) / full else 0f
        changeContent(next, if (calm) null else FloodMotion.arrival(share))
        invalidate()
    }

    private fun changeContent(next: Ground, arrival: Double?) {
        contentAnimator?.cancel()
        contentAnimator = null
        val signal = signalView
        signal?.fillColor = next.ints.fill
        if (arrival == null) {
            setContent(next.ints.content, next.ints.stones)
            return
        }
        val fromContent = contentColor
        val fromStones = signal?.stoneColor ?: next.ints.stones
        contentAnimator =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = CONTENT_MS
                startDelay = (arrival * 1000 - CONTENT_MS / 2).toLong().coerceAtLeast(MIN_CONTENT_DELAY_MS)
                addUpdateListener {
                    val k = it.animatedValue as Float
                    setContent(
                        ColorUtils.blendARGB(fromContent, next.ints.content, k),
                        ColorUtils.blendARGB(fromStones, next.ints.stones, k),
                    )
                }
                start()
            }
    }

    private fun setContent(content: Int, stones: Int) {
        signalView?.stoneColor = stones
        if (content == contentColor) return
        contentColor = content
        onContentColor?.invoke(content)
    }

    private fun centerOf(view: View?): FloatArray? {
        if (view == null || !view.isLaidOut) return null
        var parent = view.parent
        while (parent is View && parent !== this) parent = parent.parent
        if (parent !== this) return null
        val rect = Rect(0, 0, view.width, view.height)
        offsetDescendantRectToMyCoords(view, rect)
        return floatArrayOf(rect.exactCenterX(), rect.exactCenterY())
    }

    // ---- Height --------------------------------------------------------------------------------

    /** Ends the change of height at once, for example before the bar is folded. */
    fun finishHeight() {
        stopHeight()
        if (goalHeight >= 0) showHeight(goalHeight.toFloat())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        neededHeight = measuredHeight
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY || !canMoveHeight()) return
        var box = stoneBoxHeight(neededHeight, shownHeight, height)
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) box = min(box, MeasureSpec.getSize(heightMeasureSpec))
        if (box != measuredHeight) setMeasuredDimension(measuredWidth, box)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // Here and not in onMeasure, which may run several times with other sizes.
        if (neededHeight != goalHeight) {
            val move = canMoveHeight()
            goalHeight = neededHeight
            stopHeight()
            if (move) moveHeight(neededHeight) else showHeight(neededHeight.toFloat())
        }
        invalidateOutline()
    }

    private fun canMoveHeight(): Boolean = goalHeight >= 0 && isLaidOut && isShown && !calmMotion()

    /** Leaves the height where it is now. */
    private fun stopHeight() {
        val old = heightAnimator
        // First, because the end of the current animator moves to its goal.
        heightAnimator = null
        old?.cancel()
    }

    private fun moveHeight(goal: Int) {
        val animator =
            ValueAnimator.ofFloat(shownHeight, goal.toFloat()).apply {
                duration = SpringInterpolator.DURATION_MS
                interpolator = MOVE
                addUpdateListener { showHeight(it.animatedValue as Float) }
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (heightAnimator !== animation) return
                            heightAnimator = null
                            showHeight(goal.toFloat())
                        }
                    },
                )
            }
        heightAnimator = animator
        animator.start()
    }

    private fun showHeight(value: Float) {
        shownHeight = value
        invalidateOutline()
        invalidate()
        onShownHeight?.invoke()
        // The old size was kept only for the movement.
        if (heightAnimator == null && height > goalHeight) {
            if (isInLayout) post { requestLayout() } else requestLayout()
        }
    }

    private fun shownSize(): Int = min(shownHeight.roundToInt(), height).coerceAtLeast(0)

    private fun shownTop(): Int = if (anchor == Anchor.TOP) 0 else height - shownSize()

    private fun anchorEdge(): Float = if (anchor == Anchor.TOP) 0f else height.toFloat()

    private fun radiusFor(size: Int): Float = min(cornerRadius, min(width, size) / 2f)

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        contentAnimator?.end()
        contentAnimator = null
        flood.frame(frameSeconds(), calm = true)
        finishHeight()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate()
    }

    /** Hiding for a capture is INVISIBLE and lets a movement go on. A stone that is GONE comes back at its new size. */
    override fun setVisibility(visibility: Int) {
        super.setVisibility(visibility)
        if (visibility == GONE) {
            finishHeight()
            goalHeight = -1
        }
    }

    // ---- Drawing -------------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pouring = flood.frame(frameSeconds(), calmMotion())
        canvas.save()
        if (overApps) clipUnderEdge(canvas)
        flood.forEach { ground, x, fromEdge, reach ->
            paint.color = ground.ints.fill
            if (reach >= 1f) {
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            } else {
                val y = fromEdge + anchorEdge()
                canvas.drawCircle(x, y, FloodMotion.fullRadius(x, y, width.toFloat(), height.toFloat()) * reach, paint)
            }
        }
        canvas.restore()
        if (pouring && isShown) postInvalidateOnAnimation()
    }

    /** Ends the fill in the middle of the white edge. Up to the outline, it would show as a thin line around the edge. */
    private fun clipUnderEdge(canvas: Canvas) {
        val inset = dp(EDGE_DP / 2)
        val top = shownTop().toFloat()
        val radius = (radiusFor(shownSize()) - inset).coerceAtLeast(0f)
        fillShape.rewind()
        fillShape.addRoundRect(inset, top + inset, width - inset, top + shownSize() - inset, radius, radius, Path.Direction.CW)
        canvas.clipPath(fillShape)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!overApps) return
        val top = shownTop().toFloat()
        val radius = radiusFor(shownSize())
        // Twice as wide, because the outline cuts off the outer half.
        edgePaint.strokeWidth = 2 * dp(EDGE_DP)
        canvas.drawRoundRect(0f, top, width.toFloat(), top + shownSize(), radius, radius, edgePaint)
    }

    private companion object {
        const val CONTENT_MS = 120L
        const val MIN_CONTENT_DELAY_MS = 20L
        const val EDGE_DP = 2f
        val MOVE = SpringInterpolator(SpringCurve.Move)
    }
}

/**
 * The height a stone takes in its parent: what it needs, or the size it has while more than that is still [shown].
 */
internal fun stoneBoxHeight(needed: Int, shown: Float, current: Int): Int =
    if (needed < ceil(shown).toInt()) max(needed, current) else needed
