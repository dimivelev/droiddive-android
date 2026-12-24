package dev.droiddive.android.agent

import java.util.Locale

/**
 * Recognizes an utterance that so far says only "stop", so actions can be cancelled without waiting
 * for the model.
 *
 * Speech arrives in fragments, so "stop the music" also matches if "stop" arrives first. That is
 * accepted: pausing early is safer than acting too long, and the model still hears the whole
 * sentence. Words that often open an unrelated sentence, such as Spanish "para", are left out.
 */
class StopPhraseDetector {
    private val utterance = StringBuilder()

    /** Adds a transcript fragment. True when the utterance so far is a stop phrase. */
    @Synchronized
    fun onFragment(fragment: String): Boolean {
        if (utterance.length > MAX_CHARS) return false
        utterance.append(fragment)
        return isStop(utterance.toString())
    }

    /** Call when the user's turn ends. */
    @Synchronized
    fun reset() = utterance.setLength(0)

    companion object {
        private const val MAX_CHARS = 64

        private val PHRASES =
            setOf(
                // English
                "stop", "stop it", "stop that", "stop now", "please stop", "stop please", "stop stop",
                "no stop", "wait stop", "cancel", "cancel that", "cancel it",
                // Bulgarian
                "спри", "стоп", "спри се", "спри веднага", "откажи",
                // German, French, Spanish, Italian, Portuguese
                "stopp", "halt", "abbrechen", "arrête", "arrete", "arrêtez", "annule",
                "detente", "detén", "cancela", "fermati", "annulla",
            )

        fun isStop(text: String): Boolean =
            text
                .lowercase(Locale.ROOT)
                .map { if (it.isLetter()) it else ' ' }
                .joinToString("")
                .split(' ')
                .filter { it.isNotEmpty() }
                .joinToString(" ") in PHRASES
    }
}
