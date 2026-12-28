package dev.droiddive.android.capture

import dev.droiddive.android.capture.VisibleWindow.Kind.APPLICATION
import dev.droiddive.android.capture.VisibleWindow.Kind.SYSTEM
import dev.droiddive.android.control.SafetyPolicy
import dev.droiddive.android.control.SettleResult
import dev.droiddive.android.control.ToolResult
import dev.droiddive.android.control.UiChange
import dev.droiddive.android.control.UiChangeMark
import dev.droiddive.android.control.UiChangeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenObserverTest {
    private class FakeChanges : UiChangeSource {
        var sequence = 0L

        override fun mark() = UiChangeMark(sequence, 0L)

        override suspend fun awaitSettled(since: UiChangeMark, quietMs: Long, maxMs: Long) =
            SettleResult(if (sequence == since.sequence) UiChange.NO_CHANGE else UiChange.CHANGED, true, 0L)
    }

    private var frame: CapturedFrame? = CapturedFrame(byteArrayOf(1), 1, 1)
    private var allowed = true
    private var captureMs = 0L
    private val sentAt = mutableListOf<Long>()

    private fun TestScope.observer(changes: UiChangeSource?, controls: () -> ToolResult = { ToolResult.ok("ok") }) =
        ScreenObserver(
            changes = changes,
            captureFrame = {
                val taken = frame
                delay(captureMs)
                taken
            },
            sendFrame = { sentAt.add(currentTime) },
            readControls = { controls() },
            mayCapture = { allowed },
            nowMs = { currentTime },
        )

    @Test
    fun framesStayAtLeastOneSecondApart() =
        runTest {
            val observer = observer(FakeChanges())
            assertTrue(observer.sendPeriodicFrame())
            assertEquals(FrameStatus.SENT, observer.observeAfterAction(observer.mark()).frame)
            assertEquals(listOf(0L, 1_000L), sentAt)
        }

    @Test
    fun aFrameCapturedBeforeAnActionIsNotSentOnceTheActionStarted() =
        runTest {
            captureMs = 200
            val observer = observer(FakeChanges())
            val periodic = async { observer.sendPeriodicFrame() }
            delay(100)
            launch { observer.duringAction { delay(500) } }
            assertFalse(periodic.await())
            assertFalse(observer.sendPeriodicFrame())
            assertTrue(sentAt.isEmpty())
        }

    @Test
    fun aMissingImageCountsAsCurrentOnlyIfNothingChanged() =
        runTest {
            val changes = FakeChanges()
            val observer = observer(changes)
            observer.sendPeriodicFrame()
            frame = null
            assertEquals(FrameStatus.UNCHANGED, observer.observeAfterAction(observer.mark()).frame)

            val before = observer.mark()
            changes.sequence++
            val seen = observer.observeAfterAction(before)
            assertEquals(UiChange.CHANGED, seen.change)
            assertEquals(FrameStatus.UNAVAILABLE, seen.frame)
        }

    @Test
    fun withoutAChangeSourceTheResultIsUnknown() =
        runTest {
            val observer = observer(changes = null)
            val seen = observer.observeAfterAction(observer.mark())
            assertEquals(UiChange.UNKNOWN, seen.change)
            assertEquals(ScreenObserver.FALLBACK_SETTLE_MS, seen.settleMs)
        }

    @Test
    fun aProtectedScreenSendsNoFrameAndRefusedControlsAreDropped() =
        runTest {
            allowed = false
            val observer = observer(FakeChanges(), controls = { ToolResult.failure("denied") })
            val seen = observer.observeAfterAction(observer.mark())
            assertEquals(FrameStatus.BLOCKED, seen.frame)
            assertNull(seen.controls)
            assertFalse(observer.sendPeriodicFrame())
            assertTrue(sentAt.isEmpty())
        }

    @Test
    fun blockedAppsAndTheShadePreventCaptureButTheStatusBarDoesNot() {
        val blocked = SafetyPolicy(strict = true)::isBlockedPackage
        val app = VisibleWindow(APPLICATION, "com.example.notes", activeOrFocused = true)
        val statusBar = VisibleWindow(SYSTEM, "com.android.systemui", activeOrFocused = false)

        assertTrue(CapturePolicy.mayCapture(listOf(app, statusBar), blocked))
        assertFalse(CapturePolicy.mayCapture(listOf(app, statusBar.copy(activeOrFocused = true)), blocked))
        val besideApp = VisibleWindow(APPLICATION, "com.revolut.revolut", activeOrFocused = false)
        assertFalse(CapturePolicy.mayCapture(listOf(app, besideApp), blocked))
        assertEquals(besideApp.packageName, CapturePolicy.blocker(listOf(app, besideApp), blocked))
    }
}
