package dev.droiddive.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.droiddive.android.overlay.VoiceAction
import dev.droiddive.android.overlay.voiceLook
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.runtime.TranscriptEntry
import dev.droiddive.android.runtime.TranscriptRole
import dev.droiddive.android.runtime.isActive
import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.ui.design.ButtonLook
import dev.droiddive.android.ui.design.DiveButton
import dev.droiddive.android.ui.design.DiveColor
import dev.droiddive.android.ui.design.DiveField
import dev.droiddive.android.ui.design.DiveMotion
import dev.droiddive.android.ui.design.DiveShape
import dev.droiddive.android.ui.design.DiveSheet
import dev.droiddive.android.ui.design.DiveSize
import dev.droiddive.android.ui.design.DiveSpace
import dev.droiddive.android.ui.design.DiveText
import dev.droiddive.android.ui.design.DiveType
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.LocalCalmMotion
import dev.droiddive.android.ui.design.ReturnButton
import dev.droiddive.android.ui.design.RisingWords
import dev.droiddive.android.ui.design.Signal
import dev.droiddive.android.ui.design.SignalView
import dev.droiddive.android.ui.design.arrives
import dev.droiddive.android.ui.design.colors
import dev.droiddive.android.ui.design.contentColorOn
import dev.droiddive.android.ui.design.flood
import dev.droiddive.android.ui.design.stoneButton
import kotlinx.coroutines.delay

/** Something that has to be set up before the first talk. */
data class SetupStep(val title: String, val why: String, val button: String, val onFix: () -> Unit)

class TalkActions(
    val onStart: () -> Unit,
    val onEnd: () -> Unit,
    val onToggleMute: () -> Unit,
    val onSend: (String) -> Unit,
    val onStartTask: () -> Unit,
    val onStopTask: () -> Unit,
    val onContinueTask: () -> Unit,
    val onAnswer: (requestId: String, text: String) -> Unit,
    /** Steps aside, so that the other app is in front. */
    val onLeave: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onDismissError: () -> Unit,
)

/**
 * DroidDive's own page: the start, the conversation, a task and everything that can go wrong. [state] decides what it
 * shows, see TalkLook.kt. The newest words and the buttons are at the bottom, near the thumb.
 */
