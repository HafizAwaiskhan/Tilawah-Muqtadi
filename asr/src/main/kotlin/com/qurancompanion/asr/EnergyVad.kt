package com.qurancompanion.asr

import kotlin.math.max
import kotlin.math.sqrt

/**
 * (Lives in :asr so the JVM mistake-corpus harness runs exactly the app's VAD.)
 * Small RMS energy voice-activity detector for 16 kHz PCM16 frames. It only provides speech
 * on/off edges for the pause detector (SessionInput.SpeechActivity); recognition itself does
 * not depend on it.
 *
 * - Threshold adapts to the noise floor: speech when RMS > max([minRms], noiseFloor × [noiseRatio]).
 *   The noise floor tracks the minimum frame RMS of the last 3 s (minimum statistics); it rises
 *   only slowly while speech is on.
 * - Speech starts after [attackMs] of consecutive loud audio and ends after [hangoverMs] of quiet
 *   audio (so breaths between syllables do not toggle it).
 */
class EnergyVad(
    private val sampleRate: Int = 16_000,
    private val minRms: Double = 0.006,
    private val noiseRatio: Double = 3.0,
    private val attackMs: Long = 60,
    private val hangoverMs: Long = 400,
) {
    var speaking = false
        private set
    var noiseFloor = minRms / noiseRatio
        private set
    private val recent = DoubleArray((MIN_WINDOW_MS * sampleRate / 1000 / 320).toInt().coerceAtLeast(1))
    private var recentPos = 0
    private var recentCount = 0
    private var loudMs = 0L
    private var quietMs = 0L

    /** Feeds one frame; returns true/false on a speech start/end edge, null otherwise. */
    fun process(frame: ShortArray): Boolean? {
        if (frame.isEmpty()) return null
        val frameMs = frame.size * 1000L / sampleRate
        val r = rms(frame)
        val threshold = max(minRms, noiseFloor * noiseRatio)
        val loud = r > threshold
        // Minimum statistics: the floor follows the quietest frame of the last ~3 s — down quickly,
        // up slowly. (The former "update on every non-loud frame" let the floor creep up to the
        // level of continuous speech, which then produced false speech-end edges mid-recitation.)
        recent[recentPos] = r; recentPos = (recentPos + 1) % recent.size; if (recentCount < recent.size) recentCount++
        var target = r
        for (i in 0 until recentCount) if (recent[i] < target) target = recent[i]
        // While speaking the floor rises only very slowly (time constant ~20 s): in sustained speech
        // with little dynamics (a long madd, a quiet monotone voice) the 3 s minimum is the speech
        // itself, and following it would end speech mid-word.
        val up = if (speaking) SPEAKING_RISE else 0.03
        noiseFloor = if (target < noiseFloor) 0.8 * noiseFloor + 0.2 * target else (1 - up) * noiseFloor + up * target
        if (loud) { loudMs += frameMs; quietMs = 0 } else { quietMs += frameMs; loudMs = 0 }
        return when {
            !speaking && loudMs >= attackMs -> { speaking = true; true }
            speaking && quietMs >= hangoverMs -> { speaking = false; false }
            else -> null
        }
    }

    fun reset() {
        speaking = false; loudMs = 0; quietMs = 0; noiseFloor = minRms / noiseRatio; recentPos = 0; recentCount = 0
    }

    companion object {
        /** Window of the noise-floor minimum tracker. */
        const val MIN_WINDOW_MS = 3000L
        private const val SPEAKING_RISE = 0.001

        /** RMS normalised to full scale (0..1). */
        fun rms(frame: ShortArray): Double {
            var sum = 0.0
            for (s in frame) { val v = s / 32768.0; sum += v * v }
            return sqrt(sum / frame.size)
        }
    }
}
