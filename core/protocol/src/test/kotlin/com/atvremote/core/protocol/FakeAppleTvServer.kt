package com.atvremote.core.protocol

import com.atvremote.core.protocol.companion.AttentionState
import com.atvremote.core.protocol.companion.CompanionTransport
import com.atvremote.core.protocol.companion.FrameType
import com.atvremote.core.protocol.companion.RtiKeyboardCodec
import com.atvremote.core.protocol.crypto.CompanionSessionCipher
import com.atvremote.core.protocol.crypto.HapCrypto
import com.atvremote.core.protocol.opack.OpackBytes
import com.atvremote.core.protocol.opack.OpackCodec
import com.atvremote.core.protocol.opack.OpackDict
import com.atvremote.core.protocol.opack.OpackInt
import com.atvremote.core.protocol.opack.OpackString
import com.atvremote.core.protocol.opack.getBytes
import com.atvremote.core.protocol.opack.getDict
import com.atvremote.core.protocol.opack.getFloat
import com.atvremote.core.protocol.opack.getInt
import com.atvremote.core.protocol.opack.getString
import com.atvremote.core.protocol.opack.opackDict
import com.atvremote.core.protocol.tlv8.HapErrorCode
import com.atvremote.core.protocol.tlv8.Tlv8Codec
import com.atvremote.core.protocol.tlv8.TlvTag
import com.atvremote.core.protocol.tlv8.get
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.EOFException
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class FakeAppleTvServer(
    val pin: String = "1234",
    val atvId: String = "AA:BB:CC:DD:EE:FF",
    var supportsTvrc: Boolean = true,
    var initialAttentionState: AttentionState = AttentionState.Awake,
    var forceErrorOnPairSetupM1: HapErrorCode? = null,
    var forceErrorOnPairSetupM3: HapErrorCode? = null,
    var apps: Map<String, String> = mapOf(
        "com.apple.TVShows" to "Apple TV",
        "com.netflix.Netflix" to "Netflix",
        "com.google.ios.youtube" to "YouTube",
    ),
    val textSessionUuid: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555"),
) : Closeable {
    data class RecordedCommand(
        val identifier: String,
        val content: OpackDict,
    )

    private val serverSocket = ServerSocket(0)
    private val running = AtomicBoolean(true)
    private val serverIdentity = HapCrypto.ed25519Generate()
    private val pairedClients = HashMap<String, ByteArray>()

    val port: Int get() = serverSocket.localPort
    val atvPublicKey: ByteArray get() = serverIdentity.publicKey

    val recordedCommands = CopyOnWriteArrayList<RecordedCommand>()
    val recordedTiPayloads = CopyOnWriteArrayList<ByteArray>()

    @Volatile
    var currentVolume: Double = 0.5

    @Volatile
    var captionsEnabled: Boolean = false

    @Volatile
    var currentAttentionState: AttentionState = initialAttentionState

    @Volatile
    var lastPairedMetadata: OpackDict? = null

    @Volatile
    var lastM5PwTy: Long? = null

    @Volatile
    private var activeClientOutput: BufferedOutputStream? = null

    @Volatile
    private var activeServerCipher: CompanionSessionCipher? = null

    private val activeSockets = CopyOnWriteArrayList<Socket>()

    private val acceptThread = thread(start = true, isDaemon = true, name = "FakeAppleTvServer-accept") {
        while (running.get()) {
            val client = try {
                serverSocket.accept()
            } catch (_: Exception) {
                break
            }
            activeSockets.add(client)
            thread(start = true, isDaemon = true, name = "FakeAppleTvServer-client") {
                handleClient(client)
            }
        }
    }

    fun pushEvent(identifier: String, content: OpackDict) {
        val out = activeClientOutput ?: error("No active encrypted client")
        val cipher = activeServerCipher ?: error("No active session cipher")
        val packet = opackDict(
            "_i" to OpackString(identifier),
            "_t" to OpackInt(CompanionTransport.MESSAGE_TYPE_EVENT),
            "_c" to content,
        )
        writeEncryptedFrame(out, cipher, FrameType.E_OPACK, OpackCodec.encode(packet))
    }

    fun pushTextInputStarted(text: String = "", title: String = "Search") {
        val bplist = buildTiDataBplist(textSessionUuid, text, title)
        pushEvent("_tiStarted", opackDict("_tiD" to OpackBytes(bplist)))
    }

    fun pushTextInputStopped() {
        pushEvent("_tiStopped", opackDict())
    }

    private fun handleClient(socket: Socket) {
        var srp: Srp6aServer? = null
        var srpSessionKey: ByteArray? = null
        var verifySharedSecret: ByteArray? = null
        var verifyKey: ByteArray? = null
        var atvEphPub: ByteArray? = null
        var clientEphPub: ByteArray? = null
        var sessionCipher: CompanionSessionCipher? = null

        try {
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            val header = ByteArray(4)

            while (running.get() && !socket.isClosed) {
                readFully(input, header)
                val frameTypeByte = header[0].toInt() and 0xFF
                val frameLen = ((header[1].toInt() and 0xFF) shl 16) or
                    ((header[2].toInt() and 0xFF) shl 8) or
                    (header[3].toInt() and 0xFF)
                val body = ByteArray(frameLen)
                if (frameLen > 0) readFully(input, body)

                val plaintext = sessionCipher?.decrypt(body, header) ?: body
                val frameType = FrameType.fromValue(frameTypeByte) ?: continue
                if (frameType == FrameType.NoOp) continue

                val msg = OpackCodec.decode(plaintext) as OpackDict
                when (frameType) {
                    FrameType.PS_Start -> {
                        val forced = forceErrorOnPairSetupM1
                        if (forced != null) {
                            val errTlv = Tlv8Codec.encodeTags(
                                TlvTag.State to byteArrayOf(0x02),
                                TlvTag.Error to byteArrayOf(forced.code.toByte()),
                            )
                            writePlainFrame(output, FrameType.PS_Next, OpackCodec.encode(opackDict("_pd" to OpackBytes(errTlv))))
                            continue
                        }
                        val s = Srp6aServer(pin = pin)
                        srp = s
                        val m2Tlv = Tlv8Codec.encodeTags(
                            TlvTag.State to byteArrayOf(0x02),
                            TlvTag.Salt to s.salt,
                            TlvTag.PublicKey to s.publicBBytes,
                        )
                        writePlainFrame(output, FrameType.PS_Next, OpackCodec.encode(opackDict("_pd" to OpackBytes(m2Tlv))))
                    }
                    FrameType.PS_Next -> {
                        val pd = msg.getBytes("_pd") ?: continue
                        val tlv = Tlv8Codec.decode(pd)
                        val state = tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
                        when (state) {
                            0x03 -> {
                                val forced = forceErrorOnPairSetupM3
                                if (forced != null) {
                                    val errTlv = Tlv8Codec.encodeTags(
                                        TlvTag.State to byteArrayOf(0x04),
                                        TlvTag.Error to byteArrayOf(forced.code.toByte()),
                                        TlvTag.RetryDelay to byteArrayOf(5),
                                    )
                                    writePlainFrame(output, FrameType.PS_Next, OpackCodec.encode(opackDict("_pd" to OpackBytes(errTlv))))
                                    continue
                                }
                                val s = srp ?: continue
                                val clientA = tlv[TlvTag.PublicKey] ?: continue
                                val clientM1 = tlv[TlvTag.Proof] ?: continue
                                val res = s.verifyClientProof(clientA, clientM1)
                                if (!res.verified) {
                                    val errTlv = Tlv8Codec.encodeTags(
                                        TlvTag.State to byteArrayOf(0x04),
                                        TlvTag.Error to byteArrayOf(HapErrorCode.Authentication.code.toByte()),
                                    )
                                    writePlainFrame(output, FrameType.PS_Next, OpackCodec.encode(opackDict("_pd" to OpackBytes(errTlv))))
                                } else {
                                    srpSessionKey = res.sessionKeyK
                                    val m4Tlv = Tlv8Codec.encodeTags(
                                        TlvTag.State to byteArrayOf(0x04),
                                        TlvTag.Proof to res.serverProofM2,
                                    )
                                    writePlainFrame(output, FrameType.PS_Next, OpackCodec.encode(opackDict("_pd" to OpackBytes(m4Tlv))))
                                }
                            }
                            0x05 -> {
                                lastM5PwTy = msg.getInt("_pwTy")
                                val k = srpSessionKey ?: continue
                                val encKey = HapCrypto.hkdfSha512(
                                    ikm = k,
                                    salt = "Pair-Setup-Encrypt-Salt".toByteArray(),
                                    info = "Pair-Setup-Encrypt-Info".toByteArray(),
                                    length = 32,
                                )
                                val encM5 = tlv[TlvTag.EncryptedData] ?: continue
                                val innerM5 = Tlv8Codec.decode(
                                    HapCrypto.chacha20Poly1305Decrypt(encKey, HapCrypto.labelNonce("PS-Msg05"), encM5)
                                )
                                val clientIdBytes = innerM5[TlvTag.Identifier] ?: continue
                                val clientPubKey = innerM5[TlvTag.PublicKey] ?: continue
                                val clientSig = innerM5[TlvTag.Signature] ?: continue
                                innerM5[TlvTag.Name]?.let {
                                    lastPairedMetadata = OpackCodec.decode(it) as? OpackDict
                                }

                                val iosX = HapCrypto.hkdfSha512(
                                    ikm = k,
                                    salt = "Pair-Setup-Controller-Sign-Salt".toByteArray(),
                                    info = "Pair-Setup-Controller-Sign-Info".toByteArray(),
                                    length = 32,
                                )
                                val ok = HapCrypto.ed25519Verify(clientPubKey, iosX + clientIdBytes + clientPubKey, clientSig)
                                if (!ok) {
                                    val errTlv = Tlv8Codec.encodeTags(
                                        TlvTag.State to byteArrayOf(0x06),
                                        TlvTag.Error to byteArrayOf(HapErrorCode.Authentication.code.toByte()),
                                    )
                                    writePlainFrame(output, FrameType.PS_Next, OpackCodec.encode(opackDict("_pd" to OpackBytes(errTlv))))
                                    continue
                                }
                                synchronized(pairedClients) {
                                    pairedClients[String(clientIdBytes, Charsets.UTF_8)] = clientPubKey
                                }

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
                                val encM6 = HapCrypto.chacha20Poly1305Encrypt(
                                    encKey,
                                    HapCrypto.labelNonce("PS-Msg06"),
                                    innerM6,
                                )
                                val outerM6 = Tlv8Codec.encodeTags(
                                    TlvTag.State to byteArrayOf(0x06),
                                    TlvTag.EncryptedData to encM6,
                                )
                                writePlainFrame(output, FrameType.PS_Next, OpackCodec.encode(opackDict("_pd" to OpackBytes(outerM6))))
                            }
                        }
                    }
                    FrameType.PV_Start -> {
                        val pd = msg.getBytes("_pd") ?: continue
                        val tlv = Tlv8Codec.decode(pd)
                        val cEph = tlv[TlvTag.PublicKey] ?: continue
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
                        writePlainFrame(output, FrameType.PV_Next, OpackCodec.encode(opackDict("_pd" to OpackBytes(outerM2))))
                    }
                    FrameType.PV_Next -> {
                        val pd = msg.getBytes("_pd") ?: continue
                        val tlv = Tlv8Codec.decode(pd)
                        val encM3 = tlv[TlvTag.EncryptedData] ?: continue
                        val vKey = verifyKey ?: continue
                        val cEph = clientEphPub ?: continue
                        val sEph = atvEphPub ?: continue
                        val shared = verifySharedSecret ?: continue

                        val innerM3 = Tlv8Codec.decode(
                            HapCrypto.chacha20Poly1305Decrypt(vKey, HapCrypto.labelNonce("PV-Msg03"), encM3)
                        )
                        val clientIdBytes = innerM3[TlvTag.Identifier] ?: continue
                        val clientSig = innerM3[TlvTag.Signature] ?: continue
                        val clientId = String(clientIdBytes, Charsets.UTF_8)
                        val clientLtpk = synchronized(pairedClients) { pairedClients[clientId] }

                        if (clientLtpk == null || !HapCrypto.ed25519Verify(clientLtpk, cEph + clientIdBytes + sEph, clientSig)) {
                            val errTlv = Tlv8Codec.encodeTags(
                                TlvTag.State to byteArrayOf(0x04),
                                TlvTag.Error to byteArrayOf(HapErrorCode.Authentication.code.toByte()),
                            )
                            writePlainFrame(output, FrameType.PV_Next, OpackCodec.encode(opackDict("_pd" to OpackBytes(errTlv))))
                            continue
                        }

                        val m4Tlv = Tlv8Codec.encodeTags(TlvTag.State to byteArrayOf(0x04))
                        writePlainFrame(output, FrameType.PV_Next, OpackCodec.encode(opackDict("_pd" to OpackBytes(m4Tlv))))

                        // Server decrypts with ClientEncrypt-main and encrypts with ServerEncrypt-main.
                        val serverOutKey = HapCrypto.hkdfSha512(shared, ByteArray(0), "ServerEncrypt-main".toByteArray(), 32)
                        val serverInKey = HapCrypto.hkdfSha512(shared, ByteArray(0), "ClientEncrypt-main".toByteArray(), 32)
                        val cipher = CompanionSessionCipher(outKey32 = serverOutKey, inKey32 = serverInKey)
                        sessionCipher = cipher
                        activeClientOutput = output
                        activeServerCipher = cipher
                    }
                    FrameType.E_OPACK, FrameType.U_OPACK, FrameType.P_OPACK -> {
                        val cipher = sessionCipher
                        val msgType = msg.getInt("_t")
                        val identifier = msg.getString("_i") ?: continue
                        val content = msg.getDict("_c") ?: opackDict()
                        val xid = msg.getInt("_x")
                        recordedCommands.add(RecordedCommand(identifier, content))

                        if (msgType == CompanionTransport.MESSAGE_TYPE_REQUEST && xid != null && cipher != null) {
                            handleRequest(output, cipher, identifier, content, xid)
                        }
                    }
                    FrameType.NoOp -> Unit
                }
            }
        } catch (_: EOFException) {
            // Normal client disconnect.
        } catch (_: Exception) {
            // Ignore abrupt test teardown.
        } finally {
            activeSockets.remove(socket)
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun handleRequest(
        output: BufferedOutputStream,
        cipher: CompanionSessionCipher,
        identifier: String,
        content: OpackDict,
        xid: Long,
    ) {
        when (identifier) {
            "_systemInfo" -> sendResponse(output, cipher, xid, opackDict("name" to OpackString("Living Room Apple TV")))
            "_sessionStart" -> sendResponse(output, cipher, xid, opackDict("_sid" to OpackInt(0x12345678L)))
            "TVRCSessionStart" -> {
                if (supportsTvrc) {
                    sendResponse(output, cipher, xid, opackDict("ProtocolVersionKey" to OpackString("1.2")))
                } else {
                    sendErrorResponse(output, cipher, xid, -6705L, "TVRCSessionStart unsupported")
                }
            }
            "_tiStart" -> {
                val bplist = buildTiDataBplist(textSessionUuid, "", "Search")
                sendResponse(output, cipher, xid, opackDict("_tiD" to OpackBytes(bplist)))
            }
            "_tiC" -> {
                content.getBytes("_tiD")?.let { recordedTiPayloads.add(it) }
                sendResponse(output, cipher, xid, opackDict())
            }
            "FetchAttentionState" -> {
                sendResponse(output, cipher, xid, opackDict("state" to OpackInt(currentAttentionState.code.toLong())))
            }
            "FetchLaunchableApplicationsEvent" -> {
                val map = LinkedHashMap<com.atvremote.core.protocol.opack.OpackValue, com.atvremote.core.protocol.opack.OpackValue>()
                apps.forEach { (bundleId, name) ->
                    map[OpackString(bundleId)] = OpackString(name)
                }
                sendResponse(output, cipher, xid, OpackDict(map))
            }
            "_launchApp" -> sendResponse(output, cipher, xid, opackDict())
            "HIDCommand", "_hidC" -> {
                val cmd = content.getInt("HIDCommand") ?: content.getInt("_hidC")
                if (cmd == 12L) currentAttentionState = AttentionState.Asleep
                if (cmd == 13L) currentAttentionState = AttentionState.Awake
                sendResponse(output, cipher, xid, opackDict())
            }
            "HIDTouchStart", "_touchStart", "HIDTouchStop", "_touchStop", "HIDTouch", "_hidT" -> {
                sendResponse(output, cipher, xid, opackDict())
            }
            "_mcc" -> {
                val mcc = content.getInt("_mcc")
                when (mcc) {
                    5L -> sendResponse(output, cipher, xid, opackDict("_vol" to com.atvremote.core.protocol.opack.OpackFloat64(currentVolume)))
                    6L -> {
                        content.getFloat("_vol")?.let { currentVolume = it }
                        sendResponse(output, cipher, xid, opackDict())
                    }
                    12L -> sendResponse(output, cipher, xid, opackDict("_cap" to OpackInt(if (captionsEnabled) 1L else 0L)))
                    13L -> {
                        captionsEnabled = (content.getInt("_cap") ?: 0L) != 0L
                        sendResponse(output, cipher, xid, opackDict())
                    }
                    else -> sendResponse(output, cipher, xid, opackDict())
                }
            }
            else -> sendResponse(output, cipher, xid, opackDict())
        }
    }

    private fun sendResponse(
        output: BufferedOutputStream,
        cipher: CompanionSessionCipher,
        xid: Long,
        content: OpackDict,
    ) {
        val resp = opackDict(
            "_t" to OpackInt(CompanionTransport.MESSAGE_TYPE_RESPONSE),
            "_x" to OpackInt(xid),
            "_c" to content,
        )
        writeEncryptedFrame(output, cipher, FrameType.E_OPACK, OpackCodec.encode(resp))
    }

    private fun sendErrorResponse(
        output: BufferedOutputStream,
        cipher: CompanionSessionCipher,
        xid: Long,
        errorCode: Long,
        errorMessage: String,
    ) {
        val resp = opackDict(
            "_t" to OpackInt(CompanionTransport.MESSAGE_TYPE_RESPONSE),
            "_x" to OpackInt(xid),
            "_ec" to OpackInt(errorCode),
            "_em" to OpackString(errorMessage),
        )
        writeEncryptedFrame(output, cipher, FrameType.E_OPACK, OpackCodec.encode(resp))
    }

    @Synchronized
    private fun writePlainFrame(output: BufferedOutputStream, frameType: FrameType, payload: ByteArray) {
        output.write(CompanionTransport.buildHeader(frameType, payload.size))
        output.write(payload)
        output.flush()
    }

    @Synchronized
    private fun writeEncryptedFrame(
        output: BufferedOutputStream,
        cipher: CompanionSessionCipher,
        frameType: FrameType,
        plaintext: ByteArray,
    ) {
        val header = CompanionTransport.buildHeader(frameType, plaintext.size + CompanionTransport.GCM_OR_POLY1305_TAG_LEN)
        val encrypted = cipher.encrypt(plaintext, header)
        output.write(header)
        output.write(encrypted)
        output.flush()
    }

    private fun readFully(input: BufferedInputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val r = input.read(buffer, offset, buffer.size - offset)
            if (r < 0) throw EOFException()
            offset += r
        }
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

    companion object {
        fun buildTiDataBplist(sessionUuid: UUID, text: String, title: String?): ByteArray {
            val bb = java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.BIG_ENDIAN)
            bb.putLong(sessionUuid.mostSignificantBits)
            bb.putLong(sessionUuid.leastSignificantBits)

            val docStMap = linkedMapOf<String, RtiKeyboardCodec.PlistValue>(
                "contextBeforeInput" to RtiKeyboardCodec.PlistValue.Uid(7L),
            )
            val docStateMap = linkedMapOf<String, RtiKeyboardCodec.PlistValue>(
                "docSt" to RtiKeyboardCodec.PlistValue.Uid(6L),
            )
            val docTraitsMap = linkedMapOf<String, RtiKeyboardCodec.PlistValue>(
                "title" to RtiKeyboardCodec.PlistValue.Uid(8L),
            )
            val objects = mutableListOf<RtiKeyboardCodec.PlistValue>(
                RtiKeyboardCodec.PlistValue.Str("\$null"), // 0
                RtiKeyboardCodec.PlistValue.Dict( // 1: root
                    linkedMapOf(
                        "sessionUUID" to RtiKeyboardCodec.PlistValue.Uid(2L),
                        "documentState" to RtiKeyboardCodec.PlistValue.Uid(4L),
                        "documentTraits" to RtiKeyboardCodec.PlistValue.Uid(5L),
                    )
                ),
                RtiKeyboardCodec.PlistValue.Dict( // 2: NSUUID
                    linkedMapOf("NS.uuidbytes" to RtiKeyboardCodec.PlistValue.Uid(3L))
                ),
                RtiKeyboardCodec.PlistValue.Data(bb.array()), // 3
                RtiKeyboardCodec.PlistValue.Dict(docStateMap), // 4
                RtiKeyboardCodec.PlistValue.Dict(docTraitsMap), // 5
                RtiKeyboardCodec.PlistValue.Dict(docStMap), // 6
                RtiKeyboardCodec.PlistValue.Str(text), // 7
                RtiKeyboardCodec.PlistValue.Str(title ?: ""), // 8
            )

            return RtiKeyboardCodec.encodeBplist(
                RtiKeyboardCodec.PlistValue.Dict(
                    linkedMapOf(
                        "\$version" to RtiKeyboardCodec.PlistValue.IntVal(100000L),
                        "\$archiver" to RtiKeyboardCodec.PlistValue.Str("NSKeyedArchiver"),
                        "\$top" to RtiKeyboardCodec.PlistValue.Dict(
                            linkedMapOf("root" to RtiKeyboardCodec.PlistValue.Uid(1L))
                        ),
                        "\$objects" to RtiKeyboardCodec.PlistValue.Arr(objects),
                    )
                )
            )
        }
    }
}
