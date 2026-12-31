package com.atvremote.core.airplay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.InvalidCipherTextException
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

data class AirPlayHttpResponse(
    val statusCode: Int,
    val reason: String,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    override fun equals(other: Any?): Boolean =
        this === other || (
            other is AirPlayHttpResponse &&
                statusCode == other.statusCode &&
                reason == other.reason &&
                headers == other.headers &&
                body.contentEquals(other.body)
            )

    override fun hashCode(): Int {
        var result = statusCode
        result = 31 * result + reason.hashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + body.contentHashCode()
        return result
    }
}

class AirPlayHttpConnection : Closeable {
    private val requestMutex = Mutex()

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var input: InputStream? = null

    @Volatile
    private var output: OutputStream? = null

    @Volatile
    private var cipher: HapControlCipher? = null

    @Volatile
    private var remoteHost: String = ""

    @Volatile
    private var remotePort: Int = 7000

    private var readBuffer = ByteArray(4096)
    private var bufPos = 0
    private var bufLimit = 0

    val isClosed: Boolean
        get() = socket?.let { it.isClosed || !it.isConnected } ?: true

    val localHostAddress: String?
        get() = socket?.localAddress?.hostAddress

    val localInetAddress: InetAddress?
        get() = socket?.localAddress

    suspend fun connect(
        host: String,
        port: Int,
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 15_000,
    ) = withContext(Dispatchers.IO) {
        try {
            closeInternal()
            val sock = Socket()
            sock.tcpNoDelay = true
            sock.soTimeout = readTimeoutMs
            sock.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket = sock
            input = sock.getInputStream()
            output = sock.getOutputStream()
            remoteHost = host
            remotePort = port
            bufPos = 0
            bufLimit = 0
        } catch (e: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { closeInternal() }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable + Dispatchers.IO) { closeInternal() }
            throw AirPlayException.ConnectionFailed("Failed to connect to $host:$port: ${e.message}", e)
        }
    }

    fun enableEncryption(cipher: HapControlCipher) {
        this.cipher = cipher
    }

    suspend fun request(
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray = ByteArray(0),
        protocol: String = "HTTP/1.1",
    ): AirPlayHttpResponse = requestMutex.withLock {
        executeRequest(method, path, headers, body, protocol)
    }

    suspend fun tryRequest(
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray = ByteArray(0),
        protocol: String = "HTTP/1.1",
    ): AirPlayHttpResponse? {
        if (!requestMutex.tryLock()) return null
        return try {
            executeRequest(method, path, headers, body, protocol)
        } finally {
            requestMutex.unlock()
        }
    }

    private suspend fun executeRequest(
        method: String,
        path: String,
        headers: Map<String, String>,
        body: ByteArray,
        protocol: String,
    ): AirPlayHttpResponse = withContext(Dispatchers.IO) {
        val out = output ?: throw AirPlayException.ConnectionFailed("AirPlay HTTP connection is not open")
        val inp = input ?: throw AirPlayException.ConnectionFailed("AirPlay HTTP connection is not open")

        try {
            val rawRequest = buildRequestBytes(method, path, headers, body, protocol)
            val activeCipher = cipher
            val wireBytes = activeCipher?.encrypt(rawRequest) ?: rawRequest
            out.write(wireBytes)
            out.flush()

            readResponse(inp, method)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AirPlayException) {
            throw e
        } catch (e: InvalidCipherTextException) {
            throw AirPlayException.ProtocolError("HAP control decryption failed: ${e.message}", e)
        } catch (e: IOException) {
            throw AirPlayException.ConnectionFailed("AirPlay HTTP I/O error: ${e.message}", e)
        } catch (e: Exception) {
            throw AirPlayException.ProtocolError("AirPlay HTTP protocol error: ${e.message}", e)
        }
    }

    suspend fun closeAsync() {
        withContext(NonCancellable + Dispatchers.IO) {
            closeInternal()
        }
    }

    override fun close() {
        closeInternal()
    }

    private fun closeInternal() {
        val sock = socket
        socket = null
        input = null
        output = null
        cipher = null
        bufPos = 0
        bufLimit = 0
        if (sock != null) {
            try {
                sock.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun buildRequestBytes(
        method: String,
        path: String,
        headers: Map<String, String>,
        body: ByteArray,
        protocol: String,
    ): ByteArray {
        val headerBuf = ByteArrayOutputStream()
        val sb = StringBuilder()
        sb.append(method).append(' ').append(path).append(' ').append(protocol).append("\r\n")

        val hasHost = headers.keys.any { it.equals("Host", ignoreCase = true) }
        val hasContentLength = headers.keys.any { it.equals("Content-Length", ignoreCase = true) }

        if (!hasHost && remoteHost.isNotEmpty() && protocol.startsWith("HTTP/", ignoreCase = true)) {
            sb.append("Host: ").append(remoteHost).append(':').append(remotePort).append("\r\n")
        }
        for ((k, v) in headers) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        if (!hasContentLength && (body.isNotEmpty() || method.equals("POST", ignoreCase = true) || method.equals("PUT", ignoreCase = true))) {
            sb.append("Content-Length: ").append(body.size).append("\r\n")
        }
        sb.append("\r\n")
        headerBuf.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) {
            headerBuf.write(body)
        }
        return headerBuf.toByteArray()
    }

    private fun readResponse(inp: InputStream, requestMethod: String): AirPlayHttpResponse {
        val statusLine = readLineCrlf(inp)
            ?: throw AirPlayException.ConnectionFailed("Connection closed before HTTP status line")
        val parts = statusLine.split(' ', limit = 3)
        if (parts.size < 2) {
            throw AirPlayException.ProtocolError("Malformed HTTP status line: '$statusLine'")
        }
        val statusCode = parts[1].toIntOrNull()
            ?: throw AirPlayException.ProtocolError("Invalid HTTP status code in '$statusLine'")
        val reason = parts.getOrElse(2) { "" }

        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLineCrlf(inp)
                ?: throw AirPlayException.ConnectionFailed("Connection closed while reading HTTP headers")
            if (line.isEmpty()) break
            val colonIdx = line.indexOf(':')
            if (colonIdx > 0) {
                val name = line.substring(0, colonIdx).trim()
                val value = line.substring(colonIdx + 1).trim()
                headers[name] = value
            }
        }

        val body = readResponseBody(inp, requestMethod, statusCode, headers)
        return AirPlayHttpResponse(
            statusCode = statusCode,
            reason = reason,
            headers = headers,
            body = body,
        )
    }

    private fun readResponseBody(
        inp: InputStream,
        requestMethod: String,
        statusCode: Int,
        headers: Map<String, String>,
    ): ByteArray {
        if (requestMethod.equals("HEAD", ignoreCase = true) || statusCode in 100..199 || statusCode == 204 || statusCode == 304) {
            return ByteArray(0)
        }

        val transferEncoding = headers.entries.firstOrNull { it.key.equals("Transfer-Encoding", ignoreCase = true) }?.value
        if (transferEncoding != null && transferEncoding.contains("chunked", ignoreCase = true)) {
            return readChunkedBody(inp)
        }

        val contentLengthHeader = headers.entries.firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }?.value
        if (contentLengthHeader != null) {
            val contentLength = contentLengthHeader.trim().toIntOrNull()
                ?: throw AirPlayException.ProtocolError("Invalid Content-Length header: '$contentLengthHeader'")
            if (contentLength < 0) {
                throw AirPlayException.ProtocolError("Negative Content-Length: $contentLength")
            }
            if (contentLength == 0) return ByteArray(0)
            return readExactBytes(inp, contentLength)
        }

        val connectionHeader = headers.entries.firstOrNull { it.key.equals("Connection", ignoreCase = true) }?.value
        if (connectionHeader != null && connectionHeader.equals("close", ignoreCase = true)) {
            return readUntilEof(inp)
        }

        return ByteArray(0)
    }

    private fun readChunkedBody(inp: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLineCrlf(inp)
                ?: throw EOFException("Unexpected EOF while reading chunk size")
            val sizeHex = sizeLine.substringBefore(';').trim()
            val chunkSize = sizeHex.toIntOrNull(16)
                ?: throw AirPlayException.ProtocolError("Invalid chunk size: '$sizeLine'")
            if (chunkSize == 0) {
                while (true) {
                    val trailer = readLineCrlf(inp) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            val chunk = readExactBytes(inp, chunkSize)
            out.write(chunk)
            val crlf = readLineCrlf(inp)
                ?: throw EOFException("Unexpected EOF after HTTP chunk")
            if (crlf.isNotEmpty()) {
                throw AirPlayException.ProtocolError("Expected CRLF after HTTP chunk")
            }
        }
        return out.toByteArray()
    }

    private fun readLineCrlf(inp: InputStream): String? {
        val lineBuf = ByteArrayOutputStream()
        var sawAny = false
        while (true) {
            val b = readBufferedByte(inp)
            if (b < 0) {
                return if (sawAny) lineBuf.toString(Charsets.US_ASCII) else null
            }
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

    private fun readExactBytes(inp: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            if (bufPos >= bufLimit && !fillBuffer(inp)) {
                throw EOFException("Unexpected EOF while reading HTTP body: expected $count bytes, got $offset")
            }
            val avail = bufLimit - bufPos
            val toCopy = minOf(avail, count - offset)
            System.arraycopy(readBuffer, bufPos, out, offset, toCopy)
            bufPos += toCopy
            offset += toCopy
        }
        return out
    }

    private fun readUntilEof(inp: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            if (bufPos >= bufLimit && !fillBuffer(inp)) break
            val avail = bufLimit - bufPos
            out.write(readBuffer, bufPos, avail)
            bufPos = bufLimit
        }
        return out.toByteArray()
    }

    private fun readBufferedByte(inp: InputStream): Int {
        if (bufPos >= bufLimit && !fillBuffer(inp)) {
            return -1
        }
        return readBuffer[bufPos++].toInt() and 0xFF
    }

    private fun fillBuffer(inp: InputStream): Boolean {
        bufPos = 0
        bufLimit = 0
        val activeCipher = cipher
        if (activeCipher != null) {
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
        } else {
            val n = inp.read(readBuffer)
            if (n <= 0) return false
            bufLimit = n
            return true
        }
    }
}
