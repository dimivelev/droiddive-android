package dev.droiddive.android.protocol

import dev.droiddive.android.data.AppSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveConnectionTest {
    private val sockets = mutableListOf<FakeLiveSocket>()
    private val log = mutableListOf<String>()
    private var ended: LiveConnection.End? = null
    private var idle = true
    private var keepTrying = false

    private fun TestScope.connection(allowVideo: Boolean = true): LiveConnection =
        LiveConnection(
            scope = backgroundScope,
            openSocket = { FakeLiveSocket(it).also(sockets::add) },
            setup = LiveProtocol.buildSetup(AppSettings(), JsonArray(emptyList()), "sys", resumable = true),
            allowVideo = allowVideo,
            isIdle = { idle },
            keepTrying = { keepTrying },
            listener =
                object : LiveConnection.Listener {
                    override fun onConnected(kind: LiveConnection.Kind) {
                        log.add(kind.name)
                    }

                    override fun onEvent(event: ServerEvent) {
                        log.add(event::class.simpleName!!)
                    }

                    override fun onLost() {
                        log.add("lost")
                    }

                    override fun onAbsent() {
                        log.add("absent")
                    }

                    override fun onEnded(end: LiveConnection.End) {
                        log.add("ended")
                        ended = end
                    }
                },
            nowMs = { currentTime },
        ).also {
            it.start()
            runCurrent()
        }

    /** Connected, with a handle, and old enough to count as stable. */
    private fun TestScope.live(allowVideo: Boolean = true): LiveConnection {
        val connection = connection(allowVideo)
        sockets.last().ready()
        sockets.last().handle("h1")
        advanceTimeBy(31_000)
        log.clear()
        return connection
    }

    private fun answer(id: String): JsonArray =
        Json.parseToJsonElement("""[{"id":"$id","name":"open_app","response":{"ok":true}}]""").jsonArray

    @Test
    fun theFirstSetupAsksForHandles() =
        runTest {
            connection()
            val setup = sockets.single().setup!!["setup"]!!.jsonObject
            assertEquals(JsonObject(emptyMap()), setup["sessionResumption"])
            sockets.single().ready()
            assertEquals(listOf("FIRST"), log)
        }

    @Test
    fun aDropResumesWithTheLastGoodHandle() =
        runTest {
            val connection = live()
            sockets[0].handle("h2")
            sockets[0].handle(null)
            sockets[0].drop()
            assertFalse(connection.isConnected)
            assertFalse(connection.sendText("lost"))
            advanceTimeBy(501)
            assertEquals("h2", sockets[1].handle)
            assertFalse(connection.isConnected)
            sockets[1].ready()
            assertTrue(connection.isConnected)
            assertEquals(listOf("lost", "RESUMED"), log)
            advanceTimeBy(120_000)
            assertEquals(listOf("lost", "RESUMED"), log)
            assertEquals(2, sockets.size)
        }

    @Test
    fun nothingFromAnOldSocketIsHandled() =
        runTest {
            val connection = live()
            val old = sockets[0]
            old.call("c1")
            old.drop(1011)
            log.clear()
            old.call("c2")
            old.ready()
            old.handle("stale")
            old.listener.onEvent(ServerEvent.GoAway("1s"))
            old.drop(1000)
            advanceTimeBy(501)
            sockets[1].ready()
            old.call("c3")
            old.drop(1000)
            assertEquals(listOf("RESUMED"), log)
            assertEquals("h1", sockets[1].handle)
            assertTrue(connection.isConnected)

            // An answer to a call of the old connection must not reach the new one.
            assertFalse(connection.sendToolResponses(answer("c1")))
            assertTrue(sockets[1].sent.isEmpty())
            sockets[1].call("c4")
            assertTrue(connection.sendToolResponses(answer("c4")))
            assertEquals(1, sockets[1].sent.size)
        }

    @Test
    fun aHandleThatIsRefusedTwiceGivesANewSession() =
        runTest {
            live()
            sockets[0].drop()
            advanceTimeBy(501)
            sockets[1].drop(1008, "already exists")
            advanceTimeBy(1_001)
            assertEquals("h1", sockets[2].handle)
            sockets[2].drop(1008, "not found")
            advanceTimeBy(2_001)
            assertEquals(null, sockets[3].handle)
            sockets[3].ready()
            assertEquals(listOf("lost", "NEW"), log)
        }

    @Test
    fun aHandleIsKeptWhileTheNetworkIsDownAndDroppedWhenInvalid() =
        runTest {
            live()
            sockets[0].drop()
            repeat(4) {
                advanceTimeBy(8_001)
                sockets.last().drop()
            }
            advanceTimeBy(30_000)
            assertEquals("h1", sockets.last().handle)
            sockets.last().drop(1007, "bad handle")
            keepTrying = true
            advanceTimeBy(30_001)
            assertEquals(null, sockets.last().handle)
        }

    @Test
    fun absentAfterAMinuteThenGivesUpUnlessATaskIsOpen() =
        runTest {
            keepTrying = true
            live()
            sockets[0].drop()
            var seen = 1
            fun failAll() {
                while (seen < sockets.size) sockets[seen++].drop()
            }
            repeat(59) {
                advanceTimeBy(1_000)
                failAll()
            }
            assertEquals(listOf("lost"), log)
            repeat(300) {
                advanceTimeBy(1_000)
                failAll()
            }
            assertEquals(listOf("lost", "absent"), log)
            keepTrying = false
            repeat(31) {
                advanceTimeBy(1_000)
                failAll()
            }
            assertEquals(listOf("lost", "absent", "ended"), log)
            assertEquals(LiveConnection.End.GaveUp, ended)
            val count = sockets.size
            advanceTimeBy(100_000)
            assertEquals(count, sockets.size)
        }

    @Test
    fun aServerThatNeverAnswersTheSetupIsNotWaitedForForever() =
        runTest {
            live()
            sockets[0].drop()
            advanceTimeBy(501)
            assertFalse(sockets[1].closed)
            advanceTimeBy(LiveConnection.SETUP_TIMEOUT_MS + 1_001)
            assertTrue(sockets[1].closed)
            assertEquals(3, sockets.size)
            sockets[1].ready()
            assertEquals(listOf("lost"), log)
        }

    @Test
    fun closingDuringAReconnectEndsEverything() =
        runTest {
            val connection = live()
            sockets[0].drop()
            connection.close("client stop")
            advanceTimeBy(100_000)
            assertEquals(1, sockets.size)
            assertEquals(listOf("lost"), log)

            // Also while the new connection is being set up.
            log.clear()
            sockets.clear()
            val second = live()
            sockets[0].drop()
            advanceTimeBy(501)
            second.close("client stop")
            assertTrue(sockets[1].closed)
            sockets[1].ready()
            sockets[1].call("c1")
            assertFalse(second.isConnected)
            assertEquals(listOf("lost"), log)
        }

    @Test
    fun aGoAwaySwitchesWhenIdleOrWhenTimeRunsOut() =
        runTest {
            val connection = live()
            idle = false
            sockets[0].listener.onEvent(ServerEvent.GoAway("50s"))
            advanceTimeBy(20_000)
            assertTrue(connection.isConnected)
            idle = true
            advanceTimeBy(1_000)
            assertTrue(sockets[0].closed)
            assertEquals("h1", sockets[1].handle)
            sockets[1].ready()
            sockets[1].handle("h9")
            assertEquals(listOf("lost", "RESUMED"), log)

            idle = false
            sockets[1].listener.onEvent(ServerEvent.GoAway("9.5s"))
            advanceTimeBy(4_000)
            assertFalse(sockets[1].closed)
            advanceTimeBy(2_000)
            assertTrue(sockets[1].closed)
            advanceTimeBy(1_000)
            assertEquals("h9", sockets[2].handle)
        }

    @Test
    fun aCloseAfterAGoAwayIsNotTheEnd() =
        runTest {
            live()
            idle = false
            sockets[0].listener.onEvent(ServerEvent.GoAway("50s"))
            sockets[0].drop(1000)
            advanceTimeBy(501)
            assertEquals(2, sockets.size)
            assertEquals(null, ended)
        }

    @Test
    fun aRejectedKeyOrANormalCloseEndsTheSession() =
        runTest {
            connection()
            sockets[0].drop(1008, "API key not valid")
            assertEquals(LiveConnection.End.Closed(1008, "API key not valid"), ended)

            for ((code, reason) in listOf(1000 to "", 1007 to "bad", 1008 to "API key expired")) {
                ended = null
                sockets.clear()
                live()
                sockets[0].drop(code, reason)
                assertEquals(LiveConnection.End.Closed(code, reason), ended)
                assertEquals(listOf("ended"), log)
                advanceTimeBy(60_000)
                assertEquals(1, sockets.size)
            }

            // Being too quiet is no reason to end.
            ended = null
            sockets.clear()
            live()
            sockets[0].drop(1008, "Session closed due to client inactivity.")
            advanceTimeBy(501)
            assertEquals(null, ended)
            assertEquals(2, sockets.size)
        }

    @Test
    fun aServerThatKeepsClosingEndsTheSession() =
        runTest {
            live()
            sockets[0].drop(1011)
            repeat(LiveConnection.MAX_SHORT_LIVES) {
                advanceTimeBy(30_001)
                sockets.last().ready()
                sockets.last().drop(1011, "quota")
            }
            assertNotNull(ended)
        }

    @Test
    fun noVideoWhenItIsNotAllowed() =
        runTest {
            val connection = live(allowVideo = false)
            assertFalse(connection.sendVideoJpeg(ByteArray(3)))
            assertTrue(connection.sendAudio(ByteArray(2)))
            assertEquals(listOf("audio"), sockets[0].sent)
        }

    @Test
    fun aQuietSessionIsKeptAlive() =
        runTest {
            val connection = live()
            advanceTimeBy(115_000)
            assertTrue(sockets[0].sent.size >= 2)
            assertEquals(listOf("audio", "end"), sockets[0].sent.take(2))

            sockets[0].sent.clear()
            repeat(100) {
                connection.sendAudio(ByteArray(2))
                advanceTimeBy(1_000)
            }
            assertFalse("end" in sockets[0].sent)
        }
}
