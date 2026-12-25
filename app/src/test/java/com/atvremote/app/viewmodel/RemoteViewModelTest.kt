package com.atvremote.app.viewmodel

import com.atvremote.app.demo.DemoAppleTvController
import com.atvremote.core.discovery.model.DiscoveredAppleTv
import com.atvremote.core.discovery.model.PairedAppleTv
import com.atvremote.core.discovery.nsd.AppleTvDiscovery
import com.atvremote.core.discovery.storage.InMemoryPairedDeviceStore
import com.atvremote.core.protocol.companion.AppleTvRemoteController
import com.atvremote.core.protocol.companion.AttentionState
import com.atvremote.core.protocol.companion.ConnectionState
import com.atvremote.core.protocol.companion.HapCredentials
import com.atvremote.core.protocol.companion.HidCommand
import com.atvremote.core.protocol.companion.LaunchableApp
import com.atvremote.core.protocol.companion.PairSetupClient
import com.atvremote.core.protocol.companion.PairingException
import com.atvremote.core.protocol.companion.PairingSession
import com.atvremote.core.protocol.companion.TextInputState
import com.atvremote.core.protocol.companion.TouchPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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
class RemoteViewModelTest {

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
    fun pairingSuccess_persistsDeviceAndConnects() = runTest(testDispatcher) {
        val store = InMemoryPairedDeviceStore()
        val discovery = FakeDiscovery()
        val fakeController = FakeController()
        val expectedCreds = sampleCredentials("atv-1")
        val fakePairClient = FakePairSetupClient(
            sessionFactory = { FakePairingSession { expectedCreds } }
        )
        val vm = RemoteViewModel(
            discovery = discovery,
            pairedDeviceStore = store,
            pairSetupClient = fakePairClient,
            controllerFactory = { fakeController },
            demoControllerFactory = { DemoAppleTvController(connectLatencyMs = 0L, appFetchLatencyMs = 0L) },
        )

        val discovered = sampleDiscovered("mac-living", "Living Room", "192.168.1.20")
        vm.startPairing(discovered)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.pairingState.isActive)
        assertFalse(vm.uiState.value.pairingState.isStarting)

        "1234".forEach { vm.onPinDigit(it) }
        advanceUntilIdle()

