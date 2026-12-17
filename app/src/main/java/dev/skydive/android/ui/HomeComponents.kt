package dev.skydive.android.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dev.skydive.android.control.AgentAccessibilityService
import dev.skydive.android.runtime.AgentPhase
import dev.skydive.android.runtime.AgentUiState
import dev.skydive.android.runtime.TranscriptEntry
import dev.skydive.android.runtime.TranscriptRole
import dev.skydive.android.ui.theme.SkydivePalette

// ---------------------------------------------------------------------------------------------
// Custom icons (material-icons-core does not ship Mic, MicOff or Stop).
// Path data follows the Material Design icon set (Apache License 2.0).
// ---------------------------------------------------------------------------------------------

private val MicIcon: ImageVector =
    ImageVector.Builder(
        name = "SkydiveMic",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            // Capsule body.
            moveTo(12f, 14f)
            curveToRelative(1.66f, 0f, 2.99f, -1.34f, 2.99f, -3f)
            lineTo(15f, 5f)
            curveToRelative(0f, -1.66f, -1.34f, -3f, -3f, -3f)
            reflectiveCurveToRelative(-1.66f, 0f, -3f, 3f)
            verticalLineToRelative(6f)
            curveToRelative(0f, 1.66f, 1.34f, 3f, 3f, 3f)
            close()
            // Cradle and stand.
            moveTo(17.3f, 11f)
            curveToRelative(0f, 3f, -2.54f, 5.1f, -5.3f, 5.1f)
            reflectiveCurveToRelative(-2.76f, 0f, -5.3f, -5.1f)
            lineTo(5f, 11f)
            curveToRelative(0f, 3.41f, 2.72f, 6.23f, 6f, 6.72f)
            lineTo(11f, 21f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(-3.28f)
            curveToRelative(3.28f, -0.48f, 6f, -3.3f, 6f, -6.72f)
            horizontalLineToRelative(-1.7f)
            close()
        }
    }.build()

private val MicOffIcon: ImageVector =
    ImageVector.Builder(
        name = "SkydiveMicOff",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            // Right half of the cut cradle.
            moveTo(19f, 11f)
            horizontalLineToRelative(-1.7f)
            curveToRelative(0f, 0.74f, -0.16f, 1.43f, -0.43f, 2.05f)
            lineToRelative(1.23f, 1.23f)
            curveToRelative(0.56f, -0.98f, 0.9f, -2.09f, 0.9f, -3.28f)
            close()
            // Right edge of the capsule.
            moveTo(14.98f, 11.17f)
            curveToRelative(0f, -0.06f, 0.02f, -0.11f, 0.02f, -0.17f)
            verticalLineTo(5f)
            curveToRelative(0f, -1.66f, -1.34f, -3f, -3f, -3f)
            reflectiveCurveToRelative(-1.66f, 0f, -3f, 3f)
            verticalLineToRelative(0.18f)
            lineToRelative(5.98f, 5.99f)
            close()
            // Left side plus the diagonal slash.
            moveTo(4.27f, 3f)
            lineTo(3f, 4.27f)
            lineToRelative(6.01f, 6.01f)
            verticalLineTo(11f)
            curveToRelative(0f, 1.66f, 1.33f, 3f, 2.99f, 3f)
            curveToRelative(0.22f, 0f, 0.44f, -0.03f, 0.65f, -0.08f)
            lineToRelative(1.66f, 1.66f)
            curveToRelative(-0.71f, 0.33f, -1.5f, 0.52f, -2.31f, 0.52f)
            curveToRelative(-2.76f, 0f, -5.3f, -2.1f, -5.3f, -5.1f)
            horizontalLineTo(5f)
            curveToRelative(0f, 3.41f, 2.72f, 6.23f, 6f, 6.72f)
            verticalLineTo(21f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(-3.28f)
            curveToRelative(0.91f, -0.13f, 1.77f, -0.45f, 2.54f, -0.9f)
            lineTo(19.73f, 21f)
            lineTo(21f, 19.73f)
            lineTo(4.27f, 3f)
            close()
        }
    }.build()

