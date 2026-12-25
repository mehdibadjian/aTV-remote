package com.atvremote.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.atvremote.app.demo.DemoAppleTvController
import com.atvremote.core.discovery.model.DiscoveredAppleTv
import com.atvremote.core.discovery.model.PairedAppleTv
import com.atvremote.core.discovery.nsd.AppleTvDiscovery
import com.atvremote.core.discovery.storage.PairedDeviceStore
import com.atvremote.core.protocol.companion.AppleTvRemoteController
import com.atvremote.core.protocol.companion.AttentionState
import com.atvremote.core.protocol.companion.CompanionClient
import com.atvremote.core.protocol.companion.ConnectionState
import com.atvremote.core.protocol.companion.HapCredentials
import com.atvremote.core.protocol.companion.HidCommand
import com.atvremote.core.protocol.companion.LaunchableApp
import com.atvremote.core.protocol.companion.PairSetupClient
import com.atvremote.core.protocol.companion.PairingException
import com.atvremote.core.protocol.companion.PairingSession
import com.atvremote.core.protocol.companion.TextInputState
import com.atvremote.core.protocol.companion.TouchPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class RemoteInputMode {
    Touchpad,
    Clickpad,
}

data class PairingUiState(
    val isActive: Boolean = false,
    val deviceName: String = "",
    val host: String = "",
    val port: Int = DEFAULT_COMPANION_PORT,
    val model: String? = null,
    val existingId: String? = null,
    val pin: String = "",
    val isStarting: Boolean = false,
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val rateLimitSeconds: Int? = null,
    val shakeTrigger: Int = 0,
    val needsRetrySession: Boolean = false,
) {
    companion object {
        const val DEFAULT_COMPANION_PORT = 49153
        const val PIN_LENGTH = 4
    }
}

data class RemoteUiState(
    val activeDevice: PairedAppleTv? = null,
    val connectionState: ConnectionState = ConnectionState.Disconnected,
    val attentionState: AttentionState = AttentionState.Unknown,
    val textInputState: TextInputState = TextInputState(),
    val mediaControlFlags: Long = 0L,
    val isDemoMode: Boolean = false,
    val pairedDevices: List<PairedAppleTv> = emptyList(),
    val discoveredDevices: List<DiscoveredAppleTv> = emptyList(),
    val isScanning: Boolean = false,
    val discoveryError: String? = null,
    val inputMode: RemoteInputMode = RemoteInputMode.Touchpad,
    val pairingState: PairingUiState = PairingUiState(),
    val apps: List<LaunchableApp> = emptyList(),
    val isLoadingApps: Boolean = false,
    val appsError: String? = null,
    val showDevicePicker: Boolean = false,
    val showManualConnect: Boolean = false,
    val showAppsSheet: Boolean = false,
    val showKeyboardSheet: Boolean = false,
    val keyboardDraft: String = "",
    val statusToast: String? = null,
)

