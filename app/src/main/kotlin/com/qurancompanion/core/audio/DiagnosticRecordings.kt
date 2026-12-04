package com.qurancompanion.core.audio

import android.content.Context
import com.qurancompanion.asr.Wav
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * **Debug builds only, opt-in** (Settings → Developer → "Save a diagnostic recording"): the 16 kHz
 * microphone audio of one session — exactly the frames the recognizer receives — written to a WAV in
 * the app's external files dir (`Android/data/com.qurancompanion/files/diagnostics/`), so the owner's
 * real voice can be replayed through the JVM harness (MistakeCorpusTest.diagnosticWav). This is the
 * only place the app ever writes audio; it is never uploaded.
 */
interface DiagnosticRecordings {
    /** Where recordings go (shown in Settings), null when external storage is unavailable. */
    val directory: File?
    fun open(): DiagnosticRecording?
    fun list(): List<File>
    /** Deletes every recording; returns how many were deleted. */
    fun deleteAll(): Int
}

interface DiagnosticRecording {
    val file: File
    fun write(frame: ShortArray)
    fun close()
}

object NoDiagnosticRecordings : DiagnosticRecordings {
    override val directory: File? = null
    override fun open(): DiagnosticRecording? = null
    override fun list(): List<File> = emptyList()
    override fun deleteAll() = 0
}

/** WAV files under a directory (tests pass a temp dir). */
open class DirectoryDiagnosticRecordings(private val dir: () -> File?) : DiagnosticRecordings {
    override val directory: File? get() = dir()

    override fun open(): DiagnosticRecording? {
        val d = directory ?: return null
        if (!d.isDirectory && !d.mkdirs()) return null
        val name = "session-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".wav"
        val f = File(d, name)
        val w = runCatching { Wav.Writer(f, AudioCapture.SAMPLE_RATE) }.getOrNull() ?: return null
        return object : DiagnosticRecording {
            override val file = f
            private var open = true
            @Synchronized override fun write(frame: ShortArray) { if (open) runCatching { w.write(frame) } }
            @Synchronized override fun close() { if (open) { open = false; runCatching { w.close() } } }
        }
    }

    override fun list(): List<File> = directory?.listFiles { f -> f.name.endsWith(".wav") }?.sortedBy { it.name }.orEmpty()

    override fun deleteAll(): Int = list().count { it.delete() }
}

@Singleton
class ExternalDiagnosticRecordings @Inject constructor(@ApplicationContext context: Context) :
    DirectoryDiagnosticRecordings({ context.getExternalFilesDir("diagnostics") })
