package dev.droiddive.android.ui.design

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.droiddive.android.R

/* Generated from tokens.json. Change a value there first, then here, so that the two stay the same. */

object DiveColor {
    val Blue = Color(0xFF1A49D6)
    val DeepBlue = Color(0xFF0F2F96)
    val Yellow = Color(0xFFFFC83D)
    val Red = Color(0xFFD4252F)
    val RedText = Color(0xFFB81A24)
    val RedDeep = Color(0xFF8F131C)
    val Ink = Color(0xFF14161F)
    val InkRaised = Color(0xFF3A3E50)
    val White = Color(0xFFFFFFFF)
    val QuietFill = Color(0xFFE9ECF7)
    val QuietText = Color(0xFF4C5266)
    val KeyFill = Color(0xFFE4E7F2)
    val Placeholder = Color(0xFF5F6579)
    val DisabledFill = Color(0xFFD5D9E6)
    val SwitchOff = Color(0xFF8A90A6)
    val LaterLine = Color(0xFFC3C9DD)
    val ArmOnInk = Color(0xFF5A5E6E)
    val ArmOnWhite = Color(0xFFC99A1D)
    val Scrim = Color(0x8C14161F)
}

/** The fill of a surface and what stands on it. Words use [content], signals use [stones]. */
class GroundColors(val fill: Color, val content: Color, val stones: Color)

val Ground.colors: GroundColors
    get() = when (this) {
        Ground.BLUE -> GroundColors(DiveColor.Blue, DiveColor.White, DiveColor.White)
        Ground.YELLOW -> GroundColors(DiveColor.Yellow, DiveColor.Ink, DiveColor.Ink)
        Ground.RED -> GroundColors(DiveColor.Red, DiveColor.White, DiveColor.White)
        Ground.INK -> GroundColors(DiveColor.Ink, DiveColor.White, DiveColor.White)
        Ground.QUIET -> GroundColors(DiveColor.QuietFill, DiveColor.Ink, DiveColor.Blue)
        Ground.WHITE -> GroundColors(DiveColor.White, DiveColor.Ink, DiveColor.Blue)
    }

private val Read = FontFamily(
    Font(R.font.sofia_sans_medium, FontWeight.Medium),
    Font(R.font.sofia_sans_semibold, FontWeight.SemiBold),
    Font(R.font.sofia_sans_bold, FontWeight.Bold),
    Font(R.font.sofia_sans_extrabold, FontWeight.ExtraBold),
)

private val Sign = FontFamily(
    Font(R.font.sofia_sans_semi_condensed_bold, FontWeight.Bold),
    Font(R.font.sofia_sans_semi_condensed_extrabold, FontWeight.ExtraBold),
)

object DiveType {
    val PageTitle = TextStyle(fontFamily = Sign, fontWeight = FontWeight.ExtraBold, fontSize = 40.sp, lineHeight = 41.sp)
    val SheetTitle = TextStyle(fontFamily = Sign, fontWeight = FontWeight.ExtraBold, fontSize = 32.sp, lineHeight = 33.sp)
    val ScreenTitle = TextStyle(fontFamily = Sign, fontWeight = FontWeight.ExtraBold, fontSize = 29.sp, lineHeight = 1.04.em)
    val LastWords = TextStyle(fontFamily = Sign, fontWeight = FontWeight.ExtraBold, fontSize = 28.sp, lineHeight = 32.sp)
    val Question = TextStyle(fontFamily = Sign, fontWeight = FontWeight.ExtraBold, fontSize = 27.sp, lineHeight = 1.1.em)
    val StateWord = TextStyle(fontFamily = Sign, fontWeight = FontWeight.ExtraBold, fontSize = 25.sp, lineHeight = 1.08.em)
    val ButtonTall = TextStyle(fontFamily = Sign, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 26.sp)
    val Button = TextStyle(fontFamily = Sign, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 1.1.em)
    val ButtonBar = TextStyle(fontFamily = Sign, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 1.1.em)
    val Sentence = TextStyle(fontFamily = Read, fontWeight = FontWeight.SemiBold, fontSize = 27.sp, lineHeight = 1.74.em)
    val Fact = TextStyle(fontFamily = Read, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 1.25.em)
    val Spoken = TextStyle(fontFamily = Read, fontWeight = FontWeight.Medium, fontSize = 20.sp, lineHeight = 1.28.em)
    val Body = TextStyle(fontFamily = Read, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 1.4.em)
    val Label = TextStyle(fontFamily = Read, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, lineHeight = 1.25.em)
    val Small = TextStyle(fontFamily = Read, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 1.2.em)
}

object DiveSpace {
    val Space7 = 7.dp
    val Space8 = 8.dp
    val Space12 = 12.dp
    val Space14 = 14.dp
    val Space16 = 16.dp
    val Space22 = 22.dp
    val Space28 = 28.dp
}

object DiveSize {
    val Row = 76.dp
    val Answer = 70.dp
    val Pill = 62.dp
    val Field = 58.dp
    val Option = 56.dp
    val Button = 54.dp
    val Touch = 48.dp
    val SignalBar = 64.dp
    val SignalApp = 52.dp
    val SignalLine = 58.dp
    val SignalHero = 92.dp
    val SignalPage = 136.dp
}

object DiveShape {
    val Stone = RoundedCornerShape(36.dp)
    val Panel = RoundedCornerShape(40.dp)
    val Inner = RoundedCornerShape(24.dp)
    val Box = RoundedCornerShape(32.dp)
    val Area = RoundedCornerShape(26.dp)
    val Option = RoundedCornerShape(28.dp)
    val Pill = RoundedCornerShape(percent = 50)

    /** The red stone before "Stop task". */
    val SmallStone = RoundedCornerShape(4.dp)
}

object DiveMotion {
    /** Stones, buttons and things that arrive. */
    fun <T> arrive(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.68f, stiffness = 195f)

    /** Size, position and layout. */
    fun <T> move(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.82f, stiffness = 195f)

    const val FLOOD_MS = 600
    const val LEAVE_MS = 220
    const val PRESS_MS = 100
    const val PRESS_SCALE = 0.93f
    const val STAGGER_MS = 50
}

/** True when the phone has animations turned off. Then every change is instant and nothing idles. */
val LocalCalmMotion = staticCompositionLocalOf { false }
