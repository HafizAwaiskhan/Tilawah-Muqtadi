package com.qurancompanion.asr

import com.qurancompanion.engine.session.format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Mistake corpus (tools/mistake_corpus/build_corpus.py: real Alafasy audio spliced into deletion /
 * substitution / repetition / skip / self-correction variants) streamed through the app pipeline
 * ([RecitationHarness]). Logs every engine decision to models/mistake_corpus/logs/ and writes the
 * controller's input stream to models/mistake_corpus/replay/ (replayed through the app's session
 * manager by :app MistakeCorpusReplayTest).
 *
 * Default: the clean corpus. `-PcorpusFull=true`: also the tempo ×1.25 set and the degradations in
 * [Augment] (level, noise, phone band) — slow (~10 min).
 */
class MistakeCorpusTest {
    class Spoken(val wordId: Int, val startMs: Long, val endMs: Long, val role: String)
    class Clip(val id: String, val variant: String, val expect: String, val surah: Int, val ayah: Int, val word: Int,
               val mistakeWordId: Int, val mistakeEndMs: Long, val nearPause: Boolean) {
        val pcmFile get() = File(dir, "$id.pcm")
        val spoken: List<Spoken> by lazy {
            File(dir, "$id.words.tsv").readLines().filter { it.isNotBlank() }.map { val p = it.split('\t'); Spoken(p[0].toInt(), p[1].toLong(), p[2].toLong(), p[3]) }
        }
    }

    class Outcome(val clip: Clip, val aug: String, val cue: Boolean, val cueLatencyMs: Long?, val offer: Boolean, val falseCues: Int,
                  val tracked: Int, val trackable: Int, val lagsMs: List<Long>, val pauseOffers: Int, val why: String,
                  /** Substitution / self-correction: the recognizer emitted a stable token during the spliced wrong word. */
                  val wrongHeard: Boolean?)

    companion object {
        val dir = File(TestData.root, "models/mistake_corpus")
        fun manifest(name: String): List<Clip> {
            val f = File(dir, name)
            if (!f.exists()) return emptyList()
            return f.readLines().drop(1).filter { it.isNotBlank() }.map { val p = it.split('\t')
                Clip(p[0], p[1], p[2], p[3].toInt(), p[4].toInt(), p[5].toInt(), p[6].toInt(), p[7].toLong(), p[8] == "1") }
        }
        val full = System.getProperty("corpus.full") == "true"
    }

    private fun evaluate(c: Clip, aug: String, r: RecitationHarness.Result): Outcome {
        val ref = AppReference.reference
        val ayah = ref.ayahWords(c.surah, c.ayah)!!
        // A cue is "for the mistake" when the surfaced word is the mistake word or a neighbour
        // (e.g. a deletion reported on the next word); anything else is a false cue.
        val near = (c.mistakeWordId - 2)..(c.mistakeWordId + 2)
        val skipRange = c.mistakeWordId..ayah.last
        val hits = r.surfaced.filter { if (c.expect == "skip") it.wordId in skipRange || it.wordId in near else it.wordId in near }
        val wanted = c.expect != "none"
        val cue = wanted && hits.isNotEmpty()
        val falseCues = r.surfaced.size - (if (wanted) hits.size else 0)
        val offer = wanted && r.mistakeOffers.any { (it.offer.mistakeWordId ?: -1) in near || (c.expect == "skip" && (it.offer.mistakeWordId ?: -1) in skipRange) }
        val latency = hits.firstOrNull()?.let { it.timeMs - c.mistakeEndMs }
        val trackable = c.spoken.filter { it.role == "ok" }.map { it.wordId }.distinct()
        val tracked = trackable.count { it in r.matchedAt }
        val lags = c.spoken.filter { it.role == "ok" }.mapNotNull { s -> r.matchedAt[s.wordId]?.let { it - s.endMs } }.filter { it >= 0 }
        val why = if (wanted && !cue) r.traces.filterIsInstance<com.qurancompanion.engine.session.TraceEvent.Decision>().joinToString("; ") {
            it.format(ref).removePrefix("DECISION ")
        }.ifEmpty { "no candidate mistake" } else ""
        val wrong = c.spoken.firstOrNull { it.role == "wrong" }
        val wrongHeard = wrong?.let { w -> r.traces.filterIsInstance<com.qurancompanion.engine.session.TraceEvent.Stable>()
            .flatMap { it.tokens }.any { t -> (t.startMs ?: 0) < w.endMs - 100 && (t.endMs ?: 0) > w.startMs + 100 } }
        return Outcome(c, aug, cue, latency, offer, falseCues, tracked, trackable.size, lags, r.pauseOffers.size, why, wrongHeard)
    }

