package dev.droiddive.android.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Looper
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen, transparent, click-through canvas that renders [InkShape] annotations.
 *
 * The view itself never handles touches: the owning window is added with `FLAG_NOT_TOUCHABLE`.
 * Shapes are normalized `0..1000` and re-projected onto the current view size on every draw, so
 * rotation / resize needs no extra bookkeeping. Persistent shapes are capped at [MAX_SHAPES];
 * ripples are transient and remove themselves once their animation completes.
 *
 * Public mutators may be called from any thread but are expected on the main thread (the
 * controller marshals them).
 */
class InkOverlayView(context: Context) : View(context) {

    companion object {
        /** Maximum number of persistent shapes retained (oldest dropped first). */
        const val MAX_SHAPES: Int = 20

        /** Maximum number of simultaneously animating ripples. */
        const val MAX_RIPPLES: Int = 8

        /** Maximum characters rendered in one label pill. */
        const val MAX_LABEL_CHARS: Int = 120

        private const val MAX_TEXT_LABEL_LINES = 6
        private const val SHAPE_LABEL_MAX_LINES = 3
        private const val LABEL_CACHE_LIMIT = 64

        private val COLOR_CYAN = 0xFF5EE7F7.toInt()
        private val COLOR_ORANGE = 0xFFFF7A3D.toInt()
        private val COLOR_PILL_BG = 0xCC0B1220.toInt()
        private val COLOR_CASING = 0x990B1220.toInt()
        private val COLOR_TEXT = 0xFFFFFFFF.toInt()
        private val COLOR_PILL_BORDER = 0x26FFFFFF
        private val WHITESPACE_REGEX = Regex("\\s+")
    }

    private data class ActiveRipple(
        val xNorm: Float,
        val yNorm: Float,
        val longPress: Boolean,
        val startMs: Long,
    )

    private data class LabelMetrics(
        val layout: StaticLayout,
        val width: Float,
        val height: Float,
    )

    private val density: Float = resources.displayMetrics.density

    private fun dp(value: Float): Float = value * density

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private val shapes = ArrayList<InkShape>(MAX_SHAPES)
    private val ripples = ArrayList<ActiveRipple>(MAX_RIPPLES)
    private val labelCache = HashMap<String, LabelMetrics>()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val labelTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT
        textSize = sp(13f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    // ---------------------------------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------------------------------

    /**
     * Replaces the persistent shape list (last [MAX_SHAPES] non-ripple shapes kept). Any
     * [InkShape.Ripple] entries in [shapes] are played as transient ripples and not persisted.
     */
    fun setShapes(shapes: List<InkShape>) {
        onMain {
            val persistent = shapes.filter { it !is InkShape.Ripple }
            val incomingRipples = shapes.filterIsInstance<InkShape.Ripple>()
            this.shapes.clear()
            val start = (persistent.size - MAX_SHAPES).coerceAtLeast(0)
            for (i in start until persistent.size) this.shapes.add(persistent[i])
            if (incomingRipples.isNotEmpty()) {
                val rippleStart = (incomingRipples.size - MAX_RIPPLES).coerceAtLeast(0)
                for (i in rippleStart until incomingRipples.size) addRippleInternal(incomingRipples[i])
            }
            invalidate()
        }
    }

    /** Appends a persistent shape (dropping the oldest beyond [MAX_SHAPES]); ripples are transient. */
    fun addShape(shape: InkShape) {
        if (shape is InkShape.Ripple) {
            addRipple(shape)
            return
        }
        onMain {
            if (shapes.size >= MAX_SHAPES) shapes.removeAt(0)
            shapes.add(shape)
            invalidate()
        }
    }

    /** Starts a transient ripple animation; non-ripple shapes are ignored. */
    fun addRipple(shape: InkShape) {
        if (shape !is InkShape.Ripple) return
        onMain {
            addRippleInternal(shape)
            invalidate()
        }
    }

    /** Removes all persistent shapes and active ripples. */
    fun clearAll() {
        onMain {
            shapes.clear()
            ripples.clear()
            labelCache.clear()
            invalidate()
        }
    }

    /**
     * Read-only check used by [OverlayController.withInkHiddenIfNeeded]: true when this view has
     * something that would currently be drawn — at least one persistent shape, or a ripple whose
     * lifetime has not yet elapsed. Expired ripples are ignored without mutating state.
     *
     * Does not consider view/window visibility (the caller checks that). Call on the main thread,
     * like the other view state accessors.
     */
    fun hasVisibleContent(): Boolean {
        if (shapes.isNotEmpty()) return true
        if (ripples.isEmpty()) return false
        val now = SystemClock.uptimeMillis()
        for (i in ripples.indices) {
            val ripple = ripples[i]
            if (now - ripple.startMs < InkGeometry.rippleDuration(ripple.longPress)) return true
        }
        return false
    }

    // ---------------------------------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------------------------------

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else post(block)
    }

