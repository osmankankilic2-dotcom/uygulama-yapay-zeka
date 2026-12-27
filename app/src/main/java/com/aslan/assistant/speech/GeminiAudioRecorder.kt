package com.aslan.assistant.speech

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Lightweight 16 kHz mono 16-bit PCM -> WAV recorder using Android AudioRecord.
 * Zero external speech dependencies; includes basic trailing-silence auto-stop.
 */
class GeminiAudioRecorder {
    private val stopFlag = AtomicBoolean(false)

    fun requestStop() {
        stopFlag.set(true)
    }

    @SuppressLint("MissingPermission")
    suspend fun recordWav(
        maxDurationSeconds: Int = 7,
        silenceAutoStopMs: Long = SILENCE_AUTO_STOP_MS
    ): ByteArray = withContext(Dispatchers.IO) {
        stopFlag.set(false)
        val effectiveSilenceMs = silenceAutoStopMs.coerceIn(2_500L, 20_000L)
        val sampleRate = 16_000
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val audioFormat = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
            .coerceAtLeast(3200)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate,
            channelConfig,
            audioFormat,
            minBuf * 2
        )

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IllegalStateException("Mikrofon kaydı başlatılamadı (AudioRecord hazırlanamadı).")
        }

        val pcmOut = ByteArrayOutputStream(sampleRate * 2 * maxDurationSeconds.coerceIn(3, 45))
        val buffer = ByteArray(minBuf)
        val maxMs = maxDurationSeconds.coerceIn(3, 45) * 1000L
        val startTime = System.currentTimeMillis()
        var speechDetected = false
        var lastSpeechAt = startTime

        try {
            recorder.startRecording()
            while (isActive && !stopFlag.get()) {
                val now = System.currentTimeMillis()
                if (now - startTime >= maxMs) break

                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0) {
                    pcmOut.write(buffer, 0, read)
                    val peak = computePeakAmplitude(buffer, read)
                    if (peak > SPEECH_THRESHOLD) {
                        speechDetected = true
                        lastSpeechAt = now
                    } else if (speechDetected && now - lastSpeechAt >= effectiveSilenceMs) {
                        break
                    } else if (!speechDetected && now - startTime >= effectiveSilenceMs) {
                        break
                    }
                } else if (read < 0) {
                    break
                }
            }
        } finally {
            try {
                recorder.stop()
            } catch (_: Throwable) {
            }
            recorder.release()
        }

        val pcmBytes = pcmOut.toByteArray()
        if (pcmBytes.size < 1600) {
            throw IllegalStateException("Yeterli ses kaydedilemedi. Lütfen tekrar konuşun.")
        }
        wrapPcmAsWav(pcmBytes, sampleRate = sampleRate, channels = 1, bitsPerSample = 16)
    }

    private fun computePeakAmplitude(pcm16Le: ByteArray, length: Int): Int {
        var peak = 0
        var i = 0
        while (i + 1 < length) {
            val lo = pcm16Le[i].toInt() and 0xFF
            val hi = pcm16Le[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val magnitude = abs(sample)
            if (magnitude > peak) peak = magnitude
            i += 2
        }
        return peak
    }

    companion object {
        private const val SPEECH_THRESHOLD = 1400
        private const val SILENCE_AUTO_STOP_MS = 6_000L

        fun wrapPcmAsWav(
            pcmData: ByteArray,
            sampleRate: Int,
            channels: Int,
            bitsPerSample: Int
        ): ByteArray {
            val byteRate = sampleRate * channels * bitsPerSample / 8
            val blockAlign = (channels * bitsPerSample / 8).toShort()
            val totalDataLen = pcmData.size + 36
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(totalDataLen)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1) // PCM
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort(blockAlign)
                putShort(bitsPerSample.toShort())
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(pcmData.size)
            }.array()
            return header + pcmData
        }
    }
}
