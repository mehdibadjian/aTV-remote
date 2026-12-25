package com.atvremote.core.protocol

import com.atvremote.core.protocol.crypto.HapCrypto
import com.atvremote.core.protocol.crypto.Srp6aClient
import java.math.BigInteger
import java.security.MessageDigest

/**
 * RFC 5054 3072-bit SRP-6a server verifier for tests and [FakeAppleTvServer].
 */
class Srp6aServer(
    private val username: String = Srp6aClient.DEFAULT_USERNAME,
    pin: String,
    val salt: ByteArray = HapCrypto.randomBytes(16),
    privateExponentOverride: BigInteger? = null,
) {
    private val n = Srp6aClient.N
    private val g = Srp6aClient.G
    private val k: BigInteger
    private val v: BigInteger
    private val b: BigInteger
    val publicB: BigInteger
    val publicBBytes: ByteArray
        get() = Srp6aClient.minimalBytes(publicB)

    init {
        val nBytes = Srp6aClient.minimalBytes(n)
        k = BigInteger(1, HapCrypto.sha512(nBytes, Srp6aClient.pad384(g)))
        val userHash = HapCrypto.sha512("$username:$pin".toByteArray(Charsets.UTF_8))
        val x = BigInteger(1, HapCrypto.sha512(salt, userHash))
        v = g.modPow(x, n)
        b = privateExponentOverride ?: BigInteger(1, HapCrypto.randomBytes(32)).coerceAtLeast(BigInteger.ONE)
        publicB = k.multiply(v).add(g.modPow(b, n)).mod(n)
    }

    data class VerifyResult(
        val verified: Boolean,
        val serverProofM2: ByteArray,
        val sessionKeyK: ByteArray,
    )

    fun verifyClientProof(clientPublicABytes: ByteArray, clientProofM1: ByteArray): VerifyResult {
        val aVal = BigInteger(1, clientPublicABytes)
        require(aVal.mod(n) != BigInteger.ZERO) { "Invalid client public value A" }

        val u = BigInteger(1, HapCrypto.sha512(Srp6aClient.pad384(aVal), Srp6aClient.pad384(publicB)))
        val s = aVal.multiply(v.modPow(u, n)).mod(n).modPow(b, n)
        val sessionKey = HapCrypto.sha512(Srp6aClient.minimalBytes(s))

        val nBytes = Srp6aClient.minimalBytes(n)
        val hN = BigInteger(1, HapCrypto.sha512(nBytes))
        val hG = BigInteger(1, HapCrypto.sha512(Srp6aClient.minimalBytes(g)))
        val hXor = hN.xor(hG)
        val hUser = BigInteger(1, HapCrypto.sha512(username.toByteArray(Charsets.UTF_8)))

        val expectedM1 = HapCrypto.sha512(
            Srp6aClient.minimalBytes(hXor),
            Srp6aClient.minimalBytes(hUser),
            salt,
            Srp6aClient.minimalBytes(aVal),
            Srp6aClient.minimalBytes(publicB),
            sessionKey,
        )

        val ok = MessageDigest.isEqual(expectedM1, clientProofM1)
        val m2 = HapCrypto.sha512(Srp6aClient.minimalBytes(aVal), expectedM1, sessionKey)
        return VerifyResult(verified = ok, serverProofM2 = m2, sessionKeyK = sessionKey)
    }
}
