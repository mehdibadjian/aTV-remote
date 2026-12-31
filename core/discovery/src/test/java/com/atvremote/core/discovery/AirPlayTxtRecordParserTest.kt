package com.atvremote.core.discovery

import com.atvremote.core.discovery.nsd.AirPlayTxtRecordParser
import com.atvremote.core.discovery.nsd.DiscoveredAirPlayDevice
import com.atvremote.core.discovery.nsd.filterAndSortAirPlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AirPlayTxtRecordParserTest {

    @Test
    fun parsesAppleTv4kTxtRecord() {
        val attributes = mapOf<String, ByteArray?>(
            "deviceid" to "AA:BB:CC:DD:EE:FF".toByteArray(Charsets.UTF_8),
            "model" to "AppleTV14,1".toByteArray(Charsets.UTF_8),
            "srcvers" to "770.8.1".toByteArray(Charsets.UTF_8),
            "protovers" to "1.1".toByteArray(Charsets.UTF_8),
            "features" to "0x5A7FDFD5,0x3C155FDE".toByteArray(Charsets.UTF_8),
            "flags" to "0x18644".toByteArray(Charsets.UTF_8),
            "pk" to "0123456789abcdef".toByteArray(Charsets.UTF_8),
            "pi" to "11111111-2222-3333-4444-555555555555".toByteArray(Charsets.UTF_8),
            "osvers" to "18.2".toByteArray(Charsets.UTF_8),
            "acl" to "0".toByteArray(Charsets.UTF_8),
        )

        val parsed = AirPlayTxtRecordParser.parse(attributes)

        assertEquals("AA:BB:CC:DD:EE:FF", parsed.deviceId)
        assertEquals("AppleTV14,1", parsed.model)
        assertEquals("770.8.1", parsed.sourceVersion)
        assertEquals("1.1", parsed.protocolVersion)
        assertEquals((0x3C155FDEL shl 32) or 0x5A7FDFD5L, parsed.features)
        assertEquals(0x18644L, parsed.flags)
        assertEquals("0123456789abcdef", parsed.publicKey)
        assertEquals("11111111-2222-3333-4444-555555555555", parsed.pairingIdentity)
        assertEquals("18.2", parsed.osVersion)
        assertEquals(0, parsed.accessControlLevel)
        assertTrue(parsed.isAppleTvModel)
        assertTrue(parsed.supportsVideo)
        assertFalse(parsed.supportsPhoto)
        assertTrue(parsed.supportsAudio)
        assertTrue(parsed.supportsTransientPairing)
        assertTrue(parsed.supportsNormalPairing)
        assertTrue(parsed.pinRequired)
        assertFalse(parsed.passwordRequired)
    }

    @Test
    fun parsesHomePodTxtRecordAsNonAppleTvAudioTarget() {
        val attributes = mapOf<String, ByteArray?>(
            "deviceid" to "11:22:33:44:55:66".toByteArray(Charsets.UTF_8),
            "model" to "AudioAccessory6,1".toByteArray(Charsets.UTF_8),
            "srcvers" to "770.8.1".toByteArray(Charsets.UTF_8),
            "features" to "0x4A7FCA00,0x3C356BD0".toByteArray(Charsets.UTF_8),
            "flags" to "0x4".toByteArray(Charsets.UTF_8),
        )

        val parsed = AirPlayTxtRecordParser.parse(attributes)

        assertEquals("11:22:33:44:55:66", parsed.deviceId)
        assertEquals("AudioAccessory6,1", parsed.model)
        assertEquals((0x3C356BD0L shl 32) or 0x4A7FCA00L, parsed.features)
        assertEquals(0x4L, parsed.flags)
        assertFalse(parsed.isAppleTvModel)
        assertFalse(parsed.supportsVideo)
        assertFalse(parsed.supportsPhoto)
        assertTrue(parsed.supportsAudio)
        assertTrue(parsed.supportsTransientPairing)
        assertTrue(parsed.supportsNormalPairing)
        assertFalse(parsed.pinRequired)
        assertFalse(parsed.passwordRequired)
    }

    @Test
    fun parsesSingleWordHexAndDecimalMasksAndHandlesUnsignedHighBits() {
        assertEquals(0x203L, AirPlayTxtRecordParser.parseFeaturesMask("0x203"))
        assertEquals(0x203L, AirPlayTxtRecordParser.parseFeaturesMask("0X203"))
        assertEquals(515L, AirPlayTxtRecordParser.parseFeaturesMask("515"))
        assertEquals(
            (0x80000000L shl 32) or 0x80000000L,
            AirPlayTxtRecordParser.parseFeaturesMask("0x80000000,0x80000000"),
        )
        assertEquals(Long.MIN_VALUE, AirPlayTxtRecordParser.parseFeaturesMask("0x8000000000000000"))

        assertEquals(0x288L, AirPlayTxtRecordParser.parseFlagsMask("0x288"))
        assertEquals(648L, AirPlayTxtRecordParser.parseFlagsMask("648"))
    }

    @Test
    fun returnsZeroSafelyOnMalformedOrBlankFeatureAndFlagMasks() {
        val malformedInputs = listOf(
            null,
            "",
            "   ",
            "0x",
            "0xZZZ",
            "not-a-mask",
            "-1",
            "0x1,",
            ",0x2",
            "0x1,bad",
            "0x1,0x2,0x3",
        )

        for (input in malformedInputs) {
            assertEquals("features for '$input'", 0L, AirPlayTxtRecordParser.parseFeaturesMask(input))
            assertEquals("flags for '$input'", 0L, AirPlayTxtRecordParser.parseFlagsMask(input))
        }

        val parsed = AirPlayTxtRecordParser.parse(
            mapOf(
                "features" to "invalid".toByteArray(Charsets.UTF_8),
                "flags" to "0xnope".toByteArray(Charsets.UTF_8),
                "acl" to "bad".toByteArray(Charsets.UTF_8),
            )
        )
        assertEquals(0L, parsed.features)
        assertEquals(0L, parsed.flags)
        assertNull(parsed.accessControlLevel)
        assertFalse(parsed.supportsVideo)
        assertFalse(parsed.supportsPhoto)
        assertFalse(parsed.supportsAudio)
        assertFalse(parsed.supportsTransientPairing)
        assertFalse(parsed.supportsNormalPairing)
        assertFalse(parsed.pinRequired)
        assertFalse(parsed.passwordRequired)
        assertFalse(parsed.isAppleTvModel)
    }

    @Test
    fun evaluatesFlagBitsForPinAndPasswordRequirements() {
        val pinBit3 = AirPlayTxtRecordParser.parse(
            mapOf("flags" to "0x8".toByteArray(Charsets.UTF_8))
        )
        assertTrue(pinBit3.pinRequired)
        assertFalse(pinBit3.passwordRequired)

        val pinBit9 = AirPlayTxtRecordParser.parse(
            mapOf("flags" to "0x200".toByteArray(Charsets.UTF_8))
        )
        assertTrue(pinBit9.pinRequired)
        assertFalse(pinBit9.passwordRequired)

        val passwordBit7 = AirPlayTxtRecordParser.parse(
            mapOf("flags" to "0x80".toByteArray(Charsets.UTF_8))
        )
        assertFalse(passwordBit7.pinRequired)
        assertTrue(passwordBit7.passwordRequired)

        val both = AirPlayTxtRecordParser.parse(
            mapOf("flags" to "0x288".toByteArray(Charsets.UTF_8))
        )
        assertTrue(both.pinRequired)
        assertTrue(both.passwordRequired)

        val neither = AirPlayTxtRecordParser.parse(
            mapOf("flags" to "0x4".toByteArray(Charsets.UTF_8))
        )
        assertFalse(neither.pinRequired)
        assertFalse(neither.passwordRequired)
    }

    @Test
    fun performsCaseInsensitiveKeyLookupAndTrimsPadding() {
        val attributes = mapOf<String, ByteArray?>(
            "deviceid" to null,
            "DEVICEID" to "  AA:BB:CC:DD:EE:FF\u0000 ".toByteArray(Charsets.UTF_8),
            "Model" to "  appletv11,1\u0000 ".toByteArray(Charsets.UTF_8),
            "SRCVERS" to "600.1".toByteArray(Charsets.UTF_8),
            "ProtoVers" to "1.1".toByteArray(Charsets.UTF_8),
            "FEATURES" to "0x3".toByteArray(Charsets.UTF_8),
            "Flags" to "0x88".toByteArray(Charsets.UTF_8),
            "PK" to "deadbeef".toByteArray(Charsets.UTF_8),
            "PI" to "pi-uuid".toByteArray(Charsets.UTF_8),
            "OsVers" to "17.5".toByteArray(Charsets.UTF_8),
            "ACL" to "2".toByteArray(Charsets.UTF_8),
        )

        val parsed = AirPlayTxtRecordParser.parse(attributes)

        assertEquals("AA:BB:CC:DD:EE:FF", parsed.deviceId)
        assertEquals("appletv11,1", parsed.model)
        assertEquals("600.1", parsed.sourceVersion)
        assertEquals("1.1", parsed.protocolVersion)
        assertEquals(3L, parsed.features)
        assertEquals(0x88L, parsed.flags)
        assertEquals("deadbeef", parsed.publicKey)
        assertEquals("pi-uuid", parsed.pairingIdentity)
        assertEquals("17.5", parsed.osVersion)
        assertEquals(2, parsed.accessControlLevel)
        assertTrue(parsed.isAppleTvModel)
        assertTrue(parsed.supportsVideo)
        assertTrue(parsed.supportsPhoto)
        assertTrue(parsed.pinRequired)
        assertTrue(parsed.passwordRequired)
    }

    @Test
    fun filtersAndSortsAirPlayDevicesAppleTvFirstThenNameThenId() {
        val devices = listOf(
            airPlayDevice(id = "hp-1", name = "Kitchen HomePod", model = "AudioAccessory6,1", isAppleTvModel = false),
            airPlayDevice(id = "atv-b", name = "living room", model = "AppleTV14,1", isAppleTvModel = true),
            airPlayDevice(id = "atv-2", name = "Bedroom", model = "AppleTV11,1", isAppleTvModel = true),
            airPlayDevice(id = "atv-1", name = "Bedroom", model = "AppleTV11,1", isAppleTvModel = true),
        )

        val all = devices.filterAndSortAirPlay(includeNonAppleTv = true)
        assertEquals(listOf("atv-1", "atv-2", "atv-b", "hp-1"), all.map { it.id })

        val appleTvOnly = devices.filterAndSortAirPlay(includeNonAppleTv = false)
        assertEquals(listOf("atv-1", "atv-2", "atv-b"), appleTvOnly.map { it.id })
    }

    private fun airPlayDevice(
        id: String,
        name: String,
        model: String?,
        isAppleTvModel: Boolean,
    ) = DiscoveredAirPlayDevice(
        id = id,
        name = name,
        host = "192.168.1.50",
        port = 7000,
        model = model,
        deviceId = null,
        sourceVersion = null,
        features = 0L,
        flags = 0L,
        isAppleTvModel = isAppleTvModel,
        supportsVideo = isAppleTvModel,
        supportsPhoto = false,
        supportsAudio = true,
        supportsTransientPairing = true,
        supportsNormalPairing = true,
        pinRequired = false,
        passwordRequired = false,
    )
}
