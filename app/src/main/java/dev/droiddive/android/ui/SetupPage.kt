package dev.droiddive.android.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.droiddive.android.ui.design.ButtonLook
import dev.droiddive.android.ui.design.DiveButton
import dev.droiddive.android.ui.design.DiveColor
import dev.droiddive.android.ui.design.DiveMotion
import dev.droiddive.android.ui.design.DiveShape
import dev.droiddive.android.ui.design.DiveSize
import dev.droiddive.android.ui.design.DiveSpace
import dev.droiddive.android.ui.design.DiveText
import dev.droiddive.android.ui.design.DiveType
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.LocalCalmMotion
import dev.droiddive.android.ui.design.SignalView
import dev.droiddive.android.ui.design.arrives
import dev.droiddive.android.ui.design.colors
import dev.droiddive.android.ui.design.contentColorOn
import dev.droiddive.android.ui.design.flood
import dev.droiddive.android.ui.design.stoneButton
import kotlin.math.abs
import kotlin.math.min

/**
 * The first run, and later the way back when something it needs was switched off. The sentence is at once the
 * progress, the checklist and the way to each step. [setupPanel] decides what the step under it says.
 */
@Composable
fun SetupPage(
    state: SetupState,
    facts: SetupFacts,
    /** Something that went wrong and that no step explains. */
    notice: String?,
    onAct: (SetupAct) -> Unit,
    onBlank: (Blank) -> Unit,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val panel = setupPanel(state, facts)
    val flight = remember { Flight() }
    BoxWithConstraints(
        modifier.fillMaxSize().background(DiveColor.White).onGloballyPositioned { flight.page = it },
        Alignment.TopCenter,
    ) {
        val wide = maxWidth >= 720.dp && maxHeight < 560.dp
        val inside = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
        if (wide) {
            Row(inside.fillMaxSize().widthIn(max = 1000.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) { Sentences(state, facts, flight, onBlank) }
                val scroll = rememberScrollState()
                LaunchedEffect(panel.title) { scroll.scrollTo(0) }
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(scroll), Arrangement.Bottom) {
                    Step(state, panel, notice, flight, onAct, onPick)
                }
            }
        } else {
            val scroll = rememberScrollState()
            var top by remember { mutableIntStateOf(0) }
            val calm = LocalCalmMotion.current
            val peek = with(LocalDensity.current) { 70.dp.roundToPx() }
            // With large letters the step comes first, and the sentence scrolls away.
            LaunchedEffect(panel.title, scroll.maxValue) {
                if (state.stage == SetupStage.INTRO) return@LaunchedEffect
                withFrameNanos { }
                val to = min(scroll.maxValue, (top - peek).coerceAtLeast(0))
                if (calm) scroll.scrollTo(to) else scroll.animateScrollTo(to, DiveMotion.move())
            }
            val room = maxHeight
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxSize().verticalScroll(scroll).then(inside).heightIn(min = room - 80.dp),
                Arrangement.SpaceBetween,
            ) {
                Column { Sentences(state, facts, flight, onBlank) }
                Box(Modifier.onGloballyPositioned { top = (it.parentLayoutCoordinates?.localPositionOf(it, Offset.Zero)?.y ?: 0f).toInt() }) {
                    Step(state, panel, notice, flight, onAct, onPick)
                }
            }
        }
        FlyingStones(flight)
    }
}

// ---- The sentence ----

/** A part of the sentence: words, or a blank with the sign that follows it. */
private class Piece(val words: String = "", val blank: Blank? = null, val after: String = "")

private val SENTENCE =
    listOf(
        Piece("DroidDive thinks with"),
        Piece(blank = Blank.KEY, after = ","),
        Piece("hears me through"),
        Piece(blank = Blank.MIC, after = ","),
        Piece("taps for me with"),
        Piece(blank = Blank.ACCESSIBILITY),
        Piece("and points things out"),
        Piece(blank = Blank.OVERLAY, after = "."),
    )

private const val SPOKEN = "DroidDive thinks with my Gemini key, hears me through the microphone, taps for me with accessibility and points things out over my apps."

