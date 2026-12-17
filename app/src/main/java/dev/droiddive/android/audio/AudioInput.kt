package dev.droiddive.android.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * W05 audio input.
 *
 * Captures raw 16 kHz mono PCM16 little-endian microphone audio and delivers ~100 ms chunks
 * (3200 bytes, exact read size copies) to [onChunk] on a dedicated audio-priority thread
 * ("droiddive-audio-in").
 *
 * Decisions:
 * - AudioRecord.Builder with VOICE_COMMUNICATION source, falling back to MIC if the primary source
 *   fails to initialize or start. Buffer is at least 2x getMinBufferSize(), rounded up to whole chunks.
 * - Mute keeps AudioRecord running and discards captured samples; no stop/start churn.
 * - Caller owns RECORD_AUDIO permission; a missing permission surfaces as start() == false plus a
 *   concise onError message. The optional [context] is only a hint that platform audio effects may
 *   be enabled (passing null keeps the original behavior).
 * - Best-effort device echo cancellation and noise suppression: when [context] is non-null and the
 *   AudioRecord has started, platform [AcousticEchoCanceler] and [NoiseSuppressor] are created for
 *   `record.audioSessionId` and enabled only if available. All effect calls are wrapped so a missing
 *   or broken effects HAL never fails or delays audio start. Effects are disabled and released
 *   together with the AudioRecord on stop() and on the read-error release path; restarting enable
 *   fresh instances for the new session.
 * - stop() sets the volatile running flag, disables/releases audio effects, unblocks read via
 *   AudioRecord.stop(), joins the reader briefly, waits briefly on the emit lock, then releases
 *   AudioRecord. The bounded emit barrier prevents late onChunk calls after stop() in the common
 *   case without letting a stuck callback hang stop().
 * - onChunk/onError exceptions are contained so a bad callback never kills the capture thread/app.
 *
 * Risks:
 * - On unrecoverable read errors (e.g. microphone route lost / ERROR_DEAD_OBJECT) capture stops
 *   and reports via onError; the session owner must call start() again to recover.
 */
