package com.maxkendall.speakercast.audio

/**
 * One encoded FLAC block without its frame header/footer.
 *
 * The frame header carries a running frame number, so it is added per HTTP client by
 * [FlacFraming.frame]; that way every listener receives a stream that starts at frame 0.
 */
class FlacBlock(val blockSize: Int, val channelAssignment: Int, val body: ByteArray) {

    /** Serialises to a single chunk: blockSize (u16 BE), channel assignment (u8), body. */
    fun toChunk(): ByteArray {
        val out = ByteArray(3 + body.size)
        out[0] = (blockSize ushr 8).toByte()
        out[1] = blockSize.toByte()
        out[2] = channelAssignment.toByte()
        System.arraycopy(body, 0, out, 3, body.size)
        return out
    }
}

/** Stream-level and frame-level FLAC framing (everything that is not sample data). */
object FlacFraming {
    const val CH_INDEPENDENT_STEREO = 0x1
    const val CH_LEFT_SIDE = 0x8
    const val CH_RIGHT_SIDE = 0x9
    const val CH_MID_SIDE = 0xA

    /** "fLaC" marker followed by a single (last) STREAMINFO block describing an endless stream. */
    fun streamHeader(sampleRate: Int, channels: Int, bitsPerSample: Int, blockSize: Int): ByteArray {
        val w = BitWriter(64)
        "fLaC".forEach { w.writeBits(it.code, 8) }
        w.writeBits(1, 1) // last metadata block
        w.writeBits(0, 7) // STREAMINFO
        w.writeBits(34, 24)
        w.writeBits(blockSize, 16) // min block size
        w.writeBits(blockSize, 16) // max block size
        w.writeBits(0, 24) // min frame size unknown
        w.writeBits(0, 24) // max frame size unknown
        w.writeBits(sampleRate, 20)
        w.writeBits(channels - 1, 3)
        w.writeBits(bitsPerSample - 1, 5)
        w.writeBits(0, 4) // total samples (36 bits) unknown
        w.writeBits(0, 32)
        repeat(4) { w.writeBits(0, 32) } // MD5 not computed
        return w.toByteArray()
    }

    /** FLAC's extended "UTF-8" coding of the frame number (up to 31 bits here). */
    fun utf8Number(value: Long): ByteArray {
        require(value in 0..0x7FFFFFFFL)
        val v = value.toInt()
        return when {
            v < 0x80 -> byteArrayOf(v.toByte())
            v < 0x800 -> byteArrayOf((0xC0 or (v ushr 6)).toByte(), cont(v, 0))
            v < 0x10000 -> byteArrayOf((0xE0 or (v ushr 12)).toByte(), cont(v, 6), cont(v, 0))
            v < 0x200000 -> byteArrayOf((0xF0 or (v ushr 18)).toByte(), cont(v, 12), cont(v, 6), cont(v, 0))
            v < 0x4000000 -> byteArrayOf(
                (0xF8 or (v ushr 24)).toByte(), cont(v, 18), cont(v, 12), cont(v, 6), cont(v, 0)
            )
            else -> byteArrayOf(
                (0xFC or (v ushr 30)).toByte(), cont(v, 24), cont(v, 18), cont(v, 12), cont(v, 6), cont(v, 0)
            )
        }
    }

    private fun cont(v: Int, shift: Int): Byte = (0x80 or ((v ushr shift) and 0x3F)).toByte()

    private fun sampleRateCode(sampleRate: Int): Int = when (sampleRate) {
        88200 -> 1
        176400 -> 2
        192000 -> 3
        8000 -> 4
        16000 -> 5
        22050 -> 6
        24000 -> 7
        32000 -> 8
        44100 -> 9
        48000 -> 10
        96000 -> 11
        else -> 0 // "get from STREAMINFO"
    }

    private fun sampleSizeCode(bits: Int): Int = when (bits) {
        8 -> 1
        12 -> 2
        16 -> 4
        20 -> 5
        24 -> 6
        else -> 0
    }

