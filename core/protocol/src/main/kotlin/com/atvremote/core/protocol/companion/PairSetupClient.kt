package com.atvremote.core.protocol.companion

import com.atvremote.core.protocol.crypto.HapCrypto
import com.atvremote.core.protocol.crypto.Srp6aClient
import com.atvremote.core.protocol.crypto.toHex
import com.atvremote.core.protocol.opack.OpackBytes
import com.atvremote.core.protocol.opack.OpackCodec
import com.atvremote.core.protocol.opack.OpackInt
import com.atvremote.core.protocol.opack.OpackString
import com.atvremote.core.protocol.opack.getBytes
import com.atvremote.core.protocol.opack.opackDict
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

interface PairingSession {
    suspend fun submitPin(pin: String): HapCredentials
    suspend fun cancel()
}

open class PairSetupClient(
    private val requestTimeoutMs: Long = 15_000L,
) {
    open suspend fun beginPairing(
        host: String,
        port: Int,
        clientName: String = "aTV Remote",
    ): PairingSession = withContext(Dispatchers.IO) {
        val transport = CompanionTransport(requestTimeoutMs = requestTimeoutMs)
        try {
            transport.connect(host, port)
            val m1Tlv = Tlv8Codec.encodeTags(
                TlvTag.Method to byteArrayOf(0x00),
                TlvTag.State to byteArrayOf(0x01),
            )
            val m2Resp = transport.sendAuthFrame(
                frameType = FrameType.PS_Start,
                payload = opackDict(
                    "_pd" to OpackBytes(m1Tlv),
                    "_pwTy" to OpackInt(1),
                ),
                expectedResponseType = FrameType.PS_Next,
                timeoutMs = requestTimeoutMs,
            )
            val m2Pd = m2Resp.getBytes("_pd")
                ?: throw PairingException.ProtocolError("Missing _pd in Pair-Setup M2 response")
            val m2Tlv = Tlv8Codec.decode(m2Pd)
            checkPairingError(m2Tlv, isPinStage = false)

            val state = m2Tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
            if (state != 0x02) {
                throw PairingException.ProtocolError("Unexpected Pair-Setup M2 state: $state")
            }
            val salt = m2Tlv[TlvTag.Salt]
                ?: throw PairingException.ProtocolError("Missing Salt in Pair-Setup M2")
            val serverPublicKey = m2Tlv[TlvTag.PublicKey]
                ?: throw PairingException.ProtocolError("Missing PublicKey in Pair-Setup M2")

            ActivePairingSession(
                transport = transport,
                salt = salt,
                serverPublicKey = serverPublicKey,
                clientName = clientName,
                requestTimeoutMs = requestTimeoutMs,
            )
        } catch (e: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) {
                transport.close()
            }
            throw e
        } catch (e: PairingException) {
            withContext(NonCancellable + Dispatchers.IO) {
                transport.close()
            }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable + Dispatchers.IO) {
                transport.close()
            }
            throw PairingException.ConnectionFailed(e.message ?: "Failed to start pairing", e)
        }
    }

    private class ActivePairingSession(
        private val transport: CompanionTransport,
        private val salt: ByteArray,
        private val serverPublicKey: ByteArray,
        private val clientName: String,
        private val requestTimeoutMs: Long,
    ) : PairingSession {
        @Volatile
        private var finished = false

        override suspend fun submitPin(pin: String): HapCredentials = withContext(Dispatchers.IO) {
            if (finished || transport.isClosed) {
                throw PairingException.ProtocolError("Pairing session is already closed")
            }
            val trimmedPin = pin.trim()
            if (trimmedPin.isEmpty()) {
                throw PairingException.InvalidPin("PIN must not be empty")
            }

            try {
                val srp = Srp6aClient(username = Srp6aClient.DEFAULT_USERNAME, pin = trimmedPin)
                val srpResult = srp.processChallenge(salt, serverPublicKey)

                // M3: SRP public key A + proof M1
                val m3Tlv = Tlv8Codec.encodeTags(
                    TlvTag.State to byteArrayOf(0x03),
                    TlvTag.PublicKey to srp.publicABytes,
                    TlvTag.Proof to srpResult.clientProofM1,
                )
                val m4Resp = transport.sendAuthFrame(
                    frameType = FrameType.PS_Next,
                    payload = opackDict(
                        "_pd" to OpackBytes(m3Tlv),
                        "_pwTy" to OpackInt(1),
                    ),
                    expectedResponseType = FrameType.PS_Next,
                    timeoutMs = requestTimeoutMs,
                )
                val m4Pd = m4Resp.getBytes("_pd")
                    ?: throw PairingException.ProtocolError("Missing _pd in Pair-Setup M4 response")
                val m4Tlv = Tlv8Codec.decode(m4Pd)
                checkPairingError(m4Tlv, isPinStage = true)

                val m4State = m4Tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
                if (m4State != 0x04) {
                    throw PairingException.ProtocolError("Unexpected Pair-Setup M4 state: $m4State")
                }
                val serverProof = m4Tlv[TlvTag.Proof]
                    ?: throw PairingException.ProtocolError("Missing server proof in Pair-Setup M4")
                if (!srp.verifyServerProof(serverProof)) {
                    throw PairingException.InvalidPin("Server SRP proof mismatch")
                }

                // Derive session encryption key
                val sessionEncryptKey = HapCrypto.hkdfSha512(
                    ikm = srpResult.sessionKeyK,
                    salt = "Pair-Setup-Encrypt-Salt".toByteArray(Charsets.UTF_8),
                    info = "Pair-Setup-Encrypt-Info".toByteArray(Charsets.UTF_8),
                    length = 32,
                )

                // M5: Exchange Ed25519 long-term keys and client metadata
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
                val iosInfo = iosDeviceX + clientIdBytes + clientKeys.publicKey
                val iosSignature = HapCrypto.ed25519Sign(clientKeys.privateKey, iosInfo)

                val macBytes = randomMacBytes()
                val nameOpack = OpackCodec.encode(
                    opackDict(
                        "altIRK" to OpackBytes(HapCrypto.randomBytes(16)),
                        "accountID" to OpackString(clientId),
                        "model" to OpackString("iPhone17,1"),
                        "wifiMAC" to OpackBytes(macBytes),
                        "name" to OpackString(clientName),
                        "mac" to OpackBytes(macBytes),
                    )
                )

                val innerM5Tlv = Tlv8Codec.encodeTags(
                    TlvTag.Identifier to clientIdBytes,
                    TlvTag.PublicKey to clientKeys.publicKey,
                    TlvTag.Signature to iosSignature,
                    TlvTag.Name to nameOpack,
                )
                val encryptedM5 = HapCrypto.chacha20Poly1305Encrypt(
                    key32 = sessionEncryptKey,
                    nonce12 = HapCrypto.labelNonce("PS-Msg05"),
                    plaintext = innerM5Tlv,
                )
                val outerM5Tlv = Tlv8Codec.encodeTags(
                    TlvTag.State to byteArrayOf(0x05),
                    TlvTag.EncryptedData to encryptedM5,
                )

                val m6Resp = transport.sendAuthFrame(
                    frameType = FrameType.PS_Next,
                    payload = opackDict(
                        "_pd" to OpackBytes(outerM5Tlv),
                        "_pwTy" to OpackInt(1),
                    ),
                    expectedResponseType = FrameType.PS_Next,
                    timeoutMs = requestTimeoutMs,
                )
                val m6Pd = m6Resp.getBytes("_pd")
                    ?: throw PairingException.ProtocolError("Missing _pd in Pair-Setup M6 response")
                val m6Tlv = Tlv8Codec.decode(m6Pd)
                checkPairingError(m6Tlv, isPinStage = false)

                val m6State = m6Tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
                if (m6State != 0x06) {
                    throw PairingException.ProtocolError("Unexpected Pair-Setup M6 state: $m6State")
                }
                val encryptedM6 = m6Tlv[TlvTag.EncryptedData]
                    ?: throw PairingException.ProtocolError("Missing EncryptedData in Pair-Setup M6")

                val innerM6Bytes = try {
                    HapCrypto.chacha20Poly1305Decrypt(
                        key32 = sessionEncryptKey,
                        nonce12 = HapCrypto.labelNonce("PS-Msg06"),
                        ciphertextWithTag = encryptedM6,
                    )
                } catch (e: InvalidCipherTextException) {
                    throw PairingException.AuthenticationFailed("Failed to decrypt Pair-Setup M6", e)
                }

                val innerM6 = Tlv8Codec.decode(innerM6Bytes)
                val atvIdBytes = innerM6[TlvTag.Identifier]
                    ?: throw PairingException.ProtocolError("Missing Identifier in Pair-Setup M6")
                val atvPubKey = innerM6[TlvTag.PublicKey]
                    ?: throw PairingException.ProtocolError("Missing PublicKey in Pair-Setup M6")
                val atvSig = innerM6[TlvTag.Signature]
                    ?: throw PairingException.ProtocolError("Missing Signature in Pair-Setup M6")

                val atvDeviceX = HapCrypto.hkdfSha512(
                    ikm = srpResult.sessionKeyK,
                    salt = "Pair-Setup-Accessory-Sign-Salt".toByteArray(Charsets.UTF_8),
                    info = "Pair-Setup-Accessory-Sign-Info".toByteArray(Charsets.UTF_8),
                    length = 32,
                )
                val atvInfo = atvDeviceX + atvIdBytes + atvPubKey
                if (!HapCrypto.ed25519Verify(atvPubKey, atvInfo, atvSig)) {
                    throw PairingException.AuthenticationFailed("Invalid Apple TV signature in Pair-Setup M6")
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
            } catch (e: PairingException) {
                throw e
            } catch (e: Exception) {
                throw PairingException.ProtocolError(e.message ?: "Pair-Setup failed", e)
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    finished = true
                    transport.close()
                }
            }
        }

        override suspend fun cancel() {
            withContext(NonCancellable + Dispatchers.IO) {
                finished = true
                transport.close()
            }
        }
    }

    internal companion object {
        fun checkPairingError(tlv: Map<Int, ByteArray>, isPinStage: Boolean) {
            val errorCodeByte = tlv[TlvTag.Error]?.firstOrNull()?.toInt()?.and(0xFF) ?: return
            val retryDelay = tlv[TlvTag.RetryDelay]?.let { bytes ->
                bytes.foldIndexed(0) { idx, acc, b -> acc or ((b.toInt() and 0xFF) shl (idx * 8)) }
            }
            when (HapErrorCode.fromCode(errorCodeByte)) {
                HapErrorCode.Authentication -> {
                    if (isPinStage) {
                        throw PairingException.InvalidPin("Incorrect pairing PIN")
                    } else {
                        throw PairingException.AuthenticationFailed("HAP authentication error")
                    }
                }
                HapErrorCode.BackOff -> throw PairingException.RateLimited(retryDelay, "Too many attempts; back off")
                HapErrorCode.MaxTries -> throw PairingException.RateLimited(retryDelay, "Maximum pairing attempts reached")
                HapErrorCode.MaxPeers -> throw PairingException.ProtocolError("Maximum paired peers reached")
                HapErrorCode.Unavailable -> throw PairingException.ProtocolError("Pairing unavailable on Apple TV")
                HapErrorCode.Busy -> throw PairingException.Busy("Apple TV is busy with another pairing")
                HapErrorCode.Unknown, null -> throw PairingException.ProtocolError("HAP pairing error 0x${errorCodeByte.toString(16)}")
            }
        }

        private fun randomMacBytes(): ByteArray {
            val bytes = HapCrypto.randomBytes(6)
            // Locally administered unicast MAC.
            bytes[0] = ((bytes[0].toInt() and 0xFE) or 0x02).toByte()
            return bytes
        }
    }
}
