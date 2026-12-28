package dev.droiddive.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.droiddive.android.BuildConfig
import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.data.AskFirst
import dev.droiddive.android.data.SettingsValidation
import dev.droiddive.android.ui.design.ButtonLook
import dev.droiddive.android.ui.design.Choice
import dev.droiddive.android.ui.design.Choices
import dev.droiddive.android.ui.design.DiveButton
import dev.droiddive.android.ui.design.DiveColor
import dev.droiddive.android.ui.design.DiveField
import dev.droiddive.android.ui.design.DiveMotion
import dev.droiddive.android.ui.design.DiveShape
import dev.droiddive.android.ui.design.DiveSize
import dev.droiddive.android.ui.design.DiveText
import dev.droiddive.android.ui.design.DiveType
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.LevelSlider
import dev.droiddive.android.ui.design.LocalCalmMotion
import dev.droiddive.android.ui.design.Signal
import dev.droiddive.android.ui.design.SignalView
import dev.droiddive.android.ui.design.SpringCurve
import dev.droiddive.android.ui.design.SwitchRow
import dev.droiddive.android.ui.design.arrives
import dev.droiddive.android.ui.design.colors
import dev.droiddive.android.ui.design.contentColorOn
import dev.droiddive.android.ui.design.flood
import dev.droiddive.android.ui.design.stoneButton
import dev.droiddive.android.worker.model.EndpointCheck
import dev.droiddive.android.worker.model.EndpointForm
import dev.droiddive.android.worker.model.EndpointPreset
import dev.droiddive.android.worker.model.ThinkingControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class SettingsActions(
    /** Every change is kept at once. */
    val onChange: (AppSettings) -> Unit,
    /** False if the phone could not keep the key. */
    val onSaveKey: suspend (String) -> Boolean,
    val onRemoveKey: () -> Unit,
    val onGetKey: () -> Unit,
    val onClose: () -> Unit,
)

/** The settings read as sentences. A tap on a line opens it, and the stones at the top act out the choice. */
@Composable
fun SettingsPages(
    settings: AppSettings,
    hasGeminiKey: Boolean,
    tasks: TaskAiState,
    /** Something that went wrong and belongs to no line. */
    notice: String?,
    actions: SettingsActions,
    start: SettingsPlace = SettingsPlace.HOME,
    startLine: SettingsLine? = null,
) {
    var place by rememberSaveable { mutableStateOf(start) }
    var cameFrom by rememberSaveable { mutableStateOf(SettingsPlace.HOME) }
    var line by rememberSaveable { mutableStateOf(startLine) }
    val scope = rememberCoroutineScope()
    val calm = LocalCalmMotion.current
    val homeScroll = rememberScrollState()
    val pour = remember { Pour() }
    val back = if (place == SettingsPlace.TUNE && cameFrom == SettingsPlace.TASKS) SettingsPlace.TASKS else SettingsPlace.HOME

    fun go(to: SettingsPlace) {
        if (pour.covering) return
        scope.launch {
            pour.over(calm) {
                cameFrom = place
                place = to
            }
        }
    }

    fun leave() {
        if (place == SettingsPlace.HOME) actions.onClose() else go(back)
    }
    BackHandler { leave() }
    Box(
        Modifier
            .fillMaxSize()
            .background(DiveColor.White)
            .onGloballyPositioned { pour.page = it }
            .pointerInput(pour) {
                awaitEachGesture { pour.pressed = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).position }
            },
    ) {
        key(place) {
            val scroll = if (place == SettingsPlace.HOME) homeScroll else rememberScrollState()
            when (place) {
                SettingsPlace.HOME -> Home(settings, hasGeminiKey, tasks.saved, line, { line = it }, actions.onChange, scroll, pour, ::leave, ::go)
                SettingsPlace.GEMINI -> Gemini(hasGeminiKey, notice, scope, actions, scroll, pour, ::leave)
                SettingsPlace.TASKS -> Tasks(tasks, scope, scroll, pour, ::leave, ::go)
                SettingsPlace.TUNE -> Tune(settings, tasks, if (back == SettingsPlace.TASKS) "Task AI" else "Settings", actions.onChange, scroll, pour, ::leave, ::go)
                SettingsPlace.INFO -> Info(tasks.saved, scroll, pour, ::leave, ::go)
            }
        }
        PouringColor(pour)
    }
}

// ---- The pages ----