    /** Builds the frame header including its trailing CRC-8. */
    fun frameHeader(
        sampleRate: Int,
        bitsPerSample: Int,
        blockSize: Int,
        channelAssignment: Int,
        frameNumber: Long,
    ): ByteArray {
        var bsCode = 0
        var bsExtraBytes = 0
        when {
            blockSize == 192 -> bsCode = 1
            else -> {
                for (n in 0..3) if (blockSize == 576 shl n) bsCode = 2 + n
                for (n in 0..7) if (blockSize == 256 shl n) bsCode = 8 + n
                if (bsCode == 0) {
                    if (blockSize <= 256) {
                        bsCode = 6; bsExtraBytes = 1
                    } else {
                        bsCode = 7; bsExtraBytes = 2
                    }
                }
            }
        }
        val number = utf8Number(frameNumber)
        val out = ByteArray(4 + number.size + bsExtraBytes + 1)
        out[0] = 0xFF.toByte()
        out[1] = 0xF8.toByte() // sync + fixed block size strategy
        out[2] = ((bsCode shl 4) or sampleRateCode(sampleRate)).toByte()
        out[3] = ((channelAssignment shl 4) or (sampleSizeCode(bitsPerSample) shl 1)).toByte()
        var p = 4
        System.arraycopy(number, 0, out, p, number.size)
        p += number.size
        if (bsExtraBytes == 1) {
            out[p++] = (blockSize - 1).toByte()
        } else if (bsExtraBytes == 2) {
            out[p++] = ((blockSize - 1) ushr 8).toByte()
            out[p++] = (blockSize - 1).toByte()
        }
        out[p] = Crc.crc8(out, 0, p).toByte()
        return out
    }

    /** Wraps a block chunk (see [FlacBlock.toChunk]) into a complete frame: header + body + CRC-16. */
    fun frame(sampleRate: Int, bitsPerSample: Int, chunk: ByteArray, frameNumber: Long): ByteArray {
        val blockSize = ((chunk[0].toInt() and 0xFF) shl 8) or (chunk[1].toInt() and 0xFF)
        val channelAssignment = chunk[2].toInt() and 0xFF
        val header = frameHeader(sampleRate, bitsPerSample, blockSize, channelAssignment, frameNumber)
        val bodyLen = chunk.size - 3
        val out = ByteArray(header.size + bodyLen + 2)
        System.arraycopy(header, 0, out, 0, header.size)
        System.arraycopy(chunk, 3, out, header.size, bodyLen)
        val crc = Crc.crc16(out, 0, out.size - 2)
        out[out.size - 2] = (crc ushr 8).toByte()
        out[out.size - 1] = crc.toByte()
        return out
    }
}

/**
 * A small, allocation-light FLAC encoder for 16-bit stereo PCM.
 *
 * It uses the fixed predictors (order 0-4) with partitioned Rice coding and adaptive
 * stereo decorrelation (independent / left-side / right-side / mid-side) - roughly what
 * the reference encoder does at its fastest presets. Output is bit-exact lossless.
 *
 * One deliberate deviation from "smallest possible output": a block of pure digital silence
 * is written uncompressed (VERBATIM) rather than as a ~14 byte CONSTANT frame. A player that
 * waits for a fixed number of bytes before starting (as network speakers do) would otherwise
 * starve when casting begins before any music is playing.
 */
class FlacEncoder(val sampleRate: Int, val blockSize: Int = DEFAULT_BLOCK_SIZE) {

    private val left = IntArray(blockSize)
    private val right = IntArray(blockSize)
    private val mid = IntArray(blockSize)
    private val side = IntArray(blockSize)
    private val residual = IntArray(blockSize)
    private val writer = BitWriter(blockSize * 5)
    private val partitionSums = LongArray(1 shl MAX_PARTITION_ORDER)
    private val riceParams = IntArray(1 shl MAX_PARTITION_ORDER)
    private val bestRiceParams = IntArray(1 shl MAX_PARTITION_ORDER)

    fun streamHeader(): ByteArray = FlacFraming.streamHeader(sampleRate, CHANNELS, BITS, blockSize)

