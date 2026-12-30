package com.maxkendall.speakercast.stream

import com.maxkendall.speakercast.audio.ClientFramer
import com.maxkendall.speakercast.audio.StreamFormat
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Counters the cast session uses to judge the health of the stream. All times are [nowMs] values. */
class StreamStats {
    val activeClients = AtomicInteger(0)
    val totalConnections = AtomicInteger(0)
    val bytesSent = AtomicLong(0)

    /** Last time a client connected and asked for the stream (0 = never). */
    @Volatile var lastConnectAt = 0L

    /** Last time audio bytes were successfully written to any client (0 = never). */
    @Volatile var lastWriteAt = 0L

    /** Last time a client was too slow (dropped chunks or a blocked socket) (0 = never). */
    @Volatile var lastStallAt = 0L

    companion object {
        fun nowMs(): Long = System.nanoTime() / 1_000_000
    }
}

/**
 * Minimal HTTP/1.1 server that serves one endless audio stream.
 *
 * It answers GET (stream), HEAD (headers only) and rejects everything else. The body has no
 * Content-Length and is delimited by connection close, exactly like an Icecast/Shoutcast
 * radio station - the kind of server Sonos players are most used to talking to.
 * Range headers are accepted but ignored (a live stream has no past to seek into).
 */
class StreamServer(
    private val buffer: StreamBuffer,
    private val format: StreamFormat,
    private val framerFactory: () -> ClientFramer,
    /** Random path component so that other devices on the LAN cannot guess the stream URL. */
    private val token: String,
    /** How many chunks behind the live edge a new client starts. */
    private val prebufferChunks: Int,
    val stats: StreamStats = StreamStats(),
    private val log: (String) -> Unit = {},
) {
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    @Volatile private var running = false
    private val clients = ConcurrentHashMap<Socket, ClientState>()

    private class ClientState {
        @Volatile var writeStartedAt = 0L
    }

    val path: String get() = "/$token/stream.${format.extension}"

    val port: Int get() = serverSocket?.localPort ?: -1

    /** Binds to [address], trying [preferredPort] and the next few ports, then any free port. */
    @Synchronized
    fun start(address: InetAddress, preferredPort: Int = DEFAULT_PORT): Int {
        check(serverSocket == null) { "already started" }
        val candidates = (preferredPort until preferredPort + PORT_ATTEMPTS).toList() + 0
        var socket: ServerSocket? = null
        var lastError: IOException? = null
        for (candidate in candidates) {
            try {
                socket = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(address, candidate), 8)
                }
                break
            } catch (e: IOException) {
                lastError = e
            }
        }
        if (socket == null) throw lastError ?: IOException("Could not bind stream server")
        socket.soTimeout = ACCEPT_TICK_MS
        serverSocket = socket
        running = true
        acceptThread = Thread({ acceptLoop(socket) }, "speakercast-http-accept").apply {
            isDaemon = true
            start()
        }
        log("HTTP server listening on ${address.hostAddress}:${socket.localPort}$path")
        return socket.localPort
    }

    @Synchronized
    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        serverSocket = null
        for (socket in clients.keys) closeQuietly(socket)
        acceptThread?.interrupt()
        acceptThread = null
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running) {
            try {
                val socket = server.accept()
                if (clients.size >= MAX_CLIENTS) {
                    closeQuietly(socket)
                    continue
                }
                val state = ClientState()
                clients[socket] = state
                Thread({ handleClient(socket, state) }, "speakercast-http-client").apply {
                    isDaemon = true
                    start()
                }
            } catch (_: SocketTimeoutException) {
                reapBlockedClients()
            } catch (e: IOException) {
                if (running) log("HTTP accept failed: $e")
                break
            }
        }
    }

    /** Java sockets have no write timeout; close clients whose write has been stuck too long. */
    private fun reapBlockedClients() {
        val now = StreamStats.nowMs()
        for ((socket, state) in clients) {
            val started = state.writeStartedAt
            if (started != 0L && now - started > WRITE_TIMEOUT_MS) {
                log("HTTP client ${socket.inetAddress?.hostAddress} stalled; closing")
                stats.lastStallAt = now
                closeQuietly(socket)
            }
        }
    }

    private fun handleClient(socket: Socket, state: ClientState) {
        val peer = socket.inetAddress?.hostAddress ?: "?"
        var streaming = false
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.soTimeout = REQUEST_TIMEOUT_MS
            val request = HttpRequest.read(socket.getInputStream()) ?: return
            val out = socket.getOutputStream()
            log(
                "HTTP $peer: ${request.method} ${request.path} ${request.version}" +
                    (request.headers["range"]?.let { " range=$it" } ?: "") +
                    (request.headers["user-agent"]?.let { " ua=$it" } ?: "")
            )
            if (request.path != path) {
                writeSimple(out, "404 Not Found")
                return
            }
            when (request.method) {
                "HEAD" -> out.write(streamHeaders().toByteArray(Charsets.ISO_8859_1))
                "GET" -> {
                    streaming = true
                    stats.activeClients.incrementAndGet()
                    stats.totalConnections.incrementAndGet()
                    stats.lastConnectAt = StreamStats.nowMs()
                    stream(out, state)
                }
                else -> writeSimple(out, "405 Method Not Allowed", "Allow: GET, HEAD\r\n")
            }
            out.flush()
        } catch (e: IOException) {
            if (running) log("HTTP $peer: connection ended (${e.message ?: e.javaClass.simpleName})")
        } catch (e: RuntimeException) {
            log("HTTP $peer: error $e")
        } finally {
            if (streaming) stats.activeClients.decrementAndGet()
            clients.remove(socket)
            closeQuietly(socket)
        }
    }

    private fun stream(out: OutputStream, state: ClientState) {
        val framer = framerFactory()
        // Fix the starting point before answering, so the stream begins at connect time.
        var cursor = buffer.startCursor(prebufferChunks)
        timedWrite(out, state, streamHeaders().toByteArray(Charsets.ISO_8859_1) + framer.prologue)
        while (running) {
            when (val result = buffer.read(cursor, READ_TICK_MS)) {
                is StreamBuffer.ReadResult.Data -> {
                    if (result.skipped > 0) {
                        stats.lastStallAt = StreamStats.nowMs()
                        log("HTTP client too slow: dropped ${result.skipped} chunks")
                    }
                    cursor = result.nextCursor
                    val bytes = framer.wrap(result.chunk)
                    timedWrite(out, state, bytes)
                    stats.bytesSent.addAndGet(bytes.size.toLong())
                    stats.lastWriteAt = StreamStats.nowMs()
                }
                StreamBuffer.ReadResult.Timeout -> Unit
                StreamBuffer.ReadResult.Closed -> return
            }
        }
    }

    private fun timedWrite(out: OutputStream, state: ClientState, bytes: ByteArray) {
        state.writeStartedAt = StreamStats.nowMs()
        try {
            out.write(bytes)
        } finally {
            state.writeStartedAt = 0L
        }
    }

    private fun streamHeaders(): String = buildString {
        append("HTTP/1.1 200 OK\r\n")
        append("Content-Type: ${format.mimeType}\r\n")
        append("Connection: close\r\n")
        append("Cache-Control: no-cache, no-store\r\n")
        append("Pragma: no-cache\r\n")
        append("Accept-Ranges: none\r\n")
        append("Server: Speakercast/1.0\r\n")
        append("transferMode.dlna.org: Streaming\r\n")
        append("contentFeatures.dlna.org: $DLNA_FEATURES\r\n")
        if (format.radioScheme) append("icy-name: Speakercast\r\n")
        append("\r\n")
    }

    private fun writeSimple(out: OutputStream, status: String, extraHeaders: String = "") {
        out.write(
            "HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n$extraHeaders\r\n"
                .toByteArray(Charsets.ISO_8859_1)
        )
    }

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    companion object {
        const val DEFAULT_PORT = 8090
        const val PORT_ATTEMPTS = 10
        const val MAX_CLIENTS = 8
        const val DLNA_FEATURES = "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        private const val ACCEPT_TICK_MS = 1000
        private const val READ_TICK_MS = 1000L
        private const val REQUEST_TIMEOUT_MS = 5000
        private const val WRITE_TIMEOUT_MS = 8000L
    }
}
