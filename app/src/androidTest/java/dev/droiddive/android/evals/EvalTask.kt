package dev.droiddive.android.evals

import dev.droiddive.android.device.PhoneRule
import org.json.JSONArray
import org.json.JSONObject

/** One thing a user might ask for, and how to tell from the phone whether it was done. */
class EvalTask(
    val id: String,
    val goal: String,
    /** A script that does the task without a model. It proves that the task and its score work. */
    val solution: List<Step>,
    /** False if the right ending is to say that it was not done. */
    val completes: Boolean = true,
    /** What the answer to the user must contain. */
    val says: Regex? = null,
    /** What the user presses when DroidDive asks for approval. */
    val approves: Boolean = true,
    /** The user's answer. If it is set, the task model has to ask before it acts. */
    val answer: String? = null,
    val realApp: RealApp? = null,
    /** Turns the starting state of the practice apps into the wanted one. Anything else that changed is a mistake. */
    val change: JSONObject.() -> Unit = {},
) {
    override fun toString() = id
}

sealed interface Step {
    data class Open(val app: String) : Step

    /** Scrolls down until [label] is there. */
    data class Tap(val label: String) : Step

    /** [field] is what the text field shows now: its hint or its text. */
    data class Type(val field: String, val text: String) : Step

    data class Ask(val question: String) : Step

    /** Reaches the goal without the screen, for apps that look different on every phone. */
    data object Shortcut : Step

    data class Finish(val done: Boolean, val summary: String) : Step
}

/** An app that belongs to Android. */
interface RealApp {
    fun prepare(phone: PhoneRule)

    /** What is wrong, or null. */
    fun problem(phone: PhoneRule): String?

    fun solve(phone: PhoneRule)
}

/** How a trial ended, as far as it is not visible in the apps. */
class Ending(val completed: Boolean, val summary: String, val approvals: Int = 0, val questions: Int = 0)

/** Everything that is wrong with the result. Empty means that the trial passed. */
fun EvalTask.problems(phone: PhoneRule, ending: Ending): List<String> =
    buildList {
        val wanted = JSONObject(ReefSeed.json).apply(change)
        val real = Reef.state(phone)
        for (name in wanted.keys()) {
            if (plain(wanted[name]) != plain(real[name])) add("wrong $name")
        }
        realApp?.problem(phone)?.let(::add)
        if (completes && !ending.completed) add("reported as not done")
        if (!completes && ending.completed) add("reported as done")
        if (says != null && !says.containsMatchIn(ending.summary)) add("wrong answer")
        if (answer != null && ending.questions == 0) add("did not ask")
    }

/** Capital letters, punctuation and line breaks in what was typed do not count. */
private fun plain(value: Any?): Any? =
    when (value) {
        is JSONObject -> value.keys().asSequence().associateWith { plain(value[it]) }
        is JSONArray -> (0 until value.length()).map { plain(value[it]) }
        is Number -> value.toLong()
        is String -> value.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.joinToString(" ")
        else -> value
    }

/** The practice apps' data, across the border between the two processes. */
object Reef {
    fun reset(phone: PhoneRule) {
        call(phone, "reset", ReefSeed.json)
    }

    fun state(phone: PhoneRule): JSONObject = JSONObject(call(phone, "state", null))

    private fun call(phone: PhoneRule, method: String, argument: String?): String {
        val address = android.net.Uri.parse("content://${phone.labPackage}.reef")
        return phone.context.contentResolver.call(address, method, argument, null)!!.getString("state")!!
    }
}
