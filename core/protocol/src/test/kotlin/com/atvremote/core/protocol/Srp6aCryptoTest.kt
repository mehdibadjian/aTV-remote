package com.atvremote.core.protocol

import com.atvremote.core.protocol.crypto.CompanionSessionCipher
import com.atvremote.core.protocol.crypto.HapCrypto
import com.atvremote.core.protocol.crypto.Srp6aClient
import com.atvremote.core.protocol.crypto.hexToBytes
import com.atvremote.core.protocol.crypto.toHex
import org.bouncycastle.crypto.InvalidCipherTextException
import org.junit.Test
import java.math.BigInteger
import java.security.Security
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Srp6aCryptoTest {
    @Test
    fun `does not register global BouncyCastle JCA provider`() {
        val kp = HapCrypto.ed25519Generate()
        val sig = HapCrypto.ed25519Sign(kp.privateKey, "hello".toByteArray())
        assertTrue(HapCrypto.ed25519Verify(kp.publicKey, "hello".toByteArray(), sig))
        assertNull(Security.getProvider("BC"), "BC provider must not be globally registered")
    }

    @Test
    fun `verifies RFC 5054 3072 bit prime is a safe prime`() {
        val n = Srp6aClient.N
        assertEquals(3072, n.bitLength())
        assertEquals(384, Srp6aClient.minimalBytes(n).size)
        assertTrue(n.isProbablePrime(50), "N must be prime")
        val q = n.subtract(BigInteger.ONE).shiftRight(1)
        assertTrue(q.isProbablePrime(50), "(N-1)/2 must be prime")
    }

    @Test
    fun `SRP-6a handshake succeeds for correct PIN and rejects wrong PIN`() {
        val server = Srp6aServer(pin = "4815")
        val client = Srp6aClient(pin = "4815")
        val clientRes = client.processChallenge(server.salt, server.publicBBytes)
        val serverRes = server.verifyClientProof(client.publicABytes, clientRes.clientProofM1)

        assertTrue(serverRes.verified)
        assertContentEquals(clientRes.sessionKeyK, serverRes.sessionKeyK)
        assertTrue(client.verifyServerProof(serverRes.serverProofM2))

        // Wrong PIN must fail verification.
        val badClient = Srp6aClient(pin = "0000")
        val badRes = badClient.processChallenge(server.salt, server.publicBBytes)
        val badServerRes = server.verifyClientProof(badClient.publicABytes, badRes.clientProofM1)
        assertFalse(badServerRes.verified)
        assertFalse(badClient.verifyServerProof(badServerRes.serverProofM2))
    }

    @Test
    fun `Ed25519 X25519 HKDF ChaCha20Poly1305 and labelNonce work correctly`() {
        val ed = HapCrypto.ed25519Generate()
        val msg = "pair-setup-test".toByteArray()
        val sig = HapCrypto.ed25519Sign(ed.privateKey, msg)
        assertTrue(HapCrypto.ed25519Verify(ed.publicKey, msg, sig))
        assertFalse(HapCrypto.ed25519Verify(ed.publicKey, "tampered".toByteArray(), sig))
        assertContentEquals(ed.publicKey, HapCrypto.ed25519PublicFromPrivate(ed.privateKey))

        val x1 = HapCrypto.x25519Generate()
        val x2 = HapCrypto.x25519Generate()
        val s1 = HapCrypto.x25519SharedSecret(x1.privateKey, x2.publicKey)
        val s2 = HapCrypto.x25519SharedSecret(x2.privateKey, x1.publicKey)
        assertContentEquals(s1, s2)

        val key = HapCrypto.hkdfSha512(s1, "salt".toByteArray(), "info".toByteArray(), 32)
        val nonce = HapCrypto.labelNonce("PS-Msg05")
        assertContentEquals(byteArrayOf(0, 0, 0, 0) + "PS-Msg05".toByteArray(), nonce)

        val aad = byteArrayOf(0x08, 0x00, 0x00, 0x15)
        val pt = "hello".toByteArray()
        val ct = HapCrypto.chacha20Poly1305Encrypt(key, nonce, pt, aad)
        assertEquals(pt.size + 16, ct.size)
        assertContentEquals(pt, HapCrypto.chacha20Poly1305Decrypt(key, nonce, ct, aad))

        assertFailsWith<InvalidCipherTextException> {
            HapCrypto.chacha20Poly1305Decrypt(key, nonce, ct, byteArrayOf(0x08, 0x00, 0x00, 0x14))
        }

        // Hex helpers round-trip.
        assertContentEquals(key, key.toHex().hexToBytes())
    }

    @Test
    fun `CompanionSessionCipher increments independent send and receive counters`() {
        val c2s = HapCrypto.randomBytes(32)
        val s2c = HapCrypto.randomBytes(32)
        val client = CompanionSessionCipher(outKey32 = c2s, inKey32 = s2c)
        val server = CompanionSessionCipher(outKey32 = s2c, inKey32 = c2s)

        repeat(5) { i ->
            val aad = byteArrayOf(0x08, 0x00, 0x00, i.toByte())
            val msg = "client-msg-$i".toByteArray()
            val ct = client.encrypt(msg, aad)
            assertContentEquals(msg, server.decrypt(ct, aad))
        }
        repeat(3) { i ->
            val aad = byteArrayOf(0x08, 0x00, 0x00, (10 + i).toByte())
            val msg = "server-msg-$i".toByteArray()
            val ct = server.encrypt(msg, aad)
            assertContentEquals(msg, client.decrypt(ct, aad))
        }
    }
}
