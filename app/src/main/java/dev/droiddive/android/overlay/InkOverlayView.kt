package dev.droiddive.android.overlay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PointF
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import dev.droiddive.android.overlay.InkGeometry.Point
import dev.droiddive.android.ui.design.DiveType
import dev.droiddive.android.ui.design.SpringCurve
import dev.droiddive.android.ui.design.SpringInterpolator
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen, transparent, click-through canvas that renders [InkShape] annotations.
 *
 * Yellow marks ask the person to look or tap. Blue shows where DroidDive itself touched. Each drawing
 * starts as a stone that flies from the bar's signal ([stoneSource]) and becomes the mark.
 *
 * The view itself never handles touches: the owning window is added with `FLAG_NOT_TOUCHABLE`.
 * Shapes are normalized `0..1000` and projected again when the view size changes. Persistent shapes are
 * capped at [MAX_SHAPES]; DroidDive's own touches leave by themselves.
 *
 * Public mutators may be called from any thread but are expected on the main thread (the
 * controller marshals them).
 */
class InkOverlayView(context: Context) : View(context) {

    companion object {
        /** Maximum number of persistent shapes retained (oldest dropped first). */
        const val MAX_SHAPES: Int = 20

        /** Maximum number of DroidDive's own touches shown at the same time. */
        const val MAX_RIPPLES: Int = 8

        /** Maximum characters rendered in one label pill. */
        const val MAX_LABEL_CHARS: Int = 120

        private const val MAX_TEXT_LABEL_LINES = 6
        private const val SHAPE_LABEL_MAX_LINES = 3

        /** The design's size first. A long label gets smaller letters before it is cut. */
        private val LABEL_SIZES_SP = floatArrayOf(24f, 18f, 14f)

        private const val LINE_DP = 6f
        private const val STONE_DP = 15f
        private const val EDGE_DP = 3f
        private const val HOLD_RING_DP = 38f

        /** A label beside a mark arrives this long after the stone landed. */
        private const val LABEL_DELAY_MS = 200L

        private val WHITESPACE_REGEX = Regex("\\s+")
    }

    /**
     * Where drawings leave from: the middle of the bar's signal, in screen pixels. When it is not set
     * or gives null, a drawing starts at its own mark.
     */
    var stoneSource: (() -> PointF?)? = null

    /** A line of a mark. It draws itself from [beginMs] after landing. */
    private class Stroke(val path: Path, val beginMs: Long, val durationMs: Long) {
        val measure = PathMeasure(path, false)
    }

    private class Label(
        val pill: Path,
        val tip: Point,
        val text: StaticLayout,
        val textX: Float,
        val textY: Float,
        val beginMs: Long,
    )

    /** A mark in pixels, for the current view size. */
    private class Art(val landing: Point, val strokes: List<Stroke>, val label: Label?, val bounds: RectF)

    private class Drawing(val shape: InkShape, val addedMs: Long, val calm: Boolean) {
        val isTouch = shape is InkShape.Ripple
        var from: Point? = null
        var startMs: Long? = null
        var clearedMs: Long? = null
        var art: Art? = null

        fun elapsed(now: Long): Long = now - (startMs ?: InkGeometry.startTime(addedMs, now))

        /** Milliseconds since the stone became the mark; negative while it flies. */
        fun sinceLanding(now: Long): Long = elapsed(now) - if (from == null) 0L else InkGeometry.FLY_MS

        /** Milliseconds since it began to leave; negative while it stays. */
        fun sinceLeaving(now: Long): Long {
            val cleared = clearedMs?.let { now - it } ?: -1L
            return if (isTouch) max(cleared, sinceLanding(now) - InkGeometry.TOUCH_MS) else cleared
        }

        fun isGone(now: Long): Boolean = sinceLeaving(now) >= if (calm) 0L else InkGeometry.LEAVE_MS
    }

    private val density: Float = resources.displayMetrics.density

    private fun dp(value: Float): Float = value * density

    private val drawings = ArrayList<Drawing>()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val segment = Path()

    // ---------------------------------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------------------------------