    /**
     * Encodes [frames] stereo frames of interleaved 16-bit PCM starting at [offset] (in shorts).
     * [frames] is normally [blockSize]; a shorter final block is permitted.
     */
    fun encodeBlock(pcm: ShortArray, offset: Int = 0, frames: Int = blockSize): FlacBlock {
        require(frames in 1..blockSize)
        var silent = true
        var p = offset
        for (i in 0 until frames) {
            val l = pcm[p++].toInt()
            val r = pcm[p++].toInt()
            left[i] = l
            right[i] = r
            mid[i] = (l + r) shr 1
            side[i] = l - r
            if (l != 0 || r != 0) silent = false
        }
        writer.reset()
        val assignment: Int
        if (silent) {
            assignment = FlacFraming.CH_INDEPENDENT_STEREO
            writeVerbatim(left, frames, BITS)
            writeVerbatim(right, frames, BITS)
        } else {
            val costL = estimate(left, frames, BITS)
            val costR = estimate(right, frames, BITS)
            val costM = estimate(mid, frames, BITS)
            val costS = estimate(side, frames, BITS + 1)
            val independent = costL + costR
            val leftSide = costL + costS
            val rightSide = costS + costR
            val midSide = costM + costS
            val best = minOf(minOf(independent, leftSide), minOf(rightSide, midSide))
            when (best) {
                independent -> {
                    assignment = FlacFraming.CH_INDEPENDENT_STEREO
                    writeSubframe(left, frames, BITS)
                    writeSubframe(right, frames, BITS)
                }
                leftSide -> {
                    assignment = FlacFraming.CH_LEFT_SIDE
                    writeSubframe(left, frames, BITS)
                    writeSubframe(side, frames, BITS + 1)
                }
                rightSide -> {
                    assignment = FlacFraming.CH_RIGHT_SIDE
                    writeSubframe(side, frames, BITS + 1)
                    writeSubframe(right, frames, BITS)
                }
                else -> {
                    assignment = FlacFraming.CH_MID_SIDE
                    writeSubframe(mid, frames, BITS)
                    writeSubframe(side, frames, BITS + 1)
                }
            }
        }
        writer.alignToByte()
        return FlacBlock(frames, assignment, writer.toByteArray())
    }

    /** Sum of |residual| per fixed predictor order; returns the best order. */
    private fun bestFixedOrder(x: IntArray, n: Int, sums: LongArray): Int {
        java.util.Arrays.fill(sums, 0L)
        if (n <= MAX_FIXED_ORDER) return 0
        var e0 = 0L
        var e1 = 0L
        var e2 = 0L
        var e3 = 0L
        var e4 = 0L
        for (i in MAX_FIXED_ORDER until n) {
            val a = x[i]
            val b = x[i - 1]
            val c = x[i - 2]
            val d = x[i - 3]
            val e = x[i - 4]
            val d1 = a - b
            val d2 = d1 - (b - c)
            val d3 = d2 - (b - 2 * c + d)
            val d4 = d3 - (b - 3 * c + 3 * d - e)
            e0 += Math.abs(a)
            e1 += Math.abs(d1)
            e2 += Math.abs(d2)
            e3 += Math.abs(d3)
            e4 += Math.abs(d4)
        }
        sums[0] = e0; sums[1] = e1; sums[2] = e2; sums[3] = e3; sums[4] = e4
        var best = 0
        for (o in 1..MAX_FIXED_ORDER) if (sums[o] < sums[best]) best = o
        return best
    }

    private val orderSums = LongArray(MAX_FIXED_ORDER + 1)

    /** Cheap estimate of the bits needed for a channel, used to pick the stereo mode. */
    private fun estimate(x: IntArray, n: Int, bps: Int): Long {
        val order = bestFixedOrder(x, n, orderSums)
        val count = (n - order).toLong()
        if (count <= 0) return n.toLong() * bps
        // Folded residual magnitude is about twice the absolute value.
        val sum = orderSums[order] * 2
        var bestBits = Long.MAX_VALUE
        for (k in 0..MAX_RICE_PARAM) {
            val bits = count * (k + 1) + (sum ushr k)
            if (bits < bestBits) bestBits = bits
        }
        return minOf(bestBits + order.toLong() * bps, n.toLong() * bps)
    }

    private fun writeVerbatim(x: IntArray, n: Int, bps: Int) {
        writer.writeBits(0x02, 8) // subframe header: VERBATIM, no wasted bits
        for (i in 0 until n) writer.writeBits(x[i], bps)
    }

