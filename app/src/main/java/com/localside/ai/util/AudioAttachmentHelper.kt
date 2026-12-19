package com.localside.ai.util

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.min

/**
 * Records temporary 16 kHz, 16-bit mono PCM WAV audio clips directly in-app using Android's
 * AudioRecord API — bypassing Google Speech Services so any spoken language or accent is
 * passed verbatim to on-device multimodal AI (Gemma 4) with zero English transliteration.
 */
object AudioAttachmentHelper {
    const val SAMPLE_RATE_HZ = 16_000
    const val NUM_CHANNELS = 1
    const val BITS_PER_SAMPLE = 16
    const val MAX_DURATION_MS = 30_000L

    private const val CLIPS_DIR_NAME = "audio_clips"

    fun clipsDir(context: Context): File =
        File(context.cacheDir, CLIPS_DIR_NAME).apply { mkdirs() }

    fun createTempWavFile(context: Context): File =
        File(clipsDir(context), "voice_${System.currentTimeMillis()}.wav")

    fun cleanupClip(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching { File(path).delete() }
    }

    /** Deletes any leftover temporary voice clips on startup. */
    fun cleanupOldClips(context: Context) {
        runCatching {
            val dir = File(context.cacheDir, CLIPS_DIR_NAME)
            if (dir.exists()) {
                dir.listFiles()?.forEach { runCatching { it.delete() } }
            }
        }
    }

    fun formatDuration(durationMs: Long): String {
        val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return "%d:%02d".format(minutes, seconds)
    }

    /** Builds a standard 44-byte RIFF/WAVE header for PCM audio. */
    fun buildWavHeader(
        pcmDataBytes: Long,
        sampleRate: Int = SAMPLE_RATE_HZ,
        channels: Int = NUM_CHANNELS,
        bitsPerSample: Int = BITS_PER_SAMPLE
    ): ByteArray {
        val byteRate = sampleRate.toLong() * channels * bitsPerSample / 8L
        val blockAlign = (channels * bitsPerSample / 8).toShort()
        val chunkSize = 36L + pcmDataBytes
        val header = ByteArray(44)

        // "RIFF"
        header[0] = 'R'.code.toByte()
        header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte()
        header[3] = 'F'.code.toByte()
        writeIntLE(header, 4, chunkSize.toInt())
        // "WAVE"
        header[8] = 'W'.code.toByte()
        header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte()
        header[11] = 'E'.code.toByte()
        // "fmt "
        header[12] = 'f'.code.toByte()
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()
        writeIntLE(header, 16, 16) // PCM subchunk size
        writeShortLE(header, 20, 1) // AudioFormat = 1 (PCM)
        writeShortLE(header, 22, channels.toShort())
        writeIntLE(header, 24, sampleRate)
        writeIntLE(header, 28, byteRate.toInt())
        writeShortLE(header, 32, blockAlign)
        writeShortLE(header, 34, bitsPerSample.toShort())
        // "data"
        header[36] = 'd'.code.toByte()
        header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte()
        header[39] = 'a'.code.toByte()
        writeIntLE(header, 40, pcmDataBytes.toInt())

        return header
    }

    private fun writeIntLE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeShortLE(buf: ByteArray, offset: Int, value: Short) {
        val v = value.toInt()
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v ushr 8) and 0xFF).toByte()
    }
}

data class RecordedAudioClip(
    val filePath: String,
    val durationMs: Long
)

/**
 * Lightweight, thread-safe in-app WAV voice recorder backed by Android AudioRecord.
 */
class VoiceClipRecorder(private val context: Context) {
    @Volatile
    private var recording = false
    @Volatile
    private var cancelled = false
    private var workerThread: Thread? = null
    private var activeFile: File? = null
    private var startedAtMs: Long = 0L

