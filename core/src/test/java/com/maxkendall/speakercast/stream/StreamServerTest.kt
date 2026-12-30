package com.maxkendall.speakercast.stream

import com.maxkendall.speakercast.audio.FlacEncoder
import com.maxkendall.speakercast.audio.StreamFormat
import com.maxkendall.speakercast.audio.TestFlacDecoder
import com.maxkendall.speakercast.audio.newFramer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.math.sin

class StreamServerTest {
    private val loopback: InetAddress = InetAddress.getLoopbackAddress()
    private val sampleRate = 48000
    private lateinit var buffer: StreamBuffer
    private lateinit var server: StreamServer
    private val encoder = FlacEncoder(sampleRate)
    private val blocks = ArrayList<ShortArray>()

    @Before
    fun setUp() {
        buffer = StreamBuffer(16)
        server = StreamServer(
            buffer = buffer,
            format = StreamFormat.FLAC,
            framerFactory = { StreamFormat.FLAC.newFramer(sampleRate) },
            token = "tok123",
            prebufferChunks = 2,
        )
        server.start(loopback, preferredPort = 18090)
    }

    @After
    fun tearDown() {
        server.stop()
        buffer.close()
    }

    private fun produceBlock() {
        val index = blocks.size
        val pcm = ShortArray(4096 * 2) { i -> (8000 * sin((i / 2 + index * 4096) * 0.05) + (i % 2) * 100).toInt().toShort() }
        blocks.add(pcm)
        buffer.put(encoder.encodeBlock(pcm).toChunk())
    }

    private fun connect(request: String): Socket {
        val socket = Socket(loopback, server.port)
        socket.soTimeout = 5000
        socket.getOutputStream().write(request.toByteArray(Charsets.ISO_8859_1))
        socket.getOutputStream().flush()
        return socket
    }

    /** Reads the status line + headers; leaves the stream positioned at the body. */
    private fun readHead(input: InputStream): Pair<String, Map<String, String>> {
        val sb = StringBuilder()
        while (!sb.endsWith("\r\n\r\n")) {
            val b = input.read()
            check(b >= 0) { "EOF in head: $sb" }
            sb.append(b.toChar())
        }
        val lines = sb.toString().trim().split("\r\n")
        return lines[0] to lines.drop(1).associate {
            it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim()
        }
    }