private val StopIcon: ImageVector =
    ImageVector.Builder(
        name = "SkydiveStop",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(6f, 6f)
            horizontalLineToRelative(12f)
            verticalLineToRelative(12f)
            horizontalLineToRelative(-12f)
            close()
        }
    }.build()

// ---------------------------------------------------------------------------------------------
// Permission helpers (used by MainActivity's Compose host in SkydiveApp.kt)
// ---------------------------------------------------------------------------------------------

/** True when the runtime RECORD_AUDIO permission is granted. */
fun hasMicPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

/** True on API < 33 (not a runtime permission) or when POST_NOTIFICATIONS is granted. */
fun hasNotificationPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
}

/** True when the app may draw overlays ("Display over other apps"). */
fun hasOverlayPermission(context: Context): Boolean =
    runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

/** True when Skydive's accessibility service is enabled in system settings. */
fun hasAccessibilityEnabled(context: Context): Boolean =
    runCatching { AgentAccessibilityService.isEnabled(context) }.getOrDefault(false)

// ---------------------------------------------------------------------------------------------
// Palette and state mapping
// ---------------------------------------------------------------------------------------------

// Semantic phase colors reuse the brand palette (ui/theme/Theme.kt) so the orb, pills and
// overlays stay in sync; idle slate and connecting amber are the two extra states.
internal val IdleSlate = Color(0xFF94A3B8)
internal val LiveCyan = SkydivePalette.Cyan
internal val ConnectingAmber = Color(0xFFFFB454)
internal val ThinkingOrange = SkydivePalette.Orange
internal val SpeakingGreen = SkydivePalette.Mint
internal val ErrorRed = SkydivePalette.Red

/** True while a live session is running or being established. */
fun AgentPhase.isSessionActive(): Boolean =
    this == AgentPhase.CONNECTING ||
        this == AgentPhase.LIVE ||
        this == AgentPhase.THINKING ||
        this == AgentPhase.SPEAKING

/**
 * True when the round mic control should act as "Interrupt Skydive" instead of mute: the agent
 * is audibly speaking, the mic is not muted, and no tool call is running. When this is false
 * (agent quiet / muted), the same control toggles mute/unmute.
 */
fun AgentUiState.isSpeakingInterrupt(): Boolean =
    phase == AgentPhase.SPEAKING && !micMuted && activeTool == null

internal fun phaseAccent(phase: AgentPhase): Color = when (phase) {
    AgentPhase.IDLE -> IdleSlate
    AgentPhase.CONNECTING -> ConnectingAmber
    AgentPhase.LIVE -> LiveCyan
    AgentPhase.THINKING -> ThinkingOrange
    AgentPhase.SPEAKING -> SpeakingGreen
    AgentPhase.ERROR -> ErrorRed
}

internal fun transcriptRoleColor(role: TranscriptRole): Color = when (role) {
    TranscriptRole.USER -> Color(0xFF7DD3FC)
    TranscriptRole.AGENT -> Color(0xFF5EEAD4)
    TranscriptRole.SYSTEM -> Color(0xFF94A3B8)
    TranscriptRole.TOOL -> Color(0xFFFDBA74)
}

internal fun transcriptRoleLabel(role: TranscriptRole): String = when (role) {
    TranscriptRole.USER -> "YOU"
    TranscriptRole.AGENT -> "SKYDIVE"
    TranscriptRole.SYSTEM -> "SYSTEM"
    TranscriptRole.TOOL -> "TOOL"
}

// ---------------------------------------------------------------------------------------------
// Brand mark and shared primitives
// ---------------------------------------------------------------------------------------------

/**
 * Draws the Skydive parachute glyph centered at [center]. [span] is the approximate glyph
 * diameter in pixels.
 */
