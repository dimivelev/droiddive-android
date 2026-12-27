package dev.droiddive.android.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/* Ways to choose something on a page: one of several, a level, and on or off. */

class Choice<T>(val value: T, val label: String, val hint: String = "")

/** One of several. A soft shape slides to the chosen one. [on] is the color of the surface around it. */
@Composable
fun <T> Choices(options: List<Choice<T>>, chosen: T, on: Ground, onChoose: (T) -> Unit, modifier: Modifier = Modifier, columns: Int = 1) {
    val calm = LocalCalmMotion.current
    // Large letters need the whole width.
    val across = if (LocalDensity.current.fontScale > 1.3f && columns == 2) 1 else columns
    val places = remember { mutableStateMapOf<Int, Rect>() }
    val index = options.indexOfFirst { it.value == chosen }
    val blob = remember { Animatable(Rect.Zero, Rect.VectorConverter) }
    var settledOn by remember { mutableStateOf(-1) }
    val goal = places[index]
    LaunchedEffect(index, goal) {
        if (goal == null) return@LaunchedEffect
        val slides = !calm && settledOn != -1 && settledOn != index
        settledOn = index
        if (slides) blob.animateTo(goal, DiveMotion.move()) else blob.snapTo(goal)
    }
    val blobFill = when (on) {
        Ground.QUIET, Ground.WHITE -> DiveColor.Blue
        Ground.YELLOW -> DiveColor.Ink
        else -> DiveColor.White
    }
    val rest = if (on == Ground.QUIET || on == Ground.WHITE || on == Ground.YELLOW) ButtonLook.WHITE else ButtonLook.DEEP_BLUE
    val chosenWords = if (blobFill == DiveColor.White) DiveColor.Ink else DiveColor.White
    Column(modifier.selectableGroup(), Arrangement.spacedBy(6.dp)) {
        options.chunked(across).forEachIndexed { row, group ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(6.dp)) {
                group.forEachIndexed { column, option ->
                    val at = row * across + column
                    val isChosen = at == index
                    val words by animateColorAsState(if (isChosen) chosenWords else rest.words, if (calm) snap() else DiveMotion.move(), label = "choice")
                    val source = remember { MutableInteractionSource() }
                    val focused by source.collectIsFocusedAsState()
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            // The shape slides in from the place of the last choice, which may be in another row.
                            .then(if (isChosen) Modifier else Modifier.clip(DiveShape.Option).background(rest.fill))
                            .choicePlace(row, column) { places[at] = it }
                            .then(if (isChosen) Modifier.slidingShape({ blob.value }, { places[at] }, blobFill) else Modifier)
                            .then(if (focused) Modifier.border(7.dp, DiveColor.White, DiveShape.Option).border(4.dp, DiveColor.Ink, DiveShape.Option) else Modifier)
                            .clickable(source, indication = null) { onChoose(option.value) }
                            .semantics(mergeDescendants = true) {
                                role = Role.RadioButton
                                selected = isChosen
                            }
                            .heightIn(min = DiveSize.Option)
                            .padding(horizontal = if (across > 1) 8.dp else 18.dp, vertical = 9.dp),
                        Arrangement.Center,
                        if (across > 1) Alignment.CenterHorizontally else Alignment.Start,
                    ) {
                        DiveText(option.label, DiveType.Button.copy(textAlign = if (across > 1) TextAlign.Center else TextAlign.Start), words)
                        if (option.hint.isNotEmpty()) DiveText(option.hint, DiveType.Small, words, Modifier.padding(top = 2.dp))
                    }
                }
                repeat(across - group.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Reports the place inside the whole group, not only inside the row. */
private fun Modifier.choicePlace(row: Int, column: Int, report: (Rect) -> Unit): Modifier =
    onGloballyPositioned { place ->
        val inRow = place.boundsInParent()
        val rowTop = place.parentLayoutCoordinates?.boundsInParent()?.top ?: 0f
        report(Rect(Offset(inRow.left, rowTop + inRow.top), Size(place.size.width.toFloat(), place.size.height.toFloat())))
    }

private fun Modifier.slidingShape(shape: () -> Rect, own: () -> Rect?, fill: androidx.compose.ui.graphics.Color): Modifier =
    drawBehind {
        val here = own()
        val at = shape()
        val radius = CornerRadius(28.dp.toPx())
        if (here == null || at.width <= 0f) drawRoundRect(fill, cornerRadius = radius)
        else drawRoundRect(fill, Offset(at.left - here.left, at.top - here.top), Size(at.width.coerceAtLeast(1f), at.height.coerceAtLeast(1f)), radius)
    }

/** A level between [from] and [to], drawn as a pebble on a track. */
@Composable
fun LevelSlider(value: Int, from: Int, to: Int, label: String, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    val change by rememberUpdatedState(onChange)
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val thumb = with(LocalDensity.current) { 62.dp.toPx() }
    fun at(x: Float, width: Int) = (from + (to - from) * ((x - thumb / 2) / (width - thumb)).coerceIn(0f, 1f)).roundToInt()
    Canvas(
        modifier
            .fillMaxWidth()
            .height(52.dp)
            .then(if (focused) Modifier.border(4.dp, DiveColor.Ink, DiveShape.Pill) else Modifier)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), from.toFloat()..to.toFloat())
                setProgress { change(it.roundToInt().coerceIn(from, to)); true }
            }
            .onKeyEvent { event ->
                val step = when (event.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) change((value + step).coerceIn(from, to))
                true
            }
            .focusable(interactionSource = source)
            .pointerInput(from, to) { detectTapGestures { change(at(it.x, size.width)) } }
            .pointerInput(from, to) { detectHorizontalDragGestures { event, _ -> change(at(event.position.x, size.width)) } },
    ) {
        val x = thumb / 2 + (size.width - thumb) * (value - from) / (to - from)
        val track = 22.dp.toPx()
        val pebble = 46.dp.toPx()
        val top = (size.height - track) / 2
        drawRoundRect(DiveColor.White, Offset(0f, top), Size(size.width, track), CornerRadius(track / 2))
        drawRoundRect(DiveColor.Blue, Offset(0f, top), Size(x, track), CornerRadius(track / 2))
        drawRoundRect(DiveColor.Ink, Offset(x - thumb / 2, (size.height - pebble) / 2), Size(thumb, pebble), CornerRadius(pebble / 2))
    }
}

@Composable
fun SwitchRow(title: String, hint: String, on: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val calm = LocalCalmMotion.current
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val fill by animateColorAsState(if (on) DiveColor.Blue else DiveColor.SwitchOff, if (calm) snap() else DiveMotion.move(), label = "switch")
    val shift by animateDpAsState(if (on) 28.dp else 0.dp, if (calm) snap() else DiveMotion.arrive(), label = "pebble")
    Row(
        modifier
            .fillMaxWidth()
            .clip(DiveShape.Option)
            .then(if (focused) Modifier.border(4.dp, DiveColor.Ink, DiveShape.Option) else Modifier)
            .toggleable(on, source, indication = null, role = Role.Switch, onValueChange = onChange)
            .padding(8.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            DiveText(title, DiveType.Label, DiveColor.Ink)
            DiveText(hint, DiveType.Small.copy(fontWeight = FontWeight.Medium), DiveColor.Ink)
        }
        Box(Modifier.size(76.dp, 48.dp).background(fill, DiveShape.Pill).padding(6.dp), Alignment.CenterStart) {
            Box(Modifier.offset(x = shift).size(36.dp).background(DiveColor.White, CircleShape))
        }
    }
}
