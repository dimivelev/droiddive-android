package dev.droiddive.android.worker.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class ChatCompletionsClientTest {
    private var fake: FakeEndpoint? = null
    private val tap = ToolSpec("tap", "Tap.", JsonObject(emptyMap()))

    private fun server(answer: (JsonObject) -> MockResponse) = FakeEndpoint(answer).also { fake = it }

    private fun FakeEndpoint.client(timeoutMs: Long = 5_000, sendImages: Boolean = true) =
        ChatCompletionsClient(
            endpoint(form().copy(headers = "X-Title: App", extraBody = "{\"top_p\":0.5}")),
            KEY,
            ThinkingControl.EFFORT_LOW,
            sendImages = sendImages,
            timeoutMs = timeoutMs,
            backoffMs = listOf(1, 1),
        )

    private fun request(image: ByteArray? = byteArrayOf(1, 2, 3)) =
        ModelRequest("session-1", "system text", listOf(tap), "SCREEN-TEXT", image)

    private fun ModelReply.failure() = this as ModelReply.Failed

    @After
    fun close() {
        fake?.close()
    }

    @Test
    fun sendsOneSelfContainedStepAndReadsTheCall() = runBlocking {
        val server = server { FakeEndpoint.tap() }
        val reply = server.client().decide(request()) as ModelReply.Action
        assertEquals("tap", reply.call.name)
        assertEquals(JsonPrimitive("e2"), reply.call.arguments["element_id"])
        assertEquals(0, reply.ignoredCalls)

        val seen = server.seen.single()
        assertEquals("/v1/chat/completions", seen.request.url.encodedPath)
        assertEquals("Bearer $KEY", seen.request.headers["Authorization"])
        assertTrue(seen.request.headers["User-Agent"]!!.startsWith("DroidDive-Android/"))
        assertEquals("App", seen.request.headers["X-Title"])
        assertNull(seen.request.headers["x-opencode-session"])
        assertFalse(KEY in seen.body.toString())
        assertEquals("low", seen.body.effort)
        assertEquals("required", seen.body.toolChoice)
        assertEquals(JsonPrimitive(0.5), seen.body["top_p"])
        assertTrue("data:image/jpeg;base64,AQID" in seen.body.toString())
    }

    @Test
    fun openCodeGetsTheTaskSessionAndAnHonestUserAgent() = runBlocking {
        var sent: okhttp3.Request? = null
        // Answers inside the app, so nothing reaches the network.
        val offline =
            OkHttpClient.Builder().addInterceptor { chain ->
                sent = chain.request()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(401).message("")
                    .body("{}".toResponseBody()).build()
            }.build()
        val go = (EndpointRules.resolve(EndpointForm(), allowLocalHttp = false) as EndpointResult.Valid).endpoint
        ChatCompletionsClient(go, KEY, ThinkingControl.EFFORT_LOW, http = offline).decide(request())
        assertEquals("session-1", sent!!.header("x-opencode-session"))
        assertEquals(ChatCompletionsClient.USER_AGENT, sent!!.header("User-Agent"))
        assertEquals("https://opencode.ai/inference/go/openai/v1/chat/completions", sent!!.url.toString())
    }

    @Test
    fun imageIsLeftOutWhenTheEndpointCannotReadIt() = runBlocking {
        val server = server { FakeEndpoint.tap() }
        server.client(sendImages = false).decide(request())
        assertFalse(server.seen.single().body.hasImage)
    }

    @Test
    fun furtherCallsAreCountedNotReturned() = runBlocking {
        val calls = FakeEndpoint.call("tap", "{}") + "," + FakeEndpoint.call("tap", "{}")
        val server = server { FakeEndpoint.message("\"tool_calls\":[$calls]") }
        assertEquals(1, (server.client().decide(request()) as ModelReply.Action).ignoredCalls)
    }

    @Test
    fun forcedToolCallRejectedFallsBackToAuto() = runBlocking {
        val server =
            server {
                if (it.toolChoice == "required") {
                    FakeEndpoint.reply(400, "{\"error\":{\"message\":\"tool_choice not supported\"}}")
                } else {
                    FakeEndpoint.tap()
                }
            }
        val client = server.client()
        assertTrue(client.decide(request()) is ModelReply.Action)
        assertTrue(client.decide(request()) is ModelReply.Action)
        assertEquals(listOf("required", "auto", "auto"), server.seen.map { it.body.toolChoice })
    }

    @Test
    fun redirectIsNotFollowed() = runBlocking {
        val other = FakeEndpoint { FakeEndpoint.tap() }
        val server = server { FakeEndpoint.reply(307, "", "Location" to other.url + "/chat/completions") }
        assertEquals(ModelFailure.UNSUPPORTED, server.client().decide(request()).failure().kind)
        assertTrue(other.seen.isEmpty())
        other.close()
    }

    @Test
    fun temporaryFailuresAreRetriedTwice() = runBlocking {
        for ((code, kind) in listOf(503 to ModelFailure.NETWORK, 429 to ModelFailure.RATE_LIMIT)) {
            val server = server { FakeEndpoint.reply(code, "{\"error\":{\"message\":\"rate limit reached\"}}") }
            assertEquals(kind, server.client().decide(request()).failure().kind)
            assertEquals(3, server.seen.size)
            server.close()
        }
    }

    @Test
    fun timeoutIsRetriedThenReportedAsNetwork() = runBlocking {
        val server = server { MockResponse.Builder().headersDelay(3, TimeUnit.SECONDS).build() }
        assertEquals(ModelFailure.NETWORK, server.client(timeoutMs = 150).decide(request()).failure().kind)
        assertEquals(3, server.seen.size)
    }

    @Test
    fun accountProblemsFailAtOnce() = runBlocking {
        val cases =
            listOf(
                Triple(401, "invalid key", ModelFailure.AUTH),
                Triple(403, "model not allowed", ModelFailure.AUTH),
                Triple(402, "", ModelFailure.PLAN_LIMIT),
                Triple(401, "Insufficient balance", ModelFailure.PLAN_LIMIT),
                Triple(429, "GoUsageLimitError", ModelFailure.PLAN_LIMIT),
                Triple(429, "Weekly limit reached", ModelFailure.PLAN_LIMIT),
                Triple(400, "bad: usage limit", ModelFailure.UNSUPPORTED),
                Triple(404, "no such model", ModelFailure.UNSUPPORTED),
            )
        for ((code, text, kind) in cases) {
            val server = server { FakeEndpoint.reply(code, "{\"error\":{\"message\":\"$text\"}}") }
            assertEquals("$code $text", kind, server.client().decide(request()).failure().kind)
            assertEquals("$code $text", 1, server.seen.size)
            server.close()
        }
    }

    @Test
    fun errorInsideASuccessfulAnswerIsAnError() = runBlocking {
        val server = server { FakeEndpoint.reply(200, "{\"error\":{\"code\":402,\"message\":\"x\"}}") }
        assertEquals(ModelFailure.PLAN_LIMIT, server.client().decide(request()).failure().kind)
    }

    @Test
    fun unusableAnswersGetOneRetryThatSaysWhy() = runBlocking {
        val cases =
            listOf(
                FakeEndpoint.text("I would tap Open") to ModelFailure.MALFORMED,
                FakeEndpoint.message("\"tool_calls\":[${FakeEndpoint.call("fly", "{}")}]") to ModelFailure.MALFORMED,
                FakeEndpoint.message("\"tool_calls\":[${FakeEndpoint.call("tap", "{broken")}]") to ModelFailure.MALFORMED,
                FakeEndpoint.reply(200, "<html>") to ModelFailure.MALFORMED,
                FakeEndpoint.message("\"refusal\":\"no\"") to ModelFailure.REFUSED,
                FakeEndpoint.message("\"content\":\"\"", finish = "content_filter") to ModelFailure.REFUSED,
            )
        for ((answer, kind) in cases) {
            val server = server { answer }
            assertEquals(kind, server.client().decide(request()).failure().kind)
            assertEquals(2, server.seen.size)
            assertTrue("Your last answer was" in server.seen[1].body.toString())
            server.close()
        }
        var calls = 0
        val server = server { if (calls++ == 0) FakeEndpoint.text("hm") else FakeEndpoint.tap() }
        assertTrue(server.client().decide(request()) is ModelReply.Action)
    }

    @Test
    fun messagesNeverQuoteTheServer() = runBlocking {
        for (code in listOf(200, 302, 400, 401, 402, 403, 404, 429, 500)) {
            val server = server { FakeEndpoint.reply(code, "{\"error\":{\"message\":\"$KEY SCREEN-TEXT\"}}") }
            val message = server.client().decide(request()).failure().userMessage
            assertFalse(message, KEY in message || "SCREEN-TEXT" in message)
            server.close()
        }
    }

    @Test
    fun cancellingTheCallerCancelsTheCall() = runBlocking {
        val server = server { MockResponse.Builder().headersDelay(4, TimeUnit.SECONDS).build() }
        val http = ChatCompletionsClient.sharedHttp
        val job = launch(Dispatchers.Default) { server.client(timeoutMs = 20_000).decide(request()) }
        withTimeout(3_000) { while (server.seen.isEmpty()) delay(5) }
        withTimeout(1_000) { job.cancelAndJoin() }
        withTimeout(1_000) { while (http.dispatcher.runningCallsCount() > 0) delay(5) }
        assertEquals(1, server.seen.size)
    }

    private companion object {
        const val KEY = "test-worker-key"
    }
}
