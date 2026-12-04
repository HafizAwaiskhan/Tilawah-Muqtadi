package com.qurancompanion.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** On-device audio path pieces that run on the JVM: resampling, WAV I/O, VAD at low levels. */
class AudioIoTest {
    private fun tone(rate: Int, hz: Double, seconds: Double, amp: Double) =
        ShortArray((rate * seconds).toInt()) { (amp * 32767 * sin(2 * PI * hz * it / rate)).toInt().toShort() }

    private fun zeroCrossings(x: ShortArray, from: Int, to: Int): Int {
        var n = 0
        for (i in from + 1 until to) if ((x[i - 1] < 0) != (x[i] < 0)) n++
        return n
    }

    private fun rms(x: ShortArray, from: Int, to: Int) = EnergyVad.rms(x.copyOfRange(from, to))

    @Test fun resampleToSixteenKilohertzKeepsPitchLevelAndLength() {
        for (rate in listOf(48_000, 44_100)) {
            val src = tone(rate, 440.0, 2.0, 0.3)
            // Streamed in 20 ms reads, as AudioCapture does.
            val r = StreamingResampler(rate, 16_000)
            val out = ArrayList<Short>()
            var p = 0
            while (p < src.size) { val n = minOf(rate / 50, src.size - p); r.process(src, p, n).forEach { out += it }; p += n }
            val y = out.toShortArray()
            assertTrue("$rate: length ${y.size}", abs(y.size - 32_000) < 64)
            // 1 s in the middle: 440 Hz → 880 zero crossings.
            assertEquals("$rate: frequency", 880.0, zeroCrossings(y, 8_000, 24_000).toDouble(), 3.0)
            assertEquals("$rate: level", 0.3 / Math.sqrt(2.0), rms(y, 8_000, 24_000), 0.01)
            // One-shot conversion agrees.
            val c = StreamingResampler.convert(src, rate, 16_000)
            assertEquals(32_000, c.size)
            assertEquals(0.3 / Math.sqrt(2.0), rms(c, 8_000, 24_000), 0.01)
        }
    }

    @Test fun resamplerRejectsContentAboveTheNewNyquist() {
        val y = StreamingResampler.convert(tone(48_000, 12_000.0, 1.0, 0.5), 48_000, 16_000)
        assertTrue("aliased energy ${rms(y, 2_000, 14_000)}", rms(y, 2_000, 14_000) < 0.01)
    }

    @Test fun passThroughAtSixteenKilohertz() {
        val x = tone(16_000, 300.0, 0.1, 0.1)
        assertTrue(StreamingResampler(16_000, 16_000).process(x).contentEquals(x))
    }

    @Test fun wavRoundTrip() {
        val f = File.createTempFile("qc-diag", ".wav")
        try {
            val x = tone(16_000, 200.0, 0.5, 0.25)
            Wav.Writer(f, 16_000).use { w -> w.write(x, 0, 3000); w.write(x, 3000, x.size - 3000) }
            assertEquals(44L + x.size * 2, f.length())
            val a = Wav.read(f)
            assertEquals(16_000, a.sampleRate)
            assertTrue(a.pcm.contentEquals(x))
        } finally { f.delete() }
    }

    /** Syllable-like speech: a 150 Hz voice modulated at 4 Hz with short dips, at [dbfs] RMS. */
    private fun speech(seconds: Double, dbfs: Double): ShortArray {
        val amp = Math.pow(10.0, dbfs / 20) * Math.sqrt(2.0) / 0.8
        return ShortArray((16_000 * seconds).toInt()) { i ->
            val t = i / 16_000.0
            val env = 0.35 + 0.65 * abs(sin(PI * 4 * t))
            (amp * env * 32767 * sin(2 * PI * 150 * t)).toInt().toShort()
        }
    }

    private fun EnergyVad.edges(x: ShortArray): List<Pair<Int, Boolean>> {
        val out = ArrayList<Pair<Int, Boolean>>()
        var p = 0
        while (p + 320 <= x.size) { process(x.copyOfRange(p, p + 320))?.let { out += p / 16 to it }; p += 320 }
        return out
    }

    @Test fun vadFollowsQuietSpeechWithoutFalseEnds() {
        for (db in listOf(-20.0, -30.0, -38.0)) {
            val noise = java.util.Random(3)
            val room = ShortArray(16_000) { (noise.nextGaussian() * 3).toInt().toShort() } // ≈ −80 dBFS
            val x = room + speech(12.0, db) + room + room
            val e = EnergyVad().edges(x)
            assertEquals("$db dBFS: one start and one end, got $e", listOf(true, false), e.map { it.second })
            assertTrue("$db dBFS: start near 1 s (${e[0].first} ms)", e[0].first in 1_000..1_200)
            assertTrue("$db dBFS: end after speech (${e[1].first} ms)", e[1].first in 13_000..13_700)
        }
    }
}
