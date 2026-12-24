package dev.droiddive.android.control

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Thrown instead of sending an action that is no longer wanted. It is a CancellationException so
 * that no catch-all on the way out turns it into an ordinary failure.
 */
class StaleActionException(val code: String, message: String) : CancellationException(message)

/** The control an action is about to touch, as read at the last moment. */
data class TouchTarget(val label: String?, val className: String?, val viewId: String?)

/**
 * Makes "is this action still wanted?" and "give it to Android" one step. Stop and update first
 * withdraw the permission and then call [awaitIdle], so an action is either never sent or was
 * already on its way.
 */
class HandOffLock {
    private val lock = ReentrantLock()

    internal fun <T> send(check: () -> Unit, effect: () -> T): T = lock.withLock {
        check()
        effect()
    }

    /**
     * Waits for a hand-off in progress. A call into a hanging app can take seconds, so the wait is
     * short: whatever still runs after it had passed its check before this call.
     */
    fun awaitIdle() {
        try {
            if (lock.tryLock(MAX_WAIT_MS, TimeUnit.MILLISECONDS)) lock.unlock()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private companion object {
        const val MAX_WAIT_MS = 100L
    }
}

/** The gate's permission for one action, carried to the controller in the coroutine context. */
class HandOff(
    private val lock: HandOffLock,
    private val check: () -> Unit,
    private val checkTarget: (TouchTarget) -> Unit = {},
    private val checkScreen: () -> Unit = {},
) : AbstractCoroutineContextElement(HandOff) {
    companion object Key : CoroutineContext.Key<HandOff>

    /** True once anything was given to Android under this permission. */
    @Volatile
    var used = false
        private set

    internal fun <T> send(effect: () -> T): T = lock.send(check) {
        used = true
        effect()
    }

    internal fun touching(target: TouchTarget) = checkTarget(target)

    /** Asks Android, so it is not done under the lock, where it could delay a stop. */
    internal fun onScreen() = checkScreen()
}

/** Sends effects to Android for one call. Every effect goes through [invoke], or [onScreen] and [handOver]. */
class EffectSender internal constructor(private val context: CoroutineContext) {
    private val handOff = context[HandOff]

    /** Runs [effect], or throws a CancellationException if the call was cancelled or withdrawn. */
    operator fun <T> invoke(effect: () -> T): T {
        onScreen()
        return handOver(effect)
    }

    /** Throws if another app came to the front, for actions that go to whatever is there. */
    fun onScreen() {
        handOff?.onScreen()
    }

    /** [invoke] without [onScreen], for the main thread, which must not wait for other apps. */
    fun <T> handOver(effect: () -> T): T {
        val checked = {
            context.ensureActive()
            effect()
        }
        return if (handOff == null) checked() else handOff.send(checked)
    }

    /** Throws if [target] is not the control that was allowed. */
    fun touching(target: TouchTarget) {
        handOff?.touching(target)
    }
}

suspend fun effectSender(): EffectSender = EffectSender(currentCoroutineContext())
