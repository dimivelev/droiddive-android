package dev.droiddive.android.overlay

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import kotlin.math.max

/**
 * One line of a stone: signal, words, button. With large text or on a narrow screen, where [word] does not fit in one
 * line beside the button, the button goes below and takes the whole width.
 */
@SuppressLint("ViewConstructor")
internal class BarRow(
    private val mark: View,
    private val words: View,
    private val word: TextView,
    private val button: View,
) : ViewGroup(mark.context) {
    private var below = false

    init {
        clipChildren = false
        addView(mark)
        addView(words)
        addView(button)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val side = dpInt(START_DP) + dpInt(END_DP)
        mark.measure(free, free)
        // A request without a task has no button.
        val hasButton = button.visibility != GONE
        if (hasButton) button.measure(MeasureSpec.makeMeasureSpec(width - side, MeasureSpec.AT_MOST), free)
        val buttonWidth = if (hasButton) button.measuredWidth else 0
        val needed = word.paint.measureText(word.text.toString())
        val beside = width - side - mark.measuredWidth - buttonWidth
        below = hasButton && needed + words.paddingLeft + words.paddingRight > beside
        val room = if (below) width - side - mark.measuredWidth else beside
        words.measure(MeasureSpec.makeMeasureSpec(room.coerceAtLeast(0), MeasureSpec.EXACTLY), free)
        var height = max(mark.measuredHeight, words.measuredHeight)
        if (below) {
            button.measure(MeasureSpec.makeMeasureSpec(width - 2 * dpInt(END_DP), MeasureSpec.EXACTLY), free)
            height += button.measuredHeight + 2 * dpInt(EDGE_DP)
        } else if (hasButton) {
            height = max(height, button.measuredHeight)
        }
        setMeasuredDimension(width, max(dpInt(HEIGHT_DP), height + 2 * dpInt(EDGE_DP)))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val edge = dpInt(EDGE_DP)
        val end = dpInt(END_DP)
        val bottom = if (below) height - button.measuredHeight - 3 * edge else height - edge
        val middle = (edge + bottom) / 2
        val start = dpInt(START_DP)
        mark.place(start, middle - mark.measuredHeight / 2)
        words.place(start + mark.measuredWidth, middle - words.measuredHeight / 2)
        if (button.visibility == GONE) return
        if (below) {
            button.place(end, height - button.measuredHeight - 2 * edge)
        } else {
            button.place(width - end - button.measuredWidth, middle - button.measuredHeight / 2)
        }
    }

    private fun View.place(x: Int, y: Int) = layout(x, y, x + measuredWidth, y + measuredHeight)

    private companion object {
        const val HEIGHT_DP = 76f
        const val EDGE_DP = 6f
        const val START_DP = 7f
        const val END_DP = 11f
    }
}
