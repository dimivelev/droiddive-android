package dev.droiddive.android.worker.model

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkerSettingsTest {
    private class MapStorage : WorkerStorage {
        val map = sortedMapOf<String, String>()

        override fun get(name: String) = map[name]

        override fun put(name: String, value: String?) {
            if (value == null) map.remove(name) else map[name] = value
        }

        override fun names() = map.keys.toSet()
    }

    private class ReversingCipher : KeyCipher {
        var works = true

        override fun encrypt(plain: String) = if (works) "v1:" + plain.reversed() else null

        override fun decrypt(payload: String) = if (works) payload.removePrefix("v1:").reversed() else null
    }

    private val storage = MapStorage()
    private val cipher = ReversingCipher()
    private val settings = WorkerSettings(storage, cipher, allowLocalHttp = true)
    private val first = EndpointForm()
    private val second = EndpointForm(EndpointPreset.CUSTOM, customUrl = "https://example.com/v1", model = "m")
    private val request = ModelRequest("s", "sys", listOf(ToolSpec("tap", "", JsonObject(emptyMap()))), "text", byteArrayOf(1))

    private fun agree() = assertTrue(settings.giveConsent(settings.consent().token))

    @Test
    fun freshInstallUsesGoAndNeedsAKey() {
        assertEquals(EndpointPreset.OPENCODE_GO, settings.form().preset)
        assertEquals(WorkerReadiness.NO_KEY, settings.readiness())
        assertFalse(settings.hasConsent())
        assertNotNull(settings.readinessMessage())
    }

    @Test
    fun formSurvivesSaving() {
        val form = second.copy(headers = "X-Title: A", extraBody = "{\"top_p\":1}", thinking = ThinkingControl.EFFORT_NONE, controlsOnly = true)
        assertNull(settings.save(form))
        assertEquals(form, settings.form())
    }

    @Test
    fun keyBelongsToItsAddress() {
        assertNull(settings.save(first, "go-key"))
        assertEquals(WorkerReadiness.READY, settings.readiness())
        assertNull(settings.save(second))
        assertEquals(WorkerReadiness.NO_KEY, settings.readiness())
        assertNull(settings.save(second, "other-key"))
        assertNull(settings.save(first))
        assertEquals(WorkerReadiness.READY, settings.readiness())
        settings.removeKey(first)
        assertFalse(settings.hasKey(first))
        assertTrue(settings.hasKey(second))
    }

    @Test
    fun keyEntryMovedToAnotherAddressIsNotUsed() {
        settings.save(first, "go-key")
        val name = storage.map.keys.single { it.startsWith("worker_key_") }
        settings.save(second, "other-key")
        val other = storage.map.keys.single { it.startsWith("worker_key_") && it != name }
        storage.map[other] = storage.map.getValue(name)
        assertFalse(settings.hasKey(second))
    }

    @Test
    fun invalidFormOrFailingKeystoreSavesNothing() {
        assertNotNull(settings.save(second.copy(customUrl = "http://example.com"), "k"))
        cipher.works = false
        assertNotNull(settings.save(second, "k"))
        assertTrue(storage.map.isEmpty())
    }

    @Test
    fun consentNamesHostAndModelAndEndsWhenTheEndpointChanges() {
        settings.save(first, "go-key")
        val consent = settings.consent()
        assertTrue("opencode.ai" in consent.text && "deepseek-v4.1-flash" in consent.text)
        assertTrue(settings.giveConsent(consent.token))
        assertTrue(settings.hasConsent())
        settings.save(first.copy(thinking = ThinkingControl.NOT_SENT))
        assertTrue(settings.hasConsent())
        listOf(second, first.copy(model = "other"), first.copy(extraBody = "{\"a\":1}")).forEach {
            settings.save(it)
            assertFalse(settings.hasConsent())
        }
        // The dialog still showed the first endpoint.
        assertFalse(settings.giveConsent(consent.token))
    }

    @Test
    fun nothingIsSentWithoutConsentOrAfterTheAddressChanges() = runBlocking {
        FakeEndpoint { FakeEndpoint.tap() }.use { a ->
            FakeEndpoint { FakeEndpoint.tap() }.use { b ->
                settings.save(a.form(), "key-a")
                assertEquals(ModelFailure.NOT_CONFIGURED, (settings.model.decide(request) as ModelReply.Failed).kind)
                assertTrue(a.seen.isEmpty())
                agree()
                assertTrue(settings.model.decide(request) is ModelReply.Action)
                assertEquals("Bearer key-a", a.seen.single().request.headers["Authorization"])

                settings.save(b.form())
                agree()
                assertEquals(ModelFailure.NOT_CONFIGURED, (settings.model.decide(request) as ModelReply.Failed).kind)
                assertTrue(b.seen.isEmpty())
            }
        }
    }

    @Test
    fun controlsOnlySendsNoScreenshotAndHasItsOwnConsent() = runBlocking {
        FakeEndpoint { FakeEndpoint.tap() }.use { server ->
            settings.save(server.form().copy(controlsOnly = true), "k")
            val narrow = settings.consent()
            assertTrue("no screenshots are sent" in narrow.text && "Screenshots and" !in narrow.text)
            agree()
            assertTrue(settings.model.decide(request) is ModelReply.Action)
            assertFalse(server.seen.single().body.hasImage)
            assertTrue("No picture is available" in server.seen.single().body.toString())

            // Allowing screenshots needs a new yes, also when the old dialog is still open.
            settings.save(server.form())
            assertFalse(settings.hasConsent())
            assertFalse(settings.giveConsent(narrow.token))
            assertTrue(settings.model.decide(request) is ModelReply.Failed)
            assertEquals(1, server.seen.size)
            agree()
            assertTrue(settings.model.decide(request) is ModelReply.Action)
            assertTrue(server.seen.last().body.hasImage)

            // The wider yes covers the narrower mode.
            settings.save(server.form().copy(controlsOnly = true))
            assertTrue(settings.hasConsent())
        }
    }

    @Test
    fun rateLimitDuringTheTestKeepsTheEarlierResult() = runBlocking {
        var limited = false
        FakeEndpoint { if (limited) FakeEndpoint.reply(429, "{}") else if (it.hasTools) FakeEndpoint.tap() else FakeEndpoint.text("12345") }
            .use { server ->
                val picture = { TestPicture("12345", byteArrayOf(1)) }
                settings.save(server.form(), "k")
                settings.check(picture)
                val before = settings.checkResult(server.form())
                assertNotNull(before)
                limited = true
                assertTrue(settings.check(picture) is CheckOutcome.Failed)
                assertEquals(before, settings.checkResult(server.form()))
            }
    }

    @Test
    fun testResultDecidesHowStepsAreSent() = runBlocking {
        FakeEndpoint {
            when {
                it.hasImage || it.toolChoice == "required" -> FakeEndpoint.reply(400, "{}")
                it.hasTools -> FakeEndpoint.tap()
                else -> FakeEndpoint.text("ready")
            }
        }.use { server ->
            settings.save(server.form(), "k")
            agree()
            assertTrue(settings.check { TestPicture("12345", byteArrayOf(1)) } is CheckOutcome.Finished)
            assertEquals(WorkerReadiness.NO_IMAGE_SUPPORT, settings.readiness())
            val before = server.seen.size
            assertTrue(settings.model.decide(request) is ModelReply.Failed)
            assertEquals(before, server.seen.size)

            settings.save(server.form().copy(controlsOnly = true))
            agree()
            assertTrue(settings.allowControlsOnly)
            assertEquals(WorkerReadiness.READY, settings.readiness())
            assertTrue(settings.model.decide(request) is ModelReply.Action)
            val sent = server.seen.last().body
            assertFalse(sent.hasImage)
            assertEquals("auto", sent.toolChoice)
            assertEquals("low", sent.effort)
        }
    }

    @Test
    fun modelWithoutToolCallsIsNotReady() = runBlocking {
        FakeEndpoint { FakeEndpoint.text("12345") }.use { server ->
            settings.save(server.form(), "k")
            settings.check { TestPicture("12345", byteArrayOf(1)) }
            assertEquals(WorkerReadiness.CHECK_FAILED, settings.readiness())
            settings.save(server.form("another-model"))
            assertEquals(WorkerReadiness.READY, settings.readiness())
        }
    }

    @Test
    fun redactsEverySavedKey() {
        settings.save(first, "go-key")
        settings.save(second, "go-key-longer")
        assertEquals("a [removed] b [removed]", settings.redact("a go-key b go-key-longer"))
    }
}
