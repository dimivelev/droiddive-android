package dev.droiddive.android.control

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UiChangeTrackerTest {
    private suspend fun TestScope.listeningTracker(): UiChangeTracker {
        val tracker = UiChangeTracker { currentTime }
        tracker.setListening(true)
        delay(UiChangeTracker.SUBSCRIBE_GRACE_MS)
        return tracker
    }

    @Test
    fun silenceIsNoChangeOnlyAfterTheLongWait() = runTest {
        val tracker = listeningTracker()
        val result = tracker.awaitSettled(tracker.mark(), 300, 2_000)
        assertEquals(SettleResult(UiChange.NO_CHANGE, true, UiChangeTracker.NO_CHANGE_WAIT_MS), result)
    }

    @Test
    fun lateReactionIsStillSeen() = runTest {
        val tracker = listeningTracker()
        val mark = tracker.mark()
        launch { delay(600); tracker.record(newWindow = false) }
        val result = tracker.awaitSettled(mark, 300, 2_000)
        assertEquals(UiChange.CHANGED, result.change)
        assertEquals(900, result.waitedMs)
    }

    @Test
    fun changeBetweenMarkAndWaitCounts() = runTest {
        val tracker = listeningTracker()
        val mark = tracker.mark()
        tracker.record(newWindow = true)
        tracker.record(newWindow = false)
        assertEquals(UiChange.NEW_WINDOW, tracker.awaitSettled(mark, 300, 2_000).change)
    }

    @Test
    fun changeBeforeMarkDoesNotCount() = runTest {
        val tracker = listeningTracker()
        tracker.record(newWindow = true)
        assertEquals(UiChange.NO_CHANGE, tracker.awaitSettled(tracker.mark(), 300, 2_000).change)
    }

    @Test
    fun constantMotionStopsAtTheLimitUnsettled() = runTest {
        val tracker = listeningTracker()
        val mark = tracker.mark()
        val motion = launch { while (true) { tracker.record(newWindow = false); delay(100) } }
        val result = tracker.awaitSettled(mark, 300, 2_000)
        motion.cancel()
        assertFalse(result.settled)
        assertEquals(UiChange.CHANGED, result.change)
        assertEquals(2_000, result.waitedMs)
    }

    @Test
    fun silenceWithoutSubscriptionIsUnknown() = runTest {
        val off = UiChangeTracker { currentTime }
        assertEquals(UiChange.UNKNOWN, off.awaitSettled(off.mark(), 300, 2_000).change)

        val fresh = UiChangeTracker { currentTime }
        fresh.setListening(true)
        assertEquals(UiChange.UNKNOWN, fresh.awaitSettled(fresh.mark(), 300, 2_000).change)
    }

    @Test
    fun switchingOffDuringTheWaitIsUnknown() = runTest {
        val tracker = listeningTracker()
        val mark = tracker.mark()
        launch { delay(100); tracker.setListening(false) }
        assertEquals(UiChange.UNKNOWN, tracker.awaitSettled(mark, 300, 2_000).change)
    }

    @Test
    fun repeatedListeningKeepsTheFirstStart() = runTest {
        val tracker = listeningTracker()
        tracker.setListening(true)
        assertTrue(tracker.awaitSettled(tracker.mark(), 300, 2_000).settled)
    }

    @Test
    fun equalSequencesProveThatNothingChanged() = runTest {
        val tracker = listeningTracker()
        val first = tracker.mark()
        assertEquals(first.sequence, tracker.mark().sequence)

        tracker.setListening(false)
        tracker.setListening(true)
        delay(UiChangeTracker.SUBSCRIBE_GRACE_MS)
        val afterGap = tracker.mark()
        assertTrue(afterGap.sequence > first.sequence)

        val off = UiChangeTracker { currentTime }
        assertTrue(off.mark().sequence < off.mark().sequence)
    }
}
