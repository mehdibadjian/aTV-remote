package com.atvremote.core.airplay

import com.atvremote.core.protocol.crypto.HapCrypto
import com.atvremote.core.protocol.crypto.toHex
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

interface MediaContentSource {
    val displayName: String
    val mimeType: String
    val contentLength: Long
    fun openStream(offset: Long = 0L): InputStream
}

class ByteArrayMediaSource(
    override val displayName: String,
    override val mimeType: String,
    private val bytes: ByteArray,
) : MediaContentSource {
    override val contentLength: Long
        get() = bytes.size.toLong()

    override fun openStream(offset: Long): InputStream {
        require(offset in 0L..bytes.size.toLong()) {
            "Offset $offset out of bounds for length ${bytes.size}"
        }
        val start = offset.toInt()
        return ByteArrayInputStream(bytes, start, bytes.size - start)
    }
}

class LocalMediaHttpServer(
    private val bindAddress: String = "0.0.0.0",
    private val port: Int = 0,
) : Closeable {
    private val lock = Any()
    private val running = AtomicBoolean(false)
    private val sources = ConcurrentHashMap<String, MediaContentSource>()
    private val activeSockets = CopyOnWriteArrayList<Socket>()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    private val workerPool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "LocalMediaHttpServer-worker").apply { isDaemon = true }
    }

    fun start(): Int = synchronized(lock) {
        serverSocket?.let { existing ->
            if (!existing.isClosed) return@synchronized existing.localPort
        }
        val sock = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bindAddress, port))
        }
        serverSocket = sock
        running.set(true)
        acceptThread = thread(start = true, isDaemon = true, name = "LocalMediaHttpServer-accept") {
            while (running.get() && !sock.isClosed) {
                val client = try {
                    sock.accept()
                } catch (_: Exception) {
                    break
                }
                activeSockets.add(client)
                workerPool.execute { handleClient(client) }
            }
        }
        sock.localPort
    }

    fun register(source: MediaContentSource): String {
        val token = HapCrypto.randomBytes(16).toHex()
        sources[token] = source
        return token
    }

    fun buildUrl(hostIp: String, token: String): String {
        val boundPort = start()
        val rawName = sources[token]?.displayName ?: "media"
        val urlSafeName = URLEncoder.encode(rawName, Charsets.UTF_8.name()).replace("+", "%20")
        return "http://$hostIp:$boundPort/media/$token/$urlSafeName"
    }

    fun unregister(token: String) {
        sources.remove(token)
    }

    fun clear() {
        sources.clear()
    }

    override fun close() {
        synchronized(lock) {
            running.set(false)
            try {
                serverSocket?.close()
            } catch (_: Exception) {
            }
            serverSocket = null
        }
        activeSockets.forEach {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        activeSockets.clear()
        acceptThread?.join(1000)
        acceptThread = null
        workerPool.shutdownNow()
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 15_000
            socket.tcpNoDelay = true
            val inp = BufferedInputStream(socket.getInputStream())
            val out = BufferedOutputStream(socket.getOutputStream())

            val requestLine = readAsciiLine(inp) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeSimpleResponse(out, 400, "Bad Request")
                return
            }
            val method = parts[0].uppercase()
            val target = parts[1].substringBefore('?')

            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(inp) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
            }

            if (method != "GET" && method != "HEAD") {
                writeSimpleResponse(
                    out,
                    statusCode = 405,
                    reason = "Method Not Allowed",
                    extraHeaders = mapOf("Allow" to "GET, HEAD"),
                )
                return
            }

            val token = extractToken(target)
            val source = token?.let { sources[it] }
            if (source == null) {
                writeSimpleResponse(out, 404, "Not Found")
                return
            }

            val total = source.contentLength
            val rangeHeader = headers["range"]
            if (rangeHeader == null) {
                writeHeaders(
                    out,
                    statusCode = 200,
                    reason = "OK",
                    headers = mapOf(
                        "Content-Type" to source.mimeType,
                        "Content-Length" to total.toString(),
                        "Accept-Ranges" to "bytes",
                        "Connection" to "close",
                    ),
                )
                if (method == "GET" && total > 0L) {
                    source.openStream(0L).use { stream ->
                        copyExactly(stream, out, total)
                    }
                }
                out.flush()
                return
            }

            val range = parseSingleRange(rangeHeader, total)
            if (range == null) {
                writeSimpleResponse(
                    out,
                    statusCode = 416,
                    reason = "Range Not Satisfiable",
                    extraHeaders = mapOf(
                        "Content-Range" to "bytes */$total",
                        "Accept-Ranges" to "bytes",
                    ),
                )
                return
            }

            val (start, end) = range
            val length = end - start + 1L
            writeHeaders(
                out,
                statusCode = 206,
                reason = "Partial Content",
                headers = mapOf(
                    "Content-Type" to source.mimeType,
                    "Content-Range" to "bytes $start-$end/$total",
                    "Content-Length" to length.toString(),
                    "Accept-Ranges" to "bytes",
                    "Connection" to "close",
                ),
            )
            if (method == "GET" && length > 0L) {
                source.openStream(start).use { stream ->
                    copyExactly(stream, out, length)
                }
            }
            out.flush()
        } catch (_: Exception) {
        } finally {
            activeSockets.remove(socket)
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun extractToken(path: String): String? {
        if (!path.startsWith("/media/")) return null
        val rest = path.removePrefix("/media/")
        val slash = rest.indexOf('/')
        val token = if (slash >= 0) rest.substring(0, slash) else rest
        return token.takeIf { it.isNotEmpty() }
    }

    private fun parseSingleRange(headerValue: String, totalLength: Long): Pair<Long, Long>? {
        if (totalLength <= 0L) return null
        val trimmed = headerValue.trim()
        if (!trimmed.startsWith("bytes=", ignoreCase = true)) return null
        val spec = trimmed.substring(6).trim()
        if (spec.isEmpty() || spec.contains(',')) return null
        val dashIdx = spec.indexOf('-')
        if (dashIdx < 0) return null

        val startPart = spec.substring(0, dashIdx).trim()
        val endPart = spec.substring(dashIdx + 1).trim()

        return if (startPart.isEmpty()) {
            // Suffix range: bytes=-N
            val suffix = endPart.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            val start = maxOf(0L, totalLength - suffix)
            val end = totalLength - 1L
            start to end
        } else {
            val start = startPart.toLongOrNull() ?: return null
            if (start < 0L || start >= totalLength) return null
            val end = if (endPart.isEmpty()) {
                totalLength - 1L
            } else {
                val parsedEnd = endPart.toLongOrNull() ?: return null
                if (parsedEnd < start) return null
                minOf(parsedEnd, totalLength - 1L)
            }
            start to end
        }
    }

    private fun writeSimpleResponse(
        out: OutputStream,
        statusCode: Int,
        reason: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val headers = LinkedHashMap<String, String>(extraHeaders)
        headers.putIfAbsent("Content-Length", "0")
        headers.putIfAbsent("Connection", "close")
        writeHeaders(out, statusCode, reason, headers)
        out.flush()
    }

    private fun writeHeaders(
        out: OutputStream,
        statusCode: Int,
        reason: String,
        headers: Map<String, String>,
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
        for ((k, v) in headers) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
    }

    private fun readAsciiLine(inp: InputStream): String? {
        val sb = StringBuilder()
        var sawAny = false
        while (true) {
            val b = inp.read()
            if (b < 0) {
                return if (sawAny) sb.toString() else null
            }
            sawAny = true
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') {
                    sb.setLength(sb.length - 1)
                }
                return sb.toString()
            }
            sb.append(b.toChar())
        }
    }

    private fun copyExactly(inp: InputStream, out: OutputStream, length: Long) {
        val buffer = ByteArray(16 * 1024)
        var remaining = length
        while (remaining > 0L) {
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val n = inp.read(buffer, 0, toRead)
            if (n < 0) break
            out.write(buffer, 0, n)
            remaining -= n.toLong()
        }
    }
}
