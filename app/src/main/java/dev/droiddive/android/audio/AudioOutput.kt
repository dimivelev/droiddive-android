package dev.droiddive.android.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.ArrayDeque
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * W05 audio output.
 *
 * Streams 24 kHz mono PCM16 little-endian model audio to a streaming [AudioTrack] (USAGE_ASSISTANCE_ACCESSIBILITY,
 * CONTENT_TYPE_SPEECH). playPcm16() copies bytes into a bounded queue and returns immediately so the
 * WebSocket reader is never blocked; a dedicated writer thread performs blocking writes.
 *
 * Decisions:
 * - Buffer size is max(4 * getMinBufferSize(), 8192 bytes). Transfers use WRITE_BLOCKING in 100 ms
 *   slices so a barge-in interrupt is observed promptly between slices.
 * - Pending PCM is bounded to 10 s (480,000 bytes); on overflow the oldest queued audio is dropped so
 *   latency stays bounded and the newest speech survives.
 * - start() is idempotent and creates AudioTrack + writer thread ("droiddive-audio-out", audio priority).
 *   Playback is armed lazily: the track starts in a paused state and play() is called by the writer
 *   when the first audio arrives (or resumes after interrupt()).
 * - interrupt() clears the queue, bumps a generation counter, resets playback-drain accounting, marks
 *   paused, and calls pause()+flush() on the AudioTrack under the state lock. The writer never holds
 *   the lock while blocked in write(), so pause()+flush() from another thread cannot deadlock it;
 *   stale in-flight slices are discarded and the track is flushed again before resuming so nothing
 *   from before the barge-in plays.
 * - stop() is idempotent: signals stop, clears state, resets playback-drain accounting,
 *   pauses/flushes, joins the writer briefly, and releases the track. Any write/track exception marks
 *   the output stopped and logs without crashing.
 * - Playback-drain accounting: the writer pushes PCM into the AudioTrack buffer faster than real
 *   time, so queued byte counts alone cannot say when sound actually ends. A monotonic deadline
 *   (`SystemClock.elapsedRealtime()`) models the end of all audio accepted by playPcm16, using
 *   24 kHz mono PCM16 = 48,000 bytes/sec with durations rounded up to at least 1 ms:
 *   `deadline = max(now, deadline) + durationMs`. Because AudioTrack drains at real time and
 *   blocking writes pace the writer once the buffer is full, this stays accurate across queued,
 *   in-flight, and already-written-but-unplayed audio. It does not include AudioTrack startup/route
 *   latency (callers add an echo-tail cooldown). [remainingPlaybackMs] returns
 *   `max(0, deadline - now)` while running, and [hasPendingAudio] is true while running with either
 *   queued bytes or a live deadline. interrupt(), stop(), and writer failure reset the deadline;
 *   start() resets it so a restarted output never carries stale drain state. All accounting is
 *   guarded by [lock], held only briefly and never across AudioTrack.write(), so it cannot deadlock
 *   with the writer or interrupt/stop.
 *
 * Caveats:
 * - If playPcm16() overflows the 10 s queue bound, the oldest queued chunks are dropped but the
 *   deadline still extends for every accepted chunk (conservative overestimate of at most the
 *   dropped duration until the queue drains); the normal non-overflow path is exact.
 *
 * Risks:
 * - Route changes / audio server death can invalidate the AudioTrack (e.g. ERROR_DEAD_OBJECT); the
 *   output then marks itself stopped and the session owner should call start() again to recover.
 * - isPlaying reflects AudioTrack.playState == PLAYING, which remains true across brief underruns
 *   until interrupt()/stop()/failure.
 */
class AudioOutput {
    private val lock = ReentrantLock()
    private val hasAudio = lock.newCondition()
    private val queue = ArrayDeque<ByteArray>()
    private var queuedBytes = 0
    private var generation = 0L

    /** Monotonic epoch ms when all accepted audio is estimated to finish; 0 when nothing pending. */
    private var deadlineMs = 0L

    @Volatile
    private var running = false

    @Volatile
    private var paused = true

    @Volatile
    private var track: AudioTrack? = null

    private var worker: Thread? = null

    val isPlaying: Boolean
        get() {
            if (!running) return false
            val current = track ?: return false
            return try {
                current.playState == AudioTrack.PLAYSTATE_PLAYING
            } catch (_: Throwable) {
                false
            }
        }

