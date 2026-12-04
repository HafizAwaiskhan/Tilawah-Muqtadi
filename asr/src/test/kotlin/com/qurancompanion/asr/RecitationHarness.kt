package com.qurancompanion.asr

import com.qurancompanion.engine.recognition.RecognitionEvent
import com.qurancompanion.engine.recognition.RecognizerStatus
import com.qurancompanion.engine.recognition.TokenUnit
import com.qurancompanion.engine.reference.InMemoryQuranReference
import com.qurancompanion.engine.reference.QuranReference
import com.qurancompanion.engine.reference.WordRef
import com.qurancompanion.engine.session.Clock
import com.qurancompanion.engine.session.LukmaOffer
import com.qurancompanion.engine.session.OfferReason
import com.qurancompanion.engine.session.PracticeMode
import com.qurancompanion.engine.session.RecitationSessionController
import com.qurancompanion.engine.session.SessionConfig
import com.qurancompanion.engine.session.SessionInput
import com.qurancompanion.engine.session.TraceEvent
import com.qurancompanion.engine.session.format
import java.io.File
import java.sql.DriverManager
import kotlin.random.Random

/**
 * Reference exactly as the app builds it (EngineReferenceBuilder): matchKey = norm_skeleton,
 * waqfAfter = stop_marks holds a pause sign U+06D6..U+06DC except U+06D9.
 */
object AppReference {
    val reference: QuranReference by lazy {
        val words = ArrayList<WordRef>(77429)
        DriverManager.getConnection("jdbc:sqlite:${TestData.dbFile.path}").use { c ->
            c.createStatement().executeQuery("SELECT id, surah, ayah, word_index, norm_skeleton, stop_marks FROM word ORDER BY id").use { r ->
                while (r.next()) {
                    val marks = r.getString(6).orEmpty()
                    words += WordRef(r.getInt(1), r.getInt(2), r.getInt(3), r.getInt(4), r.getString(5),
                        waqfAfter = marks.any { it in '\u06D6'..'\u06DC' && it != '\u06D9' })
                }
            }
        }
        InMemoryQuranReference(words)
    }
}

/**
 * Drives audio through [AbdouRecognizer] → [RecitationSessionController] the way the app's
 * RecitationSessionManager does: 16 kHz PCM16 in chunks stamped with captureTimeMs, the app's
 * [EnergyVad] on 20 ms frames → SpeechActivity edges, a Tick every 250 ms, recognition events
 * forwarded in order. The session clock is the audio clock (+ [decodeDelayMs] per decoded event to
 * imitate a slower phone CPU).
 */
class RecitationHarness(
    private val ref: QuranReference = AppReference.reference,
    private val config: SessionConfig = SessionConfig(),
    private val recognizerConfig: AbdouConfig = AbdouConfig(),
    private val chunkMs: Int = 100,
    private val decodeDelayMs: Long = 0,
) {
    class Offer(val timeMs: Long, val offer: LukmaOffer)
    class Surfaced(val timeMs: Long, val wordId: Int, val type: String)

    class Result(
        val log: List<String>,
        val traces: List<TraceEvent>,
        val mistakeOffers: List<Offer>,
        val pauseOffers: List<Offer>,
        val surfaced: List<Surfaced>,
        /** wordId → first time it was matched by a committed update. */
        val matchedAt: Map<Int, Long>,
        val stableTokens: List<Pair<Long, String>>,
        /** Replay of everything the controller received from recognizer/VAD (for the :app manager test). */
        val replay: List<String>,
        val stats: RecognizerStats,
    )

    fun run(pcm: ShortArray, tailSilenceMs: Int = 8000, mode: PracticeMode = PracticeMode.RECITATION): Result {
        var now = 0L
        val ctl = RecitationSessionController(ref, TokenUnit.WORD, Clock { now }, config, newSessionId = { "harness" })
        val log = ArrayList<String>(); val traces = ArrayList<TraceEvent>()
        val mistakeOffers = ArrayList<Offer>(); val pauseOffers = ArrayList<Offer>(); val surfaced = ArrayList<Surfaced>()
        val matchedAt = HashMap<Int, Long>(); val stable = ArrayList<Pair<Long, String>>(); val replay = ArrayList<String>()
        fun t() = "%7.2fs".format(now / 1000.0)
        ctl.trace = { e ->
            traces += e
            log += "${t()} ${e.format(ref)}"
            if (e is TraceEvent.Stable) e.matchedWords.forEach { matchedAt.putIfAbsent(it, now) }
        }
        ctl.handle(SessionInput.Initialize); ctl.handle(SessionInput.PermissionsResult(true)); ctl.handle(SessionInput.ModelReady)
        ctl.handle(SessionInput.ReferenceReady); ctl.handle(SessionInput.StartSession(mode))
        ctl.handle(SessionInput.RecognizerStatusChanged(RecognizerStatus.Listening))
        val rec = AbdouRecognizer(TestData.model, TestData.vocab, recognizerConfig)
        val vad = EnergyVad()
        var lastOffer: LukmaOffer? = null
        var feedbackCount = 0
        fun observe() {
            val ui = ctl.uiState.value
            val o = ui.pendingOffer
            if (o != null && o != lastOffer) {
                (if (o.reason == OfferReason.MISTAKE) mistakeOffers else pauseOffers) += Offer(now, o)
                log += "${t()} >> UI offer ${o.reason} state=${ui.state}"
            }
            lastOffer = o
            if (ui.feedbackCount > feedbackCount) {
                ui.feedback.takeLast(ui.feedbackCount - feedbackCount).forEach { surfaced += Surfaced(now, it.wordId, it.type.name) }
                feedbackCount = ui.feedbackCount
            }
        }
        fun deliver(evs: List<RecognitionEvent>) {
            for (e in evs) {
                now += decodeDelayMs
                if (e.isStable) e.tokens.forEach { stable += now to it.text }
                replay += "R\t$now\t${if (e.isStable) 1 else 0}\t${e.timestampMs}\t" +
                    e.tokens.joinToString(";") { "${it.text}|${it.startMs}|${it.endMs}|${it.confidence}" }
                ctl.handle(SessionInput.Recognition(e)); observe()
            }
        }
        val rnd = Random(7)
        val total = pcm.size + tailSilenceMs * 16
        val chunk = chunkMs * 16
        var nextTick = 250L
        var pos = 0
        while (pos < total) {
            val len = minOf(chunk, total - pos)
            val buf = ShortArray(len) { i -> if (pos + i < pcm.size) pcm[pos + i] else (rnd.nextInt(41) - 20).toShort() }
            val capture = pos / 16L
            now = (pos + len) / 16L
            var f = 0
            while (f < len) {
                val fl = minOf(320, len - f)
                vad.process(buf.copyOfRange(f, f + fl))?.let { speaking ->
                    replay += "V\t$now\t${if (speaking) 1 else 0}"
                    ctl.handle(SessionInput.SpeechActivity(speaking)); observe()
                }
                f += fl
            }
            deliver(rec.accept(buf, 0, len, captureTimeMs = capture))
            while (now >= nextTick) { replay += "T\t$now"; ctl.handle(SessionInput.Tick); observe(); nextTick += 250 }
            pos += len
        }
        return Result(log, traces, mistakeOffers, pauseOffers, surfaced, matchedAt, stable, replay, rec.stats)
    }

    companion object {
        fun readPcm(f: File): ShortArray = TestData.shorts(f.readBytes())
    }
}