    private val recognizerConfig = System.getProperty("corpus.split")?.toLongOrNull()?.let { AbdouConfig(pauseSplitMs = it) } ?: AbdouConfig()

    private fun runAll(clips: List<Clip>, augs: Map<String, ((ShortArray) -> ShortArray)?>, writeReplay: Boolean): List<Outcome> {
        val logs = File(dir, "logs").apply { mkdirs() }
        val replays = File(dir, "replay").apply { mkdirs() }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val jobs = augs.flatMap { (name, f) -> clips.map { c -> Callable {
                val pcm = RecitationHarness.readPcm(c.pcmFile).let { f?.invoke(it) ?: it }
                val r = RecitationHarness(recognizerConfig = recognizerConfig).run(pcm)
                val suffix = if (f == null) "" else "@" + name.replace(Regex("[^A-Za-z0-9-]"), "_")
                val ref = AppReference.reference
                val untracked = c.spoken.filter { it.role == "ok" && it.wordId !in r.matchedAt }.joinToString(" ") { s ->
                    ref.position(s.wordId).let { p -> "${p.surah}:${p.ayah}:${p.wordIndex}${if (ref.isAyahEnd(s.wordId)) "(end)" else ""}" } }
                File(logs, "${c.id}$suffix.log").writeText(r.log.joinToString("\n") + "\nUNTRACKED: $untracked\n")
                if (writeReplay && f == null) {
                    File(replays, "${c.id}.tsv").writeText(
                        "#\t${c.id}\t${c.variant}\t${c.expect}\t${c.mistakeWordId}\t${c.mistakeEndMs}\n" + r.replay.joinToString("\n") + "\n")
                }
                evaluate(c, name, r)
            } } }
            return pool.invokeAll(jobs).map { it.get() }
        } finally { pool.shutdown() }
    }

    private fun table(title: String, out: List<Outcome>): String {
        val sb = StringBuilder("\n== $title ==\n")
        sb.append("%-13s %5s %9s %8s %10s %12s %10s %9s\n".format("variant", "clips", "cue", "offer", "falseCues", "latency p50", "tracking", "lag p50"))
        for ((v, os) in out.groupBy { it.clip.variant }) {
            val wanted = os.first().clip.expect != "none"
            val lat = os.mapNotNull { it.cueLatencyMs }.sorted()
            val lags = os.flatMap { it.lagsMs }.sorted()
            sb.append("%-13s %5d %9s %8s %10d %12s %9.1f%% %9s\n".format(v, os.size,
                if (wanted) "${os.count { it.cue }}/${os.size}" else "-",
                if (wanted) "${os.count { it.offer }}/${os.size}" else "-",
                os.sumOf { it.falseCues },
                if (lat.isEmpty()) "-" else "%.1f s".format(lat[lat.size / 2] / 1000.0),
                100.0 * os.sumOf { it.tracked } / maxOf(1, os.sumOf { it.trackable }),
                if (lags.isEmpty()) "-" else "%.1f s".format(lags[lags.size / 2] / 1000.0)))
        }
        out.filter { it.wrongHeard != null }.groupBy { it.clip.variant }.forEach { (v, os) ->
            sb.append("$v: spliced wrong word produced a stable token in ${os.count { it.wrongHeard == true }}/${os.size} clips\n") }
        val lat = out.mapNotNull { it.cueLatencyMs }.sorted()
        if (lat.isNotEmpty()) sb.append("cue latency (end of mistake → cue): p50 %.1f s, p90 %.1f s, max %.1f s\n".format(
            lat[lat.size / 2] / 1000.0, lat[lat.size * 9 / 10] / 1000.0, lat.last() / 1000.0))
        out.filter { it.clip.expect != "none" && !it.cue }.forEach { sb.append("  missed ${it.clip.id}${if (it.aug != "clean") "@" + it.aug else ""}: ${it.why}\n") }
        out.filter { it.falseCues > 0 }.forEach { sb.append("  FALSE cue in ${it.clip.id}${if (it.aug != "clean") "@" + it.aug else ""}\n") }
        return sb.toString()
    }

    @Test fun mistakeCorpus() {
        TestData.requireModel(); TestData.requireDb()
        // Quick experiments: -Dcorpus.variants=correct,deletion  -Dcorpus.split=<pauseSplitMs>
        val only = System.getProperty("corpus.variants").orEmpty().split(',').filter { it.isNotBlank() }.toSet()
        val clips = manifest("manifest.tsv").filter { only.isEmpty() || it.variant in only }
        Assume.assumeTrue("mistake corpus absent (tools/mistake_corpus/build_corpus.py)", clips.isNotEmpty())
        val clean = runAll(clips, mapOf("clean" to null), writeReplay = true)
        val report = StringBuilder(table("mistake corpus, clean (${clips.size} clips)", clean))
        if (full) {
            val core = clips.filter { it.variant in setOf("correct", "deletion", "substitution") }
            report.append(table("tempo x1.25", runAll(manifest("manifest_fast.tsv"), mapOf("clean" to null), false)))
            for ((name, f) in Augment.all) report.append(table(name, runAll(core, mapOf(name to f), false)))
        }
        println(report)
        File(dir, if (full) "report_full.txt" else "report.txt").writeText(report.toString())

        // Hard requirement: no cue on correct / repetition / self-correction. Detection is a
        // regression floor at the level measured with Abdou (docs/STATUS.md; the owner's target of
        // 80 % is not reached: most misses are wrong words the model "corrects" or garbles below
        // the confidence threshold).
        if (only.isNotEmpty()) return
        for (v in listOf("correct", "repetition", "selfcorrect")) {
            assertEquals("false cues in $v", 0, clean.filter { it.clip.variant == v }.sumOf { it.falseCues })
        }
        for ((v, floor) in listOf("deletion" to 8, "substitution" to 4)) {
            val os = clean.filter { it.clip.variant == v }
            assertTrue("$v detection ${os.count { it.cue }}/${os.size} below floor $floor", os.count { it.cue } >= floor)
        }
        val correct = clean.filter { it.clip.variant == "correct" }
        assertTrue("tracking on correct recitation", correct.sumOf { it.tracked } * 100 >= correct.sumOf { it.trackable } * 93)
    }

    /**
     * Replays an owner's diagnostic recording (Settings → Developer → Save a diagnostic recording):
     * `./gradlew :asr:test --tests '*MistakeCorpusTest.diagnosticWav' -PqcWav=/path/to/file.wav`.
     * Prints the full engine log (also written next to the WAV as <name>.log).
     */
    @Test fun diagnosticWav() {
        val path = System.getProperty("qc.wav").orEmpty()
        Assume.assumeTrue("pass -PqcWav=/path/to/recording.wav", path.isNotEmpty())
        TestData.requireModel(); TestData.requireDb()
        val wav = Wav.read(File(path))
        val pcm = StreamingResampler.convert(wav.pcm, wav.sampleRate, 16_000)
        var peak = 0; var sum = 0.0
        for (s in pcm) { peak = maxOf(peak, kotlin.math.abs(s.toInt())); sum += s.toDouble() * s }
        println("WAV ${wav.sampleRate} Hz, %.1f s, peak %.1f dBFS, rms %.1f dBFS".format(pcm.size / 16000.0,
            20 * Math.log10(maxOf(1, peak) / 32768.0), 10 * Math.log10(sum / maxOf(1, pcm.size) / 32768.0 / 32768.0)))
        val r = RecitationHarness().run(pcm)
        File("$path.log").writeText(r.log.joinToString("\n") + "\n")
        r.log.forEach(::println)
        println("stable words: ${r.stableTokens.size}, matched reference words: ${r.matchedAt.size}, " +
            "mistake offers: ${r.mistakeOffers.size}, pause offers: ${r.pauseOffers.size}")
    }
}