class AudioInput(
    private val onChunk: (ByteArray) -> Unit,
    private val onError: (String) -> Unit = {},
    private val context: Context? = null,
) {
    private val lifecycleLock = Any()
    private val emitLock = ReentrantLock()

    @Volatile
    private var running = false

    @Volatile
    private var muted = false

    private var audioRecord: AudioRecord? = null
    private var readerThread: Thread? = null

    @Volatile
    private var echoCanceler: AcousticEchoCanceler? = null

    @Volatile
    private var noiseSuppressor: NoiseSuppressor? = null

    val isRunning: Boolean
        get() = running

    /** True while a platform [AcousticEchoCanceler] was successfully enabled for the live session. */
    val isEchoCancellationActive: Boolean
        get() {
            val effect = echoCanceler ?: return false
            return try {
                effect.getEnabled()
            } catch (_: Throwable) {
                false
            }
        }

    fun setMuted(muted: Boolean) {
        this.muted = muted
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        var errorMessage: String? = null
        val started = synchronized(lifecycleLock) {
            if (running) return true

            val minBufferSize =
                AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_MASK, ENCODING)
            if (minBufferSize <= 0) {
                errorMessage = "Microphone configuration not supported on this device"
                return@synchronized false
            }
            val bufferSizeBytes = roundUpToChunkSize(maxOf(minBufferSize * 2, CHUNK_BYTES))

            for (source in AUDIO_SOURCES) {
                val record = try {
                    createRecord(source, bufferSizeBytes)
                } catch (e: SecurityException) {
                    errorMessage = "Microphone permission not granted"
                    return@synchronized false
                } catch (t: Throwable) {
                    errorMessage = "Unable to initialize microphone: ${t.conciseMessage()}"
                    continue
                }
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    releaseQuietly(record)
                    errorMessage = "Microphone unavailable"
                    continue
                }
                try {
                    record.startRecording()
                } catch (e: SecurityException) {
                    releaseQuietly(record)
                    errorMessage = "Microphone permission not granted"
                    return@synchronized false
                } catch (t: Throwable) {
                    releaseQuietly(record)
                    errorMessage = "Unable to start microphone: ${t.conciseMessage()}"
                    continue
                }
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    releaseQuietly(record)
                    errorMessage = "Microphone did not start recording"
                    continue
                }

                // Best-effort platform effects; never block or fail audio start on their failure.
                enableAudioEffects(record)

                audioRecord = record
                running = true
                val thread = Thread({ readLoop(record) }, THREAD_NAME)
                readerThread = thread
                return@synchronized try {
                    thread.start()
                    true
                } catch (t: Throwable) {
                    running = false
                    readerThread = null
                    audioRecord = null
                    releaseAudioEffects()
                    try {
                        record.stop()
                    } catch (_: Throwable) {
                    }
                    releaseQuietly(record)
                    errorMessage = "Unable to start microphone thread: ${t.conciseMessage()}"
                    false
                }
            }
            false
        }
        if (!started) reportError(errorMessage ?: "Unable to start audio input")
        return started
    }

    fun stop() {
        synchronized(lifecycleLock) {
            running = false
            val record = audioRecord
            audioRecord = null
            val thread = readerThread
            readerThread = null

            // Disable/release effects before stopping and releasing the AudioRecord they belong to.
            releaseAudioEffects()

            if (record != null) {
                try {
                    if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        record.stop()
                    }
                } catch (_: Throwable) {
                }
            }
            if (thread != null && thread !== Thread.currentThread() && thread.isAlive) {
                try {
                    thread.join(JOIN_TIMEOUT_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            // Bounded barrier: wait for an already in-flight onChunk to finish, never hang stop().
            try {
                if (emitLock.tryLock(EMIT_BARRIER_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    emitLock.unlock()
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (record != null) releaseQuietly(record)
        }
    }

    private fun readLoop(record: AudioRecord) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (_: Throwable) {
        }
        val buffer = ByteArray(CHUNK_BYTES)
        try {
            while (running) {
                val read = record.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) {
                    if (read < 0) {
                        if (running) fail(readErrorMessage(read))
                        break
                    }
                    continue
                }
                if (!running) break
                if (muted) continue

                var chunkError: String? = null
                emitLock.withLock {
                    if (running && !muted) {
                        try {
                            onChunk(buffer.copyOf(read))
                        } catch (t: Throwable) {
                            chunkError = "Audio chunk callback failed: ${t.conciseMessage()}"
                        }
                    }
                }
                val error = chunkError
                if (error != null) reportError(error)
            }
        } catch (t: Throwable) {
            if (t is InterruptedException) Thread.currentThread().interrupt()
            if (running) fail("Microphone input failed: ${t.conciseMessage()}")
        }
    }

    private fun fail(message: String) {
        var toRelease: AudioRecord? = null
        synchronized(lifecycleLock) {
            if (!running) return
            running = false
            toRelease = audioRecord
            audioRecord = null
            readerThread = null
            releaseAudioEffects()
        }
        val record = toRelease
        if (record != null) releaseQuietly(record)
        reportError(message)
    }

    private fun reportError(message: String) {
        try {
            onError(message)
        } catch (_: Throwable) {
        }
    }

    // RECORD_AUDIO is granted by the onboarding flow before a session can start; callers catch
    // SecurityException from start() if the permission was revoked meanwhile.
    @SuppressLint("MissingPermission")
    private fun createRecord(source: Int, bufferSizeBytes: Int): AudioRecord {
        val format = AudioFormat.Builder()
            .setEncoding(ENCODING)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(CHANNEL_MASK)
            .build()
        return AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSizeBytes)
            .build()
    }

    private fun readErrorMessage(code: Int): String = when (code) {
        AudioRecord.ERROR_DEAD_OBJECT -> "Microphone disconnected"
        AudioRecord.ERROR_INVALID_OPERATION -> "Microphone input unavailable"
        AudioRecord.ERROR_BAD_VALUE -> "Microphone input configuration error"
        else -> "Microphone input error ($code)"
    }

    /**
     * Best-effort platform AEC + NS for the record session. Called after AudioRecord has started;
     * must be called with [lifecycleLock] held. Never throws.
     */
    private fun enableAudioEffects(record: AudioRecord) {
        if (context == null) return
        releaseAudioEffects()
        try {
            val sessionId = record.audioSessionId
            if (sessionId <= 0) return

            val aecAvailable = try {
                AcousticEchoCanceler.isAvailable()
            } catch (_: Throwable) {
                false
            }
            if (aecAvailable) {
                val aec = try {
                    AcousticEchoCanceler.create(sessionId)
                } catch (_: Throwable) {
                    null
                }
                if (aec != null) {
                    val enabled = try {
                        aec.setEnabled(true) == AudioEffect.SUCCESS && aec.getEnabled()
                    } catch (_: Throwable) {
                        false
                    }
                    if (enabled) {
                        echoCanceler = aec
                    } else {
                        releaseEffectQuietly(aec)
                    }
                }
            }

            val nsAvailable = try {
                NoiseSuppressor.isAvailable()
            } catch (_: Throwable) {
                false
            }
            if (nsAvailable) {
                val ns = try {
                    NoiseSuppressor.create(sessionId)
                } catch (_: Throwable) {
                    null
                }
                if (ns != null) {
                    val enabled = try {
                        ns.setEnabled(true) == AudioEffect.SUCCESS && ns.getEnabled()
                    } catch (_: Throwable) {
                        false
                    }
                    if (enabled) {
                        noiseSuppressor = ns
                    } else {
                        releaseEffectQuietly(ns)
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    /** Disables then releases any active platform effects. Must never throw. */
    private fun releaseAudioEffects() {
        val aec = echoCanceler
        echoCanceler = null
        val ns = noiseSuppressor
        noiseSuppressor = null
        releaseEffectQuietly(aec)
        releaseEffectQuietly(ns)
    }

    private fun releaseEffectQuietly(effect: AudioEffect?) {
        if (effect == null) return
        try {
            effect.setEnabled(false)
        } catch (_: Throwable) {
        }
        try {
            effect.release()
        } catch (_: Throwable) {
        }
    }

    private fun releaseQuietly(record: AudioRecord) {
        try {
            record.release()
        } catch (_: Throwable) {
        }
    }

    private fun Throwable.conciseMessage(): String =
        message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val CHANNEL_MASK = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private const val CHUNK_BYTES = 3_200 // 100 ms of 16 kHz mono PCM16
        private const val THREAD_NAME = "droiddive-audio-in"
        private const val JOIN_TIMEOUT_MS = 500L
        private const val EMIT_BARRIER_TIMEOUT_MS = 250L
        private val AUDIO_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC,
        )

        private fun roundUpToChunkSize(bytes: Int): Int =
            ((bytes + CHUNK_BYTES - 1) / CHUNK_BYTES) * CHUNK_BYTES
    }
}
