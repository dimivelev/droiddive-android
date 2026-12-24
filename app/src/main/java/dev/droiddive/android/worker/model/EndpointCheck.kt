package dev.droiddive.android.worker.model

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

/** A picture with a random [code] drawn in it. The test never uses the real screen. */
class TestPicture(val code: String, val jpeg: ByteArray)

enum class ThinkingEvidence { CONFIRMED_OFF, LOW_ACCEPTED, NOT_CONFIRMED, NONE_ACCEPTED }

/** What one endpoint and model can do. Saved per [Endpoint.fingerprint]. */
data class CheckResult(
    val readsImages: Boolean,
    val callsTools: Boolean,
    val forcedToolWorks: Boolean,
    val thinking: ThinkingControl,
    val evidence: ThinkingEvidence,
)

sealed interface CheckOutcome {
    /** The endpoint answered. It may still lack something: see [CheckResult]. */
    data class Finished(val result: CheckResult) : CheckOutcome

    /** The test could not be finished. Nothing is saved, and an earlier result stays. */
    data class Failed(val message: String) : CheckOutcome
}

/** "Test connection". Makes at most [MAX_REQUESTS] requests and none of them is retried. */
class EndpointCheck(
    private val endpoint: Endpoint,
    private val client: ChatCompletionsClient,
    private val picture: () -> TestPicture,
) {
    private val session = UUID.randomUUID().toString()

    suspend fun run(): CheckOutcome {
        val shown = picture()
        // 1: does it read the picture?
        val seen = ask("Which code is written in the picture? Answer with the code only.", shown.jpeg)
        if (seen is ChatCompletionsClient.Answer.Error && !seen.isUnsupported) return unfinished(seen)
        val readsImages =
            seen is ChatCompletionsClient.Answer.Message && shown.code in seen.text().filter { it.isLetterOrDigit() }

        // 2-4: does it return a tool call? One bad answer may be chance, so it gets a second try.
        var forced = true
        var reply = client.send(tapRequest(), forced, ThinkingControl.NOT_SENT)
        if (reply is ChatCompletionsClient.Answer.Error && reply.isUnsupported) {
            forced = false
            reply = client.send(tapRequest(), forced, ThinkingControl.NOT_SENT)
        }
        if (reply is ChatCompletionsClient.Answer.Error && reply.isUnsupported) {
            // Tools are refused. Without any answer so far, the address or model may be wrong instead.
            if (seen is ChatCompletionsClient.Answer.Error) {
                val plain = ask("Answer with the word ready.", null)
                if (plain is ChatCompletionsClient.Answer.Error) return unfinished(plain)
            }
            return CheckOutcome.Finished(withoutTools(readsImages, forced))
        }
        if (reply is ChatCompletionsClient.Answer.Error && reply.failure.kind != ModelFailure.MALFORMED) return unfinished(reply)
        if (!reply.isExpectedTap()) {
            reply = client.send(tapRequest(), forced, ThinkingControl.NOT_SENT)
            if (reply is ChatCompletionsClient.Answer.Error) return unfinished(reply)
            if (!reply.isExpectedTap()) return CheckOutcome.Finished(withoutTools(readsImages, forced))
        }

        // 5-8: which thinking field works together with a tool call?
        return findThinking(readsImages, forced)
    }

    private fun withoutTools(readsImages: Boolean, forced: Boolean) =
        CheckResult(readsImages, false, forced, ThinkingControl.NOT_SENT, ThinkingEvidence.NONE_ACCEPTED)

    private fun unfinished(error: ChatCompletionsClient.Answer.Error) = CheckOutcome.Failed(error.failure.userMessage)

    /**
     * A confirmed "off" wins, then an accepted "low", then an accepted "off" without proof: some
     * endpoints accept a field and ignore it. Only a refused field counts as not accepted; any
     * other error ends the test, so that a rate limit is not saved as a missing ability.
     */
    private suspend fun findThinking(readsImages: Boolean, forced: Boolean): CheckOutcome {
        fun finished(thinking: ThinkingControl, evidence: ThinkingEvidence) =
            CheckOutcome.Finished(CheckResult(readsImages, true, forced, thinking, evidence))
        var unconfirmed: ThinkingControl? = null
        var low: ThinkingControl? = null
        var unclear = false
        for (candidate in endpoint.preset.thinkingCandidates) {
            val reply = client.send(tapRequest(), forced, candidate)
            if (reply is ChatCompletionsClient.Answer.Error) {
                if (reply.isUnsupported) continue
                return unfinished(reply)
            }
            if (reply !is ChatCompletionsClient.Answer.Message || !reply.isExpectedTap()) {
                unclear = true
                continue
            }
            if (!candidate.turnsOff) {
                low = low ?: candidate
                continue
            }
            val tokens = ChatCompletionsClient.reasoningTokens(reply.usage)
            if (tokens != null && tokens <= NEAR_ZERO_TOKENS && !ChatCompletionsClient.hasReasoningText(reply.message)) {
                return finished(candidate, ThinkingEvidence.CONFIRMED_OFF)
            }
            unconfirmed = unconfirmed ?: candidate
        }
        return when {
            low != null -> finished(low, ThinkingEvidence.LOW_ACCEPTED)
            unconfirmed != null -> finished(unconfirmed, ThinkingEvidence.NOT_CONFIRMED)
            unclear -> CheckOutcome.Failed("The model gave unclear answers. Run the test again.")
            else -> finished(ThinkingControl.NOT_SENT, ThinkingEvidence.NONE_ACCEPTED)
        }
    }

    private val ChatCompletionsClient.Answer.Error.isUnsupported get() = failure.kind == ModelFailure.UNSUPPORTED

    private suspend fun ask(text: String, image: ByteArray?) =
        client.send(
            ModelRequest(session, "You are testing a connection. Be brief.", emptyList(), text, image),
            forced = false,
            thinking = ThinkingControl.NOT_SENT,
        )

    private fun tapRequest() =
        ModelRequest(
            session,
            "You operate a phone with the given tools. Answer with one tool call.",
            listOf(TAP),
            "Controls: [{\"id\":\"e1\",\"text\":\"Cancel\"},{\"id\":\"$TARGET\",\"text\":\"Open\"}]. Tap Open.",
            null,
        )

    private fun ChatCompletionsClient.Answer.isExpectedTap(): Boolean {
        val message = this as? ChatCompletionsClient.Answer.Message ?: return false
        val action = ChatCompletionsClient.readAction(message.message, message.finishReason, listOf(TAP))
        return action is ModelReply.Action && (action.call.arguments["element_id"] as? JsonPrimitive)?.content == TARGET
    }

    private fun ChatCompletionsClient.Answer.Message.text() = (message["content"] as? JsonPrimitive)?.textOrNull.orEmpty()

    companion object {
        const val MAX_REQUESTS = 8

        /** Reasoning models without a real off switch can be slow, so the test waits longer than a task. */
        const val TIMEOUT_MS = 60_000L
        private const val NEAR_ZERO_TOKENS = 8
        private const val TARGET = "e2"
        private val TAP =
            ToolSpec(
                "tap",
                "Tap one control.",
                buildJsonObject {
                    put("type", "object")
                    putJsonObject("properties") { putJsonObject("element_id") { put("type", "string") } }
                    putJsonArray("required") { add(JsonPrimitive("element_id")) }
                },
            )
    }
}