@Composable
private fun Home(
    settings: AppSettings,
    hasGeminiKey: Boolean,
    tasks: TaskAi,
    open: SettingsLine?,
    onOpen: (SettingsLine?) -> Unit,
    onChange: (AppSettings) -> Unit,
    scroll: ScrollState,
    pour: Pour,
    onBack: () -> Unit,
    onGo: (SettingsPlace) -> Unit,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    val sign = open?.let { lineWords(it, settings, tasks, asking).signal } ?: Signal.LISTENING
    Page(
        "Close", onBack, sign, Ground.BLUE, "How DroidDive behaves",
        "Tap a line to change it. It’s kept at once and starts the next time you go live.",
        scroll, pour, sticks = true, opened = open,
    ) { opened ->
        SettingsLine.entries.forEach { line ->
            val words = lineWords(line, settings, tasks, asking)
            val isOpen = line == open
            Line(words.lead, words.value, if (isOpen) Ground.BLUE else Ground.QUIET, isOpen, {
                asking = false
                onOpen(if (isOpen) null else line)
            }, Modifier.arrives(line.ordinal).then(if (isOpen) opened else Modifier)) {
                LineContent(line, settings, tasks, asking, { asking = it }, onChange)
            }
        }
        DiveText("The two AIs behind it", DiveType.StateWord, DiveColor.Ink, Modifier.padding(start = 14.dp, top = 18.dp, end = 14.dp, bottom = 4.dp).semantics { heading() })
        Line(
            "Gemini listens and talks",
            if (hasGeminiKey) "Your key is saved" else "Add your Gemini key",
            if (hasGeminiKey) Ground.QUIET else Ground.YELLOW,
            null,
            { onGo(SettingsPlace.GEMINI) },
            signal = if (hasGeminiKey) Signal.LISTENING else Signal.KEY,
        )
        taskLine(tasks).let { Line(it.lead, it.value, it.ground, null, { onGo(SettingsPlace.TASKS) }, signal = it.signal) }
        if (!tasks.chosen) {
            DiveText(
                "Without a second AI you can still talk with Gemini, and it uses the phone itself. Handing over a whole task needs the second one.",
                DiveType.Small,
                DiveColor.QuietText,
                Modifier.padding(start = 14.dp, top = 4.dp, end = 14.dp, bottom = 8.dp),
            )
        }
        GoButton("Fine tuning") { onGo(SettingsPlace.TUNE) }
        GoButton("Privacy and about") { onGo(SettingsPlace.INFO) }
    }
}

