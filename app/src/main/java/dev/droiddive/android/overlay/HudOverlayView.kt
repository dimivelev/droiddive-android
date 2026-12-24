package dev.droiddive.android.overlay

import android.view.animation.AccelerateDecelerateInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Screen geometry in pixels for placing / clamping the HUD within the safe area. */
internal data class OverlayScreenBounds(
    val width: Int,
    val height: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val usableWidth: Int get() = (width - left - right).coerceAtLeast(0)
    val usableHeight: Int get() = (height - top - bottom).coerceAtLeast(0)
}

/** Bridge between [HudOverlayView] and the window-owning controller. */
internal interface HudWindowHost {
    fun screenBounds(): OverlayScreenBounds

    fun hudX(): Int

    fun hudY(): Int

    /** Move the HUD window toward top-left (x, y); the host clamps into the safe area. */
    fun moveHudTo(x: Int, y: Int)

    /** Called (possibly during layout) after the HUD's measured size changed. */
    fun onHudSizeChanged(width: Int, height: Int)

    /** Called on configuration changes such as rotation. */
    fun onHudConfigurationChanged()
}

/**
 * Interactive floating HUD pill built from classic views (no Compose, no XML resources).
 *
 * Layout:
 * - A 56dp pill row: pulsing status dot + status text + [Mic] [App] [Expand] [Stop] buttons.
 * - Optional caption panel below the row. Expand cycles: collapsed -> up to 2 caption lines ->
 *   up to 5 caption lines -> collapsed. Total height stays around 160dp or less even with large
 *   font scales (the line budget is computed from the scaled text size).
 *
 * Behavior:
 * - Dragging the pill body moves the overlay window via [HudWindowHost]; movement below touch
 *   slop is treated as a tap (toggles captions). Buttons keep their own click handling.
 * - [render] must be called on the main thread (or it posts itself); it maps [AgentUiState] to
 *   status text, colors, captions, error styling and the pulsing live indicator.
 * - Buttons carry content descriptions for TalkBack and are 48dp x 48dp touch targets.
 */