internal fun DrawScope.drawParachuteMark(color: Color, center: Offset, span: Float) {
    val s = span
    val cx = center.x
    val cy = center.y - s * 0.05f
    val canopy = Path().apply {
        moveTo(cx - s * 0.44f, cy + s * 0.02f)
        cubicTo(
            cx - s * 0.44f, cy - s * 0.44f,
            cx + s * 0.44f, cy - s * 0.44f,
            cx + s * 0.44f, cy + s * 0.02f,
        )
        quadraticTo(cx + s * 0.22f, cy + s * 0.12f, cx, cy - s * 0.02f)
        quadraticTo(cx - s * 0.22f, cy + s * 0.12f, cx - s * 0.44f, cy + s * 0.02f)
        close()
    }
    drawPath(canopy, color = color)
    val lineWidth = s * 0.055f
    val rigPoint = Offset(cx, cy + s * 0.36f)
    drawLine(color, Offset(cx - s * 0.27f, cy + s * 0.07f), rigPoint, strokeWidth = lineWidth, cap = StrokeCap.Round)
    drawLine(color, Offset(cx + s * 0.27f, cy + s * 0.07f), rigPoint, strokeWidth = lineWidth, cap = StrokeCap.Round)
    drawLine(color, Offset(cx, cy), rigPoint, strokeWidth = lineWidth, cap = StrokeCap.Round)
    drawCircle(color, radius = s * 0.075f, center = Offset(cx, cy + s * 0.42f))
}

/**
 * Rounded-square app mark with a flat parachute glyph on brand cyan (no gradients, no image
 * resources), matching the Skydive brand guide.
 */
@Composable
fun BrandMark(modifier: Modifier = Modifier, size: Dp = 36.dp) {
    val shape = RoundedCornerShape(size * 0.30f)
    Canvas(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(SkydivePalette.Cyan),
    ) {
        drawParachuteMark(
            color = SkydivePalette.OnCyan,
            center = Offset(this.size.width / 2f, this.size.height / 2f + this.size.height * 0.02f),
            span = this.size.minDimension * 0.68f,
        )
    }
}

