package dev.droiddive.android.look

import android.animation.ValueAnimator
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.runtime.TranscriptEntry
import dev.droiddive.android.runtime.TranscriptRole
import dev.droiddive.android.ui.Blank
import dev.droiddive.android.ui.EndSessionSheet
import dev.droiddive.android.ui.NeedsTaskModelSheet
import dev.droiddive.android.ui.SetupFacts
import dev.droiddive.android.ui.SetupIssue
import dev.droiddive.android.ui.SetupPage
import dev.droiddive.android.ui.SetupStage
import dev.droiddive.android.ui.SetupState
import dev.droiddive.android.ui.TalkActions
import dev.droiddive.android.ui.TalkScreen
import dev.droiddive.android.ui.TaskConsentSheet
import dev.droiddive.android.ui.design.LocalCalmMotion

/** DroidDive's own page in one state, with made-up data. */
internal class TalkScene(
    val name: String,
    val draft: String = "",
    val taskModelReady: Boolean = true,
    val firstRequest: String? = null,
    val setup: SetupState? = null,
    val filled: Int = 0,
    val notice: String? = null,
    val sheet: String? = null,
    val settings: SettingsScene? = null,
    val state: () -> AgentUiState,
)

internal object TalkScenes {
    private const val TODO = "Set an alarm for half past six"

    private fun said(vararg words: Pair<TranscriptRole, String>) = words.mapIndexed { i, (who, what) -> TranscriptEntry(i + 1L, who, what, 0) }

    private val talk =
        said(
            TranscriptRole.USER to "Can an alarm skip the weekend?",
            TranscriptRole.AGENT to "Yes. In Clock, an alarm rings only on the days you pick. Open the alarm, then tap each day you want.",
        )
    private val live = AgentUiState(phase = AgentPhase.LIVE, taskModel = true, transcripts = talk)

    private fun of(bar: String): AgentUiState = LookScenes.named(bar).state().copy(transcripts = talk)

    val all: List<TalkScene> =
        listOf(
            TalkScene("start") { AgentUiState() },
            TalkScene("first-listening", firstRequest = "Set a timer for five minutes") { live.copy(transcripts = emptyList()) },
            TalkScene("first-listening-note", firstRequest = "Set a timer for five minutes") {
                val note = "The task model is not in use: Add a key for the task model in Settings. In this session Gemini sees your screen and uses the phone itself."
                live.copy(transcripts = listOf(TranscriptEntry(1, TranscriptRole.SYSTEM, note, 0)), taskModel = false)
            },
            TalkScene("connecting") { AgentUiState(phase = AgentPhase.CONNECTING) },
            TalkScene("listening") { live },
            TalkScene("listening-sees-screen") { live.copy(taskModel = false) },
            TalkScene("thinking") { live.copy(phase = AgentPhase.THINKING) },
            TalkScene("speaking") { live.copy(phase = AgentPhase.SPEAKING) },
            TalkScene("mic-off") { live.copy(micMuted = true) },
            TalkScene("reconnecting", draft = "And how do I turn it off?") { live.copy(phase = AgentPhase.CONNECTING, voiceLost = true) },
            TalkScene("note") {
                live.copy(transcripts = talk + TranscriptEntry(9, TranscriptRole.SYSTEM, "Voice is back in a new conversation. It does not remember what was said before.", 0))
            },
            TalkScene("ended") { AgentUiState(transcripts = talk) },
            TalkScene("write", draft = TODO) { live },
            TalkScene("refused", draft = TODO, notice = "The task model cannot read screenshots. Choose another in Settings.") { live },
            TalkScene("consent", draft = TODO, sheet = "consent") { live },
            TalkScene("no-task-model", draft = TODO, sheet = "model") { live },
            TalkScene("task-starting") { of("task-starting") },
            TalkScene("task-running") { of("task-working") },
            TalkScene("end-with-task", sheet = "end") { of("task-working") },
            TalkScene("task-paused") { of("task-paused") },
            TalkScene("task-stopping") { of("task-stopping") },
            TalkScene("task-question") { of("card-question") },
            TalkScene("task-approval") { of("card-approve") },
            TalkScene("task-approval-long") { of("card-approve-long-text") },
            TalkScene("task-yourself") { of("card-yourself") },
            TalkScene("direct-approval") { of("card-direct") },
            TalkScene("task-done") { of("task-done") },
            TalkScene("task-unchecked") { of("task-unchecked") },
            TalkScene("task-looked") { of("task-looked") },
            TalkScene("task-failed") { of("task-failed") },
            TalkScene("task-stopped") { of("task-stopped-unsure") },
            TalkScene("fail-key") { AgentUiState(phase = AgentPhase.ERROR, lastError = "Your API key isn't working. Update it in DroidDive.") },
            TalkScene("fail-net") {
                AgentUiState(phase = AgentPhase.ERROR, transcripts = talk, lastError = "Connection lost. Your session ended. Tap Start talking to start again.")
            },
            TalkScene("fail-quiet") {
                AgentUiState(phase = AgentPhase.ERROR, lastError = "The session timed out after a quiet spell. Tap Start talking to start again.")
            },
        )
}

