package com.atvremote.core.airplay

import com.atvremote.core.protocol.crypto.HapCrypto
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * Stateful HAP HTTP control-channel ChaCha20-Poly1305 framing cipher.
 *
 * Frame layout: `uint16_le length || ciphertext[length] || tag[16]`.
 * AAD is the 2-byte little-endian plaintext length, and the 12-byte nonce is
 * `[0, 0, 0, 0] || uint64_le counter++`.
 */
class HapControlCipher(
    writeKey32: ByteArray,
    readKey32: ByteArray,
) {
    private val writeKey: ByteArray
    private val readKey: ByteArray
    private var writeCounter: Long = 0L
    private var readCounter: Long = 0L
    private val writeLock = Any()
    private val readLock = Any()

    init {
        require(writeKey32.size == 32) { "writeKey32 must be 32 bytes, got ${writeKey32.size}" }
        require(readKey32.size == 32) { "readKey32 must be 32 bytes, got ${readKey32.size}" }
        writeKey = writeKey32.copyOf()
        readKey = readKey32.copyOf()
    }

    fun encrypt(plaintext: ByteArray): ByteArray = synchronized(writeLock) {
        if (plaintext.isEmpty()) return@synchronized ByteArray(0)
        val out = ByteArrayOutputStream(plaintext.size + ((plaintext.size / MAX_BLOCK_SIZE) + 1) * (2 + TAG_SIZE))
        var offset = 0
        while (offset < plaintext.size) {
            val chunkSize = minOf(MAX_BLOCK_SIZE, plaintext.size - offset)
            val chunk = plaintext.copyOfRange(offset, offset + chunkSize)
            val aad = lengthToLe16(chunkSize)
            val nonce = counterToNonce12(writeCounter)
            val ciphertextWithTag = HapCrypto.chacha20Poly1305Encrypt(writeKey, nonce, chunk, aad)
            check(writeCounter != -1L) { "HAP control write nonce counter exhausted" }
            writeCounter++
            out.write(aad)
            out.write(ciphertextWithTag)
            offset += chunkSize
        }
        out.toByteArray()
    }

    fun decryptStream(input: InputStream, outputBuffer: ByteArrayOutputStream): Boolean = synchronized(readLock) {
        val b0 = input.read()
        if (b0 < 0) return@synchronized false
        val b1 = input.read()
        if (b1 < 0) throw EOFException("Truncated HAP control block length header")

        val length = (b0 and 0xFF) or ((b1 and 0xFF) shl 8)
        if (length !in 0..MAX_BLOCK_SIZE) {
            throw IOException("Invalid HAP control block length: $length (max $MAX_BLOCK_SIZE)")
        }

        val encryptedWithTag = readExact(input, length + TAG_SIZE)
        val aad = byteArrayOf(b0.toByte(), b1.toByte())
        val nonce = counterToNonce12(readCounter)
        val plaintext = HapCrypto.chacha20Poly1305Decrypt(readKey, nonce, encryptedWithTag, aad)
        check(readCounter != -1L) { "HAP control read nonce counter exhausted" }
        readCounter++
        outputBuffer.write(plaintext)
        true
    }

    fun decryptAll(framedBytes: ByteArray): ByteArray {
        val input = ByteArrayInputStream(framedBytes)
        val out = ByteArrayOutputStream()
        while (decryptStream(input, out)) {
            // Drain all framed blocks.
        }
        return out.toByteArray()
    }

    private fun lengthToLe16(length: Int): ByteArray = byteArrayOf(
        (length and 0xFF).toByte(),
        ((length ushr 8) and 0xFF).toByte(),
    )

    private fun counterToNonce12(counter: Long): ByteArray {
        val nonce = ByteArray(12)
        for (i in 0 until 8) {
            nonce[4 + i] = ((counter ushr (i * 8)) and 0xFFL).toByte()
        }
        return nonce
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) {
                throw EOFException("Truncated HAP control block body: expected $count bytes, got $offset")
            }
            offset += read
        }
        return buffer
    }

    companion object {
        const val MAX_BLOCK_SIZE = 1024
        const val TAG_SIZE = 16

        fun fromSharedSecret(sharedSecret: ByteArray, isServer: Boolean = false): HapControlCipher {
            require(sharedSecret.isNotEmpty()) { "sharedSecret must not be empty" }
            val salt = "Control-Salt".toByteArray(Charsets.UTF_8)
            val clientWriteKey = HapCrypto.hkdfSha512(
                ikm = sharedSecret,
                salt = salt,
                info = "Control-Write-Encryption-Key".toByteArray(Charsets.UTF_8),
                length = 32,
            )
            val clientReadKey = HapCrypto.hkdfSha512(
                ikm = sharedSecret,
                salt = salt,
                info = "Control-Read-Encryption-Key".toByteArray(Charsets.UTF_8),
                length = 32,
            )
            return if (isServer) {
                HapControlCipher(writeKey32 = clientReadKey, readKey32 = clientWriteKey)
            } else {
                HapControlCipher(writeKey32 = clientWriteKey, readKey32 = clientReadKey)
            }
        }

        fun fromEventsSharedSecret(sharedSecret: ByteArray, isServer: Boolean = false): HapControlCipher {
            require(sharedSecret.isNotEmpty()) { "sharedSecret must not be empty" }
            val salt = "Events-Salt".toByteArray(Charsets.UTF_8)
            // Receiver writes with Events-Write-Encryption-Key, so client writes with
            // Events-Read-Encryption-Key and reads with Events-Write-Encryption-Key.
            val clientWriteKey = HapCrypto.hkdfSha512(
                ikm = sharedSecret,
                salt = salt,
                info = "Events-Read-Encryption-Key".toByteArray(Charsets.UTF_8),
                length = 32,
            )
            val clientReadKey = HapCrypto.hkdfSha512(
                ikm = sharedSecret,
                salt = salt,
                info = "Events-Write-Encryption-Key".toByteArray(Charsets.UTF_8),
                length = 32,
            )
            return if (isServer) {
                HapControlCipher(writeKey32 = clientReadKey, readKey32 = clientWriteKey)
            } else {
                HapControlCipher(writeKey32 = clientWriteKey, readKey32 = clientReadKey)
            }
        }
    }
}