class RemoteViewModel(
    private val discovery: AppleTvDiscovery,
    private val pairedDeviceStore: PairedDeviceStore,
    private val pairSetupClient: PairSetupClient = PairSetupClient(),
    private val controllerFactory: () -> AppleTvRemoteController = { CompanionClient() },
    private val demoControllerFactory: () -> AppleTvRemoteController = { DemoAppleTvController() },
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        RemoteUiState(pairedDevices = pairedDeviceStore.pairedDevices.value)
    )
    val uiState: StateFlow<RemoteUiState> = _uiState.asStateFlow()

    private var activeController: AppleTvRemoteController? = null
    private var controllerObserverJobs: MutableList<Job> = mutableListOf()
    private var connectJob: Job? = null
    private var discoveryJob: Job? = null
    private var startupDiscoveryJob: Job? = null
    private var pairingJob: Job? = null
    private var activePairingSession: PairingSession? = null
    private var appsJob: Job? = null
    private var hasAttemptedAutoConnect = false
    private var startupConnectRetriedEndpoint = false

    private val touchChannel = Channel<TouchPacket>(Channel.UNLIMITED)

    private data class TouchPacket(
        val x: Float,
        val y: Float,
        val phase: TouchPhase,
    )

    init {
        viewModelScope.launch {
            drainTouchPackets()
        }

        viewModelScope.launch {
            pairedDeviceStore.pairedDevices.collect { devices ->
                _uiState.update { state ->
                    val refreshedActive = state.activeDevice?.let { current ->
                        if (state.isDemoMode) {
                            current
                        } else {
                            devices.find { it.id == current.id } ?: current
                        }
                    }
                    state.copy(
                        pairedDevices = devices,
                        activeDevice = refreshedActive,
                    )
                }
            }
        }

        attemptStartupAutoConnect()
    }

    private fun attemptStartupAutoConnect() {
        if (hasAttemptedAutoConnect) return
        val mostRecent = pairedDeviceStore.pairedDevices.value
            .sortedWith(
                compareByDescending<PairedAppleTv> { it.lastConnectedEpochMs }
                    .thenByDescending { it.pairedAtEpochMs }
            )
            .firstOrNull() ?: return

        hasAttemptedAutoConnect = true
        startupConnectRetriedEndpoint = false
        connectToDevice(mostRecent, isStartupAutoConnect = true)

        startupDiscoveryJob?.cancel()
        startupDiscoveryJob = viewModelScope.launch {
            withTimeoutOrNull(STARTUP_DISCOVERY_TIMEOUT_MS) {
                try {
                    discovery.discoverDevices().collect { discovered ->
                        handleDiscoveredDevices(discovered, allowEndpointReconnect = true)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort endpoint refresh on startup.
                }
            }
        }
    }

    private suspend fun handleDiscoveredDevices(
        discovered: List<DiscoveredAppleTv>,
        allowEndpointReconnect: Boolean,
    ) {
        _uiState.update { it.copy(discoveredDevices = discovered, discoveryError = null) }

        val pairedSnapshot = pairedDeviceStore.pairedDevices.value
        for (device in discovered) {
            val existing = pairedSnapshot.find { it.id == device.id } ?: continue
            if (existing.host != device.host || existing.port != device.port) {
                pairedDeviceStore.updateEndpoint(existing.id, device.host, device.port)
                val updated = existing.copy(host = device.host, port = device.port)
                val currentState = _uiState.value
                if (
                    allowEndpointReconnect &&
                    !startupConnectRetriedEndpoint &&
                    !currentState.isDemoMode &&
                    currentState.activeDevice?.id == existing.id &&
                    currentState.connectionState is ConnectionState.Error
                ) {
                    startupConnectRetriedEndpoint = true
                    connectToDevice(updated)
                }
            }
        }
    }

    // ---- Device Picker & Discovery ----

    fun openDevicePicker() {
        _uiState.update { it.copy(showDevicePicker = true) }
        startDiscovery()
    }

    fun dismissDevicePicker() {
        _uiState.update { it.copy(showDevicePicker = false) }
        stopDiscovery()
    }

    fun refreshDiscovery() {
        if (_uiState.value.showDevicePicker) {
            startDiscovery()
        }
    }

    private fun startDiscovery() {
        discoveryJob?.cancel()
        _uiState.update { it.copy(isScanning = true, discoveryError = null) }
        discoveryJob = viewModelScope.launch {
            try {
                discovery.discoverDevices().collect { devices ->
                    handleDiscoveredDevices(devices, allowEndpointReconnect = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        discoveryError = e.message ?: "Unable to scan for Apple TVs",
                    )
                }
            }
        }
    }

    private fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        _uiState.update { it.copy(isScanning = false) }
    }

    fun openManualConnect() {
        _uiState.update { it.copy(showManualConnect = true) }
    }

    fun dismissManualConnect() {
        _uiState.update { it.copy(showManualConnect = false) }
    }

    // ---- Connection Lifecycle ----

    fun selectPairedDevice(device: PairedAppleTv) {
        dismissDevicePicker()
        connectToDevice(device)
    }

    fun reconnectActiveDevice() {
        val active = _uiState.value.activeDevice ?: run {
            openDevicePicker()
            return
        }
        if (_uiState.value.isDemoMode) {
            connectDemoMode()
        } else {
            connectToDevice(active)
        }
    }

    fun connectToDevice(
        device: PairedAppleTv,
        isStartupAutoConnect: Boolean = false,
    ) {
        connectJob?.cancel()
        val previousController = detachController()
        val newController = controllerFactory()
        attachController(newController)

        _uiState.update {
            it.copy(
                activeDevice = device,
                isDemoMode = false,
                connectionState = ConnectionState.Connecting,
                attentionState = AttentionState.Unknown,
                textInputState = TextInputState(),
                mediaControlFlags = 0L,
                apps = emptyList(),
                appsError = null,
            )
        }

        connectJob = viewModelScope.launch {
            try {
                previousController?.disconnect()
            } catch (_: Exception) {
                // Ignore cleanup failure from previous session.
            }

            try {
                newController.connect(
                    host = device.host,
                    port = device.port,
                    credentials = device.credentials,
                )
                if (activeController === newController) {
                    pairedDeviceStore.markLastConnected(device.id)
                    if (isStartupAutoConnect) {
                        startupDiscoveryJob?.cancel()
                        startupDiscoveryJob = null
                    }
                    _uiState.update {
                        if (it.connectionState is ConnectionState.Connecting) {
                            it.copy(connectionState = ConnectionState.Connected)
                        } else {
                            it
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PairingException.AuthenticationFailed) {
                if (activeController === newController) {
                    _uiState.update {
                        it.copy(
                            connectionState = ConnectionState.Error(
                                message = e.message ?: "Pairing expired. Please re-pair.",
                                requiresRepair = true,
                            ),
                        )
                    }
                }
            } catch (e: Exception) {
                if (activeController === newController) {
                    _uiState.update {
                        it.copy(
                            connectionState = ConnectionState.Error(
                                message = e.message ?: "Could not connect to ${device.name}",
                                requiresRepair = false,
                            ),
                        )
                    }
                }
            }
        }
    }

    fun connectDemoMode() {
        dismissDevicePicker()
        connectJob?.cancel()
        startupDiscoveryJob?.cancel()
        startupDiscoveryJob = null
        val previousController = detachController()
        val demoController = demoControllerFactory()
        attachController(demoController)

        val demoDevice = PairedAppleTv(
            id = DemoAppleTvController.DEMO_DEVICE_ID,
            name = DemoAppleTvController.DEMO_DEVICE_NAME,
            host = DemoAppleTvController.DEMO_HOST,
            port = DemoAppleTvController.DEMO_PORT,
            model = DemoAppleTvController.DEMO_MODEL,
            credentials = DEMO_CREDENTIALS,
            pairedAtEpochMs = 0L,
            lastConnectedEpochMs = 0L,
        )

        _uiState.update {
            it.copy(
                activeDevice = demoDevice,
                isDemoMode = true,
                connectionState = ConnectionState.Connecting,
                attentionState = AttentionState.Awake,
                textInputState = TextInputState(),
                apps = emptyList(),
                appsError = null,
            )
        }

        connectJob = viewModelScope.launch {
            try {
                previousController?.disconnect()
            } catch (_: Exception) {
                // Ignore cleanup failure from previous session.
            }

            try {
                demoController.connect(
                    host = demoDevice.host,
                    port = demoDevice.port,
                    credentials = demoDevice.credentials,
                )
                if (activeController === demoController) {
                    _uiState.update {
                        if (it.connectionState is ConnectionState.Connecting) {
                            it.copy(connectionState = ConnectionState.Connected)
                        } else {
                            it
                        }
                    }
                    postToast("Demo mode active")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (activeController === demoController) {
                    _uiState.update {
                        it.copy(
                            connectionState = ConnectionState.Error(
                                message = e.message ?: "Failed to start demo mode",
                                requiresRepair = false,
                            ),
                        )
                    }
                }
            }
        }
    }

    fun disconnect() {
        connectJob?.cancel()
        connectJob = null
        val controller = detachController()
        val wasDemo = _uiState.value.isDemoMode
        viewModelScope.launch {
            try {
                controller?.disconnect()
            } catch (_: Exception) {
                // Ignore disconnect errors.
            }
        }

        _uiState.update { state ->
            val nextActive = if (wasDemo) {
                state.pairedDevices.firstOrNull()
            } else {
                state.activeDevice
            }
            state.copy(
                activeDevice = nextActive,
                isDemoMode = false,
                connectionState = ConnectionState.Disconnected,
                attentionState = AttentionState.Unknown,
                textInputState = TextInputState(),
                mediaControlFlags = 0L,
                showAppsSheet = false,
                showKeyboardSheet = false,
                apps = emptyList(),
                appsError = null,
            )
        }
    }

    fun forgetDevice(id: String) {
        viewModelScope.launch {
            val isRemovingActive = !_uiState.value.isDemoMode && _uiState.value.activeDevice?.id == id
            if (isRemovingActive) {
                connectJob?.cancel()
                val controller = detachController()
                try {
                    controller?.disconnect()
                } catch (_: Exception) {
                    // Ignore disconnect errors.
                }
            }
            pairedDeviceStore.remove(id)
            if (isRemovingActive) {
                _uiState.update {
                    it.copy(
                        activeDevice = null,
                        connectionState = ConnectionState.Disconnected,
                        attentionState = AttentionState.Unknown,
                        textInputState = TextInputState(),
                        mediaControlFlags = 0L,
                        apps = emptyList(),
                    )
                }
            }
            postToast("Apple TV removed")
        }
    }

    private fun attachController(controller: AppleTvRemoteController) {
        activeController = controller
        controllerObserverJobs += viewModelScope.launch {
            controller.connectionState.collect { conn ->
                if (activeController === controller) {
                    _uiState.update { it.copy(connectionState = conn) }
                }
            }
        }
        controllerObserverJobs += viewModelScope.launch {
            controller.attentionState.collect { att ->
                if (activeController === controller) {
                    _uiState.update { it.copy(attentionState = att) }
                }
            }
        }
        controllerObserverJobs += viewModelScope.launch {
            controller.textInputState.collect { ti ->
                if (activeController === controller) {
                    _uiState.update { state ->
                        val nextDraft = if (ti.active && !state.textInputState.active) {
                            ti.text
                        } else if (!ti.active && state.textInputState.active) {
                            ""
                        } else {
                            state.keyboardDraft
                        }
                        state.copy(
                            textInputState = ti,
                            keyboardDraft = nextDraft,
                        )
                    }
                }
            }
        }
        controllerObserverJobs += viewModelScope.launch {
            controller.mediaControlFlags.collect { flags ->
                if (activeController === controller) {
                    _uiState.update { it.copy(mediaControlFlags = flags) }
                }
            }
        }
    }

    private fun detachController(): AppleTvRemoteController? {
        val old = activeController
        activeController = null
        controllerObserverJobs.forEach { it.cancel() }
        controllerObserverJobs.clear()
        return old
    }

    // ---- Pairing Flow ----

    fun startPairing(device: DiscoveredAppleTv) {
        dismissDevicePicker()
        dismissManualConnect()
        val existing = pairedDeviceStore.pairedDevices.value.find { it.id == device.id }
        beginPairingSession(
            deviceName = device.name,
            host = device.host,
            port = device.port,
            model = device.model,
            existingId = existing?.id ?: device.id,
        )
    }

    fun startManualPairing(
        host: String,
        port: Int,
        name: String?,
    ) {
        val trimmedHost = host.trim()
        if (trimmedHost.isEmpty()) {
            postToast("Enter a valid IP address or host")
            return
        }
        if (port !in 1..65535) {
            postToast("Port must be between 1 and 65535")
            return
        }
        dismissManualConnect()
        dismissDevicePicker()
        val resolvedName = name?.trim()?.takeIf { it.isNotEmpty() } ?: "Apple TV ($trimmedHost)"
        beginPairingSession(
            deviceName = resolvedName,
            host = trimmedHost,
            port = port,
            model = null,
            existingId = "$trimmedHost:$port",
        )
    }

    fun repairActiveDevice() {
        val device = _uiState.value.activeDevice ?: run {
            openDevicePicker()
            return
        }
        if (_uiState.value.isDemoMode) return
        beginPairingSession(
            deviceName = device.name,
            host = device.host,
            port = device.port,
            model = device.model,
            existingId = device.id,
        )
    }

    fun retryPairing() {
        val state = _uiState.value.pairingState
        if (!state.isActive) return
        beginPairingSession(
            deviceName = state.deviceName,
            host = state.host,
            port = state.port,
            model = state.model,
            existingId = state.existingId,
        )
    }

    private fun beginPairingSession(
        deviceName: String,
        host: String,
        port: Int,
        model: String?,
        existingId: String?,
    ) {
        pairingJob?.cancel()
        val staleSession = activePairingSession
        activePairingSession = null

        _uiState.update {
            it.copy(
                pairingState = PairingUiState(
                    isActive = true,
                    deviceName = deviceName,
                    host = host,
                    port = port,
                    model = model,
                    existingId = existingId,
                    pin = "",
                    isStarting = true,
                    isSubmitting = false,
                    errorMessage = null,
                    rateLimitSeconds = null,
                    shakeTrigger = it.pairingState.shakeTrigger,
                    needsRetrySession = false,
                ),
            )
        }

        pairingJob = viewModelScope.launch {
            try {
                staleSession?.cancel()
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                // Ignore stale session cleanup error.
            }

            try {
                val session = pairSetupClient.beginPairing(host = host, port = port)
                activePairingSession = session
                _uiState.update {
                    it.copy(
                        pairingState = it.pairingState.copy(
                            isStarting = false,
                            needsRetrySession = false,
                            errorMessage = null,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PairingException) {
                handlePairingFailure(e, host, port, isPinSubmission = false)
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                _uiState.update {
                    it.copy(
                        pairingState = it.pairingState.copy(
                            isStarting = false,
                            isSubmitting = false,
                            needsRetrySession = true,
                            errorMessage = e.message?.takeIf { it.isNotBlank() }
                                ?: "${e::class.java.simpleName}: Could not start pairing with $deviceName",
                        ),
                    )
                }
            }
        }
    }

    fun onPinDigit(digit: Char) {
        if (!digit.isDigit()) return
        val current = _uiState.value.pairingState
        if (!current.isActive || current.isStarting || current.isSubmitting || current.needsRetrySession) {
            return
        }
        if (current.pin.length >= PairingUiState.PIN_LENGTH) return

        val nextPin = current.pin + digit
        _uiState.update {
            it.copy(
                pairingState = it.pairingState.copy(
                    pin = nextPin,
                    errorMessage = null,
                    rateLimitSeconds = null,
                ),
            )
        }

        if (nextPin.length == PairingUiState.PIN_LENGTH) {
            submitPin(nextPin)
        }
    }

    fun onPinBackspace() {
        val current = _uiState.value.pairingState
        if (!current.isActive || current.isStarting || current.isSubmitting || current.pin.isEmpty()) {
            return
        }
        _uiState.update {
            it.copy(
                pairingState = it.pairingState.copy(
                    pin = current.pin.dropLast(1),
                    errorMessage = null,
                ),
            )
        }
    }

    fun submitPin(pin: String = _uiState.value.pairingState.pin) {
        val current = _uiState.value.pairingState
        if (!current.isActive || current.isSubmitting) return
        val trimmed = pin.trim()
        if (trimmed.length != PairingUiState.PIN_LENGTH) return

        val session = activePairingSession ?: run {
            _uiState.update {
                it.copy(
                    pairingState = it.pairingState.copy(
                        needsRetrySession = true,
                        errorMessage = "Session expired. Tap Try Again for a new code.",
                    ),
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                pairingState = it.pairingState.copy(
                    pin = trimmed,
                    isSubmitting = true,
                    errorMessage = null,
                    rateLimitSeconds = null,
                ),
            )
        }

        pairingJob = viewModelScope.launch {
            try {
                val credentials = session.submitPin(trimmed)
                activePairingSession = null
                val now = System.currentTimeMillis()
                val resolvedId = current.existingId ?: "${current.host}:${current.port}"
                val prior = pairedDeviceStore.pairedDevices.value.find { it.id == resolvedId }
                val paired = PairedAppleTv(
                    id = resolvedId,
                    name = current.deviceName,
                    host = current.host,
                    port = current.port,
                    model = current.model ?: prior?.model,
                    credentials = credentials,
                    pairedAtEpochMs = prior?.pairedAtEpochMs ?: now,
                    lastConnectedEpochMs = now,
                    pinnedRemoteBleAddress = prior?.pinnedRemoteBleAddress,
                    pinnedRemoteName = prior?.pinnedRemoteName,
                )
                pairedDeviceStore.save(paired)
                _uiState.update { it.copy(pairingState = PairingUiState()) }
                postToast("Paired with ${paired.name}")
                connectToDevice(paired)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PairingException) {
                activePairingSession = null
                handlePairingFailure(e, current.host, current.port, isPinSubmission = true)
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                activePairingSession = null
                _uiState.update {
                    it.copy(
                        pairingState = it.pairingState.copy(
                            isSubmitting = false,
                            pin = "",
                            needsRetrySession = true,
                            errorMessage = e.message?.takeIf { it.isNotBlank() }
                                ?: "${e::class.java.simpleName}: Pairing failed. Try again.",
                        ),
                    )
                }
            }
        }
    }

    private fun handlePairingFailure(
        error: PairingException,
        host: String,
        port: Int,
        isPinSubmission: Boolean,
    ) {
        when (error) {
            is PairingException.InvalidPin -> {
                _uiState.update {
                    it.copy(
                        pairingState = it.pairingState.copy(
                            isStarting = false,
                            isSubmitting = false,
                            pin = "",
                            shakeTrigger = it.pairingState.shakeTrigger + 1,
                            needsRetrySession = true,
                            errorMessage = "Incorrect code. Check your TV and try again.",
                            rateLimitSeconds = null,
                        ),
                    )
                }
            }
            is PairingException.RateLimited -> {
                val retrySeconds = error.retryDelaySeconds
                val msg = if (retrySeconds != null && retrySeconds > 0) {
                    "Too many attempts. Wait ${retrySeconds}s and try again."
                } else {
                    "Too many attempts. Wait a moment and try again."
                }
                _uiState.update {
                    it.copy(
                        pairingState = it.pairingState.copy(
                            isStarting = false,
                            isSubmitting = false,
                            pin = "",
                            shakeTrigger = if (isPinSubmission) {
                                it.pairingState.shakeTrigger + 1
                            } else {
                                it.pairingState.shakeTrigger
                            },
                            needsRetrySession = true,
                            rateLimitSeconds = error.retryDelaySeconds,
                            errorMessage = msg,
                        ),
                    )
                }
            }
            is PairingException.Busy -> {
                _uiState.update {
                    it.copy(
                        pairingState = it.pairingState.copy(
                            isStarting = false,
                            isSubmitting = false,
                            pin = "",
                            needsRetrySession = true,
                            errorMessage = "Apple TV is busy pairing with another device.",
                        ),
                    )
                }
            }
            is PairingException.ConnectionFailed -> {
                _uiState.update {
                    it.copy(
                        pairingState = it.pairingState.copy(
                            isStarting = false,
                            isSubmitting = false,
                            pin = "",
                            needsRetrySession = true,
                            errorMessage = error.message ?: "Could not reach Apple TV at $host:$port",
                        ),
                    )
                }
            }
            is PairingException.AuthenticationFailed,
            is PairingException.ProtocolError,
            -> {
                _uiState.update {
                    it.copy(
                        pairingState = it.pairingState.copy(
                            isStarting = false,
                            isSubmitting = false,
                            pin = "",
                            needsRetrySession = true,
                            errorMessage = error.message ?: "Pairing error. Please try again.",
                        ),
                    )
                }
            }
        }
    }

    fun cancelPairing() {
        pairingJob?.cancel()
        pairingJob = null
        val session = activePairingSession
        activePairingSession = null
        _uiState.update { it.copy(pairingState = PairingUiState()) }
        if (session != null) {
            viewModelScope.launch {
                try {
                    session.cancel()
                } catch (e: Throwable) {
                    if (e is VirtualMachineError) throw e
                    // Ignore cancel cleanup errors.
                }
            }
        }
    }

    // ---- Remote Controls ----

    fun setInputMode(mode: RemoteInputMode) {
        _uiState.update { it.copy(inputMode = mode) }
    }

    fun toggleInputMode() {
        _uiState.update {
            val next = if (it.inputMode == RemoteInputMode.Touchpad) {
                RemoteInputMode.Clickpad
            } else {
                RemoteInputMode.Touchpad
            }
            it.copy(inputMode = next)
        }
    }

    fun pressButton(command: HidCommand) {
        sendCommand { it.pressButton(command) }
    }

    fun holdButton(command: HidCommand, durationMs: Long) {
        sendCommand { it.holdButton(command, durationMs) }
    }

    fun doubleTapButton(command: HidCommand) {
        sendCommand { it.doubleTapButton(command) }
    }

    fun skipBy(seconds: Double) {
        sendCommand { it.skipBy(seconds) }
    }

    fun toggleCaptions() {
        sendCommand { it.toggleCaptions() }
    }

    fun togglePower() {
        val state = _uiState.value
        val controller = activeController ?: return
        if (state.connectionState != ConnectionState.Connected) return

        viewModelScope.launch {
            try {
                when (state.attentionState) {
                    AttentionState.Asleep,
                    AttentionState.Screensaver,
                    -> controller.wake()
                    AttentionState.Awake,
                    AttentionState.Idle,
                    AttentionState.Unknown,
                    -> controller.sleep()
                }
                controller.refreshAttentionState()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postToast(e.message ?: "Power command failed")
            }
        }
    }

    fun sendTouch(x: Float, y: Float, phase: TouchPhase) {
        if (!isReadyForCommands()) return
        touchChannel.trySend(
            TouchPacket(
                x = x.coerceIn(0f, 1000f),
                y = y.coerceIn(0f, 1000f),
                phase = phase,
            )
        )
    }

    fun sendSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 220L,
    ) {
        sendCommand {
            it.sendSwipe(
                startX = startX.coerceIn(0f, 1000f),
                startY = startY.coerceIn(0f, 1000f),
                endX = endX.coerceIn(0f, 1000f),
                endY = endY.coerceIn(0f, 1000f),
                durationMs = durationMs,
            )
        }
    }

    private suspend fun drainTouchPackets() {
        for (first in touchChannel) {
            var packet = first
            // Coalesce back-to-back Moved updates while keeping Began/Ended/Cancelled ordered.
            if (packet.phase == TouchPhase.Moved) {
                while (true) {
                    val next = touchChannel.tryReceive().getOrNull() ?: break
                    if (next.phase == TouchPhase.Moved) {
                        packet = next
                    } else {
                        dispatchTouch(packet)
                        packet = next
                        break
                    }
                }
            }
            dispatchTouch(packet)
        }
    }

    private suspend fun dispatchTouch(packet: TouchPacket) {
        val controller = activeController ?: return
        if (_uiState.value.connectionState != ConnectionState.Connected) return
        try {
            controller.sendTouch(packet.x, packet.y, packet.phase)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Avoid spamming toast on high-frequency touch drag packets.
        }
    }

    // ---- Hardware Volume Keys Contract ----

    fun isReadyForHardwareVolume(): Boolean =
        _uiState.value.connectionState == ConnectionState.Connected && activeController != null

    fun onHardwareVolumeUp() {
        if (!isReadyForHardwareVolume()) return
        pressButton(HidCommand.VolumeUp)
    }

    fun onHardwareVolumeDown() {
        if (!isReadyForHardwareVolume()) return
        pressButton(HidCommand.VolumeDown)
    }

    // ---- Apps Launcher ----

    fun openAppsSheet() {
        _uiState.update { it.copy(showAppsSheet = true) }
        refreshApps()
    }

    fun dismissAppsSheet() {
        _uiState.update { it.copy(showAppsSheet = false) }
    }

    fun refreshApps() {
        val controller = activeController ?: run {
            _uiState.update {
                it.copy(
                    isLoadingApps = false,
                    appsError = "Connect to an Apple TV to view apps",
                )
            }
            return
        }
        if (_uiState.value.connectionState != ConnectionState.Connected) {
            _uiState.update {
                it.copy(
                    isLoadingApps = false,
                    appsError = "Connect to an Apple TV to view apps",
                )
            }
            return
        }

        appsJob?.cancel()
        _uiState.update { it.copy(isLoadingApps = true, appsError = null) }
        appsJob = viewModelScope.launch {
            try {
                val list = controller.fetchApps().sortedBy { it.name.lowercase() }
                _uiState.update {
                    it.copy(
                        apps = list,
                        isLoadingApps = false,
                        appsError = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingApps = false,
                        appsError = e.message ?: "Unable to fetch installed apps",
                    )
                }
            }
        }
    }

    fun launchApp(app: LaunchableApp) {
        val controller = activeController ?: return
        _uiState.update { it.copy(showAppsSheet = false) }
        viewModelScope.launch {
            try {
                controller.launchApp(app.bundleId)
                postToast("Opened ${app.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postToast(e.message ?: "Could not launch ${app.name}")
            }
        }
    }

    // ---- Keyboard ----

    fun openKeyboardSheet() {
        _uiState.update { state ->
            state.copy(
                showKeyboardSheet = true,
                keyboardDraft = state.keyboardDraft.ifEmpty { state.textInputState.text },
            )
        }
    }

    fun dismissKeyboardSheet() {
        _uiState.update { it.copy(showKeyboardSheet = false) }
    }

    fun onKeyboardDraftChange(text: String) {
        _uiState.update { it.copy(keyboardDraft = text) }
    }

    fun sendKeyboardText(text: String = _uiState.value.keyboardDraft, submit: Boolean = true) {
        val controller = activeController ?: return
        if (!isReadyForCommands()) return

        viewModelScope.launch {
            try {
                controller.setText(text, submit = submit)
                _uiState.update {
                    it.copy(
                        keyboardDraft = if (submit) "" else text,
                        showKeyboardSheet = if (submit) false else it.showKeyboardSheet,
                    )
                }
                if (submit) {
                    postToast("Text sent")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postToast(e.message ?: "Failed to send text")
            }
        }
    }

    fun clearKeyboardText() {
        _uiState.update { it.copy(keyboardDraft = "") }
        val controller = activeController ?: return
        if (!isReadyForCommands()) return
        viewModelScope.launch {
            try {
                controller.setText("", submit = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postToast(e.message ?: "Failed to clear text")
            }
        }
    }

    // ---- Toast & Helpers ----

    fun dismissToast() {
        _uiState.update { it.copy(statusToast = null) }
    }

    private fun postToast(message: String) {
        _uiState.update { it.copy(statusToast = message) }
    }

    private fun isReadyForCommands(): Boolean =
        activeController != null && _uiState.value.connectionState == ConnectionState.Connected

    private fun sendCommand(block: suspend (AppleTvRemoteController) -> Unit) {
        val controller = activeController ?: return
        if (_uiState.value.connectionState != ConnectionState.Connected) return
        viewModelScope.launch {
            try {
                block(controller)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postToast(e.message ?: "Command failed")
            }
        }
    }

    override fun onCleared() {
        connectJob?.cancel()
        discoveryJob?.cancel()
        startupDiscoveryJob?.cancel()
        pairingJob?.cancel()
        appsJob?.cancel()
        touchChannel.close()
        val session = activePairingSession
        activePairingSession = null
        val controller = detachController()
        // Non-suspending best effort cleanup since viewModelScope is being cancelled.
        if (session != null || controller != null) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                runCatching { session?.cancel() }
                runCatching { controller?.disconnect() }
            }
        }
        super.onCleared()
    }

    companion object {
        private const val STARTUP_DISCOVERY_TIMEOUT_MS = 3_000L

        private val DEMO_CREDENTIALS = HapCredentials(
            atvId = "DEMO-ATV-ID",
            atvLtpkHex = "00".repeat(32),
            clientId = "DEMO-CLIENT-ID",
            clientLtskHex = "00".repeat(32),
            rpId = "000000000000",
        )
    }
}
