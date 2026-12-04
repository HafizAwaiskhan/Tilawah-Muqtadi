package com.qurancompanion.session

import com.qurancompanion.FakeCues
import com.qurancompanion.FakePlayback
import com.qurancompanion.FakeQariAudio
import com.qurancompanion.FakeRecognizer
import com.qurancompanion.FakeSessionRepository
import com.qurancompanion.FakeSettingsRepository
import com.qurancompanion.FixedEngineReference
import com.qurancompanion.SchedulerClock
import com.qurancompanion.asr.Wav
import com.qurancompanion.core.audio.DirectoryDiagnosticRecordings
import com.qurancompanion.data.settings.DeveloperSettings
import com.qurancompanion.data.settings.UserSettings
import com.qurancompanion.silentFrames
import com.qurancompanion.syntheticReference
import com.qurancompanion.core.recognition.QuranRecognitionEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** Settings → Developer → "Save a diagnostic recording": one session, then the option turns itself off. */
@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticRecordingTest {
    private fun manager(scope: kotlinx.coroutines.test.TestScope, save: Boolean, dir: java.io.File): Pair<RecitationSessionManager, FakeSettingsRepository> {
        val settings = FakeSettingsRepository(UserSettings(developer = DeveloperSettings(saveDiagnosticRecording = save)))
        // Consumes the gated microphone flow like the real engine does.
        val recognizer = object : QuranRecognitionEngine by FakeRecognizer() {
            override fun startListening(audio: Flow<ShortArray>) { scope.backgroundScope.launch { audio.collect {} } }
        }
        val m = RecitationSessionManager(
            FakeSessionRepository(), settings, FakePlayback(), FakeQariAudio(), SchedulerClock(scope.testScheduler),
            FixedEngineReference(syntheticReference()), recognizer, scope.backgroundScope, StandardTestDispatcher(scope.testScheduler), FakeCues(),
            DirectoryDiagnosticRecordings { dir },
        )
        scope.backgroundScope.launch { m.runRecognizer(recognizer, { silentFrames() }) }
        return m to settings
    }

    @Test fun recordsOneSessionThenTurnsItselfOff() = runTest {
        val dir = Files.createTempDirectory("qc-diag").toFile()
        val (m, settings) = manager(this, save = true, dir)
        runCurrent()
        m.start(); runCurrent()
        assertNotNull("recording notice state", m.state.value.diagnosticRecording)
        advanceTimeBy(2_000); runCurrent()
        m.stop(); runCurrent()
        assertNull(m.state.value.diagnosticRecording)
        val files = DirectoryDiagnosticRecordings { dir }.list()
        assertEquals(1, files.size)
        val wav = Wav.read(files[0])
        assertEquals(16_000, wav.sampleRate)
        assertTrue("~2 s of 16 kHz audio, got ${wav.pcm.size} samples", wav.pcm.size in 16_000..40_000)
        assertFalse("auto-off after one session", settings.state.value.developer.saveDiagnosticRecording)
        assertEquals(1, DirectoryDiagnosticRecordings { dir }.deleteAll())
        dir.deleteRecursively()
    }

    @Test fun nothingIsWrittenWhenOff() = runTest {
        val dir = Files.createTempDirectory("qc-diag").toFile()
        val (m, _) = manager(this, save = false, dir)
        runCurrent()
        m.start(); runCurrent(); advanceTimeBy(1_000); runCurrent(); m.stop(); runCurrent()
        assertTrue(DirectoryDiagnosticRecordings { dir }.list().isEmpty())
        dir.deleteRecursively()
    }
}
