package com.qurancompanion.asr

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Streaming windowed-sinc resampler for mono PCM16 (any ratio, e.g. 48 kHz / 44.1 kHz → 16 kHz).
 * Used when a device's AudioRecord does not deliver 16 kHz, and to replay diagnostic recordings.
 * Not thread-safe.
 */
class StreamingResampler(val inRate: Int, val outRate: Int, private val halfTaps: Int = 16) {
    private val step = inRate.toDouble() / outRate
    /** Low-pass cutoff relative to the input Nyquist (anti-aliasing when downsampling). */
    private val cutoff = minOf(1.0, outRate.toDouble() / inRate) * 0.95
    private val reach = (halfTaps / cutoff).toInt() + 1
    private var buf = FloatArray(0)
    private var bufStart = 0L // absolute input index of buf[0]
    private var bufLen = 0
    private var nextOut = 0L  // absolute output index

    val isPassThrough: Boolean get() = inRate == outRate

    fun process(pcm: ShortArray, offset: Int = 0, length: Int = pcm.size - offset): ShortArray {
        if (isPassThrough) return pcm.copyOfRange(offset, offset + length)
        ensure(bufLen + length)
        for (i in 0 until length) buf[bufLen + i] = pcm[offset + i].toFloat()
        bufLen += length
        val out = ArrayList<Short>(length * outRate / inRate + 2)
        while (true) {
            val t = nextOut * step
            val center = floor(t).toLong()
            if (center + reach >= bufStart + bufLen) break
            var acc = 0.0
            for (k in (center - reach + 1)..(center + reach)) {
                val idx = (k - bufStart).toInt()
                if (idx < 0) continue
                val x = t - k
                acc += buf[idx] * kernel(x)
            }
            out += acc.roundToInt().coerceIn(-32768, 32767).toShort()
            nextOut++
        }
        // Drop input no longer needed.
        val keepFrom = floor(nextOut * step).toLong() - reach
        val drop = (keepFrom - bufStart).toInt().coerceIn(0, bufLen)
        if (drop > 0) {
            System.arraycopy(buf, drop, buf, 0, bufLen - drop)
            bufLen -= drop; bufStart += drop
        }
        return ShortArray(out.size) { out[it] }
    }

    private fun kernel(x: Double): Double {
        val ax = kotlin.math.abs(x)
        if (ax >= reach) return 0.0
        val s = if (x == 0.0) 1.0 else sin(PI * cutoff * x) / (PI * cutoff * x)
        val w = 0.5 + 0.5 * cos(PI * x / reach) // Hann
        return cutoff * s * w
    }

    private fun ensure(n: Int) { if (buf.size < n) buf = buf.copyOf(maxOf(n, buf.size * 2, 4096)) }

    companion object {
        /** One-shot conversion (output length = input length × outRate / inRate). */
        fun convert(pcm: ShortArray, inRate: Int, outRate: Int): ShortArray {
            if (inRate == outRate) return pcm
            val r = StreamingResampler(inRate, outRate)
            val out = r.process(pcm) + r.process(ShortArray(r.reach * 2 + 2))
            return out.copyOf(minOf(out.size, (pcm.size.toLong() * outRate / inRate).toInt()))
        }
    }
}

/** Minimal RIFF/WAVE PCM16 reader/writer (diagnostic recordings; no compression). */
object Wav {
    class Audio(val pcm: ShortArray, val sampleRate: Int)

    /** Reads a PCM16 WAV (mono or multi-channel → averaged to mono). */
    fun read(file: File): Audio {
        val b = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        require(b.remaining() >= 12 && String(b.array(), 0, 4) == "RIFF" && String(b.array(), 8, 4) == "WAVE") { "not a WAV file" }
        var pos = 12
        var channels = 1; var rate = 16000; var bits = 16
        while (pos + 8 <= b.limit()) {
            val id = String(b.array(), pos, 4)
            val size = b.getInt(pos + 4)
            val body = pos + 8
            if (id == "fmt ") {
                require(b.getShort(body).toInt() == 1 || b.getShort(body).toInt() == -2) { "only PCM WAV is supported" }
                channels = b.getShort(body + 2).toInt(); rate = b.getInt(body + 4); bits = b.getShort(body + 14).toInt()
            } else if (id == "data") {
                require(bits == 16) { "only 16-bit WAV is supported" }
                val n = (minOf(size.toLong() and 0xffffffffL, (b.limit() - body).toLong()) / 2 / channels).toInt()
                val out = ShortArray(n)
                for (i in 0 until n) {
                    var s = 0
                    for (c in 0 until channels) s += b.getShort(body + (i * channels + c) * 2)
                    out[i] = (s / channels).toShort()
                }
                return Audio(out, rate)
            }
            pos = body + size + (size and 1)
        }
        error("WAV has no data chunk")
    }

    /** Streaming mono PCM16 writer; the header sizes are patched on [close]. */
    class Writer(file: File, private val sampleRate: Int) : AutoCloseable {
        private val raf = RandomAccessFile(file, "rw").apply { setLength(0); write(header(0)) }
        var samples = 0L
            private set

        fun write(pcm: ShortArray, offset: Int = 0, length: Int = pcm.size - offset) {
            val bb = ByteBuffer.allocate(length * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until length) bb.putShort(pcm[offset + i])
            raf.write(bb.array())
            samples += length
        }

        override fun close() {
            raf.seek(0); raf.write(header(samples * 2)); raf.close()
        }

        private fun header(dataBytes: Long): ByteArray {
            val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()); b.putInt((36 + dataBytes).toInt()); b.put("WAVE".toByteArray())
            b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1); b.putInt(sampleRate)
            b.putInt(sampleRate * 2); b.putShort(2); b.putShort(16)
            b.put("data".toByteArray()); b.putInt(dataBytes.toInt())
            return b.array()
        }
    }
}