    /**
     * Estimated milliseconds of audio still to play (queued + in-flight + AudioTrack buffer), or 0
     * when stopped/drained. Thread-safe; models real-time drain via a monotonic deadline.
     */
    fun remainingPlaybackMs(): Long {
        return lock.withLock {
            if (!running) {
                0L
            } else {
                val remaining = deadlineMs - SystemClock.elapsedRealtime()
                if (remaining > 0L) remaining else 0L
            }
        }
    }

    /**
     * True while running and either queued PCM bytes remain or [remainingPlaybackMs] is > 0.
     * Thread-safe; safe to poll from session/watchdog threads.
     */
    fun hasPendingAudio(): Boolean {
        return lock.withLock {
            if (!running) {
                false
            } else {
                queuedBytes > 0 || deadlineMs > SystemClock.elapsedRealtime()
            }
        }
    }

    fun start(): Boolean {
        lock.withLock {
            if (running) return true
            val newTrack = try {
                createTrack()
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to create AudioTrack: ${t.conciseMessage()}")
                null
            }
            if (newTrack == null || newTrack.state != AudioTrack.STATE_INITIALIZED) {
                if (newTrack != null) releaseQuietly(newTrack)
                return false
            }
            generation++
            queue.clear()
            queuedBytes = 0
            deadlineMs = 0L
            paused = true
            track = newTrack
            running = true
            val thread = Thread({ writerLoop(newTrack) }, THREAD_NAME)
            worker = thread
            return try {
                thread.start()
                true
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to start output thread: ${t.conciseMessage()}")
                running = false
                track = null
                worker = null
                releaseQuietly(newTrack)
                false
            }
        }
    }

    fun playPcm16(pcm: ByteArray) {
        if (pcm.isEmpty()) return
        lock.withLock {
            if (!running) return
            val data = if (pcm.size <= MAX_QUEUED_BYTES) {
                pcm.copyOf()
            } else {
                pcm.copyOfRange(pcm.size - MAX_QUEUED_BYTES, pcm.size)
            }
            val now = SystemClock.elapsedRealtime()
            var droppedDurationMs = 0L
            while (queuedBytes + data.size > MAX_QUEUED_BYTES && queue.isNotEmpty()) {
                val dropped = queue.removeFirst()
                queuedBytes -= dropped.size
                droppedDurationMs += bytesToDurationMs(dropped.size)
            }
            // Keep the playback-drain estimate honest when oldest queued audio is dropped.
            if (droppedDurationMs > 0L) {
                deadlineMs = maxOf(now, deadlineMs - droppedDurationMs)
            }
            queue.addLast(data)
            queuedBytes += data.size
            val durationMs = bytesToDurationMs(data.size)
            deadlineMs = maxOf(now, deadlineMs) + durationMs
            paused = false
            hasAudio.signalAll()
        }
    }

