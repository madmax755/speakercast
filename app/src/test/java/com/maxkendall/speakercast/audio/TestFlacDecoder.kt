package com.maxkendall.speakercast.audio

/** MSB-first bit reader for the test decoder. */
class BitReader(private val data: ByteArray, startByte: Int) {
    private var bitPos = startByte * 8L

    val bytePos: Int get() = ((bitPos + 7) / 8).toInt()
    val aligned: Boolean get() = bitPos % 8 == 0L

    fun read(bits: Int): Int {
        var v = 0L
        repeat(bits) {
            val byte = data[(bitPos / 8).toInt()].toInt() and 0xFF
            v = (v shl 1) or ((byte shr (7 - (bitPos % 8).toInt())) and 1).toLong()
            bitPos++
        }
        return v.toInt()
    }

    fun readSigned(bits: Int): Int {
        val v = read(bits)
        return if (bits < 32) (v shl (32 - bits)) shr (32 - bits) else v
    }

    fun readUnary(): Int {
        var q = 0
        while (read(1) == 0) q++
        return q
    }

    fun align() {
        bitPos = (bitPos + 7) / 8 * 8
    }
}

/**
 * Independent, strictly-checking FLAC decoder for the subset the encoder may emit
 * (CONSTANT / VERBATIM / FIXED subframes, Rice partitions, all stereo modes).
 * Every CRC-8 and CRC-16 is verified.
 */
object TestFlacDecoder {
    class Result(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val minBlockSize: Int,
        val maxBlockSize: Int,
        val pcm: ShortArray,
        val frameNumbers: List<Long>,
        val channelAssignments: List<Int>,
        val subframeTypes: List<Int>,
    )

    fun decode(stream: ByteArray): Result {
        check(String(stream, 0, 4, Charsets.US_ASCII) == "fLaC") { "missing fLaC marker" }
        var pos = 4
        var sampleRate = 0
        var channels = 0
        var bps = 0
        var minBlock = 0
        var maxBlock = 0
        while (true) {
            val r = BitReader(stream, pos)
            val last = r.read(1) == 1
            val type = r.read(7)
            val length = r.read(24)
            if (type == 0) {
                check(length == 34) { "STREAMINFO length $length" }
                minBlock = r.read(16)
                maxBlock = r.read(16)
                r.read(24); r.read(24)
                sampleRate = r.read(20)
                channels = r.read(3) + 1
                bps = r.read(5) + 1
            }
            pos += 4 + length
            if (last) break
        }
        check(sampleRate > 0) { "no STREAMINFO" }

        val out = ArrayList<Short>()
        val frameNumbers = ArrayList<Long>()
        val assignments = ArrayList<Int>()
        val types = ArrayList<Int>()
        while (pos < stream.size) {
            val start = pos
            val r = BitReader(stream, pos)
            check(r.read(14) == 0x3FFE) { "lost sync at $pos" }
            check(r.read(1) == 0) { "reserved bit" }
            check(r.read(1) == 0) { "expected fixed block size strategy" }
            val bsCode = r.read(4)
            val srCode = r.read(4)
            val assignment = r.read(4)
            val sizeCode = r.read(3)
            check(r.read(1) == 0) { "reserved bit" }
            // UTF-8 style frame number
            val first = r.read(8)
            var number: Long
            val extra: Int
            when {
                first and 0x80 == 0 -> { number = first.toLong(); extra = 0 }
                first and 0xE0 == 0xC0 -> { number = (first and 0x1F).toLong(); extra = 1 }
                first and 0xF0 == 0xE0 -> { number = (first and 0x0F).toLong(); extra = 2 }
                first and 0xF8 == 0xF0 -> { number = (first and 0x07).toLong(); extra = 3 }
                first and 0xFC == 0xF8 -> { number = (first and 0x03).toLong(); extra = 4 }
                first and 0xFE == 0xFC -> { number = (first and 0x01).toLong(); extra = 5 }
                else -> error("bad frame number lead byte")
            }
            repeat(extra) {
                val c = r.read(8)
                check(c and 0xC0 == 0x80) { "bad continuation byte" }
                number = (number shl 6) or (c and 0x3F).toLong()
            }
            val blockSize = when (bsCode) {
                1 -> 192
                in 2..5 -> 576 shl (bsCode - 2)
                6 -> r.read(8) + 1
                7 -> r.read(16) + 1
                in 8..15 -> 256 shl (bsCode - 8)
                else -> error("reserved block size code")
            }
            val frameRate = when (srCode) {
                0 -> sampleRate
                9 -> 44100
                10 -> 48000
                8 -> 32000
                11 -> 96000
                else -> error("unexpected sample rate code $srCode")
            }
            check(frameRate == sampleRate) { "frame sample rate mismatch" }
            check(sizeCode == 4 || sizeCode == 0) { "unexpected sample size code $sizeCode" }
            val headerEnd = r.bytePos
            val crc8 = r.read(8)
            check(crc8 == Crc.crc8(stream, start, headerEnd - start)) { "frame header CRC-8 mismatch" }

            val chans = Array(2) { IntArray(blockSize) }
            for (ch in 0 until 2) {
                val chBps = bps + when {
                    assignment == FlacFraming.CH_LEFT_SIDE && ch == 1 -> 1
                    assignment == FlacFraming.CH_RIGHT_SIDE && ch == 0 -> 1
                    assignment == FlacFraming.CH_MID_SIDE && ch == 1 -> 1
                    else -> 0
                }
                types.add(decodeSubframe(r, chans[ch], blockSize, chBps))
            }
            r.align()
            val bodyEnd = r.bytePos
            val crc16 = r.read(16)
            check(crc16 == Crc.crc16(stream, start, bodyEnd - start)) { "frame CRC-16 mismatch" }
            pos = bodyEnd + 2

            for (i in 0 until blockSize) {
                val a = chans[0][i]
                val b = chans[1][i]
                val l: Int
                val rr: Int
                when (assignment) {
                    FlacFraming.CH_INDEPENDENT_STEREO -> { l = a; rr = b }
                    FlacFraming.CH_LEFT_SIDE -> { l = a; rr = a - b }
                    FlacFraming.CH_RIGHT_SIDE -> { l = a + b; rr = b }
                    FlacFraming.CH_MID_SIDE -> {
                        val mid = (a shl 1) or (b and 1)
                        l = (mid + b) shr 1
                        rr = (mid - b) shr 1
                    }
                    else -> error("unsupported channel assignment $assignment")
                }
                check(l in -32768..32767 && rr in -32768..32767) { "decoded sample out of range" }
                out.add(l.toShort())
                out.add(rr.toShort())
            }
            frameNumbers.add(number)
            assignments.add(assignment)
        }
        return Result(
            sampleRate, channels, bps, minBlock, maxBlock, out.toShortArray(), frameNumbers, assignments, types
        )
    }

