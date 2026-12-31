package com.atvremote.core.airplay

import com.atvremote.core.protocol.companion.RtiKeyboardCodec
import com.atvremote.core.protocol.companion.RtiKeyboardCodec.PlistValue
import com.atvremote.core.protocol.crypto.HapCrypto
import com.atvremote.core.protocol.crypto.Srp6aClient
import com.atvremote.core.protocol.tlv8.HapErrorCode
import com.atvremote.core.protocol.tlv8.Tlv8Codec
import com.atvremote.core.protocol.tlv8.TlvTag
import com.atvremote.core.protocol.tlv8.get
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class FakeAirPlayServer(
    val mode: Mode = Mode.Open,
    val pin: String = "1234",
    val transientPin: String = "3939",
    val atvId: String = "AA:BB:CC:DD:EE:FF",
    val serverName: String = "Living Room Apple TV",
    val model: String = "AppleTV14,1",
    var supportsPairPinStart: Boolean = true,
    var rejectBinaryPlistPlay: Boolean = false,
) : Closeable {
    enum class Mode {
        Open,
        TransientHap,
        PersistentPinHap,
        TvOsTransientHap,
        TvOsPinRequiredHap,
    }

    data class RecordedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: ByteArray,
        val encrypted: Boolean,
    )

    private val serverSocket = ServerSocket(0)
    private val running = AtomicBoolean(true)
    private val serverIdentity = HapCrypto.ed25519Generate()
    private val pairedClients = ConcurrentHashMap<String, ByteArray>()
    private val activeSockets = CopyOnWriteArrayList<Socket>()

    val port: Int get() = serverSocket.localPort
    val recordedRequests = CopyOnWriteArrayList<RecordedRequest>()
    val recordedClientNames = CopyOnWriteArrayList<String>()

    @Volatile
    var lastPlayedUrl: String? = null

    @Volatile
    var lastPlayStartPosition: Double? = null

    @Volatile
    var lastPhotoBytes: ByteArray? = null

    @Volatile
    var lastPhotoAssetKey: String? = null

    @Volatile
    var lastPhotoTransition: String? = null

    @Volatile
    var currentRate: Double = 0.0

    @Volatile
    var currentPosition: Double = 0.0

    @Volatile
    var durationSeconds: Double = 180.0

    @Volatile
    var stopped: Boolean = false

    private val acceptThread = thread(start = true, isDaemon = true, name = "FakeAirPlayServer-accept") {
        while (running.get()) {
            val client = try {
                serverSocket.accept()
            } catch (_: Exception) {
                break
            }
            activeSockets.add(client)
            thread(start = true, isDaemon = true, name = "FakeAirPlayServer-client") {
                handleClient(client)
            }
        }
    }

    private fun handleClient(socket: Socket) {
        var srp: Srp6aServer? = null
        var srpSessionKey: ByteArray? = null
        var srpIsTransient = false
        var verifySharedSecret: ByteArray? = null
        var verifyKey: ByteArray? = null
        var atvEphPub: ByteArray? = null
        var clientEphPub: ByteArray? = null
        var serverCipher: HapControlCipher? = null
        var authenticated = (mode == Mode.Open)

        val reader = HttpStreamReader()

        try {
            socket.tcpNoDelay = true
            val inp = socket.getInputStream()
            val out = socket.getOutputStream()

            while (running.get() && !socket.isClosed) {
                val req = reader.readRequest(inp, serverCipher) ?: break
                val wasEncrypted = serverCipher != null
                recordedRequests.add(
                    RecordedRequest(
                        method = req.method,
                        path = req.path,
                        headers = req.headers,
                        body = req.body,
                        encrypted = wasEncrypted,
                    )
                )
                req.header("X-Apple-Client-Name")?.let { recordedClientNames.add(it) }

                val pathOnly = req.path.substringBefore('?')
                val query = req.path.substringAfter('?', "")

                var pendingUpgradeCipher: HapControlCipher? = null

                val response: Pair<Int, Pair<Map<String, String>, ByteArray>> = when (pathOnly) {
                    "/pair-pin-start" -> {
                        if (!supportsPairPinStart) {
                            404 to (emptyMap<String, String>() to ByteArray(0))
                        } else {
                            200 to (emptyMap<String, String>() to ByteArray(0))
                        }
                    }

                    "/pair-setup" -> {
                        val tlv = Tlv8Codec.decode(req.body)
                        val state = tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
                        when (state) {
                            0x01 -> {
                                val flags = tlv[TlvTag.Flags]
                                val isTransient = flags != null && flags.isNotEmpty() && (flags[0].toInt() and 0x10) != 0
                                if (isTransient && (mode == Mode.PersistentPinHap || mode == Mode.TvOsPinRequiredHap)) {
                                    val err = Tlv8Codec.encodeTags(
                                        TlvTag.State to byteArrayOf(0x02),
                                        TlvTag.Error to byteArrayOf(HapErrorCode.Authentication.code.toByte()),
                                    )
                                    val status = if (mode == Mode.TvOsPinRequiredHap) 470 else 403
                                    status to (mapOf("Content-Type" to "application/x-apple-binary-tlv8") to err)
                                } else {
                                    srpIsTransient = isTransient
                                    val activePin = if (isTransient) transientPin else pin
                                    val s = Srp6aServer(pin = activePin)
                                    srp = s
                                    val m2 = Tlv8Codec.encodeTags(
                                        TlvTag.State to byteArrayOf(0x02),
                                        TlvTag.Salt to s.salt,
                                        TlvTag.PublicKey to s.publicBBytes,
                                    )
                                    200 to (mapOf("Content-Type" to "application/x-apple-binary-tlv8") to m2)
                                }
                            }
                            0x03 -> {
                                val s = srp ?: error("Missing SRP session on M3")
                                val clientA = tlv[TlvTag.PublicKey] ?: error("Missing A on M3")
                                val clientM1 = tlv[TlvTag.Proof] ?: error("Missing M1 on M3")
                                val verify = s.verifyClientProof(clientA, clientM1)
                                if (!verify.verified) {
                                    val err = Tlv8Codec.encodeTags(
                                        TlvTag.State to byteArrayOf(0x04),
                                        TlvTag.Error to byteArrayOf(HapErrorCode.Authentication.code.toByte()),
                                    )
                                    200 to (mapOf("Content-Type" to "application/x-apple-binary-tlv8") to err)
                                } else {
                                    srpSessionKey = verify.sessionKeyK
                                    if (srpIsTransient) {
                                        authenticated = true
                                        pendingUpgradeCipher = HapControlCipher.fromSharedSecret(verify.sessionKeyK, isServer = true)
                                    }
                                    val m4 = Tlv8Codec.encodeTags(
                                        TlvTag.State to byteArrayOf(0x04),
                                        TlvTag.Proof to verify.serverProofM2,
                                    )
                                    200 to (mapOf("Content-Type" to "application/x-apple-binary-tlv8") to m4)
                                }
                            }
                            0x05 -> {
                                val k = srpSessionKey ?: error("Missing SRP key on M5")
                                val encKey = HapCrypto.hkdfSha512(
                                    ikm = k,
                                    salt = "Pair-Setup-Encrypt-Salt".toByteArray(),
                                    info = "Pair-Setup-Encrypt-Info".toByteArray(),
                                    length = 32,
                                )
                                val encM5 = tlv[TlvTag.EncryptedData] ?: error("Missing EncryptedData on M5")
                                val innerM5 = Tlv8Codec.decode(
                                    HapCrypto.chacha20Poly1305Decrypt(encKey, HapCrypto.labelNonce("PS-Msg05"), encM5)
                                )
                                val clientIdBytes = innerM5[TlvTag.Identifier] ?: error("Missing client Identifier")
                                val clientPubKey = innerM5[TlvTag.PublicKey] ?: error("Missing client PublicKey")
                                val clientSig = innerM5[TlvTag.Signature] ?: error("Missing client Signature")

                                val iosX = HapCrypto.hkdfSha512(
                                    ikm = k,
                                    salt = "Pair-Setup-Controller-Sign-Salt".toByteArray(),
                                    info = "Pair-Setup-Controller-Sign-Info".toByteArray(),
                                    length = 32,
                                )
                                val ok = HapCrypto.ed25519Verify(clientPubKey, iosX + clientIdBytes + clientPubKey, clientSig)
                                if (!ok) {
                                    val err = Tlv8Codec.encodeTags(
                                        TlvTag.State to byteArrayOf(0x06),
                                        TlvTag.Error to byteArrayOf(HapErrorCode.Authentication.code.toByte()),
                                    )
                                    200 to (mapOf("Content-Type" to "application/x-apple-binary-tlv8") to err)
                                } else {
                                    pairedClients[String(clientIdBytes, Charsets.UTF_8)] = clientPubKey
                                    val atvX = HapCrypto.hkdfSha512(
                                        ikm = k,
                                        salt = "Pair-Setup-Accessory-Sign-Salt".toByteArray(),
                                        info = "Pair-Setup-Accessory-Sign-Info".toByteArray(),
                                        length = 32,
                                    )
                                    val atvIdBytes = atvId.toByteArray(Charsets.UTF_8)
                                    val atvSig = HapCrypto.ed25519Sign(
                                        serverIdentity.privateKey,
                                        atvX + atvIdBytes + serverIdentity.publicKey,
                                    )
                                    val innerM6 = Tlv8Codec.encodeTags(
                                        TlvTag.Identifier to atvIdBytes,
                                        TlvTag.PublicKey to serverIdentity.publicKey,
                                        TlvTag.Signature to atvSig,
                                    )
                                    val encM6 = HapCrypto.chacha20Poly1305Encrypt(encKey, HapCrypto.labelNonce("PS-Msg06"), innerM6)
                                    val outerM6 = Tlv8Codec.encodeTags(
                                        TlvTag.State to byteArrayOf(0x06),
                                        TlvTag.EncryptedData to encM6,
                                    )
                                    200 to (mapOf("Content-Type" to "application/x-apple-binary-tlv8") to outerM6)
                                }
                            }
                            else -> 400 to (emptyMap<String, String>() to ByteArray(0))
                        }
                    }

                    "/pair-verify" -> {
                        val tlv = Tlv8Codec.decode(req.body)
                        val state = tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
                        when (state) {
                            0x01 -> {
                                val cEph = tlv[TlvTag.PublicKey] ?: error("Missing client eph pub")
                                clientEphPub = cEph
                                val sEph = HapCrypto.x25519Generate()
                                atvEphPub = sEph.publicKey
                                val shared = HapCrypto.x25519SharedSecret(sEph.privateKey, cEph)
                                verifySharedSecret = shared
                                val vKey = HapCrypto.hkdfSha512(
                                    ikm = shared,
                                    salt = "Pair-Verify-Encrypt-Salt".toByteArray(),
                                    info = "Pair-Verify-Encrypt-Info".toByteArray(),
                                    length = 32,
                                )
                                verifyKey = vKey
                                val atvIdBytes = atvId.toByteArray(Charsets.UTF_8)
                                val atvSig = HapCrypto.ed25519Sign(
                                    serverIdentity.privateKey,
                                    sEph.publicKey + atvIdBytes + cEph,
                                )
                                val innerM2 = Tlv8Codec.encodeTags(
                                    TlvTag.Identifier to atvIdBytes,
                                    TlvTag.Signature to atvSig,
                                )
                                val encM2 = HapCrypto.chacha20Poly1305Encrypt(vKey, HapCrypto.labelNonce("PV-Msg02"), innerM2)
                                val outerM2 = Tlv8Codec.encodeTags(
                                    TlvTag.State to byteArrayOf(0x02),
                                    TlvTag.PublicKey to sEph.publicKey,
                                    TlvTag.EncryptedData to encM2,
                                )
                                200 to (mapOf("Content-Type" to "application/x-apple-binary-tlv8") to outerM2)
                            }
                            0x03 -> {
                                val encM3 = tlv[TlvTag.EncryptedData] ?: error("Missing EncryptedData on PV M3")
                                val vKey = verifyKey ?: error("Missing verifyKey")
                                val cEph = clientEphPub ?: error("Missing clientEphPub")
                                val sEph = atvEphPub ?: error("Missing atvEphPub")
                                val shared = verifySharedSecret ?: error("Missing verifySharedSecret")

                                val innerM3 = Tlv8Codec.decode(
                                    HapCrypto.chacha20Poly1305Decrypt(vKey, HapCrypto.labelNonce("PV-Msg03"), encM3)
                                )
                                val clientIdBytes = innerM3[TlvTag.Identifier] ?: error("Missing Identifier")
                                val clientSig = innerM3[TlvTag.Signature] ?: error("Missing Signature")
                                val clientId = String(clientIdBytes, Charsets.UTF_8)
                                val clientLtpk = pairedClients[clientId]

                                if (clientLtpk == null || !HapCrypto.ed25519Verify(clientLtpk, cEph + clientIdBytes + sEph, clientSig)) {
                                    val err = Tlv8Codec.encodeTags(
                                        TlvTag.State to byteArrayOf(0x04),
                                        TlvTag.Error to byteArrayOf(HapErrorCode.Authentication.code.toByte()),
                                    )
                                    200 to (mapOf("Content-Type" to "application/x-apple-binary-tlv8") to err)
                                } else {
                                    authenticated = true
                                    pendingUpgradeCipher = HapControlCipher.fromSharedSecret(shared, isServer = true)
                                    val m4 = Tlv8Codec.encodeTags(TlvTag.State to byteArrayOf(0x04))
                                    200 to (mapOf("Content-Type" to "application/x-apple-binary-tlv8") to m4)
                                }
                            }
                            else -> 400 to (emptyMap<String, String>() to ByteArray(0))
                        }
                    }

                    "/info" -> {
                        val isTvOsMode = mode == Mode.TvOsTransientHap || mode == Mode.TvOsPinRequiredHap
                        if (!authenticated && !isTvOsMode) {
                            403 to (emptyMap<String, String>() to ByteArray(0))
                        } else {
                            val features = if (isTvOsMode) 0x3C155FDE5A7FDFD5L else 0x1E5A7FFFF7L
                            val statusFlags = when (mode) {
                                Mode.TvOsTransientHap -> 0x4L
                                Mode.TvOsPinRequiredHap -> 0x18644L
                                else -> 0L
                            }
                            val dict = linkedMapOf<String, PlistValue>(
                                "deviceid" to PlistValue.Str(atvId),
                                "model" to PlistValue.Str(model),
                                "name" to PlistValue.Str(serverName),
                                "sourceVersion" to PlistValue.Str("690.10.2"),
                                "pi" to PlistValue.Str("1.1"),
                                "features" to PlistValue.IntVal(features),
                            )
                            if (statusFlags != 0L) {
                                dict["statusFlags"] = PlistValue.IntVal(statusFlags)
                            }
                            val bplist = RtiKeyboardCodec.encodeBplist(PlistValue.Dict(dict))
                            200 to (mapOf("Content-Type" to "application/x-apple-binary-plist") to bplist)
                        }
                    }

                    "/server-info" -> {
                        if (!authenticated) {
                            403 to (emptyMap<String, String>() to ByteArray(0))
                        } else {
                            val xml = """
                                <?xml version="1.0" encoding="UTF-8"?>
                                <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
                                <plist version="1.0">
                                <dict>
                                    <key>deviceid</key><string>$atvId</string>
                                    <key>model</key><string>$model</string>
                                    <key>name</key><string>$serverName</string>
                                    <key>srcvers</key><string>366.0</string>
                                    <key>protovers</key><string>1.0</string>
                                    <key>features</key><integer>1518338039</integer>
                                </dict>
                                </plist>
                            """.trimIndent().toByteArray(Charsets.UTF_8)
                            200 to (mapOf("Content-Type" to "text/x-apple-plist+xml") to xml)
                        }
                    }

                    "/play" -> {
                        if (!authenticated) {
                            403 to (emptyMap<String, String>() to ByteArray(0))
                        } else {
                            val contentType = req.header("Content-Type").orEmpty()
                            if (rejectBinaryPlistPlay && contentType.contains("binary-plist", ignoreCase = true)) {
                                415 to (emptyMap<String, String>() to ByteArray(0))
                            } else if (contentType.contains("text/parameters", ignoreCase = true)) {
                                val params = AirPlayPlistCodec.parseTextParameters(req.body.toString(Charsets.UTF_8))
                                lastPlayedUrl = params["Content-Location"]
                                lastPlayStartPosition = params["Start-Position"]?.toDoubleOrNull()
                                currentRate = 1.0
                                stopped = false
                                200 to (emptyMap<String, String>() to ByteArray(0))
                            } else {
                                val dict = AirPlayPlistCodec.decodePlistDict(req.body)
                                lastPlayedUrl = dict["Content-Location"] as? String
                                lastPlayStartPosition = (dict["Start-Position"] as? Number)?.toDouble()
                                currentRate = 1.0
                                stopped = false
                                200 to (emptyMap<String, String>() to ByteArray(0))
                            }
                        }
                    }

                    "/photo" -> {
                        if (!authenticated) {
                            403 to (emptyMap<String, String>() to ByteArray(0))
                        } else {
                            lastPhotoBytes = req.body
                            lastPhotoAssetKey = req.header("X-Apple-AssetKey")
                            lastPhotoTransition = req.header("X-Apple-Transition")
                            200 to (emptyMap<String, String>() to ByteArray(0))
                        }
                    }

                    "/rate" -> {
                        if (!authenticated) {
                            403 to (emptyMap<String, String>() to ByteArray(0))
                        } else {
                            val rateVal = queryParam(query, "value")?.toDoubleOrNull() ?: 0.0
                            currentRate = rateVal
                            200 to (emptyMap<String, String>() to ByteArray(0))
                        }
                    }

                    "/scrub" -> {
                        if (!authenticated) {
                            403 to (emptyMap<String, String>() to ByteArray(0))
                        } else if (req.method == "POST") {
                            val pos = queryParam(query, "position")?.toDoubleOrNull() ?: 0.0
                            currentPosition = pos
                            200 to (emptyMap<String, String>() to ByteArray(0))
                        } else {
                            val text = String.format(
                                Locale.US,
                                "duration: %.6f\nposition: %.6f\n",
                                durationSeconds,
                                currentPosition,
                            ).toByteArray(Charsets.UTF_8)
                            200 to (mapOf("Content-Type" to "text/parameters") to text)
                        }
                    }

                    "/stop" -> {
                        if (!authenticated) {
                            403 to (emptyMap<String, String>() to ByteArray(0))
                        } else {
                            currentRate = 0.0
                            stopped = true
                            200 to (emptyMap<String, String>() to ByteArray(0))
                        }
                    }

                    "/playback-info" -> {
                        if (!authenticated) {
                            403 to (emptyMap<String, String>() to ByteArray(0))
                        } else {
                            val xml = """
                                <?xml version="1.0" encoding="UTF-8"?>
                                <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
                                <plist version="1.0">
                                <dict>
                                    <key>duration</key><real>$durationSeconds</real>
                                    <key>position</key><real>$currentPosition</real>
                                    <key>rate</key><real>$currentRate</real>
                                    <key>readyToPlay</key><true/>
                                    <key>playbackBufferEmpty</key><false/>
                                    <key>playbackLikelyToKeepUp</key><true/>
                                </dict>
                                </plist>
                            """.trimIndent().toByteArray(Charsets.UTF_8)
                            200 to (mapOf("Content-Type" to "text/x-apple-plist+xml") to xml)
                        }
                    }

                    else -> 404 to (emptyMap<String, String>() to ByteArray(0))
                }

                val (statusCode, headersAndBody) = response
                val (respHeaders, respBody) = headersAndBody
                writeResponse(out, serverCipher, statusCode, respHeaders, respBody)

                if (pendingUpgradeCipher != null) {
                    serverCipher = pendingUpgradeCipher
                }
            }
        } catch (_: EOFException) {
        } catch (_: Exception) {
        } finally {
            activeSockets.remove(socket)
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun writeResponse(
        out: OutputStream,
        cipher: HapControlCipher?,
        statusCode: Int,
        headers: Map<String, String>,
        body: ByteArray,
    ) {
        val reason = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            415 -> "Unsupported Media Type"
            470 -> "Connection Authorization Required"
            else -> "Error"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
        for ((k, v) in headers) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("\r\n")

        val rawOut = ByteArrayOutputStream()
        rawOut.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) rawOut.write(body)

        val rawBytes = rawOut.toByteArray()
        val wireBytes = cipher?.encrypt(rawBytes) ?: rawBytes
        out.write(wireBytes)
        out.flush()
    }

    private fun queryParam(query: String, key: String): String? {
        if (query.isEmpty()) return null
        return query.split('&')
            .map { it.split('=', limit = 2) }
            .firstOrNull { it[0] == key }
            ?.getOrNull(1)
    }

    override fun close() {
        running.set(false)
        activeSockets.forEach {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        try {
            serverSocket.close()
        } catch (_: Exception) {
        }
        acceptThread.join(1000)
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    ) {
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    private class HttpStreamReader {
        private var buf = ByteArray(4096)
        private var pos = 0
        private var limit = 0

        fun readRequest(inp: InputStream, cipher: HapControlCipher?): HttpRequest? {
            val requestLine = readLineCrlf(inp, cipher) ?: return null
            val parts = requestLine.split(' ')
            if (parts.size < 2) return null
            val method = parts[0].uppercase()
            val path = parts[1]

            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readLineCrlf(inp, cipher) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim()] = line.substring(colon + 1).trim()
                }
            }

            val contentLength = headers.entries
                .firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }
                ?.value
                ?.toIntOrNull()
                ?: 0
            val body = if (contentLength > 0) readExact(inp, cipher, contentLength) else ByteArray(0)
            return HttpRequest(method, path, headers, body)
        }

        private fun readLineCrlf(inp: InputStream, cipher: HapControlCipher?): String? {
            val out = ByteArrayOutputStream()
            var sawAny = false
            while (true) {
                val b = readByte(inp, cipher)
                if (b < 0) return if (sawAny) out.toString(Charsets.US_ASCII) else null
                sawAny = true
                if (b == '\n'.code) {
                    val bytes = out.toByteArray()
                    val len = if (bytes.isNotEmpty() && bytes[bytes.size - 1] == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                    return String(bytes, 0, len, Charsets.US_ASCII)
                }
                out.write(b)
            }
        }

        private fun readExact(inp: InputStream, cipher: HapControlCipher?, count: Int): ByteArray {
            val out = ByteArray(count)
            var offset = 0
            while (offset < count) {
                if (pos >= limit && !fill(inp, cipher)) {
                    throw EOFException("Unexpected EOF reading request body")
                }
                val toCopy = minOf(limit - pos, count - offset)
                System.arraycopy(buf, pos, out, offset, toCopy)
                pos += toCopy
                offset += toCopy
            }
            return out
        }

        private fun readByte(inp: InputStream, cipher: HapControlCipher?): Int {
            if (pos >= limit && !fill(inp, cipher)) return -1
            return buf[pos++].toInt() and 0xFF
        }

        private fun fill(inp: InputStream, cipher: HapControlCipher?): Boolean {
            pos = 0
            limit = 0
            if (cipher != null) {
                val out = ByteArrayOutputStream()
                while (true) {
                    val ok = cipher.decryptStream(inp, out)
                    if (!ok) return false
                    if (out.size() > 0) {
                        val bytes = out.toByteArray()
                        if (bytes.size > buf.size) buf = bytes else System.arraycopy(bytes, 0, buf, 0, bytes.size)
                        limit = bytes.size
                        return true
                    }
                }
            } else {
                val n = inp.read(buf)
                if (n <= 0) return false
                limit = n
                return true
            }
        }
    }

    private class Srp6aServer(
        private val username: String = Srp6aClient.DEFAULT_USERNAME,
        pin: String,
        val salt: ByteArray = HapCrypto.randomBytes(16),
    ) {
        private val n = Srp6aClient.N
        private val g = Srp6aClient.G
        private val k: BigInteger
        private val v: BigInteger
        private val b: BigInteger
        val publicB: BigInteger
        val publicBBytes: ByteArray
            get() = Srp6aClient.minimalBytes(publicB)

        init {
            val nBytes = Srp6aClient.minimalBytes(n)
            k = BigInteger(1, HapCrypto.sha512(nBytes, Srp6aClient.pad384(g)))
            val userHash = HapCrypto.sha512("$username:$pin".toByteArray(Charsets.UTF_8))
            val x = BigInteger(1, HapCrypto.sha512(salt, userHash))
            v = g.modPow(x, n)
            b = BigInteger(1, HapCrypto.randomBytes(32)).coerceAtLeast(BigInteger.ONE)
            publicB = k.multiply(v).add(g.modPow(b, n)).mod(n)
        }

        data class VerifyResult(
            val verified: Boolean,
            val serverProofM2: ByteArray,
            val sessionKeyK: ByteArray,
        )

        fun verifyClientProof(clientPublicABytes: ByteArray, clientProofM1: ByteArray): VerifyResult {
            val aVal = BigInteger(1, clientPublicABytes)
            require(aVal.mod(n) != BigInteger.ZERO) { "Invalid client public value A" }

            val u = BigInteger(1, HapCrypto.sha512(Srp6aClient.pad384(aVal), Srp6aClient.pad384(publicB)))
            val s = aVal.multiply(v.modPow(u, n)).mod(n).modPow(b, n)
            val sessionKey = HapCrypto.sha512(Srp6aClient.minimalBytes(s))

            val nBytes = Srp6aClient.minimalBytes(n)
            val hN = BigInteger(1, HapCrypto.sha512(nBytes))
            val hG = BigInteger(1, HapCrypto.sha512(Srp6aClient.minimalBytes(g)))
            val hXor = hN.xor(hG)
            val hUser = BigInteger(1, HapCrypto.sha512(username.toByteArray(Charsets.UTF_8)))

            val expectedM1 = HapCrypto.sha512(
                Srp6aClient.minimalBytes(hXor),
                Srp6aClient.minimalBytes(hUser),
                salt,
                Srp6aClient.minimalBytes(aVal),
                Srp6aClient.minimalBytes(publicB),
                sessionKey,
            )

            val ok = MessageDigest.isEqual(expectedM1, clientProofM1)
            val m2 = HapCrypto.sha512(Srp6aClient.minimalBytes(aVal), expectedM1, sessionKey)
            return VerifyResult(verified = ok, serverProofM2 = m2, sessionKeyK = sessionKey)
        }
    }
}
