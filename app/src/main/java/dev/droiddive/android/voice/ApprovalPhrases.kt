package dev.droiddive.android.voice

import java.util.Locale

/**
 * Reads a spoken answer to an approval question. Only a whole utterance that is a clear yes or no
 * counts. Anything else, including "yes, but change it", leaves the card open.
 *
 * Normalisation and languages match agent/StopPhrases.kt.
 */
object ApprovalPhrases {
    /**
     * True for a clear yes, false for a clear no, null for anything else. A question mark or any
     * digit also gives null: a question is not an answer, and digits may have been dropped from a
     * longer utterance ("yes 2" must not become "yes").
     */
    fun match(utterance: String): Boolean? {
        if (utterance.any { it in QUESTION_MARKS || it.isDigit() }) return null
        val text = normalize(utterance)
        return when (text) {
            in YES -> true
            in NO -> false
            else -> null
        }
    }

    private fun normalize(text: String): String =
        text
            .lowercase(Locale.ROOT)
            .map { if (it.isLetter()) it else ' ' }
            .joinToString("")
            .split(' ')
            .filter { it.isNotEmpty() }
            .joinToString(" ")

    private val QUESTION_MARKS = setOf('?', '\u061F', '\uFF1F')

    private val YES: Set<String> =
        setOf(
            // English
            "yes", "yeah", "yep", "yes please", "send it", "go ahead", "do it", "confirm", "approve",
            // Bulgarian
            "да", "да изпрати", "изпрати го", "давай", "потвърди",
            // German
            "ja", "mach es", "sende es", "bestätige",
            // French
            "oui", "envoie", "envoie le", "vas y", "confirme",
            // Spanish
            "sí", "envíalo", "hazlo", "adelante", "confirmo",
            // Italian
            "sì", "vai", "invialo", "conferma",
            // Portuguese
            "sim", "manda", "envia", "envie", "faz", "confirma",
        ).map { normalize(it) }.toSet()

    private val NO: Set<String> =
        setOf(
            // English
            "no", "nope", "don't", "do not", "don't send it", "do not send it", "never mind",
            // Bulgarian
            "не", "не изпращай", "откажи",
            // German
            "nein", "nicht", "nicht senden",
            // French
            "non", "n envoie pas", "ne l envoie pas",
            // Spanish
            "no lo envíes", "no lo envies",
            // Italian
            "non inviarlo",
            // Portuguese
            "não", "nao", "não envie", "não mande",
        ).map { normalize(it) }.toSet()
}
