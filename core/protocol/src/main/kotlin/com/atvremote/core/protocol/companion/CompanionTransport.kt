package com.atvremote.core.protocol.companion

import com.atvremote.core.protocol.crypto.CompanionSessionCipher
import com.atvremote.core.protocol.opack.OpackCodec
import com.atvremote.core.protocol.opack.OpackDict
import com.atvremote.core.protocol.opack.OpackInt
import com.atvremote.core.protocol.opack.OpackString
import com.atvremote.core.protocol.opack.getDict
import com.atvremote.core.protocol.opack.getInt
import com.atvremote.core.protocol.opack.getString
import com.atvremote.core.protocol.opack.opackDict
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class CompanionEvent(
    val identifier: String,
    val content: OpackDict,
    val raw: OpackDict,
)

class CompanionCommandException(
    val code: Long?,
    val errorMessage: String?,
    val errorData: OpackDict?,
) : Exception(errorMessage ?: "Companion command failed (code=$code)")

/**
 * Framed TCP transport for Apple TV Companion Link (`type:u8 | length:u24 BE`).
 * Supports unencrypted Pair-Setup / Pair-Verify frames and ChaCha20-Poly1305 encrypted
 * OPACK frames with the 4-byte frame header bound as AAD.
 */
class CompanionTransport(
    private val requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS,
    private val onDisconnect: ((Throwable?) -> Unit)? = null,
) : Closeable {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val writeMutex = Mutex()
    private val closed = AtomicBoolean(false)
    private val nextXid = AtomicLong(1L)

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var output: BufferedOutputStream? = null

    @Volatile
    private var cipher: CompanionSessionCipher? = null

    private var readerJob: Job? = null

    private val pendingAuthWaiters = ConcurrentHashMap<FrameType, CompletableDeferred<Pair<FrameType, OpackDict>>>()
    private val pendingRequests = ConcurrentHashMap<Long, CompletableDeferred<OpackDict>>()

    private val _events = MutableSharedFlow<CompanionEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<CompanionEvent> = _events.asSharedFlow()

    val isClosed: Boolean
        get() = closed.get()

    suspend fun connect(host: String, port: Int, connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS) {
        withContext(Dispatchers.IO) {
            try {
                val sock = Socket()
                sock.tcpNoDelay = true
                sock.connect(InetSocketAddress(host, port), connectTimeoutMs)
                sock.soTimeout = 0
                socket = sock
                output = BufferedOutputStream(sock.getOutputStream())
                val input = BufferedInputStream(sock.getInputStream())
                readerJob = scope.launch {
                    readLoop(input)
                }
            } catch (e: IOException) {
                closeInternal(e)
                throw PairingException.ConnectionFailed("Failed to connect to $host:$port", e)
            }
        }
    }

    suspend fun enableEncryption(sessionCipher: CompanionSessionCipher) {
        writeMutex.withLock {
            cipher = sessionCipher
        }
    }

    suspend fun sendAuthFrame(
        frameType: FrameType,
        payload: OpackDict,
        expectedResponseType: FrameType,
        timeoutMs: Long = requestTimeoutMs,
    ): OpackDict {
        val deferred = CompletableDeferred<Pair<FrameType, OpackDict>>()
        val previous = pendingAuthWaiters.put(expectedResponseType, deferred)
        previous?.cancel()
        try {
            writeFrame(frameType, OpackCodec.encode(payload))
            val (_, response) = withTimeout(timeoutMs) { deferred.await() }
            return response
        } catch (e: Exception) {
            pendingAuthWaiters.remove(expectedResponseType, deferred)
            throw e
        }
    }

    suspend fun sendRequest(
        identifier: String,
        content: OpackDict = opackDict(),
        frameType: FrameType = FrameType.E_OPACK,
        timeoutMs: Long = requestTimeoutMs,
    ): OpackDict {
        val xid = nextXid.getAndIncrement()
        val deferred = CompletableDeferred<OpackDict>()
        pendingRequests[xid] = deferred

        val packet = opackDict(
            "_i" to OpackString(identifier),
            "_t" to OpackInt(MESSAGE_TYPE_REQUEST),
            "_c" to content,
            "_x" to OpackInt(xid),
        )

        try {
            writeFrame(frameType, OpackCodec.encode(packet))
            val response = withTimeout(timeoutMs) { deferred.await() }
            val errorMsg = response.getString("_em")
            val errorCode = response.getInt("_ec")
            if (errorMsg != null || (errorCode != null && errorCode != 0L)) {
                throw CompanionCommandException(
                    code = errorCode,
                    errorMessage = errorMsg,
                    errorData = response.getDict("_ed"),
                )
            }
            return response.getDict("_c") ?: opackDict()
        } catch (e: Exception) {
            pendingRequests.remove(xid, deferred)
            throw e
        }
    }

    suspend fun sendEvent(
        identifier: String,
        content: OpackDict = opackDict(),
        frameType: FrameType = FrameType.E_OPACK,
    ) {
        val packet = opackDict(
            "_i" to OpackString(identifier),
            "_t" to OpackInt(MESSAGE_TYPE_EVENT),
            "_c" to content,
        )
        writeFrame(frameType, OpackCodec.encode(packet))
    }

    private suspend fun writeFrame(frameType: FrameType, plaintext: ByteArray) {
        writeMutex.withLock {
            if (closed.get()) {
                throw PairingException.ConnectionFailed("Transport is closed")
            }
            val out = output ?: throw PairingException.ConnectionFailed("Transport is not connected")
            val activeCipher = cipher
            val wirePayloadLen = if (activeCipher != null) plaintext.size + GCM_OR_POLY1305_TAG_LEN else plaintext.size
            require(wirePayloadLen <= MAX_FRAME_LENGTH) { "Frame payload too large: $wirePayloadLen" }

            val header = buildHeader(frameType, wirePayloadLen)
            val wireBody = if (activeCipher != null) activeCipher.encrypt(plaintext, header) else plaintext

            withContext(Dispatchers.IO) {
                try {
                    out.write(header)
                    out.write(wireBody)
                    out.flush()
                } catch (e: IOException) {
                    throw PairingException.ConnectionFailed("Write failed on Companion socket", e)
                }
            }
        }
    }

    private suspend fun readLoop(input: BufferedInputStream) {
        var disconnectCause: Throwable? = null
        try {
            val header = ByteArray(HEADER_SIZE)
            while (!closed.get()) {
                readFully(input, header)
                val frameTypeByte = header[0].toInt() and 0xFF
                val frameLen = ((header[1].toInt() and 0xFF) shl 16) or
                    ((header[2].toInt() and 0xFF) shl 8) or
                    (header[3].toInt() and 0xFF)

                val frameType = FrameType.fromValue(frameTypeByte)
                if (frameType == null && frameLen > MAX_UNKNOWN_FRAME_LENGTH) {
                    throw PairingException.ProtocolError(
                        "Unexpected frame type 0x${frameTypeByte.toString(16)} with length $frameLen"
                    )
                }
                if (frameLen > MAX_READ_FRAME_LENGTH) {
                    throw PairingException.ProtocolError("Frame length exceeds safety limit: $frameLen")
                }

                val body = ByteArray(frameLen)
                if (frameLen > 0) {
                    readFully(input, body)
                }

                val activeCipher = cipher
                val plaintext = if (activeCipher != null) {
                    activeCipher.decrypt(body, header)
                } else {
                    body
                }

                if (frameType == null || frameType == FrameType.NoOp) continue

                val decoded = OpackCodec.decode(plaintext) as? OpackDict ?: continue
                dispatchFrame(frameType, decoded)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: EOFException) {
            disconnectCause = if (closed.get()) null else e
        } catch (e: Exception) {
            disconnectCause = if (closed.get()) null else e
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            disconnectCause = if (closed.get()) null else e
        } finally {
            closeInternal(disconnectCause)
        }
    }

    private fun dispatchFrame(frameType: FrameType, message: OpackDict) {
        when (frameType) {
            FrameType.PS_Start, FrameType.PS_Next, FrameType.PV_Start, FrameType.PV_Next -> {
                val waiter = pendingAuthWaiters.remove(frameType)
                if (waiter != null) {
                    waiter.complete(frameType to message)
                }
            }
            FrameType.U_OPACK, FrameType.E_OPACK, FrameType.P_OPACK -> {
                val msgType = message.getInt("_t")
                val xid = message.getInt("_x")
                when (msgType) {
                    MESSAGE_TYPE_RESPONSE -> {
                        if (xid != null) {
                            pendingRequests.remove(xid)?.complete(message)
                        }
                    }
                    MESSAGE_TYPE_EVENT -> {
                        val id = message.getString("_i") ?: return
                        val content = message.getDict("_c") ?: opackDict()
                        _events.tryEmit(CompanionEvent(identifier = id, content = content, raw = message))
                    }
                    else -> {
                        if (msgType == null && xid != null) {
                            pendingRequests.remove(xid)?.complete(message)
                        }
                    }
                }
            }
            FrameType.NoOp -> Unit
        }
    }

    private fun readFully(input: BufferedInputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) throw EOFException("Remote peer closed Companion TCP connection")
            offset += read
        }
    }

    override fun close() {
        closeInternal(null)
    }

    suspend fun closeAsync() = withContext(NonCancellable + Dispatchers.IO) {
        close()
    }

    private fun closeInternal(cause: Throwable?) {
        if (!closed.compareAndSet(false, true)) return
        val failure = when (cause) {
            is PairingException -> cause
            null -> PairingException.ConnectionFailed("Connection closed")
            else -> PairingException.ConnectionFailed(cause.message ?: "Connection lost", cause)
        }

        val sockToClose = socket
        socket = null
        output = null
        if (sockToClose != null) {
            try {
                sockToClose.close()
            } catch (_: IOException) {
                // Ignore close errors.
            } catch (_: Throwable) {
                // Fallback for NetworkOnMainThreadException if close() was called on Main.
                CoroutineScope(Dispatchers.IO).launch {
                    runCatching { sockToClose.close() }
                }
            }
        }

        val authKeys = pendingAuthWaiters.keys.toList()
        for (key in authKeys) {
            pendingAuthWaiters.remove(key)?.completeExceptionally(failure)
        }
        val reqKeys = pendingRequests.keys.toList()
        for (key in reqKeys) {
            pendingRequests.remove(key)?.completeExceptionally(failure)
        }

        readerJob?.cancel()
        scope.cancel()
        onDisconnect?.invoke(cause)
    }

    companion object {
        const val HEADER_SIZE = 4
        const val GCM_OR_POLY1305_TAG_LEN = 16
        const val MAX_FRAME_LENGTH = 0x00FFFFFF
        const val MAX_UNKNOWN_FRAME_LENGTH = 65_536
        const val MAX_READ_FRAME_LENGTH = 4 * 1024 * 1024

        const val MESSAGE_TYPE_EVENT = 1L
        const val MESSAGE_TYPE_REQUEST = 2L
        const val MESSAGE_TYPE_RESPONSE = 3L

        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        const val DEFAULT_REQUEST_TIMEOUT_MS = 10_000L

        fun buildHeader(frameType: FrameType, payloadLength: Int): ByteArray = byteArrayOf(
            (frameType.value and 0xFF).toByte(),
            ((payloadLength ushr 16) and 0xFF).toByte(),
            ((payloadLength ushr 8) and 0xFF).toByte(),
            (payloadLength and 0xFF).toByte(),
        )
    }
}
