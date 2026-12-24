package dev.droiddive.android.voice

import kotlin.math.sqrt

/**
 * Local energy-based speech detector over little-endian mono PCM16.
 *
 * Audio is cut into 10 ms frames, whatever the chunk size. A frame is loud when its RMS is above
 * both an absolute floor and a multiple of the background level. The background level follows the
 * quietest recent frames, so steady noise does not count as speech. Speech turns on after about
 * 100 ms of loud frames and stays on for about 500 ms after the last loud frame.
 *
 * Not thread-safe: call from one thread.
 */
class SpeechDetector(sampleRate: Int) {
    private val frameSamples = maxOf(1, sampleRate / 100)

    private var pendingByte = -1
    private var sumSquares = 0.0
    private var sampleCount = 0

    private var background = 0.0
    private var hasBackground = false
    private var loudRun = 0
    private var speaking = false
    private var holdFrames = 0

    /** Feeds [length] bytes of PCM16 from [data]. Returns true while speech is likely. */
    fun onPcm16(data: ByteArray, length: Int = data.size): Boolean {
        require(length in 0..data.size) { "length out of range" }
        var i = 0
        while (i < length) {
            val sample: Int
            if (pendingByte >= 0) {
                sample = (pendingByte or (data[i].toInt() shl 8)).toShort().toInt()
                pendingByte = -1
                i++
            } else if (i + 1 < length) {
                sample = ((data[i].toInt() and 0xFF) or (data[i + 1].toInt() shl 8)).toShort().toInt()
                i += 2
            } else {
                // A single trailing byte waits for its partner in the next chunk.
                pendingByte = data[i].toInt() and 0xFF
                i++
                continue
            }
            sumSquares += sample.toDouble() * sample
            sampleCount++
            if (sampleCount == frameSamples) {
                onFrame(sqrt(sumSquares / sampleCount))
                sumSquares = 0.0
                sampleCount = 0
            }
        }
        return speaking
    }

    /** Forgets the background level and any speech in progress. */
    fun reset() {
        pendingByte = -1
        sumSquares = 0.0
        sampleCount = 0
        background = 0.0
        hasBackground = false
        loudRun = 0
        speaking = false
        holdFrames = 0
    }

    private fun onFrame(rms: Double) {
        if (!hasBackground) {
            background = rms
            hasBackground = true
        }
        val loud = rms > maxOf(MIN_RMS, RATIO * background)
        if (loud) {
            loudRun++
            // Long loud stretches are probably steady noise, so let the background catch up.
            if (loudRun > LONG_LOUD_FRAMES) background += (rms - background) * RISE_LOUD
            if (!speaking && loudRun >= ON_FRAMES) speaking = true
            if (speaking) holdFrames = HOLD_FRAMES
        } else {
            loudRun = 0
            background = if (rms < background) rms else background + (rms - background) * RISE_QUIET
            if (speaking) {
                holdFrames--
                if (holdFrames <= 0) speaking = false
            }
        }
    }

    private companion object {
        /** Quietest level counted as speech, in int16 RMS units. */
        const val MIN_RMS = 400.0

        /** A frame must be this many times louder than the background. */
        const val RATIO = 2.5

        /** 100 ms of loud frames turns speech on. */
        const val ON_FRAMES = 10

        /** 500 ms of quiet after the last loud frame turns speech off. */
        const val HOLD_FRAMES = 50

        /** After this many loud frames in a row, the background starts to adapt. */
        const val LONG_LOUD_FRAMES = 200

        const val RISE_QUIET = 0.05
        const val RISE_LOUD = 0.02
    }
}
