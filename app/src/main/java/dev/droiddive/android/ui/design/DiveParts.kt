package dev.droiddive.android.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.launch

/* The parts that every screen of the app is made of. Nothing here comes from Material. */

@Composable
fun DiveText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) =
    BasicText(text, modifier, style.copy(color = color))

/** Words on a surface whose color floods change color as the edge reaches them. */
@Composable
fun contentColorOn(ground: Ground): Color {
    val calm = LocalCalmMotion.current
    val color by animateColorAsState(ground.colors.content, if (calm) snap() else tween(150, delayMillis = 120), label = "content")
    return color
}

enum class ButtonLook(val fill: Color, val words: Color) {
    WHITE(DiveColor.White, DiveColor.Ink),
    BLUE(DiveColor.Blue, DiveColor.White),
    DEEP_BLUE(DiveColor.DeepBlue, DiveColor.White),
    INK(DiveColor.Ink, DiveColor.White),
    RED(DiveColor.Red, DiveColor.White),
    RED_DEEP(DiveColor.RedDeep, DiveColor.White),
    INK_RAISED(DiveColor.InkRaised, DiveColor.White),
    QUIET(DiveColor.QuietFill, DiveColor.Ink),

    /** Stop task on a color: red words after a small red stone. */
    STOP(DiveColor.White, DiveColor.RedText),
}

/** Shrinks under the finger and springs back. */
@Composable
private fun Modifier.pressable(source: MutableInteractionSource): Modifier {
    val calm = LocalCalmMotion.current
    val scale = remember { Animatable(1f) }
    LaunchedEffect(source, calm) {
        if (calm) {
            scale.snapTo(1f)
            return@LaunchedEffect
        }
        var release: Job? = null
        // On a page that scrolls, a quick tap reports its press and its release together. It still has to be seen.
        source.interactions.collect {
            when (it) {
                is PressInteraction.Press -> {
                    release?.cancel()
                    scale.animateTo(DiveMotion.PRESS_SCALE, tween(DiveMotion.PRESS_MS))
                }
                is PressInteraction.Release, is PressInteraction.Cancel ->
                    release = launch { scale.animateTo(1f, DiveMotion.arrive()) }
            }
        }
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

/** An ink ring with a white one inside, so it shows on every color. */
@Composable
private fun Modifier.focusRing(source: MutableInteractionSource, shape: Shape): Modifier {
    val focused by source.collectIsFocusedAsState()
    return if (focused) border(7.dp, DiveColor.White, shape).border(4.dp, DiveColor.Ink, shape) else this
}

/** A whole surface that can be pressed. */
@Composable
fun Modifier.stoneButton(shape: Shape, enabled: Boolean = true, label: String? = null, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    return pressable(source)
        .clip(shape)
        .focusRing(source, shape)
        .clickable(source, indication = null, enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)
}

@Composable
fun DiveButton(
    label: String,
    look: ButtonLook,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = DiveSize.Button,
    style: TextStyle = DiveType.Button,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier
            .pressable(source)
            .clip(DiveShape.Pill)
            .background(if (enabled) look.fill else DiveColor.DisabledFill)
            .focusRing(source, DiveShape.Pill)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = minHeight)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (look == ButtonLook.STOP) Box(Modifier.size(14.dp).background(DiveColor.Red, DiveShape.SmallStone))
        DiveText(label, style.copy(textAlign = TextAlign.Center), if (enabled) look.words else DiveColor.Placeholder)
    }
}

/** An area to type in. Its [label] stands above it and is also what a screen reader says. */
@Composable
fun DiveField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    fill: Color = DiveColor.White,
    minLines: Int = 1,
    maxChars: Int = 1000,
    placeholder: String = "",
    singleLine: Boolean = false,
    /** Shows dots instead of letters. */
    hidden: Boolean = false,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    BasicTextField(
        value = value,
        onValueChange = { onValueChange(it.take(maxChars)) },
        modifier = modifier.fillMaxWidth().semantics {
            contentDescription = label
            if (hidden) password()
        },
        textStyle = DiveType.Spoken.copy(color = DiveColor.Ink),
        cursorBrush = SolidColor(DiveColor.Blue),
        minLines = minLines,
        maxLines = if (singleLine) 1 else maxOf(4, minLines),
        singleLine = singleLine,
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = keyboard,
        interactionSource = source,
        decorationBox = { field ->
            Box(
                Modifier
                    .clip(DiveShape.Area)
                    .background(fill)
                    .then(if (focused) Modifier.border(3.dp, DiveColor.Blue, DiveShape.Area) else Modifier)
                    .heightIn(min = 50.dp)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty() && placeholder.isNotEmpty()) DiveText(placeholder, DiveType.Spoken, DiveColor.Placeholder, Modifier.clearAndSetSemantics { })
                field()
            }
        },
    )
}

