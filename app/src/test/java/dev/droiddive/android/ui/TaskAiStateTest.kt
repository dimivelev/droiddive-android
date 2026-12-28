package dev.droiddive.android.ui

import androidx.compose.runtime.saveable.SaverScope
import dev.droiddive.android.worker.model.EndpointForm
import dev.droiddive.android.worker.model.EndpointPreset
import dev.droiddive.android.worker.model.KeyCipher
import dev.droiddive.android.worker.model.TestPicture
import dev.droiddive.android.worker.model.WorkerSettings
import dev.droiddive.android.worker.model.WorkerStorage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskAiStateTest {
    private val kept = mutableMapOf<String, String>()
    private val settings =
        WorkerSettings(
            object : WorkerStorage {
                override fun get(name: String) = kept[name]

                override fun put(name: String, value: String?) {
                    if (value == null) kept.remove(name) else kept[name] = value
                }

                override fun names() = kept.keys.toSet()
            },
            object : KeyCipher {
                override fun encrypt(plain: String) = plain.reversed()

                override fun decrypt(payload: String) = payload.reversed()
            },
            allowLocalHttp = false,
        )
    private val state = TaskAiState(settings) { TestPicture("none", byteArrayOf(1)) }

    private fun setUp() {
        state.use()
        state.typeKey("a-key")
        state.saveKey()
    }

    @Test
    fun setupGoesFromLineToLine() {
        assertFalse(state.saved.chosen)
        assertEquals(1, state.openLine)
        state.use()
        assertEquals(TaskNeed.KEY, state.saved.need)
        assertEquals(2, state.openLine)
        state.typeKey("a-key")
        state.saveKey()
        assertEquals("", state.key)
        assertEquals("The question comes once by itself", 4, state.openLine)
        assertFalse(settings.hasConsent())
        state.notNow()
        assertFalse(settings.hasConsent())
        assertEquals("The test is offered, not demanded", 3, state.openLine)
        assertTrue(state.saved.ready)
        state.skipTest()
        assertEquals(0, state.openLine)
    }

    @Test
    fun anotherProviderChangesNothingUntilUse() {
        setUp()
        state.typeKey("half-typed")
        state.choose(EndpointPreset.DEEPSEEK)
        assertEquals("A key must not follow to another provider", "", state.key)
        assertEquals(EndpointPreset.OPENCODE_GO, settings.form().preset)
        state.choose(EndpointPreset.OPENCODE_GO)
        assertNull(state.draft)
        state.choose(EndpointPreset.DEEPSEEK)
        state.use()
        assertEquals(EndpointPreset.DEEPSEEK, settings.form().preset)
        assertEquals(TaskNeed.KEY, state.saved.need)
    }

    @Test
    fun anotherLineDropsTheDraft() {
        setUp()
        state.choose(EndpointPreset.OPENROUTER)
        state.open(2)
        assertNull(state.draft)
        assertEquals(2, state.openLine)
        state.open(2)
        assertEquals(0, state.openLine)
    }

    @Test
    fun anUnknownProviderNeedsAGoodAddress() {
        state.choose(EndpointPreset.CUSTOM)
        assertNull("Nothing typed yet is no mistake", state.problem)
        assertFalse(state.canUse)
        state.write(url = "http://a.example", model = "m")
        assertNotNull(state.problem)
        state.use()
        assertFalse(settings.isChosen())
        state.write(url = "https://a.example/v1")
        assertTrue(state.canUse)
        state.use()
        assertEquals("a.example", state.saved.host)
    }

    @Test
    fun fineTuningIsKeptAtOnceIfItFollowsTheRules() {
        setUp()
        state.tune(state.tuned.copy(model = "other"))
        assertEquals("other", settings.form().model)
        state.tune(state.tuned.copy(headers = "Authorization: x"))
        assertNotNull(state.tuneProblem)
        assertEquals("", settings.form().headers)
        assertEquals("Authorization: x", state.tuned.headers)
        state.tune(state.tuned.copy(headers = "X-Title: a"))
        assertNull(state.tuneProblem)
        assertEquals("X-Title: a", settings.form().headers)
    }

    @Test
    fun aNewModelNeedsANewYes() {
        setUp()
        assertTrue(settings.giveConsent(settings.consent().token))
        state.refresh()
        assertTrue(state.saved.inUse)
        state.tune(state.tuned.copy(model = "other"))
        assertFalse(state.saved.inUse)
    }

    @Test
    fun aYesCountsOnlyForTheWordsOnTheScreen() {
        setUp()
        val old = state.consent.token
        assertTrue(state.consent.text.contains("opencode.ai"))
        state.tune(state.tuned.copy(model = "other"))
        state.allow(old)
        assertFalse(settings.hasConsent())
        assertEquals("It asks with the new words", 4, state.openLine)
        assertTrue(state.consent.text.contains("other"))
        state.allow(state.consent.token)
        assertTrue(state.saved.inUse)
        assertEquals(3, state.openLine)
    }

    @Test
    fun aBadKeyIsNotSaved() {
        state.use()
        state.typeKey("two words")
        assertNotNull(state.keyProblem)
        state.saveKey()
        assertFalse(settings.hasKey(EndpointForm()))
        assertNotNull(state.keyProblem)
    }

    @Test
    fun aTestWithoutAKeySaysThatItDidNotFinish() = runTest {
        state.use()
        state.test()
        assertNotNull(state.testProblem)
        assertFalse(state.testing)
        assertNull(state.saved.check)
    }

    @Test
    fun turningThePhoneKeepsTheDraftButNoKey() {
        setUp()
        state.choose(EndpointPreset.CUSTOM)
        state.write(url = "https://a.example", model = "m")
        state.typeKey("secret-key")
        val saver = TaskAiState.saver(settings)
        val packed = with(saver) { SaverScope { true }.save(state) }!!
        assertFalse(packed.toString().contains("secret-key"))
        val restored = saver.restore(packed)!!
        assertEquals(state.draft, restored.draft)
        assertEquals(1, restored.openLine)
        assertEquals("", restored.key)
    }
}
