package dev.droiddive.android.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApprovalPhrasesTest {
    @Test
    fun clearYesMatches() {
        listOf("yes", "send it", "Yes.", "  YES  ", "yeah!", "Go ahead", "да", "Изпрати го.", "ja", "oui", "sí", "sì", "sim")
            .forEach { assertEquals(it, true, ApprovalPhrases.match(it)) }
    }

    @Test
    fun clearNoMatches() {
        listOf("no", "No!", "nope", "don't", "Don't send it", "do not send it", "nein", "non", "não", "не", "no lo envíes")
            .forEach { assertEquals(it, false, ApprovalPhrases.match(it)) }
    }

    @Test
    fun anythingElseIsNull() {
        listOf("hm, what?", "yes, but change it", "yes no", "I said yes to her", "", "   ", "okay", "maybe later", "si")
            .forEach { assertNull(it, ApprovalPhrases.match(it)) }
    }

    @Test
    fun onlyWholeUtteranceCounts() {
        assertNull(ApprovalPhrases.match("yes send it to Maria"))
        assertNull(ApprovalPhrases.match("no thanks, not now"))
    }

    @Test
    fun questionIsNotAnAnswer() {
        listOf("Yes?", "да?", "no?", "yes ?", "sí？", "نعم؟", "is it yes?")
            .forEach { assertNull(it, ApprovalPhrases.match(it)) }
    }

    @Test
    fun digitsAreNotAnAnswer() {
        listOf("yes 2", "yes 50 euros", "no 3", "2 yes", "yes2")
            .forEach { assertNull(it, ApprovalPhrases.match(it)) }
    }

    @Test
    fun fragmentsDoNotApprove() {
        assertNull(ApprovalPhrases.match("yes but change it"))
        assertNull(ApprovalPhrases.match("yes, but change it"))
    }

    @Test
    fun falloIsNotAYes() {
        assertNull(ApprovalPhrases.match("fallo"))
    }
}
