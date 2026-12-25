package com.atvremote.core.protocol.crypto

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * RFC 5054 3072-bit SRP-6a client with SHA-512 matching Apple HAP / srptools / pyatv byte encodings.
 */
class Srp6aClient(
    private val username: String = DEFAULT_USERNAME,
    private val pin: String,
    private val privateExponentOverride: BigInteger? = null,
) {
    private val a: BigInteger
    val publicA: BigInteger
    val publicABytes: ByteArray
        get() = minimalBytes(publicA)

    private var computedM1: ByteArray? = null
    private var computedK: ByteArray? = null

    init {
        val exponent = privateExponentOverride ?: generatePrivateExponent()
        require(exponent.signum() > 0) { "SRP private exponent must be positive" }
        a = exponent
        publicA = G.modPow(a, N)
        require(publicA.mod(N) != BigInteger.ZERO) { "SRP public value A mod N must be non-zero" }
    }

    data class ChallengeResult(
        val clientProofM1: ByteArray,
        val sessionKeyK: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean =
            this === other || (
                other is ChallengeResult &&
                    clientProofM1.contentEquals(other.clientProofM1) &&
                    sessionKeyK.contentEquals(other.sessionKeyK)
                )

        override fun hashCode(): Int = 31 * clientProofM1.contentHashCode() + sessionKeyK.contentHashCode()
    }

    fun processChallenge(salt: ByteArray, serverPublicBBytes: ByteArray): ChallengeResult {
        val bVal = BigInteger(1, serverPublicBBytes)
        require(bVal.mod(N) != BigInteger.ZERO) { "Invalid SRP server public key B (B mod N == 0)" }

        val nBytes = minimalBytes(N)
        val k = BigInteger(1, HapCrypto.sha512(nBytes, pad384(G)))
        val userHash = HapCrypto.sha512("$username:$pin".toByteArray(Charsets.UTF_8))
        val x = BigInteger(1, HapCrypto.sha512(salt, userHash))
        val u = BigInteger(1, HapCrypto.sha512(pad384(publicA), pad384(bVal)))
        require(u != BigInteger.ZERO) { "Invalid SRP scrambling parameter u == 0" }

        val v = G.modPow(x, N)
        val kv = k.multiply(v).mod(N)
        val base = bVal.subtract(kv).mod(N).add(N).mod(N)
        val exp = a.add(u.multiply(x))
        val s = base.modPow(exp, N)
        val sessionKey = HapCrypto.sha512(minimalBytes(s))

        val hN = BigInteger(1, HapCrypto.sha512(nBytes))
        val hG = BigInteger(1, HapCrypto.sha512(minimalBytes(G)))
        val hXor = hN.xor(hG)
        val hUser = BigInteger(1, HapCrypto.sha512(username.toByteArray(Charsets.UTF_8)))

        val m1 = HapCrypto.sha512(
            minimalBytes(hXor),
            minimalBytes(hUser),
            salt,
            minimalBytes(publicA),
            minimalBytes(bVal),
            sessionKey,
        )

        computedM1 = m1
        computedK = sessionKey
        return ChallengeResult(clientProofM1 = m1, sessionKeyK = sessionKey)
    }

    fun verifyServerProof(serverProofM2: ByteArray): Boolean {
        val m1 = checkNotNull(computedM1) { "processChallenge must be called before verifyServerProof" }
        val k = checkNotNull(computedK) { "processChallenge must be called before verifyServerProof" }
        val expectedM2 = HapCrypto.sha512(minimalBytes(publicA), m1, k)
        return MessageDigest.isEqual(expectedM2, serverProofM2)
    }

    companion object {
        const val DEFAULT_USERNAME = "Pair-Setup"
        const val GROUP_BYTES = 384

        private val secureRandom = SecureRandom()

        // RFC 5054 Section 5: 3072-bit safe prime (Group 15)
        private val N_HEX = (
            "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1" +
                "29024E088A67CC74020BBEA63B139B22514A08798E3404DD" +
                "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245" +
                "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
                "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D" +
                "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F" +
                "83655D23DCA3AD961C62F356208552BB9ED529077096966D" +
                "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
                "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9" +
                "DE2BCBF6955817183995497CEA956AE515D2261898FA0510" +
                "15728E5A8AAAC42DAD33170D04507A33A85521ABDF1CBA64" +
                "ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7" +
                "ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6B" +
                "F12FFA06D98A0864D87602733EC86A64521F2B18177B200C" +
                "BBE117577A615D6C770988C0BAD946E208E24FA074E5AB31" +
                "43DB5BFCE0FD108E4B82D120A93AD2CAFFFFFFFFFFFFFFFF"
            )

        val N: BigInteger = BigInteger(N_HEX, 16)
        val G: BigInteger = BigInteger.valueOf(5L)

        fun minimalBytes(value: BigInteger): ByteArray {
            if (value.signum() == 0) return byteArrayOf(0)
            require(value.signum() > 0) { "minimalBytes requires a non-negative BigInteger" }
            val raw = value.toByteArray()
            return if (raw.size > 1 && raw[0].toInt() == 0) {
                raw.copyOfRange(1, raw.size)
            } else {
                raw
            }
        }

        fun pad384(value: BigInteger): ByteArray {
            val min = minimalBytes(value)
            require(min.size <= GROUP_BYTES) { "BigInteger exceeds 384 bytes: ${min.size}" }
            if (min.size == GROUP_BYTES) return min
            val out = ByteArray(GROUP_BYTES)
            System.arraycopy(min, 0, out, GROUP_BYTES - min.size, min.size)
            return out
        }

        private fun generatePrivateExponent(): BigInteger {
            while (true) {
                val bytes = ByteArray(32)
                secureRandom.nextBytes(bytes)
                val v = BigInteger(1, bytes)
                if (v.signum() > 0 && v < N) return v
            }
        }
    }
}
