package dev.droiddive.android.agent

import dev.droiddive.android.capture.CapturedFrame
import dev.droiddive.android.capture.ScreenObserver
import dev.droiddive.android.control.SettleResult
import dev.droiddive.android.control.ToolResult
import dev.droiddive.android.control.UiChange
import dev.droiddive.android.control.UiChangeMark
import dev.droiddive.android.control.UiChangeSource
import dev.droiddive.android.debug.TaskTrace
import dev.droiddive.android.protocol.ToolCallItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ToolCallRunnerTest {
    /** Each action takes 100 ms and the screen settles 300 ms later. [log] is the order of effects. */
    private class Harness(test: TestScope) {
        val log = mutableListOf<String>()
        val sent = mutableListOf<List<JsonObject>>()
        val interrupted = mutableListOf<String>()
        val traceLines = mutableListOf<String>()
        var budgetReason: String? = null
        var busyReason: String? = null
        var throwOnExecute = false
        var result = ToolResult.ok("done")
        var onMark: (() -> Unit)? = null
        private var observations = 0

        private val changes =
            object : UiChangeSource {
                override fun mark(): UiChangeMark {
                    onMark?.invoke()
                    return UiChangeMark(log.size.toLong(), 0L)
                }

                override suspend fun awaitSettled(since: UiChangeMark, quietMs: Long, maxMs: Long): SettleResult {
                    delay(300)
                    return SettleResult(UiChange.CHANGED, settled = true, waitedMs = 300)
                }
            }

        private val observer =
            ScreenObserver(
                changes = changes,
                captureFrame = { CapturedFrame(byteArrayOf(1), 1, 1) },
                sendFrame = { log.add("frame") },
                readControls = {
                    ToolResult.ok(
                        "controls",
                        buildJsonObject {
                            put("observation_id", "o${++observations}")
                            put("truncated", false)
                        },
                    )
                },
                mayCapture = { true },
                nowMs = { test.currentTime },
            )

        val runner =
            ToolCallRunner(
                scope = CoroutineScope(test.backgroundScope.coroutineContext + SupervisorJob(test.backgroundScope.coroutineContext[Job])),
                execute = { call ->
                    log.add("start ${call.id}")
                    if (throwOnExecute) error("boom")
                    delay(100)
                    log.add("end ${call.id}")
                    buildJsonObject {
                        put("id", call.id)
                        put("name", call.name)
                        put("response", result.toResponseJson())
                    }
                },
                observer = observer,
                overBudget = { budgetReason },
                busy = { busyReason },
                send = { responses: JsonArray ->
                    log.add("answer")
                    sent.add(responses.map { it.jsonObject })
                },
                listener =
                    object : ToolCallRunner.Listener {
                        override fun onCallStarted(name: String) = Unit

                        override fun onCallFinished() = Unit

                        override fun onBatchFinished() = Unit

                        override fun onInterruptedAction(name: String) {
                            interrupted.add(name)
                        }
                    },
                nowMs = { test.currentTime },
                trace = TaskTrace({ test.currentTime }) { traceLines.add(it) },
            )

        fun started() = log.filter { it.startsWith("start") }
    }

    private fun call(id: String, name: String = "tap") = ToolCallItem(id, name, JsonObject(emptyMap()))

    private fun JsonObject.field(name: String): String? = this["response"]!!.jsonObject[name]?.jsonPrimitive?.content

    private fun JsonObject.id(): String = this["id"]!!.jsonPrimitive.content

    @Test
    fun answerFollowsAFreshFrameAndCarriesTheNewObservation() =
        runTest {
            val h = Harness(this)
            h.runner.submit(listOf(call("a")))
            advanceTimeBy(2_000)

            assertEquals(listOf("start a", "end a", "frame", "answer"), h.log)
            val answer = h.sent.single().single()
            assertEquals("true", answer.field("ok"))
            assertEquals("changed", answer.field("screen_change"))
            assertEquals("new", answer.field("frame"))
            assertEquals("o1", answer.field("observation_id"))
            assertFalse(answer["response"]!!.jsonObject["screen"]!!.jsonObject.containsKey("observation_id"))
        }

    @Test
    fun onlyTheFirstActionOfABatchRuns() =
        runTest {
            val h = Harness(this)
            h.runner.submit(listOf(call("look", "get_ui_tree"), call("a"), call("b"), call("c", "type_text")))
            advanceTimeBy(3_000)

            assertEquals(listOf("start look", "start a"), h.started())
            val answers = h.sent.single()
            assertEquals(listOf("look", "a", "b", "c"), answers.map { it.id() })
            assertEquals("NEEDS_NEW_OBSERVATION", answers[2].field("error_code"))
            assertEquals("false", answers[3].field("may_have_executed"))
        }

    @Test
    fun severalAnnotationsMayShareOneObservation() =
        runTest {
            val h = Harness(this)
            h.runner.submit(listOf(call("a", "draw_annotation"), call("b", "draw_annotation")))
            advanceTimeBy(1_000)

            assertEquals(listOf("start a", "start b"), h.started())
            assertFalse("frame" in h.log)
        }

    @Test
    fun anActionQueuedBeforeTheNewObservationIsRefused() =
        runTest {
            val h = Harness(this)
            h.runner.submit(listOf(call("a")))
            h.runner.submit(listOf(call("b")))
            advanceTimeBy(3_000)
            h.runner.submit(listOf(call("c")))
            advanceTimeBy(3_000)

            assertEquals(listOf("start a", "start c"), h.started())
            assertEquals("NEEDS_NEW_OBSERVATION", h.sent[1].single().field("error_code"))
        }

    @Test
    fun aCancelledQueuedCallNeverStartsAndGetsNoAnswer() =
        runTest {
            val h = Harness(this)
            h.runner.submit(listOf(call("look", "get_ui_tree")))
            h.runner.submit(listOf(call("b")))
            runCurrent()
            h.runner.cancel(listOf("b"))
            advanceTimeBy(3_000)

            assertEquals(listOf("start look"), h.started())
            assertEquals(listOf("look"), h.sent.flatten().map { it.id() })
        }

    @Test
    fun cancellingTheRunningCallStopsItAndTheNextAnswerSaysSo() =
        runTest {
            val h = Harness(this)
            h.runner.submit(listOf(call("a")))
            advanceTimeBy(50)
            h.runner.cancel(listOf("a"))
            advanceTimeBy(3_000)

            assertEquals(listOf("start a"), h.log)
            assertEquals(listOf("tap"), h.interrupted)

            h.runner.submit(listOf(call("b", "get_ui_tree")))
            advanceTimeBy(1_000)
            assertTrue(h.sent.single().single().field("notice")!!.contains("may already have gone through"))

            h.runner.submit(listOf(call("c", "get_ui_tree")))
            advanceTimeBy(1_000)
            assertNull(h.sent[1].single().field("notice"))
        }

    @Test
    fun bargeInDuringAGestureStopsEverythingAndReportsTheUncertainAction() =
        runTest {
            val h = Harness(this)
            h.runner.submit(listOf(call("a"), call("b")))
            h.runner.submit(listOf(call("c")))
            advanceTimeBy(50)
            h.runner.interrupt(stop = false)
            advanceTimeBy(3_000)

            assertEquals(listOf("start a"), h.started())
            val answers = h.sent.flatten().associateBy { it.id() }
            assertEquals("true", answers.getValue("a").field("may_have_executed"))
            assertEquals("false", answers.getValue("b").field("may_have_executed"))
            assertEquals("false", answers.getValue("c").field("may_have_executed"))
            assertFalse("frame" in h.log)

            h.runner.submit(listOf(call("d")))
            advanceTimeBy(3_000)
            assertEquals(listOf("start a", "start d"), h.started())
        }

    @Test
    fun bargeInWhileSettlingReportsTheActionAsSent() =
        runTest {
            val h = Harness(this)
            h.runner.submit(listOf(call("a")))
            advanceTimeBy(200)
            h.runner.interrupt(stop = false)
            advanceTimeBy(3_000)

            assertEquals(listOf("start a", "end a", "answer"), h.log)
            assertEquals("true", h.sent.single().single().field("may_have_executed"))
            assertTrue(h.traceLines.any { "CANCELLED_AFTER_RUN" in it })
        }

    @Test
    fun aCallCancelledWhileItIsBeingPreparedDoesNotStart() =
        runTest {
            val h = Harness(this)
            h.onMark = { h.runner.cancel(listOf("a")) }
            h.runner.submit(listOf(call("a")))
            advanceTimeBy(1_000)
            h.onMark = { h.runner.interrupt(stop = false) }
            h.runner.submit(listOf(call("b")))
            advanceTimeBy(1_000)

            assertTrue(h.started().isEmpty())
            assertTrue(h.interrupted.isEmpty())
            val answer = h.sent.single().single()
            assertEquals("b", answer.id())
            assertEquals("false", answer.field("may_have_executed"))
            assertNull(answer.field("notice"))
        }

    @Test
    fun interruptingAfterARefusedActionKeepsItsOwnError() =
        runTest {
            val h = Harness(this)
            h.result = ToolResult.failure("denied", buildJsonObject { put("error_code", "STALE_OBSERVATION") })
            h.runner.submit(listOf(call("a")))
            advanceTimeBy(200)
            h.runner.interrupt(stop = false)
            advanceTimeBy(1_000)

            assertTrue(h.interrupted.isEmpty())
            assertEquals("STALE_OBSERVATION", h.sent.single().single().field("error_code"))
            assertNull(h.sent.single().single().field("may_have_executed"))

            h.runner.submit(listOf(call("b")))
            advanceTimeBy(200)
            h.runner.cancel(listOf("b"))
            advanceTimeBy(1_000)
            h.runner.submit(listOf(call("look", "get_ui_tree")))
            advanceTimeBy(1_000)
            assertNull(h.sent.last().single().field("notice"))
        }

    @Test
    fun textThatWasEnteredButNotSubmittedCountsAsDone() =
        runTest {
            val h = Harness(this)
            h.result = ToolResult.failure("submit failed", buildJsonObject { put("entered", true) })
            h.runner.submit(listOf(call("a", "type_text")))
            advanceTimeBy(200)
            h.runner.interrupt(stop = false)
            advanceTimeBy(1_000)

            assertEquals("true", h.sent.single().single().field("may_have_executed"))
        }

    @Test
    fun batchesDroppedTogetherShareOneWait() =
        runTest {
            val h = Harness(this)
            for (id in listOf("a", "b", "c", "d")) h.runner.submit(listOf(call(id)))
            advanceTimeBy(50)
            h.runner.interrupt(stop = false)
            advanceTimeBy(ToolCallRunner.CANCELLATION_GRACE_MS + 1)

            assertEquals(4, h.sent.size)
        }

    @Test
    fun whileATaskRunsNoCallStartsAndTheRunningOneEnds() =
        runTest {
            val h = Harness(this)
            h.runner.submit(listOf(call("a")))
            advanceTimeBy(50)
            h.busyReason = "task"
            h.runner.interrupt(stop = false)
            h.runner.submit(listOf(call("b"), call("look", "get_ui_tree")))
            advanceTimeBy(3_000)

            assertEquals(listOf("start a"), h.started())
            assertFalse("frame" in h.log)
            assertEquals("BUSY", h.sent.flatten().single { it.id() == "b" }.field("error_code"))

            h.busyReason = null
            h.onMark = { h.busyReason = "task" }
            h.runner.submit(listOf(call("c")))
            advanceTimeBy(3_000)
            assertEquals("BUSY", h.sent.last().single().field("error_code"))
            assertEquals(listOf("start a"), h.started())
        }

    @Test
    fun serverCancellationRightAfterBargeInSuppressesTheAnswer() =
        runTest {
            val h = Harness(this)
            h.runner.submit(listOf(call("a")))
            advanceTimeBy(50)
            h.runner.interrupt(stop = false)
            advanceTimeBy(100)
            h.runner.cancel(listOf("a"))
            advanceTimeBy(3_000)

            assertTrue(h.sent.isEmpty())
        }

    @Test
    fun stopAlsoRefusesCallsThatWereAlreadyOnTheirWay() =
        runTest {
            val h = Harness(this)
            h.runner.interrupt(stop = true)
            advanceTimeBy(500)
            h.runner.submit(listOf(call("late")))
            advanceTimeBy(1_000)
            h.runner.submit(listOf(call("next")))
            advanceTimeBy(3_000)

            assertEquals(listOf("start next"), h.started())
            assertEquals("INTERRUPTED", h.sent[0].single().field("error_code"))
        }

    @Test
    fun overBudgetAndBrokenCallsAreAnsweredAndTheRunnerSurvives() =
        runTest {
            val h = Harness(this)
            h.budgetReason = "limit"
            h.runner.submit(listOf(call("a")))
            advanceTimeBy(1_000)
            h.budgetReason = null
            h.throwOnExecute = true
            h.runner.submit(listOf(call("b")))
            advanceTimeBy(1_000)
            h.throwOnExecute = false
            h.runner.submit(listOf(call("c")))
            advanceTimeBy(3_000)

            assertEquals(listOf("start b", "start c"), h.started())
            assertEquals(listOf("BUDGET", "INTERNAL_ERROR", null), h.sent.map { it.single().field("error_code") })
        }

    @Test
    fun stopPhrasesMatchWholeShortUtterancesOnly() {
        for (phrase in listOf("Stop.", "stop it!", "Please, stop", "Спри!", "стоп", "Arrête", "cancel that")) {
            assertTrue(phrase, StopPhraseDetector.isStop(phrase))
        }
        for (phrase in listOf("", "stop the music", "don't stop", "para", "не спри", "find the bus stop")) {
            assertFalse(phrase, StopPhraseDetector.isStop(phrase))
        }
        val detector = StopPhraseDetector()
        assertFalse(detector.onFragment("Ple"))
        assertFalse(detector.onFragment("ase "))
        assertTrue(detector.onFragment("stop."))
        detector.reset()
        assertFalse(detector.onFragment("bus"))
        assertFalse(detector.onFragment(" stop"))
    }
}
