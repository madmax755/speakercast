package com.maxkendall.speakercast.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FormatsTest {

    // --- BitWriter ---

    @Test
    fun bitWriterPacksMsbFirst() {
        val w = BitWriter(1)
        w.writeBits(0b101, 3)
        w.writeBits(0b1, 1)
        w.writeBits(0xABC, 12)
        w.writeBits(-1, 32)
        w.writeBits(0, 0)
        assertEquals(48, w.bitCount)
        assertArrayEquals(
            byteArrayOf(0xBA.toByte(), 0xBC.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()),
            w.toByteArray()
        )
    }

    @Test
    fun bitWriterMasksNegativeValuesAndAligns() {
        val w = BitWriter()
        w.writeBits(-1, 5) // 11111
        w.alignToByte()
        w.writeUnary(0) // 1
        w.writeUnary(3) // 0001
        w.alignToByte()
        w.writeUnary(40) // 40 zeros then 1
        w.alignToByte()
        assertArrayEquals(
            byteArrayOf(0xF8.toByte(), 0x88.toByte(), 0, 0, 0, 0, 0, 0x80.toByte()),
            w.toByteArray()
        )
    }

    @Test
    fun bitWriterRefusesUnalignedExport() {
        val w = BitWriter()
        w.writeBits(1, 3)
        assertThrows(IllegalStateException::class.java) { w.toByteArray() }
    }

    // --- WAV ---

    @Test
    fun wavHeaderForEndlessStream() {
        val h = Wav.header(48000, 2, 16)
        assertEquals(44, h.size)
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(h, 0, 4))
        assertEquals(-1, b.getInt(4)) // 0xFFFFFFFF
        assertEquals("WAVEfmt ", String(h, 8, 8))
        assertEquals(16, b.getInt(16))
        assertEquals(1, b.getShort(20).toInt()) // PCM
        assertEquals(2, b.getShort(22).toInt())
        assertEquals(48000, b.getInt(24))
        assertEquals(192000, b.getInt(28)) // byte rate
        assertEquals(4, b.getShort(32).toInt()) // block align
        assertEquals(16, b.getShort(34).toInt())
        assertEquals("data", String(h, 36, 4))
        assertEquals(-1, b.getInt(40))
    }

    @Test
    fun wavHeaderWithKnownLength() {
        val b = ByteBuffer.wrap(Wav.header(44100, 2, 16, dataSize = 1000)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1036, b.getInt(4))
        assertEquals(44100, b.getInt(24))
        assertEquals(176400, b.getInt(28))
        assertEquals(1000, b.getInt(40))
    }

    @Test
    fun pcmIsLittleEndian() {
        val bytes = Wav.pcmToBytes(shortArrayOf(0x1234, -2, Short.MIN_VALUE, 99), 0, 3)
        assertArrayEquals(byteArrayOf(0x34, 0x12, 0xFE.toByte(), 0xFF.toByte(), 0x00, 0x80.toByte()), bytes)
    }

    @Test
    fun wavEncoderKeepsFramesAlignedAcrossOddWrites() {
        val chunks = ArrayList<ByteArray>()
        val encoder = WavPcmEncoder(48000) { chunks.add(it) }
        val pcm = ShortArray(WavPcmEncoder.WAV_BLOCK_FRAMES * 2 * 2) { it.toShort() }
        encoder.write(pcm.copyOfRange(0, 6), 3)
        encoder.write(pcm.copyOfRange(6, pcm.size), pcm.size / 2 - 3)
        assertEquals(2, chunks.size)
        assertTrue(chunks.all { it.size == WavPcmEncoder.WAV_BLOCK_FRAMES * 4 })
        assertArrayEquals(Wav.pcmToBytes(pcm, 0, pcm.size), chunks[0] + chunks[1])
        val framer = WavClientFramer(48000)
        assertEquals(44, framer.prologue.size)
        assertSame(chunks[0], framer.wrap(chunks[0]))
    }

    // --- ADTS ---

    @Test
    fun adtsHeaderFor48kStereoLc() {
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x4C, 0x80.toByte(), 0x2F, 0x7F, 0xFC.toByte()),
            Adts.header(48000, 2, 372)
        )
    }

    @Test
    fun adtsHeaderFor44kStereoLc() {
        // frame length 7 + 1000 = 1007 = 0b0001111101111
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte(), 0x7D, 0xFF.toByte(), 0xFC.toByte()),
            Adts.header(44100, 2, 1000)
        )
    }

    @Test
    fun adtsFrameLengthFieldRoundTrips() {
        for (payload in intArrayOf(0, 1, 7, 255, 2048, Adts.MAX_PAYLOAD)) {
            val h = Adts.header(48000, 2, payload)
            val length = ((h[3].toInt() and 0x03) shl 11) or ((h[4].toInt() and 0xFF) shl 3) or
                ((h[5].toInt() and 0xE0) shr 5)
            assertEquals(payload + 7, length)
            assertEquals(0xFFF, ((h[0].toInt() and 0xFF) shl 4) or ((h[1].toInt() and 0xF0) shr 4)) // syncword
        }
    }

    @Test
    fun adtsRejectsBadInput() {
        assertThrows(IllegalArgumentException::class.java) { Adts.header(48000, 2, Adts.MAX_PAYLOAD + 1) }
        assertThrows(IllegalArgumentException::class.java) { Adts.header(12345, 2, 10) }
        assertEquals(3, Adts.sampleRateIndex(48000))
        assertEquals(4, Adts.sampleRateIndex(44100))
    }

    // --- Format selection ---

    @Test
    fun qualityMapsToFormats() {
        assertEquals(StreamFormat.FLAC, formatFor(Quality.LOSSLESS, preferWav = false))
        assertEquals(StreamFormat.WAV, formatFor(Quality.LOSSLESS, preferWav = true))
        assertEquals(StreamFormat.AAC, formatFor(Quality.COMPATIBLE, preferWav = true))
        assertEquals(StreamFormat.AAC, StreamFormat.fromId("aac"))
        assertEquals(null, StreamFormat.fromId("mp3"))
        assertEquals(0, StreamFormat.AAC.newFramer(48000).prologue.size)
    }

    // --- StallFiller ---

    @Test
    fun noSilenceWhileAudioFlows() {
        val f = StallFiller(48000, thresholdMs = 200)
        var now = 0L
        repeat(100) {
            f.onData(now)
            now += 10_000_000
            assertEquals(0, f.silenceFramesDue(now))
        }
    }

    @Test
    fun silenceIsEmittedAtRealTimeRateDuringAStall() {
        val f = StallFiller(48000, thresholdMs = 200)
        f.onData(0)
        assertEquals(0, f.silenceFramesDue(150_000_000))
        // First fill covers the whole gap since the last real audio.
        assertEquals(9600, f.silenceFramesDue(200_000_000))
        var total = 9600L
        var now = 200_000_000L
        repeat(1000) {
            now += 10_000_000
            total += f.silenceFramesDue(now)
        }
        assertEquals(48000L * 102 / 10, total) // exactly 10.2 s of audio for 10.2 s of wall time
        // Audio returns: no more filling.
        f.onData(now)
        assertEquals(0, f.silenceFramesDue(now + 50_000_000))
    }

    @Test
    fun fillerStartsItsClockOnFirstCall() {
        val f = StallFiller(44100, thresholdMs = 200)
        assertEquals(0, f.silenceFramesDue(5_000_000_000))
        assertEquals(0, f.silenceFramesDue(5_100_000_000))
        assertEquals(44100 * 3 / 10, f.silenceFramesDue(5_300_000_000))
    }
}
