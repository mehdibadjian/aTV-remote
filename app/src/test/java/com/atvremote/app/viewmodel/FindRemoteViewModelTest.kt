package com.atvremote.app.viewmodel

import com.atvremote.core.discovery.model.PairedAppleTv
import com.atvremote.core.discovery.storage.InMemoryPairedDeviceStore
import com.atvremote.core.findremote.ble.BleAdvertisement
import com.atvremote.core.findremote.ble.BleScanState
import com.atvremote.core.findremote.ble.FindRemoteScanner
import com.atvremote.core.findremote.ble.RemoteConfidence
import com.atvremote.core.findremote.ble.SimulatedFindRemoteScanner
import com.atvremote.core.findremote.ble.SiriRemoteBleMatcher
import com.atvremote.core.findremote.proximity.ProximityZone
import com.atvremote.core.protocol.companion.HapCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class FindRemoteViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun scanningEmitsProximityUpdates() = runTest(testDispatcher) {
        var now = 1_000L
        val liveScanner = FakeFindRemoteScanner()
        val demoScanner = FakeFindRemoteScanner()
        val store = InMemoryPairedDeviceStore()
        val viewModel = FindRemoteViewModel(
            scanner = liveScanner,
            demoScanner = demoScanner,
            pairedDeviceStore = store,
            nowMs = { now },
        )

        try {
            viewModel.start()
            runCurrent()

            assertEquals(BleScanState.Scanning, viewModel.uiState.value.scanState)
            assertEquals(ProximityZone.Searching, viewModel.uiState.value.proximity.zone)

            liveScanner.emit(siriRemoteAd(address = "11:22:33:44:55:66", rssi = -44, timestampMs = now))
            runCurrent()

            val state = viewModel.uiState.value
            assertEquals(ProximityZone.Here, state.proximity.zone)
            assertNotNull(state.proximity.smoothedRssi)
            assertEquals(-44f, state.proximity.smoothedRssi)
            assertNotNull(state.proximity.hapticIntervalMs)
            assertEquals("11:22:33:44:55:66", state.lockedCandidate?.address)
        } finally {
            viewModel.stop()
        }
    }

    @Test
    fun autoLocksOntoHighestConfidenceCandidate() = runTest(testDispatcher) {
        val now = 2_000L
        val liveScanner = FakeFindRemoteScanner()
        val viewModel = FindRemoteViewModel(
            scanner = liveScanner,
            demoScanner = FakeFindRemoteScanner(),
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            nowMs = { now },
        )

        try {
            viewModel.start()
            runCurrent()

            // Medium confidence device with stronger RSSI arrives first.
            liveScanner.emit(
                nearbyInfoAd(address = "AA:00:00:00:00:02", rssi = -42, timestampMs = now),
            )
            runCurrent()
            assertEquals("AA:00:00:00:00:02", viewModel.uiState.value.lockedCandidate?.address)
            assertEquals(RemoteConfidence.Medium, viewModel.uiState.value.lockedCandidate?.confidence)

            // High confidence Siri Remote with weaker RSSI should steal the auto-lock.
            liveScanner.emit(
                siriRemoteAd(address = "AA:00:00:00:00:01", rssi = -68, timestampMs = now),
            )
            runCurrent()

            val state = viewModel.uiState.value
            assertEquals(2, state.candidates.size)
            assertEquals("AA:00:00:00:00:01", state.lockedCandidate?.address)
            assertEquals(RemoteConfidence.High, state.lockedCandidate?.confidence)
            assertEquals(ProximityZone.Near, state.proximity.zone)
        } finally {
            viewModel.stop()
        }
    }

    @Test
    fun pinningAndUnpinningPersistToPairedDeviceStore() = runTest(testDispatcher) {
        val now = 5_000L
        val appleTv = sampleAppleTv(id = "living-room-tv")
        val store = InMemoryPairedDeviceStore(initial = listOf(appleTv))
        val liveScanner = FakeFindRemoteScanner()
        val viewModel = FindRemoteViewModel(
            scanner = liveScanner,
            demoScanner = FakeFindRemoteScanner(),
            pairedDeviceStore = store,
            nowMs = { now },
        )

        try {
            viewModel.setActiveDevice(appleTv)
            viewModel.start()
            runCurrent()

            liveScanner.emit(siriRemoteAd(address = "AA:00:00:00:00:01", rssi = -45, timestampMs = now))
            liveScanner.emit(nearbyInfoAd(address = "AA:00:00:00:00:02", rssi = -70, timestampMs = now))
            runCurrent()

            val mediumCandidate = viewModel.uiState.value.candidates.first { it.address == "AA:00:00:00:00:02" }
            viewModel.setShowCandidatePicker(true)
            viewModel.pinCandidate(mediumCandidate)
            runCurrent()

            // Pin persists in store and locks radar onto the pinned candidate despite weaker signal.
            val persistedAfterPin = store.pairedDevices.value.first { it.id == appleTv.id }
            assertEquals("AA:00:00:00:00:02", persistedAfterPin.pinnedRemoteBleAddress)
            assertEquals(mediumCandidate.displayName, persistedAfterPin.pinnedRemoteName)
            assertEquals("AA:00:00:00:00:02", viewModel.uiState.value.lockedCandidate?.address)
            assertTrue(viewModel.uiState.value.lockedCandidate?.isPinned == true)
            assertEquals(RemoteConfidence.Pinned, viewModel.uiState.value.lockedCandidate?.confidence)
            assertFalse(viewModel.uiState.value.showCandidatePicker)

            // Unpin clears persistence and restores auto-lock to the High-confidence remote.
            viewModel.unpinRemote()
            runCurrent()

            val persistedAfterUnpin = store.pairedDevices.value.first { it.id == appleTv.id }
            assertNull(persistedAfterUnpin.pinnedRemoteBleAddress)
            assertNull(persistedAfterUnpin.pinnedRemoteName)
            assertNull(viewModel.uiState.value.pinnedAddress)
            assertEquals("AA:00:00:00:00:01", viewModel.uiState.value.lockedCandidate?.address)
        } finally {
            viewModel.stop()
        }
    }

    @Test
    fun demoModeToggleSwapsScannersCleanly() = runTest(testDispatcher) {
        val now = 10_000L
        val liveScanner = FakeFindRemoteScanner()
        val demoScanner = FakeFindRemoteScanner()
        val viewModel = FindRemoteViewModel(
            scanner = liveScanner,
            demoScanner = demoScanner,
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            nowMs = { now },
        )

        try {
            viewModel.start()
            runCurrent()

            liveScanner.emit(siriRemoteAd(address = "11:11:11:11:11:11", rssi = -50, timestampMs = now))
            runCurrent()
            assertEquals(1, liveScanner.startCalls)
            assertEquals(0, demoScanner.startCalls)
            assertEquals(1, viewModel.uiState.value.candidates.size)

            val stopsBeforeToggle = liveScanner.stopCalls
            viewModel.setDemoMode(true)
            runCurrent()

            assertTrue(viewModel.uiState.value.useDemoMode)
            assertTrue(liveScanner.stopCalls > stopsBeforeToggle)
            assertEquals(1, demoScanner.startCalls)
            assertTrue(viewModel.uiState.value.candidates.isEmpty())
            assertNull(viewModel.uiState.value.lockedCandidate)
            assertEquals(ProximityZone.Searching, viewModel.uiState.value.proximity.zone)

            demoScanner.emit(siriRemoteAd(address = "22:22:22:22:22:22", rssi = -60, timestampMs = now))
            runCurrent()
            assertEquals("22:22:22:22:22:22", viewModel.uiState.value.lockedCandidate?.address)

            val demoStopsBeforeToggle = demoScanner.stopCalls
            viewModel.setDemoMode(false)
            runCurrent()

            assertFalse(viewModel.uiState.value.useDemoMode)
            assertTrue(demoScanner.stopCalls > demoStopsBeforeToggle)
            assertEquals(2, liveScanner.startCalls)
            assertTrue(viewModel.uiState.value.candidates.isEmpty())
        } finally {
            viewModel.stop()
        }
    }

    @Test
    fun staleSignalDecaysToSearchingAndPrunesOnlyUnpinnedCandidates() = runTest(testDispatcher) {
        var now = 1_000L
        val appleTv = sampleAppleTv(id = "bedroom-tv", pinnedAddress = "AA:00:00:00:00:01")
        val liveScanner = FakeFindRemoteScanner()
        val viewModel = FindRemoteViewModel(
            scanner = liveScanner,
            demoScanner = FakeFindRemoteScanner(),
            pairedDeviceStore = InMemoryPairedDeviceStore(initial = listOf(appleTv)),
            nowMs = { now },
        )

        try {
            viewModel.setActiveDevice(appleTv)
            viewModel.start()
            runCurrent()

            liveScanner.emit(siriRemoteAd(address = "AA:00:00:00:00:01", rssi = -44, timestampMs = now))
            liveScanner.emit(nearbyInfoAd(address = "AA:00:00:00:00:02", rssi = -65, timestampMs = now))
            runCurrent()

            assertEquals(ProximityZone.Here, viewModel.uiState.value.proximity.zone)
            assertEquals(2, viewModel.uiState.value.candidates.size)

            // Advance past 5s stale signal threshold.
            now += 6_000L
            advanceTimeBy(1_000L)
            runCurrent()

            assertEquals(ProximityZone.Searching, viewModel.uiState.value.proximity.zone)
            assertNull(viewModel.uiState.value.proximity.smoothedRssi)
            assertEquals(2, viewModel.uiState.value.candidates.size)

            // Advance past 15s candidate prune threshold.
            now += 10_000L
            advanceTimeBy(1_000L)
            runCurrent()

            val remaining = viewModel.uiState.value.candidates
            assertEquals(1, remaining.size)
            assertEquals("AA:00:00:00:00:01", remaining.first().address)
            assertTrue(remaining.first().isPinned)
        } finally {
            viewModel.stop()
        }
    }

    @Test
    fun stopCleansUpActiveScanningJob() = runTest(testDispatcher) {
        val liveScanner = FakeFindRemoteScanner()
        val demoScanner = FakeFindRemoteScanner()
        val viewModel = FindRemoteViewModel(
            scanner = liveScanner,
            demoScanner = demoScanner,
            pairedDeviceStore = InMemoryPairedDeviceStore(),
        )

        viewModel.start()
        runCurrent()
        assertTrue(liveScanner.isCollecting)
        assertEquals(BleScanState.Scanning, viewModel.uiState.value.scanState)

        viewModel.stop()
        runCurrent()

        assertFalse(liveScanner.isCollecting)
        assertTrue(liveScanner.stopCalls > 0)
        assertEquals(BleScanState.Idle, viewModel.uiState.value.scanState)
    }

    @Test
    fun simulatedDemoScannerProducesProximityUpdates() = runTest(testDispatcher) {
        var now = 0L
        val simulatedScanner = SimulatedFindRemoteScanner(
            stepDelayMs = 10L,
            nowMs = { now },
        )
        val viewModel = FindRemoteViewModel(
            scanner = FakeFindRemoteScanner(),
            demoScanner = simulatedScanner,
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            nowMs = { now },
        )

        try {
            viewModel.setDemoMode(true)
            viewModel.start()

            repeat(8) {
                now += 10L
                advanceTimeBy(10L)
                runCurrent()
            }

            val state = viewModel.uiState.value
            assertTrue(state.useDemoMode)
            assertEquals(BleScanState.Scanning, state.scanState)
            assertNotNull(state.lockedCandidate)
            assertEquals(SimulatedFindRemoteScanner.DEMO_REMOTE_ADDRESS, state.lockedCandidate?.address)
            assertNotNull(state.proximity.smoothedRssi)
            assertTrue(state.candidates.size >= 2)
        } finally {
            viewModel.stop()
        }
    }

    private fun siriRemoteAd(address: String, rssi: Int, timestampMs: Long) = BleAdvertisement(
        address = address,
        name = "Siri Remote",
        rssi = rssi,
        serviceUuids = listOf(SiriRemoteBleMatcher.HID_SERVICE_UUID_FULL),
        manufacturerData = mapOf(
            SiriRemoteBleMatcher.APPLE_COMPANY_ID to byteArrayOf(0x12, 0x02, 0x00, 0x01),
        ),
        timestampMs = timestampMs,
    )

    private fun nearbyInfoAd(address: String, rssi: Int, timestampMs: Long) = BleAdvertisement(
        address = address,
        name = null,
        rssi = rssi,
        serviceUuids = emptyList(),
        manufacturerData = mapOf(
            SiriRemoteBleMatcher.APPLE_COMPANY_ID to byteArrayOf(0x10, 0x03, 0x01, 0x02, 0x03),
        ),
        timestampMs = timestampMs,
    )

    private fun sampleAppleTv(
        id: String,
        pinnedAddress: String? = null,
        pinnedName: String? = null,
    ) = PairedAppleTv(
        id = id,
        name = "Apple TV",
        host = "192.168.1.42",
        port = 49152,
        model = "AppleTV14,1",
        credentials = HapCredentials(
            atvId = "atv-id",
            atvLtpkHex = "00",
            clientId = "client-id",
            clientLtskHex = "11",
            rpId = "rp-id",
        ),
        pairedAtEpochMs = 1_000L,
        lastConnectedEpochMs = 1_000L,
        pinnedRemoteBleAddress = pinnedAddress,
        pinnedRemoteName = pinnedName,
    )

    private class FakeFindRemoteScanner(
        private val permissions: List<String> = listOf("android.permission.BLUETOOTH_SCAN"),
        var permissionsGranted: Boolean = true,
    ) : FindRemoteScanner {
        private val _scanState = MutableStateFlow<BleScanState>(BleScanState.Idle)
        override val scanState: StateFlow<BleScanState> = _scanState.asStateFlow()

        private val advertisements = MutableSharedFlow<BleAdvertisement>(extraBufferCapacity = 32)
        var startCalls = 0
            private set
        var stopCalls = 0
            private set
        var isCollecting = false
            private set

        override fun requiredPermissions(): List<String> = permissions

        override fun hasRequiredPermissions(): Boolean = permissionsGranted

        override fun startScanning(): Flow<BleAdvertisement> {
            startCalls += 1
            if (!permissionsGranted) {
                _scanState.value = BleScanState.PermissionRequired(permissions)
                return MutableSharedFlow<BleAdvertisement>()
            }
            _scanState.value = BleScanState.Scanning
            isCollecting = true
            return advertisements.onCompletion {
                isCollecting = false
            }
        }

        override fun stopScanning() {
            stopCalls += 1
            isCollecting = false
            _scanState.value = BleScanState.Idle
        }

        suspend fun emit(ad: BleAdvertisement) {
            advertisements.emit(ad)
        }
    }
}