        assertFalse(vm.uiState.value.pairingState.isActive)
        assertEquals(1, store.pairedDevices.value.size)
        val saved = store.pairedDevices.value.first()
        assertEquals("mac-living", saved.id)
        assertEquals("Living Room", saved.name)
        assertEquals(expectedCreds, saved.credentials)
        assertEquals(ConnectionState.Connected, vm.uiState.value.connectionState)
        assertEquals(1, fakeController.connectCalls)
    }

    @Test
    fun pairingWrongPin_setsErrorIncrementsShakeAndRetriesSuccessfully() = runTest(testDispatcher) {
        val store = InMemoryPairedDeviceStore()
        val discovery = FakeDiscovery()
        val fakeController = FakeController()
        val expectedCreds = sampleCredentials("atv-retry")
        var attempt = 0
        val fakePairClient = FakePairSetupClient(
            sessionFactory = {
                attempt++
                if (attempt == 1) {
                    FakePairingSession { throw PairingException.InvalidPin("wrong") }
                } else {
                    FakePairingSession { expectedCreds }
                }
            }
        )
        val vm = RemoteViewModel(
            discovery = discovery,
            pairedDeviceStore = store,
            pairSetupClient = fakePairClient,
            controllerFactory = { fakeController },
            demoControllerFactory = { DemoAppleTvController(connectLatencyMs = 0L, appFetchLatencyMs = 0L) },
        )

        vm.startPairing(sampleDiscovered("mac-den", "Den Apple TV", "192.168.1.33"))
        advanceUntilIdle()

        "0000".forEach { vm.onPinDigit(it) }
        advanceUntilIdle()

        val afterWrongPin = vm.uiState.value.pairingState
        assertTrue(afterWrongPin.isActive)
        assertEquals("", afterWrongPin.pin)
        assertEquals(1, afterWrongPin.shakeTrigger)
        assertTrue(afterWrongPin.needsRetrySession)
        assertNotNull(afterWrongPin.errorMessage)
        assertTrue(store.pairedDevices.value.isEmpty())

        // Retry gets a fresh pairing session and succeeds
        vm.retryPairing()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.pairingState.needsRetrySession)
        assertNull(vm.uiState.value.pairingState.errorMessage)

        "4321".forEach { vm.onPinDigit(it) }
        advanceUntilIdle()

        assertFalse(vm.uiState.value.pairingState.isActive)
        assertEquals(1, store.pairedDevices.value.size)
        assertEquals(ConnectionState.Connected, vm.uiState.value.connectionState)
    }

    @Test
    fun pairingRateLimitedAndBusy_reportErrorsCleanly() = runTest(testDispatcher) {
        val store = InMemoryPairedDeviceStore()
        val vmBusy = RemoteViewModel(
            discovery = FakeDiscovery(),
            pairedDeviceStore = store,
            pairSetupClient = FakePairSetupClient(
                beginError = PairingException.Busy("busy"),
            ),
            controllerFactory = { FakeController() },
            demoControllerFactory = { DemoAppleTvController(0L, 0L) },
        )

        vmBusy.startPairing(sampleDiscovered("id-busy", "Office", "10.0.0.5"))
        advanceUntilIdle()
        assertTrue(vmBusy.uiState.value.pairingState.needsRetrySession)
        assertTrue(vmBusy.uiState.value.pairingState.errorMessage!!.contains("busy", ignoreCase = true))

        val vmRate = RemoteViewModel(
            discovery = FakeDiscovery(),
            pairedDeviceStore = store,
            pairSetupClient = FakePairSetupClient(
                sessionFactory = { FakePairingSession { throw PairingException.RateLimited(15) } },
            ),
            controllerFactory = { FakeController() },
            demoControllerFactory = { DemoAppleTvController(0L, 0L) },
        )
        vmRate.startPairing(sampleDiscovered("id-rate", "Kitchen", "10.0.0.6"))
        advanceUntilIdle()
        "9999".forEach { vmRate.onPinDigit(it) }
        advanceUntilIdle()
        assertEquals(15, vmRate.uiState.value.pairingState.rateLimitSeconds)
        assertTrue(vmRate.uiState.value.pairingState.errorMessage!!.contains("15"))
    }

    @Test
    fun connectAndDisconnectAndReconnect_updatesState() = runTest(testDispatcher) {
        val paired = samplePaired("atv-1", "Living Room", "192.168.1.10")
        val store = InMemoryPairedDeviceStore(initial = listOf(paired))
        val controller = FakeController()
        val vm = RemoteViewModel(
            discovery = FakeDiscovery(),
            pairedDeviceStore = store,
            pairSetupClient = FakePairSetupClient(),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAppleTvController(0L, 0L) },
        )
        advanceUntilIdle()

        assertEquals(ConnectionState.Connected, vm.uiState.value.connectionState)
        assertTrue(vm.isReadyForHardwareVolume())

        vm.disconnect()
        advanceUntilIdle()
        assertEquals(ConnectionState.Disconnected, vm.uiState.value.connectionState)
        assertFalse(vm.isReadyForHardwareVolume())
        assertEquals(1, controller.disconnectCalls)
        assertEquals(paired.id, vm.uiState.value.activeDevice?.id)

        vm.reconnectActiveDevice()
        advanceUntilIdle()
        assertEquals(ConnectionState.Connected, vm.uiState.value.connectionState)
        assertEquals(2, controller.connectCalls)
    }

    @Test
    fun hardwareVolumeForwarding_sendsOnlyWhenConnected() = runTest(testDispatcher) {
        val paired = samplePaired("atv-vol", "Bedroom", "192.168.1.15")
        val controller = FakeController()
        val vm = RemoteViewModel(
            discovery = FakeDiscovery(),
            pairedDeviceStore = InMemoryPairedDeviceStore(listOf(paired)),
            pairSetupClient = FakePairSetupClient(),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAppleTvController(0L, 0L) },
        )
        advanceUntilIdle()

        vm.onHardwareVolumeUp()
        vm.onHardwareVolumeDown()
        advanceUntilIdle()
        assertEquals(listOf(HidCommand.VolumeUp, HidCommand.VolumeDown), controller.pressedButtons)

        vm.disconnect()
        advanceUntilIdle()
        vm.onHardwareVolumeUp()
        advanceUntilIdle()
        assertEquals(listOf(HidCommand.VolumeUp, HidCommand.VolumeDown), controller.pressedButtons)
    }

    @Test
    fun inputModeToggle_switchesBetweenTouchpadAndClickpad() = runTest(testDispatcher) {
        val vm = RemoteViewModel(
            discovery = FakeDiscovery(),
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            pairSetupClient = FakePairSetupClient(),
            controllerFactory = { FakeController() },
            demoControllerFactory = { DemoAppleTvController(0L, 0L) },
        )

        assertEquals(RemoteInputMode.Touchpad, vm.uiState.value.inputMode)
        vm.toggleInputMode()
        assertEquals(RemoteInputMode.Clickpad, vm.uiState.value.inputMode)
        vm.toggleInputMode()
        assertEquals(RemoteInputMode.Touchpad, vm.uiState.value.inputMode)
    }

    @Test
    fun appsFetchAndLaunch_populatesListAndClosesSheetOnLaunch() = runTest(testDispatcher) {
        val paired = samplePaired("atv-apps", "Theater", "192.168.1.40")
        val controller = FakeController().apply {
            appsToReturn = listOf(
                LaunchableApp("com.plexapp.plex", "Plex"),
                LaunchableApp("com.netflix.Netflix", "Netflix"),
            )
        }
        val vm = RemoteViewModel(
            discovery = FakeDiscovery(),
            pairedDeviceStore = InMemoryPairedDeviceStore(listOf(paired)),
            pairSetupClient = FakePairSetupClient(),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAppleTvController(0L, 0L) },
        )
        advanceUntilIdle()

        vm.openAppsSheet()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.showAppsSheet)
        assertEquals(listOf("Netflix", "Plex"), vm.uiState.value.apps.map { it.name })

        vm.launchApp(LaunchableApp("com.netflix.Netflix", "Netflix"))
        advanceUntilIdle()
        assertFalse(vm.uiState.value.showAppsSheet)
        assertEquals(listOf("com.netflix.Netflix"), controller.launchedBundleIds)
    }

    @Test
    fun keyboardSendAndClear_forwardsToController() = runTest(testDispatcher) {
        val paired = samplePaired("atv-kb", "Living Room", "192.168.1.50")
        val controller = FakeController()
        val vm = RemoteViewModel(
            discovery = FakeDiscovery(),
            pairedDeviceStore = InMemoryPairedDeviceStore(listOf(paired)),
            pairSetupClient = FakePairSetupClient(),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAppleTvController(0L, 0L) },
        )
        advanceUntilIdle()

        controller.emitTextInput(TextInputState(active = true, text = "abc", title = "Search"))
        advanceUntilIdle()
        assertTrue(vm.uiState.value.textInputState.active)

        vm.openKeyboardSheet()
        assertEquals("abc", vm.uiState.value.keyboardDraft)

        vm.clearKeyboardText()
        advanceUntilIdle()
        assertEquals("", vm.uiState.value.keyboardDraft)
        assertEquals(Pair("", false), controller.sentTexts.last())

        vm.onKeyboardDraftChange("Severance")
        vm.sendKeyboardText(submit = true)
        advanceUntilIdle()
        assertEquals(Pair("Severance", true), controller.sentTexts.last())
        assertFalse(vm.uiState.value.showKeyboardSheet)
    }

    @Test
    fun demoModeActivation_connectsWithoutPersistingAndLoadsDemoApps() = runTest(testDispatcher) {
        val store = InMemoryPairedDeviceStore()
        val vm = RemoteViewModel(
            discovery = FakeDiscovery(),
            pairedDeviceStore = store,
            pairSetupClient = FakePairSetupClient(),
            controllerFactory = { FakeController() },
            demoControllerFactory = { DemoAppleTvController(connectLatencyMs = 0L, appFetchLatencyMs = 0L) },
        )

        vm.connectDemoMode()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isDemoMode)
        assertEquals(ConnectionState.Connected, vm.uiState.value.connectionState)
        assertTrue(store.pairedDevices.value.isEmpty())

        vm.openAppsSheet()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.apps.any { it.name == "Netflix" })

        vm.togglePower()
        advanceUntilIdle()
        assertEquals(AttentionState.Asleep, vm.uiState.value.attentionState)

        vm.disconnect()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isDemoMode)
        assertNull(vm.uiState.value.activeDevice)
    }

    // ---- Test Fakes ----

    private class FakeDiscovery : AppleTvDiscovery {
        val devices = MutableStateFlow<List<DiscoveredAppleTv>>(emptyList())
        override fun discoverDevices(includeNonAppleTv: Boolean): Flow<List<DiscoveredAppleTv>> = devices
    }

    private class FakePairSetupClient(
        private val beginError: Throwable? = null,
        private val sessionFactory: () -> PairingSession = { FakePairingSession { sampleCredentials("default") } },
    ) : PairSetupClient() {
        override suspend fun beginPairing(host: String, port: Int, clientName: String): PairingSession {
            beginError?.let { throw it }
            return sessionFactory()
        }
    }

    private class FakePairingSession(
        private val onSubmit: suspend (String) -> HapCredentials,
    ) : PairingSession {
        var cancelled = false
        override suspend fun submitPin(pin: String): HapCredentials = onSubmit(pin)
        override suspend fun cancel() {
            cancelled = true
        }
    }

    private class FakeController : AppleTvRemoteController {
        private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
        override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

        private val _attentionState = MutableStateFlow(AttentionState.Awake)
        override val attentionState: StateFlow<AttentionState> = _attentionState.asStateFlow()

        private val _textInputState = MutableStateFlow(TextInputState())
        override val textInputState: StateFlow<TextInputState> = _textInputState.asStateFlow()

        private val _mediaControlFlags = MutableStateFlow(0L)
        override val mediaControlFlags: StateFlow<Long> = _mediaControlFlags.asStateFlow()

        var connectCalls = 0
        var disconnectCalls = 0
        val pressedButtons = mutableListOf<HidCommand>()
        val launchedBundleIds = mutableListOf<String>()
        val sentTexts = mutableListOf<Pair<String, Boolean>>()
        var appsToReturn: List<LaunchableApp> = emptyList()

        fun emitTextInput(state: TextInputState) {
            _textInputState.value = state
        }

        override suspend fun connect(host: String, port: Int, credentials: HapCredentials, clientName: String) {
            connectCalls++
            _connectionState.value = ConnectionState.Connected
        }

        override suspend fun disconnect() {
            disconnectCalls++
            _connectionState.value = ConnectionState.Disconnected
        }

        override suspend fun pressButton(cmd: HidCommand) {
            pressedButtons += cmd
        }

        override suspend fun holdButton(cmd: HidCommand, durationMs: Long) {
            pressedButtons += cmd
        }

        override suspend fun buttonDown(cmd: HidCommand) {}
        override suspend fun buttonUp(cmd: HidCommand) {}
        override suspend fun doubleTapButton(cmd: HidCommand) {}
        override suspend fun sendTouch(x: Float, y: Float, phase: TouchPhase) {}
        override suspend fun sendSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {}
        override suspend fun skipBy(seconds: Double) {}
        override suspend fun toggleCaptions() {}
        override suspend fun setVolume(volume: Double) {}
        override suspend fun wake() { _attentionState.value = AttentionState.Awake }
        override suspend fun sleep() { _attentionState.value = AttentionState.Asleep }
        override suspend fun fetchApps(): List<LaunchableApp> = appsToReturn
        override suspend fun launchApp(bundleId: String) { launchedBundleIds += bundleId }
        override suspend fun setText(text: String, submit: Boolean) { sentTexts += text to submit }
        override suspend fun refreshAttentionState() {}
    }

    companion object {
        private fun sampleCredentials(id: String) = HapCredentials(
            atvId = id,
            atvLtpkHex = "aa".repeat(32),
            clientId = "client-$id",
            clientLtskHex = "bb".repeat(32),
            rpId = "010203040506",
        )

        private fun sampleDiscovered(id: String, name: String, host: String) = DiscoveredAppleTv(
            id = id,
            name = name,
            host = host,
            port = 49153,
            model = "AppleTV14,1",
            rapportVersion = "450.2",
            bluetoothAddress = null,
            macAddress = id,
            isAppleTvModel = true,
        )

        private fun samplePaired(id: String, name: String, host: String) = PairedAppleTv(
            id = id,
            name = name,
            host = host,
            port = 49153,
            model = "AppleTV14,1",
            credentials = sampleCredentials(id),
            pairedAtEpochMs = 1_000L,
            lastConnectedEpochMs = 2_000L,
        )
    }
}
