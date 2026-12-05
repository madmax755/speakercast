package com.maxkendall.speakercast.audio

/** Consumes interleaved 16-bit stereo PCM and emits format-neutral chunks. */
interface PcmEncoder {
    /** Approximate duration of one emitted chunk, used to size buffers. */
    val chunkMillis: Int

    fun write(pcm: ShortArray, frames: Int)

    fun close() {}
}

/** Collects PCM into fixed-size blocks before handing them on. */
abstract class BlockingPcmEncoder(private val blockFrames: Int, sampleRate: Int) : PcmEncoder {
    private val block = ShortArray(blockFrames * 2)
    private var filled = 0 // in shorts

    override val chunkMillis: Int = blockFrames * 1000 / sampleRate

    final override fun write(pcm: ShortArray, frames: Int) {
        var offset = 0
        var remaining = frames * 2
        while (remaining > 0) {
            val n = minOf(remaining, block.size - filled)
            System.arraycopy(pcm, offset, block, filled, n)
            filled += n
            offset += n
            remaining -= n
            if (filled == block.size) {
                onBlock(block)
                filled = 0
            }
        }
    }

    protected abstract fun onBlock(block: ShortArray)
}

class FlacPcmEncoder(sampleRate: Int, private val sink: (ByteArray) -> Unit) :
    BlockingPcmEncoder(FlacEncoder.DEFAULT_BLOCK_SIZE, sampleRate) {
    private val encoder = FlacEncoder(sampleRate)
    override fun onBlock(block: ShortArray) = sink(encoder.encodeBlock(block).toChunk())
}

class WavPcmEncoder(sampleRate: Int, private val sink: (ByteArray) -> Unit) :
    BlockingPcmEncoder(WAV_BLOCK_FRAMES, sampleRate) {
    override fun onBlock(block: ShortArray) = sink(Wav.pcmToBytes(block, 0, block.size))

    companion object {
        const val WAV_BLOCK_FRAMES = 2048
    }
}
