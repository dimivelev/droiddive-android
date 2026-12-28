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
import dev.droiddive.android.worker.model.ThinkingControl
import dev.droiddive.android.worker.model.ThinkingEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsLookTest {
    private val good = CheckResult(true, true, true, ThinkingControl.EFFORT_LOW, ThinkingEvidence.LOW_ACCEPTED)
    private val ready = TaskAi(chosen = true, host = "opencode.ai", hasKey = true, check = good, allowed = true)

    private fun words(line: SettingsLine, settings: AppSettings = AppSettings(), tasks: TaskAi = TaskAi()) =
        lineWords(line, settings, tasks).let { "${it.lead} ${it.value}" }

    @Test
    fun everySettingReadsAsASentence() {
        assertEquals("It speaks with the voice Zephyr", words(SettingsLine.VOICE))
        assertEquals("It answers fast, without extra thought", words(SettingsLine.THINKING))
        assertEquals("It speaks up only when you talk to it", words(SettingsLine.SPEAK_UP))
        assertEquals("It stays out of banking, payment and password apps", words(SettingsLine.SAFETY))
        assertEquals("It may go into every app, banking too", words(SettingsLine.SAFETY, AppSettings(strictSafety = false)))
        assertEquals("It asks you first before important steps", words(SettingsLine.ASK))
        assertEquals("It asks you first never", words(SettingsLine.ASK, AppSettings(askFirst = AskFirst.NEVER)))
        assertEquals("It always keeps in mind nothing yet", words(SettingsLine.NOTES))
        assertEquals("It always keeps in mind “My name is Mira”", words(SettingsLine.NOTES, AppSettings(customInstructions = " My name\nis Mira ")))
        assertEquals(ThinkingLevel.entries.size, ThinkingLevel.entries.map { words(SettingsLine.THINKING, AppSettings(thinkingLevel = it)) }.toSet().size)
    }

    @Test
    fun geminiOnlyStopsSeeingTheScreenOnceTheUserAgreed() {
        val eager = AppSettings(proactiveVideo = true)
        assertTrue(words(SettingsLine.SPEAK_UP, eager, ready).endsWith("only when you talk to it"))
        assertTrue(words(SettingsLine.SPEAK_UP, eager, ready.copy(allowed = false)).endsWith("also when the screen changes"))
        assertFalse(ready.copy(hasKey = false).inUse)
    }

    @Test
    fun theSecondAiSaysWhatItStillNeeds() {
        assertEquals(TaskNeed.PROVIDER, TaskAi().need)
        assertEquals(TaskNeed.PROVIDER, ready.copy(host = null).need)
        assertEquals(TaskNeed.KEY, ready.copy(hasKey = false).need)
        assertEquals(TaskNeed.OTHER_MODEL, ready.copy(check = good.copy(callsTools = false)).need)
        val blind = ready.copy(check = good.copy(readsImages = false))
        assertEquals(TaskNeed.OTHER_MODEL, blind.need)
        assertEquals(TaskNeed.NOTHING, blind.copy(form = EndpointForm(controlsOnly = true)).need)
        // The test may be skipped, but the line says so.
        assertEquals(TaskNeed.NOTHING, ready.copy(check = null).need)
        assertEquals("OpenCode Go, not tested yet", taskLine(ready.copy(check = null)).value)
        assertEquals("OpenCode Go is ready", taskLine(ready).value)
        assertEquals("Nothing chosen is no fault", Ground.QUIET, taskLine(TaskAi()).ground)
        assertEquals(Ground.RED, taskLine(blind).ground)
    }

    @Test
    fun aWrongKeySaysWhatIsWrong() {
        val key = AppSettings.API_KEY_PREFIX + "-not-a-real-key".repeat(3)
        assertNull(geminiKeyProblem(""))
        assertNull(geminiKeyProblem(" $key\n"))
        assertNull(geminiKeyProblem("AQ.made-up-key-made-up-key"))
        val problems = listOf("https://aistudio.google.com", "AIzaShort", "sk-something-else-entirely", key.replaceRange(20, 21, " "), key.repeat(12))
        problems.forEach { assertNotNull(it, geminiKeyProblem(it)) }
        assertEquals("Every mistake has its own words", problems.size, problems.map(::geminiKeyProblem).toSet().size)
    }

    @Test
    fun recommendedLeavesEverythingElseAlone() {
        val mine = AppSettings(voiceName = "Leda", strictSafety = false, jpegQuality = 50, maxFrameLongSide = 768, screenFps = 0.5f)
        assertEquals(AppSettings(voiceName = "Leda", strictSafety = false), mine.withRecommendedPictures())
        val custom = EndpointForm(EndpointPreset.CUSTOM, "https://a.example", "m", headers = "X-Title: a", controlsOnly = true)
        assertEquals(EndpointForm(EndpointPreset.CUSTOM, "https://a.example", "m"), custom.recommended())
        assertEquals(EndpointForm(), EndpointForm(model = "other", thinking = ThinkingControl.NOT_SENT).recommended())
    }

    @Test
    fun theSignsFollowTheChoice() {
        val voices = SettingsValidation.VOICES.map { lineWords(SettingsLine.VOICE, AppSettings(voiceName = it), TaskAi()).signal }
        assertEquals(voices.size, voices.toSet().size)
        assertEquals(Signal.OPEN, lineWords(SettingsLine.SAFETY, AppSettings(), TaskAi(), askingAboutSafety = true).signal)
        assertEquals(Signal.tune(52f, 40f, 52f), tuneSignal(AppSettings()))
        assertEquals(Signal.tune(16f, 16f, 26f), tuneSignal(AppSettings(maxFrameLongSide = 512, jpegQuality = 40, screenFps = 0.5f)))
    }
}
