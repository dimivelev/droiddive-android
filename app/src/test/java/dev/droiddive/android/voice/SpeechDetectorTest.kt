package dev.droiddive.android.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SpeechDetectorTest {
    private val rate = 16_000
    private val msBytes = 2 * rate / 1000

    private fun ms(n: Int) = rate * n / 1000

    /** Little-endian PCM16 bytes for [samples]. */
    private fun pcm(samples: IntArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, s ->
            out[2 * i] = (s and 0xFF).toByte()
            out[2 * i + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun silence(durationMs: Int) = IntArray(ms(durationMs))

    private fun tone(durationMs: Int, amplitude: Int, freq: Double = 200.0): IntArray =
        IntArray(ms(durationMs)) { i -> (amplitude * sin(2 * PI * freq * i / rate)).toInt() }

    /** Deterministic uniform noise in [-amplitude, amplitude]. */
    private fun noise(durationMs: Int, amplitude: Int, seed: Long = 42L): IntArray {
        var x = seed
        return IntArray(ms(durationMs)) {
            x = x * 1103515245L + 12345L
            val unit = ((x ushr 16) and 0x7FFF).toDouble() / 16384.0 - 1.0
            (unit * amplitude).toInt()
        }
    }

    /** Speech-like bursts: [burstMs] of tone, then [gapMs] of silence, repeated [count] times. */
    private fun bursts(count: Int, burstMs: Int, gapMs: Int, amplitude: Int): IntArray {
        var out = IntArray(0)
        repeat(count) {
            out += tone(burstMs, amplitude)
            out += silence(gapMs)
        }
        return out
    }

    /** Feeds [bytes] in chunks of [chunk] bytes and returns the state after each chunk. */
    private fun states(det: SpeechDetector, bytes: ByteArray, chunk: Int): List<Boolean> {
        val out = ArrayList<Boolean>()
        var pos = 0
        while (pos < bytes.size) {
            val n = minOf(chunk, bytes.size - pos)
            out.add(det.onPcm16(bytes.copyOfRange(pos, pos + n)))
            pos += n
        }
        return out
    }

    @Test
    fun silenceIsNeverSpeech() {
        val result = states(SpeechDetector(rate), pcm(silence(2_000)), chunk = 640)
        assertFalse(result.any { it })
    }

    @Test
    fun steadyNoiseIsNotSpeech() {
        val result = states(SpeechDetector(rate), pcm(noise(3_000, amplitude = 1_000)), chunk = 640)
        assertFalse(result.any { it })
    }

    @Test
    fun loudSteadyNoiseFromTheStartIsNotSpeech() {
        val result = states(SpeechDetector(rate), pcm(noise(3_000, amplitude = 6_000, seed = 7L)), chunk = 320)
        assertFalse(result.any { it })
    }

    @Test
    fun shortClickIsNotSpeech() {
        val stream = pcm(silence(300) + IntArray(ms(5)) { 20_000 } + silence(1_000))
        assertFalse(states(SpeechDetector(rate), stream, chunk = 640).any { it })
    }

    @Test
    fun speechTurnsOnAfterAboutOneHundredMilliseconds() {
        val stream = pcm(silence(200) + tone(1_000, amplitude = 6_000))
        val perMs = states(SpeechDetector(rate), stream, chunk = msBytes) // one state per millisecond
        // Speech starts at 200 ms, so it is on after about 300 ms.
        assertFalse(perMs[290])
        assertTrue(perMs[320])
    }

    @Test
    fun speechHoldsAboutFiveHundredMillisecondsAfterItEnds() {
        val stream = pcm(silence(200) + tone(1_000, amplitude = 6_000) + silence(1_000))
        val perMs = states(SpeechDetector(rate), stream, chunk = msBytes)
        // Speech ends at 1200 ms, so it is still on at 1600 ms and off by 1800 ms.
        assertTrue(perMs[1_200 + 400])
        assertFalse(perMs[1_200 + 600])
    }

    @Test
    fun speechBurstsWithShortGapsStayOn() {
        val stream = pcm(silence(300) + bursts(count = 5, burstMs = 300, gapMs = 200, amplitude = 6_000))
        val perMs = states(SpeechDetector(rate), stream, chunk = msBytes)
        // Speech starts at 300 ms and the last burst ends at 2600 ms. Every gap is shorter than the
        // hold, so the whole run is speech.
        for (t in 450 until 2_600) assertTrue("ms $t", perMs[t])
    }

    @Test
    fun quietSpeechAfterSilenceIsDetected() {
        val stream = pcm(silence(500) + tone(600, amplitude = 1_500))
        assertTrue(states(SpeechDetector(rate), stream, chunk = 640).any { it })
    }

    @Test
    fun speechInSteadyNoiseIsDetected() {
        val background = noise(2_000, amplitude = 800, seed = 3L)
        val speech = tone(800, amplitude = 6_000)
        val mixed = IntArray(background.size) { i ->
            if (i >= ms(1_000) && i < ms(1_800)) background[i] + speech[i - ms(1_000)] else background[i]
        }
        val perMs = states(SpeechDetector(rate), pcm(mixed), chunk = msBytes)
        assertFalse(perMs[900])
        assertTrue(perMs[1_500])
    }

    @Test
    fun oddChunkSizesGiveTheSameStateAtEveryFrameBoundary() {
        val stream = pcm(silence(200) + bursts(count = 4, burstMs = 250, gapMs = 300, amplitude = 5_000) + noise(500, 500))
        val frameBytes = 2 * (rate / 100)
        // refState[k] is the state after exactly k whole frames.
        val refState = listOf(false) + states(SpeechDetector(rate), stream, chunk = frameBytes)

        for (chunk in listOf(1, 3, 7, 501, 1023)) {
            val det = SpeechDetector(rate)
            var pos = 0
            while (pos < stream.size) {
                val n = minOf(chunk, stream.size - pos)
                val s = det.onPcm16(stream.copyOfRange(pos, pos + n))
                pos += n
                // The state only changes at frame boundaries, so it matches the last whole frame.
                assertEquals("chunk $chunk at byte $pos", refState[pos / frameBytes], s)
            }
        }
    }

    @Test
    fun lengthLimitsTheBytesRead() {
        val stream = pcm(silence(100) + tone(600, amplitude = 6_000))
        val det = SpeechDetector(rate)
        assertFalse(det.onPcm16(stream, length = 0))
        assertTrue(det.onPcm16(stream, length = stream.size))
    }

    @Test
    fun resetForgetsSpeech() {
        val det = SpeechDetector(rate)
        assertTrue(det.onPcm16(pcm(silence(100) + tone(500, amplitude = 6_000))))
        det.reset()
        assertFalse(det.onPcm16(pcm(silence(100))))
    }
}