    fun interrupt() {
        lock.withLock {
            generation++
            queue.clear()
            queuedBytes = 0
            deadlineMs = 0L
            paused = true
            val current = track
            if (current != null) {
                try {
                    current.pause()
                } catch (_: Throwable) {
                }
                try {
                    current.flush()
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun stop() {
        var toStop: AudioTrack? = null
        var toJoin: Thread? = null
        lock.withLock {
            if (!running && track == null && worker == null) return
            running = false
            generation++
            queue.clear()
            queuedBytes = 0
            deadlineMs = 0L
            paused = true
            toStop = track
            toJoin = worker
            track = null
            worker = null
            hasAudio.signalAll()
            val current = toStop
            if (current != null) {
                try {
                    current.pause()
                } catch (_: Throwable) {
                }
                try {
                    current.flush()
                } catch (_: Throwable) {
                }
            }
        }
        val thread = toJoin
        if (thread != null && thread !== Thread.currentThread() && thread.isAlive) {
            try {
                thread.join(JOIN_TIMEOUT_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        val current = toStop
        if (current != null) releaseQuietly(current)
    }

    private fun writerLoop(ownTrack: AudioTrack) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (_: Throwable) {
        }
        try {
            while (true) {
                var chunk: ByteArray? = null
                var chunkGeneration = 0L
                lock.withLock {
                    while (running && track === ownTrack && (paused || queue.isEmpty())) {
                        hasAudio.await()
                    }
                    if (!running || track !== ownTrack) return
                    val next = queue.removeFirst()
                    queuedBytes -= next.size
                    chunk = next
                    chunkGeneration = generation
                    ensurePlayingLocked(ownTrack)
                }
                val data = chunk ?: continue
                if (!writeChunk(ownTrack, data, chunkGeneration)) return
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            fail(ownTrack, "Audio output worker interrupted")
        } catch (t: Throwable) {
            fail(ownTrack, "Audio output failed: ${t.conciseMessage()}")
        }
    }

    /** Must be called with [lock] held. */
    private fun ensurePlayingLocked(ownTrack: AudioTrack) {
        if (ownTrack.playState == AudioTrack.PLAYSTATE_PLAYING) return
        // Resuming after interrupt()/pause(): drop any stale bytes, then start playback again.
        try {
            ownTrack.flush()
        } catch (_: Throwable) {
        }
        ownTrack.play()
    }

    private fun writeChunk(ownTrack: AudioTrack, data: ByteArray, chunkGeneration: Long): Boolean {
        var offset = 0
        while (offset < data.size) {
            val state = lock.withLock {
                when {
                    !running || track !== ownTrack -> WRITE_EXIT
                    paused || chunkGeneration != generation -> WRITE_DISCARD
                    else -> WRITE_ACTIVE
                }
            }
            if (state == WRITE_EXIT) return false
            if (state == WRITE_DISCARD) return true

            val sliceLength = minOf(SLICE_BYTES, data.size - offset)
            val written = try {
                ownTrack.write(data, offset, sliceLength, AudioTrack.WRITE_BLOCKING)
            } catch (t: Throwable) {
                fail(ownTrack, "Audio output write failed: ${t.conciseMessage()}")
                return false
            }
            if (written < 0) {
                fail(ownTrack, "Audio output write error ($written)")
                return false
            }
            if (written == 0) {
                val keepGoing = lock.withLock {
                    when {
                        !running || track !== ownTrack -> false
                        paused || chunkGeneration != generation -> true
                        else -> {
                            hasAudio.awaitNanos(WRITE_RETRY_DELAY_NS)
                            true
                        }
                    }
                }
                if (!keepGoing) return false
                continue
            }
            offset += written
        }
        return true
    }

    private fun fail(failedTrack: AudioTrack, message: String) {
        var toRelease: AudioTrack? = null
        lock.withLock {
            if (track !== failedTrack) return
            running = false
            paused = true
            generation++
            queue.clear()
            queuedBytes = 0
            deadlineMs = 0L
            track = null
            worker = null
            hasAudio.signalAll()
            toRelease = failedTrack
        }
        Log.w(TAG, message)
        val current = toRelease ?: return
        try {
            current.pause()
        } catch (_: Throwable) {
        }
        try {
            current.flush()
        } catch (_: Throwable) {
        }
        releaseQuietly(current)
    }

    private fun createTrack(): AudioTrack? {
        val minBufferSize = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferSize <= 0) return null
        val bufferSizeBytes = maxOf(minBufferSize * 4, MIN_BUFFER_BYTES)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        return AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSizeBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun releaseQuietly(audioTrack: AudioTrack) {
        try {
            audioTrack.release()
        } catch (_: Throwable) {
        }
    }

    private fun bytesToDurationMs(bytes: Int): Long =
        maxOf(1L, (bytes.toLong() * 1000L + PCM_BYTES_PER_SECOND - 1L) / PCM_BYTES_PER_SECOND)

    private fun Throwable.conciseMessage(): String =
        message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName

    companion object {
        private const val TAG = "DroidDiveAudioOut"
        private const val SAMPLE_RATE = 24_000
        private const val PCM_BYTES_PER_SECOND = 48_000L // 24 kHz mono PCM16
        private const val THREAD_NAME = "droiddive-audio-out"
        private const val MIN_BUFFER_BYTES = 8_192
        private const val SLICE_BYTES = 4_800 // 100 ms of 24 kHz mono PCM16
        private const val MAX_QUEUED_BYTES = 480_000 // 10 s of 24 kHz mono PCM16
        private const val JOIN_TIMEOUT_MS = 500L
        private const val WRITE_RETRY_DELAY_NS = 5_000_000L // 5 ms
        private const val WRITE_EXIT = 0
        private const val WRITE_DISCARD = 1
        private const val WRITE_ACTIVE = 2
    }
}
