package com.atvremote.core.discovery

import com.atvremote.core.discovery.model.PairedAppleTv
import com.atvremote.core.discovery.storage.InMemoryPairedDeviceStore
import com.atvremote.core.discovery.storage.decodePairedDevices
import com.atvremote.core.discovery.storage.encodePairedDevices
import com.atvremote.core.discovery.storage.writeFileAtomically
import com.atvremote.core.protocol.companion.HapCredentials
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PairedDeviceStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun jsonSerializationRoundTripsPairedDevicesAndIgnoresUnknownKeys() {
        val original = listOf(
            sampleDevice(
                id = "atv-1",
                name = "Living Room",
                host = "192.168.1.10",
                port = 49152,
                pairedAt = 1_000L,
                lastConnected = 2_000L,
                pinnedRemoteBleAddress = "AA:BB:CC:DD:EE:FF",
                pinnedRemoteName = "Siri Remote",
            ),
            sampleDevice(
                id = "atv-2",
                name = "Bedroom",
                host = "192.168.1.11",
                port = 49153,
                pairedAt = 1_500L,
                lastConnected = 1_600L,
            ),
        )

        val encoded = encodePairedDevices(original)
        val decoded = decodePairedDevices(encoded)
        assertEquals(original, decoded)

        val withUnknownField = encoded.replaceFirst("\"id\":\"atv-1\"", "\"id\":\"atv-1\",\"futureField\":123")
        assertEquals(original, decodePairedDevices(withUnknownField))
    }

    @Test
    fun saveUpsertsAndDeduplicatesAndSortsByLastConnectedDescending() = runTest {
        val store = InMemoryPairedDeviceStore()
        val older = sampleDevice(id = "a", name = "Bedroom", lastConnected = 1_000L)
        val newer = sampleDevice(id = "b", name = "Living Room", lastConnected = 5_000L)

        store.save(older)
        store.save(newer)
        assertEquals(listOf("b", "a"), store.pairedDevices.value.map { it.id })

        val updatedOlder = older.copy(name = "Master Bedroom", lastConnectedEpochMs = 9_000L)
        store.save(updatedOlder)

        assertEquals(2, store.pairedDevices.value.size)
        assertEquals(listOf("a", "b"), store.pairedDevices.value.map { it.id })
        assertEquals("Master Bedroom", store.pairedDevices.value.first().name)
    }

    @Test
    fun initialListDeduplicatesAndSortsByLastConnectedDescending() {
        val store = InMemoryPairedDeviceStore(
            initial = listOf(
                sampleDevice(id = "a", name = "Old", lastConnected = 100L),
                sampleDevice(id = "b", name = "Middle", lastConnected = 500L),
                sampleDevice(id = "a", name = "Newest", lastConnected = 900L),
            )
        )

        assertEquals(listOf("a", "b"), store.pairedDevices.value.map { it.id })
        assertEquals("Newest", store.pairedDevices.value.first().name)
    }

    @Test
    fun removeDeletesMatchingDeviceOnly() = runTest {
        val store = InMemoryPairedDeviceStore(
            initial = listOf(
                sampleDevice(id = "a", name = "One", lastConnected = 100L),
                sampleDevice(id = "b", name = "Two", lastConnected = 200L),
            )
        )

        store.remove("missing")
        assertEquals(2, store.pairedDevices.value.size)

        store.remove("b")
        assertEquals(listOf("a"), store.pairedDevices.value.map { it.id })
    }

    @Test
    fun updateEndpointChangesHostAndPortOnlyForMatchingDevice() = runTest {
        val store = InMemoryPairedDeviceStore(
            initial = listOf(
                sampleDevice(id = "a", name = "One", host = "192.168.1.10", port = 49152, lastConnected = 200L),
                sampleDevice(id = "b", name = "Two", host = "192.168.1.20", port = 49152, lastConnected = 100L),
            )
        )

        store.updateEndpoint("a", "192.168.1.99", 50000)

        val first = store.pairedDevices.value.first { it.id == "a" }
        val second = store.pairedDevices.value.first { it.id == "b" }
        assertEquals("192.168.1.99", first.host)
        assertEquals(50000, first.port)
        assertEquals("192.168.1.20", second.host)
        assertEquals(49152, second.port)
    }

    @Test
    fun updatePinnedRemoteSetsAndClearsFields() = runTest {
        val store = InMemoryPairedDeviceStore(
            initial = listOf(sampleDevice(id = "a", name = "One", lastConnected = 100L))
        )

        store.updatePinnedRemote("a", "DE:AD:BE:EF:00:01", "Living Room Remote")
        var device = store.pairedDevices.value.single()
        assertEquals("DE:AD:BE:EF:00:01", device.pinnedRemoteBleAddress)
        assertEquals("Living Room Remote", device.pinnedRemoteName)

        store.updatePinnedRemote("a", null, null)
        device = store.pairedDevices.value.single()
        assertNull(device.pinnedRemoteBleAddress)
        assertNull(device.pinnedRemoteName)
    }

    @Test
    fun markLastConnectedUpdatesTimestampAndReSortsList() = runTest {
        var now = 10_000L
        val store = InMemoryPairedDeviceStore(
            initial = listOf(
                sampleDevice(id = "a", name = "Older", lastConnected = 1_000L),
                sampleDevice(id = "b", name = "Newer", lastConnected = 2_000L),
            ),
            clock = { now },
        )

        assertEquals(listOf("b", "a"), store.pairedDevices.value.map { it.id })

        store.markLastConnected("a")
        assertEquals(listOf("a", "b"), store.pairedDevices.value.map { it.id })
        assertEquals(10_000L, store.pairedDevices.value.first().lastConnectedEpochMs)

        now = 20_000L
        store.markLastConnected("non-existent")
        assertEquals(listOf("a", "b"), store.pairedDevices.value.map { it.id })
        assertEquals(10_000L, store.pairedDevices.value.first().lastConnectedEpochMs)
    }

    @Test
    fun writeFileAtomicallyReplacesExistingContentsWithoutLeavingTempFiles() {
        val dir = tempFolder.newFolder("store")
        val target = dir.resolve("paired_apple_tvs.enc")

        writeFileAtomically(target, "first".toByteArray(Charsets.UTF_8))
        assertEquals("first", target.readText(Charsets.UTF_8))

        writeFileAtomically(target, "second-payload".toByteArray(Charsets.UTF_8))
        assertEquals("second-payload", target.readText(Charsets.UTF_8))

        val files = dir.listFiles()?.map { it.name }.orEmpty()
        assertEquals(listOf("paired_apple_tvs.enc"), files)
        assertTrue(target.exists())
    }

    @Test
    fun decodesLegacyJsonWithoutAirPlayFieldsAsNullDefaults() {
        val legacyJson = """
            [
              {
                "id": "atv-legacy",
                "name": "Living Room",
                "host": "192.168.1.10",
                "port": 49152,
                "model": "AppleTV14,1",
                "credentials": {
                  "atvId": "atv-1",
                  "atvLtpkHex": "${"aa".repeat(32)}",
                  "clientId": "client-1",
                  "clientLtskHex": "${"bb".repeat(32)}",
                  "rpId": "rp-1"
                },
                "pairedAtEpochMs": 1000,
                "lastConnectedEpochMs": 2000
              }
            ]
        """.trimIndent()

        val decoded = decodePairedDevices(legacyJson)
        assertEquals(1, decoded.size)
        val device = decoded.single()
        assertEquals("atv-legacy", device.id)
        assertNull(device.pinnedRemoteBleAddress)
        assertNull(device.pinnedRemoteName)
        assertNull(device.airplayPort)
        assertNull(device.airplayCredentials)
    }

    @Test
    fun jsonSerializationRoundTripsAirPlayFields() {
        val airplayCreds = HapCredentials(
            atvId = "ap-atv-1",
            atvLtpkHex = "cc".repeat(32),
            clientId = "ap-client-1",
            clientLtskHex = "dd".repeat(32),
            rpId = "ap-rp-1",
        )
        val original = listOf(
            sampleDevice(
                id = "atv-1",
                name = "Living Room",
                airplayPort = 7000,
                airplayCredentials = airplayCreds,
            )
        )

        val encoded = encodePairedDevices(original)
        val decoded = decodePairedDevices(encoded)
        assertEquals(original, decoded)
        assertEquals(7000, decoded.single().airplayPort)
        assertEquals(airplayCreds, decoded.single().airplayCredentials)
    }

    @Test
    fun updateAirPlayConfigUpdatesOnlyMatchingDevice() = runTest {
        val airplayCreds = HapCredentials(
            atvId = "ap-atv-a",
            atvLtpkHex = "11".repeat(32),
            clientId = "ap-client-a",
            clientLtskHex = "22".repeat(32),
            rpId = "ap-rp-a",
        )
        val store = InMemoryPairedDeviceStore(
            initial = listOf(
                sampleDevice(id = "a", name = "One", lastConnected = 200L),
                sampleDevice(id = "b", name = "Two", lastConnected = 100L),
            )
        )

        store.updateAirPlayConfig("a", 7000, airplayCreds)

        val first = store.pairedDevices.value.first { it.id == "a" }
        val second = store.pairedDevices.value.first { it.id == "b" }
        assertEquals(7000, first.airplayPort)
        assertEquals(airplayCreds, first.airplayCredentials)
        assertNull(second.airplayPort)
        assertNull(second.airplayCredentials)

        // Updating a missing ID leaves existing devices untouched.
        store.updateAirPlayConfig("missing", 7001, airplayCreds)
        assertEquals(7000, store.pairedDevices.value.first { it.id == "a" }.airplayPort)
        assertNull(store.pairedDevices.value.first { it.id == "b" }.airplayPort)

        // Clearing fields sets them back to null.
        store.updateAirPlayConfig("a", null, null)
        val cleared = store.pairedDevices.value.first { it.id == "a" }
        assertNull(cleared.airplayPort)
        assertNull(cleared.airplayCredentials)
    }

    private fun sampleDevice(
        id: String,
        name: String,
        host: String = "192.168.1.10",
        port: Int = 49152,
        model: String? = "AppleTV14,1",
        pairedAt: Long = 1_000L,
        lastConnected: Long = 2_000L,
        pinnedRemoteBleAddress: String? = null,
        pinnedRemoteName: String? = null,
        airplayPort: Int? = null,
        airplayCredentials: HapCredentials? = null,
    ) = PairedAppleTv(
        id = id,
        name = name,
        host = host,
        port = port,
        model = model,
        credentials = HapCredentials(
            atvId = "atv-$id",
            atvLtpkHex = "aa".repeat(32),
            clientId = "client-$id",
            clientLtskHex = "bb".repeat(32),
            rpId = "rp-$id",
        ),
        pairedAtEpochMs = pairedAt,
        lastConnectedEpochMs = lastConnected,
        pinnedRemoteBleAddress = pinnedRemoteBleAddress,
        pinnedRemoteName = pinnedRemoteName,
        airplayPort = airplayPort,
        airplayCredentials = airplayCredentials,
    )
}