    @SuppressLint("MissingPermission")
    fun start(
        onProgress: (elapsedMs: Long, amplitude: Float) -> Unit,
        onFinished: (Result<RecordedAudioClip>) -> Unit
    ) {
        if (recording) return
        val minBuf = AudioRecord.getMinBufferSize(
            AudioAttachmentHelper.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf == AudioRecord.ERROR || minBuf == AudioRecord.ERROR_BAD_VALUE) {
            onFinished(Result.failure(IllegalStateException("Microphone is unavailable on this device.")))
            return
        }

        val bufferSize = maxOf(minBuf * 2, 4096)
        val audioRecord = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                AudioAttachmentHelper.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        }.getOrElse {
            runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    AudioAttachmentHelper.SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
            }.getOrNull()
        }

        if (audioRecord == null || audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { audioRecord?.release() }
            onFinished(Result.failure(IllegalStateException("Could not initialize microphone recorder.")))
            return
        }

        val outFile = AudioAttachmentHelper.createTempWavFile(context)
        activeFile = outFile
        cancelled = false
        recording = true
        startedAtMs = SystemClock.elapsedRealtime()

        val thread = Thread({
            var totalPcmBytes = 0L
            try {
                FileOutputStream(outFile).use { fos ->
                    // Reserve 44-byte WAV header
                    fos.write(AudioAttachmentHelper.buildWavHeader(0L))

                    audioRecord.startRecording()
                    val shortBuf = ShortArray(1024)
                    val byteBuf = ByteArray(shortBuf.size * 2)
                    var lastProgressMs = 0L

                    while (recording) {
                        val readShorts = audioRecord.read(shortBuf, 0, shortBuf.size)
                        if (readShorts > 0) {
                            var peak = 0
                            for (i in 0 until readShorts) {
                                val s = shortBuf[i].toInt()
                                val a = abs(s)
                                if (a > peak) peak = a
                                byteBuf[i * 2] = (s and 0xFF).toByte()
                                byteBuf[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
                            }
                            val byteCount = readShorts * 2
                            fos.write(byteBuf, 0, byteCount)
                            totalPcmBytes += byteCount

                            val elapsed = SystemClock.elapsedRealtime() - startedAtMs
                            if (elapsed - lastProgressMs >= 70L) {
                                lastProgressMs = elapsed
                                val normalized = min(1f, peak / 14_000f)
                                onProgress(elapsed, normalized)
                            }
                            if (elapsed >= AudioAttachmentHelper.MAX_DURATION_MS) {
                                recording = false
                            }
                        } else if (readShorts < 0) {
                            break
                        }
                    }
                    fos.flush()
                }
            } catch (t: Throwable) {
                recording = false
                runCatching { outFile.delete() }
                if (!cancelled) {
                    onFinished(Result.failure(t))
                }
                return@Thread
            } finally {
                runCatching {
                    if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        audioRecord.stop()
                    }
                }
                runCatching { audioRecord.release() }
            }

            if (cancelled) {
                runCatching { outFile.delete() }
                return@Thread
            }

            val elapsedMs = (SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(100L)
            if (totalPcmBytes < 3_200L) { // < 0.1s of audio
                runCatching { outFile.delete() }
                onFinished(Result.failure(IllegalStateException("Recording was too short. Hold or speak for at least 1 second.")))
                return@Thread
            }

            runCatching {
                RandomAccessFile(outFile, "rw").use { raf ->
                    raf.seek(0L)
                    raf.write(AudioAttachmentHelper.buildWavHeader(totalPcmBytes))
                }
            }.onSuccess {
                onFinished(Result.success(RecordedAudioClip(outFile.absolutePath, elapsedMs)))
            }.onFailure { err ->
                runCatching { outFile.delete() }
                onFinished(Result.failure(err))
            }
        }, "FTC-AI-AudioRecorder").apply { isDaemon = true }

        workerThread = thread
        thread.start()
    }

    fun stopAndSave() {
        recording = false
    }

    fun cancel() {
        cancelled = true
        recording = false
        activeFile?.let { runCatching { it.delete() } }
    }
}
