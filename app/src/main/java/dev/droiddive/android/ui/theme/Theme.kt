package dev.droiddive.android.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * DroidDive Android brand palette — "night dive / mission control".
 *
 * Deep navy-black surfaces keep the screen calm; signal colors carry meaning:
 * - [Cyan]   live signal, agent presence, primary emphasis
 * - [Orange] action in progress, thinking, guidance target
 * - [Mint]   success, completed checklist steps, ready states
 * - [Red]    stop, errors, protected-surface warnings
 *
 * Workers can reuse these constants directly (including inside classic Views, custom Canvas
 * drawing and previews) without going through [MaterialTheme.colorScheme].
 */
object DroidDivePalette {
    // Signal colors (dark theme).
    val Cyan = Color(0xFF5EE7F7)
    val Orange = Color(0xFFFF8A4C)
    val Mint = Color(0xFF7EE2B8)
    val Red = Color(0xFFFF6B6B)

    // Night-dive neutrals (dark theme surfaces, darkest to lightest).
    val Ink = Color(0xFF070B14)
    val SurfaceLowest = Color(0xFF050810)
    val Surface = Color(0xFF0B1220)
    val SurfaceRaised = Color(0xFF101A2B)
    val SurfaceHigh = Color(0xFF162238)
    val SurfaceHighest = Color(0xFF1D2B45)
    val SurfaceVariant = Color(0xFF141E30)
    val Outline = Color(0xFF3A4B66)
    val OutlineVariant = Color(0xFF223047)
    val TextPrimary = Color(0xFFF2F6FF)
    val TextSecondary = Color(0xFFA9B7CC)
    val SurfaceBright = Color(0xFF223252)
    val InverseSurface = Color(0xFFE8EEF8)
    val InverseOnSurface = Color(0xFF101827)

    // Supporting dark-theme role colors.
    val OnCyan = Color(0xFF04252B)
    val CyanContainer = Color(0xFF0E3A44)
    val OnCyanContainer = Color(0xFFC8F8FF)
    val OnOrange = Color(0xFF3A1400)
    val OrangeContainer = Color(0xFF4A2410)
    val OnOrangeContainer = Color(0xFFFFD9C4)
    val OnMint = Color(0xFF06301F)
    val MintContainer = Color(0xFF0C3F2C)
    val OnMintContainer = Color(0xFFBFF5DF)
    val OnRed = Color(0xFF3B0909)
    val RedContainer = Color(0xFF4A1518)
    val OnRedContainer = Color(0xFFFFDAD6)
    val InverseCyan = Color(0xFF006874)

    // Daylight (light theme) roles: warm-cool paper surfaces with deepened signal colors.
    val DayBackground = Color(0xFFF5F8FC)
    val DaySurface = Color(0xFFFFFFFF)
    val DaySurfaceLowest = Color(0xFFFFFFFF)
    val DaySurfaceLow = Color(0xFFF8FAFE)
    val DaySurfaceContainer = Color(0xFFF0F4FA)
    val DaySurfaceHigh = Color(0xFFE9EFF7)
    val DaySurfaceHighest = Color(0xFFE1E8F2)
    val DaySurfaceVariant = Color(0xFFE4EBF5)
    val DayOnBackground = Color(0xFF0B1422)
    val DayOnSurface = Color(0xFF0B1422)
    val DayOnSurfaceVariant = Color(0xFF414F63)
    val DayOutline = Color(0xFF5F6E84)
    val DayOutlineVariant = Color(0xFFC6D0DE)
    val DayPrimary = Color(0xFF087E8B)
    val DayOnPrimary = Color(0xFFFFFFFF)
    val DayPrimaryContainer = Color(0xFFC4F1F5)
    val DayOnPrimaryContainer = Color(0xFF00282E)
    val DaySecondary = Color(0xFFBC4D17)
    val DayOnSecondary = Color(0xFFFFFFFF)
    val DaySecondaryContainer = Color(0xFFFFDBC9)
    val DayOnSecondaryContainer = Color(0xFF3D1400)
    val DayTertiary = Color(0xFF116B4E)
    val DayOnTertiary = Color(0xFFFFFFFF)
    val DayTertiaryContainer = Color(0xFFB9F2DA)
    val DayOnTertiaryContainer = Color(0xFF002116)
    val DayError = Color(0xFFBA1A1A)
    val DayOnError = Color(0xFFFFFFFF)
    val DayErrorContainer = Color(0xFFFFDAD6)
    val DayOnErrorContainer = Color(0xFF410002)
    val DayInverseSurface = Color(0xFF0B1422)
    val DayInverseOnSurface = Color(0xFFF2F6FF)
    val DayInversePrimary = Color(0xFF5EE7F7)
    val Scrim = Color(0xFF000000)
}

/**
 * Dark scheme (default): "night dive" — deep navy-black surfaces with luminous signal accents.
 * Every role is set explicitly so no stock Material purple leaks into the UI.
 */
