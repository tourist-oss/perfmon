package com.perfmon.core.net

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * One HTTP port that serves the dashboard, a WebSocket stream and a plain-text stream.
 *
 * A browser cannot open a raw TCP socket, so the pretty dashboard needs a real WebSocket. Rather
 * than run two servers on two ports, everything lives on 8787:
 *
 * - `GET /`        the dashboard page itself
 * - `GET /ws`      WebSocket, one JSON frame per sample
 * - `GET /stream`  newline-delimited JSON, `curl -N http://ip:8787/stream`
 *
 * Frames are pushed into a bounded per-client queue drained by its own thread: a stalled viewer
 * must never block the sampler or the other viewers.
 */
class DashboardServer(
    private val port: Int,
    private val page: () -> String,
    private val greeting: () -> String,
    private val onClientCountChanged: (Int) -> Unit = {},
) {

    private interface Sink {
        fun send(line: String)
        fun close()
    }

    private val sinks = CopyOnWriteArrayList<Sink>()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    val clientCount: Int get() = sinks.size

    fun start(): Boolean {
        if (running) return true
        return runCatching {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(port))
            serverSocket = socket
            running = true
            thread(isDaemon = true, name = "perfmon-http") { acceptLoop(socket) }
            true
        }.getOrDefault(false)
    }

    fun broadcast(line: String) {
        if (sinks.isEmpty()) return
        val dead = mutableListOf<Sink>()
        for (sink in sinks) {
            runCatching { sink.send(line) }.onFailure { dead.add(sink) }
        }
        if (dead.isNotEmpty()) {
            dead.forEach { sinks.remove(it); runCatching { it.close() } }
            onClientCountChanged(sinks.size)
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        sinks.forEach { runCatching { it.close() } }
        sinks.clear()
        onClientCountChanged(0)
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            thread(isDaemon = true, name = "perfmon-conn") {
                runCatching { serve(socket) }.onFailure { runCatching { socket.close() } }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.tcpNoDelay = true
        val input = BufferedInputStream(socket.getInputStream())
        val output = BufferedOutputStream(socket.getOutputStream())

        val requestLine = readLine(input) ?: return socket.close()
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }

        val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?') ?: "/"

        when {
            path == "/ws" && headers["upgrade"]?.lowercase() == "websocket" ->
                serveWebSocket(socket, input, output, headers)

            path == "/stream" -> serveStream(socket, output)

            path == "/" || path == "/index.html" -> {
                val body = page().toByteArray(Charsets.UTF_8)
                val head = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: text/html; charset=utf-8\r\n")
                    append("Content-Length: ${body.size}\r\n")
                    append("Cache-Control: no-store\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.US_ASCII)
                output.write(head)
                output.write(body)
                output.flush()
                socket.close()
            }

            else -> {
                val body = "not found".toByteArray()
                val head = ("HTTP/1.1 404 Not Found\r\nContent-Type: text/plain\r\n" +
                    "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray()
                output.write(head)
                output.write(body)
                output.flush()
                socket.close()
            }
        }
    }

    private fun serveWebSocket(
        socket: Socket,
        input: BufferedInputStream,
        output: BufferedOutputStream,
        headers: Map<String, String>,
    ) {
        val key = headers["sec-websocket-key"] ?: return socket.close()
        val accept = Base64.getEncoder()
            .encodeToString(MessageDigest.getInstance("SHA-1").digest((key + WS_GUID).toByteArray()))
        val response = buildString {
            append("HTTP/1.1 101 Switching Protocols\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Accept: $accept\r\n\r\n")
        }
        output.write(response.toByteArray(Charsets.US_ASCII))
        output.flush()

        val queue = ArrayBlockingQueue<String>(QUEUE_DEPTH)
        // Drop the oldest sample instead of growing without bound when the viewer is slow.
        val reader = thread(isDaemon = true, name = "perfmon-ws-out") {
            try {
                output.write(encodeTextFrame(greeting()))
                output.flush()
                while (true) {
                    val line = queue.take()
                    output.write(encodeTextFrame(line))
                    output.flush()
                }
            } catch (_: Throwable) {
                runCatching { socket.close() }
            }
        }

        val sink = object : Sink {
            override fun send(line: String) {
                if (!queue.offer(line)) {
                    queue.poll()
                    queue.offer(line)
                }
            }

            override fun close() {
                runCatching { socket.close() }
            }
        }
        sinks.add(sink)
        onClientCountChanged(sinks.size)

        // Drain whatever the client sends (close / ping frames) so the receive buffer cannot fill.
        try {
            val scratch = ByteArray(512)
            while (input.read(scratch) >= 0) Unit
        } catch (_: Throwable) {
            // expected when the viewer goes away
        } finally {
            sinks.remove(sink)
            onClientCountChanged(sinks.size)
            reader.interrupt()
            runCatching { socket.close() }
        }
    }

    private fun serveStream(socket: Socket, output: BufferedOutputStream) {
        val head = ("HTTP/1.1 200 OK\r\nContent-Type: application/x-ndjson; charset=utf-8\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
        output.write(head)
        output.write((greeting() + "\n").toByteArray())
        output.flush()

        val sink = object : Sink {
            override fun send(line: String) {
                output.write((line + "\n").toByteArray())
                output.flush()
            }

            override fun close() = runCatching { socket.close() }.let {}
        }
        sinks.add(sink)
        onClientCountChanged(sinks.size)
        try {
            while (running && !socket.isClosed) {
                Thread.sleep(1_000)
                // A write in broadcast() is what actually detects a gone client.
            }
        } catch (_: InterruptedException) {
        } finally {
            sinks.remove(sink)
            onClientCountChanged(sinks.size)
        }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buffer.size() == 0) null else buffer.toString()
            if (b == '\n'.code) return buffer.toString().trimEnd('\r')
            buffer.write(b)
            if (buffer.size() > MAX_HEADER_BYTES) return null
        }
    }

    private fun encodeTextFrame(text: String): ByteArray {
        val payload = text.toByteArray(Charsets.UTF_8)
        val length = payload.size
        val header = when {
            length < 126 -> byteArrayOf(0x81.toByte(), length.toByte())
            length <= 0xFFFF -> byteArrayOf(0x81.toByte(), 126.toByte(), (length shr 8).toByte(), length.toByte())
            else -> ByteArray(10).also { out ->
                out[0] = 0x81.toByte()
                out[1] = 127.toByte()
                for (i in 0 until 8) {
                    out[2 + i] = ((length.toLong() shr (56 - 8 * i)) and 0xFF).toByte()
                }
            }
        }
        return header + payload
    }

    companion object {
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private const val QUEUE_DEPTH = 240
        private const val MAX_HEADER_BYTES = 8 * 1024
    }
}
