package dev.droiddive.android.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.AnimationUtils
import android.widget.Button
import android.widget.TextView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.core.widget.TextViewCompat
import dev.droiddive.android.R
import dev.droiddive.android.ui.design.DiveColor
import dev.droiddive.android.ui.design.DiveMotion
import dev.droiddive.android.ui.design.DiveType
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.SpringInterpolator
import dev.droiddive.android.ui.design.colors
import kotlin.math.min
import kotlin.math.roundToInt

/** The design's colors as View colors. */
internal object StoneColor {
    val Blue = DiveColor.Blue.toArgb()
    val DeepBlue = DiveColor.DeepBlue.toArgb()
    val Yellow = DiveColor.Yellow.toArgb()
    val Red = DiveColor.Red.toArgb()
    val RedText = DiveColor.RedText.toArgb()
    val RedDeep = DiveColor.RedDeep.toArgb()
    val Ink = DiveColor.Ink.toArgb()
    val InkRaised = DiveColor.InkRaised.toArgb()
    val White = DiveColor.White.toArgb()
    val KeyFill = DiveColor.KeyFill.toArgb()
    val ArmOnInk = DiveColor.ArmOnInk.toArgb()
    val ArmOnWhite = DiveColor.ArmOnWhite.toArgb()
}

/** The same as GroundColors, for Views. */
internal class GroundInts(val fill: Int, val content: Int, val stones: Int)

private val GROUND_INTS =
    Ground.entries.map { ground -> ground.colors.let { GroundInts(it.fill.toArgb(), it.content.toArgb(), it.stones.toArgb()) } }

internal val Ground.ints: GroundInts get() = GROUND_INTS[ordinal]

/** True when the phone has animations turned off. Then every change is instant and nothing idles. */
internal fun calmMotion(): Boolean = !ValueAnimator.areAnimatorsEnabled()

/** Seconds of the frame that is drawn now, for SignalMotion and FloodMotion. */
internal fun frameSeconds(): Double = AnimationUtils.currentAnimationTimeMillis() / 1000.0

internal fun View.dp(value: Float): Float = value * resources.displayMetrics.density

internal fun View.dpInt(value: Float): Int = dp(value).roundToInt()

/** The bundled fonts. Main thread only. */
internal object StoneFonts {
    private val loaded = HashMap<Int, Typeface>()

    fun of(resources: Resources, style: TextStyle): Typeface {
        val sign = style.fontFamily == DiveType.StateWord.fontFamily
        val id =
            when (style.fontWeight) {
                FontWeight.ExtraBold -> if (sign) R.font.sofia_sans_semi_condensed_extrabold else R.font.sofia_sans_extrabold
                FontWeight.Bold -> if (sign) R.font.sofia_sans_semi_condensed_bold else R.font.sofia_sans_bold
                FontWeight.SemiBold -> R.font.sofia_sans_semibold
                else -> R.font.sofia_sans_medium
            }
        return loaded.getOrPut(id) { resources.getFont(id) }
    }
}

/** Gives a TextView a text style of DiveType: font, size in sp and line height. */
internal fun TextView.setStyle(style: TextStyle) {
    typeface = StoneFonts.of(resources, style)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, style.fontSize.value)
    includeFontPadding = false
    val lineHeight = if (style.lineHeight.isEm) style.lineHeight.value else style.lineHeight.value / style.fontSize.value
    TextViewCompat.setLineHeight(this, (textSize * lineHeight).roundToInt())
}

internal fun stoneText(context: Context, style: TextStyle, color: Int, maxLines: Int = Int.MAX_VALUE): TextView =
    TextView(context).apply {
        setStyle(style)
        setTextColor(color)
        this.maxLines = maxLines
        if (maxLines != Int.MAX_VALUE) ellipsize = TextUtils.TruncateAt.END
    }

/** The fills a button can have. [stone] draws the small red stone of Stop task before the label. */
internal enum class PillKind(fill: Color, text: Color, arm: Color, val stone: Boolean = false) {
    WHITE(DiveColor.White, DiveColor.Ink, DiveColor.ArmOnWhite),
    INK(DiveColor.Ink, DiveColor.White, DiveColor.ArmOnInk),
    DEEP_BLUE(DiveColor.DeepBlue, DiveColor.White, DiveColor.Blue),
    INK_RAISED(DiveColor.InkRaised, DiveColor.White, DiveColor.ArmOnInk),
    RED_DEEP(DiveColor.RedDeep, DiveColor.White, DiveColor.Red),
    STOP_TASK(DiveColor.White, DiveColor.RedText, DiveColor.ArmOnWhite, stone = true),
    ;

