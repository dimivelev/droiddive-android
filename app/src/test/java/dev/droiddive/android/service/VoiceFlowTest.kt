package dev.droiddive.android.service

import dev.droiddive.android.agent.AgentToolCatalog
import dev.droiddive.android.agent.AgentToolExecutor
import dev.droiddive.android.agent.SystemPrompt
import dev.droiddive.android.control.ActionGate
import dev.droiddive.android.control.SafetyPolicy
import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.protocol.FakeLiveSocket
import dev.droiddive.android.protocol.LiveConnection
import dev.droiddive.android.protocol.LiveProtocol
import dev.droiddive.android.protocol.ServerEvent
import dev.droiddive.android.protocol.ToolCallItem
import dev.droiddive.android.task.TaskCoordinator
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.voice.VoiceLink
import dev.droiddive.android.voice.VoiceTasks
import dev.droiddive.android.worker.DONE
import dev.droiddive.android.worker.FakeModel
import dev.droiddive.android.worker.FakePhone
import dev.droiddive.android.worker.button
import dev.droiddive.android.worker.call
import dev.droiddive.android.worker.idOf
import dev.droiddive.android.worker.words
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Connection, voice tools, task host and worker together, joined the way AgentSession joins them. */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceFlowTest {
    private val sockets = mutableListOf<FakeLiveSocket>()
    private val phone = FakePhone(nodes = arrayOf(button("Add to cart"), words("SECRET SCREEN WORDS")))

    private inner class Flow(scope: TestScope, model: FakeModel) {
        val now: () -> Long = { scope.currentTime }
        val gate = ActionGate(phone, phone, SafetyPolicy(), confirmDirect = { false })
        val tasks = TaskCoordinator(scope.backgroundScope, model, phone, gate, false, nowMs = now)
        val host =
            TaskHost(tasks, scope.backgroundScope, startProblem = { null }, onStarting = { voice.yieldPhone() }, stopReason = { null }, say = {})
        val link =
            object : VoiceLink {
                override fun sendToolResponses(responses: JsonArray) = connection.sendToolResponses(responses)

                override fun sendContext(text: String, speak: Boolean) = connection.sendContext(text, speak)

                override fun isPlaying() = false

                override fun onQuestionHeard(requestId: String) = host.requestDelivered(requestId)
            }
        val voice: VoiceTasks =
            VoiceTasks(
                scope.backgroundScope, tasks, { goal, mode -> host.startTask(goal, mode) }, AgentToolExecutor(gate)::execute, link, { it }, now, tasks.ended,
            )
        val connection: LiveConnection =
            LiveConnection(
                scope = scope.backgroundScope,
                openSocket = { FakeLiveSocket(it).also(sockets::add) },
                setup =
                    LiveProtocol.buildSetup(
                        AppSettings(),
                        AgentToolCatalog.taskDeclarations(AppSettings().thinkingLevel),
                        SystemPrompt.buildForTasks(AppSettings()),
                        resumable = true,
                    ),
                allowVideo = false,
                isIdle = { true },
                keepTrying = { host.isTaskActive },
                listener =
                    object : LiveConnection.Listener {
                        override fun onConnected(kind: LiveConnection.Kind) {
                            host.setVoiceDelivery(true)
                            voice.onConnected(resumed = kind == LiveConnection.Kind.RESUMED)
                        }

                        override fun onEvent(event: ServerEvent) {
                            when (event) {
                                is ServerEvent.ToolCall -> voice.onToolCalls(event.calls)
                                is ServerEvent.ServerContent -> {
                                    event.inputTranscript?.let(voice::onUserTranscript)
                                    if (event.outputTranscript != null) voice.onModelOutput()
                                    if (event.turnComplete) voice.onTurnComplete(false)
                                }
                                else -> Unit
                            }
                        }

                        override fun onLost() {
                            voice.onDisconnected()
                            host.setVoiceDelivery(false)
                        }

                        override fun onAbsent() {
                            host.pauseTask()
                        }

                        override fun onEnded(end: LiveConnection.End) = host.close()
                    },
                nowMs = now,
            )

        val phase get() = tasks.state.value?.phase

        init {
            connection.start()
            scope.runCurrent()
            sockets.last().ready()
            sockets.last().handle("h1")
            scope.advanceTimeBy(31_000)
        }
    }

    private fun content(user: String? = null, agent: String? = null, complete: Boolean = false) =
        ServerEvent.ServerContent(emptyList(), user, agent, complete, false, false, null, null)

    /** The user asks, the model calls start_task and says that it has started. */
    private fun TestScope.ask(id: String) {
        val socket = sockets.last()
        val args =
            buildJsonObject {
                put("goal", JsonPrimitive("Put it in the cart"))
                put("mode", JsonPrimitive("act"))
            }
        socket.listener.onEvent(content(user = "put it in the cart"))
        socket.listener.onEvent(ServerEvent.ToolCall(listOf(ToolCallItem(id, "start_task", args))))
        runCurrent()
        socket.listener.onEvent(content(agent = "Started.", complete = true))
        runCurrent()
    }

    private fun slowModel(waitMs: Long) =
        FakeModel(
            {
                delay(waitMs)
                call("tap", "element" to it.idOf("Add to cart"))
            },
            DONE,
        )

    private fun everythingSent() = sockets.flatMap { it.sent }

    @Test
    fun geminiGetsOnlyTheTaskTools() =
        runTest {
            Flow(this, slowModel(0))
            val setup = sockets[0].setup!!["setup"]!!.jsonObject
            val names =
                setup["tools"]!!.jsonArray.single().jsonObject["functionDeclarations"]!!.jsonArray
                    .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            assertEquals(
                setOf(
                    "start_task", "update_task", "respond_confirmation", "get_task_status", "stop_task", "open_app", "press_key",
                ),
                names.toSet(),
            )
        }

    @Test
    fun aTaskSurvivesAReconnectAndItsResultIsToldAfterwards() =
        runTest {
            phone.onEffect = { phone.show(words("Cart: 1 item")) }
            val flow = Flow(this, slowModel(3_000))
            ask("c1")
            assertEquals(TaskPhase.RUNNING, flow.phase)
            sockets[0].drop()
            // The network is away while the task finishes.
            advanceTimeBy(501)
            sockets[1].drop()
            advanceTimeBy(900)
            assertEquals(TaskPhase.RUNNING, flow.phase)
            advanceTimeBy(9_000)
            assertEquals(TaskPhase.COMPLETED, flow.phase)
            assertEquals(listOf("tap Add to cart"), phone.sent)
            assertEquals("h1", sockets.last().handle)
            assertTrue(sockets.last().sent.isEmpty())

            sockets.last().ready()
            advanceTimeBy(3_000)
            val report = sockets.last().sent.single { "Final event" in it }
            assertTrue(report, "is completed" in report && report.endsWith(":true"))
            assertFalse(everythingSent().any { it == "video" || "SECRET" in it })
        }

    @Test
    fun aMinuteWithoutVoicePausesUntilTheUserContinues() =
        runTest {
            val flow = Flow(this, slowModel(70_000))
            ask("c1")
            sockets[0].drop()
            var seen = 1
            repeat(90) {
                advanceTimeBy(1_000)
                while (seen < sockets.size) sockets[seen++].drop()
                if (it == 58) assertEquals(TaskPhase.RUNNING, flow.phase)
            }
            assertEquals(TaskPhase.PAUSED, flow.phase)
            advanceTimeBy(30_001)
            sockets.last().ready()
            advanceTimeBy(100_000)
            assertEquals(TaskPhase.PAUSED, flow.phase)
            assertTrue(phone.sent.isEmpty())
            assertTrue(sockets.last().sent.any { "is paused" in it })

            phone.onEffect = { phone.show(words("Cart: 1 item")) }
            flow.host.continueTask()
            advanceTimeBy(75_000)
            assertEquals(TaskPhase.COMPLETED, flow.phase)
        }

    @Test
    fun endingTheSessionDuringAReconnectStopsTheTask() =
        runTest {
            val flow = Flow(this, slowModel(3_000))
            ask("c1")
            sockets[0].drop()
            advanceTimeBy(100)
            flow.connection.close("client stop")
            flow.host.close()
            advanceTimeBy(100_000)
            assertEquals(TaskPhase.STOPPED, flow.phase)
            assertTrue(phone.sent.isEmpty())
            assertEquals(1, sockets.size)
        }

    @Test
    fun stopTaskWorksWithoutAConnection() =
        runTest {
            val flow = Flow(this, slowModel(3_000))
            ask("c1")
            sockets[0].drop()
            assertTrue(flow.host.stopTask())
            advanceTimeBy(10_000)
            assertEquals(TaskPhase.STOPPED, flow.phase)
            assertTrue(phone.sent.isEmpty())
        }

    @Test
    fun aCallThatWasCutOffByTheDropDoesNotStartATask() =
        runTest {
            val flow = Flow(this, slowModel(0))
            val args =
                buildJsonObject {
                    put("goal", JsonPrimitive("Buy it"))
                    put("mode", JsonPrimitive("act"))
                }
            // The call waits for the user's words, which never come because the connection breaks.
            sockets[0].listener.onEvent(ServerEvent.ToolCall(listOf(ToolCallItem("c1", "start_task", args))))
            advanceTimeBy(200)
            sockets[0].drop()
            sockets[0].listener.onEvent(content(user = "buy it"))
            advanceTimeBy(501)
            sockets[1].ready()
            advanceTimeBy(5_000)
            assertEquals(null, flow.phase)
            assertTrue(phone.sent.isEmpty())
            assertFalse(sockets[1].sent.any { it.startsWith("tools:") })
        }
}
