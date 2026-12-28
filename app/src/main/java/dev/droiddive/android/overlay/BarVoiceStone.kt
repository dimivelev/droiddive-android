package dev.droiddive.android.overlay

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.text.LineBreaker
import android.os.Build
import android.os.SystemClock
import android.text.Layout
import android.text.TextUtils
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.ui.design.DiveType
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.Signal

/** The stone of the voice: its words, the row with signal, state and button, and the menu. */
internal class BarVoiceStone(
    context: Context,
    onVoice: (VoiceAction) -> Unit,
    onMenu: () -> Unit,
    onMenuItem: (BarMenuItem) -> Unit,
) {
    val stone = StoneLayout(context, Signal.OFF.ground)
    val mark = SignalMarkView(context, Signal.OFF)

    private val word = BarWordView(context, DiveType.StateWord)
    private val line = BarWordView(context, DiveType.Small)
    private val caption = stoneText(context, DiveType.Spoken, StoneColor.White)
    private val words = WordsButton(context)
    private val button = StonePillButton(context, PillKind.WHITE)
    private val menu = BarMenu(context, onMenuItem)
    val row = BarRow(mark, words, word, button)

    private var look: VoiceLook? = null
    private var pressedAt = 0L
    private val rowShift = Glide(0f) { row.translationY = it }

    init {
        word.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        words.setOnClickListener { onMenu() }
        button.setOnClickListener {
            pressedAt = SystemClock.uptimeMillis()
            look?.action?.let(onVoice)
        }
        caption.apply {
            // The same breaks as BarCaption counts with.
            breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
            hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dpInt(22f), dpInt(17f), dpInt(22f), dpInt(4f))
            visibility = View.GONE
        }
        stone.apply {
            overApps = true
            signalView = mark
            wordsView = words
            onContentColor = {
                word.setTextColor(it)
                line.setTextColor(it)
                caption.setTextColor(it)
            }
            addView(caption, fullWidth())
            addView(row, fullWidth())
            addView(menu, fullWidth())
        }
        row.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom -> onRowMoved(top, bottom, oldTop, oldBottom) }
    }

    fun render(state: AgentUiState, needsAnswer: Boolean, menuOpen: Boolean, atTop: Boolean, geometry: BarGeometry) {
        val next = voiceLook(state)
        val ground = next.signal.ground
        mark.to(next.signal)
        word.say(next.word)
        line.say(next.line)
        renderButton(next, ground)
        renderCaption(state, needsAnswer || menuOpen, geometry)
        renderMenu(menuOpen, atTop, geometry, ground)
        val pressed = SystemClock.uptimeMillis() - pressedAt < PRESS_ORIGIN_MS
        stone.setGround(ground, if (pressed) button else null)
        look = next
    }

    private fun renderButton(next: VoiceLook, ground: Ground) {
        val second = next.action == VoiceAction.MUTE || next.action == VoiceAction.CANCEL
        val kind = if (second) PillKind.second(ground) else PillKind.main(ground)
        if (button.kind != kind) button.kind = kind
        if (button.text.toString() != next.button) {
            button.text = next.button
            if (look != null && button.isShown) button.popIn(fromScale = 0.72f)
        }
    }

    private fun renderCaption(state: AgentUiState, hidden: Boolean, geometry: BarGeometry) {
        val error = if (state.phase == AgentPhase.ERROR) state.lastError?.let(BarCaption::clean).orEmpty() else ""
        val spoken = if (state.phase == AgentPhase.SPEAKING && !hidden) BarCaption.clean(state.captions) else ""
        // An error also stays above an open menu.
        val text = error.ifEmpty { spoken }
        val show = text.isNotEmpty()
        if (show) {
            val lines = if (error.isEmpty()) SPOKEN_LINES else ERROR_LINES
            val fit = (geometry.maxHeight * CAPTION_SHARE / caption.lineHeight).toInt().coerceIn(1, lines)
            caption.maxLines = fit
            val room = geometry.width - caption.paddingLeft - caption.paddingRight
            val shown = if (error.isEmpty()) BarCaption.tail(text, room, fit, caption.paint) else text
            if (caption.text.toString() != shown) caption.text = shown
        }
        if (show == (caption.visibility == View.VISIBLE)) return
        caption.visibility = if (show) View.VISIBLE else View.GONE
        if (show && !calmMotion()) {
            ObjectAnimator.ofFloat(caption, View.ALPHA, 0f, 1f).setDuration(CAPTION_MS).start()
        }
    }

    private fun renderMenu(open: Boolean, atTop: Boolean, geometry: BarGeometry, ground: Ground) {
        when {
            !open && menu.visibility == View.VISIBLE -> menu.close()
            open && menu.visibility != View.VISIBLE -> menu.open(geometry.width, atTop, ground)
            open -> menu.setGround(ground)
        }
        words.menuOpen = open
    }

    /** After the text size or the width changed. */
    fun refit() {
        if (menu.visibility == View.VISIBLE) menu.close()
    }

    /** The row slides when words appear or go above it. At the bottom of the screen it stays in place anyway. */
    private fun onRowMoved(top: Int, bottom: Int, oldTop: Int, oldBottom: Int) {
        if (top == oldTop || bottom == 0 || oldBottom == 0) return
        if (stone.anchor != StoneLayout.Anchor.TOP || !stone.isShown || calmMotion()) {
            rowShift.jump(0f)
            return
        }
        rowShift.jump(rowShift.value + oldTop - top)
        rowShift.to(0f)
    }

    /** The words of the row are one button that opens the menu. */
    private inner class WordsButton(context: Context) : LinearLayout(context) {
        var menuOpen = false
            set(value) {
                if (field == value) return
                field = value
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) stateDescription = if (value) "Menu open" else "Menu closed"
            }

        init {
            orientation = VERTICAL
            minimumHeight = dpInt(48f)
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dpInt(7f), dpInt(4f), dpInt(7f), dpInt(4f))
            isClickable = true
            isFocusable = true
            addView(word)
            addView(line)
        }

        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            val label = if (menuOpen) "Close the menu" else "Open the menu"
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, label))
        }
    }

    private fun fullWidth() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    private companion object {
        const val SPOKEN_LINES = 4
        const val ERROR_LINES = 8
        const val CAPTION_SHARE = 0.35f
        const val CAPTION_MS = 500L
        const val PRESS_ORIGIN_MS = 600L
    }
}