class HudOverlayView(
    context: Context,
    private val callbacks: OverlayController.Callbacks,
) : LinearLayout(context) {

    companion object {
        private const val PILL_HEIGHT_DP = 56f
        private const val PILL_WIDTH_DP = 336f
        private const val MAX_CAPTION_CHARS = 2000
        private const val CAPTION_LINE_SPACING_MULT = 1.05f
        // Vertical budget for the caption text so the whole card stays <= ~160dp expanded.
        private const val CAPTION_TEXT_BUDGET_DP = 82f
        private const val BLINK_DURATION_MS = 950L

        private val COLOR_BG = 0xF20B1220.toInt()
        private val COLOR_TEXT = 0xFFFFFFFF.toInt()
        private val COLOR_ERROR_TEXT = 0xFFFFB3B3.toInt()
        private val COLOR_SECONDARY = 0xFFA9B7CC.toInt()
        private val COLOR_CYAN = 0xFF5EE7F7.toInt()
        private val COLOR_ORANGE = 0xFFFF7A3D.toInt()
        private val COLOR_RED = 0xFFFF5C5C.toInt()
        private val COLOR_BUTTON_BG = 0x14FFFFFF
        private val COLOR_PRESSED_BG = 0x33FFFFFF
        private val COLOR_RED_BG = 0x26FF5C5C
        private val COLOR_CYAN_BG = 0x335EE7F7
        private val COLOR_CAPTION_BG = 0x14FFFFFF
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val CAMEL_CASE_REGEX = Regex("(?<=[a-z0-9])(?=[A-Z])|[\\s_\\-]+")
    }

    private enum class HudIcon { MIC, APP, EXPAND, STOP }

    internal var host: HudWindowHost? = null

    private val taskCard = TaskCardView(context, callbacks)

    private val density: Float = resources.displayMetrics.density

    private fun dp(value: Float): Float = value * density

    private fun dpInt(value: Float): Int = (value * density + 0.5f).toInt()

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    // Set true once construction finishes; guards overridden callbacks invoked by View's constructor.
    private var uiReady = false

    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop

    // ---- UI state (main thread only) ----
    private var lastState: AgentUiState = AgentUiState()
    /** False until the first [render] pass completes, so identical initial states still apply. */
    private var renderInitialized: Boolean = false
    /** 0 = collapsed, 1 = captions (max 2 lines), 2 = captions (max 5 lines). */
    private var expandLevel: Int = 0
    private var captionNeedsMore: Boolean = false

    // ---- Drag state (main thread only) ----
    private var downRawX: Float = 0f
    private var downRawY: Float = 0f
    private var startWindowX: Int = 0
    private var startWindowY: Int = 0
    private var dragging: Boolean = false
    private var downOnBody: Boolean = false

    // ---- Pulse animation ----
    private var pulseDesired: Boolean = false
    private var pulseRunning: Boolean = false

    // ---- Views ----
    private val backgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(28f)
        setColor(COLOR_BG)
        setStroke(dpInt(1.5f), COLOR_CYAN)
    }

    private val dotView = PulseDotView(context)

    private val statusColumn = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        clipToPadding = false
    }

    private val statusText = TextView(context).apply {
        setTextColor(COLOR_TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        gravity = Gravity.CENTER_VERTICAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /**
     * Small second line inside the pill, used while the agent is speaking to advertise manual
     * interrupt ("Tap mic to interrupt"). Hidden (INVISIBLE) with empty text otherwise.
     */
    private val hintText = TextView(context).apply {
        setTextColor(COLOR_SECONDARY)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        includeFontPadding = false
        setLineSpacing(0f, 0.95f)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        visibility = View.INVISIBLE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private val micButton = HudIconButton(context, HudIcon.MIC)
    private val appButton = HudIconButton(context, HudIcon.APP)
    private val expandButton = HudIconButton(context, HudIcon.EXPAND)
    private val stopButton = HudIconButton(context, HudIcon.STOP)

    private val captionPanel = CaptionPanel(context).apply {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14f)
            setColor(COLOR_CAPTION_BG)
        }
        // Left padding leaves room for the 3dp accent bar drawn at x = 10dp..13dp.
        setPadding(dpInt(21f), dpInt(6f), dpInt(10f), dpInt(6f))
        visibility = View.GONE
    }

    private val captionText = TextView(context).apply {
        setTextColor(COLOR_TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        includeFontPadding = false
        setLineSpacing(0f, CAPTION_LINE_SPACING_MULT)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private val pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = BLINK_DURATION_MS
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        interpolator = AccelerateDecelerateInterpolator()
        addUpdateListener { animation -> dotView.pulse = (animation.animatedValue as Float) }
    }

    init {
        orientation = VERTICAL
        background = backgroundDrawable
        clipToPadding = false
        buildLayout()
        setupListeners()
        uiReady = true
        render(AgentUiState())
    }

    // ---------------------------------------------------------------------------------------------
    // Layout construction
    // ---------------------------------------------------------------------------------------------

    private fun buildLayout() {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dpInt(PILL_HEIGHT_DP),
            )
            setPadding(dpInt(14f), 0, dpInt(4f), 0)
            clipToPadding = false
        }

        dotView.layoutParams = LinearLayout.LayoutParams(dpInt(22f), dpInt(22f)).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginEnd = 0
        }
        dotView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO

        statusColumn.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = dpInt(2f)
            marginEnd = dpInt(2f)
        }
        statusText.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        hintText.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        statusColumn.addView(statusText)
        statusColumn.addView(hintText)

        // 48dp touch targets (accessibility) fit inside the 56dp pill row.
        val buttonSize = dpInt(48f)
        fun buttonParams() = LinearLayout.LayoutParams(buttonSize, buttonSize).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        micButton.layoutParams = buttonParams()
        appButton.layoutParams = buttonParams()
        expandButton.layoutParams = buttonParams()
        stopButton.layoutParams = buttonParams()

        row.addView(dotView)
        row.addView(statusColumn)
        row.addView(micButton)
        row.addView(appButton)
        row.addView(expandButton)
        row.addView(stopButton)
        addView(row)

        captionPanel.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            marginStart = dpInt(10f)
            marginEnd = dpInt(10f)
            bottomMargin = dpInt(8f)
        }
        captionText.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        captionPanel.addView(captionText)
        addView(captionPanel)
        addView(taskCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun setupListeners() {
        micButton.setOnClickListener { callbacks.onToggleMute() }
        appButton.setOnClickListener { callbacks.onOpenApp() }
        expandButton.setOnClickListener { onExpandClicked() }
        stopButton.setOnClickListener { callbacks.onStop() }
    }

    // ---------------------------------------------------------------------------------------------
    // Public rendering API
    // ---------------------------------------------------------------------------------------------

    /**
     * Applies [state] to the HUD. Safe to call from any thread; posts to the main thread when
     * needed. Idempotent and cheap enough for streaming caption updates.
     */
    fun render(state: AgentUiState) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            post { render(state) }
            return
        }
        if (!uiReady) return

        val previous = lastState
        // Repeated identical states (e.g. the session republishing on unrelated events) must not
        // trigger layout/redraw churn: the HUD should never blink or flicker by itself.
        if (renderInitialized && state == previous) return
        renderInitialized = true

        val enteringErrorWithMessage = state.phase == AgentPhase.ERROR &&
            !state.lastError.isNullOrBlank() &&
            (previous.phase != AgentPhase.ERROR || previous.lastError != state.lastError)
        lastState = state

        // Surface error detail automatically the moment an error arrives.
        if (enteringErrorWithMessage && expandLevel == 0) {
            expandLevel = 1
        }

        val status = statusTextFor(state)
        if (statusText.text.toString() != status) statusText.text = status
        statusText.setTextColor(if (state.phase == AgentPhase.ERROR) COLOR_ERROR_TEXT else COLOR_TEXT)

        val accent = accentColorFor(state)
        backgroundDrawable.setStroke(dpInt(if (state.phase == AgentPhase.ERROR) 2f else 1.5f), accent)
        dotView.color = accent

        val speaking = state.phase == AgentPhase.SPEAKING
        val activeSession = state.phase != AgentPhase.IDLE && state.phase != AgentPhase.ERROR

        // While speaking, the mic button is an interrupt control (unless muted, which keeps the
        // muted style). The session's toggleMute() decides interrupt vs mute behavior.
        micButton.setMicAppearance(
            muted = state.micMuted,
            active = activeSession,
            speaking = speaking,
        )
        micButton.contentDescription = when {
            state.micMuted -> "Unmute microphone"
            speaking -> "Interrupt speaking"
            else -> "Mute microphone"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            micButton.stateDescription = when {
                state.micMuted -> "Muted"
                speaking -> "Speaking, tap to interrupt"
                else -> "Unmuted"
            }
        }

        // Second pill line: clear manual-interrupt hint while the agent voice is playing.
        val fontScale = resources.configuration.fontScale
        val hintMaxLines = if (fontScale >= 1.3f) 1 else 2
        if (hintText.maxLines != hintMaxLines) hintText.maxLines = hintMaxLines
        val hint = when {
            !speaking || fontScale >= 1.8f -> ""
            state.micMuted -> "Microphone muted"
            else -> "Tap mic to interrupt"
        }
        if (hintText.text.toString() != hint) hintText.text = hint
        val hintVisibility = if (hint.isEmpty()) View.INVISIBLE else View.VISIBLE
        if (hintText.visibility != hintVisibility) hintText.visibility = hintVisibility

        pulseDesired = state.phase == AgentPhase.LIVE ||
            state.phase == AgentPhase.SPEAKING ||
            state.phase == AgentPhase.THINKING ||
            state.phase == AgentPhase.CONNECTING
        updatePulse()

        taskCard.render(state)
        refreshCaption()
        invalidate()
    }

    // ---------------------------------------------------------------------------------------------
    // State -> visuals
    // ---------------------------------------------------------------------------------------------

    private fun statusTextFor(state: AgentUiState): String {
        if (state.voiceLost) return "Voice reconnecting…"
        val tool = toolLabelOrNull(state.activeTool)
        return when (state.phase) {
            AgentPhase.IDLE -> "DroidDive"
            AgentPhase.CONNECTING -> "Connecting…"
            AgentPhase.LIVE -> when {
                tool != null -> tool
                state.micMuted -> "Muted"
                else -> "DroidDive · Live"
            }
            AgentPhase.THINKING -> tool ?: "Thinking…"
            AgentPhase.SPEAKING -> "Speaking"
            AgentPhase.ERROR -> "Error"
        }
    }

    private fun accentColorFor(state: AgentUiState): Int = when (state.phase) {
        AgentPhase.LIVE, AgentPhase.SPEAKING -> COLOR_CYAN
        AgentPhase.THINKING, AgentPhase.CONNECTING -> COLOR_ORANGE
        AgentPhase.ERROR -> COLOR_RED
        AgentPhase.IDLE -> COLOR_SECONDARY
    }

    private fun toolLabelOrNull(raw: String?): String? {
        val name = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val key = name.lowercase().replace("_", "").replace("-", "").replace(" ", "")
        return when (key) {
            "tap", "click" -> "Tapping…"
            "longpress", "longclick", "hold" -> "Holding…"
            "swipe" -> "Swiping…"
            "scroll" -> "Scrolling…"
            "type", "typetext", "inputtext" -> "Typing…"
            "presskey", "key" -> "Pressing key…"
            "openapp", "launchapp", "open" -> "Opening app…"
            "openurl", "openlink", "url" -> "Opening link…"
            "wait", "waitmillis", "sleep" -> "Waiting…"
            "getuitree", "uitree", "readscreen", "observe" -> "Reading screen…"
            "drawannotation", "draw", "annotate", "ink" -> "Drawing…"
            "clearannotations", "clearink" -> "Clearing ink…"
            "taptext" -> "Tapping text…"
            "globalaction", "presshome", "pressback" -> "Navigating…"
            else -> humanizeTool(name)
        }
    }

    private fun humanizeTool(name: String): String {
        val words = name.split(CAMEL_CASE_REGEX).filter { it.isNotBlank() }.take(2)
        val joined = words.joinToString(" ") { word ->
            word.lowercase().replaceFirstChar { it.uppercaseChar() }
        }
        val base = joined.ifEmpty { "Working" }.take(20).trimEnd()
        return "$base…"
    }

    private fun hintFor(state: AgentUiState): String = when (state.phase) {
        AgentPhase.IDLE -> "No active session."
        AgentPhase.CONNECTING -> if (state.voiceLost) "Voice is not connected. Reconnecting…" else "Connecting to Gemini…"
        AgentPhase.LIVE -> if (state.micMuted) "Microphone muted." else "Listening…"
        AgentPhase.THINKING -> toolLabelOrNull(state.activeTool) ?: "Thinking…"
        AgentPhase.SPEAKING -> if (state.micMuted) {
            "Speaking — microphone muted."
        } else {
            "Speaking — tap mic to interrupt."
        }
        AgentPhase.ERROR -> "Something went wrong."
    }

    // ---------------------------------------------------------------------------------------------
    // Captions
    // ---------------------------------------------------------------------------------------------

    private fun onExpandClicked() {
        expandLevel = when {
            expandLevel == 0 -> 1
            expandLevel == 1 && captionNeedsMore -> 2
            else -> 0
        }
        refreshCaption()
        requestLayout()
        invalidate()
    }

    private fun refreshCaption() {
        if (!uiReady) return
        val state = lastState
        val isError = state.phase == AgentPhase.ERROR
        val rawText = if (isError) {
            state.lastError?.trim()?.takeIf { it.isNotEmpty() } ?: "Something went wrong."
        } else {
            state.captions.trim().ifEmpty { hintFor(state) }
        }
        captionPanel.accentColor = if (isError) COLOR_RED else COLOR_ORANGE
        val normalized = normalizeCaption(rawText)

        if (expandLevel == 0) {
            captionNeedsMore = false
            if (captionPanel.visibility != View.GONE) captionPanel.visibility = View.GONE
            updateExpandAffordance()
            return
        }

        val widthPx = captionTextWidthPx()
        val desiredLines = if (expandLevel == 1) 2 else 5
        val maxLines = fitMaxLines(desiredLines)
        val paint = captionText.paint
        captionNeedsMore = widthPx > 0 && !fitsWithoutEllipsis(normalized, widthPx, 2, paint)
        val shown = if (widthPx > 0) tailEllipsized(normalized, widthPx, maxLines, paint) else normalized
        if (captionText.maxLines != maxLines) captionText.maxLines = maxLines
        if (captionText.text.toString() != shown.toString()) captionText.text = shown
        if (captionPanel.visibility != View.VISIBLE) captionPanel.visibility = View.VISIBLE
        updateExpandAffordance()
    }

    private fun updateExpandAffordance() {
        val collapsing = expandLevel > 0 && (expandLevel == 2 || !captionNeedsMore)
        val description = when {
            expandLevel == 0 -> "Show captions"
            expandLevel == 1 && captionNeedsMore -> "Show more caption lines"
            else -> "Collapse captions"
        }
        if (expandButton.contentDescription?.toString() != description) {
            expandButton.contentDescription = description
        }
        expandButton.setChevronUp(collapsing)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            expandButton.stateDescription = when (expandLevel) {
                0 -> "Collapsed"
                1 -> "Caption visible"
                else -> "Caption expanded"
            }
        }
    }

    private fun normalizeCaption(text: String): String {
        val bounded = if (text.length > MAX_CAPTION_CHARS) text.takeLast(MAX_CAPTION_CHARS) else text
        return bounded.replace(WHITESPACE_REGEX, " ").trim()
    }

    private fun captionTextWidthPx(): Int {
        // Card width minus panel margins (10+10dp) and panel padding (21+10dp) = width - 51dp.
        val cardWidth = if (width > 0) width.toFloat() else dp(PILL_WIDTH_DP)
        return (cardWidth - dp(51f)).toInt().coerceAtLeast(1)
    }

    private fun fitMaxLines(desired: Int): Int {
        val linePx = captionText.paint.textSize * 1.25f
        if (linePx <= 0f) return desired
        val fit = floor(dp(CAPTION_TEXT_BUDGET_DP) / linePx).toInt()
        return fit.coerceIn(1, desired)
    }

    private fun buildCaptionLayout(
        text: CharSequence,
        widthPx: Int,
        maxLines: Int,
        paint: TextPaint,
    ): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(0f, CAPTION_LINE_SPACING_MULT)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()

    private fun fitsWithoutEllipsis(text: CharSequence, widthPx: Int, maxLines: Int, paint: TextPaint): Boolean {
        if (text.isEmpty()) return true
        return try {
            val layout = buildCaptionLayout(text, widthPx, maxLines, paint)
            layout.lineCount <= maxLines && layout.getEllipsisCount(layout.lineCount - 1) == 0
        } catch (_: Throwable) {
            true
        }
    }

    /**
     * Keeps the tail (most recent words) of the caption: if [text] needs more than [maxLines],
     * drops leading characters until the remainder fits, prefixed with an ellipsis.
     */
    private fun tailEllipsized(text: String, widthPx: Int, maxLines: Int, paint: TextPaint): CharSequence {
        if (text.isEmpty()) return text
        if (fitsWithoutEllipsis(text, widthPx, maxLines, paint)) return text
        var lo = 0
        var hi = text.length - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val candidate = "…" + text.substring(mid).trimStart()
            if (fitsWithoutEllipsis(candidate, widthPx, maxLines, paint)) hi = mid else lo = mid + 1
        }
        val result = "…" + text.substring(lo).trimStart()
        return if (fitsWithoutEllipsis(result, widthPx, maxLines, paint)) result else "…"
    }

    // ---------------------------------------------------------------------------------------------
    // Measure / size / lifecycle
    // ---------------------------------------------------------------------------------------------

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = dpInt(PILL_WIDTH_DP)
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val size = MeasureSpec.getSize(widthMeasureSpec)
        val widthPx = when (mode) {
            MeasureSpec.EXACTLY -> size.coerceAtLeast(1)
            MeasureSpec.AT_MOST -> minOf(desiredWidth, size).coerceAtLeast(1)
            else -> desiredWidth
        }
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY),
            heightMeasureSpec,
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!uiReady) return
        if (w != oldw) refreshCaption()
        if (w != oldw || h != oldh) host?.onHudSizeChanged(w, h)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!uiReady) return
        // Re-apply hint line budget / text for the new font scale or orientation.
        renderInitialized = false
        render(lastState)
        host?.onHudConfigurationChanged()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updatePulse()
    }

    override fun onDetachedFromWindow() {
        pulseRunning = false
        pulseAnimator.cancel()
        dotView.pulse = 0f
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView === this) updatePulse()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updatePulse()
    }

    private fun updatePulse() {
        if (!uiReady) return
        val visible = isAttachedToWindow && visibility == View.VISIBLE && windowVisibility == View.VISIBLE
        val shouldRun = pulseDesired && visible
        if (shouldRun && !pulseRunning) {
            pulseRunning = true
            pulseAnimator.start()
        } else if (!shouldRun && pulseRunning) {
            pulseRunning = false
            pulseAnimator.cancel()
            dotView.pulse = 0f
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Touch: drag vs tap
    // ---------------------------------------------------------------------------------------------

    /** This app's own gestures may land on the HUD. They must never press Allow, or anything else. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        CardPressGuard.isInjected(event.flags) || super.dispatchTouchEvent(event)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!uiReady) return super.onTouchEvent(event)
        val windowHost = host
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startWindowX = windowHost?.hudX() ?: 0
                startWindowY = windowHost?.hudY() ?: 0
                dragging = false
                downOnBody = windowHost != null
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (downOnBody && windowHost != null) {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        dragging = true
                    }
                    if (dragging) {
                        windowHost.moveHudTo(
                            startWindowX + dx.roundToInt(),
                            startWindowY + dy.roundToInt(),
                        )
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging && downOnBody) performClick()
                dragging = false
                downOnBody = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                downOnBody = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        // Tapping the pill body toggles captions; dragging never reaches here.
        if (uiReady) onExpandClicked()
        return true
    }

    // ---------------------------------------------------------------------------------------------
    // Custom child views
    // ---------------------------------------------------------------------------------------------

    private inner class PulseDotView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        var pulse: Float = 0f
            set(value) {
                field = value
                invalidate()
            }

        var color: Int = COLOR_CYAN
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val baseRadius = dp(5f).coerceAtMost(minOf(width, height) / 2f)
            val p = pulse.coerceIn(0f, 1f)
            val haloRadius = baseRadius + (dp(10.5f) - baseRadius) * p
            paint.color = withAlpha(color, 0.42f * (1f - p))
            canvas.drawCircle(cx, cy, haloRadius, paint)
            paint.color = color
            canvas.drawCircle(cx, cy, baseRadius, paint)
        }
    }

    private inner class CaptionPanel(context: Context) : LinearLayout(context) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        var accentColor: Int = COLOR_ORANGE
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            val left = dp(10f)
            val right = left + dp(3f)
            val top = paddingTop.toFloat()
            val bottom = (height - paddingBottom).toFloat()
            if (bottom > top) {
                barPaint.color = accentColor
                val radius = dp(1.5f)
                canvas.drawRoundRect(left, top, right, bottom, radius, radius, barPaint)
            }
        }
    }

    private inner class HudIconButton(context: Context, private val icon: HudIcon) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val appTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textSize = sp(11.5f)
        }
        private val strokeWidth = dp(1.8f)

        private var iconColor: Int =
            if (icon == HudIcon.STOP) COLOR_RED else COLOR_SECONDARY
        private var bgColor: Int =
            if (icon == HudIcon.STOP) COLOR_RED_BG else COLOR_BUTTON_BG
        private var micMuted: Boolean = false
        private var micActive: Boolean = false
        private var micSpeaking: Boolean = false
        private var chevronUp: Boolean = false

        init {
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = when (icon) {
                HudIcon.MIC -> "Mute microphone"
                HudIcon.APP -> "Open DroidDive app"
                HudIcon.EXPAND -> "Show captions"
                HudIcon.STOP -> "Stop session"
            }
        }

        fun setMicAppearance(muted: Boolean, active: Boolean, speaking: Boolean = false) {
            if (micMuted == muted && micActive == active && micSpeaking == speaking) return
            micMuted = muted
            micActive = active
            micSpeaking = speaking
            val interrupt = speaking && !muted
            iconColor = when {
                muted -> COLOR_RED
                interrupt || active -> COLOR_CYAN
                else -> COLOR_SECONDARY
            }
            bgColor = when {
                muted -> COLOR_RED_BG
                interrupt -> COLOR_CYAN_BG
                else -> COLOR_BUTTON_BG
            }
            invalidate()
        }

        fun setChevronUp(up: Boolean) {
            if (chevronUp != up) {
                chevronUp = up
                invalidate()
            }
        }

        override fun setPressed(pressed: Boolean) {
            super.setPressed(pressed)
            invalidate()
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.Button"
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val radius = minOf(width, height) / 2f - dp(4f)

            val drawRadius = radius.coerceAtLeast(0f)
            val interruptStyle = icon == HudIcon.MIC && !micMuted && micSpeaking
            paint.style = Paint.Style.FILL
            paint.color = if (isPressed) COLOR_PRESSED_BG else bgColor
            canvas.drawCircle(cx, cy, drawRadius, paint)
            if (interruptStyle) {
                // Accent ring marks the mic button as the active "interrupt speaking" control.
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1.6f)
                paint.color = withAlpha(COLOR_CYAN, 0.9f)
                canvas.drawCircle(cx, cy, drawRadius, paint)
            }

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = strokeWidth
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = iconColor

            when (icon) {
                HudIcon.MIC -> drawMic(canvas, cx, cy)
                HudIcon.APP -> drawApp(canvas, cx, cy)
                HudIcon.EXPAND -> drawChevron(canvas, cx, cy)
                HudIcon.STOP -> drawStop(canvas, cx, cy)
            }
        }

        private fun drawMic(canvas: Canvas, cx: Float, cy: Float) {
            val bodyW = dp(6.4f)
            val bodyRect = RectF(cx - bodyW / 2f, cy - dp(8f), cx + bodyW / 2f, cy - dp(8f) + dp(10.5f))
            canvas.drawRoundRect(bodyRect, bodyW / 2f, bodyW / 2f, paint)

            paint.strokeWidth = dp(1.7f)
            val arcRect = RectF(cx - dp(6.2f), cy - dp(3.4f), cx + dp(6.2f), cy + dp(4.8f))
            canvas.drawArc(arcRect, 0f, 180f, false, paint)
            canvas.drawLine(cx, cy + dp(4.8f), cx, cy + dp(7.4f), paint)
            canvas.drawLine(cx - dp(3.6f), cy + dp(7.4f), cx + dp(3.6f), cy + dp(7.4f), paint)

            if (micMuted) {
                paint.color = COLOR_RED
                paint.strokeWidth = dp(2f)
                canvas.drawLine(cx - dp(7f), cy + dp(8f), cx + dp(7f), cy - dp(8f), paint)
            } else if (micSpeaking) {
                drawInterruptBadge(canvas, cx, cy)
            }
        }

        /** Small stop-square badge over the mic glyph, shown while the agent is speaking. */
        private fun drawInterruptBadge(canvas: Canvas, cx: Float, cy: Float) {
            val bx = cx + dp(7f)
            val by = cy + dp(6f)
            paint.style = Paint.Style.FILL
            // Opaque card-colored disc knocks out the mic arc underneath so the badge reads cleanly.
            paint.color = COLOR_BG
            canvas.drawCircle(bx, by, dp(5.4f), paint)
            paint.color = COLOR_CYAN
            val half = dp(3.2f)
            canvas.drawRoundRect(
                bx - half,
                by - half,
                bx + half,
                by + half,
                dp(1.2f),
                dp(1.2f),
                paint,
            )
        }

        private fun drawApp(canvas: Canvas, cx: Float, cy: Float) {
            appTextPaint.color = iconColor
            val fm = appTextPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText("App", cx, baseline, appTextPaint)
        }

        private fun drawChevron(canvas: Canvas, cx: Float, cy: Float) {
            paint.strokeWidth = dp(2f)
            if (chevronUp) {
                canvas.drawLine(cx - dp(5f), cy + dp(2f), cx, cy - dp(3f), paint)
                canvas.drawLine(cx, cy - dp(3f), cx + dp(5f), cy + dp(2f), paint)
            } else {
                canvas.drawLine(cx - dp(5f), cy - dp(2.5f), cx, cy + dp(2.5f), paint)
                canvas.drawLine(cx, cy + dp(2.5f), cx + dp(5f), cy - dp(2.5f), paint)
            }
        }

        private fun drawStop(canvas: Canvas, cx: Float, cy: Float) {
            paint.style = Paint.Style.FILL
            paint.color = COLOR_RED
            val half = dp(6f)
            val corner = dp(2.5f)
            canvas.drawRoundRect(cx - half, cy - half, cx + half, cy + half, corner, corner, paint)
        }
    }
}

private fun withAlpha(color: Int, alpha: Float): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    return (color and 0x00FFFFFF) or (a shl 24)
}
