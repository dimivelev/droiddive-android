package dev.droiddive.android.look

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.data.ThinkingLevel
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.ui.SettingsActions
import dev.droiddive.android.ui.SettingsLine
import dev.droiddive.android.ui.SettingsPages
import dev.droiddive.android.ui.SettingsPlace
import dev.droiddive.android.ui.TaskAiState
import dev.droiddive.android.worker.model.EndpointForm
import dev.droiddive.android.worker.model.EndpointPreset
import dev.droiddive.android.worker.model.EndpointResult
import dev.droiddive.android.worker.model.KeyCipher
import dev.droiddive.android.worker.model.WorkerSettings
import dev.droiddive.android.worker.model.WorkerStorage

/** One page of the settings, with made-up data that is stored nowhere. */
internal class SettingsScene(
    val place: SettingsPlace,
    val line: SettingsLine? = null,
    val settings: AppSettings = AppSettings(),
    val hasGeminiKey: Boolean = true,
    val tasks: () -> TaskAiState = { SettingsScenes.taskAi() },
)

@Composable
internal fun SettingsSceneView(scene: SettingsScene, onPress: (String) -> Unit) {
    var settings by remember(scene) { mutableStateOf(scene.settings) }
    var hasKey by remember(scene) { mutableStateOf(scene.hasGeminiKey) }
    val tasks = remember(scene) { scene.tasks() }
    androidx.compose.runtime.key(scene) {
        SettingsPages(
            settings, hasKey, tasks, null,
            SettingsActions({ settings = it }, { hasKey = true; true }, { hasKey = false }, { onPress("get key") }, { onPress("close") }),
            scene.place, scene.line,
        )
    }
}

internal object SettingsScenes {
    private val mira = AppSettings(voiceName = "Leda", thinkingLevel = ThinkingLevel.MEDIUM, proactiveVideo = true, strictSafety = false, customInstructions = "My name is Mira. Reply briefly.")
    private val custom = EndpointForm(EndpointPreset.CUSTOM, customUrl = "https://ai.example.com/v1", model = "phone-model-2")

    /** [found] is what the last test found: pictures and actions. */
    fun taskAi(form: EndpointForm? = null, key: Boolean = false, found: Pair<Boolean, Boolean>? = null, agreed: Boolean = false): TaskAiState {
        val kept = mutableMapOf<String, String>()
        val settings =
            WorkerSettings(
                object : WorkerStorage {
                    override fun get(name: String) = kept[name]

                    override fun put(name: String, value: String?) {
                        if (value == null) kept.remove(name) else kept[name] = value
                    }

                    override fun names() = kept.keys.toSet()
                },
                object : KeyCipher {
                    override fun encrypt(plain: String) = plain

                    override fun decrypt(payload: String) = payload
                },
                allowLocalHttp = false,
            )
        if (form != null) settings.save(form, if (key) "made-up-key" else "")
        if (found != null) {
            val endpoint = (settings.resolve(settings.form()) as EndpointResult.Valid).endpoint
            kept["worker_check_" + endpoint.fingerprint] =
                """{"images":${found.first},"tools":${found.second},"forced":true,"thinking":"EFFORT_LOW","evidence":"LOW_ACCEPTED"}"""
        }
        if (agreed) settings.giveConsent(settings.consent().token)
        return TaskAiState(settings)
    }

    private fun allSet() = taskAi(EndpointForm(), key = true, found = true to true, agreed = true)

    private fun scene(name: String, scene: SettingsScene) = TalkScene("settings-$name", settings = scene) { AgentUiState() }

    val all: List<TalkScene> =
        listOf(
            scene("home", SettingsScene(SettingsPlace.HOME)),
            scene("home-changed", SettingsScene(SettingsPlace.HOME, settings = mira, tasks = ::allSet)),
            scene("voice", SettingsScene(SettingsPlace.HOME, SettingsLine.VOICE)),
            scene("thinking", SettingsScene(SettingsPlace.HOME, SettingsLine.THINKING, mira)),
            scene("speak-up", SettingsScene(SettingsPlace.HOME, SettingsLine.SPEAK_UP)),
            scene("speak-up-idle", SettingsScene(SettingsPlace.HOME, SettingsLine.SPEAK_UP, mira, tasks = ::allSet)),
            scene("safety", SettingsScene(SettingsPlace.HOME, SettingsLine.SAFETY)),
            scene("ask", SettingsScene(SettingsPlace.HOME, SettingsLine.ASK)),
            scene("notes", SettingsScene(SettingsPlace.HOME, SettingsLine.NOTES, mira)),
            scene("gemini", SettingsScene(SettingsPlace.GEMINI)),
            scene("gemini-no-key", SettingsScene(SettingsPlace.GEMINI, hasGeminiKey = false)),
            scene("tasks-new", SettingsScene(SettingsPlace.TASKS)),
            scene("tasks-other", SettingsScene(SettingsPlace.TASKS) { taskAi().apply { choose(EndpointPreset.CUSTOM); write(url = "http://ai.example.com", model = "m") } }),
            scene("tasks-key", SettingsScene(SettingsPlace.TASKS) { taskAi(EndpointForm(EndpointPreset.DEEPSEEK)) }),
            scene("tasks-question", SettingsScene(SettingsPlace.TASKS) { taskAi(EndpointForm(EndpointPreset.DEEPSEEK), key = true).apply { open(4) } }),
            scene("tasks-test", SettingsScene(SettingsPlace.TASKS) { taskAi(EndpointForm(), key = true).apply { open(3) } }),
            scene("tasks-no-pictures", SettingsScene(SettingsPlace.TASKS) { taskAi(custom, key = true, found = false to true) }),
            scene("tasks-no-actions", SettingsScene(SettingsPlace.TASKS) { taskAi(custom, key = true, found = true to false) }),
            scene("tasks-ready", SettingsScene(SettingsPlace.TASKS, tasks = ::allSet)),
            scene("tasks-not-agreed", SettingsScene(SettingsPlace.TASKS) { taskAi(EndpointForm(), key = true, found = true to true) }),
            scene("tune", SettingsScene(SettingsPlace.TUNE)),
            scene("tune-set", SettingsScene(SettingsPlace.TUNE, settings = mira.copy(jpegQuality = 55, maxFrameLongSide = 1024, screenFps = 0.5f), tasks = ::allSet)),
            scene("info", SettingsScene(SettingsPlace.INFO)),
            scene("info-tasks", SettingsScene(SettingsPlace.INFO, tasks = ::allSet)),
        )
}