/** Small rounded status pill with optional leading/trailing icons. */
@Composable
fun StatusPill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.14f),
        contentColor = color,
        border = BorderStroke(1.dp, color.copy(alpha = 0.32f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
            if (trailingIcon != null) {
                Spacer(Modifier.width(2.dp))
                Icon(trailingIcon, contentDescription = null, modifier = Modifier.size(15.dp))
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Status orb
// ---------------------------------------------------------------------------------------------

/**
 * Circular mission-control orb. A subtle infinite pulse runs only while a session is active;
 * idle/ended/error states render a single static frame.
 */
@Composable
fun StatusOrb(
    phase: AgentPhase,
    modifier: Modifier = Modifier,
    micMuted: Boolean = false,
) {
    val active = phase.isSessionActive()
    val accent = if (phase == AgentPhase.LIVE && micMuted) {
        lerp(LiveCyan, IdleSlate, 0.55f)
    } else {
        phaseAccent(phase)
    }
    val sphereBase = MaterialTheme.colorScheme.surfaceVariant

    val pulse: Float
    if (active) {
        val transition = rememberInfiniteTransition(label = "status-orb-pulse")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = if (phase == AgentPhase.SPEAKING) 850 else 1400,
                    easing = FastOutSlowInEasing,
                ),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "status-orb-pulse-value",
        )
        pulse = animated
    } else {
        pulse = 0f
    }

    Canvas(modifier = modifier.size(208.dp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension / 2f

        // Ambient halo.
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = 0.20f + 0.12f * pulse), Color.Transparent),
                center = center,
                radius = radius,
            ),
            radius = radius,
            center = center,
        )

        // Expanding pulse ring (active only).
        if (active) {
            drawCircle(
                color = accent.copy(alpha = 0.42f * (1f - pulse)),
                radius = radius * (0.78f + 0.20f * pulse),
                center = center,
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }

        // Thin outer orbit ring.
        drawCircle(
            color = accent.copy(alpha = 0.26f + 0.20f * pulse),
            radius = radius * 0.80f,
            center = center,
            style = Stroke(width = 1.dp.toPx()),
        )

        // Core sphere.
        val coreRadius = radius * 0.63f
        drawCircle(color = sphereBase, radius = coreRadius, center = center)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    accent.copy(alpha = 0.44f + 0.12f * pulse),
                    accent.copy(alpha = 0.10f),
                    Color.Transparent,
                ),
                center = Offset(center.x - coreRadius * 0.25f, center.y - coreRadius * 0.30f),
                radius = coreRadius * 1.9f,
            ),
            radius = coreRadius,
            center = center,
        )
        drawCircle(
            color = accent.copy(alpha = 0.68f),
            radius = coreRadius,
            center = center,
            style = Stroke(width = 1.5.dp.toPx()),
        )

        // Parachute glyph.
        drawParachuteMark(
            color = lerp(Color.White, accent, 0.28f),
            center = center,
            span = coreRadius * 0.98f,
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Prerequisite checklist
// ---------------------------------------------------------------------------------------------

/** Glyph kinds for the five readiness rows. */
enum class PrereqIcon {
    API_KEY,
    MICROPHONE,
    SCREEN_CAPTURE,
    ACCESSIBILITY,
    OVERLAY,
}

/** Right-hand status of a readiness row. */
sealed interface PrereqStatus {
    /** Satisfied: green pill with a check icon. */
    data class Done(val label: String) : PrereqStatus

    /** Action required: amber pill with a chevron; highlighted after a blocked Go Live tap. */
    data class Action(val label: String) : PrereqStatus

    /** Informational (screen capture is requested fresh on every Go Live). */
    data class Info(val label: String) : PrereqStatus
}

@Composable
private fun ScreenGlyph(tint: Color) {
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.8.dp.toPx()
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.10f, h * 0.12f),
            size = Size(w * 0.80f, h * 0.56f),
            cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
            style = Stroke(width = stroke),
        )
        drawLine(tint, Offset(w * 0.50f, h * 0.68f), Offset(w * 0.50f, h * 0.84f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.30f, h * 0.88f), Offset(w * 0.70f, h * 0.88f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.24f, h * 0.31f), Offset(w * 0.76f, h * 0.31f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.24f, h * 0.46f), Offset(w * 0.58f, h * 0.46f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
private fun AccessibilityGlyph(tint: Color) {
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.9.dp.toPx()
        drawCircle(tint, radius = w * 0.11f, center = Offset(w * 0.50f, h * 0.17f))
        drawLine(tint, Offset(w * 0.16f, h * 0.36f), Offset(w * 0.84f, h * 0.36f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.50f, h * 0.36f), Offset(w * 0.50f, h * 0.62f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.50f, h * 0.62f), Offset(w * 0.28f, h * 0.92f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.50f, h * 0.62f), Offset(w * 0.72f, h * 0.92f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
private fun OverlayGlyph(tint: Color) {
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.8.dp.toPx()
        val corner = CornerRadius(w * 0.14f, w * 0.14f)
        drawRoundRect(
            color = tint.copy(alpha = 0.55f),
            topLeft = Offset(w * 0.10f, h * 0.10f),
            size = Size(w * 0.56f, h * 0.56f),
            cornerRadius = corner,
            style = Stroke(width = stroke),
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.34f, h * 0.34f),
            size = Size(w * 0.56f, h * 0.56f),
            cornerRadius = corner,
            style = Stroke(width = stroke),
        )
    }
}

@Composable
private fun PrereqGlyph(kind: PrereqIcon, tint: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(tint.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        when (kind) {
            PrereqIcon.API_KEY -> Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
            PrereqIcon.MICROPHONE -> Icon(
                imageVector = MicIcon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
            PrereqIcon.SCREEN_CAPTURE -> ScreenGlyph(tint)
            PrereqIcon.ACCESSIBILITY -> AccessibilityGlyph(tint)
            PrereqIcon.OVERLAY -> OverlayGlyph(tint)
        }
    }
}

/**
 * One readiness row: glyph badge, title + plain-language helper, and a state/action pill.
 * Rows with [onClick] render as a 48dp+ clickable surface with ripple feedback.
 */
@Composable
fun PrereqRow(
    icon: PrereqIcon,
    title: String,
    helper: String,
    status: PrereqStatus,
    modifier: Modifier = Modifier,
    highlight: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val needsAction = status is PrereqStatus.Action
    val alert = highlight && needsAction
    val shape = RoundedCornerShape(16.dp)
    val container = if (alert) ConnectingAmber.copy(alpha = 0.10f) else Color.Transparent
    val border = if (alert) BorderStroke(1.dp, ConnectingAmber.copy(alpha = 0.55f)) else null
    val glyphTint = when {
        status is PrereqStatus.Done -> SpeakingGreen
        status is PrereqStatus.Info -> LiveCyan
        alert -> ConnectingAmber
        else -> cs.onSurfaceVariant
    }

    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PrereqGlyph(kind = icon, tint = glyphTint)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = helper,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    lineHeight = 17.sp,
                )
            }
            Spacer(Modifier.width(8.dp))
            when (status) {
                is PrereqStatus.Done -> StatusPill(
                    text = status.label,
                    color = SpeakingGreen,
                    leadingIcon = Icons.Default.Check,
                )
                is PrereqStatus.Action -> StatusPill(
                    text = status.label,
                    color = ConnectingAmber,
                    trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                )
                is PrereqStatus.Info -> StatusPill(
                    text = status.label,
                    color = LiveCyan,
                    leadingIcon = Icons.Default.Info,
                )
            }
        }
    }

    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = container,
            contentColor = cs.onSurface,
            border = border,
            content = content,
        )
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = container,
            contentColor = cs.onSurface,
            border = border,
            content = content,
        )
    }
}

