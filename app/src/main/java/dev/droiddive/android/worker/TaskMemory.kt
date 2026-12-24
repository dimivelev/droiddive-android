package dev.droiddive.android.worker

import kotlinx.serialization.json.JsonPrimitive

/**
 * What survives an update of the goal: the log, the limits and what the user said. Used only by
 * the task's own coroutine, except [mayHaveActed].
 */
class TaskMemory(val goal: String) {
    /** Instructions and answers of the user, as lines for the prompt. */
    val fromUser = ArrayList<String>()

    /** Only the user's own words. An address in a question by the model must not count as named by the user. */
    private val userWords = arrayListOf(goal)

    /** One line per step, written by the app. */
    val log = ArrayList<String>()

    var steps = 0
    var workedMs = 0L

    /** Requests the user turned down; the same one is not shown twice. */
    val rejected = HashSet<List<String?>>()

    /** True while the outcome of the last action is unknown. Read when the task is stopped. */
    @Volatile
    var mayHaveActed = false

    val userText: String get() = userWords.joinToString("\n")

    fun addInstruction(text: String) {
        fromUser.add(text)
        userWords.add(text)
    }

    /** [question] is the model's text, [answer] the user's. */
    fun addAnswer(question: String, answer: String) {
        fromUser.add("Asked ${JsonPrimitive(question)}, the user answered: $answer")
        userWords.add(answer)
    }
}
