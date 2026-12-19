package com.localside.ai.util

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioAttachmentHelperTest {

    @Test
    fun buildWavHeader_producesValid44BytePcm16kMonoHeader() {
        val pcmBytes = 32_000L // 1 second of 16 kHz mono 16-bit PCM
        val header = AudioAttachmentHelper.buildWavHeader(pcmBytes)

        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4))
        assertEquals("WAVE", String(header, 8, 4))
        assertEquals("fmt ", String(header, 12, 4))
        assertEquals("data", String(header, 36, 4))

        val chunkSize = readIntLE(header, 4)
        val audioFormat = readShortLE(header, 20)
        val channels = readShortLE(header, 22)
        val sampleRate = readIntLE(header, 24)
        val byteRate = readIntLE(header, 28)
        val bitsPerSample = readShortLE(header, 34)
        val dataSize = readIntLE(header, 40)

        assertEquals(36 + 32_000, chunkSize)
        assertEquals(1, audioFormat)
        assertEquals(1, channels)
        assertEquals(16_000, sampleRate)
        assertEquals(32_000, byteRate)
        assertEquals(16, bitsPerSample)
        assertEquals(32_000, dataSize)
    }

    @Test
    fun formatDuration_formatsSecondsCleanly() {
        assertEquals("0:00", AudioAttachmentHelper.formatDuration(0L))
        assertEquals("0:07", AudioAttachmentHelper.formatDuration(7_400L))
        assertEquals("0:30", AudioAttachmentHelper.formatDuration(30_000L))
        assertEquals("1:05", AudioAttachmentHelper.formatDuration(65_000L))
    }

    private fun readIntLE(buf: ByteArray, offset: Int): Int {
        return (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun readShortLE(buf: ByteArray, offset: Int): Int {
        return (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8)
    }
}