@Composable
internal fun TalkSceneView(scene: TalkScene, calm: Boolean, onPress: (String) -> Unit = {}) {
    val state = remember(scene) { scene.state() }
    var draft by remember(scene) { mutableStateOf(scene.draft) }
    CompositionLocalProvider(LocalCalmMotion provides calm) {
        if (scene.settings != null) {
            SettingsSceneView(scene.settings, onPress)
            return@CompositionLocalProvider
        }
        if (scene.setup != null) {
            var setup by remember(scene) { mutableStateOf(scene.setup) }
            val facts = SetupFacts(Blank.entries.take(scene.filled).toSet(), canBeRestricted = true)
            SetupPage(setup, facts, scene.notice, { onPress(it.name) }, { setup = setup.choose(it, facts, false) }, { setup = setup.copy(pick = it) })
            return@CompositionLocalProvider
        }
        TalkScreen(
            state,
            draft,
            { draft = it },
            scene.taskModelReady,
            scene.firstRequest,
            scene.notice,
            TalkActions(
                onStart = { onPress("start") },
                onEnd = { onPress("end") },
                onToggleMute = { onPress("mute") },
                onSend = { onPress("send") },
                onStartTask = { onPress("task") },
                onStopTask = { onPress("stop") },
                onContinueTask = { onPress("continue") },
                onAnswer = { _, text -> onPress("answer $text") },
                onLeave = { onPress("leave") },
                onOpenSettings = { onPress("settings") },
                onFixKey = { onPress("key") },
                onDismissError = { onPress("dismiss") },
            ),
        )
        when (scene.sheet) {
            "consent" ->
                TaskConsentSheet(
                    "Let openrouter.ai see your screen?",
                    "Screenshots and the text and controls on your screen will be sent to openrouter.ai, together with your task. " +
                        "This happens only while a task runs.\n\nThey can include messages, notifications and other private content.",
                    {},
                    {},
                )
            "model" -> NeedsTaskModelSheet({}, {})
            "end" -> EndSessionSheet({}, {})
        }
    }
}

/** Every step of the first run and everything that can go wrong in it. */
internal object SetupScenes {
    private fun step(name: String, filled: Int, focus: Blank, issue: SetupIssue? = null, cameBack: Boolean = false, wasReady: Boolean = false) =
        TalkScene("setup-$name", setup = SetupState(SetupStage.FILL, focus, issue, cameBack = cameBack, wasReady = wasReady), filled = filled) { AgentUiState() }

    private fun page(name: String, stage: SetupStage, filled: Int, issue: SetupIssue? = null) =
        TalkScene("setup-$name", setup = SetupState(stage, issue = issue), filled = filled) { AgentUiState() }

    val all: List<TalkScene> =
        listOf(
            page("intro", SetupStage.INTRO, 0),
            step("key", 0, Blank.KEY),
            step("key-nothing", 0, Blank.KEY, SetupIssue.NOTHING_COPIED),
            step("key-address", 0, Blank.KEY, SetupIssue.WEB_ADDRESS),
            step("key-cut", 0, Blank.KEY, SetupIssue.CUT_SHORT),
            step("key-new-kind", 0, Blank.KEY, SetupIssue.NEW_KIND),
            step("key-not-saved", 0, Blank.KEY, SetupIssue.NOT_SAVED),
            step("key-dead", 4, Blank.KEY, SetupIssue.DEAD),
            step("mic", 1, Blank.MIC),
            step("mic-refused", 1, Blank.MIC, SetupIssue.REFUSED),
            step("mic-twice", 1, Blank.MIC, SetupIssue.REFUSED_TWICE),
            step("a11y", 2, Blank.ACCESSIBILITY),
            step("a11y-halfway", 2, Blank.ACCESSIBILITY, cameBack = true),
            step("a11y-off", 2, Blank.ACCESSIBILITY, SetupIssue.LEFT_OFF),
            step("a11y-blocked", 2, Blank.ACCESSIBILITY, SetupIssue.RESTRICTED),
            step("a11y-unblocked", 2, Blank.ACCESSIBILITY, SetupIssue.UNBLOCKED),
            step("overlay", 3, Blank.OVERLAY),
            step("overlay-off", 3, Blank.OVERLAY, SetupIssue.LEFT_OFF),
            step("overlay-off-again", 3, Blank.OVERLAY, cameBack = true, wasReady = true),
            page("paused", SetupStage.PAUSED, 1),
            page("first-request", SetupStage.FIRST_REQUEST, 4),
            page("not-shared", SetupStage.FIRST_REQUEST, 4, SetupIssue.NOT_SHARED),
            page("ended", SetupStage.FIRST_REQUEST, 4, SetupIssue.ENDED),
            page("done", SetupStage.DONE, 4),
        )
}

/** Debug builds only: shows one page after another. [show] picks one, as the picture tests do. */
class TalkLookActivity : ComponentActivity() {
    private var index by mutableIntStateOf(0)
    internal val pressed = ArrayList<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        index = intent.getIntExtra(INDEX, 0)
        setContent { TalkSceneView((TalkScenes.all + SetupScenes.all + SettingsScenes.all)[index], calm = !ValueAnimator.areAnimatorsEnabled()) { pressed += it } }
    }

    internal fun show(scene: TalkScene) {
        index = (TalkScenes.all + SetupScenes.all + SettingsScenes.all).indexOf(scene)
    }

    internal companion object {
        const val INDEX = "index"
    }
}