    /**
     * Replaces the persistent shape list (last [MAX_SHAPES] non-ripple shapes kept). Marks that are in
     * both lists stay as they are, new ones fly in and the others leave. Any [InkShape.Ripple] entries in
     * [shapes] are played as transient touches and not persisted.
     */
    fun setShapes(shapes: List<InkShape>) {
        val next = shapes.toList()
        onMain {
            showMarks(next.filter { it !is InkShape.Ripple })
            next.filterIsInstance<InkShape.Ripple>().takeLast(MAX_RIPPLES).forEach(::addTouch)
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
            showMarks(stayingMarks().map { it.shape } + shape)
            invalidate()
        }
    }

    /** Shows one of DroidDive's own touches; other shapes are ignored. */
    fun addRipple(shape: InkShape) {
        if (shape !is InkShape.Ripple) return
        onMain {
            addTouch(shape)
            invalidate()
        }
    }

    /** Clears all marks and touches. They leave in [InkGeometry.LEAVE_MS]. */
    fun clearAll() {
        onMain {
            clear(drawings.toList())
            invalidate()
        }
    }

    /**
     * Read-only check used by [OverlayController.withInkHiddenIfNeeded]: true when this view has
     * something that would currently be drawn: a mark, a touch, or either of them while it leaves.
     * Finished ones are ignored without mutating state.
     *
     * Does not consider view/window visibility (the caller checks that). Call on the main thread,
     * like the other view state accessors.
     */
    fun hasVisibleContent(): Boolean {
        val now = SystemClock.uptimeMillis()
        return drawings.any { !it.isGone(now) }
    }

