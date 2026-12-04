package com.qurancompanion.session

import com.qurancompanion.FakeCues
import com.qurancompanion.FakePlayback
import com.qurancompanion.FakeQariAudio
import com.qurancompanion.FakeRecognizer
import com.qurancompanion.FakeSessionRepository
import com.qurancompanion.FakeSettingsRepository
import com.qurancompanion.FixedEngineReference
import com.qurancompanion.RealReferenceDb
import com.qurancompanion.SchedulerClock
import com.qurancompanion.engine.recognition.RecognitionEvent
import com.qurancompanion.engine.recognition.Token
import com.qurancompanion.engine.recognition.TokenUnit
import com.qurancompanion.silentFrames
import com.qurancompanion.ui.recitation.RecitationUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * App path of a confirmed mistake, on REAL recognizer output: the token streams recorded by the :asr
 * mistake-corpus harness (models/mistake_corpus/replay/, Abdou on spliced Alafasy audio) are replayed
 * at their original times through [RecitationSessionManager] (fake recognizer, real reference DB).
 * Checks that whenever the engine surfaces a mistake, the manager cues (vibration) and the offer
 * reaches the Recitation UI state; and that correct / repeated / self-corrected recitations produce
 * neither. Skips without the replays (run :asr:test MistakeCorpusTest first) or the DB.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MistakeCorpusReplayTest {

    private val replayDir: File? = RealReferenceDb.file?.parentFile?.parentFile?.parentFile
        ?.let { File(it, "models/mistake_corpus/replay") }?.takeIf { it.isDirectory }

    private class Replay(val id: String, val expect: String, val lines: List<List<String>>)

    private fun replays(): List<Replay> = replayDir!!.listFiles { f -> f.name.endsWith(".tsv") }!!.sortedBy { it.name }.map { f ->
        val rows = f.readLines().filter { it.isNotBlank() }.map { it.split('\t') }
        Replay(rows[0][1], rows[0][3], rows.drop(1))
    }

    private fun tokens(s: String): List<Token> = if (s.isEmpty()) emptyList() else s.split(';').map { t ->
        val p = t.split('|')
        Token(p[0], p[1].toLongOrNull(), p[2].toLongOrNull(), p[3].toFloatOrNull())
    }

    private class Result(val vibrations: Int, val flags: Int, val mistakeOfferShown: Boolean)

    private fun replay(r: Replay): Result {
        var out: Result? = null
        runTest {
            val cues = FakeCues()
            val recognizer = FakeRecognizer()
            val m = RecitationSessionManager(
                FakeSessionRepository(), FakeSettingsRepository(), FakePlayback(), FakeQariAudio(), SchedulerClock(testScheduler),
                FixedEngineReference(RealReferenceDb.reference), recognizer, backgroundScope, StandardTestDispatcher(testScheduler), cues,
            )
            backgroundScope.launch { m.runRecognizer(recognizer, { silentFrames() }) }
            runCurrent()
            m.start(); runCurrent()
            val t0 = testScheduler.currentTime
            var shown = false
            for (row in r.lines) {
                if (row[0] != "R") continue // VAD edges / ticks: the manager runs its own
                val at = t0 + row[1].toLong()
                if (at > testScheduler.currentTime) advanceTimeBy(at - testScheduler.currentTime)
                val e = RecognitionEvent(tokens(row.getOrElse(4) { "" }).map { it.copy(startMs = it.startMs?.plus(t0), endMs = it.endMs?.plus(t0)) },
                    row[2] == "1", row[3].toLong() + t0, TokenUnit.WORD)
                recognizer.events.tryEmit(e)
                runCurrent()
                val ui = RecitationUiState(session = m.state.value)
                if (ui.showOffer && ui.offerIsMistake) shown = true
            }
            advanceTimeBy(5_000); runCurrent()
            if (RecitationUiState(session = m.state.value).let { it.showOffer && it.offerIsMistake }) shown = true
            out = Result(cues.vibrations, m.state.value.flagged.size, shown)
            m.stop(); runCurrent()
        }
        return out!!
    }

    @Test fun confirmedMistakesReachCueAndOfferCard() {
        RealReferenceDb.assumeAvailable()
        assumeTrue("mistake-corpus replays absent (run :asr:test --tests '*MistakeCorpusTest*')", replayDir != null)
        val all = replays()
        assumeTrue(all.isNotEmpty())
        var cued = 0; var wanted = 0
        for (r in all) {
            val res = replay(r)
            println("replay ${r.id} (${r.expect}): flags=${res.flags} vibrations=${res.vibrations} offerShown=${res.mistakeOfferShown}")
            if (r.expect == "none") {
                assertEquals("${r.id}: no flag on a correct/repeated/self-corrected recitation", 0, res.flags)
                assertEquals("${r.id}: no cue", 0, res.vibrations)
            } else {
                wanted++
                if (res.flags > 0) cued++
            }
            // Every surfaced mistake is cued; the first one also shows the offer card.
            if (res.flags > 0) {
                assertTrue("${r.id}: surfaced mistake without vibration", res.vibrations >= 1)
                assertTrue("${r.id}: surfaced mistake without a Lukma offer card", res.mistakeOfferShown)
            }
        }
        println("replay summary: ${all.size} clips, mistakes cued in $cued/$wanted mistake clips, 0 cues on the others")
    }
}
