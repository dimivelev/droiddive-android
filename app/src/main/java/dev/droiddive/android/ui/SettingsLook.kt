package dev.droiddive.android.ui

import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.data.AskFirst
import dev.droiddive.android.data.SettingsValidation
import dev.droiddive.android.data.ThinkingLevel
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.Signal
import dev.droiddive.android.worker.model.CheckResult
import dev.droiddive.android.worker.model.EndpointForm
import dev.droiddive.android.worker.model.EndpointPreset
import dev.droiddive.android.worker.model.ThinkingEvidence

/* What the settings mean and how they read. No drawing here. */

enum class SettingsPlace { HOME, GEMINI, TASKS, TUNE, INFO }

/** The lines of the first page that open in place. */
enum class SettingsLine { VOICE, THINKING, SPEAK_UP, SAFETY, ASK, NOTES }

/** What is still missing before the second AI can do tasks. The numbers are the lines of its page. */
enum class TaskNeed(val line: Int) { NOTHING(0), PROVIDER(1), KEY(2), OTHER_MODEL(3) }

/** Everything the pages need to know about the second AI. */
data class TaskAi(
    /** What is saved. */
    val form: EndpointForm = EndpointForm(),
    /** False until the user has chosen a provider. [form] is only a suggestion then. */
    val chosen: Boolean = false,
    /** Where the saved address leads, or null if it is not valid. */
    val host: String? = null,
    val hasKey: Boolean = false,
    val check: CheckResult? = null,
    /** The user agreed that this AI may see the screen. Until then Gemini sees it, and does what it is asked itself. */
    val allowed: Boolean = false,
) {
    val need: TaskNeed
        get() =
            when {
                !chosen || host == null -> TaskNeed.PROVIDER
                !hasKey -> TaskNeed.KEY
                check != null && (!check.callsTools || (!check.readsImages && !form.controlsOnly)) -> TaskNeed.OTHER_MODEL
                else -> TaskNeed.NOTHING
            }
    val ready: Boolean get() = need == TaskNeed.NOTHING

    /** Only then the screen goes to this AI and not to Gemini. */
    val inUse: Boolean get() = ready && allowed
    val name: String get() = if (form.preset == EndpointPreset.CUSTOM) host ?: "Another provider" else form.preset.label
}

class LineWords(val lead: String, val value: String, val signal: Signal)

val THINKING_WORDS =
    listOf(
        Triple(ThinkingLevel.MINIMAL, "Fast", "The quickest replies. Recommended."),
        Triple(ThinkingLevel.LOW, "A little thought", "Slightly slower."),
        Triple(ThinkingLevel.MEDIUM, "Some thought", "For questions with a few parts."),
        Triple(ThinkingLevel.HIGH, "Deep thought", "The slowest, for hard questions."),
    )

val PICTURE_SIZES = listOf(768, 1024, 1280)

fun lineWords(line: SettingsLine, settings: AppSettings, tasks: TaskAi, askingAboutSafety: Boolean = false): LineWords =
    when (line) {
        SettingsLine.VOICE ->
            LineWords("It speaks with the voice", settings.voiceName, Signal.voice(SettingsValidation.VOICES.indexOf(settings.voiceName).coerceAtLeast(0)))
        SettingsLine.THINKING ->
            LineWords(
                "It answers",
                when (settings.thinkingLevel) {
                    ThinkingLevel.MINIMAL -> "fast, without extra thought"
                    ThinkingLevel.LOW -> "after a little thought"
                    ThinkingLevel.MEDIUM -> "after some thought"
                    ThinkingLevel.HIGH -> "after deep thought"
                },
                Signal.thinkingLevel(settings.thinkingLevel.ordinal),
            )
        SettingsLine.SPEAK_UP ->
            if (settings.proactiveVideo && !tasks.inUse) {
                LineWords("It speaks up", "also when the screen changes", Signal.MOUTH)
            } else {
                LineWords("It speaks up", "only when you talk to it", Signal.SHUT)
            }
        SettingsLine.SAFETY ->
            if (settings.strictSafety) {
                LineWords("It stays out of", "banking, payment and password apps", if (askingAboutSafety) Signal.OPEN else Signal.DOORS)
            } else {
                LineWords("It may go into", "every app, banking too", Signal.OPEN)
            }
        SettingsLine.ASK ->
            when (settings.askFirst) {
                AskFirst.NEVER -> LineWords("It asks you first", "never", Signal.OPEN)
                AskFirst.IMPORTANT -> LineWords("It asks you first", "before important steps", Signal.APPROVE)
                AskFirst.ALWAYS -> LineWords("It asks you first", "before every risky-looking step", Signal.APPROVE)
            }
        SettingsLine.NOTES -> {
            val notes = settings.customInstructions.trim().replace(Regex("\\s+"), " ")
            LineWords(
                "It always keeps in mind",
                when {
                    notes.isEmpty() -> "nothing yet"
                    notes.length > 60 -> "“${notes.take(58).trimEnd()}…”"
                    else -> "“$notes”"
                },
                Signal.notes(notes.length.coerceAtMost(90)),
            )
        }
    }

