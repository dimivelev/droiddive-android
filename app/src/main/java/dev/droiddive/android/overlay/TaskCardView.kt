package dev.droiddive.android.overlay

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.runtime.headline
import dev.droiddive.android.runtime.isActive
import dev.droiddive.android.task.TaskPhase

/**
 * The part of the HUD that belongs to a task: one line with "Stop task", and below it a card when
 * the task (or the voice model) needs the user. Main thread only.
 */
internal class TaskCardView(
    context: Context,
    private val callbacks: OverlayController.Callbacks,
) : LinearLayout(context) {
    private val guard = CardPressGuard(SystemClock::uptimeMillis)
    private val continueGuard = CardPressGuard(SystemClock::uptimeMillis)
    private var card: TaskCard? = null
    private var hiddenTaskId: String? = null
    private val hideResult = Runnable {
        hiddenTaskId = lastState?.task?.taskId
        lastState?.let(::render)
    }
    private var lastState: AgentUiState? = null

    private val line = text(13f, COLOR_TEXT, lines = 2)
    private val stopButton = button("Stop task", COLOR_STOP) { callbacks.onStopTask() }
    private val continueButton =
        button("Continue", COLOR_ACCENT) {
            val id = lastState?.task?.taskId
            if (id != null && continueGuard.accepts(id)) callbacks.onContinueTask()
        }
    private val strip =
        LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(line, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(continueButton)
            addView(stopButton)
        }
    private val cardBox =
        LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
            background = rounded(COLOR_CARD, 14)
        }

    init {
        orientation = VERTICAL
        setPadding(dp(14), 0, dp(10), dp(8))
        addView(strip)
        addView(cardBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Hides these views from services that are not accessibility tools, like this app's own.
            // Screen readers still see them.
            setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        }
        visibility = GONE
    }

    fun render(state: AgentUiState) {
        lastState = state
        val task = state.task?.takeIf { it.taskId != hiddenTaskId }
        removeCallbacks(hideResult)
        if (task != null && !task.isActive()) postDelayed(hideResult, RESULT_VISIBLE_MS)

        strip.visibility = if (task == null) GONE else VISIBLE
        stopButton.visibility = if (task.isActive()) VISIBLE else GONE
        val pausedId = task?.takeIf { it.phase == TaskPhase.PAUSED }?.taskId
        continueGuard.onShown(pausedId)
        continueButton.visibility = if (pausedId != null) VISIBLE else GONE
        if (task != null) {
            line.text = listOf(task.headline(), task.status.trim()).filter { it.isNotEmpty() }.joinToString("\n")
        }

        val next = (state.task?.takeIf { it.isActive() }?.pending ?: state.directRequest)?.let(TaskCard::of)
        if (next != card) {
            card = next
            guard.onShown(next?.requestId)
            fill(next)
        }
        cardBox.visibility = if (next == null) GONE else VISIBLE
        visibility = if (task == null && next == null) GONE else VISIBLE
    }

    private fun fill(next: TaskCard?) {
        cardBox.removeAllViews()
        if (next == null) return
        cardBox.addView(text(14f, COLOR_ACCENT, lines = 2).apply { text = next.title })
        val details = LinearLayout(context).apply { orientation = VERTICAL }
        if (next.prompt.isNotEmpty()) details.addView(text(13f, COLOR_TEXT, lines = Int.MAX_VALUE).apply { text = next.prompt })
        for ((label, value) in next.facts) {
            details.addView(text(13f, COLOR_FACT, lines = Int.MAX_VALUE).apply { text = "$label: $value" })
        }
        cardBox.addView(LimitedScrollView(context).apply { addView(details) })
        val row = LinearLayout(context).apply { gravity = Gravity.END }
        for (action in next.actions) {
            val color = if (action == CardAction.REJECT) COLOR_STOP else COLOR_ACCENT
            row.addView(
                button(label(action), color) {
                    if (guard.accepts(next.requestId)) callbacks.onCardAction(next.requestId, action)
                },
            )
        }
        cardBox.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun label(action: CardAction): String =
        when (action) {
            CardAction.APPROVE -> "Allow"
            CardAction.REJECT -> "Don't allow"
            CardAction.DONE -> "Done"
            CardAction.OPEN_APP -> "Open app to answer"
        }

    private fun text(sizeSp: Float, color: Int, lines: Int): TextView =
        TextView(context).apply {
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, dp(2))
        }

    private fun button(label: String, color: Int, onPress: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            minimumWidth = dp(64)
            setPadding(dp(12), 0, dp(12), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { onPress() }
        }

    private fun rounded(color: Int, radiusDp: Int) =
        GradientDrawable().apply {
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    /** Keeps the buttons on the screen, also in landscape and with large text. */
    private class LimitedScrollView(context: Context) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val limit = (resources.displayMetrics.heightPixels * MAX_DETAILS_SHARE).toInt()
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        }
    }

    private companion object {
        const val MAX_DETAILS_SHARE = 0.35f
        const val RESULT_VISIBLE_MS = 8_000L
        const val COLOR_TEXT = 0xFFFFFFFF.toInt()
        const val COLOR_FACT = 0xFFD5DEEA.toInt()
        const val COLOR_ACCENT = 0xFF5EE7F7.toInt()
        const val COLOR_STOP = 0xFFFF8A8A.toInt()
        const val COLOR_CARD = 0x22FFFFFF
    }
}