@Composable
private fun ColumnScope.LineContent(
    line: SettingsLine,
    settings: AppSettings,
    tasks: TaskAi,
    asking: Boolean,
    onAsk: (Boolean) -> Unit,
    onChange: (AppSettings) -> Unit,
) {
    val ground = Ground.BLUE
    when (line) {
        SettingsLine.VOICE ->
            Choices(SettingsValidation.VOICES.map { Choice(it, it) }, settings.voiceName, ground, { onChange(settings.copy(voiceName = it)) }, columns = 2)
        SettingsLine.THINKING ->
            Choices(THINKING_WORDS.map { (level, name, hint) -> Choice(level, name, hint) }, settings.thinkingLevel, ground, { onChange(settings.copy(thinkingLevel = it)) })
        SettingsLine.SPEAK_UP ->
            if (tasks.inUse) {
                Say("With a second AI doing tasks, Gemini doesn’t see your screen, so it has nothing to react to.", ground)
            } else {
                Choices(
                    listOf(
                        Choice(false, "Only when you talk to it", "Quiet until you speak."),
                        Choice(true, "Also when the screen changes", "It may comment on what it sees. Uses more of your Gemini quota."),
                    ),
                    settings.proactiveVideo,
                    ground,
                    { onChange(settings.copy(proactiveVideo = it)) },
                )
            }
        SettingsLine.SAFETY ->
            if (asking) {
                Title("Let it into banking apps?", ground)
                Say("It could then act in banking, payment and security apps and type card numbers. It still never fills in password fields.", ground)
                DiveButton("Keep it out", ButtonLook.WHITE, { onAsk(false) }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
                DiveButton("Let it in", ButtonLook.DEEP_BLUE, {
                    onChange(settings.copy(strictSafety = false))
                    onAsk(false)
                }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
            } else {
                Choices(
                    listOf(
                        Choice(true, "Stay out of sensitive apps", "No banking, payment, password or security apps, and no typing card numbers. Up to 24 actions each time you ask."),
                        Choice(false, "Go into every app", "Up to 40 actions each time you ask. Password fields stay off limits."),
                    ),
                    settings.strictSafety,
                    ground,
                    { strict -> if (!strict && settings.strictSafety) onAsk(true) else onChange(settings.copy(strictSafety = strict)) },
                )
            }
        SettingsLine.ASK ->
            if (asking) {
                Title("Never ask you first?", ground)
                Say("It would send, post, call, buy and delete without a question. If it misreads your screen, or a message on it tricks it, nobody stops it in time.", ground)
                Say("It still leaves passwords and codes to you, and Stop task always works.", ground)
                DiveButton("Keep asking me", ButtonLook.WHITE, { onAsk(false) }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
                DiveButton("Never ask me", ButtonLook.DEEP_BLUE, {
                    onChange(settings.copy(askFirst = AskFirst.NEVER))
                    onAsk(false)
                }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
            } else {
                Choices(
                    listOf(
                        Choice(AskFirst.IMPORTANT, "Before important steps", "Sending, posting, calling, paying, deleting, installing, permissions, your account and unknown web addresses. Recommended."),
                        Choice(AskFirst.ALWAYS, "Before every risky-looking step", "The most careful. It also asks when a button only sounds risky, or has no name in a chat app."),
                        Choice(AskFirst.NEVER, "Never", "It does the whole task without asking for your approval."),
                    ),
                    settings.askFirst,
                    ground,
                    { ask -> if (ask == AskFirst.NEVER && settings.askFirst != ask) onAsk(true) else onChange(settings.copy(askFirst = ask)) },
                )
            }
        SettingsLine.NOTES -> {
            Field("What should it know every time?", settings.customInstructions, { onChange(settings.copy(customInstructions = it)) }, ground,
                placeholder = "My name is… Always reply briefly, in Spanish.", lines = 4, maxChars = AppSettings.MAX_CUSTOM_INSTRUCTIONS,
                keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
            Note("${AppSettings.MAX_CUSTOM_INSTRUCTIONS - settings.customInstructions.length} characters left. Gemini gets this every time you go live.", ground)
        }
    }
}

@Composable
private fun Gemini(hasKey: Boolean, notice: String?, scope: CoroutineScope, actions: SettingsActions, scroll: ScrollState, pour: Pour, onBack: () -> Unit) {
    // Only in memory: it must never get into saved instance state.
    var typed by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val problem = geminiKeyProblem(typed)
    Page(
        "Settings", onBack, if (hasKey) Signal.LISTENING else Signal.KEY, if (hasKey) Ground.BLUE else Ground.YELLOW,
        "Gemini listens and talks", "DroidDive always uses Google’s ${AppSettings.DEFAULT_MODEL} for this, with your own key.", scroll, pour,
    ) {
        if (notice != null) Mistake(notice)
        if (hasKey) {
            val ground = if (asking) Ground.YELLOW else Ground.QUIET
            Block(ground) {
                if (asking) {
                    Title("Remove the key?", ground)
                    Say("DroidDive can’t go live until you add one again.", ground)
                    DiveButton("Keep it", ButtonLook.INK, { asking = false }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
                    DiveButton("Remove the key", ButtonLook.WHITE, {
                        asking = false
                        actions.onRemoveKey()
                    }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
                } else {
                    Title("Your key is saved", ground)
                    Say("It is encrypted on this phone.", ground)
                    RedButton("Remove this key") { asking = true }
                }
            }
        }
        Block(Ground.QUIET, Modifier.arrives(1)) {
            Field(if (hasKey) "Replace it with another key" else "Your Gemini key", typed, {
                typed = it
                failed = false
            }, Ground.QUIET, hidden = !shown, single = true, keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password))
            (if (failed) "Your phone couldn’t lock the key away. Try again." else problem)?.let { Mistake(it) }
            DiveButton("Save key", ButtonLook.BLUE, {
                saving = true
                scope.launch {
                    failed = !actions.onSaveKey(typed.trim())
                    saving = false
                    if (!failed) {
                        typed = ""
                        shown = false
                        asking = false
                    }
                }
            }, Modifier.fillMaxWidth(), enabled = typed.isNotBlank() && problem == null && !saving, minHeight = DiveSize.Pill)
            DiveButton(if (shown) "Hide what I typed" else "Show what I typed", ButtonLook.WHITE, { shown = !shown }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
            Box(Modifier.stoneButton(DiveShape.Option, onClick = actions.onGetKey).heightIn(min = DiveSize.Touch).padding(horizontal = 8.dp), Alignment.CenterStart) {
                DiveText("Don’t have one? Make a key at aistudio.google.com", DiveType.Small.copy(textDecoration = TextDecoration.Underline), DiveColor.Ink)
            }
        }
    }
}

@Composable
private fun Tasks(tasks: TaskAiState, scope: CoroutineScope, scroll: ScrollState, pour: Pour, onBack: () -> Unit, onGo: (SettingsPlace) -> Unit) {
    val ai = tasks.saved
    val form = tasks.shown
    val host = ai.host ?: "the provider"
    val failed = tasks.testProblem != null
    val bad = ai.need == TaskNeed.OTHER_MODEL
    val ground = if (tasks.testing || (ai.ready && !failed)) Ground.BLUE else if (bad || failed) Ground.RED else Ground.YELLOW
    val sign =
        when {
            tasks.testing -> Signal.THINKING
            failed -> Signal.TASK_FAILED
            !ai.chosen -> Signal.ASKING
            else -> taskLine(ai).signal
        }
    fun lineGround(number: Int) =
        when {
            number != tasks.openLine -> Ground.QUIET
            number == TaskNeed.OTHER_MODEL.line && tasks.testing -> Ground.BLUE
            number == TaskNeed.OTHER_MODEL.line && (bad || failed) -> Ground.RED
            number == TaskAiState.PERMISSION_LINE && !ai.allowed -> Ground.YELLOW
            number == ai.need.line || (number == TaskNeed.OTHER_MODEL.line && ai.check == null) -> Ground.YELLOW
            else -> Ground.BLUE
        }
    Page(
        "Settings", onBack, sign, ground,
        if (tasks.testing) "Trying it out" else if (ai.ready) "Tasks are ready" else "An AI that does tasks",
        if (ai.ready) "Tap a line to change it." else "It works through your apps while Gemini keeps you posted. You choose who provides it.",
        scroll, pour, opened = tasks.openLine.takeIf { it > 1 || ai.chosen },
    ) { opened ->
        fun place(number: Int) = if (number == tasks.openLine) opened else Modifier

        val first = lineGround(1)
        Line("Tasks are done by", if (ai.chosen) ai.name else "a provider you choose", first, tasks.openLine == 1, { tasks.open(1) }, place(1)) {
            Choices(
                EndpointPreset.entries.map { if (it == EndpointPreset.CUSTOM) Choice(it, "Another provider", "Any service with an OpenAI-style address") else Choice(it, it.label, it.model) },
                form.preset, first, tasks::choose,
            )
            if (form.preset == EndpointPreset.CUSTOM) {
                Field("Address", form.customUrl, { tasks.write(url = it) }, first, placeholder = "https://example.com/v1", single = true,
                    keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri))
                Field("Model name", form.model, { tasks.write(model = it) }, first, single = true, keyboard = KeyboardOptions(autoCorrectEnabled = false))
            }
            form.preset.note?.let { Say("Before you choose: $it", first) }
            tasks.problem?.let { Mistake(it) }
            if (tasks.draft != null || !ai.chosen || ai.host == null) {
                MainButton(if (form.preset == EndpointPreset.CUSTOM) "Use this provider" else "Use ${form.preset.label}", first, enabled = tasks.canUse) { tasks.use() }
            }
        }

        if (!ai.chosen || ai.host == null) {
            Later("Next: a key for it")
        } else {
            val second = lineGround(2)
            Line("They are paid for with", if (ai.hasKey) "your saved key" else "a key from $host", second, tasks.openLine == 2, { tasks.open(2) }, place(2)) {
                Field(if (ai.hasKey) "Replace the saved key" else "Key from $host", tasks.key, tasks::typeKey, second, hidden = true, single = true,
                    keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password))
                tasks.keyProblem?.let { Mistake(it) }
                MainButton("Save key", second, enabled = tasks.key.isNotBlank() && tasks.keyProblem == null) { tasks.saveKey() }
                Note("Encrypted on this phone and sent only to $host. This is not your Gemini key.", second)
                if (ai.hasKey) RedButton("Remove the saved key") { tasks.removeKey() }
            }
        }

        if (ai.ready) {
            val asked = TaskAiState.PERMISSION_LINE
            val fourth = lineGround(asked)
            Line("While a task runs, $host", if (ai.allowed) "may see your screen" else "can’t see your screen yet", fourth, tasks.openLine == asked, { tasks.open(asked) }, place(asked)) {
                if (ai.allowed) {
                    Say("You agreed to this. DroidDive asks again if you change the address, the model or the extra options, or allow pictures.", fourth)
                } else {
                    val question = tasks.consent
                    Title(question.title, fourth)
                    question.text.split("\n\n").forEach { Say(it, fourth) }
                    MainButton("Let it see my screen", fourth) { tasks.allow(question.token) }
                    DiveButton("Not now", ButtonLook.WHITE, { tasks.notNow() }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
                    Note("Until you agree, Gemini sees your screen and uses the phone itself.", fourth)
                }
            }
        }

        if (ai.need == TaskNeed.PROVIDER || ai.need == TaskNeed.KEY) {
            Later("Then: your permission and a quick test")
        } else {
            val third = lineGround(3)
            val found = if (tasks.testing) "testing…" else if (failed) "nothing, it didn’t finish" else testWords(ai.check, ai.form.controlsOnly)
            Line("The last test found", found, third, tasks.openLine == 3, { tasks.open(3) }, place(3)) {
                if (tasks.testing) {
                    Say("Reading a test picture, then trying one tap. Your screen is not sent.", third)
                    return@Line
                }
                Say(tasks.testProblem?.let { "Nothing changed. $it" } ?: testReport(ai.check), third)
                if (!failed && ai.check?.callsTools == true && !ai.check.readsImages && !ai.form.controlsOnly) {
                    MainButton("Work without pictures", third) { tasks.workWithoutPictures() }
                    Note("It then reads only text and buttons. No games, drawings or unlabelled buttons.", third)
                }
                if (!failed && ai.check?.callsTools == false) MainButton("Choose another model", third) { onGo(SettingsPlace.TUNE) }
                val again = ai.check != null || failed
                if (again) {
                    DiveButton("Test again", if (third == Ground.BLUE) ButtonLook.DEEP_BLUE else ButtonLook.WHITE, { scope.launch { tasks.test() } }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
                } else {
                    MainButton("Test it", third) { scope.launch { tasks.test() } }
                    DiveButton("Skip the test", if (third == Ground.BLUE) ButtonLook.DEEP_BLUE else ButtonLook.WHITE, { tasks.skipTest() }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
                }
                Note("Up to ${EndpointCheck.MAX_REQUESTS} small requests, which $host may charge for. It sends a test picture, never your screen.", third)
            }
        }

        GoButton("Model name and other options") { onGo(SettingsPlace.TUNE) }
    }
}

/** What to put back when the user takes "recommended" back. */
private class Before(val settings: AppSettings, val form: EndpointForm?)

@Composable
private fun Tune(
    settings: AppSettings,
    tasks: TaskAiState,
    backTo: String,
    onChange: (AppSettings) -> Unit,
    scroll: ScrollState,
    pour: Pour,
    onBack: () -> Unit,
    onGo: (SettingsPlace) -> Unit,
) {
    val quiet = Ground.QUIET
    var before by remember { mutableStateOf<Before?>(null) }
    fun change(changed: AppSettings) {
        before = null
        onChange(changed)
    }

    fun tune(changed: EndpointForm) {
        before = null
        tasks.tune(changed)
    }
    Page(backTo, onBack, tuneSignal(settings), Ground.BLUE, "Fine tuning", "DroidDive works well without touching any of this.", scroll, pour) {
        Block(quiet, Modifier.arrives(0)) {
            Title("Pictures of your screen", quiet)
            Label("Size, longest side", quiet)
            Choices(PICTURE_SIZES.map { Choice(it, "$it") }, settings.maxFrameLongSide, quiet, { change(settings.copy(maxFrameLongSide = it)) }, columns = 3)
            Note("1280 keeps small text and buttons readable.", quiet)
            Label("Sharpness: ${settings.jpegQuality}", quiet)
            LevelSlider(settings.jpegQuality, AppSettings.MIN_JPEG_QUALITY, AppSettings.MAX_JPEG_QUALITY, "Sharpness", { change(settings.copy(jpegQuality = it)) })
            Note("Sharper pictures help it tap the right spot. 70 is recommended.", quiet)
            Label("How often Gemini looks", quiet)
            Choices(listOf(Choice(0.5f, "Every 2 seconds"), Choice(1f, "Every second")), settings.screenFps, quiet, { change(settings.copy(screenFps = it)) }, columns = 2)
            Note(if (tasks.saved.inUse) "Not in use now. With a second AI doing tasks, Gemini doesn’t watch your screen." else "Every 2 seconds saves battery.", quiet)
            Note(
                "On Android 14 and up, pictures leave out DroidDive’s own bar when Accessibility is on. After an app update, switch Accessibility off and on once. " +
                    "Older versions show the bar in pictures.",
                quiet,
            )
        }
        Block(quiet, Modifier.arrives(1)) {
            Title("The AI that does tasks", quiet)
            if (!tasks.saved.chosen) {
                Say("Choose who does tasks first. Its model and options are then here.", quiet)
                DiveButton("Set it up", ButtonLook.WHITE, { onGo(SettingsPlace.TASKS) }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
            } else {
                val form = tasks.tuned
                Field("Model name", form.model, { tune(form.copy(model = it)) }, quiet, single = true, keyboard = KeyboardOptions(autoCorrectEnabled = false))
                Label("Thinking before each step", quiet)
                Choices(
                    listOf(Choice<ThinkingControl?>(null, "Automatic")) + (form.preset.thinkingCandidates + ThinkingControl.NOT_SENT).map { Choice(it, it.label) },
                    form.thinking, quiet, { tune(form.copy(thinking = it)) },
                )
                Note("Automatic uses what the test found. Less thinking makes each step faster.", quiet)
                SwitchRow("Send no pictures", "Only text and buttons leave your phone. Weaker: no games, drawings or unlabelled buttons.", form.controlsOnly, { tune(form.copy(controlsOnly = it)) })
                Field("Extra headers", form.headers, { tune(form.copy(headers = it)) }, quiet, placeholder = "Name: value", lines = 2, maxChars = MAX_EXTRA, keyboard = KeyboardOptions(autoCorrectEnabled = false))
                Note("One per line. Not stored as secrets, so never put a key here.", quiet)
                Field("Extra body fields", form.extraBody, { tune(form.copy(extraBody = it)) }, quiet, placeholder = "{\"top_p\": 0.9}", lines = 2, maxChars = MAX_EXTRA, keyboard = KeyboardOptions(autoCorrectEnabled = false))
                Note("A JSON object.", quiet)
                tasks.tuneProblem?.let { Mistake("$it Not kept yet.") }
            }
        }
        Block(quiet, Modifier.arrives(2)) {
            val last = before
            if (last == null) {
                DiveButton("Put it all back to recommended", ButtonLook.WHITE, {
                    val was = Before(settings, tasks.saved.form.takeIf { tasks.saved.chosen })
                    onChange(settings.withRecommendedPictures())
                    was.form?.let { tasks.tune(it.recommended()) }
                    before = was
                }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
            } else {
                Say("Fine tuning is back to recommended.", quiet)
                DiveButton("Undo", ButtonLook.INK, {
                    onChange(last.settings)
                    last.form?.let(tasks::tune)
                    before = null
                }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
            }
        }
    }
}

@Composable
private fun Info(tasks: TaskAi, scroll: ScrollState, pour: Pour, onBack: () -> Unit, onGo: (SettingsPlace) -> Unit) {
    val quiet = Ground.QUIET
    val host = tasks.host ?: "the provider"
    val what = if (tasks.form.controlsOnly) "The text and controls on your screen" else "Pictures of your screen, and the text and controls on it,"
    Page("Settings", onBack, Signal.notes(90), Ground.BLUE, "Where your screen and voice go", "", scroll, pour) {
        Block(quiet, Modifier.arrives(0)) {
            Title("While you are live", quiet)
            Say(
                if (tasks.inUse) "Your voice goes to Google. Pictures of your screen do not, because a second AI does the tasks." else "Your voice and pictures of your screen go to Google.",
                quiet,
            )
        }
        Block(quiet, Modifier.arrives(1)) {
            Title("While a task runs", quiet)
            Say(
                when {
                    tasks.inUse -> "$what go to $host, only until the task ends."
                    tasks.ready -> "Nothing yet. $what will go to $host once you agree."
                    else -> "Nothing is sent, because no second AI is ready."
                },
                quiet,
            )
            DiveButton(if (tasks.ready) "Change this" else "Set up the AI that does tasks", ButtonLook.WHITE, { onGo(SettingsPlace.TASKS) }, Modifier.fillMaxWidth(), minHeight = DiveSize.Pill)
        }
        Block(quiet, Modifier.arrives(2)) {
            Title("Your keys", quiet)
            Say("Encrypted with Android Keystore on this phone, and never written to logs.", quiet)
        }
        Block(quiet, Modifier.arrives(3)) {
            Title("About", quiet)
            Say("DroidDive ${BuildConfig.VERSION_NAME}. Open source. Your phone connects directly to Gemini and to the AI you choose for tasks.", quiet)
            Note("Not affiliated with OpenAI, Google or any task model provider. Gemini is a trademark of Google LLC.", quiet)
        }
    }
}

// ---- What the pages are made of ----

/**
 * A heading that acts and the lines under it. With [sticks] the heading stays in sight while there is room for it.
 * The content gives the modifier it receives to the line that is open, which then moves up under the heading.
 */
@Composable
private fun Page(
    backLabel: String,
    onBack: () -> Unit,
    sign: Signal,
    ground: Ground,
    title: String,
    line: String,
    scroll: ScrollState,
    pour: Pour,
    sticks: Boolean = false,
    opened: Any? = null,
    content: @Composable ColumnScope.(Modifier) -> Unit,
) {
    val calm = LocalCalmMotion.current
    val words = contentColorOn(ground)
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), Alignment.TopCenter) {
        val room = constraints.maxHeight
        var heroTop by remember { mutableIntStateOf(0) }
        var heroHeight by remember { mutableIntStateOf(0) }
        var lineTop by remember { mutableIntStateOf(0) }
        val stuck = sticks && heroHeight in 1..room * 2 / 5
        // It comes under the heading while the lines above and below it still change their height.
        var openedBefore by remember { mutableStateOf(opened) }
        LaunchedEffect(opened) {
            if (opened == openedBefore) return@LaunchedEffect
            openedBefore = opened
            if (opened == null) return@LaunchedEffect
            withFrameNanos { }
            withFrameNanos { }
            fun goal() = (lineTop - if (stuck) heroHeight else 0).coerceIn(0, scroll.maxValue)
            if (calm) {
                scroll.scrollTo(goal())
                return@LaunchedEffect
            }
            scroll.scroll {
                val from = scroll.value
                val begin = withFrameNanos { it }
                do {
                    val age = withFrameNanos { (it - begin) / 1e9f }
                    scrollBy(from + (goal() - from) * SpringCurve.Move.at(age / SpringCurve.SECONDS.toFloat()) - scroll.value)
                } while (age < SpringCurve.SECONDS)
            }
        }
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize().verticalScroll(scroll).padding(horizontal = 10.dp), Arrangement.spacedBy(8.dp)) {
            BackButton(backLabel, onBack)
            Box(
                Modifier
                    .onGloballyPositioned {
                        heroTop = it.parentLayoutCoordinates?.localPositionOf(it, Offset.Zero)?.y?.toInt() ?: 0
                        heroHeight = it.size.height
                    }
                    .zIndex(1f)
                    .graphicsLayer { translationY = if (stuck) (scroll.value - heroTop).coerceAtLeast(0).toFloat() else 0f }
                    .background(DiveColor.White)
                    .padding(vertical = 4.dp),
            ) {
                Row(
                    Modifier
                        .onGloballyPositioned { pour.hero = it }
                        .fillMaxWidth()
                        .clip(DiveShape.Panel)
                        .flood(ground)
                        .then(if (calm) Modifier else Modifier.animateContentSize(DiveMotion.move()))
                        .padding(start = 14.dp, top = 16.dp, end = 20.dp, bottom = 16.dp),
                    Arrangement.spacedBy(14.dp),
                    Alignment.CenterVertically,
                ) {
                    SignalView(sign, ground = ground, size = DiveSize.SignalHero)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                        DiveText(title, DiveType.ScreenTitle, words, Modifier.semantics {
                            heading()
                            liveRegion = LiveRegionMode.Polite
                        })
                        if (line.isNotEmpty()) DiveText(line, DiveType.Small, words)
                    }
                }
            }
            pour.ground = ground
            content(
                Modifier.onGloballyPositioned { lineTop = it.parentLayoutCoordinates?.localPositionOf(it, Offset.Zero)?.y?.toInt() ?: 0 },
            )
            Box(Modifier.padding(bottom = 20.dp))
        }
    }
}

@Composable
private fun BackButton(label: String, onClick: () -> Unit) =
    Row(
        Modifier
            .padding(top = 8.dp)
            .stoneButton(DiveShape.Pill, onClick = onClick)
            .background(DiveColor.QuietFill)
            .heightIn(min = 52.dp)
            .padding(start = 16.dp, top = 8.dp, end = 22.dp, bottom = 8.dp),
        Arrangement.spacedBy(9.dp),
        Alignment.CenterVertically,
    ) {
        Canvas(Modifier.padding(0.dp).then(Modifier.heightIn(18.dp).widthIn(18.dp))) {
            val unit = 18.dp.toPx() / 18
            val top = (size.height - 18 * unit) / 2
            fun stroke(y: Float) = drawLine(DiveColor.Ink, Offset(5 * unit, top + 9 * unit), Offset(11 * unit, top + y * unit), 3.4f * unit, StrokeCap.Round)
            stroke(3f)
            stroke(15f)
        }
        DiveText(label, DiveType.Button, DiveColor.Ink)
    }

/** One sentence. [open] is null for a line that leads to another page. The color pours out of where it was pressed. */
@Composable
private fun Line(
    lead: String,
    value: String,
    ground: Ground,
    open: Boolean?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    signal: Signal? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val calm = LocalCalmMotion.current
    val words = contentColorOn(ground)
    var pressed by remember { mutableStateOf(Offset.Unspecified) }
    Column(
        modifier
            .fillMaxWidth()
            .clip(DiveShape.Stone)
            .pointerInput(Unit) { awaitEachGesture { pressed = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).position } }
            .flood(ground, pressed)
            .then(if (calm) Modifier else Modifier.animateContentSize(DiveMotion.move())),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .stoneButton(DiveShape.Stone, onClick = onClick)
                .semantics(mergeDescendants = true) { if (open != null) stateDescription = if (open) "Open" else "Closed" }
                .heightIn(min = 78.dp)
                .padding(start = if (signal != null) 14.dp else 22.dp, top = 13.dp, end = 22.dp, bottom = 15.dp),
            Arrangement.spacedBy(12.dp),
            Alignment.CenterVertically,
        ) {
            if (signal != null) SignalView(signal, ground = ground, size = DiveSize.SignalLine, idles = false)
            Column(Modifier.weight(1f)) {
                DiveText(lead, DiveType.Body, words)
                DiveText(value, DiveType.StateWord, words)
            }
        }
        if (open == true) Column(Modifier.arrives().padding(start = 14.dp, top = 2.dp, end = 14.dp, bottom = 16.dp), Arrangement.spacedBy(12.dp)) { content() }
    }
}

/** A step that comes after the open one. */
@Composable
private fun Later(words: String) =
    Box(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                val line = 3.dp.toPx()
                drawRoundRect(
                    DiveColor.LaterLine,
                    Offset(line / 2, line / 2),
                    Size(size.width - line, size.height - line),
                    CornerRadius(36.dp.toPx()),
                    Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(9.dp.toPx(), 7.dp.toPx()))),
                )
            }
            .heightIn(min = 62.dp)
            .padding(horizontal = 22.dp, vertical = 13.dp),
        Alignment.CenterStart,
    ) { DiveText(words, DiveType.Body, DiveColor.QuietText) }

@Composable
private fun Block(ground: Ground, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val calm = LocalCalmMotion.current
    Column(
        modifier
            .fillMaxWidth()
            .clip(DiveShape.Stone)
            .flood(ground)
            .then(if (calm) Modifier else Modifier.animateContentSize(DiveMotion.move()))
            .padding(horizontal = 16.dp, vertical = 20.dp),
        Arrangement.spacedBy(12.dp),
        content = content,
    )
}

private val Aside: Dp = 8.dp

@Composable
private fun Title(words: String, on: Ground) = DiveText(words, DiveType.StateWord, contentColorOn(on), Modifier.padding(horizontal = Aside).semantics { heading() })

@Composable
private fun Label(words: String, on: Ground) = DiveText(words, DiveType.Label, contentColorOn(on), Modifier.padding(horizontal = Aside))

@Composable
private fun Say(words: String, on: Ground) = DiveText(words, DiveType.Body, contentColorOn(on), Modifier.padding(horizontal = Aside))

@Composable
private fun Note(words: String, on: Ground) = DiveText(words, DiveType.Small, contentColorOn(on), Modifier.padding(horizontal = Aside))

@Composable
private fun Mistake(words: String) =
    DiveText(
        words,
        DiveType.Fact.copy(fontSize = DiveType.Body.fontSize),
        DiveColor.White,
        Modifier
            .arrives()
            .fillMaxWidth()
            .clip(DiveShape.Inner)
            .background(DiveColor.RedText)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 18.dp, vertical = 11.dp),
    )

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    on: Ground,
    placeholder: String = "",
    lines: Int = 1,
    maxChars: Int = 1100,
    single: Boolean = false,
    hidden: Boolean = false,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Label(label, on)
    DiveField(value, onChange, label, minLines = lines, maxChars = maxChars, placeholder = placeholder, singleLine = single, hidden = hidden, keyboard = keyboard)
}

