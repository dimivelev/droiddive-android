package dev.droiddive.android.ui.design

import kotlin.math.abs
import kotlin.math.min
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalsTest {
    private val still = listOf(Signal.OFF, Signal.FAILED, Signal.MUTED, Signal.PAUSED, Signal.ASKING, Signal.APPROVE,
        Signal.YOURSELF, Signal.STOPPED, Signal.TASK_FAILED, Signal.DONE, Signal.UNVERIFIED, Signal.LOOKED)
    private val alive = listOf(Signal.CONNECTING, Signal.LISTENING, Signal.THINKING, Signal.SPEAKING,
        Signal.RECONNECTING, Signal.STARTING, Signal.RUNNING, Signal.STOPPING)

    private fun SignalMotion.at(seconds: Double, calm: Boolean = false): Pair<FloatArray, Boolean> {
        val out = FloatArray(StoneValue.COUNT * 3)
        val moving = frame(seconds, calm, out)
        return out to moving
    }

    /** A stone without a size has no radius on the screen either. */
    private fun drawn(signal: Signal): FloatArray =
        signal.stones().also {
            for (s in it.indices step StoneValue.COUNT) {
                it[s + StoneValue.RADIUS] =
                    min(it[s + StoneValue.RADIUS], min(it[s + StoneValue.WIDTH], it[s + StoneValue.HEIGHT]) / 2)
            }
        }

    @Test
    fun everySignalIsThreeStonesAndOnlyWaitingOrFinishedOnesHoldStill() {
        for (signal in still + alive) assertEquals(StoneValue.COUNT * 3, signal.stones().size)
        for (signal in still) assertFalse("$signal", signal.moves)
        for (signal in alive) assertTrue("$signal", signal.moves)
    }

    @Test
    fun framesSettleOnTheGoalAndThenStop() {
        for (goal in still) {
            val motion = SignalMotion(Signal.THINKING)
            motion.to(goal, 10.0, calm = false)
            assertTrue("$goal", motion.at(10.5).second)
            val (stones, moving) = motion.at(11.2)
            assertFalse("$goal", moving)
            assertArrayEquals("$goal", drawn(goal), stones, 0.001f)
        }
    }

    @Test
    fun aSignalThatIsNotSelectedDoesNotIdle() {
        val (stones, moving) = SignalMotion(Signal.LISTENING, idles = false).at(5.0)
        assertFalse(moving)
        assertArrayEquals(drawn(Signal.LISTENING), stones, 0f)
        assertTrue(SignalMotion(Signal.LISTENING).at(5.0).second)
    }

    @Test
    fun anInterruptedChangeStartsWhereTheStonesAre() {
        val motion = SignalMotion(Signal.SPEAKING)
        var time = 20.0
        for (next in listOf(Signal.LISTENING, Signal.APPROVE, Signal.RUNNING, Signal.OFF, Signal.THINKING)) {
            // Some changes come early in the one before, some with the idle movement at full strength.
            for (wait in listOf(0.12, 0.4, 2.3)) {
                time += wait
                val before = motion.at(time).first
                motion.to(if (motion.signal == next) Signal.DONE else next, time, calm = false)
                assertArrayEquals("$next after $wait", before, motion.at(time).first, 0.001f)
                val soon = motion.at(time + 0.001).first
                for (i in before.indices) assertTrue("$next value $i", abs(before[i] - soon[i]) < 0.5f)
            }
        }
    }

    @Test
    fun calmIsInstantAndNeverIdles() {
        val motion = SignalMotion(Signal.LISTENING)
        assertFalse(motion.at(3.0, calm = true).second)
        assertArrayEquals(motion.at(3.0, calm = true).first, motion.at(3.7, calm = true).first, 0f)
        motion.to(Signal.RUNNING, 4.0, calm = true)
        val (stones, moving) = motion.at(4.0, calm = true)
        assertFalse(moving)
        assertArrayEquals(Signal.RUNNING.stones(), stones, 0f)
    }

    @Test
    fun theSpringsStartAtZeroEndAtOneAndOvershootOnlyALittle() {
        for (curve in listOf(SpringCurve.Arrive, SpringCurve.Move)) {
            assertEquals(0f, curve.at(0f), 0f)
            assertEquals(0f, curve.at(-1f), 0f)
            assertEquals(1f, curve.at(1f), 0f)
            assertEquals(1f, curve.at(3f), 0f)
            // The jump to exactly 1 at the end is too small to see.
            assertEquals(1f, curve.at(0.999f), 0.002f)
            assertTrue((0..100).maxOf { curve.at(it / 100f) } in 1f..1.08f)
        }
    }

    @Test
    fun namesDecideWhichSignalsAreEqual() {
        assertEquals(Signal.voice(3), Signal.voice(3))
        assertNotEquals(Signal.voice(3), Signal.voice(4))
        assertNotEquals(Signal.FAILED, Signal.TASK_FAILED)
    }
}