@Composable
private fun Sentences(state: SetupState, facts: SetupFacts, flight: Flight, onBlank: (Blank) -> Unit) {
    val large = LocalDensity.current.fontScale > 1.3f
    // At twice the size, the longest blank would not fit into the line.
    val words = DiveType.Sentence.copy(lineHeight = 1.46.em).let { if (large) it.copy(fontSize = 22.sp) else it }
    Flow(Modifier.padding(start = DiveSpace.Space22, top = 30.dp, end = DiveSpace.Space22, bottom = 12.dp).semantics { contentDescription = SPOKEN }) {
        var order = 0
        SENTENCE.forEach { piece ->
            if (piece.blank == null) {
                piece.words.split(' ').forEach { word -> DiveText(word, words, DiveColor.Ink, Modifier.arrives(order++).asHighAsABlank().clearAndSetSemantics { }) }
            } else {
                val blank = piece.blank
                val ground = blankGround(blank, state, facts)
                Row(Modifier.arrives(order++), verticalAlignment = Alignment.CenterVertically) {
                    BlankButton(
                        blank.words,
                        if (blank in facts.filled) "filled in" else "not filled in",
                        ground,
                        filled = blank in facts.filled,
                        words,
                        flight,
                    ) { onBlank(blank) }
                    if (piece.after.isNotEmpty()) DiveText(piece.after, words, DiveColor.Ink, Modifier.clearAndSetSemantics { })
                }
            }
        }
    }
    val screen = screenGround(state, facts) ?: return
    Flow(
        Modifier
            .arrives(3)
            .padding(start = DiveSpace.Space22, end = DiveSpace.Space22, bottom = 14.dp)
            .clearAndSetSemantics { contentDescription = "This time, it sees my screen. Android asks every time." },
    ) {
        listOf("This", "time,", "it", "sees").forEach { DiveText(it, words, DiveColor.Ink, Modifier.asHighAsABlank()) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            BlankLook("my screen", screen, words)
            DiveText(".", words, DiveColor.Ink)
        }
    }
}

/** So that lines with and without blanks are equally far apart. */
private fun Modifier.asHighAsABlank() = heightIn(min = DiveSize.Touch).wrapContentHeight(Alignment.CenterVertically)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Flow(modifier: Modifier, content: @Composable () -> Unit) =
    FlowRow(modifier, Arrangement.spacedBy(DiveSpace.Space7), itemVerticalAlignment = Alignment.CenterVertically) { content() }

@Composable
private fun BlankLook(words: String, ground: Ground, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier) =
    DiveText(
        words,
        DiveType.StateWord.copy(fontSize = style.fontSize, lineHeight = 1.18.em),
        contentColorOn(ground),
        modifier.clip(DiveShape.Pill).flood(ground).padding(horizontal = 13.dp, vertical = 4.dp),
    )

@Composable
private fun BlankButton(
    words: String,
    status: String,
    ground: Ground,
    filled: Boolean,
    style: androidx.compose.ui.text.TextStyle,
    flight: Flight,
    onClick: () -> Unit,
) {
    val calm = LocalCalmMotion.current
    var shown by remember { mutableStateOf(ground) }
    var wasFilled by remember { mutableStateOf(filled) }
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val scale = remember { Animatable(1f) }
    LaunchedEffect(ground, filled) {
        val lands = filled && !wasFilled && !calm
        wasFilled = filled
        // A blank is filled by a stone that flies over from the step.
        if (lands) flight.fly(place)
        val changed = shown != ground
        shown = ground
        if (changed && !calm) {
            scale.snapTo(if (lands) 0.86f else 0.9f)
            scale.animateTo(1f, DiveMotion.arrive())
        }
    }
    // The touch area is higher than the blank, which must stay as low as its line.
    Box(
        Modifier
            .onGloballyPositioned { place = it }
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .stoneButton(DiveShape.Pill, onClick = onClick)
            .defaultMinSize(minHeight = DiveSize.Touch)
            .semantics(mergeDescendants = true) { contentDescription = "$words, $status" },
        Alignment.Center,
    ) { BlankLook(words, shown, style, Modifier.clearAndSetSemantics { }) }
}

// ---- The step ----

@Composable
private fun Step(state: SetupState, panel: SetupPanel, notice: String?, flight: Flight, onAct: (SetupAct) -> Unit, onPick: (Int) -> Unit) {
    val ground = panel.signal.ground
    val words = contentColorOn(ground)
    val calm = LocalCalmMotion.current
    Column(
        Modifier
            .padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 8.dp)
            .fillMaxWidth()
            .clip(DiveShape.Panel)
            .flood(ground)
            .then(if (calm) Modifier else Modifier.animateContentSize(DiveMotion.move()))
            .padding(start = 18.dp, top = 16.dp, end = 18.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.heightIn(min = 64.dp),
            horizontalArrangement = Arrangement.spacedBy(DiveSpace.Space14),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SignalView(panel.signal, Modifier.onGloballyPositioned { flight.from = it }, size = DiveSize.SignalBar)
            DiveText(
                panel.title,
                DiveType.Question,
                words,
                Modifier.weight(1f).semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        val body = DiveType.Body.copy(fontSize = 18.sp, lineHeight = 1.34.em)
        key(state.stage, state.focus, state.issue) {
            if (notice != null) {
                DiveText(
                    notice,
                    DiveType.Body,
                    DiveColor.Ink,
                    Modifier
                        .fillMaxWidth()
                        .clip(DiveShape.Inner)
                        .background(DiveColor.White)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                )
            }
            panel.lines.forEachIndexed { index, line -> DiveText(line, body, words, Modifier.arrives(index).padding(horizontal = 6.dp)) }
            if (panel.steps.isNotEmpty()) {
                Column(Modifier.arrives(panel.lines.size).padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(DiveSpace.Space7)) {
                    panel.steps.forEachIndexed { index, step -> NumberedStep(index + 1, step, ground) }
                }
            }
            if (panel.picks) {
                Column(verticalArrangement = Arrangement.spacedBy(DiveSpace.Space7)) {
                    FIRST_REQUESTS.forEachIndexed { index, request -> Pick("“$request”", state.pick == index) { onPick(index) } }
                }
            }
            panel.buttons.forEachIndexed { index, button ->
                StepButton(button, ground, Modifier.arrives(panel.lines.size + 1 + index)) { onAct(button.act) }
            }
        }
    }
}

@Composable
private fun NumberedStep(number: Int, step: String, ground: Ground) {
    val colors = ground.colors
    val style = DiveType.Body.copy(fontSize = 18.sp, lineHeight = 1.3.em, fontWeight = FontWeight.Bold)
    val circle = 26.dp * LocalDensity.current.fontScale
    Row(Modifier.semantics(mergeDescendants = true) { }, Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(circle).background(colors.content, CircleShape), Alignment.Center) {
            DiveText("$number", DiveType.StateWord.copy(fontSize = 17.sp), colors.fill)
        }
        DiveText(step, style, colors.content, Modifier.weight(1f).align(Alignment.CenterVertically))
    }
}

