package dev.droiddive.android.service

import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.StartResult
import dev.droiddive.android.task.TaskControls
import dev.droiddive.android.task.TaskMode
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

        /** Whether each start and answer came as the user's own words. */
        val typed = mutableListOf<Boolean>()

        override fun start(goal: String, mode: TaskMode, ownWords: Boolean): StartResult {
            typed.add(ownWords)
            started.add(goal)
            state.value = TaskState("t${started.size}", 0, goal, TaskPhase.RUNNING)
            return StartResult.Accepted("t${started.size}", 0)
        }

        override fun stop(taskId: String?): Boolean {
            stops++
            state.value = state.value?.copy(phase = TaskPhase.STOPPED)
            return true
        }

        override fun update(taskId: String, instruction: String, ownWords: Boolean) = false

        override fun respond(requestId: String, approved: Boolean) = false

        override fun answer(requestId: String, text: String, ownWords: Boolean) = ownWords.also(typed::add)

        override fun pause(taskId: String?): Boolean {
            state.value = state.value?.copy(phase = TaskPhase.PAUSED)
            return true
        }

        override fun hold() = Unit

        override fun release() = Unit

        override fun resume(taskId: String): Boolean {
            if (state.value?.phase != TaskPhase.PAUSED || state.value?.taskId != taskId) return false
            state.value = state.value?.copy(phase = TaskPhase.RUNNING)
            return true
        }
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
    fun voiceGetsTheResultOfAStartAndTheAppIsNotToldTwice() =
        runTest {
            val host = host()
            problem = "no key"
            assertEquals(StartResult.Refused("no key"), host.startTask("a", TaskMode.LOOK))
            problem = null
            stopReason = "the screen is locked"
            assertEquals(StartResult.Refused("the screen is locked"), host.startTask("a", TaskMode.ACT))
            stopReason = null
            assertEquals(StartResult.Accepted("t1", 0), host.startTask(" a ", TaskMode.ACT))
            assertEquals(StartResult.Busy("t1"), host.startTask("b", TaskMode.ACT))
            assertEquals(listOf("a"), controls.started)
            assertTrue(said.isEmpty())
        }

    @Test
    fun onlyTypedTextCountsAsTheUsersOwnWords() =
        runTest {
            val host = host()
            host.startTask("a", TaskMode.ACT)
            assertEquals(listOf(false), controls.typed)
            controls.state.value = null
            controls.started.clear()
            host.start("b")
            runCurrent()
            host.answer("q1", "c")
            assertEquals(listOf(false, true, true), controls.typed)
            assertTrue(said.isEmpty())
        }

    @Test
    fun aTaskMayBeStartedWhileAnotherIsStopping() =
        runTest {
            val host = host()
            controls.state.value = TaskState("old", 1, "a", TaskPhase.STOPPING)
            host.start("b")
            runCurrent()
            assertEquals(listOf("b"), controls.started)
        }

    @Test
    fun aTaskThatFollowsAnotherWithoutAGapIsWatchedToo() =
        runTest {
            val host = host()
            host.start("a")
            runCurrent()
            stopReason = "the screen is locked"
            advanceTimeBy(600)
            assertEquals(1, controls.stops)
            stopReason = null
            controls.state.value = TaskState("q1", 1, "b", TaskPhase.RUNNING)
            advanceTimeBy(600)
            controls.state.value = TaskState("q2", 1, "c", TaskPhase.RUNNING)
            stopReason = "the screen is off"
            advanceTimeBy(600)
            assertEquals(2, controls.stops)
        }

    @Test
    fun aPausedTaskOutlivesALockedScreenButContinuesOnlyWhenUnlocked() =
        runTest {
            val host = host()
            host.start("a")
            runCurrent()
            host.pauseTask()
            stopReason = "the screen is locked"
            advanceTimeBy(5_000)
            assertEquals(0, controls.stops)
            assertFalse(host.resumeTask("t1"))
            host.continueTask()
            runCurrent()
            assertEquals(TaskPhase.PAUSED, controls.state.value?.phase)
            assertEquals(listOf("Task not continued: the screen is locked."), said)

            stopReason = null
            host.continueTask()
            runCurrent()
            assertEquals(TaskPhase.RUNNING, controls.state.value?.phase)
            stopReason = "the screen is off"
            advanceTimeBy(600)
            assertEquals(1, controls.stops)

            controls.state.value = TaskState("t2", 1, "b", TaskPhase.PAUSED)
            stopReason = null
            host.close()
            assertFalse(host.resumeTask("t2"))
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
