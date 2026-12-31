package com.atvremote.core.airplay

import com.atvremote.core.protocol.crypto.HapCrypto
import org.bouncycastle.crypto.InvalidCipherTextException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HapControlCipherTest {
    @Test
    fun `single block encrypt decrypt round trip`() {
        val secret = HapCrypto.randomBytes(32)
        val client = HapControlCipher.fromSharedSecret(secret, isServer = false)
        val server = HapControlCipher.fromSharedSecret(secret, isServer = true)

        val plaintext = "GET /info HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray(Charsets.UTF_8)
        val encrypted = client.encrypt(plaintext)
        assertEquals(2 + plaintext.size + HapControlCipher.TAG_SIZE, encrypted.size)

        val decrypted = server.decryptAll(encrypted)
        assertContentEquals(plaintext, decrypted)
    }

    @Test
    fun `multi block payload over 2500 bytes splits into 1024-byte frames`() {
        val secret = HapCrypto.randomBytes(64)
        val client = HapControlCipher.fromSharedSecret(secret, isServer = false)
        val server = HapControlCipher.fromSharedSecret(secret, isServer = true)

        val plaintext = HapCrypto.randomBytes(2505) // 1024 + 1024 + 457
        val encrypted = client.encrypt(plaintext)
        val expectedFramedSize = plaintext.size + 3 * (2 + HapControlCipher.TAG_SIZE)
        assertEquals(expectedFramedSize, encrypted.size)

        val decrypted = server.decryptAll(encrypted)
        assertContentEquals(plaintext, decrypted)
    }

    @Test
    fun `bidirectional independent counters across multiple messages`() {
        val secret = HapCrypto.randomBytes(32)
        val client = HapControlCipher.fromSharedSecret(secret, isServer = false)
        val server = HapControlCipher.fromSharedSecret(secret, isServer = true)

        for (i in 1..5) {
            val c2s = "client-msg-$i".toByteArray()
            val s2c = "server-msg-$i".toByteArray()

            assertContentEquals(c2s, server.decryptAll(client.encrypt(c2s)))
            assertContentEquals(s2c, client.decryptAll(server.encrypt(s2c)))
        }
    }

    @Test
    fun `tampered tag or ciphertext is rejected`() {
        val secret = HapCrypto.randomBytes(32)
        val client = HapControlCipher.fromSharedSecret(secret, isServer = false)
        val server = HapControlCipher.fromSharedSecret(secret, isServer = true)

        val encrypted = client.encrypt("secret AirPlay command".toByteArray())
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 0xFF).toByte()

        assertFailsWith<InvalidCipherTextException> {
            server.decryptAll(encrypted)
        }
    }

    @Test
    fun `events channel cipher uses inverted read-write HKDF keys distinct from control channel`() {
        val secret = HapCrypto.randomBytes(32)
        val eventClient = HapControlCipher.fromEventsSharedSecret(secret, isServer = false)
        val eventServer = HapControlCipher.fromEventsSharedSecret(secret, isServer = true)
        val controlClient = HapControlCipher.fromSharedSecret(secret, isServer = false)

        val serverPush = "POST /event RTSP/1.0\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        val clientAck = "RTSP/1.0 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII)

        val encryptedPush = eventServer.encrypt(serverPush)
        assertContentEquals(serverPush, eventClient.decryptAll(encryptedPush))

        val encryptedAck = eventClient.encrypt(clientAck)
        assertContentEquals(clientAck, eventServer.decryptAll(encryptedAck))

        assertFailsWith<InvalidCipherTextException> {
            controlClient.decryptAll(encryptedPush)
        }
    }
}
