package dev.droiddive.android.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Spannable
import android.text.SpannableString
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.droiddive.android.ui.design.DiveType
import dev.droiddive.android.ui.design.Ground

internal enum class BarMenuItem { FOLD, MOVE, OPEN_APP, END_SESSION }

/** What opens below the row of the voice bar. It scrolls when the screen is too short for it. */
@SuppressLint("ViewConstructor")
internal class BarMenu(context: Context, private val onItem: (BarMenuItem) -> Unit) : ScrollView(context) {
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var end: StonePillButton? = null
    private val endFill = GradientDrawable().apply { cornerRadius = dp(30f) }

    private val thumb = GradientDrawable().apply { cornerRadius = dp(2f) }

    init {
        // Always visible where something is hidden, because End session is the last item.
        isVerticalScrollBarEnabled = true
        isScrollbarFadingEnabled = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) verticalScrollbarThumbDrawable = thumb
        isFillViewport = false
        // Keeps the scrollbar off the white edge of the stone.
        setPadding(0, 0, dpInt(4f), 0)
        list.setPadding(dpInt(12f), dpInt(2f), dpInt(8f), dpInt(12f))
        addView(list)
        visibility = GONE
    }

    /** Fills the menu for a bar of [width] and opens it. */
    fun open(width: Int, atTop: Boolean, ground: Ground) {
        list.removeAllViews()
        val gap = dpInt(8f)
        val short =
            listOf(
                button("Fold away", BarMenuItem.FOLD),
                button(if (atTop) "Move down" else "Move up", BarMenuItem.MOVE),
                button("Open app", BarMenuItem.OPEN_APP),
            )
        val cell = (width - 2 * dpInt(12f) - 2 * gap) / short.size
        val beside = short.all { it.paint.measureText(it.text.toString()) + it.paddingLeft + it.paddingRight <= cell }
        val row = LinearLayout(context).apply { orientation = if (beside) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        short.forEachIndexed { i, view ->
            val params =
                if (beside) {
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = gap }
                } else {
                    fullWidth().apply { if (i > 0) topMargin = gap }
                }
            row.addView(view, params)
        }
        list.addView(row, fullWidth())
        val last =
            StonePillButton(context, PillKind.INK, DiveType.ButtonBar, 58f).apply {
                text = endLabel()
                // Too tall for the round ends of a pill: they would cut the text.
                background = endFill
                outlineProvider = ViewOutlineProvider.BACKGROUND
                setPadding(dpInt(22f), dpInt(12f), dpInt(22f), dpInt(12f))
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setOnClickListener { onItem(BarMenuItem.END_SESSION) }
            }
        end = last
        setGround(ground)
        list.addView(last, fullWidth().apply { topMargin = gap })
        visibility = VISIBLE
        scrollTo(0, 0)
        (short + last).forEachIndexed { i, view -> view.popIn(fromScale = 0.6f, delayMs = 80L + i * 50L, fade = true) }
    }

    fun close() {
        visibility = GONE
        list.removeAllViews()
        end = null
    }

    fun setGround(ground: Ground) {
        thumb.setColor(if (PillKind.main(ground) == PillKind.INK) StoneColor.Ink else StoneColor.White)
        val last = end ?: return
        endFill.setColor(if (ground == Ground.INK) StoneColor.InkRaised else StoneColor.Ink)
    }

    private fun button(label: String, item: BarMenuItem): StonePillButton =
        StonePillButton(context, PillKind.WHITE, DiveType.ButtonBar, 58f).apply {
            text = label
            setPadding(dpInt(6f), dpInt(6f), dpInt(6f), dpInt(6f))
            minimumWidth = 0
            setOnClickListener { onItem(item) }
        }

    private fun endLabel(): CharSequence {
        val title = "End session"
        val text = SpannableString("$title\nTurns off the microphone, screen sharing and any task")
        text.setSpan(SmallText(this), title.length, text.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        return text
    }

    private fun fullWidth() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    private class SmallText(view: View) : MetricAffectingSpan() {
        private val face = StoneFonts.of(view.resources, DiveType.Small)
        private val size =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, DiveType.Small.fontSize.value, view.resources.displayMetrics)

        override fun updateMeasureState(paint: TextPaint) = apply(paint)

        override fun updateDrawState(paint: TextPaint) = apply(paint)

        private fun apply(paint: TextPaint) {
            paint.typeface = face
            paint.textSize = size
        }
    }
}
