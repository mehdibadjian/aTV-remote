package com.atvremote.core.discovery.storage

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class KeystoreCrypto(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) {
    private val keyLock = Any()

    fun encrypt(plaintext: ByteArray): ByteArray {
        val (iv, ciphertext) = try {
            encryptOnce(getOrCreateKey(), plaintext)
        } catch (_: KeyPermanentlyInvalidatedException) {
            recreateKey()
            encryptOnce(getOrCreateKey(), plaintext)
        }

        require(iv.size in 1..MAX_IV_LENGTH_BYTE) { "Unexpected GCM IV size: ${iv.size}" }
        return ByteArray(1 + iv.size + ciphertext.size).apply {
            this[0] = iv.size.toByte()
            System.arraycopy(iv, 0, this, 1, iv.size)
            System.arraycopy(ciphertext, 0, this, 1 + iv.size, ciphertext.size)
        }
    }

    fun decrypt(payload: ByteArray): ByteArray {
        if (payload.size <= 1) {
            throw GeneralSecurityException("Encrypted payload is truncated")
        }
        val ivLength = payload[0].toInt() and 0xFF
        if (ivLength <= 0 || payload.size <= 1 + ivLength) {
            throw GeneralSecurityException("Invalid IV length in encrypted payload: $ivLength")
        }
        val iv = payload.copyOfRange(1, 1 + ivLength)
        val ciphertext = payload.copyOfRange(1 + ivLength, payload.size)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getExistingKey(), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun encryptOnce(key: SecretKey, plaintext: ByteArray): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return cipher.iv to cipher.doFinal(plaintext)
    }

    private fun getExistingKey(): SecretKey = synchronized(keyLock) {
        val keyStore = loadKeyStore()
        val key = keyStore.getKey(keyAlias, null) as? SecretKey
            ?: throw GeneralSecurityException("Keystore key '$keyAlias' not found")
        key
    }

    private fun getOrCreateKey(): SecretKey = synchronized(keyLock) {
        val keyStore = loadKeyStore()
        val existing = try {
            keyStore.getKey(keyAlias, null) as? SecretKey
        } catch (_: UnrecoverableKeyException) {
            keyStore.deleteEntry(keyAlias)
            null
        }
        existing ?: generateKey()
    }

    private fun recreateKey() = synchronized(keyLock) {
        val keyStore = loadKeyStore()
        if (keyStore.containsAlias(keyAlias)) {
            keyStore.deleteEntry(keyAlias)
        }
        generateKey()
    }

    private fun generateKey(): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_SIZE_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun loadKeyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    companion object {
        const val DEFAULT_KEY_ALIAS = "atv_remote_paired_devices_key"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_SIZE_BITS = 256
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val MAX_IV_LENGTH_BYTE = 0xFF
    }
}
