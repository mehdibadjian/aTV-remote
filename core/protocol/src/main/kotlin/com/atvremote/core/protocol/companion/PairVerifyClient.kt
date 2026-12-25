package com.atvremote.core.protocol.companion

import com.atvremote.core.protocol.crypto.CompanionSessionCipher
import com.atvremote.core.protocol.crypto.HapCrypto
import com.atvremote.core.protocol.crypto.hexToBytes
import com.atvremote.core.protocol.opack.OpackBytes
import com.atvremote.core.protocol.opack.OpackInt
import com.atvremote.core.protocol.opack.getBytes
import com.atvremote.core.protocol.opack.opackDict
import com.atvremote.core.protocol.tlv8.Tlv8Codec
import com.atvremote.core.protocol.tlv8.TlvTag
import com.atvremote.core.protocol.tlv8.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.InvalidCipherTextException

class PairVerifyClient(
    private val requestTimeoutMs: Long = 10_000L,
) {
    suspend fun verify(
        transport: CompanionTransport,
        credentials: HapCredentials,
    ): CompanionSessionCipher = withContext(Dispatchers.IO) {
        val eph = HapCrypto.x25519Generate()
        val clientLtsk = credentials.clientLtskHex.hexToBytes()
        val atvLtpk = credentials.atvLtpkHex.hexToBytes()
        val clientIdBytes = credentials.clientId.toByteArray(Charsets.UTF_8)

        // M1: Send ephemeral X25519 public key
        val m1Tlv = Tlv8Codec.encodeTags(
            TlvTag.State to byteArrayOf(0x01),
            TlvTag.PublicKey to eph.publicKey,
        )
        val m2Resp = transport.sendAuthFrame(
            frameType = FrameType.PV_Start,
            payload = opackDict(
                "_pd" to OpackBytes(m1Tlv),
                "_auTy" to OpackInt(4),
            ),
            expectedResponseType = FrameType.PV_Next,
            timeoutMs = requestTimeoutMs,
        )
        val m2Pd = m2Resp.getBytes("_pd")
            ?: throw PairingException.ProtocolError("Missing _pd in Pair-Verify M2 response")
        val m2Tlv = Tlv8Codec.decode(m2Pd)
        PairSetupClient.checkPairingError(m2Tlv, isPinStage = false)

        val m2State = m2Tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
        if (m2State != 0x02) {
            throw PairingException.ProtocolError("Unexpected Pair-Verify M2 state: $m2State")
        }
        val atvEphPub = m2Tlv[TlvTag.PublicKey]
            ?: throw PairingException.ProtocolError("Missing PublicKey in Pair-Verify M2")
        val encryptedM2 = m2Tlv[TlvTag.EncryptedData]
            ?: throw PairingException.ProtocolError("Missing EncryptedData in Pair-Verify M2")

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
            throw PairingException.AuthenticationFailed("Failed to decrypt Pair-Verify M2", e)
        }

        val innerM2 = Tlv8Codec.decode(innerM2Bytes)
        val atvIdBytes = innerM2[TlvTag.Identifier]
            ?: throw PairingException.ProtocolError("Missing Identifier in Pair-Verify M2")
        val atvSig = innerM2[TlvTag.Signature]
            ?: throw PairingException.ProtocolError("Missing Signature in Pair-Verify M2")

        val atvId = String(atvIdBytes, Charsets.UTF_8)
        if (atvId != credentials.atvId) {
            throw PairingException.AuthenticationFailed("Apple TV ID mismatch during Pair-Verify")
        }

        val atvInfo = atvEphPub + atvIdBytes + eph.publicKey
        if (!HapCrypto.ed25519Verify(atvLtpk, atvInfo, atvSig)) {
            throw PairingException.AuthenticationFailed("Invalid Apple TV signature in Pair-Verify M2")
        }

        // M3: Sign client proof and encrypt with PV-Msg03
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

        val m4Resp = transport.sendAuthFrame(
            frameType = FrameType.PV_Next,
            payload = opackDict("_pd" to OpackBytes(outerM3)),
            expectedResponseType = FrameType.PV_Next,
            timeoutMs = requestTimeoutMs,
        )
        val m4Pd = m4Resp.getBytes("_pd")
            ?: throw PairingException.ProtocolError("Missing _pd in Pair-Verify M4 response")
        val m4Tlv = Tlv8Codec.decode(m4Pd)
        PairSetupClient.checkPairingError(m4Tlv, isPinStage = false)

        val m4State = m4Tlv[TlvTag.State]?.firstOrNull()?.toInt()?.and(0xFF)
        if (m4State != 0x04) {
            throw PairingException.ProtocolError("Unexpected Pair-Verify M4 state: $m4State")
        }

        // Derive independent session encryption keys and enable encrypted framing.
        val outKey = HapCrypto.hkdfSha512(
            ikm = sharedSecret,
            salt = ByteArray(0),
            info = "ClientEncrypt-main".toByteArray(Charsets.UTF_8),
            length = 32,
        )
        val inKey = HapCrypto.hkdfSha512(
            ikm = sharedSecret,
            salt = ByteArray(0),
            info = "ServerEncrypt-main".toByteArray(Charsets.UTF_8),
            length = 32,
        )

        val cipher = CompanionSessionCipher(outKey32 = outKey, inKey32 = inKey)
        transport.enableEncryption(cipher)
        cipher
    }
}
