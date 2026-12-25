package com.atvremote.core.findremote.ble

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SiriRemoteBleMatcherTest {

    @Test
    fun `pinned address overrides non-Apple and low-confidence ads`() {
        val nonAppleAd = BleAdvertisement(
            address = "11:22:33:44:55:66",
            name = null,
            rssi = -70,
            serviceUuids = emptyList(),
            manufacturerData = emptyMap(),
            timestampMs = 1_000L,
        )

        val candidate = SiriRemoteBleMatcher.classify(
            ad = nonAppleAd,
            pinnedAddress = "11:22:33:44:55:66".lowercase(),
        )

        assertNotNull(candidate)
        assertEquals(RemoteConfidence.Pinned, candidate.confidence)
        assertTrue(candidate.isPinned)
        assertEquals("Pinned Siri Remote", candidate.displayName)
    }

    @Test
    fun `known remote name keywords classify as High confidence`() {
        val names = listOf("Siri Remote", "Living Room Apple TV Remote", "AppleTV Remote 3rd Gen")
        for (name in names) {
            val ad = BleAdvertisement(
                address = "AA:00:00:00:00:01",
                name = name,
                rssi = -60,
                serviceUuids = emptyList(),
                manufacturerData = emptyMap(),
                timestampMs = 2_000L,
            )

            val candidate = SiriRemoteBleMatcher.classify(ad, pinnedAddress = null)
            assertNotNull(candidate, "Expected candidate for name '$name'")
            assertEquals(RemoteConfidence.High, candidate.confidence)
            assertEquals(name, candidate.displayName)
        }
    }

    @Test
    fun `Apple 0x004C with short or full HID 0x1812 UUID classifies as High`() {
        val shortUuidAd = BleAdvertisement(
            address = "AA:00:00:00:00:02",
            name = "   ",
            rssi = -55,
            serviceUuids = listOf("1812"),
            manufacturerData = mapOf(SiriRemoteBleMatcher.APPLE_COMPANY_ID to byteArrayOf(0x12, 0x01, 0x00)),
            timestampMs = 3_000L,
        )
        val shortCandidate = SiriRemoteBleMatcher.classify(shortUuidAd, pinnedAddress = null)
        assertNotNull(shortCandidate)
        assertEquals(RemoteConfidence.High, shortCandidate.confidence)
        assertEquals("Siri Remote", shortCandidate.displayName)
        assertEquals("Find My", shortCandidate.applePayloadType)

        val fullUuidAd = shortUuidAd.copy(
            serviceUuids = listOf("00001812-0000-1000-8000-00805F9B34FB"),
            name = null,
        )
        val fullCandidate = SiriRemoteBleMatcher.classify(fullUuidAd, pinnedAddress = null)
        assertNotNull(fullCandidate)
        assertEquals(RemoteConfidence.High, fullCandidate.confidence)
        assertEquals("Siri Remote", fullCandidate.displayName)
    }

    @Test
    fun `Apple Continuity Find My Nearby Info and Nearby Action classify as Medium`() {
        val cases = listOf(
            0x12.toByte() to "Find My",
            0x10.toByte() to "Nearby Info",
            0x0F.toByte() to "Nearby Action",
        )
        for ((typeByte, label) in cases) {
            val ad = BleAdvertisement(
                address = "AA:00:00:00:00:03",
                name = null,
                rssi = -68,
                serviceUuids = emptyList(),
                manufacturerData = mapOf(
                    SiriRemoteBleMatcher.APPLE_COMPANY_ID to byteArrayOf(typeByte, 0x02, 0x01, 0x02),
                ),
                timestampMs = 4_000L,
            )

            val candidate = SiriRemoteBleMatcher.classify(ad, pinnedAddress = null)
            assertNotNull(candidate)
            assertEquals(RemoteConfidence.Medium, candidate.confidence)
            assertEquals(label, candidate.applePayloadType)
            assertEquals("Apple Device ($label)", candidate.displayName)
        }
    }

    @Test
    fun `multiple TLVs prioritize medium-confidence type even when preceded by another TLV`() {
        val payload = byteArrayOf(
            0x02, 0x01, 0x0A, // iBeacon
            0x12, 0x01, 0x01, // Find My
        )
        val ad = BleAdvertisement(
            address = "AA:00:00:00:00:04",
            name = null,
            rssi = -70,
            serviceUuids = emptyList(),
            manufacturerData = mapOf(SiriRemoteBleMatcher.APPLE_COMPANY_ID to payload),
            timestampMs = 4_500L,
        )

        val candidate = SiriRemoteBleMatcher.classify(ad, pinnedAddress = null)
        assertNotNull(candidate)
        assertEquals(RemoteConfidence.Medium, candidate.confidence)
        assertEquals("Find My", candidate.applePayloadType)
    }

    @Test
    fun `other and unknown Apple 0x004C payloads classify as Low`() {
        val knownLow = mapOf(
            0x09.toByte() to "AirPlay Target",
            0x07.toByte() to "Proximity Pairing",
            0x05.toByte() to "AirDrop",
            0x02.toByte() to "iBeacon",
        )
        for ((typeByte, label) in knownLow) {
            val ad = BleAdvertisement(
                address = "AA:00:00:00:00:05",
                name = null,
                rssi = -80,
                serviceUuids = emptyList(),
                manufacturerData = mapOf(
                    SiriRemoteBleMatcher.APPLE_COMPANY_ID to byteArrayOf(typeByte, 0x00),
                ),
                timestampMs = 5_000L,
            )

            val candidate = SiriRemoteBleMatcher.classify(ad, pinnedAddress = null)
            assertNotNull(candidate)
            assertEquals(RemoteConfidence.Low, candidate.confidence)
            assertEquals(label, candidate.applePayloadType)
            assertEquals("Apple Device ($label)", candidate.displayName)
        }

        val unknownAd = BleAdvertisement(
            address = "AA:00:00:00:00:06",
            name = null,
            rssi = -82,
            serviceUuids = emptyList(),
            manufacturerData = mapOf(
                SiriRemoteBleMatcher.APPLE_COMPANY_ID to byteArrayOf(0x7F, 0x01, 0x42),
            ),
            timestampMs = 5_500L,
        )
        val unknownCandidate = SiriRemoteBleMatcher.classify(unknownAd, pinnedAddress = null)
        assertNotNull(unknownCandidate)
        assertEquals(RemoteConfidence.Low, unknownCandidate.confidence)
        assertNull(unknownCandidate.applePayloadType)
        assertEquals("Apple BLE Device", unknownCandidate.displayName)
    }

    @Test
    fun `non-Apple unrelated device returns null`() {
        val ad = BleAdvertisement(
            address = "DE:AD:BE:EF:00:01",
            name = "Smart Bulb",
            rssi = -60,
            serviceUuids = listOf("0000180f-0000-1000-8000-00805f9b34fb"),
            manufacturerData = mapOf(0x0075 to byteArrayOf(0x01, 0x02, 0x03)),
            timestampMs = 6_000L,
        )

        assertNull(SiriRemoteBleMatcher.classify(ad, pinnedAddress = "AA:BB:CC:DD:EE:01"))
    }

    @Test
    fun `malformed and truncated Apple payloads never throw`() {
        val malformedPayloads = listOf(
            byteArrayOf(),
            byteArrayOf(0x12),
            byteArrayOf(0x12, 0x10, 0x01),
            byteArrayOf(0x10, 0xFF.toByte(), 0x00, 0x01),
            byteArrayOf(0x09, 0x01, 0xAA.toByte(), 0x12, 0x05),
        )
        for (payload in malformedPayloads) {
            val ad = BleAdvertisement(
                address = "AA:00:00:00:00:07",
                name = null,
                rssi = -75,
                serviceUuids = emptyList(),
                manufacturerData = mapOf(SiriRemoteBleMatcher.APPLE_COMPANY_ID to payload),
                timestampMs = 7_000L,
            )

            val candidate = SiriRemoteBleMatcher.classify(ad, pinnedAddress = null)
            assertNotNull(candidate)
            if (payload.contentEquals(byteArrayOf(0x09, 0x01, 0xAA.toByte(), 0x12, 0x05))) {
                // Valid leading AirPlay Target TLV preserved, truncated trailing Find My safely stopped.
                assertEquals("AirPlay Target", candidate.applePayloadType)
                assertEquals(RemoteConfidence.Low, candidate.confidence)
            }
        }
    }

    @Test
    fun `rankCandidates orders by pinned then confidence then RSSI descending`() {
        val lowStrong = candidate("1", RemoteConfidence.Low, rssi = -35, isPinned = false)
        val mediumWeak = candidate("2", RemoteConfidence.Medium, rssi = -80, isPinned = false)
        val mediumStrong = candidate("3", RemoteConfidence.Medium, rssi = -60, isPinned = false)
        val highWeak = candidate("4", RemoteConfidence.High, rssi = -75, isPinned = false)
        val highStrong = candidate("5", RemoteConfidence.High, rssi = -45, isPinned = false)
        val pinnedWeak = candidate("6", RemoteConfidence.Pinned, rssi = -90, isPinned = true)

        val ranked = SiriRemoteBleMatcher.rankCandidates(
            listOf(lowStrong, mediumWeak, highWeak, pinnedWeak, mediumStrong, highStrong),
        )

        assertEquals(listOf("6", "5", "4", "3", "2", "1"), ranked.map { it.address })
    }

    @Test
    fun `BleAdvertisement equals and hashCode compare manufacturer byte contents`() {
        val first = BleAdvertisement(
            address = "AA:BB:CC:DD:EE:01",
            name = "Siri Remote",
            rssi = -50,
            serviceUuids = listOf("1812"),
            manufacturerData = linkedMapOf(
                0x004C to byteArrayOf(0x12, 0x01, 0x02),
                0x0075 to byteArrayOf(0x03, 0x04),
            ),
            timestampMs = 100L,
        )
        val secondSameOrderReversed = BleAdvertisement(
            address = "AA:BB:CC:DD:EE:01",
            name = "Siri Remote",
            rssi = -50,
            serviceUuids = listOf("1812"),
            manufacturerData = linkedMapOf(
                0x0075 to byteArrayOf(0x03, 0x04),
                0x004C to byteArrayOf(0x12, 0x01, 0x02),
            ),
            timestampMs = 100L,
        )
        val differentBytes = BleAdvertisement(
            address = "AA:BB:CC:DD:EE:01",
            name = "Siri Remote",
            rssi = -50,
            serviceUuids = listOf("1812"),
            manufacturerData = mapOf(
                0x004C to byteArrayOf(0x12, 0x01, 0x09),
                0x0075 to byteArrayOf(0x03, 0x04),
            ),
            timestampMs = 100L,
        )

        assertEquals(first, secondSameOrderReversed)
        assertEquals(first.hashCode(), secondSameOrderReversed.hashCode())
        assertNotEquals(first, differentBytes)
    }

    private fun candidate(
        address: String,
        confidence: RemoteConfidence,
        rssi: Int,
        isPinned: Boolean,
    ): DetectedBleCandidate = DetectedBleCandidate(
        address = address,
        displayName = "Device $address",
        rawName = null,
        rssi = rssi,
        confidence = confidence,
        applePayloadType = null,
        lastSeenMs = 1_000L,
        isPinned = isPinned,
    )
}