    val fill = fill.toArgb()
    val text = text.toArgb()
    val arm = arm.toArgb()

    companion object {
        fun main(ground: Ground): PillKind = if (ground == Ground.YELLOW || ground == Ground.WHITE) INK else WHITE

        fun second(ground: Ground): PillKind =
            when (ground) {
                Ground.BLUE -> DEEP_BLUE
                Ground.INK -> INK_RAISED
                Ground.RED -> RED_DEEP
                else -> WHITE
            }
    }
}

/** A full pill with a verb. Set a click listener on it as on any button. */
@SuppressLint("ViewConstructor")
internal class StonePillButton(
    context: Context,
    kind: PillKind,
    style: TextStyle = DiveType.ButtonBar,
    minHeightDp: Float = 54f,
) : TextView(context) {
    private val pill = GradientDrawable().apply { cornerRadius = PILL_RADIUS }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var armedAt = 0L
    private var armMs = 0L

    var kind: PillKind = kind
        set(value) {
            field = value
            applyKind()
        }

    init {
        setStyle(style)
        gravity = Gravity.CENTER
        minimumHeight = dpInt(minHeightDp)
        minimumWidth = dpInt(88f)
        isClickable = true
        isFocusable = true
        background = pill
        outlineProvider = PillOutline
        clipToOutline = true
        applyKind()
    }

    private fun applyKind() {
        pill.setColor(kind.fill)
        setTextColor(kind.text)
        val side = dpInt(14f)
        // Keeps the stone and the label centered together.
        val before = if (kind.stone) (textSize * (STONE_SIZE + STONE_GAP)).roundToInt() else 0
        setPadding(side + before, dpInt(6f), side, dpInt(6f))
        invalidate()
    }

    /**
     * Shows a fill that drains for [durationMs]. It is only a picture: CardPressGuard decides which press counts. It
     * runs on real time, because Android's animation speed does not change how long the guard waits.
     */
    fun arm(durationMs: Long = CardPressGuard.ARM_DELAY_MS) {
        armedAt = AnimationUtils.currentAnimationTimeMillis()
        armMs = durationMs
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        drawArm(canvas)
        super.onDraw(canvas)
        if (kind.stone) drawStone(canvas)
    }

    private fun drawArm(canvas: Canvas) {
        if (armMs == 0L) return
        val left = armMs - (AnimationUtils.currentAnimationTimeMillis() - armedAt)
        if (left <= 0) {
            armMs = 0L
            return
        }
        val calm = calmMotion()
        paint.color = kind.arm
        canvas.save()
        canvas.scale(if (calm) 1f else left.toFloat() / armMs, 1f, width.toFloat(), 0f)
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), height / 2f, height / 2f, paint)
        canvas.restore()
        if (calm) postInvalidateDelayed(left) else postInvalidateOnAnimation()
    }

    private fun drawStone(canvas: Canvas) {
        val label = layout ?: return
        val size = textSize * STONE_SIZE
        val lines = 0 until label.lineCount
        val x = totalPaddingLeft + lines.minOf { label.getLineLeft(it) } - textSize * STONE_GAP - size
        val middle = totalPaddingTop + (label.getLineTop(0) + label.getLineBottom(0)) / 2f
        val radius = textSize * STONE_RADIUS
        paint.color = StoneColor.Red
        canvas.drawRoundRect(x, middle - size / 2, x + size, middle + size / 2, radius, radius, paint)
    }

    override fun setPressed(pressed: Boolean) {
        val changed = pressed != isPressed
        super.setPressed(pressed)
        if (!changed) return
        animate().cancel()
        when {
            calmMotion() -> scale(1f)
            pressed -> animate().scaleX(DiveMotion.PRESS_SCALE).scaleY(DiveMotion.PRESS_SCALE)
                .setDuration(DiveMotion.PRESS_MS.toLong()).setInterpolator(null).start()
            else -> animate().scaleX(1f).scaleY(1f)
                .setDuration(SpringInterpolator.DURATION_MS).setInterpolator(RELEASE).start()
        }
    }

    private fun scale(value: Float) {
        scaleX = value
        scaleY = value
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animate().cancel()
        scale(1f)
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    private object PillOutline : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, min(view.width, view.height) / 2f)
        }
    }

    private companion object {
        /** Drawn as half the height, whatever the height is. */
        const val PILL_RADIUS = 10_000f

        /** The red stone, as shares of the text size. */
        const val STONE_SIZE = 0.62f
        const val STONE_RADIUS = 0.18f
        const val STONE_GAP = 0.35f
        val RELEASE = SpringInterpolator()
    }
}
