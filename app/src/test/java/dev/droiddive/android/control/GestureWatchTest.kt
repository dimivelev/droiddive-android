package dev.droiddive.android.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureWatchTest {
    private val results = mutableListOf<GestureResult>()
    private val watch = GestureWatch { results += it }

    @Test
    fun refusedByAndroidHadNoEffect() {
        watch.handingOver()
        watch.refused()
        watch.stopped()
        assertEquals(listOf(GestureResult.REFUSED), results)
    }

    @Test
    fun cutShortOrTimedOutAfterHandOverIsUnconfirmed() {
        watch.handingOver()
        watch.stopped()
        watch.completed()
        assertEquals(listOf(GestureResult.UNCONFIRMED), results)
    }

    @Test
    fun timeoutBeforeHandOverHadNoEffect() {
        watch.stopped()
        assertTrue(watch.isFinished)
        assertEquals(listOf(GestureResult.REFUSED), results)
    }

    @Test
    fun lateTimeoutDoesNotChangeACompletedGesture() {
        watch.handingOver()
        watch.completed()
        watch.stopped()
        assertEquals(listOf(GestureResult.DONE), results)
    }

    @Test
    fun abandonedGestureReportsNothing() {
        watch.handingOver()
        watch.abandon()
        watch.completed()
        assertTrue(results.isEmpty())
    }
}
