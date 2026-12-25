package com.atvremote.core.protocol.crypto

import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.SecureRandom

data class KeyPairBytes(
    val privateKey: ByteArray,
    val publicKey: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (
            other is KeyPairBytes &&
                privateKey.contentEquals(other.privateKey) &&
                publicKey.contentEquals(other.publicKey)
            )

    override fun hashCode(): Int = 31 * privateKey.contentHashCode() + publicKey.contentHashCode()
}

/**
 * HAP cryptographic primitives using BouncyCastle's lightweight API directly
 * without registering any global JCA provider.
 */
object HapCrypto {
    private val secureRandom = SecureRandom()
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also(secureRandom::nextBytes)

    fun sha512(vararg parts: ByteArray): ByteArray {
        val digest = SHA512Digest()
        for (part in parts) {
            digest.update(part, 0, part.size)
        }
        val out = ByteArray(digest.digestSize)
        digest.doFinal(out, 0)
        return out
    }

    fun hkdfSha512(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        length: Int = 32,
    ): ByteArray {
        val generator = HKDFBytesGenerator(SHA512Digest())
        generator.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(length)
        generator.generateBytes(out, 0, length)
        return out
    }

    fun ed25519Generate(): KeyPairBytes {
        val priv = Ed25519PrivateKeyParameters(secureRandom)
        val pub = priv.generatePublicKey()
        return KeyPairBytes(privateKey = priv.encoded, publicKey = pub.encoded)
    }

    fun ed25519PublicFromPrivate(seed32: ByteArray): ByteArray {
        require(seed32.size == 32) { "Ed25519 private seed must be 32 bytes, got ${seed32.size}" }
        return Ed25519PrivateKeyParameters(seed32, 0).generatePublicKey().encoded
    }

    fun ed25519Sign(seed32: ByteArray, message: ByteArray): ByteArray {
        require(seed32.size == 32) { "Ed25519 private seed must be 32 bytes, got ${seed32.size}" }
        val priv = Ed25519PrivateKeyParameters(seed32, 0)
        val signer = Ed25519Signer()
        signer.init(true, priv)
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun ed25519Verify(pub32: ByteArray, message: ByteArray, sig64: ByteArray): Boolean {
        if (pub32.size != 32 || sig64.size != 64) return false
        return try {
            val pub = Ed25519PublicKeyParameters(pub32, 0)
            val signer = Ed25519Signer()
            signer.init(false, pub)
            signer.update(message, 0, message.size)
            signer.verifySignature(sig64)
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun x25519Generate(): KeyPairBytes {
        val priv = X25519PrivateKeyParameters(secureRandom)
        val pub = priv.generatePublicKey()
        return KeyPairBytes(privateKey = priv.encoded, publicKey = pub.encoded)
    }

    fun x25519SharedSecret(priv32: ByteArray, peerPub32: ByteArray): ByteArray {
        require(priv32.size == 32) { "X25519 private key must be 32 bytes, got ${priv32.size}" }
        require(peerPub32.size == 32) { "X25519 peer public key must be 32 bytes, got ${peerPub32.size}" }
        val priv = X25519PrivateKeyParameters(priv32, 0)
        val pub = X25519PublicKeyParameters(peerPub32, 0)
        val secret = ByteArray(32)
        priv.generateSecret(pub, secret, 0)
        require(secret.any { it.toInt() != 0 }) { "Invalid X25519 public key (all-zero shared secret)" }
        return secret
    }

    fun chacha20Poly1305Encrypt(
        key32: ByteArray,
        nonce12: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray = ByteArray(0),
    ): ByteArray {
        require(key32.size == 32) { "ChaCha20-Poly1305 key must be 32 bytes, got ${key32.size}" }
        require(nonce12.size == 12) { "ChaCha20-Poly1305 nonce must be 12 bytes, got ${nonce12.size}" }
        val cipher = ChaCha20Poly1305()
        cipher.init(true, AEADParameters(KeyParameter(key32), 128, nonce12, aad))
        val out = ByteArray(cipher.getOutputSize(plaintext.size))
        var len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
        len += cipher.doFinal(out, len)
        return if (len == out.size) out else out.copyOf(len)
    }

    fun chacha20Poly1305Decrypt(
        key32: ByteArray,
        nonce12: ByteArray,
        ciphertextWithTag: ByteArray,
        aad: ByteArray = ByteArray(0),
    ): ByteArray {
        require(key32.size == 32) { "ChaCha20-Poly1305 key must be 32 bytes, got ${key32.size}" }
        require(nonce12.size == 12) { "ChaCha20-Poly1305 nonce must be 12 bytes, got ${nonce12.size}" }
        require(ciphertextWithTag.size >= 16) {
            "ChaCha20-Poly1305 ciphertext must be at least 16 bytes (tag), got ${ciphertextWithTag.size}"
        }
        val cipher = ChaCha20Poly1305()
        cipher.init(false, AEADParameters(KeyParameter(key32), 128, nonce12, aad))
        val out = ByteArray(cipher.getOutputSize(ciphertextWithTag.size))
        var len = cipher.processBytes(ciphertextWithTag, 0, ciphertextWithTag.size, out, 0)
        len += cipher.doFinal(out, len)
        return if (len == out.size) out else out.copyOf(len)
    }

    fun labelNonce(label8: String): ByteArray {
        val labelBytes = label8.toByteArray(Charsets.US_ASCII)
        require(labelBytes.size == 8) { "HAP nonce label must be 8 ASCII bytes, got ${labelBytes.size}: '$label8'" }
        val nonce = ByteArray(12)
        System.arraycopy(labelBytes, 0, nonce, 4, 8)
        return nonce
    }

    fun ByteArray.toHex(): String {
        val chars = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }

    fun String.hexToBytes(): ByteArray {
        val clean = this.trim()
        require(clean.length % 2 == 0) { "Hex string must have even length, got ${clean.length}" }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = clean[i * 2].digitToInt(16)
            val lo = clean[i * 2 + 1].digitToInt(16)
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}

fun ByteArray.toHex(): String = with(HapCrypto) { this@toHex.toHex() }

fun String.hexToBytes(): ByteArray = with(HapCrypto) { this@hexToBytes.hexToBytes() }