val DroidDiveDarkColorScheme = darkColorScheme(
    primary = DroidDivePalette.Cyan,
    onPrimary = DroidDivePalette.OnCyan,
    primaryContainer = DroidDivePalette.CyanContainer,
    onPrimaryContainer = DroidDivePalette.OnCyanContainer,
    inversePrimary = DroidDivePalette.InverseCyan,
    secondary = DroidDivePalette.Orange,
    onSecondary = DroidDivePalette.OnOrange,
    secondaryContainer = DroidDivePalette.OrangeContainer,
    onSecondaryContainer = DroidDivePalette.OnOrangeContainer,
    tertiary = DroidDivePalette.Mint,
    onTertiary = DroidDivePalette.OnMint,
    tertiaryContainer = DroidDivePalette.MintContainer,
    onTertiaryContainer = DroidDivePalette.OnMintContainer,
    background = DroidDivePalette.Ink,
    onBackground = DroidDivePalette.TextPrimary,
    surface = DroidDivePalette.Surface,
    onSurface = DroidDivePalette.TextPrimary,
    surfaceVariant = DroidDivePalette.SurfaceVariant,
    onSurfaceVariant = DroidDivePalette.TextSecondary,
    surfaceTint = DroidDivePalette.Cyan,
    inverseSurface = DroidDivePalette.InverseSurface,
    inverseOnSurface = DroidDivePalette.InverseOnSurface,
    error = DroidDivePalette.Red,
    onError = DroidDivePalette.OnRed,
    errorContainer = DroidDivePalette.RedContainer,
    onErrorContainer = DroidDivePalette.OnRedContainer,
    outline = DroidDivePalette.Outline,
    outlineVariant = DroidDivePalette.OutlineVariant,
    scrim = DroidDivePalette.Scrim,
    surfaceBright = DroidDivePalette.SurfaceBright,
    surfaceContainer = DroidDivePalette.SurfaceRaised,
    surfaceContainerHigh = DroidDivePalette.SurfaceHigh,
    surfaceContainerHighest = DroidDivePalette.SurfaceHighest,
    surfaceContainerLow = DroidDivePalette.Surface,
    surfaceContainerLowest = DroidDivePalette.SurfaceLowest,
    surfaceDim = DroidDivePalette.Ink,
)

/**
 * Light scheme: clean, warm-cool daylight for bright rooms and accessibility preferences.
 * Primary (#087E8B) and secondary (#BC4D17) clear 4.5:1 contrast on both #FFFFFF surfaces
 * and the #F5F8FC background (including white label text on filled buttons).
 */
val DroidDiveLightColorScheme = lightColorScheme(
    primary = DroidDivePalette.DayPrimary,
    onPrimary = DroidDivePalette.DayOnPrimary,
    primaryContainer = DroidDivePalette.DayPrimaryContainer,
    onPrimaryContainer = DroidDivePalette.DayOnPrimaryContainer,
    inversePrimary = DroidDivePalette.DayInversePrimary,
    secondary = DroidDivePalette.DaySecondary,
    onSecondary = DroidDivePalette.DayOnSecondary,
    secondaryContainer = DroidDivePalette.DaySecondaryContainer,
    onSecondaryContainer = DroidDivePalette.DayOnSecondaryContainer,
    tertiary = DroidDivePalette.DayTertiary,
    onTertiary = DroidDivePalette.DayOnTertiary,
    tertiaryContainer = DroidDivePalette.DayTertiaryContainer,
    onTertiaryContainer = DroidDivePalette.DayOnTertiaryContainer,
    background = DroidDivePalette.DayBackground,
    onBackground = DroidDivePalette.DayOnBackground,
    surface = DroidDivePalette.DaySurface,
    onSurface = DroidDivePalette.DayOnSurface,
    surfaceVariant = DroidDivePalette.DaySurfaceVariant,
    onSurfaceVariant = DroidDivePalette.DayOnSurfaceVariant,
    surfaceTint = DroidDivePalette.DayPrimary,
    inverseSurface = DroidDivePalette.DayInverseSurface,
    inverseOnSurface = DroidDivePalette.DayInverseOnSurface,
    error = DroidDivePalette.DayError,
    onError = DroidDivePalette.DayOnError,
    errorContainer = DroidDivePalette.DayErrorContainer,
    onErrorContainer = DroidDivePalette.DayOnErrorContainer,
    outline = DroidDivePalette.DayOutline,
    outlineVariant = DroidDivePalette.DayOutlineVariant,
    scrim = DroidDivePalette.Scrim,
    surfaceBright = DroidDivePalette.DaySurfaceLowest,
    surfaceContainer = DroidDivePalette.DaySurfaceContainer,
    surfaceContainerHigh = DroidDivePalette.DaySurfaceHigh,
    surfaceContainerHighest = DroidDivePalette.DaySurfaceHighest,
    surfaceContainerLow = DroidDivePalette.DaySurfaceLow,
    surfaceContainerLowest = DroidDivePalette.DaySurfaceLowest,
    surfaceDim = DroidDivePalette.DaySurfaceHighest,
)

/**
 * Typography: bold, tight display/headline styles over calm 15-16sp body copy.
 * FontFamily.SansSerif keeps the build free of bundled font assets and follows the system font.
 */
val DroidDiveTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 57.sp,
        lineHeight = 62.sp,
        letterSpacing = (-1).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 45.sp,
        lineHeight = 50.sp,
        letterSpacing = (-0.8).sp,
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 42.sp,
        letterSpacing = (-0.6).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.6).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.1.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.1.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    ),
)

/** Corner radii: 10dp controls, 16dp cards, 24dp sheets, 32dp hero panels. */
val DroidDiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/** Fully rounded capsule for the HUD pill, status chips and compact buttons. */
val DroidDivePillShape = RoundedCornerShape(percent = 50)

/**
 * DroidDive Android theme.
 *
 * Dark-first ("night dive"): the default is [darkTheme] = true. Pass `darkTheme = false` for
 * the daylight scheme. Both schemes are complete Material 3 palettes, so standard Material
 * components pick up DroidDive colors automatically.
 */
@Composable
fun DroidDiveTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DroidDiveDarkColorScheme else DroidDiveLightColorScheme,
        typography = DroidDiveTypography,
        shapes = DroidDiveShapes,
        content = content,
    )
}