@Composable
fun TalkScreen(
    state: AgentUiState,
    draft: String,
    onDraftChange: (String) -> Unit,
    /** Tasks go to a second AI, so Gemini will not see the screen. Known before a session starts. */
    taskModelReady: Boolean,
    setup: List<SetupStep>,
    /** Why the last thing that the user asked for did not happen. */
    notice: String?,
    actions: TalkActions,
    modifier: Modifier = Modifier,
) {
    val ground = pageGround(state)
    val active = state.phase.isSessionActive()
    var putAway by rememberSaveable { mutableStateOf<String?>(null) }
    var askEnd by remember { mutableStateOf(false) }
    val taskRuns = active && state.task.isActive()
    // Nothing is left to ask when the task ends by itself.
    LaunchedEffect(taskRuns) { if (!taskRuns) askEnd = false }
    if (askEnd && taskRuns) {
        EndSessionSheet(
            onEnd = {
                askEnd = false
                actions.onEnd()
            },
            onDismiss = { askEnd = false },
        )
    }
    Box(modifier.fillMaxSize().flood(ground), Alignment.TopCenter) {
        BoxWithConstraints(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).widthIn(max = 560.dp).fillMaxSize()) {
            // Measured without the keyboard: a layout that changes while the user types would lose the field.
            val tight = LocalConfiguration.current.screenHeightDp < 700 * LocalDensity.current.fontScale
            // The buttons scroll too, so that some of the page always stays.
            val footer = Modifier.heightIn(max = (maxHeight - 60.dp) * if (tight) 0.55f else 0.75f)
            Column(Modifier.fillMaxSize()) {
                Header(ground, active, { if (taskRuns) askEnd = true else actions.onEnd() }, actions.onOpenSettings)
                val turn = if (active) turnLook(state) else null
                when {
                    turn != null -> key(turn.question?.id, turn.title) { TurnPage(turn, state, notice, actions, tight) }
                    ground == Ground.RED || ground == Ground.INK -> FailPage(state, setup, notice, actions, footer, tight)
                    ground == Ground.BLUE -> StartPage(taskModelReady, setup, notice, onDraftChange, actions, footer)
                    else -> {
                        val task = state.task?.takeIf { it.taskId != putAway }
                        TalkPage(state, slipLook(task), task?.goal, draft, onDraftChange, setup, notice, { putAway = task?.taskId }, actions, footer)
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(ground: Ground, active: Boolean, onEnd: () -> Unit, onOpenSettings: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = DiveSpace.Space22, top = 12.dp, end = 12.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // With large letters there is room for one of the two, and the button matters more.
        val name = if (active && LocalDensity.current.fontScale > 1.3f) "" else "DroidDive"
        DiveText(name, DiveType.StateWord, contentColorOn(ground), Modifier.weight(1f, fill = false))
        val look =
            when (ground) {
                Ground.BLUE -> ButtonLook.DEEP_BLUE
                Ground.YELLOW, Ground.RED -> ButtonLook.WHITE
                Ground.INK -> ButtonLook.INK_RAISED
                else -> ButtonLook.QUIET
            }
        DiveButton(
            if (active) "End session" else "Settings",
            look,
            if (active) onEnd else onOpenSettings,
            minHeight = DiveSize.Touch,
            style = DiveType.ButtonBar,
        )
    }
}

/** The buttons under a page. */
@Composable
private fun Footer(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = DiveSpace.Space7),
        verticalArrangement = Arrangement.spacedBy(DiveSpace.Space7),
        content = content,
    )

/** The one button that never scrolls away, at the very bottom. */
@Composable
private fun Pinned(content: @Composable () -> Unit) = Box(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 12.dp)) { content() }

// ---- Start ----

private val SUGGESTIONS =
    listOf("Can an alarm skip the weekend?", "Set an alarm for half past six", "What does this button do?", "Turn on dark mode")

private val HERO = listOf(Signal.LISTENING, Signal.SPEAKING, Signal.RUNNING, Signal.DONE)

@Composable
private fun ColumnScope.StartPage(
    taskModelReady: Boolean,
    setup: List<SetupStep>,
    notice: String?,
    onDraftChange: (String) -> Unit,
    actions: TalkActions,
    footer: Modifier,
) {
    val white = DiveColor.White
    val chip = 158.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    val calm = LocalCalmMotion.current
    var at by remember { mutableIntStateOf(0) }
    LaunchedEffect(calm) {
        while (!calm) {
            delay(1_700)
            at = (at + 1) % HERO.size
        }
    }
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = DiveSpace.Space22, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        SignalView(HERO[at], ground = Ground.BLUE, size = DiveSize.SignalPage)
        DiveText("Say it. DroidDive answers, or does it for you.", DiveType.PageTitle, white, Modifier.arrives().semantics { heading() })
    }
    Footer(footer) {
        if (setup.isEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(DiveSpace.Space7)) {
                SUGGESTIONS.forEachIndexed { index, words ->
                    Box(
                        Modifier
                            .arrives(index)
                            .stoneButton(DiveShape.Option, label = "Start with these words") {
                                onDraftChange(words)
                                actions.onStart()
                            }
                            .background(DiveColor.DeepBlue)
                            .widthIn(min = chip, max = chip)
                            .heightIn(min = 84.dp)
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                    ) { DiveText(words, DiveType.Button, white) }
                }
            }
        }
        Notice(notice)
        SetupSteps(setup)
        DiveText(
            if (taskModelReady) {
                "Gemini will hear you, not see your screen. Android asks to share it, for tasks only."
            } else {
                "Gemini will hear you and see your screen. Android asks to share it."
            },
            DiveType.Small,
            white,
            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
    Pinned {
        DiveButton("Start talking", ButtonLook.WHITE, actions.onStart, Modifier.fillMaxWidth(), minHeight = DiveSize.Answer, style = DiveType.ButtonTall)
    }
}

@Composable
private fun SetupSteps(steps: List<SetupStep>) {
    steps.forEachIndexed { index, step ->
        Column(
            Modifier.arrives(index).fillMaxWidth().clip(DiveShape.Stone).background(DiveColor.Yellow).padding(11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.padding(horizontal = 11.dp)) {
                DiveText(step.title, DiveType.StateWord, DiveColor.Ink)
                DiveText(step.why, DiveType.Small, DiveColor.Ink)
            }
            DiveButton(step.button, ButtonLook.INK, step.onFix, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Notice(notice: String?) {
    if (notice == null) return
    DiveText(
        notice,
        DiveType.Body,
        DiveColor.Ink,
        Modifier
            .arrives()
            .fillMaxWidth()
            .clip(DiveShape.Option)
            .background(DiveColor.QuietFill)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 18.dp, vertical = 12.dp),
    )
}

// ---- Conversation ----

@Composable
private fun ColumnScope.TalkPage(
    state: AgentUiState,
    slip: SlipLook?,
    goal: String?,
    draft: String,
    onDraftChange: (String) -> Unit,
    setup: List<SetupStep>,
    notice: String?,
    onPutAway: () -> Unit,
    actions: TalkActions,
    footer: Modifier,
) {
    val active = state.phase.isSessionActive()
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    if (state.transcripts.isEmpty() && active) {
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = DiveSpace.Space22, vertical = 20.dp), Alignment.BottomStart) {
            val words =
                when {
                    state.phase == AgentPhase.CONNECTING && !state.voiceLost -> "Talk when the circle starts to breathe."
                    state.micMuted -> "Your mic is off. You can type."
                    else -> "Say what you need."
                }
            DiveText(words, DiveType.PageTitle, DiveColor.Ink)
        }
    } else {
        Transcript(state, Modifier.weight(1f))
    }
    Footer(footer) {
        ArrivingStone(slip) { look ->
            TaskStone(look, goal.orEmpty(), short = typing) {
                if (look.button == SlipButton.STOP_TASK) actions.onStopTask() else onPutAway()
            }
        }
        VoiceStone(state, actions)
        if (active) {
            Notice(notice)
            if (state.phase != AgentPhase.CONNECTING || state.voiceLost) Composer(state, draft, onDraftChange, actions)
            if (!typing) slip?.back?.takeIf { !it.urgent }?.let { ReturnButton(it.label, it.line, false, actions.onLeave, Modifier.arrives(1)) }
        } else {
            DiveText(
                "DroidDive does not save these words. They go when you start again.",
                DiveType.Small,
                DiveColor.QuietText,
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            Notice(notice)
            SetupSteps(setup)
        }
    }
    val back = slip?.back?.takeIf { it.urgent && !typing }
    when {
        !active ->
            Pinned {
                DiveButton("Start talking", ButtonLook.BLUE, actions.onStart, Modifier.fillMaxWidth(), minHeight = DiveSize.Answer, style = DiveType.ButtonTall)
            }
        // A task cannot go on until the user leaves, so the way back never scrolls away.
        back != null -> Pinned { ReturnButton(back.label, back.line, true, actions.onLeave, Modifier.arrives(1)) }
    }
}

/** Shows [look] and, while it leaves, what it was. */
@Composable
private fun ArrivingStone(look: SlipLook?, content: @Composable (SlipLook) -> Unit) {
    val calm = LocalCalmMotion.current
    var last by remember { mutableStateOf(look) }
    if (look != null) last = look
    val corner = TransformOrigin(0.2f, 1f)
    AnimatedVisibility(
        look != null,
        enter =
            if (calm) {
                fadeIn(snap())
            } else {
                scaleIn(DiveMotion.arrive(), 0.7f, corner) + fadeIn() + expandVertically(DiveMotion.move())
            },
        exit =
            if (calm) {
                fadeOut(snap())
            } else {
                val leave = DiveMotion.LEAVE_MS
                scaleOut(tween(leave), 0.7f, corner) + fadeOut(tween(leave)) + shrinkVertically(tween(leave))
            },
    ) { last?.let { content(it) } }
}

@Composable
private fun Transcript(state: AgentUiState, modifier: Modifier) {
    val list = rememberLazyListState()
    val entries = state.transcripts
    val newest = entries.lastOrNull()
    val lastWords = entries.lastOrNull { it.role == TranscriptRole.USER || it.role == TranscriptRole.AGENT }
    // It starts at the bottom and follows the newest words, unless the user has scrolled up to read.
    LaunchedEffect(newest?.id) {
        if (newest?.role == TranscriptRole.USER || list.firstVisibleItemIndex <= 1) list.scrollToItem(0)
    }
    LazyColumn(modifier.fillMaxWidth(), list, reverseLayout = true, verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.Bottom)) {
        items(entries.asReversed(), key = { it.id }) { entry ->
            Words(entry, large = entry.id == lastWords?.id, spoken = isSpokenNow(state, entry))
        }
    }
}

@Composable
private fun Words(entry: TranscriptEntry, large: Boolean, spoken: Boolean) {
    val calm = LocalCalmMotion.current
    val moving = Modifier.arrives().then(if (calm) Modifier else Modifier.animateContentSize(DiveMotion.move()))
    if (entry.role == TranscriptRole.SYSTEM || entry.role == TranscriptRole.TOOL) {
        DiveText(
            entry.text.trim(),
            DiveType.Body,
            DiveColor.Ink,
            moving.padding(10.dp, 6.dp).fillMaxWidth().clip(DiveShape.Inner).background(DiveColor.QuietFill).padding(18.dp, 12.dp),
        )
        return
    }
    val you = entry.role == TranscriptRole.USER
    val ground = if (spoken) Ground.BLUE else Ground.WHITE
    Column(
        moving
            .padding(horizontal = 8.dp)
            .fillMaxWidth()
            .clip(DiveShape.Option)
            .flood(ground)
            .padding(horizontal = 14.dp, vertical = if (spoken) 14.dp else 7.dp),
    ) {
        val name = if (you) DiveColor.QuietText else DiveColor.Blue
        DiveText(if (you) "You" else "DroidDive", DiveType.Small, if (spoken) DiveColor.White else name)
        DiveText(entry.text.trim(), if (large) DiveType.LastWords else DiveType.Body, contentColorOn(ground))
    }
}

/** The floating bar, built into the page: the same signal, words and button. */
@Composable
private fun VoiceStone(state: AgentUiState, actions: TalkActions) {
    val look = voiceLook(state)
    val button: (@Composable () -> Unit)? =
        when (look.action) {
            // The page has its own large button for it.
            VoiceAction.START -> null
            VoiceAction.CANCEL -> ({ DiveButton(look.button, ButtonLook.DEEP_BLUE, actions.onEnd, style = DiveType.ButtonBar) })
            VoiceAction.MUTE -> ({ DiveButton(look.button, ButtonLook.DEEP_BLUE, actions.onToggleMute, style = DiveType.ButtonBar) })
            VoiceAction.UNMUTE, VoiceAction.INTERRUPT ->
                ({ DiveButton(look.button, ButtonLook.WHITE, actions.onToggleMute, style = DiveType.ButtonBar) })
        }
    val line = if (state.phase == AgentPhase.IDLE) "Nobody is listening" else voiceLine(state)
    StoneRow(look.signal, null, look.word, line, button)
}

@Composable
private fun StoneRow(
    signal: Signal,
    above: String?,
    word: String,
    line: String?,
    button: (@Composable () -> Unit)? = null,
    more: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val color = contentColorOn(signal.ground)
    val calm = LocalCalmMotion.current
    // Large letters need the whole width, so the button goes below them.
    val large = LocalDensity.current.fontScale > 1.3f
    Column(
        Modifier
            .fillMaxWidth()
            .clip(DiveShape.Stone)
            .flood(signal.ground)
            .then(if (calm) Modifier else Modifier.animateContentSize(DiveMotion.move())),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = DiveSize.Row).padding(start = 16.dp, top = 8.dp, end = 11.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SignalView(signal, size = DiveSize.SignalApp)
            Column(Modifier.weight(1f)) {
                if (!above.isNullOrEmpty()) DiveText(above, DiveType.Small, color)
                RisingWords(word, DiveType.StateWord, color, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (!line.isNullOrEmpty()) DiveText(line, DiveType.Small, color)
            }
            if (!large) button?.invoke()
        }
        if (large && button != null) Box(Modifier.padding(start = 11.dp, end = 11.dp, bottom = 11.dp)) { button() }
        more?.invoke(this)
    }
}

/** [short] leaves out the explanation, so that there is room for the keyboard. The button always stays. */
@Composable
private fun TaskStone(look: SlipLook, goal: String, short: Boolean, onButton: () -> Unit) =
    StoneRow(look.signal, goal.takeIf { !short && LocalDensity.current.fontScale <= 1.3f }, look.word, null) {
        val color = contentColorOn(look.signal.ground)
        Column(Modifier.padding(start = 11.dp, end = 11.dp, bottom = 11.dp), Arrangement.spacedBy(10.dp)) {
            if (!short) DiveText(look.line, DiveType.Body, color, Modifier.padding(horizontal = 9.dp))
            when (look.button) {
                SlipButton.STOP_TASK -> DiveButton("Stop task", ButtonLook.STOP, onButton, Modifier.fillMaxWidth())
                SlipButton.PUT_AWAY -> {
                    val fill =
                        when (look.signal.ground) {
                            Ground.YELLOW -> ButtonLook.INK
                            Ground.RED -> ButtonLook.WHITE
                            else -> ButtonLook.DEEP_BLUE
                        }
                    DiveButton("Put away", fill, onButton, Modifier.fillMaxWidth())
                }
                null -> Unit
            }
        }
    }

/** One box for asking and for handing over a task. The two buttons decide which it is. */
@Composable
private fun Composer(state: AgentUiState, draft: String, onDraftChange: (String) -> Unit, actions: TalkActions) {
    Column(
        Modifier.fillMaxWidth().clip(DiveShape.Box).background(DiveColor.QuietFill).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val label = composerLabel(state)
        DiveText(label, DiveType.Small, DiveColor.QuietText, Modifier.padding(horizontal = 8.dp))
        DiveField(draft, onDraftChange, label)
        if (draft.isBlank()) return@Column
        val send: @Composable (Modifier) -> Unit = { at ->
            DiveButton(
                "Send",
                ButtonLook.WHITE,
                {
                    actions.onSend(draft.trim())
                    onDraftChange("")
                },
                at,
                // The words wait in the box until voice is back.
                enabled = !state.voiceLost,
            )
        }
        val doIt: @Composable (Modifier) -> Unit = { at -> DiveButton("Do it for me", ButtonLook.BLUE, actions.onStartTask, at) }
        when {
            state.task.isActive() -> send(Modifier.fillMaxWidth())
            LocalDensity.current.fontScale > 1.3f -> {
                send(Modifier.fillMaxWidth())
                doIt(Modifier.fillMaxWidth())
            }
            else ->
                Row(Modifier.arrives(), Arrangement.spacedBy(DiveSpace.Space7)) {
                    send(Modifier.weight(1f))
                    doIt(Modifier.weight(1.7f))
                }
        }
    }
}

// ---- A task that needs the user ----

@Composable
private fun ColumnScope.TurnPage(look: TurnLook, state: AgentUiState, notice: String?, actions: TalkActions, tight: Boolean) {
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val ground = look.signal.ground
    val color = ground.colors.content
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, top = 8.dp, end = 22.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!typing) SignalView(look.signal, size = if (tight) DiveSize.SignalApp else DiveSize.SignalPage)
        if (!typing && !look.goal.isNullOrEmpty()) DiveText(look.goal, DiveType.Body, color, Modifier.arrives(1))
        look.source?.let { DiveText(it, DiveType.Small, color, Modifier.arrives(1)) }
        DiveText(
            look.title,
            if (typing || tight) DiveType.LastWords else DiveType.PageTitle,
            color,
            Modifier.arrives().semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
        )
        if (look.facts.isNotEmpty()) {
            Column(
                Modifier.arrives(2).fillMaxWidth().clip(DiveShape.Inner).background(DiveColor.White).padding(18.dp, 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for ((name, value) in look.facts) {
                    Column(Modifier.semantics(mergeDescendants = true) {}) {
                        DiveText(name, DiveType.Small, DiveColor.QuietText)
                        DiveText(value, DiveType.Fact, DiveColor.Ink)
                    }
                }
            }
        }
        if (look.line.isNotEmpty()) DiveText(look.line, DiveType.Body, color, Modifier.arrives(3))
        // Where there is little room, only the way out stays in place, and the rest scrolls with the question.
        if (tight) {
            Column(Modifier.layoutWider(12.dp), Arrangement.spacedBy(DiveSpace.Space7)) { TurnParts(look, state, notice, typing, actions) }
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(start = 10.dp, top = 8.dp, end = 10.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(DiveSpace.Space7),
    ) {
        if (!tight) TurnParts(look, state, notice, typing, actions)
        if (look.canStop) {
            DiveButton("Stop task", if (ground == Ground.YELLOW) ButtonLook.RED else ButtonLook.STOP, actions.onStopTask, Modifier.fillMaxWidth())
        }
        look.back?.let {
            // The second line repeats what the page says.
            ReturnButton(it.label, if (tight) "" else it.line, it.urgent, if (it.continues) actions.onContinueTask else actions.onLeave)
        }
    }
}

@Composable
private fun TurnParts(look: TurnLook, state: AgentUiState, notice: String?, typing: Boolean, actions: TalkActions) {
    if (!typing) VoiceStone(state, actions)
    Notice(notice)
    look.question?.let { AnswerPanel(it, state, actions) }
}

/** Takes [side] more on both sides than the padding of the page allows. */
private fun Modifier.layoutWider(side: Dp): Modifier =
    layout { measurable, constraints ->
        val extra = side.roundToPx() * 2
        val placeable = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + extra, maxWidth = constraints.maxWidth + extra))
        layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
    }

@Composable
private fun AnswerPanel(request: PendingRequest, state: AgentUiState, actions: TalkActions) {
    var answer by rememberSaveable(request.id) { mutableStateOf("") }
    var now by remember { mutableLongStateOf(System.nanoTime() / 1_000_000) }
    LaunchedEffect(request.id) {
        while (true) {
            delay(1_000)
            now = System.nanoTime() / 1_000_000
        }
    }
    Column(
        Modifier.fillMaxWidth().clip(DiveShape.Box).background(DiveColor.White).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val aloud = !state.voiceLost && !state.micMuted
        val label = "Your answer${if (aloud) ", or say it out loud" else ""}. No passwords or codes."
        val inset = Modifier.padding(horizontal = 8.dp)
        DiveText(label, DiveType.Small, DiveColor.QuietText, inset)
        DiveField(answer, { answer = it }, label, fill = DiveColor.QuietFill, minLines = 2)
        DiveText(timeLeft(request.answerByMs, now), DiveType.Small, DiveColor.QuietText, inset)
        DiveButton("Answer and go back", ButtonLook.INK, { actions.onAnswer(request.id, answer) }, Modifier.fillMaxWidth(), enabled = answer.isNotBlank())
    }
}

// ---- When talking fails ----

@Composable
private fun ColumnScope.FailPage(state: AgentUiState, setup: List<SetupStep>, notice: String?, actions: TalkActions, footer: Modifier, tight: Boolean) {
    val look = failLook(state.lastError)
    val color = look.signal.ground.colors.content
    val quiet = if (look.signal.ground == Ground.RED) ButtonLook.RED_DEEP else ButtonLook.INK_RAISED
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, top = 8.dp, end = 22.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SignalView(look.signal, size = if (tight) DiveSize.SignalApp else DiveSize.SignalPage)
        DiveText(
            look.title,
            if (tight) DiveType.LastWords else DiveType.PageTitle,
            color,
            Modifier.arrives().semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
        )
        DiveText(look.line, DiveType.Body, color, Modifier.arrives(1))
    }
    Footer(footer) {
        Notice(notice)
        SetupSteps(setup)
        if (look.fixInSettings) {
            DiveButton("Open settings", ButtonLook.WHITE, actions.onOpenSettings, Modifier.fillMaxWidth(), minHeight = DiveSize.Answer, style = DiveType.ButtonTall)
            DiveButton("Start again", quiet, actions.onStart, Modifier.fillMaxWidth())
        } else {
            DiveButton("Start again", ButtonLook.WHITE, actions.onStart, Modifier.fillMaxWidth(), minHeight = DiveSize.Answer, style = DiveType.ButtonTall)
        }
        // The conversation is still there, on the page behind this one.
        DiveButton(if (state.transcripts.isEmpty()) "Close" else "Read the conversation", quiet, actions.onDismissError, Modifier.fillMaxWidth())
    }
}

// ---- Sheets ----

/** Asked before the first task and whenever the address or model changed. */
@Composable
fun TaskConsentSheet(title: String, text: String, onAgree: () -> Unit, onDismiss: () -> Unit) =
    DiveSheet(
        title,
        onDismiss,
        answers = {
            DiveButton("Agree and start", ButtonLook.BLUE, onAgree, Modifier.fillMaxWidth())
            DiveButton("Not now", ButtonLook.QUIET, onDismiss, Modifier.fillMaxWidth())
        },
    ) { DiveText(text, DiveType.Body, DiveColor.Ink) }

/** Ending the session also stops the task, so it asks once. */
@Composable
internal fun EndSessionSheet(onEnd: () -> Unit, onDismiss: () -> Unit) =
    DiveSheet(
        "End session and stop the task?",
        onDismiss,
        answers = {
            DiveButton("End and stop", ButtonLook.RED, onEnd, Modifier.fillMaxWidth())
            DiveButton("Keep going", ButtonLook.QUIET, onDismiss, Modifier.fillMaxWidth())
        },
    ) { DiveText("The task can’t go on by itself. What it has already done stays done.", DiveType.Body, DiveColor.Ink) }

/** The user asked for a task, but there is no second AI yet. The words stay in the box. */
@Composable
fun NeedsTaskModelSheet(onSetUp: () -> Unit, onDismiss: () -> Unit) =
    DiveSheet(
        "Tasks need a second AI service",
        onDismiss,
        answers = {
            DiveButton("Set it up", ButtonLook.BLUE, onSetUp, Modifier.fillMaxWidth())
            DiveButton("Not now", ButtonLook.QUIET, onDismiss, Modifier.fillMaxWidth())
        },
    ) {
        DiveText(
            "Gemini does the talking. Tapping and typing for you takes another service, with its own key. Your words stay in the box while you set it up.",
            DiveType.Body,
            DiveColor.Ink,
        )
    }