    private fun addRippleInternal(shape: InkShape.Ripple) {
        if (ripples.size >= MAX_RIPPLES) ripples.removeAt(0)
        ripples.add(
            ActiveRipple(
                xNorm = InkGeometry.clampNorm(shape.x),
                yNorm = InkGeometry.clampNorm(shape.y),
                longPress = shape.longPress,
                startMs = SystemClock.uptimeMillis(),
            )
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Label layouts are keyed by available width, but clear so stale entries cannot linger.
        labelCache.clear()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        // Ripples are time based; never let them linger across detach/re-attach.
        ripples.clear()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        for (i in 0 until shapes.size) {
            when (val shape = shapes[i]) {
                is InkShape.Box -> drawBox(canvas, shape, w, h)
                is InkShape.Circle -> drawCircleShape(canvas, shape, w, h)
                is InkShape.Arrow -> drawArrow(canvas, shape, w, h)
                is InkShape.TextLabel -> drawTextLabel(canvas, shape, w, h)
                is InkShape.Ripple -> Unit // Ripples live in `ripples`, never in `shapes`.
            }
        }
        drawRipples(canvas, w, h)
    }

    // ---------------------------------------------------------------------------------------------
    // Shape drawing
    // ---------------------------------------------------------------------------------------------

    private fun drawBox(canvas: Canvas, shape: InkShape.Box, w: Int, h: Int) {
        val r = InkGeometry.boxRect(shape, w, h)
        val strokeW = dp(2.5f)
        var left = r.left
        var top = r.top
        var right = r.right
        var bottom = r.bottom
        // Keep the stroke fully visible when a box touches a screen edge.
        val inset = strokeW / 2f
        if (right - left > strokeW * 2f) {
            left = max(left, inset)
            right = min(right, w - inset)
        }
        if (bottom - top > strokeW * 2f) {
            top = max(top, inset)
            bottom = min(bottom, h - inset)
        }
        val boxW = right - left
        val boxH = bottom - top
        if (boxW < 0.5f || boxH < 0.5f) return

        val rect = RectF(left, top, right, bottom)
        val radius = min(dp(14f), min(boxW, boxH) / 2f)

        // Translucent cyan fill + rounded cyan outline.
        fillPaint.color = withAlpha(COLOR_CYAN, 0.14f)
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        strokePaint.color = COLOR_CYAN
        strokePaint.strokeWidth = strokeW
        canvas.drawRoundRect(rect, radius, radius, strokePaint)

        // Orange corner brackets framing the box.
        val arm = min(dp(18f), min(boxW, boxH) * 0.3f)
        strokePaint.color = COLOR_ORANGE
        strokePaint.strokeWidth = dp(3.5f)
        if (arm > dp(2f)) {
            val bInset = dp(1.5f)
            val l = left + bInset
            val t = top + bInset
            val rr = right - bInset
            val b = bottom - bInset
            // Top-left
            canvas.drawLine(l, t + arm, l, t, strokePaint)
            canvas.drawLine(l, t, l + arm, t, strokePaint)
            // Top-right
            canvas.drawLine(rr - arm, t, rr, t, strokePaint)
            canvas.drawLine(rr, t, rr, t + arm, strokePaint)
            // Bottom-left
            canvas.drawLine(l, b - arm, l, b, strokePaint)
            canvas.drawLine(l, b, l + arm, b, strokePaint)
            // Bottom-right
            canvas.drawLine(rr - arm, b, rr, b, strokePaint)
            canvas.drawLine(rr, b, rr, b - arm, strokePaint)
        }

        drawLabelAnchored(
            canvas = canvas,
            rawLabel = shape.label,
            anchorX = rect.centerX(),
            topEdge = rect.top,
            bottomEdge = rect.bottom,
            w = w,
            h = h,
            gap = dp(6f),
        )
    }

    private fun drawCircleShape(canvas: Canvas, shape: InkShape.Circle, w: Int, h: Int) {
        val g = InkGeometry.circleGeometry(shape, w, h)
        if (g.radiusPx < 0.5f) return

        fillPaint.color = withAlpha(COLOR_CYAN, 0.10f)
        canvas.drawCircle(g.cx, g.cy, g.radiusPx, fillPaint)

        // Soft halo ring for visibility on busy backgrounds.
        strokePaint.color = withAlpha(COLOR_CYAN, 0.28f)
        strokePaint.strokeWidth = dp(7f)
        canvas.drawCircle(g.cx, g.cy, g.radiusPx, strokePaint)

        // Crisp cyan ring.
        strokePaint.color = COLOR_CYAN
        strokePaint.strokeWidth = dp(3f)
        canvas.drawCircle(g.cx, g.cy, g.radiusPx, strokePaint)

        drawLabelAnchored(
            canvas = canvas,
            rawLabel = shape.label,
            anchorX = g.cx,
            topEdge = g.cy - g.radiusPx,
            bottomEdge = g.cy + g.radiusPx,
            w = w,
            h = h,
            gap = dp(8f),
        )
    }

    private fun drawArrow(canvas: Canvas, shape: InkShape.Arrow, w: Int, h: Int) {
        val a = InkGeometry.arrowGeometry(
            shape = shape,
            widthPx = w,
            heightPx = h,
            headLengthPx = dp(22f),
            headHalfWidthPx = dp(11f),
        )
        if (a.lengthPx < dp(2f)) {
            // Degenerate zero-length arrow: draw a small target dot so it is still visible.
            fillPaint.color = COLOR_ORANGE
            canvas.drawCircle(a.startX, a.startY, dp(6f), fillPaint)
            strokePaint.color = withAlpha(COLOR_ORANGE, 0.45f)
            strokePaint.strokeWidth = dp(3f)
            canvas.drawCircle(a.startX, a.startY, dp(12f), strokePaint)
            return
        }

        val shaft = Path().apply {
            moveTo(a.startX, a.startY)
            lineTo(a.shaftEndX, a.shaftEndY)
        }
        val head = Path().apply {
            moveTo(a.tipX, a.tipY)
            lineTo(a.headLeftX, a.headLeftY)
            lineTo(a.headRightX, a.headRightY)
            close()
        }

        // Dark casing keeps the arrow legible over light and dark content.
        strokePaint.color = COLOR_CASING
        strokePaint.strokeWidth = dp(7.5f)
        canvas.drawPath(shaft, strokePaint)
        strokePaint.strokeWidth = dp(3.2f)
        canvas.drawPath(head, strokePaint)
        fillPaint.color = COLOR_CASING
        canvas.drawPath(head, fillPaint)

        // Orange arrow on top.
        strokePaint.color = COLOR_ORANGE
        strokePaint.strokeWidth = dp(4f)
        canvas.drawPath(shaft, strokePaint)
        fillPaint.color = COLOR_ORANGE
        canvas.drawPath(head, fillPaint)

        // Cyan start dot.
        fillPaint.color = COLOR_CYAN
        canvas.drawCircle(a.startX, a.startY, dp(4f), fillPaint)

        val label = shape.label?.takeIf { it.isNotBlank() }
        if (label != null) {
            val metrics = measureLabel(label, min(w * 0.66f, dp(280f)), SHAPE_LABEL_MAX_LINES) ?: return
            val gap = dp(10f)
            val margin = dp(4f)
            val placeAbove = a.labelY - gap - metrics.height >= margin
            val (left, top) = InkGeometry.labelPosition(
                anchorX = a.labelX,
                anchorY = a.labelY,
                labelWidth = metrics.width,
                labelHeight = metrics.height,
                containerWidth = w.toFloat(),
                containerHeight = h.toFloat(),
                placeAbove = placeAbove,
                gapPx = gap,
                edgeMarginPx = margin,
            )
            drawPill(canvas, metrics, left, top, COLOR_ORANGE)
        }
    }

    private fun drawTextLabel(canvas: Canvas, shape: InkShape.TextLabel, w: Int, h: Int) {
        val metrics = measureLabel(shape.text, w * 0.7f, MAX_TEXT_LABEL_LINES) ?: return
        val margin = dp(6f)
        val rawX = InkGeometry.toPx(shape.x, w)
        val rawY = InkGeometry.toPx(shape.y, h)
        val maxLeft = max(margin, w - margin - metrics.width)
        val maxTop = max(margin, h - margin - metrics.height)
        val left = rawX.coerceIn(margin, maxLeft)
        val top = rawY.coerceIn(margin, maxTop)
        drawPill(canvas, metrics, left, top, COLOR_ORANGE)
    }

    private fun drawLabelAnchored(
        canvas: Canvas,
        rawLabel: String?,
        anchorX: Float,
        topEdge: Float,
        bottomEdge: Float,
        w: Int,
        h: Int,
        gap: Float,
    ) {
        val label = rawLabel?.takeIf { it.isNotBlank() } ?: return
        val metrics = measureLabel(label, min(w * 0.66f, dp(280f)), SHAPE_LABEL_MAX_LINES) ?: return
        val margin = dp(4f)
        val placeAbove = topEdge - gap - metrics.height >= margin
        val anchorY = if (placeAbove) topEdge else bottomEdge
        val (left, top) = InkGeometry.labelPosition(
            anchorX = anchorX,
            anchorY = anchorY,
            labelWidth = metrics.width,
            labelHeight = metrics.height,
            containerWidth = w.toFloat(),
            containerHeight = h.toFloat(),
            placeAbove = placeAbove,
            gapPx = gap,
            edgeMarginPx = margin,
        )
        drawPill(canvas, metrics, left, top, COLOR_ORANGE)
    }

    // ---------------------------------------------------------------------------------------------
    // Labels
    // ---------------------------------------------------------------------------------------------

    private fun sanitizeLabel(raw: String): String {
        val collapsed = raw.trim().replace(WHITESPACE_REGEX, " ")
        if (collapsed.isEmpty()) return ""
        if (collapsed.length <= MAX_LABEL_CHARS) return collapsed
        return collapsed.take(MAX_LABEL_CHARS - 1).trimEnd() + "…"
    }

    private fun measureLabel(rawText: String, maxPillWidth: Float, maxLines: Int): LabelMetrics? {
        val clean = sanitizeLabel(rawText)
        if (clean.isEmpty()) return null

        val padH = dp(10f)
        val padV = dp(7f)
        val accentW = dp(3f)
        val accentGap = dp(8f)
        val chrome = padH * 2f + accentW + accentGap
        val textWidthLimit = (maxPillWidth - chrome).coerceAtLeast(dp(24f)).toInt().coerceAtLeast(1)

        val key = "$textWidthLimit|$maxLines|$clean"
        labelCache[key]?.let { return it }
        if (labelCache.size >= LABEL_CACHE_LIMIT) labelCache.clear()

        val desiredTextWidth = ceil(labelTextPaint.measureText(clean)).toInt().coerceAtLeast(1)
        val layoutWidth = min(desiredTextWidth, textWidthLimit)
        val layout = StaticLayout.Builder.obtain(clean, 0, clean.length, labelTextPaint, layoutWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.1f)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()

        var measuredWidth = 0f
        for (line in 0 until layout.lineCount) {
            measuredWidth = max(measuredWidth, layout.getLineWidth(line))
        }
        val textW = ceil(measuredWidth).coerceAtLeast(1f)
        val pillW = min(maxPillWidth, chrome + textW).coerceAtLeast(1f)
        val pillH = padV * 2f + layout.height.coerceAtLeast(1).toFloat()
        val metrics = LabelMetrics(layout = layout, width = pillW, height = pillH)
        labelCache[key] = metrics
        return metrics
    }

    private fun drawPill(canvas: Canvas, metrics: LabelMetrics, left: Float, top: Float, accentColor: Int) {
        val padH = dp(10f)
        val padV = dp(7f)
        val accentW = dp(3f)
        val accentGap = dp(8f)

        val pillRect = RectF(left, top, left + metrics.width, top + metrics.height)
        val radius = min(dp(14f), metrics.height / 2f)

        fillPaint.color = COLOR_PILL_BG
        canvas.drawRoundRect(pillRect, radius, radius, fillPaint)
        strokePaint.color = COLOR_PILL_BORDER
        strokePaint.strokeWidth = dp(1f)
        canvas.drawRoundRect(pillRect, radius, radius, strokePaint)

        // Orange (or status) accent bar on the left edge of the pill.
        val barLeft = left + padH
        val barTop = top + padV
        val barBottom = top + metrics.height - padV
        fillPaint.color = accentColor
        val barRadius = accentW / 2f
        canvas.drawRoundRect(barLeft, barTop, barLeft + accentW, barBottom, barRadius, barRadius, fillPaint)

        canvas.save()
        canvas.translate(barLeft + accentW + accentGap, top + padV)
        metrics.layout.draw(canvas)
        canvas.restore()
    }

    // ---------------------------------------------------------------------------------------------
    // Ripples
    // ---------------------------------------------------------------------------------------------

    private fun drawRipples(canvas: Canvas, w: Int, h: Int) {
        if (ripples.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        var anyActive = false
        var i = ripples.size - 1
        while (i >= 0) {
            val ripple = ripples[i]
            val elapsed = now - ripple.startMs
            if (elapsed >= InkGeometry.rippleDuration(ripple.longPress)) {
                ripples.removeAt(i)
            } else {
                anyActive = true
                drawRipple(canvas, ripple, elapsed, w, h)
            }
            i--
        }
        if (anyActive) postInvalidateOnAnimation()
    }

    private fun drawRipple(canvas: Canvas, ripple: ActiveRipple, elapsedMs: Long, w: Int, h: Int) {
        val cx = InkGeometry.toPx(ripple.xNorm, w)
        val cy = InkGeometry.toPx(ripple.yNorm, h)
        val duration = InkGeometry.rippleDuration(ripple.longPress)
        val progress = InkGeometry.rippleProgress(elapsedMs, duration)
        val alpha = InkGeometry.rippleAlpha(elapsedMs, duration)
        val maxRadius = if (ripple.longPress) dp(64f) else dp(46f)
        val startRadius = if (ripple.longPress) dp(10f) else dp(6f)
        val color = if (ripple.longPress) COLOR_ORANGE else COLOR_CYAN
        val radius = InkGeometry.rippleRadius(
            elapsedMs = elapsedMs,
            maxRadiusPx = maxRadius,
            durationMs = duration,
            startRadiusPx = startRadius,
        )

        // Expanding outer ring.
        strokePaint.color = withAlpha(color, alpha * 0.95f)
        strokePaint.strokeWidth = if (ripple.longPress) dp(4.5f) else dp(3.5f)
        canvas.drawCircle(cx, cy, radius, strokePaint)

        // Long press gets a second inner ring so it reads differently from a tap.
        if (ripple.longPress) {
            strokePaint.color = withAlpha(color, alpha * 0.45f)
            strokePaint.strokeWidth = dp(1.5f)
            canvas.drawCircle(cx, cy, radius * 0.62f, strokePaint)
        }

        // Fading center dot marking the exact touch point.
        fillPaint.color = withAlpha(color, alpha * 0.55f)
        val dotRadius = (if (ripple.longPress) dp(6f) else dp(4.5f)) * (1f - progress * 0.55f)
        canvas.drawCircle(cx, cy, dotRadius, fillPaint)
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (color and 0x00FFFFFF) or (a shl 24)
    }
}
