package dev.droiddive.android.service

import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.StartResult
import dev.droiddive.android.task.TaskControls
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.task.TaskState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TaskHostTest {
    private class FakeControls : TaskControls {
        override val state = MutableStateFlow<TaskState?>(null)
        val started = mutableListOf<String>()
        var stops = 0

        override fun start(goal: String): StartResult {
            started.add(goal)
            state.value = TaskState("t${started.size}", 0, goal, TaskPhase.RUNNING)
            return StartResult.Accepted("t${started.size}", 0)
        }

        override fun stop(taskId: String?): Boolean {
            stops++
            state.value = state.value?.copy(phase = TaskPhase.STOPPED)
            return true
        }

        override fun update(taskId: String, instruction: String) = false

        override fun respond(requestId: String, approved: Boolean) = false

        override fun answer(requestId: String, text: String) = false

        override fun resume(taskId: String) = false
    }

    private val controls = FakeControls()
    private val said = mutableListOf<String>()
    private var problem: String? = null
    private var stopReason: String? = null
    private var checkMs = 0L
    private var activeWhenYielding: Boolean? = null

    private fun TestScope.host(): TaskHost {
        lateinit var host: TaskHost
        host =
            TaskHost(
                controls = controls,
                scope = backgroundScope,
                startProblem = {
                    delay(checkMs)
                    problem
                },
                onStarting = {
                    assertTrue(controls.started.isEmpty())
                    activeWhenYielding = host.isTaskActive
                },
                stopReason = { stopReason },
                say = { said.add(it) },
            )
        return host
    }

    @Test
    fun theVoiceModelIsShutOutBeforeTheTaskStarts() =
        runTest {
            val host = host()
            assertFalse(host.isTaskActive)
            host.start(" open maps ")
            runCurrent()
            assertEquals(true, activeWhenYielding)
            assertEquals(listOf("open maps"), controls.started)
            assertTrue(host.isTaskActive)
            host.stopTask()
            assertFalse(host.isTaskActive)
        }

    @Test
    fun aProblemOrASecondStartDoesNotStartATask() =
        runTest {
            val host = host()
            problem = "no key."
            host.start("a")
            runCurrent()
            assertEquals(listOf("Task not started: no key."), said)
            assertFalse(host.isTaskActive)

            problem = null
            checkMs = 100
            host.start("b")
            host.start("c")
            advanceTimeBy(200)
            host.start("d")
            runCurrent()
            assertEquals(listOf("b"), controls.started)
        }

    @Test
    fun lockOrLostAccessibilityStopsTheTask() =
        runTest {
            val host = host()
            host.start("a")
            advanceTimeBy(5_000)
            assertEquals(0, controls.stops)
            stopReason = "the screen is locked"
            advanceTimeBy(600)
            assertEquals(1, controls.stops)
            assertEquals(listOf("Task stopped: the screen is locked."), said)
            advanceTimeBy(5_000)
            assertEquals(1, controls.stops)
        }

    @Test
    fun nothingStartsAfterTheSessionEnded() =
        runTest {
            val host = host()
            checkMs = 100
            host.start("a")
            runCurrent()
            host.close()
            advanceTimeBy(1_000)
            host.start("b")
            runCurrent()
            assertTrue(controls.started.isEmpty())
        }

    @Test
    fun aDirectActionRunsOnlyIfItsOwnCardWasApproved() =
        runTest {
            val shown = mutableListOf<PendingRequest?>()
            var canShow = true
            val confirmations = DirectConfirmations({ shown.add(it) }, { canShow })
            val request = PendingRequest("r1", RequestKind.CONFIRMATION, "Send?")

            val yes = async { confirmations.ask(request) }
            runCurrent()
            assertFalse(confirmations.respond("other", true))
            assertTrue(confirmations.respond("r1", true))
            assertTrue(yes.await())
            assertFalse(confirmations.respond("r1", true))
            assertNull(shown.last())

            val startedAt = currentTime
            assertFalse(confirmations.ask(request))
            assertEquals(60_000L, currentTime - startedAt)

            val cancelled = async { confirmations.ask(request) }
            runCurrent()
            cancelled.cancel()
            runCurrent()
            assertNull(shown.last())
            assertFalse(confirmations.respond("r1", true))

            canShow = false
            assertFalse(confirmations.ask(request))
        }
}