/** The line on the first page that leads to the second AI. */
class TaskLine(val lead: String, val value: String, val ground: Ground, val signal: Signal)

fun taskLine(tasks: TaskAi): TaskLine =
    when (tasks.need) {
        TaskNeed.NOTHING ->
            TaskLine(
                "A second AI does whole tasks",
                if (tasks.check == null) "${tasks.name}, not tested yet" else "${tasks.name} is ready",
                Ground.QUIET,
                if (tasks.check == null) Signal.UNVERIFIED else Signal.DONE,
            )
        TaskNeed.PROVIDER ->
            if (tasks.chosen) {
                TaskLine("A second AI can do whole tasks", "Fix its address or model", Ground.YELLOW, Signal.ASKING)
            } else {
                TaskLine("A second AI can do whole tasks", "Set it up", Ground.QUIET, Signal.OFF)
            }
        TaskNeed.KEY -> TaskLine("A second AI can do whole tasks", "Add its key", Ground.YELLOW, Signal.KEY)
        TaskNeed.OTHER_MODEL -> TaskLine("A second AI can do whole tasks", "It can’t work like this yet", Ground.RED, Signal.TASK_FAILED)
    }

/** Why [typed] cannot be a Gemini key, or null. Nothing typed is not a mistake. */
fun geminiKeyProblem(typed: String): String? =
    when (keyIssue(typed)) {
        null, SetupIssue.NOTHING_COPIED -> null
        SetupIssue.WEB_ADDRESS -> "That is a web address. A key starts with “AQ.” or “AIza”."
        SetupIssue.CUT_SHORT -> "The key looks cut off. Copy the whole key again."
        else ->
            when {
                AppSettings.API_KEY_PREFIXES.none { typed.trim().startsWith(it) } -> "This doesn’t look like a Gemini key. They start with “AQ.” or “AIza”."
                typed.trim().any { it.isWhitespace() } -> "There is a space inside the key. Copy it again."
                else -> "This key can’t be right. Copy the whole key again."
            }
    }

/** The end of the sentence "The last test found ...". */
fun testWords(check: CheckResult?, controlsOnly: Boolean): String =
    when {
        check == null -> "nothing, it hasn’t run"
        !check.callsTools -> "it can’t use a phone"
        !check.readsImages -> if (controlsOnly) "it works, without pictures" else "it can’t read pictures"
        else -> "it can do tasks"
    }

fun testReport(check: CheckResult?): String {
    if (check == null) return "See whether this AI can read a picture and operate a phone before you rely on it."
    if (!check.callsTools) return "It never gave a usable action, so it can’t operate the phone."
    val able =
        if (check.readsImages) "It answers, reads pictures and can operate the phone." else "It answers and can operate the phone, but it can’t read pictures."
    val thinking =
        when (check.evidence) {
            ThinkingEvidence.CONFIRMED_OFF -> "Thinking is off."
            ThinkingEvidence.LOW_ACCEPTED -> "Low thinking is accepted."
            ThinkingEvidence.NOT_CONFIRMED -> "It may still think before each step, so steps may be slow."
            ThinkingEvidence.NONE_ACCEPTED -> "It took no thinking setting, so steps may be slow."
        }
    return "$able $thinking"
}

/** The picture settings that DroidDive recommends. Everything else stays. */
fun AppSettings.withRecommendedPictures() =
    copy(
        screenFps = AppSettings.DEFAULT_SCREEN_FPS,
        jpegQuality = AppSettings.DEFAULT_JPEG_QUALITY,
        maxFrameLongSide = AppSettings.DEFAULT_FRAME_LONG_SIDE,
    )

/** The same provider with nothing changed about it. A provider DroidDive doesn't know keeps its model. */
fun EndpointForm.recommended() = EndpointForm(preset, customUrl, preset.model.ifEmpty { model })

/** The three levels show size, sharpness and how often Gemini looks. */
fun tuneSignal(settings: AppSettings): Signal {
    fun level(value: Int, from: Int, to: Int) = 16 + 36f * (value - from).coerceIn(0, to - from) / (to - from)
    return Signal.tune(
        level(settings.maxFrameLongSide, PICTURE_SIZES.first(), PICTURE_SIZES.last()),
        level(settings.jpegQuality, AppSettings.MIN_JPEG_QUALITY, AppSettings.MAX_JPEG_QUALITY),
        if (settings.screenFps >= AppSettings.DEFAULT_SCREEN_FPS) 52f else 26f,
    )
}
