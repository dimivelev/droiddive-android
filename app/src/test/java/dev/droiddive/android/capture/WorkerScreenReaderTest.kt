package dev.droiddive.android.capture

import dev.droiddive.android.control.SettleResult
import dev.droiddive.android.control.ToolResult
import dev.droiddive.android.control.UiChange
import dev.droiddive.android.control.UiChangeMark
import dev.droiddive.android.control.UiChangeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WorkerScreenReaderTest {
    private var sequence = 0L
    private var allowed = true
    private var next: ByteArray? = byteArrayOf(1)
    private var onGrab: suspend () -> Unit = {}
    private var onRead: () -> Unit = {}
    private var reads = 0
    private var showsConversation = false
    private var canHide = true
    private var ownApp: () -> Boolean = { false }

    private val changes =
        object : UiChangeSource {
            override fun mark() = UiChangeMark(sequence, 0L)

            override suspend fun awaitSettled(since: UiChangeMark, quietMs: Long, maxMs: Long) =
                SettleResult(if (sequence == since.sequence) UiChange.NO_CHANGE else UiChange.CHANGED, true, 0L)
        }

    private val camera =
        ScreenCamera(
            grab = {
                onGrab()
                next?.let { ScreenCamera.Grab(CapturedFrame(it, 1, 1), showsConversation) }
            },
            mayCapture = { allowed },
            sequence = { sequence },
            hideConversation = {
                if (canHide) showsConversation = false
                canHide
            },
        )

    private val reader =
        WorkerScreenReader(changes, camera, { ownApp() }, { null }) {
            reads++
            onRead()
            ToolResult.ok("controls", buildJsonObject { put("observation_id", "o$reads") })
        }

    @Test
    fun aStillScreenReusesTheImageSomebodyElseTook() =
        runTest {
            camera.take() // the voice session got the only image
            next = null
            val seen = reader.observe(null)
            assertEquals(FrameStatus.UNCHANGED, seen.frame)
            assertArrayEquals(byteArrayOf(1), seen.jpeg)
            assertEquals("o1", seen.observationId)
            assertTrue(seen.settled)

            sequence++
            val later = reader.observe(null)
            assertEquals(FrameStatus.UNAVAILABLE, later.frame)
            assertNull(later.jpeg)
        }

    @Test
    fun aProtectedScreenGivesNoImageNotEvenAnOldOne() =
        runTest {
            reader.observe(null)
            allowed = false
            assertNull(reader.observe(null).jpeg)
            allowed = true
            next = null
            assertEquals(FrameStatus.UNAVAILABLE, reader.observe(null).frame)
        }

    @Test
    fun anImageIsDroppedIfAProtectedAppOpenedMeanwhile() =
        runTest {
            onGrab = { allowed = false }
            val seen = reader.observe(null)
            assertEquals(FrameStatus.BLOCKED, seen.frame)
            assertNull(seen.jpeg)
        }

    @Test
    fun imageAndControlsAreTakenAgainIfTheScreenChangedBetweenThem() =
        runTest {
            onRead = { if (reads == 1) sequence++ }
            val seen = reader.observe(reader.mark())
            assertEquals("o2", seen.observationId)
            assertTrue(seen.settled)

            onRead = { sequence++ }
            assertFalse(reader.observe(reader.mark()).settled)
        }

    @Test
    fun aPictureWithTheConversationNeverReachesTheWorker() =
        runTest {
            showsConversation = true
            assertEquals(FrameStatus.SENT, camera.take().status) // the voice model may have it
            next = null
            assertEquals(FrameStatus.UNAVAILABLE, camera.takeForWorker().status)

            showsConversation = true
            next = byteArrayOf(2)
            canHide = false
            assertNull(reader.observe(null).jpeg)
            canHide = true
            assertArrayEquals(byteArrayOf(2), reader.observe(null).jpeg)

            // The HUD became recordable again while the image was taken.
            onGrab = { showsConversation = true }
            assertNull(reader.observe(null).jpeg)
        }

    @Test
    fun ourOwnScreenIsNeverReadForTheWorker() =
        runTest {
            ownApp = { currentTime < 1_000 }
            onGrab = { assertTrue(currentTime >= 1_000) }
            assertEquals(FrameStatus.SENT, reader.observe(null).frame)

            onGrab = {}
            ownApp = { true }
            val seen = reader.observe(null)
            assertNull(seen.jpeg)
            assertNull(seen.controls)
        }

    @Test
    fun capturesNeverOverlap() =
        runTest {
            var running = 0
            var most = 0
            onGrab = {
                running++
                most = maxOf(most, running)
                delay(50)
                running--
            }
            List(3) { async { camera.take() } }.awaitAll()
            assertEquals(1, most)
        }
}