/** A state word whose letters rise into place when it changes. A screen reader always gets the whole word. */
@Composable
fun RisingWords(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val calm = LocalCalmMotion.current
    val large = LocalDensity.current.fontScale > 1.3f
    // Single letters cannot break into lines, so only short words come letter by letter.
    val byLetter = !calm && !large && text.length <= MAX_LETTERS
    var shown by remember { mutableStateOf(text) }
    var settled by remember { mutableStateOf(true) }
    if (shown != text) {
        shown = text
        settled = false
    }
    if (settled || !byLetter) {
        DiveText(text, style, color, modifier)
        if (!settled) settled = true
        return
    }
    val letters = remember(text) { text.map { Animatable(0f) } }
    LaunchedEffect(text) {
        val gap = minOf(14L, 250L / text.length.coerceAtLeast(1))
        letters.map { letter ->
            launch {
                delay(gap * letters.indexOf(letter))
                letter.animateTo(1f, DiveMotion.arrive())
            }
        }.forEach { it.join() }
        settled = true
    }
    Row(modifier.clearAndSetSemantics { this.text = AnnotatedString(text) }) {
        text.forEachIndexed { index, letter ->
            BasicText(
                letter.toString(),
                Modifier.graphicsLayer {
                    val at = letters[index].value
                    translationY = (1 - at) * 0.7f * style.fontSize.toPx()
                    alpha = at.coerceIn(0f, 1f)
                    scaleX = 0.7f + 0.3f * at
                    scaleY = 0.7f + 0.3f * at
                },
                style.copy(color = color),
            )
        }
    }
}

/** Rises 26 dp and fades in when it first appears, [order] steps after the one before it. */
@Composable
fun Modifier.arrives(order: Int = 0): Modifier {
    val calm = LocalCalmMotion.current
    val at = remember { Animatable(if (calm) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (at.value == 1f) return@LaunchedEffect
        delay(order * DiveMotion.STAGGER_MS.toLong())
        at.animateTo(1f, DiveMotion.move())
    }
    return graphicsLayer {
        translationY = (1 - at.value) * 26.dp.toPx()
        alpha = at.value.coerceIn(0f, 1f)
    }
}

/** The way back to the other app, always the last thing on a page. */
@Composable
fun ReturnButton(label: String, line: String, urgent: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val ground = if (urgent) Ground.YELLOW else Ground.INK
    val words = ground.colors.content
    val arrow = ground.colors.fill
    Row(
        modifier
            .fillMaxWidth()
            .stoneButton(DiveShape.Stone, onClick = onClick)
            .background(ground.colors.fill)
            .heightIn(min = 72.dp)
            .padding(start = 24.dp, top = 9.dp, end = 12.dp, bottom = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            DiveText(label, DiveType.StateWord, words)
            if (line.isNotEmpty()) DiveText(line, DiveType.Small, words)
        }
        androidx.compose.foundation.Canvas(Modifier.size(50.dp).background(words, CircleShape)) {
            val unit = size.minDimension / 44f
            fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
                drawLine(arrow, Offset(x1, y1) * unit, Offset(x2, y2) * unit, 5 * unit, StrokeCap.Round)
            line(13f, 22f, 30f, 22f)
            line(23f, 14.5f, 30.5f, 22f)
            line(23f, 29.5f, 30.5f, 22f)
        }
    }
}

/** A question that has to be answered before anything else happens. It rises from the bottom. */
@Composable
fun DiveSheet(title: String, onDismiss: () -> Unit, answers: @Composable ColumnScope.() -> Unit, facts: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(10.dp), Alignment.BottomCenter) {
            Column(
                Modifier
                    .arrives()
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .clip(DiveShape.Panel)
                    .background(DiveColor.White)
                    .semantics { paneTitle = title }
                    .padding(start = 14.dp, top = 26.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DiveText(title, DiveType.SheetTitle, DiveColor.Ink, Modifier.semantics { heading() })
                    facts()
                }
                answers()
            }
        }
    }
}

private const val MAX_LETTERS = 24
