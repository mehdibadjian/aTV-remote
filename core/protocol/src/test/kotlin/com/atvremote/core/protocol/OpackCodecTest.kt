package com.atvremote.core.protocol

import com.atvremote.core.protocol.opack.OpackArray
import com.atvremote.core.protocol.opack.OpackBool
import com.atvremote.core.protocol.opack.OpackBytes
import com.atvremote.core.protocol.opack.OpackCodec
import com.atvremote.core.protocol.opack.OpackDict
import com.atvremote.core.protocol.opack.OpackException
import com.atvremote.core.protocol.opack.OpackFloat32
import com.atvremote.core.protocol.opack.OpackFloat64
import com.atvremote.core.protocol.opack.OpackInt
import com.atvremote.core.protocol.opack.OpackNull
import com.atvremote.core.protocol.opack.OpackString
import com.atvremote.core.protocol.opack.OpackUuid
import com.atvremote.core.protocol.opack.getArray
import com.atvremote.core.protocol.opack.getBool
import com.atvremote.core.protocol.opack.getBytes
import com.atvremote.core.protocol.opack.getDict
import com.atvremote.core.protocol.opack.getInt
import com.atvremote.core.protocol.opack.getString
import com.atvremote.core.protocol.opack.opackArray
import com.atvremote.core.protocol.opack.opackDict
import org.junit.Test
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OpackCodecTest {
    @Test
    fun `round trips single byte primitives and exact opcodes`() {
        assertContentEquals(byteArrayOf(0x01), OpackCodec.encode(OpackBool(true)))
        assertContentEquals(byteArrayOf(0x02), OpackCodec.encode(OpackBool(false)))
        assertContentEquals(byteArrayOf(0x04), OpackCodec.encode(OpackNull))
        assertContentEquals(byteArrayOf(0x07), OpackCodec.encode(OpackInt(-1)))
        assertContentEquals(byteArrayOf(0x08), OpackCodec.encode(OpackInt(0)))
        assertContentEquals(byteArrayOf(0x2F), OpackCodec.encode(OpackInt(39)))

        assertEquals(OpackBool(true), OpackCodec.decode(byteArrayOf(0x01)))
        assertEquals(OpackBool(false), OpackCodec.decode(byteArrayOf(0x02)))
        assertEquals(OpackNull, OpackCodec.decode(byteArrayOf(0x04)))
        assertEquals(OpackInt(-1), OpackCodec.decode(byteArrayOf(0x07)))
        assertEquals(OpackInt(0), OpackCodec.decode(byteArrayOf(0x08)))
        assertEquals(OpackInt(39), OpackCodec.decode(byteArrayOf(0x2F)))
    }

    @Test
    fun `encodes and decodes multi byte integers negatives floats and uuid`() {
        val values = listOf(
            OpackInt(40L),
            OpackInt(255L),
            OpackInt(256L),
            OpackInt(65535L),
            OpackInt(65536L),
            OpackInt(0xFFFFFFFFL),
            OpackInt(0x100000000L),
            OpackInt(-2L),
            OpackInt(-123456789L),
            OpackInt(Long.MIN_VALUE),
            OpackInt(Long.MAX_VALUE),
            OpackFloat32(3.5f),
            OpackFloat64(1000.25),
            OpackUuid(UUID.fromString("12345678-9abc-def0-1234-56789abcdef0")),
        )
        for (v in values) {
            val encoded = OpackCodec.encode(v)
            val decoded = OpackCodec.decode(encoded, requireFullConsumption = true)
            assertEquals(v, decoded, "Failed round-trip for $v")
        }

        // Verify explicit sizeHint encoding (e.g. 4-byte LE int for 42).
        val hinted = OpackCodec.encode(OpackInt(42L, sizeHint = 4))
        assertContentEquals(byteArrayOf(0x32, 0x2A, 0x00, 0x00, 0x00), hinted)
        assertEquals(OpackInt(42L), OpackCodec.decode(hinted))

        // Verify opcode 0x06 (absolute mach time, 8 bytes LE).
        val absTimeBytes = byteArrayOf(0x06, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)
        assertEquals(OpackInt(0x0807060504030201L), OpackCodec.decode(absTimeBytes))
    }

    @Test
    fun `handles string and bytes length asymmetry and null terminated strings`() {
        val emptyStr = OpackCodec.encode(OpackString(""))
        assertContentEquals(byteArrayOf(0x40), emptyStr)
        assertEquals(OpackString(""), OpackCodec.decode(emptyStr))

        val str33 = "a".repeat(33)
        val encStr33 = OpackCodec.encode(OpackString(str33))
        assertEquals(0x61, encStr33[0].toInt() and 0xFF)
        assertEquals(33, encStr33[1].toInt() and 0xFF)
        assertEquals(OpackString(str33), OpackCodec.decode(encStr33))

        val strUtf8 = "Hello 世界 🌍"
        assertEquals(OpackString(strUtf8), OpackCodec.decode(OpackCodec.encode(OpackString(strUtf8))))

        val str300 = "x".repeat(300)
        val encStr300 = OpackCodec.encode(OpackString(str300))
        assertEquals(0x62, encStr300[0].toInt() and 0xFF)
        assertEquals(OpackString(str300), OpackCodec.decode(encStr300))

        // Null-terminated UTF-8 string (0x6F).
        val nullTerm = byteArrayOf(0x6F, 'h'.code.toByte(), 'i'.code.toByte(), 0x00)
        assertEquals(OpackString("hi"), OpackCodec.decode(nullTerm, requireFullConsumption = true))

        // 0x63: 3-byte LE string length.
        val str3LenBytes = byteArrayOf(0x63, 0x03, 0x00, 0x00, 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte())
        assertEquals(OpackString("abc"), OpackCodec.decode(str3LenBytes, requireFullConsumption = true))

        // Raw bytes asymmetry: 0x91 = 1 byte len, 0x92 = 2 byte len, 0x93 = 4 byte len!
        val bytes300 = ByteArray(300) { (it and 0xFF).toByte() }
        val encBytes300 = OpackCodec.encode(OpackBytes(bytes300))
        assertEquals(0x92, encBytes300[0].toInt() and 0xFF)
        assertEquals(OpackBytes(bytes300), OpackCodec.decode(encBytes300))

        val bytes70000 = ByteArray(70_000) { (it * 3 and 0xFF).toByte() }
        val encBytes70000 = OpackCodec.encode(OpackBytes(bytes70000))
        assertEquals(0x93, encBytes70000[0].toInt() and 0xFF)
        // Confirm 4-byte LE length header (1 + 4 + 70000).
        assertEquals(70_005, encBytes70000.size)
        assertEquals(OpackBytes(bytes70000), OpackCodec.decode(encBytes70000))

        // Verify 0x94 (8-byte LE length) decodes properly.
        val bytes8Len = byteArrayOf(0x94.toByte(), 0x02, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xCA.toByte(), 0xFE.toByte())
        assertEquals(OpackBytes(byteArrayOf(0xCA.toByte(), 0xFE.toByte())), OpackCodec.decode(bytes8Len))
    }

    @Test
    fun `deduplicates repeated strings and bytes using pointer table`() {
        val dupBytes = byteArrayOf(1, 2, 3, 4, 5)
        val arr = opackArray(
            OpackString("alpha"),
            OpackBool(true), // must NOT enter object table
            OpackNull,       // must NOT enter object table
            OpackInt(5),     // must NOT enter object table
            OpackString(""), // 1-byte empty string must NOT enter object table
            OpackBytes(dupBytes),
            OpackString("alpha"), // should encode as 0xA0
            OpackBytes(byteArrayOf(1, 2, 3, 4, 5)), // distinct ByteArray with equal contents -> 0xA1
        )
        val encoded = OpackCodec.encode(arr)
        assertTrue(encoded.contains(0xA0.toByte()), "Expected inline pointer 0xA0 for repeated string")
        assertTrue(encoded.contains(0xA1.toByte()), "Expected inline pointer 0xA1 for repeated bytes")
        assertEquals(arr, OpackCodec.decode(encoded, requireFullConsumption = true))
    }

    @Test
    fun `deduplicates beyond 32 objects using extended pointer opcodes`() {
        val items = mutableListOf<com.atvremote.core.protocol.opack.OpackValue>()
        repeat(40) { i -> items.add(OpackString("item_$i")) }
        // Repeat index 35 -> should emit 0xC1 0x23.
        items.add(OpackString("item_35"))
        val arr = OpackArray(items)
        val encoded = OpackCodec.encode(arr)
        // Endless array marker 0xDF ... terminator 0x03.
        assertEquals(0xDF, encoded.first().toInt() and 0xFF)
        assertEquals(0x03, encoded.last().toInt() and 0xFF)
        // Check 0xC1 35 exists right before terminator.
        assertEquals(0xC1, encoded[encoded.size - 3].toInt() and 0xFF)
        assertEquals(35, encoded[encoded.size - 2].toInt() and 0xFF)
        assertEquals(arr, OpackCodec.decode(encoded, requireFullConsumption = true))
    }

    @Test
    fun `encodes and decodes inline and endless dicts with helper accessors`() {
        val entries = LinkedHashMap<com.atvremote.core.protocol.opack.OpackValue, com.atvremote.core.protocol.opack.OpackValue>()
        repeat(16) { i -> entries[OpackString("k$i")] = OpackInt(i.toLong()) }
        val bigDict = OpackDict(entries)
        val encBig = OpackCodec.encode(bigDict)
        assertEquals(0xEF, encBig.first().toInt() and 0xFF)
        assertEquals(0x03, encBig.last().toInt() and 0xFF)
        assertEquals(bigDict, OpackCodec.decode(encBig, requireFullConsumption = true))

        val nested = opackDict(
            "name" to OpackString("aTV"),
            "count" to OpackInt(42),
            "flag" to OpackBool(true),
            "blob" to OpackBytes(byteArrayOf(9, 8, 7)),
            "sub" to opackDict("ok" to OpackBool(false)),
            "list" to opackArray(OpackString("one"), OpackString("two")),
        )
        val decoded = OpackCodec.decode(OpackCodec.encode(nested)) as OpackDict
        assertEquals("aTV", decoded.getString("name"))
        assertEquals(42L, decoded.getInt("count"))
        assertEquals(true, decoded.getBool("flag"))
        assertContentEquals(byteArrayOf(9, 8, 7), decoded.getBytes("blob"))
        assertEquals(false, decoded.getDict("sub")?.getBool("ok"))
        assertEquals(2, decoded.getArray("list")?.items?.size)
    }

    @Test
    fun `rejects truncated data and invalid pointers`() {
        assertFailsWith<OpackException> { OpackCodec.decode(byteArrayOf()) }
        assertFailsWith<OpackException> { OpackCodec.decode(byteArrayOf(0xA0.toByte())) }
        assertFailsWith<OpackException> { OpackCodec.decode(byteArrayOf(0xDF.toByte(), 0x01)) }
        assertFailsWith<OpackException> { OpackCodec.decode(byteArrayOf(0x45, 'a'.code.toByte())) }
        assertFailsWith<OpackException> { OpackCodec.decode(byteArrayOf(0x6F, 'a'.code.toByte())) }
    }
}