@Composable
private fun Pick(words: String, chosen: Boolean, onClick: () -> Unit) =
    Box(
        Modifier
            .fillMaxWidth()
            .stoneButton(DiveShape.Pill, onClick = onClick)
            .background(if (chosen) DiveColor.Blue else DiveColor.White)
            .semantics {
                role = Role.RadioButton
                selected = chosen
            }
            .heightIn(min = 50.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        Alignment.CenterStart,
    ) {
        DiveText(
            words,
            DiveType.Body.copy(fontSize = 18.sp, lineHeight = 1.2.em, fontWeight = if (chosen) FontWeight.Bold else FontWeight.SemiBold),
            if (chosen) DiveColor.White else DiveColor.Ink,
        )
    }

@Composable
private fun StepButton(button: SetupButton, ground: Ground, modifier: Modifier, onClick: () -> Unit) {
    if (button.rank == ButtonRank.QUIET) {
        Box(modifier.fillMaxWidth(), Alignment.Center) {
            Box(Modifier.stoneButton(DiveShape.Pill, onClick = onClick).heightIn(min = DiveSize.Touch).padding(horizontal = 18.dp), Alignment.Center) {
                DiveText(button.label, DiveType.Button.copy(fontSize = 18.sp), ground.colors.content)
            }
        }
        return
    }
    val main = button.rank == ButtonRank.MAIN
    val look =
        when (ground) {
            Ground.YELLOW -> if (main) ButtonLook.INK else ButtonLook.WHITE
            Ground.RED -> if (main) ButtonLook.WHITE else ButtonLook.RED_DEEP
            Ground.INK -> if (main) ButtonLook.WHITE else ButtonLook.INK_RAISED
            else -> if (main) ButtonLook.WHITE else ButtonLook.DEEP_BLUE
        }
    DiveButton(button.label, look, onClick, modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
}

// ---- The stone that fills a blank ----

/** Where stones fly from, and the ones in the air. */
private class Flight {
    var page: LayoutCoordinates? = null
    var from: LayoutCoordinates? = null
    val inAir = mutableStateMapOf<Int, Triple<Offset, Offset, Animatable<Float, *>>>()
    private var count = 0

    /** Returns when the stone has landed in the middle of [target]. */
    suspend fun fly(target: LayoutCoordinates?) {
        val a = middle(from) ?: return
        val b = middle(target) ?: return
        val at = Animatable(0f)
        val id = count++
        inAir[id] = Triple(a, b, at)
        try {
            at.animateTo(1f, tween(550, easing = FastOutSlowInEasing))
        } finally {
            inAir.remove(id)
        }
    }

    private fun middle(place: LayoutCoordinates?): Offset? {
        val page = page?.takeIf { it.isAttached } ?: return null
        if (place == null || !place.isAttached) return null
        return page.localPositionOf(place, Offset(place.size.width / 2f, place.size.height / 2f))
    }
}

@Composable
private fun FlyingStones(flight: Flight) {
    if (flight.inAir.isEmpty()) return
    Canvas(Modifier.fillMaxSize()) {
        flight.inAir.values.forEach { (a, b, progress) ->
            val t = progress.value
            val u = 1 - t
            val bend = Offset((a.x + b.x) / 2 + (b.y - a.y) * 0.2f, min(a.y, b.y) + abs(a.y - b.y) * 0.35f - 50.dp.toPx())
            val at = a * (u * u) + bend * (2 * u * t) + b * (t * t)
            val radius = 15.dp.toPx() * min(1f, t * 4)
            drawCircle(DiveColor.White, radius + 3.dp.toPx(), at)
            drawCircle(DiveColor.Blue, radius, at)
        }
    }
}
