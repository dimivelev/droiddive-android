package dev.droiddive.android.worker

import kotlinx.serialization.json.JsonPrimitive

/**
 * What survives an update of the goal: the log, the limits and what the user said. Used only by
 * the task's own coroutine, except [mayHaveActed].
 */
class TaskMemory(val goal: String, ownWords: Boolean) {
    /** Instructions and answers of the user, as lines for the prompt. */
    val fromUser = ArrayList<String>()

    /** Only what the user typed. An address that a model wrote must not count as named by the user. */
    private val typed = ArrayList<String>().apply { if (ownWords) add(goal) }

    /** One line per step, written by the app. */
    val log = ArrayList<String>()

    /** What the model wrote down for its later steps. It sees no earlier screen, only this. */
    val notes = ArrayList<String>()

    /** What read_all collected. Kept whole, so that no list has to be read twice. */
    val readings = ArrayList<Reading>()

    var steps = 0
    var workedMs = 0L

    /** Requests the user turned down; the same one is not shown twice. */
    val rejected = HashSet<List<String?>>()

    /** True while the outcome of the last action is unknown. Read when the task is stopped. */
    @Volatile
    var mayHaveActed = false

    val typedText: String get() = typed.joinToString("\n")

    fun addNote(text: String) {
        val note = text.replace(SPACES, " ").trim().take(MAX_NOTE_CHARS)
        if (note.isEmpty()) return
        // Written again means still important, so it moves to the end.
        notes.remove(note)
        notes.add(note)
        if (notes.size > MAX_NOTES) notes.removeAt(0)
    }

    /** Call when [reading] is over. A list that was read again is kept once, and the oldest go first. */
    fun keep(reading: Reading) {
        readings.removeAll { it !== reading && reading.contains(it) }
        if (reading.texts.isEmpty() || readings.any { it !== reading && it.contains(reading) }) readings.remove(reading)
        while (readings.size > 1 && readings.sumOf { it.chars } > MAX_READING_CHARS) readings.removeAt(0)
    }

    fun addInstruction(text: String, ownWords: Boolean) {
        fromUser.add(text)
        if (ownWords) typed.add(text)
    }

    /** [question] is the worker model's text. */
    fun addAnswer(question: String, answer: String, ownWords: Boolean) {
        fromUser.add("Asked ${JsonPrimitive(question)}, the user answered: $answer")
        if (ownWords) typed.add(answer)
    }

    companion object {
        const val MAX_NOTES = 30
        const val MAX_NOTE_CHARS = 400
        private const val MAX_READING_CHARS = 40_000
        private val SPACES = Regex("\\s+")
    }
}
