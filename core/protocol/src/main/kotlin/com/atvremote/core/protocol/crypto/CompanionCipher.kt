package com.atvremote.core.protocol.crypto

/**
 * Stateful Companion Link session cipher with independent 64-bit unsigned little-endian
 * send and receive nonce counters encoded into bytes 0..7 of a 12-byte ChaCha20-Poly1305 nonce.
 */
class CompanionSessionCipher(
    outKey32: ByteArray,
    inKey32: ByteArray,
) {
    private val outKey: ByteArray
    private val inKey: ByteArray
    private var outCounter: Long = 0L
    private var inCounter: Long = 0L

    init {
        require(outKey32.size == 32) { "outKey32 must be 32 bytes, got ${outKey32.size}" }
        require(inKey32.size == 32) { "inKey32 must be 32 bytes, got ${inKey32.size}" }
        outKey = outKey32.copyOf()
        inKey = inKey32.copyOf()
    }

    @Synchronized
    fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val nonce = counterToNonce12(outCounter)
        val ciphertext = HapCrypto.chacha20Poly1305Encrypt(outKey, nonce, plaintext, aad)
        check(outCounter != -1L) { "Outbound nonce counter exhausted" }
        outCounter++
        return ciphertext
    }

    @Synchronized
    fun decrypt(ciphertextWithTag: ByteArray, aad: ByteArray): ByteArray {
        val nonce = counterToNonce12(inCounter)
        val plaintext = HapCrypto.chacha20Poly1305Decrypt(inKey, nonce, ciphertextWithTag, aad)
        check(inCounter != -1L) { "Inbound nonce counter exhausted" }
        inCounter++
        return plaintext
    }

    private fun counterToNonce12(counter: Long): ByteArray {
        val nonce = ByteArray(12)
        for (i in 0 until 8) {
            nonce[i] = ((counter ushr (i * 8)) and 0xFFL).toByte()
        }
        return nonce
    }
}
