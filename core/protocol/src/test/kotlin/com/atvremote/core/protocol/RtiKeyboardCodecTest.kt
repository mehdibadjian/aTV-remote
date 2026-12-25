package com.atvremote.core.protocol

import com.atvremote.core.protocol.companion.RtiKeyboardCodec
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RtiKeyboardCodecTest {
    @Test
    fun `parses NSKeyedArchiver _tiD payload with sessionUUID text and title`() {
        val uuid = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val bplist = FakeAppleTvServer.buildTiDataBplist(uuid, text = "hello world", title = "Search Movies")
        val parsed = RtiKeyboardCodec.parseTextInputData(bplist)
        assertNotNull(parsed)
        assertEquals(uuid, parsed.sessionUuid)
        assertEquals("hello world", parsed.text)
        assertEquals("Search Movies", parsed.title)
    }

    @Test
    fun `builds valid clearText and insertText NSKeyedArchiver payloads including unicode and newline`() {
        val uuid = UUID.fromString("12345678-1234-5678-9abc-def012345678")
        val clearBytes = RtiKeyboardCodec.clearTextPayload(uuid)
        val parsedClear = RtiKeyboardCodec.decodeBplist(clearBytes) as RtiKeyboardCodec.PlistValue.Dict
        assertEquals("NSKeyedArchiver", (parsedClear.entries["\$archiver"] as RtiKeyboardCodec.PlistValue.Str).value)
        val clearObjects = (parsedClear.entries["\$objects"] as RtiKeyboardCodec.PlistValue.Arr).items
        val clearRoot = clearObjects[1] as RtiKeyboardCodec.PlistValue.Dict
        assertEquals(2L, (clearRoot.entries["targetSessionUUID"] as RtiKeyboardCodec.PlistValue.Uid).value)
        val clearUuidObj = clearObjects[2] as RtiKeyboardCodec.PlistValue.Dict
        val uuidBytes = (clearObjects[3] as RtiKeyboardCodec.PlistValue.Data).value
        val bb = ByteBuffer.wrap(uuidBytes).order(ByteOrder.BIG_ENDIAN)
        assertEquals(uuid, UUID(bb.long, bb.long))
        assertEquals(3L, (clearUuidObj.entries["NS.uuidbytes"] as RtiKeyboardCodec.PlistValue.Uid).value)
        val clearKb = clearObjects[5] as RtiKeyboardCodec.PlistValue.Dict
        assertEquals(1024L, (clearKb.entries["backwardDeletionCount"] as RtiKeyboardCodec.PlistValue.IntVal).value)

        // Insert unicode + newline payload.
        val text = "Café résumé\n"
        val insertBytes = RtiKeyboardCodec.insertTextPayload(uuid, text)
        val parsedInsert = RtiKeyboardCodec.decodeBplist(insertBytes) as RtiKeyboardCodec.PlistValue.Dict
        val insertObjects = (parsedInsert.entries["\$objects"] as RtiKeyboardCodec.PlistValue.Arr).items
        assertEquals(text, (insertObjects[6] as RtiKeyboardCodec.PlistValue.Str).value)
    }

    @Test
    fun `round trips bplist00 primitive and container types`() {
        val sample = RtiKeyboardCodec.PlistValue.Dict(
            linkedMapOf(
                "boolT" to RtiKeyboardCodec.PlistValue.Bool(true),
                "boolF" to RtiKeyboardCodec.PlistValue.Bool(false),
                "pos" to RtiKeyboardCodec.PlistValue.IntVal(123456L),
                "neg" to RtiKeyboardCodec.PlistValue.IntVal(-42L),
                "real" to RtiKeyboardCodec.PlistValue.Real(3.14159),
                "ascii" to RtiKeyboardCodec.PlistValue.Str("companion-link-test"),
                "unicode" to RtiKeyboardCodec.PlistValue.Str("こんにちは"),
                "data" to RtiKeyboardCodec.PlistValue.Data(byteArrayOf(1, 2, 3, 4)),
                "arr" to RtiKeyboardCodec.PlistValue.Arr(
                    List(20) { RtiKeyboardCodec.PlistValue.IntVal(it.toLong()) }
                ),
            )
        )
        val encoded = RtiKeyboardCodec.encodeBplist(sample)
        val decoded = RtiKeyboardCodec.decodeBplist(encoded) as RtiKeyboardCodec.PlistValue.Dict
        assertEquals(sample.entries["boolT"], decoded.entries["boolT"])
        assertEquals(sample.entries["boolF"], decoded.entries["boolF"])
        assertEquals(sample.entries["pos"], decoded.entries["pos"])
        assertEquals(sample.entries["neg"], decoded.entries["neg"])
        assertEquals(sample.entries["real"], decoded.entries["real"])
        assertEquals(sample.entries["ascii"], decoded.entries["ascii"])
        assertEquals(sample.entries["unicode"], decoded.entries["unicode"])
        assertContentEquals(
            (sample.entries["data"] as RtiKeyboardCodec.PlistValue.Data).value,
            (decoded.entries["data"] as RtiKeyboardCodec.PlistValue.Data).value,
        )
        assertEquals(sample.entries["arr"], decoded.entries["arr"])
        assertNull(RtiKeyboardCodec.parseTextInputData(byteArrayOf(1, 2, 3)))
    }
}
