package dev.droiddive.android.control

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class HandOffLockTest {
    /** After a permit is withdrawn and awaitIdle returned, no effect may start any more. */
    @Test
    fun nothingIsSentAfterWithdrawal() {
        repeat(2_000) {
            val lock = HandOffLock()
            var wanted = true
            val sent = AtomicInteger()
            val started = CountDownLatch(1)
            val worker = thread {
                val handOff = HandOff(lock, { if (!wanted) throw StaleActionException("X", "x") })
                started.countDown()
                try {
                    while (true) handOff.send { sent.incrementAndGet() }
                } catch (_: StaleActionException) {
                }
            }
            started.await()
            synchronized(this) { wanted = false }
            lock.awaitIdle()
            val atReturn = sent.get()
            worker.join()
            assertEquals(atReturn, sent.get())
        }
    }
}
