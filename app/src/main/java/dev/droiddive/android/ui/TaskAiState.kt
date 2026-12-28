package dev.droiddive.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import dev.droiddive.android.worker.model.CheckOutcome
import dev.droiddive.android.worker.model.EndpointForm
import dev.droiddive.android.worker.model.EndpointPreset
import dev.droiddive.android.worker.model.EndpointResult
import dev.droiddive.android.worker.model.EndpointRules
import dev.droiddive.android.worker.model.TestPicture
import dev.droiddive.android.worker.model.ThinkingControl
import dev.droiddive.android.worker.model.WorkerSettings
import dev.droiddive.android.worker.model.drawTestPicture

/**
 * The second AI while its settings are on the screen. Fine tuning is kept at once. Another provider changes nothing until
 * [use]. A typed key stays only in memory, never in saved instance state.
 */
class TaskAiState(private val settings: WorkerSettings, private val picture: () -> TestPicture = ::drawTestPicture) {
    var saved by mutableStateOf(read())
        private set

    /** Another provider, or another address, that is not in use yet. */
    var draft by mutableStateOf<EndpointForm?>(null)
        private set

    /** Fine tuning that breaks a rule, so it is not kept yet. */
    var unkept by mutableStateOf<EndpointForm?>(null)
        private set
    var key by mutableStateOf("")
        private set

    /** The line that the user opened, or null for the one that is needed. */
    var line by mutableStateOf<Int?>(null)
        private set
    var testing by mutableStateOf(false)
        private set
    var testProblem by mutableStateOf<String?>(null)
        private set
    var keyFailure by mutableStateOf<String?>(null)
        private set

    /** The question whether this AI may see the screen, in the words that the answer is tied to. */
    var consent by mutableStateOf(settings.consent())
        private set

    val shown: EndpointForm get() = draft ?: saved.form
    val tuned: EndpointForm get() = unkept ?: saved.form
    val openLine: Int
        get() =
            when {
                testing -> TaskNeed.OTHER_MODEL.line
                draft != null -> TaskNeed.PROVIDER.line
                else -> line ?: saved.need.line
            }

    /** What is wrong with the provider on the screen. An address that nobody has begun to write is not a mistake. */
    val problem: String?
        get() = shown.takeUnless { it.preset == EndpointPreset.CUSTOM && it.customUrl.isBlank() && it.model.isBlank() }?.let(::problemOf)
    val canUse: Boolean get() = problemOf(shown) == null
    val tuneProblem: String? get() = unkept?.let(::problemOf)
    val keyProblem: String? get() = keyFailure ?: key.takeIf { it.isNotBlank() }?.let(EndpointRules::keyProblem)

    fun refresh() {
        saved = read()
        consent = settings.consent()
    }

    fun open(number: Int) {
        if (testing) return
        draft = null
        key = ""
        line = if (number == openLine && number != saved.need.line) null else number
    }

    fun choose(preset: EndpointPreset) {
        if (testing || preset == shown.preset) return
        // The options of one provider must not follow to the next, and neither must a key.
        key = ""
        testProblem = null
        draft = if (saved.chosen && preset == saved.form.preset) null else EndpointForm(preset, customUrl = shown.customUrl)
        line = TaskNeed.PROVIDER.line
    }

    /** Only for a provider that DroidDive does not know. */
    fun write(url: String = shown.customUrl, model: String = shown.model) {
        if (url != shown.customUrl) key = ""
        draft = shown.copy(customUrl = url, model = model)
        line = TaskNeed.PROVIDER.line
    }

    fun use() {
        if (settings.save(shown) != null) return
        draft = null
        unkept = null
        testProblem = null
        refresh()
        line = if (saved.ready) afterKey() else null
    }

    fun typeKey(text: String) {
        key = text
        keyFailure = null
    }

    fun saveKey() {
        keyFailure = settings.save(saved.form, key)
        if (keyFailure != null) return
        key = ""
        testProblem = null
        refresh()
        line = afterKey()
    }

    /** The question comes once by itself, then the test. */
    private fun afterKey(): Int? = if (saved.allowed) afterAnswer() else PERMISSION_LINE

    private fun afterAnswer(): Int? = if (saved.check == null) TaskNeed.OTHER_MODEL.line else null

    /** [token] belongs to the words that were on the screen. If something changed since, the new words are shown. */
    fun allow(token: String) {
        val given = settings.giveConsent(token)
        refresh()
        line = if (given) afterAnswer() else PERMISSION_LINE
    }

    fun notNow() {
        line = afterAnswer()
    }

    fun removeKey() {
        settings.removeKey(saved.form)
        line = null
        refresh()
    }

    /** Keeps [changed] if it follows the rules, else only shows it. */
    fun tune(changed: EndpointForm) {
        testProblem = null
        unkept = if (settings.save(changed) == null) null else changed
        refresh()
    }

    fun skipTest() {
        line = null
    }

    fun workWithoutPictures() {
        tune(saved.form.copy(controlsOnly = true))
        line = null
    }

    suspend fun test() {
        if (testing) return
        testing = true
        testProblem = null
        line = TaskNeed.OTHER_MODEL.line
        try {
            testProblem = (settings.check(picture) as? CheckOutcome.Failed)?.message
        } finally {
            testing = false
            refresh()
        }
    }

    private fun problemOf(form: EndpointForm) = (settings.resolve(form) as? EndpointResult.Invalid)?.message

    private fun read(): TaskAi {
        val form = settings.form()
        return TaskAi(
            form = form,
            chosen = settings.isChosen(),
            host = (settings.resolve(form) as? EndpointResult.Valid)?.endpoint?.host,
            hasKey = settings.hasKey(form),
            check = settings.checkResult(form),
            allowed = settings.hasConsent(),
        )
    }

    companion object {
        /** The line with the question, after the ones of [TaskNeed]. */
        const val PERMISSION_LINE = 4

        /** Keeps what was typed when the phone is turned, but no key. */
        fun saver(settings: WorkerSettings): Saver<TaskAiState, Any> =
            listSaver(
                save = { listOf(it.line?.toString().orEmpty()) + it.draft.pack() + it.unkept.pack() },
                restore = { packed ->
                    TaskAiState(settings).apply {
                        line = packed[0].toIntOrNull()
                        draft = unpack(packed.subList(1, 1 + PARTS))
                        unkept = unpack(packed.subList(1 + PARTS, 1 + 2 * PARTS))
                    }
                },
            )

        private const val PARTS = 7

        private fun EndpointForm?.pack(): List<String> =
            if (this == null) List(PARTS) { "" } else listOf(preset.name, customUrl, model, headers, extraBody, thinking?.name.orEmpty(), "$controlsOnly")

        private fun unpack(parts: List<String>): EndpointForm? =
            EndpointPreset.entries.firstOrNull { it.name == parts[0] }?.let { preset ->
                EndpointForm(preset, parts[1], parts[2], parts[3], parts[4], ThinkingControl.entries.firstOrNull { it.name == parts[5] }, parts[6].toBoolean())
            }
    }
}
