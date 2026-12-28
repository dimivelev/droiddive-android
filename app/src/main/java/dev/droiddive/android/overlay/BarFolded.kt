package dev.droiddive.android.overlay

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import dev.droiddive.android.ui.design.DiveType
import dev.droiddive.android.ui.design.Signal
import kotlin.math.min

/** The bar folded to one round stone, and the round Stop task that stands under it while a task is active. */
internal class BarFolded(context: Context, onStopTask: () -> Unit) {
    val mark = SignalMarkView(context, Signal.OFF)
    val stone = StoneLayout(context, Signal.OFF.ground)
    val stop = StonePillButton(context, PillKind.WHITE, minHeightDp = SIZE_DP)

    val size = stone.dpInt(SIZE_DP)
    private val gap = stone.dpInt(GAP_DP)

    var stopWanted = false
        private set

    /** The height of the folded bar. */
    val height: Int get() = if (stopWanted) 2 * size + gap else size

    init {
        stone.apply {
            overApps = true
            cornerRadius = dp(SIZE_DP / 2)
            signalView = mark
            isClickable = true
            isFocusable = true
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            accessibilityDelegate =
                object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: android.view.accessibility.AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = Button::class.java.name
                    }
                }
            addView(mark, LinearLayout.LayoutParams(dpInt(64f), dpInt(64f)).apply { setMargins(dpInt(6f), dpInt(6f), 0, dpInt(6f)) })
        }
        stop.apply {
            text = "Stop task"
            setTextColor(StoneColor.RedText)
            // The button is round, so its words cannot grow with the text size of the phone without end.
            val wanted = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, DiveType.ButtonBar.fontSize.value, resources.displayMetrics)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, min(wanted, dp(22f)))
            setPadding(dpInt(8f), 0, dpInt(8f), 0)
            minimumWidth = 0
            foreground = ring()
            setOnClickListener { onStopTask() }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // As in TaskCardView: only accessibility tools such as screen readers see and press it.
                setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
            }
        }
    }

    private fun View.ring() =
        LayerDrawable(arrayOf(oval(StoneColor.White, dpInt(2f)), oval(StoneColor.Red, dpInt(4f)))).apply {
            val inset = dpInt(2f)
            setLayerInset(1, inset, inset, inset, inset)
        }

    private fun oval(color: Int, line: Int) =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke(line, color)
        }

    fun render(signal: Signal, word: String, taskActive: Boolean) {
        mark.to(signal)
        stone.setGround(signal.ground)
        val label = "DroidDive: $word. Open the bar"
        if (stone.contentDescription != label) stone.contentDescription = label
        stopWanted = taskActive
    }

    /**
     * Puts the stone on the way between the row it came from ([share] 0) and its round form ([share] 1).
     *
     * @param rowTop where that row is, and [barWidth] how wide
     * @param x the place of the round stone, and [top] that of the whole folded bar
     */
    fun place(share: Float, rowTop: Int, barWidth: Int, x: Int, top: Int) {
        val k = share.coerceIn(0f, 1f)
        val left = mix(0, x, k)
        val right = mix(barWidth, x + size, k)
        val stoneTop = mix(rowTop, top, k)
        stone.put(left, stoneTop, right - left, size)
        val stopTop = top + size + gap
        stop.put(x, stopTop, size, size)
        stop.scaleX = k
        stop.scaleY = k
    }

    private fun View.put(x: Int, y: Int, width: Int, height: Int) {
        if (width != measuredWidth || height != measuredHeight || isLayoutRequested) {
            measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
        }
        layout(x, y, x + width, y + height)
    }

    private fun mix(from: Int, to: Int, share: Float): Int = from + ((to - from) * share).toInt()

    private companion object {
        const val SIZE_DP = 76f
        const val GAP_DP = 7f
    }
}
