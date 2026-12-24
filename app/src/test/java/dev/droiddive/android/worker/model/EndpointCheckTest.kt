package dev.droiddive.android.worker.model

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointCheckTest {
    private val zero = "{\"completion_tokens_details\":{\"reasoning_tokens\":0}}"
    private val many = "{\"completion_tokens_details\":{\"reasoning_tokens\":300}}"
    private val rejected = FakeEndpoint.reply(400, "{\"error\":{\"message\":\"unsupported\"}}")

    private fun run(answer: (JsonObject) -> MockResponse): Pair<CheckOutcome, List<JsonObject>> =
        FakeEndpoint(answer).use { server ->
            val client = ChatCompletionsClient(server.endpoint(), "k", ThinkingControl.NOT_SENT, timeoutMs = 5_000)
            val outcome = runBlocking { EndpointCheck(server.endpoint(), client) { TestPicture("48213", byteArrayOf(1)) }.run() }
            assertTrue(server.seen.size <= EndpointCheck.MAX_REQUESTS)
            outcome to server.seen.map { it.body }
        }

    private fun result(answer: (JsonObject) -> MockResponse) = (run(answer).first as CheckOutcome.Finished).result

    /** A capable model; [tools] answers the requests that offer a tool. */
    private fun able(tools: (JsonObject) -> MockResponse): (JsonObject) -> MockResponse =
        { if (it.hasTools) tools(it) else FakeEndpoint.text("The code is 48213.") }

    private val JsonObject.sendsNoThinkingField get() = effort == null && "thinking" !in this

    @Test
    fun confirmedOffEndsTheTestEarly() {
        val (outcome, seen) = run(able { FakeEndpoint.tap(usage = zero) })
        assertEquals(
            CheckResult(true, true, true, ThinkingControl.DISABLED, ThinkingEvidence.CONFIRMED_OFF),
            (outcome as CheckOutcome.Finished).result,
        )
        assertEquals(3, seen.size)
    }

    @Test
    fun ignoredOffFieldLosesToAcceptedLow() {
        val result = result(able { FakeEndpoint.tap(usage = many) })
        assertEquals(ThinkingControl.EFFORT_LOW, result.thinking)
        assertEquals(ThinkingEvidence.LOW_ACCEPTED, result.evidence)
    }

    @Test
    fun ignoredOffFieldIsNotConfirmedWhenLowIsRefused() {
        val answers =
            listOf(
                FakeEndpoint.tap(usage = many),
                FakeEndpoint.tap(),
                FakeEndpoint.tap(extra = ",\"reasoning_content\":\"hm\"", usage = zero),
            )
        for (answer in answers) {
            val result = result(able { if (it.effort == "low") rejected else answer })
            assertEquals(ThinkingControl.DISABLED, result.thinking)
            assertEquals(ThinkingEvidence.NOT_CONFIRMED, result.evidence)
        }
    }

    @Test
    fun noThinkingFieldAccepted() {
        val result = result(able { if (it.sendsNoThinkingField) FakeEndpoint.tap() else rejected })
        assertEquals(ThinkingControl.NOT_SENT, result.thinking)
        assertEquals(ThinkingEvidence.NONE_ACCEPTED, result.evidence)
    }

    @Test
    fun worstCaseStaysWithinEightRequests() {
        var autoCalls = 0
        val (outcome, seen) =
            run {
                when {
                    it.hasImage || it.toolChoice == "required" -> rejected
                    it.hasTools -> if (!it.sendsNoThinkingField) rejected else if (autoCalls++ == 0) FakeEndpoint.reply(200, "{}") else FakeEndpoint.tap()
                    else -> FakeEndpoint.text("ready")
                }
            }
        val result = (outcome as CheckOutcome.Finished).result
        assertFalse(result.readsImages)
        assertFalse(result.forcedToolWorks)
        assertTrue(result.callsTools)
        assertEquals(8, seen.size)
    }

    @Test
    fun temporaryErrorsAreNeverSavedAsAMissingAbility() {
        for (broken in listOf(FakeEndpoint.reply(429, "{}"), FakeEndpoint.reply(503, "{}"), FakeEndpoint.reply(200, "{}"))) {
            assertTrue(run(able { if (it.sendsNoThinkingField) FakeEndpoint.tap() else broken }).first is CheckOutcome.Failed)
            assertTrue(run(able { broken }).first is CheckOutcome.Failed)
        }
        // An answer without the expected call says nothing about the thinking field either.
        assertTrue(run(able { if (it.sendsNoThinkingField) FakeEndpoint.tap() else FakeEndpoint.text("?") }).first is CheckOutcome.Failed)
    }

    @Test
    fun oneBadAnswerToTheToolTestIsRepeated() {
        for (bad in listOf(FakeEndpoint.reply(200, "{}"), FakeEndpoint.text("Tapping Open"))) {
            var calls = 0
            assertTrue(result(able { if (calls++ == 0) bad else FakeEndpoint.tap(usage = zero) }).callsTools)
        }
    }

    @Test
    fun textOnlyModelIsToldApartFromAWrongModelName() {
        assertFalse(result { if (it.hasTools || it.hasImage) rejected else FakeEndpoint.text("ready") }.callsTools)
        val (outcome, seen) = run { rejected }
        assertTrue(outcome is CheckOutcome.Failed)
        assertEquals(4, seen.size)
    }

    @Test
    fun wrongCodeMeansNoImageSupport() {
        assertFalse(result { if (it.hasTools) FakeEndpoint.tap() else FakeEndpoint.text("I see no picture") }.readsImages)
    }

    @Test
    fun actionInFreeTextOrOnTheWrongControlIsNotAToolCall() {
        assertFalse(result(able { FakeEndpoint.text("tap(e2)") }).callsTools)
        assertFalse(result(able { FakeEndpoint.tap(id = "e1") }).callsTools)
    }

    @Test
    fun badKeyStopsAfterOneRequest() {
        val (outcome, seen) = run { FakeEndpoint.reply(401, "{}") }
        assertTrue(outcome is CheckOutcome.Failed)
        assertEquals(1, seen.size)
    }
}
