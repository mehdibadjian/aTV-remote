package com.atvremote.core.discovery

import com.atvremote.core.discovery.nsd.TxtRecordParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TxtRecordParserTest {

    @Test
    fun parsesFullAppleTvCompanionTxtRecord() {
        val attributes = mapOf<String, ByteArray?>(
            "rpMd" to "AppleTV14,1".toByteArray(Charsets.UTF_8),
            "rpVr" to "530.1".toByteArray(Charsets.UTF_8),
            "rpFl" to "0x20000".toByteArray(Charsets.UTF_8),
            "rpBA" to "AA:BB:CC:DD:EE:FF".toByteArray(Charsets.UTF_8),
            "rpMac" to "11:22:33:44:55:66".toByteArray(Charsets.UTF_8),
        )

        val parsed = TxtRecordParser.parse(attributes)

        assertEquals("AppleTV14,1", parsed.model)
        assertEquals("530.1", parsed.rapportVersion)
        assertEquals("0x20000", parsed.flags)
        assertEquals("AA:BB:CC:DD:EE:FF", parsed.bluetoothAddress)
        assertEquals("11:22:33:44:55:66", parsed.macAddress)
        assertTrue(parsed.isAppleTvModel)
    }

    @Test
    fun performsCaseInsensitiveKeyLookupAndTrimsPadding() {
        val attributes = mapOf<String, ByteArray?>(
            "rpmd" to "  appletv11,1\u0000 ".toByteArray(Charsets.UTF_8),
            "RPVR" to "430.1".toByteArray(Charsets.UTF_8),
            "rpfl" to "0x1".toByteArray(Charsets.UTF_8),
            "rpba" to "01:02:03:04:05:06".toByteArray(Charsets.UTF_8),
            "RPMAC" to "AA-BB-CC-DD-EE-FF".toByteArray(Charsets.UTF_8),
        )

        val parsed = TxtRecordParser.parse(attributes)

        assertEquals("appletv11,1", parsed.model)
        assertEquals("430.1", parsed.rapportVersion)
        assertEquals("0x1", parsed.flags)
        assertEquals("01:02:03:04:05:06", parsed.bluetoothAddress)
        assertEquals("AA-BB-CC-DD-EE-FF", parsed.macAddress)
        assertTrue(parsed.isAppleTvModel)
    }

    @Test
    fun fallsBackToCaseInsensitiveKeyWhenExactKeyIsNull() {
        val attributes = mapOf<String, ByteArray?>(
            "rpMd" to null,
            "rpmd" to "AppleTV6,2".toByteArray(Charsets.UTF_8),
        )

        val parsed = TxtRecordParser.parse(attributes)

        assertEquals("AppleTV6,2", parsed.model)
        assertTrue(parsed.isAppleTvModel)
    }

    @Test
    fun marksNonAppleTvAndMissingModelsAsFalse() {
        val nonAppleTv = TxtRecordParser.parse(
            mapOf(
                "rpMd" to "MacBookPro18,1".toByteArray(Charsets.UTF_8),
                "rpVr" to "".toByteArray(Charsets.UTF_8),
                "rpFl" to "   ".toByteArray(Charsets.UTF_8),
                "rpBA" to null,
            )
        )
        assertEquals("MacBookPro18,1", nonAppleTv.model)
        assertNull(nonAppleTv.rapportVersion)
        assertNull(nonAppleTv.flags)
        assertNull(nonAppleTv.bluetoothAddress)
        assertNull(nonAppleTv.macAddress)
        assertFalse(nonAppleTv.isAppleTvModel)

        val empty = TxtRecordParser.parse(emptyMap())
        assertNull(empty.model)
        assertNull(empty.rapportVersion)
        assertNull(empty.flags)
        assertNull(empty.bluetoothAddress)
        assertNull(empty.macAddress)
        assertFalse(empty.isAppleTvModel)
    }
}