@Composable
private fun MainButton(label: String, on: Ground, enabled: Boolean = true, onClick: () -> Unit) =
    DiveButton(label, if (on == Ground.BLUE) ButtonLook.WHITE else ButtonLook.INK, onClick, Modifier.fillMaxWidth(), enabled, DiveSize.Pill)

@Composable
private fun RedButton(label: String, onClick: () -> Unit) =
    Box(
        Modifier.fillMaxWidth().stoneButton(DiveShape.Pill, onClick = onClick).background(DiveColor.White).heightIn(min = DiveSize.Pill).padding(horizontal = 20.dp, vertical = 10.dp),
        Alignment.Center,
    ) { DiveText(label, DiveType.Button, DiveColor.RedText) }

@Composable
private fun GoButton(label: String, onClick: () -> Unit) =
    Box(
        Modifier.fillMaxWidth().stoneButton(DiveShape.Pill, onClick = onClick).background(DiveColor.QuietFill).heightIn(min = DiveSize.Pill).padding(horizontal = 22.dp, vertical = 10.dp),
        Alignment.CenterStart,
    ) { DiveText(label, DiveType.Button, DiveColor.Ink) }

// ---- From one page to the next ----

/** The color of the next heading fills the phone from where it was pressed, then gathers into that heading. */
private class Pour {
    var page: LayoutCoordinates? = null
    var hero: LayoutCoordinates? = null
    var pressed = Offset.Zero
    var ground by mutableStateOf(Ground.BLUE)
    var busy by mutableStateOf(false)
        private set