    private fun writeSubframe(x: IntArray, n: Int, bps: Int) {
        // Constant signal (e.g. the side channel of mono material).
        var constant = true
        for (i in 1 until n) if (x[i] != x[0]) {
            constant = false
            break
        }
        if (constant) {
            writer.writeBits(0x00, 8) // CONSTANT
            writer.writeBits(x[0], bps)
            return
        }

        val order = bestFixedOrder(x, n, orderSums)
        if (n <= order) {
            writeVerbatim(x, n, bps)
            return
        }
        // Residual of the chosen fixed predictor (indices order..n-1 are meaningful).
        when (order) {
            0 -> for (i in 0 until n) residual[i] = x[i]
            1 -> for (i in 1 until n) residual[i] = x[i] - x[i - 1]
            2 -> for (i in 2 until n) residual[i] = x[i] - 2 * x[i - 1] + x[i - 2]
            3 -> for (i in 3 until n) residual[i] = x[i] - 3 * x[i - 1] + 3 * x[i - 2] - x[i - 3]
            else -> for (i in 4 until n) {
                residual[i] = x[i] - 4 * x[i - 1] + 6 * x[i - 2] - 4 * x[i - 3] + x[i - 4]
            }
        }
        // Zig-zag fold in place so that small magnitudes become small unsigned numbers.
        for (i in order until n) {
            val r = residual[i]
            residual[i] = (r shl 1) xor (r shr 31)
        }

        // Search the partition order. Partitions must divide the block evenly and the
        // first partition must be longer than the predictor order.
        var maxPartitionOrder = 0
        while (maxPartitionOrder < MAX_PARTITION_ORDER &&
            n % (1 shl (maxPartitionOrder + 1)) == 0 &&
            (n shr (maxPartitionOrder + 1)) > order
        ) maxPartitionOrder++

        var bestBits = Long.MAX_VALUE
        var bestPartitionOrder = 0
        for (po in maxPartitionOrder downTo 0) {
            val parts = 1 shl po
            val partLen = n shr po
            var bits = 0L
            for (part in 0 until parts) {
                val start = if (part == 0) order else part * partLen
                val end = (part + 1) * partLen
                var sum = 0L
                for (i in start until end) sum += residual[i].toLong() and 0xFFFFFFFFL
                partitionSums[part] = sum
                val count = (end - start).toLong()
                var bestK = 0
                var bestKBits = Long.MAX_VALUE
                for (k in 0..MAX_RICE_PARAM) {
                    val est = count * (k + 1) + (sum ushr k)
                    if (est < bestKBits) {
                        bestKBits = est
                        bestK = k
                    }
                }
                riceParams[part] = bestK
                // Exact size for the chosen parameter.
                var exact = 4L + count * (bestK + 1)
                for (i in start until end) exact += (residual[i] ushr bestK).toLong()
                bits += exact
            }
            if (bits < bestBits) {
                bestBits = bits
                bestPartitionOrder = po
                System.arraycopy(riceParams, 0, bestRiceParams, 0, parts)
            }
        }

        val fixedBits = 8L + order.toLong() * bps + 6 + bestBits
        val verbatimBits = 8L + n.toLong() * bps
        if (fixedBits >= verbatimBits) {
            writeVerbatim(x, n, bps)
            return
        }

        writer.writeBits((0x08 or order) shl 1, 8) // subframe header: FIXED, order
        for (i in 0 until order) writer.writeBits(x[i], bps) // warm-up samples
        writer.writeBits(0, 2) // residual coding method: 4-bit Rice parameters
        writer.writeBits(bestPartitionOrder, 4)
        val parts = 1 shl bestPartitionOrder
        val partLen = n shr bestPartitionOrder
        for (part in 0 until parts) {
            val k = bestRiceParams[part]
            writer.writeBits(k, 4)
            val start = if (part == 0) order else part * partLen
            val end = (part + 1) * partLen
            for (i in start until end) {
                val u = residual[i]
                writer.writeUnary(u ushr k)
                if (k > 0) writer.writeBits(u, k)
            }
        }
    }

    companion object {
        const val DEFAULT_BLOCK_SIZE = 4096
        const val CHANNELS = 2
        const val BITS = 16
        private const val MAX_FIXED_ORDER = 4
        private const val MAX_RICE_PARAM = 14
        private const val MAX_PARTITION_ORDER = 6
    }
}