    private fun readExactly(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = input.read(out, read, n - read)
            check(r >= 0) { "EOF after $read bytes" }
            read += r
        }
        return out
    }

    private fun frameSize(index: Int, frameNumber: Long): Int =
        StreamFormat.FLAC.newFramer(sampleRate).let { f ->
            // Frame size only depends on the frame-number length, identical for small numbers.
            check(frameNumber < 128)
            f.wrap(FlacEncoder(sampleRate).encodeBlock(blocks[index]).toChunk()).size
        }

    @Test
    fun getStreamsHeaderThenLiveFramesStartingWithPrebuffer() {
        repeat(5) { produceBlock() }
        connect("GET ${server.path} HTTP/1.1\r\nHost: x\r\nRange: bytes=0-\r\nIcy-MetaData: 1\r\n\r\n").use { socket ->
            val input = socket.getInputStream()
            val (status, headers) = readHead(input)
            assertEquals("HTTP/1.1 200 OK", status)
            assertEquals("audio/flac", headers["content-type"])
            assertEquals("close", headers["connection"])
            assertEquals("none", headers["accept-ranges"])
            assertEquals("Streaming", headers["transfermode.dlna.org"])
            assertTrue(headers["contentfeatures.dlna.org"]!!.startsWith("DLNA.ORG_OP=00"))
            assertTrue("no length on a live stream", "content-length" !in headers)
            assertTrue("no chunking", "transfer-encoding" !in headers)

            // Prebuffer = 2 chunks: the client starts with blocks 3 and 4, then gets live block 5.
            val body = ByteArrayOutputStream()
            body.write(readExactly(input, 42 + frameSize(3, 0) + frameSize(4, 1)))
            produceBlock()
            body.write(readExactly(input, frameSize(5, 2)))
            val decoded = TestFlacDecoder.decode(body.toByteArray())
            assertEquals(listOf(0L, 1L, 2L), decoded.frameNumbers)
            assertArrayEquals(blocks[3] + blocks[4] + blocks[5], decoded.pcm)
            assertEquals(1, server.stats.activeClients.get())
            assertTrue(server.stats.lastConnectAt > 0 && server.stats.lastWriteAt > 0)
            assertTrue(server.stats.bytesSent.get() > 0)
        }
    }

    @Test
    fun twoClientsEachGetAnIndependentWellFormedStream() {
        repeat(3) { produceBlock() }
        val a = connect("GET ${server.path} HTTP/1.1\r\n\r\n")
        val inA = a.getInputStream()
        readHead(inA)
        val bodyA = ByteArrayOutputStream()
        bodyA.write(readExactly(inA, 42 + frameSize(1, 0) + frameSize(2, 1)))
        produceBlock()
        bodyA.write(readExactly(inA, frameSize(3, 2)))

        // Second (re)connection, e.g. Sonos probing then reconnecting.
        val b = connect("GET ${server.path} HTTP/1.0\r\n\r\n")
        val inB = b.getInputStream()
        readHead(inB)
        val bodyB = readExactly(inB, 42 + frameSize(2, 0) + frameSize(3, 1))

        assertArrayEquals(blocks[1] + blocks[2] + blocks[3], TestFlacDecoder.decode(bodyA.toByteArray()).pcm)
        val decodedB = TestFlacDecoder.decode(bodyB)
        assertEquals(listOf(0L, 1L), decodedB.frameNumbers)
        assertArrayEquals(blocks[2] + blocks[3], decodedB.pcm)
        assertEquals(2, server.stats.totalConnections.get())
        a.close(); b.close()
    }

    @Test
    fun headReturnsHeadersOnlyAndCloses() {
        produceBlock()
        connect("HEAD ${server.path} HTTP/1.1\r\nHost: x\r\n\r\n").use { socket ->
            val input = socket.getInputStream()
            val (status, headers) = readHead(input)
            assertEquals("HTTP/1.1 200 OK", status)
            assertEquals("audio/flac", headers["content-type"])
            assertEquals(-1, input.read()) // no body, connection closed
        }
        assertEquals(0, server.stats.totalConnections.get())
    }

    @Test
    fun unknownPathIs404AndOtherMethodsAre405() {
        connect("GET /stream.flac HTTP/1.1\r\n\r\n").use { socket ->
            assertEquals("HTTP/1.1 404 Not Found", readHead(socket.getInputStream()).first)
        }
        connect("GET /wrongtoken/stream.flac HTTP/1.1\r\n\r\n").use { socket ->
            assertEquals("HTTP/1.1 404 Not Found", readHead(socket.getInputStream()).first)
        }
        connect("POST ${server.path} HTTP/1.1\r\nContent-Length: 0\r\n\r\n").use { socket ->
            val (status, headers) = readHead(socket.getInputStream())
            assertEquals("HTTP/1.1 405 Method Not Allowed", status)
            assertEquals("GET, HEAD", headers["allow"])
        }
    }

    @Test
    fun garbageRequestJustClosesTheConnection() {
        connect("\u0000\u0001garbage\r\n\r\n").use { socket ->
            assertEquals(-1, socket.getInputStream().read())
        }
        // Server still works afterwards.
        produceBlock()
        connect("HEAD ${server.path} HTTP/1.1\r\n\r\n").use { socket ->
            assertEquals("HTTP/1.1 200 OK", readHead(socket.getInputStream()).first)
        }
    }

    @Test
    fun clientDisconnectIsNoticedAndCounted() {
        produceBlock()
        val socket = connect("GET ${server.path} HTTP/1.1\r\n\r\n")
        readHead(socket.getInputStream())
        waitFor { server.stats.activeClients.get() == 1 }
        socket.close()
        // Keep producing so the writer hits the closed socket.
        waitFor {
            produceBlock()
            server.stats.activeClients.get() == 0
        }
    }

    @Test
    fun stopDisconnectsClientsAndFreesThePort() {
        produceBlock()
        val socket = connect("GET ${server.path} HTTP/1.1\r\n\r\n")
        val input = socket.getInputStream()
        readHead(input)
        val port = server.port
        server.stop()
        // Drain until EOF / reset.
        try {
            val sink = ByteArray(65536)
            while (input.read(sink) >= 0) Unit
        } catch (_: java.io.IOException) {
        }
        socket.close()
        waitFor {
            try {
                ServerSocket().use { it.reuseAddress = true; it.bind(java.net.InetSocketAddress(loopback, port)) }
                true
            } catch (_: java.io.IOException) {
                false
            }
        }
    }

    @Test
    fun fallsBackToAnotherPortWhenPreferredIsTaken() {
        val other = StreamServer(buffer, StreamFormat.AAC, { StreamFormat.AAC.newFramer(sampleRate) }, "t2", 0)
        try {
            val port = other.start(loopback, preferredPort = server.port)
            assertTrue(port != server.port && port > 0)
            assertEquals("/t2/stream.aac", other.path)
            buffer.put(byteArrayOf(1, 2, 3))
            Socket(loopback, port).use { socket ->
                socket.soTimeout = 5000
                socket.getOutputStream().write("GET /t2/stream.aac HTTP/1.1\r\n\r\n".toByteArray())
                val input = socket.getInputStream()
                val (status, headers) = readHead(input)
                assertEquals("HTTP/1.1 200 OK", status)
                assertEquals("audio/aac", headers["content-type"])
                assertEquals("Speakercast", headers["icy-name"])
                buffer.put(byteArrayOf(9, 8, 7))
                assertArrayEquals(byteArrayOf(9, 8, 7), readExactly(input, 3)) // prebuffer 0 => live edge only
            }
        } finally {
            other.stop()
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("condition not met in time")
    }
}
