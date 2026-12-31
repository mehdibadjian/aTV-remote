package com.atvremote.core.airplay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Reverse HAP-encrypted TCP channel used by AirPlay 2 receivers to deliver
 * playbackState updates, notifications, and playbackInfo responses.
 */
class AirPlayEventChannel : Closeable {
    private val closed = AtomicBoolean(false)
    private val onClosedFired = AtomicBoolean(false)
    private val writeLock = Any()

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var output: OutputStream? = null

    @Volatile
    private var cipher: HapControlCipher? = null

    @Volatile
    private var readerThread: Thread? = null

    private var readBuffer = ByteArray(4096)
    private var bufPos = 0
    private var bufLimit = 0

    val isClosed: Boolean
        get() = closed.get() || socket?.let { it.isClosed || !it.isConnected } != false

    suspend fun connect(
        host: String,
        port: Int,
        sharedSecret: ByteArray,
        onEvent: (Map<String, Any?>) -> Unit,
        onClosed: () -> Unit,
    ) {
        val retryDelaysMs = longArrayOf(0L, 250L, 500L, 750L, 1_000L)
        var lastError: Exception? = null
        var connectedSocket: Socket? = null

        for (delayMs in retryDelaysMs) {
            if (delayMs > 0L) delay(delayMs)
            try {
                connectedSocket = withContext(Dispatchers.IO) {
                    Socket().apply {
                        tcpNoDelay = true
                        soTimeout = 0
                        connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                    }
                }
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }

        val sock = connectedSocket
            ?: throw AirPlayException.ConnectionFailed(
                "Failed to connect AirPlay event channel to $host:$port: ${lastError?.message}",
                lastError,
            )

        closed.set(false)
        onClosedFired.set(false)
        bufPos = 0
        bufLimit = 0
        socket = sock
        output = sock.getOutputStream()
        cipher = HapControlCipher.fromEventsSharedSecret(sharedSecret, isServer = false)

        val inp = sock.getInputStream()
        val activeCipher = cipher!!
        readerThread = thread(start = true, isDaemon = true, name = "AirPlayEventChannel") {
            try {
                while (!closed.get() && !sock.isClosed) {
                    val req = readRequest(inp, activeCipher) ?: break
                    writeAck(activeCipher, req.protocol, req.headers)
                    val decoded = runCatching {
                        AirPlayPlistCodec.decodeEventPayload(req.body)
                    }.getOrNull()
                    if (decoded != null) {
                        runCatching { onEvent(decoded) }
                    }
                }
            } catch (_: Exception) {
                // Socket closed, EOF, or decrypt error tears down the event channel.
            } finally {
                closed.set(true)
                try {
                    sock.close()
                } catch (_: Exception) {
                }
                if (onClosedFired.compareAndSet(false, true)) {
                    runCatching { onClosed() }
                }
            }
        }
    }

    override fun close() {
        val wasClosed = closed.getAndSet(true)
        val sock = socket
        socket = null
        output = null
        cipher = null
        val threadToJoin = readerThread
        readerThread = null
        if (sock != null) {
            try {
                sock.close()
            } catch (_: Exception) {
            }
        }
        if (!wasClosed && threadToJoin != null && threadToJoin !== Thread.currentThread()) {
            threadToJoin.join(500)
        }
    }

    private fun writeAck(
        activeCipher: HapControlCipher,
        protocol: String,
        requestHeaders: Map<String, String>,
    ) {
        val sb = StringBuilder()
        sb.append(protocol).append(" 200 OK\r\n")
        sb.append("Content-Length: 0\r\n")
        sb.append("Audio-Latency: 0\r\n")
        headerIgnoreCase(requestHeaders, "Server")?.let { server ->
            sb.append("Server: ").append(server).append("\r\n")
        }
        headerIgnoreCase(requestHeaders, "CSeq")?.let { cseq ->
            sb.append("CSeq: ").append(cseq).append("\r\n")
        }
        sb.append("\r\n")
        val raw = sb.toString().toByteArray(Charsets.US_ASCII)
        synchronized(writeLock) {
            val out = output ?: return
            val encrypted = activeCipher.encrypt(raw)
            out.write(encrypted)
            out.flush()
        }
    }

    private data class EventRequest(
        val method: String,
        val uri: String,
        val protocol: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    private fun readRequest(inp: InputStream, activeCipher: HapControlCipher): EventRequest? {
        val requestLine = readLineCrlf(inp, activeCipher) ?: return null
        val parts = requestLine.split(' ', limit = 3)
        if (parts.size < 3) {
            throw IOException("Malformed event channel request line: '$requestLine'")
        }
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLineCrlf(inp, activeCipher)
                ?: throw EOFException("Unexpected EOF while reading event headers")
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim()] = line.substring(colon + 1).trim()
            }
        }
        val contentLength = headerIgnoreCase(headers, "Content-Length")?.trim()?.toIntOrNull() ?: 0
        if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
            throw IOException("Invalid event Content-Length: $contentLength")
        }
        val body = if (contentLength > 0) {
            readExactBytes(inp, activeCipher, contentLength)
        } else {
            ByteArray(0)
        }
        return EventRequest(
            method = parts[0],
            uri = parts[1],
            protocol = parts[2],
            headers = headers,
            body = body,
        )
    }

    private fun readLineCrlf(inp: InputStream, activeCipher: HapControlCipher): String? {
        val lineBuf = ByteArrayOutputStream()
        var sawAny = false
        while (true) {
            val b = readBufferedByte(inp, activeCipher)
            if (b < 0) return if (sawAny) lineBuf.toString(Charsets.US_ASCII) else null
            sawAny = true
            if (b == '\n'.code) {
                val bytes = lineBuf.toByteArray()
                val len = if (bytes.isNotEmpty() && bytes[bytes.size - 1] == '\r'.code.toByte()) {
                    bytes.size - 1
                } else {
                    bytes.size
                }
                return String(bytes, 0, len, Charsets.US_ASCII)
            }
            lineBuf.write(b)
        }
    }

    private fun readExactBytes(
        inp: InputStream,
        activeCipher: HapControlCipher,
        count: Int,
    ): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            if (bufPos >= bufLimit && !fillBuffer(inp, activeCipher)) {
                throw EOFException("Unexpected EOF while reading event body: expected $count, got $offset")
            }
            val toCopy = minOf(bufLimit - bufPos, count - offset)
            System.arraycopy(readBuffer, bufPos, out, offset, toCopy)
            bufPos += toCopy
            offset += toCopy
        }
        return out
    }

    private fun readBufferedByte(inp: InputStream, activeCipher: HapControlCipher): Int {
        if (bufPos >= bufLimit && !fillBuffer(inp, activeCipher)) {
            return -1
        }
        return readBuffer[bufPos++].toInt() and 0xFF
    }

    private fun fillBuffer(inp: InputStream, activeCipher: HapControlCipher): Boolean {
        bufPos = 0
        bufLimit = 0
        val blockOut = ByteArrayOutputStream()
        while (true) {
            val ok = activeCipher.decryptStream(inp, blockOut)
            if (!ok) return false
            if (blockOut.size() > 0) {
                val decrypted = blockOut.toByteArray()
                if (decrypted.size > readBuffer.size) {
                    readBuffer = decrypted
                } else {
                    System.arraycopy(decrypted, 0, readBuffer, 0, decrypted.size)
                }
                bufLimit = decrypted.size
                return true
            }
        }
    }

    private fun headerIgnoreCase(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val MAX_BODY_BYTES = 8 * 1024 * 1024
    }
}
