package com.atvremote.core.airplay

import com.atvremote.core.protocol.companion.HapCredentials
import com.atvremote.core.protocol.crypto.HapCrypto
import com.atvremote.core.protocol.crypto.Srp6aClient
import com.atvremote.core.protocol.crypto.hexToBytes
import com.atvremote.core.protocol.crypto.toHex
import com.atvremote.core.protocol.tlv8.HapErrorCode
import com.atvremote.core.protocol.tlv8.Tlv8Codec
import com.atvremote.core.protocol.tlv8.TlvTag
import com.atvremote.core.protocol.tlv8.get
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.InvalidCipherTextException
import java.util.UUID

data class HapSessionAuth(
    val controlCipher: HapControlCipher,
    val sharedSecret: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (
            other is HapSessionAuth &&
                controlCipher == other.controlCipher &&
                sharedSecret.contentEquals(other.sharedSecret)
            )

    override fun hashCode(): Int {
        var result = controlCipher.hashCode()
        result = 31 * result + sharedSecret.contentHashCode()
        return result
    }
}

object AirPlayAuthenticator {
    private const val USER_AGENT = "AirPlay/320.20"
    private const val CONTENT_TYPE_OCTET_STREAM = "application/octet-stream"

    suspend fun performTransientPairSetup(
        conn: AirPlayHttpConnection,
        pin: String = "3939",
        clientName: String = "aTV Remote",
    ): HapControlCipher = performTransientPairSetupSession(conn, pin, clientName).controlCipher

    suspend fun performTransientPairSetupSession(
        conn: AirPlayHttpConnection,
        pin: String = "3939",
        clientName: String = "aTV Remote",
    ): HapSessionAuth {
        val headers = mapOf(
            "X-Apple-HKP" to "4",
            "User-Agent" to USER_AGENT,
            "Content-Type" to CONTENT_TYPE_OCTET_STREAM,
            "X-Apple-Client-Name" to clientName,
        )

        val m1Tlv = Tlv8Codec.encodeTags(
            TlvTag.Method to byteArrayOf(0x00),
            TlvTag.State to byteArrayOf(0x01),
            TlvTag.Flags to byteArrayOf(0x10, 0x00, 0x00, 0x00),
        )
        val m2Resp = conn.request("POST", "/pair-setup", headers = headers, body = m1Tlv)
        checkAuthHttpStatus(m2Resp, isPinStage = false, context = "transient Pair-Setup M2")

        val m2Tlv = decodeTlv(m2Resp.body, "transient Pair-Setup M2")
        checkTlvError(m2Tlv, isPinStage = false)
        val m2State = m2Tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
        if (m2State != 0x02) {
            throw AirPlayException.ProtocolError("Unexpected transient Pair-Setup M2 state: $m2State")
        }
        val salt = m2Tlv[TlvTag.Salt]
            ?: throw AirPlayException.ProtocolError("Missing Salt in transient Pair-Setup M2")
        val serverPublicKey = m2Tlv[TlvTag.PublicKey]
            ?: throw AirPlayException.ProtocolError("Missing PublicKey in transient Pair-Setup M2")

        val srp = Srp6aClient(username = Srp6aClient.DEFAULT_USERNAME, pin = pin)
        val srpResult = srp.processChallenge(salt, serverPublicKey)

        val m3Tlv = Tlv8Codec.encodeTags(
            TlvTag.State to byteArrayOf(0x03),
            TlvTag.PublicKey to srp.publicABytes,
            TlvTag.Proof to srpResult.clientProofM1,
        )
        val m4Resp = conn.request("POST", "/pair-setup", headers = headers, body = m3Tlv)
        checkAuthHttpStatus(m4Resp, isPinStage = true, context = "transient Pair-Setup M4")

        val m4Tlv = decodeTlv(m4Resp.body, "transient Pair-Setup M4")
        checkTlvError(m4Tlv, isPinStage = true)
        val m4State = m4Tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
        if (m4State != 0x04) {
            throw AirPlayException.ProtocolError("Unexpected transient Pair-Setup M4 state: $m4State")
        }
        val serverProof = m4Tlv[TlvTag.Proof]
            ?: throw AirPlayException.ProtocolError("Missing Proof in transient Pair-Setup M4")
        if (!srp.verifyServerProof(serverProof)) {
            throw AirPlayException.InvalidPin("Server SRP proof mismatch during transient Pair-Setup")
        }

        val secret = srpResult.sessionKeyK.copyOf()
        return HapSessionAuth(
            controlCipher = HapControlCipher.fromSharedSecret(secret),
            sharedSecret = secret,
        )
    }