    /** Returns the subframe type code. */
    private fun decodeSubframe(r: BitReader, out: IntArray, n: Int, bps: Int): Int {
        check(r.read(1) == 0) { "subframe padding bit" }
        val type = r.read(6)
        check(r.read(1) == 0) { "wasted bits not expected" }
        when {
            type == 0 -> out.fill(r.readSigned(bps))
            type == 1 -> for (i in 0 until n) out[i] = r.readSigned(bps)
            type in 8..12 -> {
                val order = type - 8
                for (i in 0 until order) out[i] = r.readSigned(bps)
                val method = r.read(2)
                check(method == 0 || method == 1) { "reserved residual coding method" }
                val paramBits = if (method == 0) 4 else 5
                val escape = if (method == 0) 15 else 31
                val partitionOrder = r.read(4)
                val parts = 1 shl partitionOrder
                check(n % parts == 0) { "block not divisible into partitions" }
                var i = order
                for (part in 0 until parts) {
                    val count = (n shr partitionOrder) - if (part == 0) order else 0
                    check(count >= 0) { "partition shorter than predictor order" }
                    val k = r.read(paramBits)
                    if (k == escape) {
                        val raw = r.read(5)
                        repeat(count) { out[i++] = if (raw == 0) 0 else r.readSigned(raw) }
                    } else {
                        repeat(count) {
                            val q = r.readUnary()
                            val u = (q shl k) or (if (k > 0) r.read(k) else 0)
                            out[i++] = (u ushr 1) xor -(u and 1)
                        }
                    }
                }
                for (j in order until n) {
                    out[j] += when (order) {
                        0 -> 0
                        1 -> out[j - 1]
                        2 -> 2 * out[j - 1] - out[j - 2]
                        3 -> 3 * out[j - 1] - 3 * out[j - 2] + out[j - 3]
                        else -> 4 * out[j - 1] - 6 * out[j - 2] + 4 * out[j - 3] - out[j - 4]
                    }
                }
            }
            else -> error("unsupported subframe type $type")
        }
        return type
    }
}