    // ---------------------------------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------------------------------

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else post(block)
    }

    private fun stayingMarks(): List<Drawing> = drawings.filter { !it.isTouch && it.clearedMs == null }

    private fun showMarks(shapes: List<InkShape>) {
        val current = stayingMarks()
        val next = shapes.takeLast(MAX_SHAPES)
        val matches = InkGeometry.matchShapes(current.map { it.shape }, next)
        clear(current.filterIndexed { index, _ -> index !in matches })
        val now = SystemClock.uptimeMillis()
        val calm = calmMotion()
        next.forEachIndexed { index, shape ->
            if (matches[index] < 0) drawings.add(Drawing(shape, now, calm))
        }
    }

    private fun addTouch(shape: InkShape.Ripple) {
        val touches = drawings.filter { it.isTouch }
        if (touches.size >= MAX_RIPPLES) drawings.remove(touches.first())
        drawings.add(Drawing(shape, SystemClock.uptimeMillis(), calmMotion()))
    }

    private fun clear(leaving: List<Drawing>) {
        val now = SystemClock.uptimeMillis()
        // Nobody would see them leave, and they must not come back after a screenshot.
        val atOnce = calmMotion() || !isShown
        for (drawing in leaving) {
            if (atOnce || drawing.startMs == null) {
                drawings.remove(drawing)
            } else if (drawing.clearedMs == null) {
                drawing.clearedMs = now
            }
        }
    }

    /** Touches and leaving marks are time based; never let them linger while the view is away. */
    private fun dropPassing() {
        drawings.removeAll { it.isTouch || it.clearedMs != null }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        // INVISIBLE is a short screenshot; GONE is a hidden layer.
        if (visibility == GONE) dropPassing()
    }

    override fun onDetachedFromWindow() {
        dropPassing()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        projectAgain()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        // The text size may have changed.
        projectAgain()
    }

    private fun projectAgain() {
        drawings.forEach { it.art = null }
        invalidate()
    }

    // ---------------------------------------------------------------------------------------------
    // Drawing
    // ---------------------------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val now = SystemClock.uptimeMillis()
        drawings.removeAll { it.isGone(now) }
        var moving = false
        var nextChangeMs = Long.MAX_VALUE
        for (drawing in drawings) {
            if (drawing.startMs == null) start(drawing, now)
            draw(canvas, drawing, now)
            if (drawing.calm) {
                // Still, but a touch has to be taken away when its time is over.
                if (drawing.isTouch) nextChangeMs = min(nextChangeMs, -drawing.sinceLeaving(now))
            } else if (drawing.isTouch || drawing.clearedMs != null || isArriving(drawing, now)) {
                moving = true
            }
        }
        when {
            moving -> postInvalidateOnAnimation()
            nextChangeMs != Long.MAX_VALUE -> postInvalidateDelayed(max(1L, nextChangeMs))
        }
    }

    private fun start(drawing: Drawing, now: Long) {
        drawing.startMs = InkGeometry.startTime(drawing.addedMs, now)
        if (drawing.calm) return
        val source = stoneSource?.invoke() ?: return
        val window = IntArray(2).also(::getLocationOnScreen)
        drawing.from = Point(source.x - window[0], source.y - window[1])
    }

    private fun isArriving(drawing: Drawing, now: Long): Boolean {
        val label = drawing.art?.label?.let { it.beginMs + SpringInterpolator.DURATION_MS } ?: 0L
        return drawing.sinceLanding(now) < max(InkGeometry.DRAW_MS, label)
    }

    private fun draw(canvas: Canvas, drawing: Drawing, now: Long) {
        val art = drawing.art ?: art(drawing.shape).also { drawing.art = it }
        val leaving = InkGeometry.easeIn(InkGeometry.progress(drawing.sinceLeaving(now), 0L, InkGeometry.LEAVE_MS))
        val landed = if (drawing.calm) Long.MAX_VALUE else drawing.sinceLanding(now)
        val saved = canvas.save()
        if (leaving > 0f) {
            val scale = 1f - 0.1f * leaving
            canvas.scale(scale, scale, art.bounds.centerX(), art.bounds.centerY())
            // A stone in flight is outside the bounds of its mark.
            canvas.saveLayerAlpha(art.bounds.takeIf { landed >= 0L }, ((1f - leaving) * 255f).toInt())
        }
        val from = drawing.from
        if (landed < 0L && from != null) {
            val p = InkGeometry.progress(drawing.elapsed(now), 0L, InkGeometry.FLY_MS)
            drawStone(
                canvas,
                InkGeometry.flight(from, art.landing, p, density),
                if (drawing.isTouch) StoneColor.Blue else StoneColor.Yellow,
            )
        } else if (drawing.shape is InkShape.Ripple) {
            drawTouch(canvas, art.landing, drawing.shape.longPress, landed, drawing.calm)
        } else {
            drawStrokes(canvas, art.strokes, landed)
            art.label?.let { drawLabel(canvas, it, landed) }
        }
        canvas.restoreToCount(saved)
    }

    private fun drawStone(canvas: Canvas, at: Point, color: Int, scale: Float = 1f) {
        fillPaint.color = StoneColor.White
        canvas.drawCircle(at.x, at.y, dp(STONE_DP + EDGE_DP / 2f) * scale, fillPaint)
        fillPaint.color = color
        canvas.drawCircle(at.x, at.y, dp(STONE_DP - EDGE_DP / 2f) * scale, fillPaint)
    }

    private fun drawStrokes(canvas: Canvas, strokes: List<Stroke>, landed: Long) {
        // All casings first, so that none of them cuts through a line.
        drawStrokes(canvas, strokes, landed, StoneColor.Ink, InkGeometry.CASING_DP)
        drawStrokes(canvas, strokes, landed, StoneColor.Yellow, LINE_DP)
    }

    private fun drawStrokes(canvas: Canvas, strokes: List<Stroke>, landed: Long, color: Int, widthDp: Float) {
        strokePaint.color = color
        strokePaint.strokeWidth = dp(widthDp)
        for (stroke in strokes) {
            val p = InkGeometry.easeInOut(InkGeometry.progress(landed, stroke.beginMs, stroke.durationMs))
            if (p >= 1f) {
                canvas.drawPath(stroke.path, strokePaint)
            } else if (p > 0f) {
                segment.rewind()
                stroke.measure.getSegment(0f, stroke.measure.length * p, segment, true)
                canvas.drawPath(segment, strokePaint)
            }
        }
    }

    private fun drawLabel(canvas: Canvas, label: Label, landed: Long) {
        val scale = SpringCurve.Arrive.at(
            InkGeometry.progress(landed, label.beginMs, SpringInterpolator.DURATION_MS)
        )
        if (scale <= 0f) return
        canvas.save()
        canvas.scale(scale, scale, label.tip.x, label.tip.y)
        fillPaint.color = StoneColor.Yellow
        canvas.drawPath(label.pill, fillPaint)
        strokePaint.color = StoneColor.Ink
        strokePaint.strokeWidth = dp(EDGE_DP)
        canvas.drawPath(label.pill, strokePaint)
        canvas.translate(label.textX, label.textY)
        label.text.draw(canvas)
        canvas.restore()
    }

    private fun drawTouch(canvas: Canvas, at: Point, longPress: Boolean, landed: Long, calm: Boolean) {
        if (longPress) {
            val r = dp(HOLD_RING_DP)
            strokePaint.color = StoneColor.White
            strokePaint.strokeWidth = dp(14f)
            canvas.drawCircle(at.x, at.y, r, strokePaint)
            strokePaint.color = StoneColor.Blue
            strokePaint.strokeWidth = dp(8f)
            val sweep = 360f * InkGeometry.progress(landed, 0L, InkGeometry.TOUCH_MS)
            canvas.drawArc(at.x - r, at.y - r, at.x + r, at.y + r, -90f, sweep, false, strokePaint)
        } else if (!calm) {
            val p = InkGeometry.easeOut(InkGeometry.progress(landed, 0L, InkGeometry.DRAW_MS))
            if (p < 1f) {
                strokePaint.color = StoneColor.Blue
                strokePaint.strokeWidth = dp(5f) * (1f - p)
                canvas.drawCircle(at.x, at.y, dp(20f + 32f * p), strokePaint)
            }
        }
        drawStone(canvas, at, StoneColor.Blue, if (calm) 1f else InkGeometry.touchScale(landed))
    }

    // ---------------------------------------------------------------------------------------------
    // From shapes to pixels
    // ---------------------------------------------------------------------------------------------

    private fun art(shape: InkShape): Art = when (shape) {
        is InkShape.Box -> roundArt(
            InkGeometry.boxMark(InkGeometry.boxRect(shape, width, height), width, height, density),
            shape.label,
        )
        is InkShape.Circle -> roundArt(
            InkGeometry.circleMark(InkGeometry.circleGeometry(shape, width, height), density),
            shape.label,
        )
        is InkShape.Arrow -> arrowArt(InkGeometry.arrowMark(shape, width, height, density), shape.label)
        is InkShape.TextLabel -> {
            val at = pixel(shape.x, shape.y)
            val label = label(shape.text, at.x, at.y, at.y, width * 0.7f, MAX_TEXT_LABEL_LINES, beginMs = 0L)
            Art(label?.tip ?: at, emptyList(), label, bounds(emptyList(), label))
        }
        is InkShape.Ripple -> {
            val at = pixel(shape.x, shape.y)
            val reach = dp(56f)
            Art(at, emptyList(), null, RectF(at.x - reach, at.y - reach, at.x + reach, at.y + reach))
        }
    }

    private fun pixel(x: Float, y: Float) = Point(InkGeometry.toPx(x, width), InkGeometry.toPx(y, height))

    private fun roundArt(mark: InkGeometry.RoundMark, text: String?): Art {
        val r = mark.rect
        val d = mark.radius * 2f
        val path = Path().apply {
            moveTo(mark.start.x, mark.start.y)
            arcTo(r.right - d, r.top, r.right, r.top + d, -90f, 90f, false)
            arcTo(r.right - d, r.bottom - d, r.right, r.bottom, 0f, 90f, false)
            arcTo(r.left, r.bottom - d, r.left + d, r.bottom, 90f, 90f, false)
            arcTo(r.left, r.top, r.left + d, r.top + d, 180f, 90f, false)
            close()
        }
        val strokes = listOf(Stroke(path, 0L, InkGeometry.DRAW_MS))
        val gap = dp(InkGeometry.CASING_DP / 2f)
        val label = shapeLabel(text, r.centerX, r.top - gap, r.bottom + gap, preferAbove = false)
        return Art(mark.start, strokes, label, bounds(strokes, label))
    }

    private fun arrowArt(mark: InkGeometry.ArrowMark, text: String?): Art {
        val shaft = Path().apply {
            moveTo(mark.start.x, mark.start.y)
            quadTo(mark.control.x, mark.control.y, mark.tip.x, mark.tip.y)
        }
        val head = Path().apply {
            moveTo(mark.headLeft.x, mark.headLeft.y)
            lineTo(mark.tip.x, mark.tip.y)
            lineTo(mark.headRight.x, mark.headRight.y)
        }
        val strokes = listOf(Stroke(shaft, 0L, 450L), Stroke(head, 350L, InkGeometry.DRAW_MS - 350L))
        // At the tail, away from the target.
        val gap = dp(InkGeometry.CASING_DP / 2f)
        val y = mark.start.y
        val label = shapeLabel(text, mark.start.x, y - gap, y + gap, preferAbove = mark.tip.y > y)
        return Art(mark.start, strokes, label, bounds(strokes, label))
    }

    private fun bounds(strokes: List<Stroke>, label: Label?): RectF {
        val all = RectF()
        val part = RectF()
        for (path in strokes.map { it.path } + listOfNotNull(label?.pill)) {
            path.computeBounds(part, true)
            all.union(part)
        }
        val edge = dp(InkGeometry.CASING_DP / 2f + 1f)
        all.inset(-edge, -edge)
        return all
    }

    private fun sanitizeLabel(raw: String): String {
        val collapsed = raw.trim().replace(WHITESPACE_REGEX, " ")
        if (collapsed.isEmpty()) return ""
        if (collapsed.length <= MAX_LABEL_CHARS) return collapsed
        return collapsed.take(MAX_LABEL_CHARS - 1).trimEnd() + "…"
    }

    private fun shapeLabel(text: String?, x: Float, aboveY: Float, belowY: Float, preferAbove: Boolean): Label? {
        val maxWidth = min(width * 0.66f, dp(280f))
        return label(text ?: return null, x, aboveY, belowY, maxWidth, SHAPE_LABEL_MAX_LINES, LABEL_DELAY_MS, preferAbove)
    }

    private fun label(
        raw: String,
        x: Float,
        aboveY: Float,
        belowY: Float,
        maxWidth: Float,
        maxLines: Int,
        beginMs: Long,
        preferAbove: Boolean = false,
    ): Label? {
        val clean = sanitizeLabel(raw)
        if (clean.isEmpty()) return null
        val padX = dp(20f)
        val text = labelText(clean, max(dp(24f), maxWidth - padX * 2f).toInt(), maxLines)
        val textWidth = ceil((0 until text.lineCount).maxOf { text.getLineWidth(it) })
        val pillWidth = max(dp(62f), textWidth + padX * 2f)
        val pillHeight = max(dp(48f), text.height + dp(20f))
        val place = InkGeometry.labelPlace(
            anchorX = x,
            aboveY = aboveY,
            belowY = belowY,
            width = pillWidth,
            height = pillHeight,
            widthPx = width,
            heightPx = height,
            density = density,
            preferAbove = preferAbove,
        )
        return Label(
            pill = pill(place, pillWidth, pillHeight),
            tip = place.tip,
            text = text,
            textX = place.left + (pillWidth - text.width) / 2f,
            textY = place.top + (pillHeight - text.height) / 2f,
            beginMs = beginMs,
        )
    }

    private fun labelText(text: String, maxWidth: Int, maxLines: Int): StaticLayout {
        lateinit var layout: StaticLayout
        for (size in LABEL_SIZES_SP) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = StoneColor.Ink
                typeface = StoneFonts.of(resources, DiveType.StateWord)
                textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, resources.displayMetrics)
            }
            val oneLine = ceil(paint.measureText(text)).toInt() + 1
            layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, min(oneLine, maxWidth))
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            if (layout.getEllipsisCount(layout.lineCount - 1) == 0) break
        }
        return layout
    }

    /** A pill with a rounded point that touches the target. */
    private fun pill(place: InkGeometry.LabelPlace, pillWidth: Float, pillHeight: Float): Path {
        val radius = min(dp(24f), pillHeight / 2f)
        val pill = Path().apply {
            addRoundRect(
                place.left, place.top, place.left + pillWidth, place.top + pillHeight, radius, radius, Path.Direction.CW,
            )
        }
        val half = dp(12f)
        val toward = if (place.above) -dp(16f) else dp(16f)
        val point = Path().apply {
            addRoundRect(-half, -half, half, half, dp(6f), dp(6f), Path.Direction.CW)
            transform(
                Matrix().apply {
                    setRotate(45f)
                    postTranslate(place.tip.x, place.tip.y + toward)
                }
            )
        }
        pill.op(point, Path.Op.UNION)
        return pill
    }
}