    suspend fun beginPersistentPinPairing(
        conn: AirPlayHttpConnection,
        clientName: String = "aTV Remote",
    ): AirPlayPinSession {
        val headers = mapOf(
            "User-Agent" to USER_AGENT,
            "X-Apple-HKP" to "3",
            "Content-Type" to CONTENT_TYPE_OCTET_STREAM,
            "X-Apple-Client-Name" to clientName,
        )

        try {
            val pinStartResp = conn.request("POST", "/pair-pin-start", headers = headers)
            if (pinStartResp.statusCode !in 200..299 && pinStartResp.statusCode != 404) {
                throw AirPlayException.HttpError(
                    pinStartResp.statusCode,
                    "POST /pair-pin-start failed with HTTP ${pinStartResp.statusCode} ${pinStartResp.reason}".trim(),
                )
            }

            val m1Tlv = Tlv8Codec.encodeTags(
                TlvTag.Method to byteArrayOf(0x00),
                TlvTag.State to byteArrayOf(0x01),
            )
            val m2Resp = conn.request("POST", "/pair-setup", headers = headers, body = m1Tlv)
            checkAuthHttpStatus(m2Resp, isPinStage = false, context = "persistent Pair-Setup M2")

            val m2Tlv = decodeTlv(m2Resp.body, "persistent Pair-Setup M2")
            checkTlvError(m2Tlv, isPinStage = false)
            val m2State = m2Tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
            if (m2State != 0x02) {
                throw AirPlayException.ProtocolError("Unexpected Pair-Setup M2 state: $m2State")
            }
            val salt = m2Tlv[TlvTag.Salt]
                ?: throw AirPlayException.ProtocolError("Missing Salt in Pair-Setup M2")
            val serverPublicKey = m2Tlv[TlvTag.PublicKey]
                ?: throw AirPlayException.ProtocolError("Missing PublicKey in Pair-Setup M2")

            return ActivePinSession(
                conn = conn,
                headers = headers,
                salt = salt,
                serverPublicKey = serverPublicKey,
            )
        } catch (e: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { conn.closeAsync() }
            throw e
        } catch (e: AirPlayException) {
            withContext(NonCancellable + Dispatchers.IO) { conn.closeAsync() }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable + Dispatchers.IO) { conn.closeAsync() }
            throw AirPlayException.ConnectionFailed(e.message ?: "Failed to start AirPlay PIN pairing", e)
        }
    }

    suspend fun performPairVerify(
        conn: AirPlayHttpConnection,
        credentials: HapCredentials,
    ): HapControlCipher = performPairVerifySession(conn, credentials).controlCipher

    suspend fun performPairVerifySession(
        conn: AirPlayHttpConnection,
        credentials: HapCredentials,
    ): HapSessionAuth {
        val headers = mapOf(
            "X-Apple-HKP" to "3",
            "User-Agent" to USER_AGENT,
            "Content-Type" to CONTENT_TYPE_OCTET_STREAM,
        )

        val eph = HapCrypto.x25519Generate()
        val clientLtsk = credentials.clientLtskHex.hexToBytes()
        val atvLtpk = credentials.atvLtpkHex.hexToBytes()
        val clientIdBytes = credentials.clientId.toByteArray(Charsets.UTF_8)

        val m1Tlv = Tlv8Codec.encodeTags(
            TlvTag.State to byteArrayOf(0x01),
            TlvTag.PublicKey to eph.publicKey,
        )
        val m2Resp = conn.request("POST", "/pair-verify", headers = headers, body = m1Tlv)
        checkAuthHttpStatus(m2Resp, isPinStage = false, context = "Pair-Verify M2")

        val m2Tlv = decodeTlv(m2Resp.body, "Pair-Verify M2")
        checkTlvError(m2Tlv, isPinStage = false)
        val m2State = m2Tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
        if (m2State != 0x02) {
            throw AirPlayException.ProtocolError("Unexpected Pair-Verify M2 state: $m2State")
        }
        val atvEphPub = m2Tlv[TlvTag.PublicKey]
            ?: throw AirPlayException.ProtocolError("Missing PublicKey in Pair-Verify M2")
        val encryptedM2 = m2Tlv[TlvTag.EncryptedData]
            ?: throw AirPlayException.ProtocolError("Missing EncryptedData in Pair-Verify M2")

        val sharedSecret = HapCrypto.x25519SharedSecret(eph.privateKey, atvEphPub)
        val verifyKey = HapCrypto.hkdfSha512(
            ikm = sharedSecret,
            salt = "Pair-Verify-Encrypt-Salt".toByteArray(Charsets.UTF_8),
            info = "Pair-Verify-Encrypt-Info".toByteArray(Charsets.UTF_8),
            length = 32,
        )

        val innerM2Bytes = try {
            HapCrypto.chacha20Poly1305Decrypt(
                key32 = verifyKey,
                nonce12 = HapCrypto.labelNonce("PV-Msg02"),
                ciphertextWithTag = encryptedM2,
            )
        } catch (e: InvalidCipherTextException) {
            throw AirPlayException.AuthenticationFailed("Failed to decrypt Pair-Verify M2", e)
        }

        val innerM2 = decodeTlv(innerM2Bytes, "Pair-Verify inner M2")
        val atvIdBytes = innerM2[TlvTag.Identifier]
            ?: throw AirPlayException.ProtocolError("Missing Identifier in Pair-Verify M2")
        val atvSig = innerM2[TlvTag.Signature]
            ?: throw AirPlayException.ProtocolError("Missing Signature in Pair-Verify M2")

        val atvId = String(atvIdBytes, Charsets.UTF_8)
        if (atvId != credentials.atvId) {
            throw AirPlayException.AuthenticationFailed("Apple TV ID mismatch during AirPlay Pair-Verify")
        }

        val atvInfo = atvEphPub + atvIdBytes + eph.publicKey
        if (!HapCrypto.ed25519Verify(atvLtpk, atvInfo, atvSig)) {
            throw AirPlayException.AuthenticationFailed("Invalid Apple TV signature in Pair-Verify M2")
        }

        val clientInfo = eph.publicKey + clientIdBytes + atvEphPub
        val clientSig = HapCrypto.ed25519Sign(clientLtsk, clientInfo)
        val innerM3 = Tlv8Codec.encodeTags(
            TlvTag.Identifier to clientIdBytes,
            TlvTag.Signature to clientSig,
        )
        val encryptedM3 = HapCrypto.chacha20Poly1305Encrypt(
            key32 = verifyKey,
            nonce12 = HapCrypto.labelNonce("PV-Msg03"),
            plaintext = innerM3,
        )
        val outerM3 = Tlv8Codec.encodeTags(
            TlvTag.State to byteArrayOf(0x03),
            TlvTag.EncryptedData to encryptedM3,
        )

        val m4Resp = conn.request("POST", "/pair-verify", headers = headers, body = outerM3)
        checkAuthHttpStatus(m4Resp, isPinStage = false, context = "Pair-Verify M4")

        val m4Tlv = decodeTlv(m4Resp.body, "Pair-Verify M4")
        checkTlvError(m4Tlv, isPinStage = false)
        val m4State = m4Tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
        if (m4State != 0x04) {
            throw AirPlayException.ProtocolError("Unexpected Pair-Verify M4 state: $m4State")
        }

        val secret = sharedSecret.copyOf()
        return HapSessionAuth(
            controlCipher = HapControlCipher.fromSharedSecret(secret),
            sharedSecret = secret,
        )
    }

    private class ActivePinSession(
        private val conn: AirPlayHttpConnection,
        private val headers: Map<String, String>,
        private val salt: ByteArray,
        private val serverPublicKey: ByteArray,
    ) : AirPlayPinSession {
        @Volatile
        private var finished = false

        override suspend fun submitPin(pin: String): HapCredentials {
            if (finished || conn.isClosed) {
                throw AirPlayException.ProtocolError("AirPlay pairing session is already closed")
            }
            val trimmedPin = pin.trim()
            if (trimmedPin.isEmpty()) {
                withContext(NonCancellable + Dispatchers.IO) {
                    finished = true
                    conn.closeAsync()
                }
                throw AirPlayException.InvalidPin("PIN must not be empty")
            }

            return try {
                val srp = Srp6aClient(username = Srp6aClient.DEFAULT_USERNAME, pin = trimmedPin)
                val srpResult = srp.processChallenge(salt, serverPublicKey)

                val m3Tlv = Tlv8Codec.encodeTags(
                    TlvTag.State to byteArrayOf(0x03),
                    TlvTag.PublicKey to srp.publicABytes,
                    TlvTag.Proof to srpResult.clientProofM1,
                )
                val m4Resp = conn.request("POST", "/pair-setup", headers = headers, body = m3Tlv)
                checkAuthHttpStatus(m4Resp, isPinStage = true, context = "Pair-Setup M4")

                val m4Tlv = decodeTlv(m4Resp.body, "Pair-Setup M4")
                checkTlvError(m4Tlv, isPinStage = true)
                val m4State = m4Tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
                if (m4State != 0x04) {
                    throw AirPlayException.ProtocolError("Unexpected Pair-Setup M4 state: $m4State")
                }
                val serverProof = m4Tlv[TlvTag.Proof]
                    ?: throw AirPlayException.ProtocolError("Missing server proof in Pair-Setup M4")
                if (!srp.verifyServerProof(serverProof)) {
                    throw AirPlayException.InvalidPin("Incorrect AirPlay PIN")
                }

                val sessionEncryptKey = HapCrypto.hkdfSha512(
                    ikm = srpResult.sessionKeyK,
                    salt = "Pair-Setup-Encrypt-Salt".toByteArray(Charsets.UTF_8),
                    info = "Pair-Setup-Encrypt-Info".toByteArray(Charsets.UTF_8),
                    length = 32,
                )

                val clientKeys = HapCrypto.ed25519Generate()
                val clientId = UUID.randomUUID().toString().uppercase()
                val clientIdBytes = clientId.toByteArray(Charsets.UTF_8)
                val rpId = HapCrypto.randomBytes(6).toHex()

                val iosDeviceX = HapCrypto.hkdfSha512(
                    ikm = srpResult.sessionKeyK,
                    salt = "Pair-Setup-Controller-Sign-Salt".toByteArray(Charsets.UTF_8),
                    info = "Pair-Setup-Controller-Sign-Info".toByteArray(Charsets.UTF_8),
                    length = 32,
                )
                val iosSignature = HapCrypto.ed25519Sign(
                    clientKeys.privateKey,
                    iosDeviceX + clientIdBytes + clientKeys.publicKey,
                )
                val innerM5 = Tlv8Codec.encodeTags(
                    TlvTag.Identifier to clientIdBytes,
                    TlvTag.PublicKey to clientKeys.publicKey,
                    TlvTag.Signature to iosSignature,
                )
                val encryptedM5 = HapCrypto.chacha20Poly1305Encrypt(
                    key32 = sessionEncryptKey,
                    nonce12 = HapCrypto.labelNonce("PS-Msg05"),
                    plaintext = innerM5,
                )
                val outerM5 = Tlv8Codec.encodeTags(
                    TlvTag.State to byteArrayOf(0x05),
                    TlvTag.EncryptedData to encryptedM5,
                )

                val m6Resp = conn.request("POST", "/pair-setup", headers = headers, body = outerM5)
                checkAuthHttpStatus(m6Resp, isPinStage = false, context = "Pair-Setup M6")

                val m6Tlv = decodeTlv(m6Resp.body, "Pair-Setup M6")
                checkTlvError(m6Tlv, isPinStage = false)
                val m6State = m6Tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
                if (m6State != 0x06) {
                    throw AirPlayException.ProtocolError("Unexpected Pair-Setup M6 state: $m6State")
                }
                val encryptedM6 = m6Tlv[TlvTag.EncryptedData]
                    ?: throw AirPlayException.ProtocolError("Missing EncryptedData in Pair-Setup M6")

                val innerM6Bytes = try {
                    HapCrypto.chacha20Poly1305Decrypt(
                        key32 = sessionEncryptKey,
                        nonce12 = HapCrypto.labelNonce("PS-Msg06"),
                        ciphertextWithTag = encryptedM6,
                    )
                } catch (e: InvalidCipherTextException) {
                    throw AirPlayException.AuthenticationFailed("Failed to decrypt Pair-Setup M6", e)
                }

                val innerM6 = decodeTlv(innerM6Bytes, "Pair-Setup inner M6")
                val atvIdBytes = innerM6[TlvTag.Identifier]
                    ?: throw AirPlayException.ProtocolError("Missing Identifier in Pair-Setup M6")
                val atvPubKey = innerM6[TlvTag.PublicKey]
                    ?: throw AirPlayException.ProtocolError("Missing PublicKey in Pair-Setup M6")
                val atvSig = innerM6[TlvTag.Signature]
                    ?: throw AirPlayException.ProtocolError("Missing Signature in Pair-Setup M6")

                val atvDeviceX = HapCrypto.hkdfSha512(
                    ikm = srpResult.sessionKeyK,
                    salt = "Pair-Setup-Accessory-Sign-Salt".toByteArray(Charsets.UTF_8),
                    info = "Pair-Setup-Accessory-Sign-Info".toByteArray(Charsets.UTF_8),
                    length = 32,
                )
                val atvInfo = atvDeviceX + atvIdBytes + atvPubKey
                if (!HapCrypto.ed25519Verify(atvPubKey, atvInfo, atvSig)) {
                    throw AirPlayException.AuthenticationFailed("Invalid Apple TV signature in Pair-Setup M6")
                }

                HapCredentials(
                    atvId = String(atvIdBytes, Charsets.UTF_8),
                    atvLtpkHex = atvPubKey.toHex(),
                    clientId = clientId,
                    clientLtskHex = clientKeys.privateKey.toHex(),
                    rpId = rpId,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: AirPlayException) {
                throw e
            } catch (e: Exception) {
                throw AirPlayException.ProtocolError(e.message ?: "AirPlay Pair-Setup failed", e)
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    finished = true
                    conn.closeAsync()
                }
            }
        }

        override suspend fun cancel() {
            withContext(NonCancellable + Dispatchers.IO) {
                finished = true
                conn.closeAsync()
            }
        }
    }

    private fun checkAuthHttpStatus(
        response: AirPlayHttpResponse,
        isPinStage: Boolean,
        context: String,
    ) {
        if (response.statusCode in 200..299) return
        // If server also included a TLV error payload, prefer decoding it for granular PIN/auth mapping.
        if (response.body.isNotEmpty()) {
            try {
                val tlv = Tlv8Codec.decode(response.body)
                checkTlvError(tlv, isPinStage = isPinStage)
            } catch (e: AirPlayException) {
                throw e
            } catch (_: Exception) {
            }
        }
        when (response.statusCode) {
            401, 403, 470 -> {
                if (isPinStage) {
                    throw AirPlayException.InvalidPin("Incorrect AirPlay PIN (HTTP ${response.statusCode} at $context)")
                } else {
                    throw AirPlayException.AuthenticationFailed("Authentication failed (HTTP ${response.statusCode} at $context)")
                }
            }
            else -> throw AirPlayException.HttpError(
                response.statusCode,
                "HTTP ${response.statusCode} ${response.reason} at $context".trim(),
            )
        }
    }

    private fun decodeTlv(bytes: ByteArray, context: String): Map<Int, ByteArray> = try {
        Tlv8Codec.decode(bytes)
    } catch (e: Exception) {
        throw AirPlayException.ProtocolError("Malformed TLV8 in $context: ${e.message}", e)
    }

    private fun checkTlvError(tlv: Map<Int, ByteArray>, isPinStage: Boolean) {
        val errorCodeByte = tlv[TlvTag.Error]?.firstOrNull()?.toInt()?.and(0xFF) ?: return
        val retryDelay = tlv[TlvTag.RetryDelay]?.let { bytes ->
            bytes.foldIndexed(0) { idx, acc, b -> acc or ((b.toInt() and 0xFF) shl (idx * 8)) }
        }
        when (HapErrorCode.fromCode(errorCodeByte)) {
            HapErrorCode.Authentication -> {
                if (isPinStage) {
                    throw AirPlayException.InvalidPin("Incorrect AirPlay PIN")
                } else {
                    throw AirPlayException.AuthenticationFailed("HAP authentication error")
                }
            }
            HapErrorCode.BackOff -> throw AirPlayException.AuthenticationFailed(
                if (retryDelay != null) "Too many pairing attempts; retry in ${retryDelay}s" else "Too many pairing attempts",
            )
            HapErrorCode.MaxTries -> throw AirPlayException.AuthenticationFailed("Maximum pairing attempts reached")
            HapErrorCode.MaxPeers -> throw AirPlayException.ProtocolError("Maximum paired peers reached")
            HapErrorCode.Unavailable -> throw AirPlayException.ProtocolError("AirPlay pairing unavailable")
            HapErrorCode.Busy -> throw AirPlayException.ProtocolError("Apple TV is busy with another pairing")
            HapErrorCode.Unknown, null -> throw AirPlayException.ProtocolError(
                "HAP pairing error 0x${errorCodeByte.toString(16)}",
            )
        }
    }
}
