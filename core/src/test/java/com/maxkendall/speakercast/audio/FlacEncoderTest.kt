package com.maxkendall.speakercast.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

class FlacEncoderTest {

    private fun encodeStream(pcm: ShortArray, sampleRate: Int = 48000, blockSize: Int = 4096): ByteArray {
        val encoder = FlacEncoder(sampleRate, blockSize)
        val framer = FlacClientFramer(sampleRate, blockSize)
        val out = ByteArrayOutputStream()
        out.write(framer.prologue)
        var offset = 0
        val totalFrames = pcm.size / 2
        while (offset < totalFrames) {
            val n = minOf(blockSize, totalFrames - offset)
            out.write(framer.wrap(encoder.encodeBlock(pcm, offset * 2, n).toChunk()))
            offset += n
        }
        return out.toByteArray()
    }

    private fun music(frames: Int, seed: Long = 1): ShortArray {
        val rnd = Random(seed)
        val pcm = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val t = i / 48000.0
            val l = 9000 * sin(2 * PI * 440 * t) + 5000 * sin(2 * PI * 1234.5 * t) + rnd.nextGaussian() * 40
            val r = 7000 * sin(2 * PI * 440 * t + 0.4) + 6000 * sin(2 * PI * 87.3 * t) + rnd.nextGaussian() * 40
            pcm[2 * i] = l.toInt().toShort()
            pcm[2 * i + 1] = r.toInt().toShort()
        }
        return pcm
    }

    private fun assertRoundTrip(pcm: ShortArray, sampleRate: Int = 48000, blockSize: Int = 4096): TestFlacDecoder.Result {
        val stream = encodeStream(pcm, sampleRate, blockSize)
        val decoded = TestFlacDecoder.decode(stream)
        assertEquals(sampleRate, decoded.sampleRate)
        assertEquals(2, decoded.channels)
        assertEquals(16, decoded.bitsPerSample)
        assertArrayEquals(pcm, decoded.pcm)
        assertEquals(decoded.frameNumbers.indices.map { it.toLong() }, decoded.frameNumbers)
        return decoded
    }

    @Test
    fun streamHeaderIsFlacMarkerPlusStreamInfo() {
        val header = FlacEncoder(48000).streamHeader()
        assertEquals(4 + 4 + 34, header.size)
        assertEquals("fLaC", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals(0x80, header[4].toInt() and 0xFF) // last block, type STREAMINFO
        assertEquals(34, header[7].toInt())
        // min/max block size 4096
        assertEquals(0x10, header[8].toInt()); assertEquals(0x00, header[9].toInt())
        assertEquals(0x10, header[10].toInt()); assertEquals(0x00, header[11].toInt())
        // 48000 Hz (20 bits) | 2 channels (3 bits = 001) | 16 bits (5 bits = 01111) | 36 bits of zero
        // 48000 = 0x0BB80 -> 0x0B 0xB8 0x0? ; next nibble: 0 (rate low) then 001 0 ... => 0x02, then 1111 0000 => 0xF0
        assertEquals(0x0B, header[18].toInt() and 0xFF)
        assertEquals(0xB8, header[19].toInt() and 0xFF)
        assertEquals(0x02, header[20].toInt() and 0xFF)
        assertEquals(0xF0, header[21].toInt() and 0xFF)
    }

    @Test
    fun crcsMatchReferenceVectors() {
        val check = "123456789".toByteArray(Charsets.US_ASCII)
        assertEquals(0xF4, Crc.crc8(check)) // CRC-8 (poly 0x07, init 0)
        assertEquals(0xFEE8, Crc.crc16(check)) // CRC-16/UMTS (poly 0x8005, init 0, no reflection)
        assertEquals(0, Crc.crc8(ByteArray(0)))
        assertEquals(0, Crc.crc16(ByteArray(0)))
    }

    @Test
    fun crcOfDataFollowedByItsCrcIsZero() {
        val frame = encodeStream(music(4096)).let { it.copyOfRange(42, it.size) }
        assertEquals(0, Crc.crc16(frame))
    }

    @Test
    fun frameNumberUsesExtendedUtf8() {
        assertArrayEquals(byteArrayOf(0x00), FlacFraming.utf8Number(0))
        assertArrayEquals(byteArrayOf(0x7F), FlacFraming.utf8Number(127))
        assertArrayEquals(byteArrayOf(0xC2.toByte(), 0x80.toByte()), FlacFraming.utf8Number(128))
        assertArrayEquals(byteArrayOf(0xDF.toByte(), 0xBF.toByte()), FlacFraming.utf8Number(0x7FF))
        assertArrayEquals(byteArrayOf(0xE0.toByte(), 0xA0.toByte(), 0x80.toByte()), FlacFraming.utf8Number(0x800))
        assertArrayEquals(
            byteArrayOf(0xF0.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()), FlacFraming.utf8Number(0x10000)
        )
        assertEquals(5, FlacFraming.utf8Number(0x200000).size)
        assertEquals(6, FlacFraming.utf8Number(0x7FFFFFFF).size)
        assertArrayEquals(
            byteArrayOf(0xFD.toByte(), 0xBF.toByte(), 0xBF.toByte(), 0xBF.toByte(), 0xBF.toByte(), 0xBF.toByte()),
            FlacFraming.utf8Number(0x7FFFFFFF)
        )
    }

    @Test
    fun frameHeaderLayout() {
        val h = FlacFraming.frameHeader(48000, 16, 4096, FlacFraming.CH_MID_SIDE, 0)
        assertEquals(6, h.size)
        assertEquals(0xFF, h[0].toInt() and 0xFF)
        assertEquals(0xF8, h[1].toInt() and 0xFF)
        assertEquals(0xCA, h[2].toInt() and 0xFF) // block size code 12 (4096), sample rate code 10 (48 kHz)
        assertEquals(0xA8, h[3].toInt() and 0xFF) // mid/side, 16-bit
        assertEquals(0x00, h[4].toInt())
        assertEquals(Crc.crc8(h, 0, 5), h[5].toInt() and 0xFF)

        val h44 = FlacFraming.frameHeader(44100, 16, 4096, FlacFraming.CH_INDEPENDENT_STEREO, 200)
        assertEquals(0xC9, h44[2].toInt() and 0xFF)
        assertEquals(0x18, h44[3].toInt() and 0xFF)
        assertEquals(7, h44.size) // two-byte frame number

        // Odd block sizes are written explicitly (16-bit, value - 1).
        val odd = FlacFraming.frameHeader(48000, 16, 1000, FlacFraming.CH_INDEPENDENT_STEREO, 1)
        assertEquals(0x7A, odd[2].toInt() and 0xFF)
        assertEquals(8, odd.size)
        assertEquals(999, ((odd[5].toInt() and 0xFF) shl 8) or (odd[6].toInt() and 0xFF))
    }

    @Test
    fun roundTripMusicLikeSignal() {
        val pcm = music(4096 * 6)
        val stream = encodeStream(pcm)
        assertRoundTrip(pcm)
        // Tonal material must actually compress.
        assertTrue("ratio ${stream.size.toDouble() / (pcm.size * 2)}", stream.size < pcm.size * 2 * 0.8)
    }

    @Test
    fun roundTripWhiteNoiseFallsBackToVerbatimWithoutExpansion() {
        val rnd = Random(7)
        val pcm = ShortArray(4096 * 2 * 3) { (rnd.nextInt(65536) - 32768).toShort() }
        val stream = encodeStream(pcm)
        assertRoundTrip(pcm)
        // Incompressible input may only grow by framing overhead.
        assertTrue(stream.size <= pcm.size * 2 + 42 + 3 * 16)
    }

    @Test
    fun roundTripFullScaleExtremes() {
        val pcm = ShortArray(4096 * 2 * 2) { i ->
            when (i % 4) {
                0 -> Short.MAX_VALUE
                1 -> Short.MIN_VALUE
                2 -> Short.MIN_VALUE
                else -> Short.MAX_VALUE
            }
        }
        assertRoundTrip(pcm)
    }

    @Test
    fun roundTripSquareWaveAndImpulses() {
        val pcm = ShortArray(4096 * 2 * 3)
        for (i in 0 until pcm.size / 2) {
            pcm[2 * i] = if ((i / 50) % 2 == 0) 30000 else -30000
            pcm[2 * i + 1] = if (i % 997 == 0) Short.MIN_VALUE else 0
        }
        assertRoundTrip(pcm)
    }

    @Test
    fun digitalSilenceIsSentUncompressedSoPlayersCanFillTheirBuffers() {
        val pcm = ShortArray(4096 * 2 * 2)
        val stream = encodeStream(pcm)
        val decoded = assertRoundTrip(pcm)
        assertTrue(decoded.subframeTypes.all { it == 1 }) // VERBATIM
        assertTrue(stream.size >= pcm.size * 2)
    }

    @Test
    fun monoMaterialUsesAConstantSideChannel() {
        val src = music(4096 * 2)
        val pcm = ShortArray(src.size) { i -> src[i - i % 2] } // R = L
        val decoded = assertRoundTrip(pcm)
        assertTrue(decoded.channelAssignments.all { it != FlacFraming.CH_INDEPENDENT_STEREO })
        assertTrue(decoded.subframeTypes.contains(0)) // CONSTANT side channel
    }

    @Test
    fun constantDcOffsetRoundTrips() {
        val pcm = ShortArray(4096 * 2) { if (it % 2 == 0) 1234 else -77 }
        assertRoundTrip(pcm)
    }

    @Test
    fun quietSignalRoundTrips() {
        val rnd = Random(3)
        val pcm = ShortArray(4096 * 2 * 2) { (rnd.nextInt(5) - 2).toShort() }
        val stream = encodeStream(pcm)
        assertRoundTrip(pcm)
        assertTrue(stream.size < pcm.size) // < 8 bits per sample
    }

    @Test
    fun shortFinalBlockAndOtherRatesRoundTrip() {
        assertRoundTrip(music(4096 + 1000), sampleRate = 44100)
        assertRoundTrip(music(5), sampleRate = 48000)
        assertRoundTrip(music(1152 * 3 + 7), blockSize = 1152)
    }

    @Test
    fun randomisedRoundTrips() {
        val rnd = Random(99)
        repeat(20) { round ->
            val frames = 1 + rnd.nextInt(9000)
            val amplitude = 1 shl rnd.nextInt(16)
            val pcm = ShortArray(frames * 2)
            var walkL = 0
            var walkR = 0
            for (i in 0 until frames) {
                walkL = (walkL + rnd.nextInt(2 * amplitude + 1) - amplitude).coerceIn(-32768, 32767)
                walkR = if (round % 3 == 0) walkL else
                    (walkR + rnd.nextInt(2 * amplitude + 1) - amplitude).coerceIn(-32768, 32767)
                pcm[2 * i] = walkL.toShort()
                pcm[2 * i + 1] = walkR.toShort()
            }
            assertRoundTrip(pcm)
        }
    }

    @Test
    fun everyClientGetsFramesNumberedFromZero() {
        val encoder = FlacEncoder(48000)
        val pcm = music(4096 * 4)
        val chunks = (0 until 4).map { encoder.encodeBlock(pcm, it * 4096 * 2, 4096).toChunk() }
        // A client that connects after two blocks were produced.
        val late = FlacClientFramer(48000)
        val out = ByteArrayOutputStream()
        out.write(late.prologue)
        chunks.drop(2).forEach { out.write(late.wrap(it)) }
        val decoded = TestFlacDecoder.decode(out.toByteArray())
        assertEquals(listOf(0L, 1L), decoded.frameNumbers)
        assertArrayEquals(pcm.copyOfRange(4096 * 4, 4096 * 8), decoded.pcm)
    }

    @Test
    fun pcmEncoderEmitsWholeBlocksRegardlessOfWriteSizes() {
        val chunks = ArrayList<ByteArray>()
        val encoder = FlacPcmEncoder(48000) { chunks.add(it) }
        val pcm = music(4096 * 3)
        var offset = 0
        val sizes = intArrayOf(1, 479, 960, 5000, 13)
        var i = 0
        while (offset < 4096 * 3) {
            val n = minOf(sizes[i++ % sizes.size], 4096 * 3 - offset)
            encoder.write(pcm.copyOfRange(offset * 2, (offset + n) * 2), n)
            offset += n
        }
        assertEquals(3, chunks.size)
        val framer = FlacClientFramer(48000)
        val out = ByteArrayOutputStream()
        out.write(framer.prologue)
        chunks.forEach { out.write(framer.wrap(it)) }
        assertArrayEquals(pcm, TestFlacDecoder.decode(out.toByteArray()).pcm)
        assertEquals(85, encoder.chunkMillis)
    }

    /** Cross-check against a real-world decoder when one is installed on the build machine. */
    @Test
    fun ffmpegDecodesOurStreamBitExactly() {
        val available = try {
            ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true).start().let {
                it.inputStream.readBytes()
                it.waitFor(10, TimeUnit.SECONDS) && it.exitValue() == 0
            }
        } catch (_: Exception) {
            false
        }
        assumeTrue("ffmpeg not installed", available)

        val rnd = Random(5)
        val parts = listOf(
            music(4096 * 5),
            ShortArray(4096 * 2 * 2), // silence
            ShortArray(4096 * 2 * 2) { (rnd.nextInt(65536) - 32768).toShort() }, // noise
            music(4096 * 2, seed = 9).let { src -> ShortArray(src.size) { i -> src[i - i % 2] } }, // mono
        )
        val pcm = ShortArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            System.arraycopy(p, 0, pcm, at, p.size)
            at += p.size
        }
        val file = File.createTempFile("speakercast", ".flac")
        try {
            file.writeBytes(encodeStream(pcm))
            val process = ProcessBuilder(
                "ffmpeg", "-v", "warning", "-xerror", "-i", file.absolutePath, "-f", "s16le", "-acodec", "pcm_s16le", "-"
            ).start()
            val errors = StringBuilder()
            val errThread = Thread { errors.append(String(process.errorStream.readBytes())) }.apply { start() }
            val decoded = process.inputStream.readBytes()
            assertTrue(process.waitFor(60, TimeUnit.SECONDS))
            errThread.join(5000)
            assertEquals("ffmpeg stderr: $errors", 0, process.exitValue())
            assertArrayEquals(Wav.pcmToBytes(pcm, 0, pcm.size), decoded)
            assertTrue("ffmpeg complained: $errors", !errors.contains("crc", true) && !errors.contains("invalid", true))
        } finally {
            file.delete()
        }
    }
}