/**
 * "Before you go live" card with all five readiness rows and a compact progress header.
 * Screen capture is requested by Android on every Go Live, so it always counts as ready here
 * and is listed as informational.
 */
@Composable
fun PrerequisiteCard(
    hasApiKey: Boolean,
    micGranted: Boolean,
    accessibilityEnabled: Boolean,
    overlayGranted: Boolean,
    highlightMissing: Boolean,
    onOpenSettings: () -> Unit,
    onGrantMic: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val total = 5
    val readyCount = listOf(hasApiKey, micGranted, true, accessibilityEnabled, overlayGranted).count { it }
    val allReady = readyCount == total

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = cs.surfaceContainer,
            contentColor = cs.onSurface,
        ),
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Before you go live",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "$readyCount of $total ready",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (allReady) SpeakingGreen else cs.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { readyCount / total.toFloat() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(50)),
                color = if (allReady) SpeakingGreen else cs.primary,
                trackColor = cs.surfaceContainerHighest,
            )
            Spacer(Modifier.height(8.dp))

            PrereqRow(
                icon = PrereqIcon.API_KEY,
                title = "Gemini API key",
                helper = if (hasApiKey) {
                    "Stored securely on this device"
                } else {
                    "Required to connect to Gemini 4 Live"
                },
                status = if (hasApiKey) PrereqStatus.Done("Set") else PrereqStatus.Action("Set up"),
                highlight = highlightMissing,
                onClick = onOpenSettings,
            )
            PrereqRow(
                icon = PrereqIcon.MICROPHONE,
                title = "Microphone",
                helper = if (micGranted) "Voice input is ready" else "Tap to allow voice input",
                status = if (micGranted) PrereqStatus.Done("Granted") else PrereqStatus.Action("Grant"),
                highlight = highlightMissing,
                onClick = onGrantMic,
            )
            PrereqRow(
                icon = PrereqIcon.SCREEN_CAPTURE,
                title = "Screen capture",
                helper = "Prompted on Go Live — nothing is saved.",
                status = PrereqStatus.Info("Automatic"),
            )
            PrereqRow(
                icon = PrereqIcon.ACCESSIBILITY,
                title = "Accessibility service",
                helper = if (accessibilityEnabled) {
                    "Enabled — can tap, scroll and type for you"
                } else {
                    "Off — tap to enable in Accessibility settings"
                },
                status = if (accessibilityEnabled) {
                    PrereqStatus.Done("Enabled")
                } else {
                    PrereqStatus.Action("Turn on")
                },
                highlight = highlightMissing,
                onClick = onOpenAccessibilitySettings,
            )
            PrereqRow(
                icon = PrereqIcon.OVERLAY,
                title = "Display over other apps",
                helper = if (overlayGranted) {
                    "HUD and annotations can appear over apps"
                } else {
                    "Needed for the floating HUD and ink"
                },
                status = if (overlayGranted) PrereqStatus.Done("Allowed") else PrereqStatus.Action("Allow"),
                highlight = highlightMissing,
                onClick = onOpenOverlaySettings,
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Primary controls
// ---------------------------------------------------------------------------------------------

/**
 * Primary control bar. Idle: one full-width pill button ("Go Live", or "Add API key to go live"
 * when no key is stored). Active: round mic control + red "End Session" button.
 *
 * [interruptMode] (see [isSpeakingInterrupt]) turns the round mic control into "Interrupt
 * Skydive" while agent audio plays: the icon becomes a stop square and [onToggleMute] still
 * goes through the same `AgentForegroundService.toggleMute` action, which the session maps to
 * interrupt-while-speaking / mute-toggle-when-quiet. Muted state always wins visually.
 */
@Composable
fun ControlBar(
    phase: AgentPhase,
    micMuted: Boolean,
    hasApiKey: Boolean,
    allReady: Boolean,
    onGoLive: () -> Unit,
    onStop: () -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier,
    interruptMode: Boolean = false,
) {
    val active = phase.isSessionActive()
    if (!active) {
        val label = if (hasApiKey) "Go Live" else "Add API key to go live"
        val guided = hasApiKey && !allReady
        val cs = MaterialTheme.colorScheme
        Button(
            onClick = onGoLive,
            modifier = modifier
                .fillMaxWidth()
                .height(60.dp),
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (guided) cs.surfaceContainerHigh else cs.primary,
                contentColor = if (guided) cs.onSurface else cs.onPrimary,
            ),
            border = if (guided) BorderStroke(1.dp, cs.outlineVariant) else null,
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 0.dp),
        ) {
            Icon(
                imageVector = if (hasApiKey) Icons.Default.PlayArrow else Icons.Default.Lock,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        val cs = MaterialTheme.colorScheme
        val interrupt = interruptMode && !micMuted
        val buttonColor = when {
            interrupt -> cs.primary
            micMuted -> ConnectingAmber
            else -> cs.onSurface
        }
        val buttonContainer = when {
            interrupt -> cs.primary.copy(alpha = 0.16f)
            micMuted -> ConnectingAmber.copy(alpha = 0.16f)
            else -> cs.surfaceContainerHigh
        }
        val buttonBorder = when {
            interrupt -> cs.primary.copy(alpha = 0.65f)
            micMuted -> ConnectingAmber.copy(alpha = 0.6f)
            else -> cs.outlineVariant.copy(alpha = 0.7f)
        }
        val buttonIcon = when {
            interrupt -> StopIcon
            micMuted -> MicOffIcon
            else -> MicIcon
        }
        val buttonDescription = when {
            interrupt -> "Interrupt Skydive"
            micMuted -> "Unmute microphone"
            else -> "Mute microphone"
        }
        val hint = when {
            interrupt -> "Tap to interrupt Skydive while it speaks; when quiet, it mutes or unmutes."
            micMuted -> "Microphone muted — tap to unmute, or type below."
            else -> null
        }

        Column(modifier = modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    onClick = onToggleMute,
                    modifier = Modifier.size(60.dp),
                    shape = CircleShape,
                    color = buttonContainer,
                    contentColor = buttonColor,
                    border = BorderStroke(width = 1.dp, color = buttonBorder),
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = buttonIcon,
                            contentDescription = buttonDescription,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
                Button(
                    onClick = onStop,
                    modifier = Modifier
                        .weight(1f)
                        .height(60.dp),
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.error,
                        contentColor = cs.onError,
                    ),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 0.dp),
                ) {
                    Icon(
                        imageVector = StopIcon,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "End Session",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (hint != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (interrupt) cs.primary else cs.onSurfaceVariant,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

/**
 * Inline amber guidance card shown under the primary control when Go Live is blocked by
 * missing setup or the screen-capture prompt was declined.
 */
@Composable
fun GuidanceNote(
    message: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = ConnectingAmber.copy(alpha = 0.10f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, ConnectingAmber.copy(alpha = 0.42f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = ConnectingAmber,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                lineHeight = 17.sp,
            )
        }
    }
}

/** Red-tinted dismissible error card fed by [AgentUiState.lastError]. */
@Composable
fun ErrorBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = cs.errorContainer,
        contentColor = cs.onErrorContainer,
        border = BorderStroke(1.dp, cs.error.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = cs.error,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Session problem",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 17.sp,
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss error",
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Text prompt
// ---------------------------------------------------------------------------------------------

/** "Type a message instead" composer, shown while a session is active. */
@Composable
fun PromptInput(
    onSend: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var text by rememberSaveable { mutableStateOf("") }

    fun submit() {
        val trimmed = text.trim()
        if (trimmed.isNotEmpty() && enabled) {
            onSend(trimmed)
            text = ""
        }
    }

    OutlinedTextField(
        value = text,
        onValueChange = { if (it.length <= MAX_PROMPT_CHARS) text = it },
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        placeholder = {
            Text(
                text = "Type a message instead…",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        textStyle = MaterialTheme.typography.bodyLarge,
        shape = RoundedCornerShape(28.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { submit() }),
        trailingIcon = {
            IconButton(
                onClick = { submit() },
                enabled = enabled && text.isNotBlank(),
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Send message",
                    modifier = Modifier.size(20.dp),
                )
            }
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f),
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            cursorColor = MaterialTheme.colorScheme.primary,
        ),
    )
}

private const val MAX_PROMPT_CHARS = 2000

// ---------------------------------------------------------------------------------------------
// Transcript
// ---------------------------------------------------------------------------------------------

/** Animated chip shown while a tool is executing, e.g. "Using tap…". */
@Composable
fun ToolActivityChip(
    toolName: String,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "tool-chip-pulse")
    val dotAlpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "tool-chip-dot-alpha",
    )
    val label = "Using ${toolName.replace('_', ' ')}…"
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = ThinkingOrange.copy(alpha = 0.14f),
        contentColor = ThinkingOrange,
        border = BorderStroke(1.dp, ThinkingOrange.copy(alpha = 0.36f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(ThinkingOrange.copy(alpha = dotAlpha)),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TranscriptRow(
    entry: TranscriptEntry,
    modifier: Modifier = Modifier,
) {
    val tint = transcriptRoleColor(entry.role)
    Column(modifier = modifier.fillMaxWidth()) {
        Surface(
            shape = RoundedCornerShape(50),
            color = tint.copy(alpha = 0.14f),
            contentColor = tint,
            border = BorderStroke(1.dp, tint.copy(alpha = 0.26f)),
        ) {
            Text(
                text = transcriptRoleLabel(entry.role),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = entry.text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f),
            lineHeight = 20.sp,
        )
    }
}

@Composable
private fun EmptyTranscript(
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cs.surfaceVariant.copy(alpha = 0.55f))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (isActive) "Conversation appears here" else "Example prompts",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Try: “What's on my screen?” or “Open Settings and turn on dark mode.”",
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            lineHeight = 18.sp,
        )
    }
}

/**
 * In-memory conversation card. Shows role-badged entries, auto-scrolls to the newest text,
 * caps its height at 240dp, and hosts the active-tool chip.
 */
@Composable
fun TranscriptCard(
    transcripts: List<TranscriptEntry>,
    activeTool: String?,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val listState = rememberLazyListState()
    val lastText = transcripts.lastOrNull()?.text
    val lastId = transcripts.lastOrNull()?.id

    LaunchedEffect(transcripts.size, lastId, lastText) {
        if (transcripts.isNotEmpty()) {
            listState.scrollToItem(transcripts.lastIndex)
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = cs.surfaceContainer,
            contentColor = cs.onSurface,
        ),
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (isActive) "Live transcript" else "Transcript",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (activeTool != null) {
                    ToolActivityChip(toolName = activeTool)
                } else {
                    Text(
                        text = "In memory only",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            if (transcripts.isEmpty()) {
                EmptyTranscript(isActive = isActive)
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 2.dp),
                ) {
                    itemsIndexed(
                        items = transcripts,
                        key = { _, entry -> entry.id },
                    ) { _, entry ->
                        TranscriptRow(entry = entry)
                    }
                }
            }
        }
    }
}
