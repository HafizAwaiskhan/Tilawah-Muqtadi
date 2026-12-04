package com.qurancompanion.core.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import androidx.core.content.ContextCompat
import com.qurancompanion.asr.StreamingResampler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton

sealed class AudioCaptureException(message: String) : Exception(message) {
    class PermissionDenied : AudioCaptureException("RECORD_AUDIO permission not granted")
    class InitFailed(detail: String) : AudioCaptureException("AudioRecord init failed: $detail")
    class ReadFailed(val code: Int) : AudioCaptureException("AudioRecord.read error $code")
}

/**
 * Microphone capture: 16 kHz, mono, PCM16, source VOICE_RECOGNITION (minimal platform
 * processing, as recommended for ASR). A device that does not open at 16 kHz is captured at
 * 48 / 44.1 kHz and resampled ([StreamingResampler]). Frames are emitted as [ShortArray]s of
 * 20 ms (exactly [FRAME_SAMPLES] when resampled; a short read at 16 kHz may give fewer samples).
 * Audio is not written to disk by this class; frames go straight to the recognizer. The only
 * exception is the debug-only, opt-in diagnostic recording ([DiagnosticRecordings]).
 */
@Singleton
class AudioCapture @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val _silenced = MutableStateFlow(false)

    /** Actual capture format of the running recorder (debug panel / QC-Debug), null when not recording. */
    data class CaptureInfo(val deviceRate: Int, val echoCanceller: Boolean) {
        override fun toString() = (if (deviceRate == SAMPLE_RATE) "16 kHz" else "$deviceRate Hz → 16 kHz") +
            (if (echoCanceller) ", AEC on" else "")
    }
    private val _info = MutableStateFlow<CaptureInfo?>(null)
    val info: StateFlow<CaptureInfo?> = _info.asStateFlow()

    /** True while the OS silences our recording (e.g. during a phone call, API 29+). */
    val silenced: StateFlow<Boolean> = _silenced.asStateFlow()

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /** Cold flow: collecting starts recording, cancelling stops and releases the recorder. */
    @SuppressLint("MissingPermission") // checked via hasPermission() before creating AudioRecord
    fun frames(): Flow<ShortArray> = flow {
        if (!hasPermission()) throw AudioCaptureException.PermissionDenied()
        // 16 kHz is requested first; a device that refuses it (or reports another rate) is captured
        // at its own rate and resampled here, so the recognizer always gets true 16 kHz audio.
        var failure = "no supported sample rate"
        var found: AudioRecord? = null
        for (rate in CAPTURE_RATES) {
            val minBuf = AudioRecord.getMinBufferSize(rate, CHANNEL, ENCODING)
            if (minBuf <= 0) { failure = "getMinBufferSize($rate)=$minBuf"; continue }
            val r = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, CHANNEL, ENCODING,
                    maxOf(minBuf, rate / 50 * 2 * 8))
            } catch (e: Exception) { failure = e.message ?: e.javaClass.simpleName; continue }
            if (r.state != AudioRecord.STATE_INITIALIZED) { failure = "state=${r.state} at $rate Hz"; r.release(); continue }
            found = r
            break
        }
        val record = found ?: throw AudioCaptureException.InitFailed(failure)
        val actualRate = record.sampleRate
        val resampler = StreamingResampler(actualRate, SAMPLE_RATE)
        // Second guard against Qari playback leaking into the mic (PHASE0_PLAN §5).
        val aec = if (AcousticEchoCanceler.isAvailable()) {
            runCatching { AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true } }.getOrNull()
        } else null
        val callback = registerSilencedCallback(record)
        _info.value = CaptureInfo(actualRate, aec?.enabled == true)
        try {
            record.startRecording()
            val readSamples = actualRate / 50 // 20 ms at the device rate
            val buffer = ShortArray(readSamples)
            val pending = ShortArray(FRAME_SAMPLES * 4)
            var fill = 0
            while (currentCoroutineContext().isActive) {
                val n = record.read(buffer, 0, readSamples)
                when {
                    n > 0 -> if (resampler.isPassThrough) emit(buffer.copyOf(n)) else {
                        // Re-chunk resampled audio into exact 20 ms frames at 16 kHz.
                        val out = resampler.process(buffer, 0, n)
                        var o = 0
                        while (o < out.size) {
                            val take = minOf(FRAME_SAMPLES - fill, out.size - o)
                            System.arraycopy(out, o, pending, fill, take)
                            fill += take; o += take
                            if (fill == FRAME_SAMPLES) { emit(pending.copyOf(FRAME_SAMPLES)); fill = 0 }
                        }
                    }
                    n == 0 -> Unit
                    else -> throw AudioCaptureException.ReadFailed(n)
                }
            }
        } finally {
            callback?.let { unregisterSilencedCallback(record, it) }
            _silenced.value = false
            _info.value = null
            runCatching { record.stop() }
            aec?.release()
            record.release()
        }
    }.flowOn(Dispatchers.IO)

    private fun registerSilencedCallback(record: AudioRecord): Any? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val cb = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                val mine = configs.firstOrNull { it.clientAudioSessionId == record.audioSessionId }
                _silenced.value = mine?.isClientSilenced == true
            }
        }
        record.registerAudioRecordingCallback(DirectExecutor, cb)
        return cb
    }

    private fun unregisterSilencedCallback(record: AudioRecord, cb: Any) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            record.unregisterAudioRecordingCallback(cb as AudioManager.AudioRecordingCallback)
        }
    }

    private object DirectExecutor : Executor {
        override fun execute(command: Runnable) = command.run()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_SAMPLES = 320 // 20 ms @ 16 kHz
        private val CAPTURE_RATES = intArrayOf(SAMPLE_RATE, 48_000, 44_100)
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT

    }
}
