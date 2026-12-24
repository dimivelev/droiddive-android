package dev.droiddive.android.worker.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointRulesTest {
    private fun custom(url: String, headers: String = "", body: String = "") =
        EndpointForm(EndpointPreset.CUSTOM, customUrl = url, model = "m", headers = headers, extraBody = body)

    private fun resolve(form: EndpointForm, debug: Boolean = false) = EndpointRules.resolve(form, debug)

    private fun valid(form: EndpointForm, debug: Boolean = false) = (resolve(form, debug) as EndpointResult.Valid).endpoint

    private fun assertRefused(form: EndpointForm, debug: Boolean = false) =
        assertTrue("$form", resolve(form, debug) is EndpointResult.Invalid)

    @Test
    fun everyPresetIsValidAndGoIsTheDefault() {
        val go = valid(EndpointForm())
        assertEquals("https://opencode.ai/inference/go/openai/v1/chat/completions", go.completionsUrl.toString())
        assertEquals("deepseek-v4.1-flash", go.model)
        assertEquals(ThinkingControl.EFFORT_LOW, go.preset.defaultThinking)
        EndpointPreset.entries.filter { it != EndpointPreset.CUSTOM }.forEach { valid(EndpointForm(it)) }
        assertEquals("https://api.deepseek.com/chat/completions", valid(EndpointForm(EndpointPreset.DEEPSEEK)).completionsUrl.toString())
    }

    @Test
    fun httpIsRefusedExceptToThisMachineInDebugBuilds() {
        listOf("http://example.com/v1", "http://192.168.1.5/v1", "http://localhost.example.com").forEach {
            assertRefused(custom(it), debug = true)
        }
        listOf("http://localhost:8080/v1", "http://127.0.0.1:1", "http://10.0.2.2/v1").forEach {
            assertRefused(custom(it), debug = false)
            valid(custom(it), debug = true)
        }
    }

    @Test
    fun addressesWithExtraPartsAreRefused() {
        listOf(
            "", "example.com/v1", "ftp://example.com", "https://user@example.com/v1", "https://u:p@example.com/v1",
            "https://example.com/v1?key=1", "https://example.com/v1#x", "https://example.com/v1?",
        ).forEach { assertRefused(custom(it)) }
    }

    @Test
    fun addressIsMadeCanonicalButKeepsWhatAKeyIsBoundTo() {
        val base = valid(custom("https://Example.com/v1"))
        listOf("https://example.com:443/v1/", " https://example.com/v1/chat/completions ").forEach {
            assertEquals(base.keyId, valid(custom(it)).keyId)
        }
        listOf("https://example.com/v2", "https://example.com:8443/v1", "https://api.example.com/v1").forEach {
            assertNotEquals(base.keyId, valid(custom(it)).keyId)
        }
    }

    @Test
    fun reservedAndSecretHeadersAreRefused() {
        listOf(
            "Authorization: x", "authorization: x", "HOST: x", "Cookie: a=b", "Content-Type: text/plain",
            "User-Agent: Other", "X-OpenCode-Session: 1", "x-api-key: abc", "Proxy-Authorization: x",
            "no colon", "Bad Name: x", "Empty:", "A: 1\na: 2",
        ).forEach { assertRefused(custom("https://example.com", headers = it)) }
        assertEquals(
            mapOf("HTTP-Referer" to "https://a.example", "X-Title" to "App"),
            valid(custom("https://example.com", headers = "HTTP-Referer: https://a.example\n\nX-Title: App")).headers,
        )
    }

    @Test
    fun reservedBodyFieldsAreRefused() {
        listOf("model", "models", "messages", "tools", "tool_choice", "stream", "thinking", "reasoning", "reasoning_effort")
            .forEach { assertRefused(custom("https://example.com", body = "{\"$it\": 1}")) }
        listOf("[]", "3", "{", "text").forEach { assertRefused(custom("https://example.com", body = it)) }
        assertRefused(EndpointForm(EndpointPreset.OPENROUTER, extraBody = "{\"provider\": {}}"))
        val routed = valid(EndpointForm(EndpointPreset.OPENROUTER, extraBody = "{\"top_p\": 0.5}"))
        assertEquals(setOf("provider", "top_p"), routed.extraBody.keys)
    }

    @Test
    fun secretsInTheBodyAreRefusedAtAnyDepth() {
        listOf("api_key", "apiKey", "X-API-Key", "key", "token", "access_token", "client_secret", "password", "Authorization").forEach {
            assertRefused(custom("https://example.com", body = "{\"$it\": \"x\"}"))
            assertRefused(custom("https://example.com", body = "{\"a\": [{\"$it\": \"x\"}]}"))
        }
        listOf("max_tokens", "max_completion_tokens", "prompt_cache_key", "top_k").forEach {
            valid(custom("https://example.com", body = "{\"$it\": 1}"))
        }
    }

    @Test
    fun keyCheckAcceptsAnyProviderFormat() {
        assertNull(EndpointRules.keyProblem(" oc-short_1 "))
        listOf("", "  ", "a b", "a\nb", "schl\u00fcssel").forEach { assertNotNull(EndpointRules.keyProblem(it)) }
    }
}
