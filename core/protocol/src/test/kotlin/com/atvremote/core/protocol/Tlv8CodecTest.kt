package com.atvremote.core.protocol

import com.atvremote.core.protocol.tlv8.HapErrorCode
import com.atvremote.core.protocol.tlv8.Tlv8Codec
import com.atvremote.core.protocol.tlv8.TlvTag
import com.atvremote.core.protocol.tlv8.get
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class Tlv8CodecTest {
    @Test
    fun `fragments values larger than 255 bytes and reassembles on decode`() {
        val srpPubKey = ByteArray(384) { (it * 7 and 0xFF).toByte() }
        val encoded = Tlv8Codec.encode(
            listOf(
                TlvTag.State.code to byteArrayOf(0x03),
                TlvTag.PublicKey.code to srpPubKey,
                TlvTag.Proof.code to ByteArray(64) { it.toByte() },
            )
        )
        // State (3) + PublicKey chunk 1 (2+255) + chunk 2 (2+129) + Proof (2+64)
        assertEquals(3 + 257 + 131 + 66, encoded.size)
        assertEquals(TlvTag.PublicKey.code, encoded[3].toInt() and 0xFF)
        assertEquals(255, encoded[4].toInt() and 0xFF)
        assertEquals(TlvTag.PublicKey.code, encoded[260].toInt() and 0xFF)
        assertEquals(129, encoded[261].toInt() and 0xFF)

        val decoded = Tlv8Codec.decode(encoded)
        assertContentEquals(byteArrayOf(0x03), decoded[TlvTag.State])
        assertContentEquals(srpPubKey, decoded[TlvTag.PublicKey])
        assertContentEquals(ByteArray(64) { it.toByte() }, decoded[TlvTag.Proof])
    }

    @Test
    fun `handles empty values and repeated tags`() {
        val encoded = Tlv8Codec.encodeTags(
            TlvTag.Name to byteArrayOf(),
            TlvTag.Salt to byteArrayOf(1, 2, 3),
            TlvTag.Salt to byteArrayOf(4, 5),
        )
        assertContentEquals(byteArrayOf(0x11, 0x00, 0x02, 0x03, 1, 2, 3, 0x02, 0x02, 4, 5), encoded)
        val decoded = Tlv8Codec.decode(encoded)
        assertContentEquals(byteArrayOf(), decoded[TlvTag.Name])
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5), decoded[TlvTag.Salt])
    }

    @Test
    fun `maps hap error codes and rejects truncated buffers`() {
        assertEquals(HapErrorCode.Authentication, HapErrorCode.fromCode(0x02))
        assertEquals(HapErrorCode.BackOff, HapErrorCode.fromCode(0x03))
        assertEquals(HapErrorCode.Busy, HapErrorCode.fromCode(0x07))
        assertNull(HapErrorCode.fromCode(0x99))

        assertFailsWith<IllegalArgumentException> { Tlv8Codec.decode(byteArrayOf(0x01)) }
        assertFailsWith<IllegalArgumentException> { Tlv8Codec.decode(byteArrayOf(0x01, 0x04, 0xAA.toByte())) }
    }
}
