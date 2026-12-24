package dev.droiddive.android.capture

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Takes every screenshot, for the voice session and for the worker, one at a time.
 *
 * It remembers the latest image with the change sequence at which it was taken. MediaProjection
 * delivers nothing while the screen is still, and whoever asked first has then used up the only
 * image; the remembered one is valid until something changes.
 */
class ScreenCamera(
    private val grab: suspend () -> Grab?,
    private val mayCapture: () -> Boolean,
    /** Changes with every UI change; null when changes cannot be told. */
    private val sequence: () -> Long?,
    /** Makes sure that new images leave out the conversation. False when that is not possible. */
    private val hideConversation: suspend () -> Boolean,
) {
    /** [showsConversation]: this app's own panel, with captions of the voice conversation, may be in it. */
    class Grab(val frame: CapturedFrame, val showsConversation: Boolean)

    /**
     * [frame] is set for [FrameStatus.SENT] (a new image) and for [FrameStatus.UNCHANGED] (the
     * remembered image, which still shows the screen).
     */
    class Shot(val status: FrameStatus, val frame: CapturedFrame?)

    private val mutex = Mutex()
    private var last: Grab? = null
    private var lastSequence: Long? = null

    /** For the voice model, which has the conversation anyway. */
    suspend fun take(): Shot = take(forWorker = false)

    /** For the task model, which must not get the conversation: such images are never returned. */
    suspend fun takeForWorker(): Shot = take(forWorker = true)

    private suspend fun take(forWorker: Boolean): Shot =
        mutex.withLock {
            if (!mayCapture()) return@withLock blocked()
            if (forWorker && !hideConversation()) return@withLock Shot(FrameStatus.UNAVAILABLE, null)
            val before = sequence()
            val frame =
                try {
                    grab()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            // A protected app may have opened while the image was taken.
            if (!mayCapture()) return@withLock blocked()
            if (frame != null) {
                last = frame
                lastSequence = before
            }
            val remembered = last?.takeUnless { forWorker && it.showsConversation }
            when {
                frame != null && remembered != null -> Shot(FrameStatus.SENT, frame.frame)
                frame == null && remembered != null && before != null && before == lastSequence && sequence() == before ->
                    Shot(FrameStatus.UNCHANGED, remembered.frame)
                else -> Shot(FrameStatus.UNAVAILABLE, null)
            }
        }

    private fun blocked(): Shot {
        last = null
        lastSequence = null
        return Shot(FrameStatus.BLOCKED, null)
    }
}