    /** The old page is being covered. Only then a press would come too late. */
    var covering = false
        private set
    private var turn = 0
    val fills = Animatable(0f)
    val gathers = Animatable(0f)

    suspend fun over(calm: Boolean, turnPage: () -> Unit) {
        if (calm) return turnPage()
        val mine = ++turn
        busy = true
        covering = true
        try {
            gathers.snapTo(0f)
            fills.snapTo(0f)
            fills.animateTo(1f, tween(COVER_MS, easing = LinearOutSlowInEasing))
            turnPage()
            // From here on the new page takes presses, also while the color still gathers.
            covering = false
            // The new heading has to be laid out before the color can find it.
            withFrameNanos { }
            withFrameNanos { }
            gathers.animateTo(1f, tween(GATHER_MS, easing = LinearOutSlowInEasing))
        } finally {
            // Another page may have been opened meanwhile.
            if (turn == mine) {
                covering = false
                busy = false
            }
        }
    }

    fun heroPlace(): Rect? {
        val on = page?.takeIf { it.isAttached } ?: return null
        val it = hero?.takeIf { it.isAttached } ?: return null
        return Rect(on.localPositionOf(it, Offset.Zero), Size(it.size.width.toFloat(), it.size.height.toFloat()))
    }
}

@Composable
private fun PouringColor(pour: Pour) {
    if (!pour.busy) return
    Canvas(Modifier.fillMaxSize()) {
        val fill = pour.ground.colors.fill
        if (pour.gathers.value == 0f) {
            val far = maxOf(pour.pressed.x, size.width - pour.pressed.x) + maxOf(pour.pressed.y, size.height - pour.pressed.y)
            drawCircle(fill, far * pour.fills.value, pour.pressed)
        } else {
            val whole = Rect(Offset.Zero, size)
            val at = lerp(whole, pour.heroPlace() ?: return@Canvas, pour.gathers.value.coerceIn(0f, 1f))
            // It lets the words of the heading through at the end.
            val alpha = ((1 - pour.gathers.value) * 4).coerceIn(0f, 1f)
            drawRoundRect(fill, at.topLeft, at.size, CornerRadius(40.dp.toPx() * pour.gathers.value.coerceIn(0f, 1f)), alpha = alpha)
        }
    }
}

// Nothing can be read while the color covers the page, so both are short.
private const val COVER_MS = 90
private const val GATHER_MS = 200
private const val MAX_EXTRA = 2_001
