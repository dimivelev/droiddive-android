package dev.droiddive.android.ui

import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.ui.design.Ground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupLookTest {
    private fun facts(vararg filled: Blank) = SetupFacts(filled.toSet(), canBeRestricted = true)

    private val all = facts(*Blank.entries.toTypedArray())
    private val key = AppSettings.API_KEY_PREFIX + "x".repeat(35)

    @Test
    fun `a new user starts with the introduction and goes through the four blanks in order`() {
        var state = SetupState.opening(facts(), started = false, firstRunDone = false)
        assertEquals(SetupStage.INTRO, state.stage)
        val filled = mutableListOf<Blank>()
        Blank.entries.forEach { blank ->
            state = state.forward(facts(*filled.toTypedArray()), firstRunDone = false)
            assertEquals(blank, state.focus)
            filled += blank
        }
        state = state.forward(all, firstRunDone = false)
        assertEquals(SetupStage.FIRST_REQUEST, state.stage)
    }

    @Test
    fun `someone who has everything never sees the page`() =
        assertFalse(SetupState.opening(all, started = false, firstRunDone = true).isOpen)

    @Test
    fun `coming back halfway starts at the first empty blank`() {
        val now = facts(Blank.KEY, Blank.MIC)
        val state = SetupState.opening(now, started = true, firstRunDone = false)
        assertEquals(Blank.ACCESSIBILITY, state.focus)
        assertEquals("Welcome back. Two blanks left", setupPanel(state, now).title)
    }

    @Test
    fun `something that was switched off is named`() {
        val now = facts(Blank.KEY, Blank.MIC, Blank.OVERLAY)
        val state = SetupState.opening(now, started = true, firstRunDone = true)
        assertEquals("Accessibility is off again", setupPanel(state, now).title)
        assertFalse("It closes when it is back on", state.check(all, firstRunDone = true).isOpen)
    }

    @Test
    fun `a switch that was left off is said when the user returns`() {
        val now = facts(Blank.KEY, Blank.MIC)
        val away = SetupState(SetupStage.FILL, Blank.ACCESSIBILITY, away = true)
        assertEquals(SetupIssue.LEFT_OFF, away.check(now, false).issue)
        assertEquals(SetupIssue.UNBLOCKED, away.copy(issue = SetupIssue.RESTRICTED).check(now, false).issue)
        assertEquals("Nothing changes while the user stays", away.copy(away = false), away.copy(away = false).check(now, false))
    }

    @Test
    fun `after Google's page pasting comes first`() {
        val state = SetupState(SetupStage.FILL, Blank.KEY, away = true).check(facts(), false)
        assertEquals(SetupAct.PASTE, setupPanel(state, facts()).buttons.first().act)
    }

    @Test
    fun `a dead key is not left by the key that is still saved`() {
        val wrongPaste = SetupState.deadKey().copy(issue = SetupIssue.WEB_ADDRESS)
        assertEquals("Nothing changes while the user stays", wrongPaste, wrongPaste.check(all, true))
        assertEquals("Another blank does not skip this", Blank.KEY, wrongPaste.choose(Blank.MIC, all, true).focus)
        val state = wrongPaste.copy(away = true).check(all, true)
        assertEquals(SetupIssue.DEAD, state.issue)
        assertEquals(SetupAct.PASTE, setupPanel(state, all).buttons.first().act)
        assertFalse(state.forward(all, true).isOpen)
    }

    @Test
    fun `Android asks for the microphone twice`() {
        val start = SetupState(SetupStage.FILL, Blank.MIC)
        val once = start.micRefused(reasonBefore = false, reasonAfter = true)
        assertEquals(SetupIssue.REFUSED, once.issue)
        assertEquals(SetupIssue.REFUSED_TWICE, once.micRefused(reasonBefore = true, reasonAfter = false).issue)
        assertEquals("The question was only closed", SetupIssue.REFUSED, start.micRefused(false, false).issue)
        assertEquals("Refused before the app was restarted", SetupIssue.REFUSED_TWICE, start.micRefused(true, false).issue)
    }

    @Test
    fun `what was copied is checked before it is saved`() {
        assertNull(keyIssue(" $key\n"))
        assertEquals(SetupIssue.NOTHING_COPIED, keyIssue(null))
        assertEquals(SetupIssue.NOTHING_COPIED, keyIssue("  "))
        assertEquals(SetupIssue.WEB_ADDRESS, keyIssue("https://aistudio.google.com/apikey"))
        assertEquals(SetupIssue.CUT_SHORT, keyIssue(key.take(9)))
        assertNull("Google's newer kind", keyIssue(" AQ." + "x".repeat(50) + "\n"))
        assertEquals(SetupIssue.CUT_SHORT, keyIssue("AQ.Ab8"))
        assertEquals(SetupIssue.NOT_A_KEY, keyIssue("milk and eggs"))
    }

    @Test
    fun `no panel shows what was copied and every empty step can wait`() {
        for (blank in Blank.entries) {
            for (issue in listOf(null) + SetupIssue.entries) {
                val panel = setupPanel(SetupState(SetupStage.FILL, blank, issue), facts())
                assertTrue("$blank $issue", panel.buttons.any { it.act == SetupAct.LATER })
                assertEquals("$blank $issue", ButtonRank.MAIN, panel.buttons.first().rank)
            }
        }
    }

    @Test
    fun `the sentence shows what is filled, open and refused`() {
        val now = facts(Blank.KEY)
        val state = SetupState(SetupStage.FILL, Blank.MIC, SetupIssue.REFUSED)
        assertEquals(listOf(Ground.BLUE, Ground.INK, Ground.QUIET, Ground.QUIET), Blank.entries.map { blankGround(it, state, now) })
        assertNull(screenGround(state, now))
        assertEquals(Ground.YELLOW, screenGround(SetupState(SetupStage.FIRST_REQUEST), all))
    }
}