/** Degradations imitating a learner on a phone (deterministic). */
object Augment {
    fun gainDb(x: ShortArray, db: Double): ShortArray {
        val g = Math.pow(10.0, db / 20)
        return ShortArray(x.size) { (x[it] * g).toInt().coerceIn(-32768, 32767).toShort() }
    }

    private fun rms(x: ShortArray): Double {
        var s = 0.0; var n = 0
        for (v in x) if (v.toInt() != 0) { s += v.toDouble() * v; n++ }
        return Math.sqrt(s / maxOf(1, n))
    }

    /** Room-like noise (brown-ish: integrated white noise, high-passed) at [snrDb] below the speech RMS. */
    fun noise(x: ShortArray, snrDb: Double, seed: Int = 1): ShortArray {
        val r = java.util.Random(seed.toLong())
        val n = DoubleArray(x.size)
        var b = 0.0; var hp = 0.0; var prev = 0.0
        for (i in n.indices) {
            b = 0.98 * b + r.nextGaussian(); hp = 0.995 * (hp + b - prev); prev = b; n[i] = hp + 0.3 * r.nextGaussian()
        }
        val nr = Math.sqrt(n.sumOf { it * it } / n.size)
        val target = rms(x) / Math.pow(10.0, snrDb / 20)
        return ShortArray(x.size) { (x[it] + n[it] / nr * target).toInt().coerceIn(-32768, 32767).toShort() }
    }

    /** Phone-mic-like band limiting: 2nd-order high-pass 300 Hz + low-pass 3400 Hz (RBJ biquads). */
    fun phoneBand(x: ShortArray): ShortArray {
        val y = biquad(biquad(x.map { it.toDouble() }.toDoubleArray(), 300.0, high = true), 3400.0, high = false)
        return ShortArray(x.size) { y[it].toInt().coerceIn(-32768, 32767).toShort() }
    }

    private fun biquad(x: DoubleArray, f0: Double, high: Boolean, q: Double = 0.707): DoubleArray {
        val w = 2 * Math.PI * f0 / 16000; val a = Math.sin(w) / (2 * q); val c = Math.cos(w)
        val b0 = if (high) (1 + c) / 2 else (1 - c) / 2
        val b1 = if (high) -(1 + c) else 1 - c
        val a0 = 1 + a; val a1 = -2 * c; val a2 = 1 - a
        val y = DoubleArray(x.size)
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        for (i in x.indices) {
            val v = (b0 * x[i] + b1 * x1 + b0 * x2 - a1 * y1 - a2 * y2) / a0
            x2 = x1; x1 = x[i]; y2 = y1; y1 = v; y[i] = v
        }
        return y
    }

    val all: Map<String, (ShortArray) -> ShortArray> = linkedMapOf(
        "-20dB" to { x -> gainDb(x, -20.0) },
        "-30dB" to { x -> gainDb(x, -30.0) },
        "noise15dB" to { x -> noise(x, 15.0) },
        "phone" to { x -> phoneBand(x) },
        "learner(phone,noise20dB,-25dB)" to { x -> gainDb(noise(phoneBand(x), 20.0), -25.0) },
    )
}
