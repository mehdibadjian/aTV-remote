package com.atvremote.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.atvremote.app.airplay.LanAddressResolver
import com.atvremote.app.airplay.LocalMediaBridge
import com.atvremote.app.demo.DemoAirPlayController
import com.atvremote.core.airplay.AirPlayClient
import com.atvremote.core.airplay.AirPlayConnectionState
import com.atvremote.core.airplay.AirPlayController
import com.atvremote.core.airplay.AirPlayException
import com.atvremote.core.airplay.AirPlayMediaKind
import com.atvremote.core.airplay.AirPlayPhotoTransition
import com.atvremote.core.airplay.AirPlayPinSession
import com.atvremote.core.airplay.AirPlayPlaybackInfo
import com.atvremote.core.airplay.AirPlayProbeResult
import com.atvremote.core.airplay.AirPlayTarget
import com.atvremote.core.airplay.LocalMediaHttpServer
import com.atvremote.core.discovery.model.DiscoveredAppleTv
import com.atvremote.core.discovery.model.PairedAppleTv
import com.atvremote.core.discovery.nsd.AirPlayDiscovery
import com.atvremote.core.discovery.nsd.AppleTvDiscovery
import com.atvremote.core.discovery.nsd.DiscoveredAirPlayDevice
import com.atvremote.core.discovery.storage.PairedDeviceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.Locale
import java.util.UUID

enum class AirPlayTab(val label: String) {
    VideoUrl("Video URL"),
    LocalMedia("Local Media"),
    Photos("Photos"),
}

data class AirPlaySampleStream(
    val title: String,
    val subtitle: String,
    val url: String,
    val kind: AirPlayMediaKind,
)

data class LocalMediaSelection(
    val uriString: String,
    val displayName: String,
    val mimeType: String,
    val kind: AirPlayMediaKind,
)

data class PhotoSlideItem(
    val uriString: String,
    val displayName: String,
)

val DEFAULT_SAMPLE_STREAMS: List<AirPlaySampleStream> = listOf(
    AirPlaySampleStream(
        title = "Apple BipBop HLS",
        subtitle = "Adaptive fMP4 HLS test stream",
        url = "https://devimages.apple.com.edgekey.net/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8",
        kind = AirPlayMediaKind.Video,
    ),
    AirPlaySampleStream(
        title = "Big Buck Bunny",
        subtitle = "1080p MP4 sample video",
        url = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4",
        kind = AirPlayMediaKind.Video,
    ),
)

data class AirPlayUiState(
    val selectedTarget: AirPlayTarget? = null,
    val pairedDeviceId: String? = null,
    val pairedDevices: List<PairedAppleTv> = emptyList(),
    val discoveredReceivers: List<DiscoveredAirPlayDevice> = emptyList(),
    val isScanning: Boolean = false,
    val discoveryError: String? = null,
    val isDemoMode: Boolean = false,
    val connectionState: AirPlayConnectionState = AirPlayConnectionState.Disconnected,
    val playbackInfo: AirPlayPlaybackInfo = AirPlayPlaybackInfo(),
    val activeTab: AirPlayTab = AirPlayTab.VideoUrl,
    val urlInput: String = "",
    val selectedLocalMedia: LocalMediaSelection? = null,
    val photoQueue: List<PhotoSlideItem> = emptyList(),
    val currentPhotoIndex: Int = -1,
    val photoTransition: AirPlayPhotoTransition = AirPlayPhotoTransition.Dissolve,
    val nowCastingTitle: String? = null,
    val nowCastingSubtitle: String? = null,
    val nowCastingKind: AirPlayMediaKind? = null,
    val isCastingBusy: Boolean = false,
    val errorMessage: String? = null,
    val statusToast: String? = null,
    val showReceiverPicker: Boolean = false,
    val pinPairingState: PairingUiState = PairingUiState(),
    val sampleStreams: List<AirPlaySampleStream> = DEFAULT_SAMPLE_STREAMS,
) {
    val isConnected: Boolean get() = connectionState is AirPlayConnectionState.Connected
    val isActivelyCasting: Boolean get() = nowCastingTitle != null && isConnected
}

class AirPlayViewModel(
    private val airPlayDiscovery: AirPlayDiscovery,
    private val pairedDeviceStore: PairedDeviceStore,
    private val localMediaBridge: LocalMediaBridge,
    private val lanAddressResolver: LanAddressResolver,
    private val controllerFactory: () -> AirPlayController = { AirPlayClient() },
    private val demoControllerFactory: () -> AirPlayController = { DemoAirPlayController() },
    private val mediaServerFactory: () -> LocalMediaHttpServer = { LocalMediaHttpServer() },
    private val companionDiscovery: AppleTvDiscovery? = null,
    private val airPlayProber: suspend (host: String, port: Int) -> AirPlayProbeResult? = { _, _ -> null },
) : ViewModel() {

    private val _uiState = MutableStateFlow(AirPlayUiState())
    val uiState: StateFlow<AirPlayUiState> = _uiState.asStateFlow()

    private var activeController: AirPlayController? = null
    private var controllerObserverJobs: MutableList<Job> = mutableListOf()
    private var connectJob: Job? = null
    private var castJob: Job? = null
    private var discoveryJob: Job? = null
    private var companionDiscoveryJob: Job? = null
    private var probeJob: Job? = null
    private var pinPairingJob: Job? = null
    private var activePinSession: AirPlayPinSession? = null

    private var mdnsReceivers: List<DiscoveredAirPlayDevice> = emptyList()
    private val probedReceiversByHost = LinkedHashMap<String, DiscoveredAirPlayDevice>()

    @Volatile
    private var mediaServer: LocalMediaHttpServer? = null

    @Volatile
    private var activeMediaToken: String? = null

    private var pendingCastAction: PendingCastAction? = null
    private val photoAssetKeys = HashMap<String, String>()
    private var putPhotoFallbackActive = false
    private var lastSyncedRemoteState: Pair<String?, Boolean>? = null
    private var syncedFromRemoteDemo = false

    private data class PendingCastAction(
        val title: String,
        val subtitle: String?,
        val kind: AirPlayMediaKind,
        val block: suspend (AirPlayController) -> Unit,
    )

    init {
        viewModelScope.launch {
            pairedDeviceStore.pairedDevices.collect { devices ->
                _uiState.update { state ->
                    if (state.isDemoMode) {
                        return@update state.copy(pairedDevices = devices)
                    }

                    val currentTarget = state.selectedTarget
                    val currentPairedId = state.pairedDeviceId
                    var nextPairedId = currentPairedId
                    var nextTarget = currentTarget

                    if (currentPairedId != null) {
                        val stillExists = devices.find { it.id == currentPairedId }
                        if (stillExists == null) {
                            nextPairedId = null
                        } else if (
                            currentTarget != null &&
                            currentTarget.host != stillExists.host &&
                            !state.isConnected
                        ) {
                            nextTarget = currentTarget.copy(
                                host = stillExists.host,
                                port = stillExists.airplayPort ?: currentTarget.port,
                            )
                        }
                    } else if (currentTarget != null) {
                        val matched = findMatchingPairedDevice(currentTarget, null, devices)
                        if (matched != null) {
                            nextPairedId = matched.id
                        }
                    }

                    state.copy(
                        pairedDevices = devices,
                        pairedDeviceId = nextPairedId,
                        selectedTarget = nextTarget,
                    )
                }

                if (discoveryJob?.isActive == true && devices.isNotEmpty()) {
                    launchPairedProbes(devices)
                }
            }
        }
    }

    // ---- Remote Tab Sync & Discovery ----

    fun syncActivePairedDevice(device: PairedAppleTv?, isRemoteDemoMode: Boolean) {
        val syncKey = device?.id to isRemoteDemoMode
        if (lastSyncedRemoteState == syncKey) {
            if (!isRemoteDemoMode && device != null) {
                val current = _uiState.value
                if (current.pairedDeviceId == device.id && current.selectedTarget != null && !current.isConnected) {
                    val refreshed = buildTargetForPairedDevice(device, current.discoveredReceivers)
                    if (refreshed != current.selectedTarget) {
                        _uiState.update { it.copy(selectedTarget = refreshed) }
                    }
                }
            }
            return
        }
        lastSyncedRemoteState = syncKey

        if (isRemoteDemoMode) {
            syncedFromRemoteDemo = true
            if (!_uiState.value.isDemoMode) {
                activateDemoMode()
            }
            return
        }

        if (syncedFromRemoteDemo) {
            syncedFromRemoteDemo = false
            if (_uiState.value.isDemoMode) {
                disconnect()
            }
        }

        if (device == null) {
            if (_uiState.value.pairedDeviceId != null && !_uiState.value.isConnected) {
                _uiState.update { it.copy(pairedDeviceId = null, selectedTarget = null) }
            }
            return
        }

        val currentState = _uiState.value
        val target = buildTargetForPairedDevice(device, currentState.discoveredReceivers)
        val sameTarget = currentState.selectedTarget?.let { existing ->
            existing.id == target.id || existing.host.equals(target.host, ignoreCase = true)
        } ?: false

        if (currentState.isConnected && !sameTarget) {
            disconnect()
        }

        _uiState.update { state ->
            state.copy(
                selectedTarget = target,
                pairedDeviceId = device.id,
                isDemoMode = false,
            )
        }

        if (pendingCastAction != null) {
            connectToTarget(target, device, userInitiated = true)
        } else if (!sameTarget || _uiState.value.connectionState is AirPlayConnectionState.Disconnected) {
            connectToTarget(target, device, userInitiated = false)
        }
    }

    fun startDiscovery(forceRestart: Boolean = false) {
        if (!forceRestart && discoveryJob?.isActive == true) {
            return
        }

        discoveryJob?.cancel()
        companionDiscoveryJob?.cancel()
        probeJob?.cancel()

        _uiState.update { it.copy(isScanning = true, discoveryError = null) }

        discoveryJob = viewModelScope.launch {
            try {
                airPlayDiscovery.discoverAirPlayDevices(includeNonAppleTv = true).collect { devices ->
                    mdnsReceivers = devices
                    publishMergedReceivers(clearDiscoveryError = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        discoveryError = e.message ?: "Unable to scan for AirPlay receivers",
                    )
                }
            }
        }

        val pairedSnapshot = pairedDeviceStore.pairedDevices.value
        if (pairedSnapshot.isNotEmpty()) {
            launchPairedProbes(pairedSnapshot)
        }

        if (companionDiscovery != null) {
            companionDiscoveryJob = viewModelScope.launch {
                try {
                    companionDiscovery.discoverDevices(includeNonAppleTv = false).collect { companionDevices ->
                        val candidates = companionDevices.filter { atv ->
                            val hostLower = atv.host.lowercase(Locale.ROOT)
                            val knownInMdns = mdnsReceivers.any { it.host.equals(atv.host, ignoreCase = true) }
                            val knownInProbes = probedReceiversByHost.containsKey(hostLower)
                            !knownInMdns && !knownInProbes
                        }
                        if (candidates.isEmpty()) return@collect
                        val probed = coroutineScope {
                            candidates.map { atv ->
                                async {
                                    val result = airPlayProber(atv.host, DEFAULT_AIRPLAY_PORT)
                                    result?.let { probeResultToDiscovered(atv, it) }
                                }
                            }.awaitAll().filterNotNull()
                        }
                        if (probed.isNotEmpty()) {
                            probed.forEach { device ->
                                probedReceiversByHost[device.host.lowercase(Locale.ROOT)] = device
                            }
                            publishMergedReceivers(clearDiscoveryError = false)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Best-effort Companion fallback discovery; never overwrite primary AirPlay errors.
                }
            }
        }
    }

    fun refreshDiscovery() {
        startDiscovery(forceRestart = true)
    }

    fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        companionDiscoveryJob?.cancel()
        companionDiscoveryJob = null
        probeJob?.cancel()
        probeJob = null
        _uiState.update { it.copy(isScanning = false) }
    }

    fun openReceiverPicker() {
        _uiState.update { it.copy(showReceiverPicker = true) }
        startDiscovery(forceRestart = false)
    }

    fun dismissReceiverPicker() {
        _uiState.update { it.copy(showReceiverPicker = false) }
        val state = _uiState.value
        if (!state.isConnected &&
            state.connectionState !is AirPlayConnectionState.Connecting &&
            !state.pinPairingState.isActive
        ) {
            pendingCastAction = null
        }
    }

    // ---- Receiver Selection & Connection ----

    fun selectPairedDevice(device: PairedAppleTv) {
        val target = buildTargetForPairedDevice(device, _uiState.value.discoveredReceivers)
        _uiState.update {
            it.copy(
                selectedTarget = target,
                pairedDeviceId = device.id,
                isDemoMode = false,
                errorMessage = null,
                showReceiverPicker = false,
            )
        }
        connectToTarget(target, device, userInitiated = true)
    }

    fun connectSelectedTarget() {
        val state = _uiState.value
        if (state.isDemoMode) {
            activateDemoMode()
            return
        }
        val target = state.selectedTarget
        if (target == null) {
            openReceiverPicker()
            return
        }
        val paired = state.pairedDeviceId?.let { id ->
            pairedDeviceStore.pairedDevices.value.find { it.id == id }
        } ?: findMatchingPairedDevice(target, null, pairedDeviceStore.pairedDevices.value)
        connectToTarget(target, paired, userInitiated = true)
    }

    fun selectReceiver(device: DiscoveredAirPlayDevice) {
        val target = device.toAirPlayTarget()
        val matchedPaired = findMatchingPairedDevice(
            target = target,
            deviceIdRaw = device.deviceId,
            pairedList = pairedDeviceStore.pairedDevices.value,
        )
        _uiState.update {
            it.copy(
                selectedTarget = target,
                pairedDeviceId = matchedPaired?.id,
                isDemoMode = false,
                errorMessage = null,
                showReceiverPicker = false,
            )
        }
        connectToTarget(target, matchedPaired, userInitiated = true)
    }

    fun selectManualReceiver(host: String, port: Int, name: String? = null) {
        val trimmedHost = host.trim()
        if (trimmedHost.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Enter a valid IP address or hostname") }
            return
        }
        if (port !in 1..65535) {
            _uiState.update { it.copy(errorMessage = "Port must be between 1 and 65535") }
            return
        }
        val resolvedName = name?.trim()?.takeIf { it.isNotEmpty() } ?: "AirPlay ($trimmedHost)"
        val target = AirPlayTarget(
            id = "$trimmedHost:$port",
            name = resolvedName,
            host = trimmedHost,
            port = port,
        )
        val matchedPaired = findMatchingPairedDevice(
            target = target,
            deviceIdRaw = null,
            pairedList = pairedDeviceStore.pairedDevices.value,
        )
        _uiState.update {
            it.copy(
                selectedTarget = target,
                pairedDeviceId = matchedPaired?.id,
                isDemoMode = false,
                errorMessage = null,
                showReceiverPicker = false,
            )
        }
        stopDiscovery()
        connectToTarget(target, matchedPaired)
    }

    fun activateDemoMode() {
        _uiState.update { it.copy(showReceiverPicker = false) }
        stopDiscovery()
        connectJob?.cancel()
        castJob?.cancel()
        pinPairingJob?.cancel()
        cancelStalePinSessionAsync()
        pendingCastAction = null
        putPhotoFallbackActive = false

        val prevController = detachController()
        val demoController = demoControllerFactory()
        attachController(demoController)

        val demoTarget = AirPlayTarget(
            id = DemoAirPlayController.DEMO_DEVICE_ID,
            name = DemoAirPlayController.DEMO_DEVICE_NAME,
            host = DemoAirPlayController.DEMO_HOST,
            port = DemoAirPlayController.DEMO_PORT,
            model = DemoAirPlayController.DEMO_MODEL,
        )

        _uiState.update {
            it.copy(
                selectedTarget = demoTarget,
                pairedDeviceId = null,
                isDemoMode = true,
                connectionState = AirPlayConnectionState.Connecting,
                playbackInfo = AirPlayPlaybackInfo(),
                nowCastingTitle = null,
                nowCastingSubtitle = null,
                nowCastingKind = null,
                isCastingBusy = false,
                errorMessage = null,
                pinPairingState = PairingUiState(),
            )
        }

        connectJob = viewModelScope.launch {
            releaseLocalMediaServerAsync(closeServer = true)
            try {
                prevController?.disconnect()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Ignore previous session cleanup errors.
            }

            try {
                val info = demoController.connect(
                    host = demoTarget.host,
                    port = demoTarget.port,
                )
                if (activeController === demoController) {
                    _uiState.update { state ->
                        val conn = if (state.connectionState is AirPlayConnectionState.Connected) {
                            state.connectionState
                        } else {
                            AirPlayConnectionState.Connected(serverInfo = info, encrypted = true)
                        }
                        state.copy(
                            connectionState = conn,
                            statusToast = "AirPlay Demo Mode active",
                        )
                    }
                    executePendingCastIfAny(demoController)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                if (activeController === demoController) {
                    val msg = e.message ?: "Failed to start AirPlay demo mode"
                    _uiState.update {
                        it.copy(
                            connectionState = AirPlayConnectionState.Error(msg),
                            errorMessage = msg,
                        )
                    }
                }
            }
        }
    }

    fun disconnect() {
        connectJob?.cancel()
        connectJob = null
        castJob?.cancel()
        castJob = null
        pinPairingJob?.cancel()
        pinPairingJob = null
        cancelStalePinSessionAsync()
        pendingCastAction = null
        putPhotoFallbackActive = false

        val wasDemo = _uiState.value.isDemoMode
        val controller = detachController()

        viewModelScope.launch {
            releaseLocalMediaServerAsync(closeServer = true)
            try {
                controller?.disconnect()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Ignore disconnect errors.
            }
        }

        _uiState.update { state ->
            state.copy(
                selectedTarget = if (wasDemo) null else state.selectedTarget,
                isDemoMode = false,
                connectionState = AirPlayConnectionState.Disconnected,
                playbackInfo = AirPlayPlaybackInfo(),
                nowCastingTitle = null,
                nowCastingSubtitle = null,
                nowCastingKind = null,
                isCastingBusy = false,
                errorMessage = null,
                pinPairingState = PairingUiState(),
            )
        }
    }

    private fun connectToTarget(
        target: AirPlayTarget,
        matchedPaired: PairedAppleTv?,
        userInitiated: Boolean = true,
    ) {
        connectJob?.cancel()
        castJob?.cancel()
        pinPairingJob?.cancel()
        cancelStalePinSessionAsync()
        putPhotoFallbackActive = false

        val previousController = detachController()
        val newController = controllerFactory()
        attachController(newController)

        _uiState.update {
            it.copy(
                selectedTarget = target,
                pairedDeviceId = matchedPaired?.id ?: it.pairedDeviceId,
                isDemoMode = false,
                connectionState = AirPlayConnectionState.Connecting,
                playbackInfo = AirPlayPlaybackInfo(),
                nowCastingTitle = null,
                nowCastingSubtitle = null,
                nowCastingKind = null,
                isCastingBusy = pendingCastAction != null,
                errorMessage = null,
                pinPairingState = PairingUiState(),
            )
        }

        connectJob = viewModelScope.launch {
            releaseLocalMediaServerAsync(closeServer = true)
            try {
                previousController?.disconnect()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Ignore cleanup failure from previous session.
            }

            val savedCredentials = matchedPaired?.airplayCredentials
            val preferTransient = savedCredentials == null

            try {
                val serverInfo = newController.connect(
                    host = target.host,
                    port = target.port,
                    credentials = savedCredentials,
                    preferTransient = preferTransient,
                )
                if (activeController === newController) {
                    _uiState.update { state ->
                        val nextConn = if (state.connectionState is AirPlayConnectionState.Connected) {
                            state.connectionState
                        } else {
                            AirPlayConnectionState.Connected(
                                serverInfo = serverInfo,
                                encrypted = savedCredentials != null || preferTransient,
                            )
                        }
                        state.copy(connectionState = nextConn)
                    }
                    executePendingCastIfAny(newController)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AirPlayException.PinRequired) {
                if (activeController === newController) {
                    if (userInitiated || pendingCastAction != null) {
                        beginAirPlayPinPairing(
                            target = target,
                            pairedId = matchedPaired?.id ?: _uiState.value.pairedDeviceId,
                            controller = newController,
                        )
                    } else {
                        _uiState.update {
                            it.copy(
                                isCastingBusy = false,
                                connectionState = AirPlayConnectionState.PinRequired(target.host, target.port),
                                pinPairingState = PairingUiState(),
                            )
                        }
                    }
                }
            } catch (e: AirPlayException.AuthenticationFailed) {
                if (activeController === newController) {
                    if (savedCredentials != null && (userInitiated || pendingCastAction != null)) {
                        beginAirPlayPinPairing(
                            target = target,
                            pairedId = matchedPaired?.id ?: _uiState.value.pairedDeviceId,
                            controller = newController,
                        )
                    } else if (!userInitiated && pendingCastAction == null) {
                        _uiState.update {
                            it.copy(
                                isCastingBusy = false,
                                connectionState = if (savedCredentials != null) {
                                    AirPlayConnectionState.PinRequired(target.host, target.port)
                                } else {
                                    AirPlayConnectionState.Disconnected
                                },
                                pinPairingState = PairingUiState(),
                            )
                        }
                    } else {
                        pendingCastAction = null
                        val msg = e.message ?: "AirPlay authentication failed"
                        _uiState.update {
                            it.copy(
                                isCastingBusy = false,
                                connectionState = AirPlayConnectionState.Error(msg),
                                errorMessage = msg,
                            )
                        }
                    }
                }
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                if (activeController === newController) {
                    if (!userInitiated && pendingCastAction == null) {
                        _uiState.update {
                            it.copy(
                                isCastingBusy = false,
                                connectionState = AirPlayConnectionState.Disconnected,
                                errorMessage = null,
                            )
                        }
                    } else {
                        pendingCastAction = null
                        val msg = e.message ?: "Could not connect to ${target.name}"
                        _uiState.update {
                            it.copy(
                                isCastingBusy = false,
                                connectionState = AirPlayConnectionState.Error(msg),
                                errorMessage = msg,
                            )
                        }
                    }
                }
            }
        }
    }

    // ---- Tabs & URL / Media Casting ----

    fun selectTab(tab: AirPlayTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun onUrlInputChange(value: String) {
        _uiState.update { it.copy(urlInput = value) }
    }

    fun castVideoUrl(url: String = uiState.value.urlInput, title: String? = null) {
        val trimmed = url.trim()
        if (trimmed.isEmpty() ||
            (!trimmed.startsWith("http://", ignoreCase = true) &&
                !trimmed.startsWith("https://", ignoreCase = true))
        ) {
            _uiState.update { it.copy(errorMessage = "Enter a valid http:// or https:// stream URL") }
            return
        }

        val resolvedTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: inferTitleFromUrl(trimmed)
        val kind = inferMediaKindFromUrl(trimmed)
        _uiState.update { it.copy(urlInput = trimmed, errorMessage = null) }

        enqueueOrRunCast(
            title = resolvedTitle,
            subtitle = trimmed,
            kind = kind,
        ) { controller ->
            releaseLocalMediaServerAsync(closeServer = false)
            controller.playUrl(trimmed)
        }
    }

    fun castSampleStream(sample: AirPlaySampleStream) {
        _uiState.update {
            it.copy(
                activeTab = AirPlayTab.VideoUrl,
                urlInput = sample.url,
                errorMessage = null,
            )
        }
        enqueueOrRunCast(
            title = sample.title,
            subtitle = sample.subtitle,
            kind = sample.kind,
        ) { controller ->
            releaseLocalMediaServerAsync(closeServer = false)
            controller.playUrl(sample.url)
        }
    }

    fun onLocalMediaPicked(uriString: String, displayName: String, mimeType: String) {
        val (resolvedName, resolvedMime) = if (displayName.isBlank() || mimeType.isBlank()) {
            val resolved = localMediaBridge.resolveDisplayInfo(
                uriString = uriString,
                fallbackMime = mimeType.takeIf { it.isNotBlank() },
            )
            (displayName.takeIf { it.isNotBlank() } ?: resolved.first) to
                (mimeType.takeIf { it.isNotBlank() } ?: resolved.second)
        } else {
            displayName to mimeType
        }

        val kind = mediaKindFromMime(resolvedMime)
        _uiState.update {
            it.copy(
                selectedLocalMedia = LocalMediaSelection(
                    uriString = uriString,
                    displayName = resolvedName,
                    mimeType = resolvedMime,
                    kind = kind,
                ),
                errorMessage = null,
            )
        }
    }

    fun castSelectedLocalMedia() {
        val selection = _uiState.value.selectedLocalMedia ?: run {
            _uiState.update { it.copy(errorMessage = "Choose a local media file first") }
            return
        }

        if (selection.kind == AirPlayMediaKind.Photo) {
            val assetKey = photoAssetKeys.getOrPut(selection.uriString) { UUID.randomUUID().toString() }
            enqueueOrRunCast(
                title = selection.displayName,
                subtitle = "Local photo",
                kind = AirPlayMediaKind.Photo,
            ) { controller ->
                castPhotoWithFallback(
                    controller = controller,
                    uriString = selection.uriString,
                    displayName = selection.displayName,
                    assetKey = assetKey,
                )
            }
            return
        }

        val subtitle = if (_uiState.value.isDemoMode) {
            "Demo local stream"
        } else {
            "Streaming from phone"
        }

        enqueueOrRunCast(
            title = selection.displayName,
            subtitle = subtitle,
            kind = selection.kind,
        ) { controller ->
            if (_uiState.value.isDemoMode) {
                val safeName = selection.displayName.replace(" ", "%20")
                controller.playUrl("http://${DemoAirPlayController.DEMO_HOST}/media/$safeName")
            } else {
                val lanIp = lanAddressResolver.resolveLanIpv4()
                    ?: throw IllegalStateException(
                        "Unable to determine phone Wi-Fi IP address. Connect to the same Wi-Fi network as your Apple TV."
                    )
                val source = localMediaBridge.createMediaSource(
                    uriString = selection.uriString,
                    displayName = selection.displayName,
                    mimeType = selection.mimeType,
                )
                val server = ensureMediaServerStarted()
                val previousToken = activeMediaToken
                val newToken = server.register(source)
                activeMediaToken = newToken
                try {
                    val streamUrl = server.buildUrl(lanIp, newToken)
                    controller.playUrl(streamUrl)
                } catch (t: Throwable) {
                    server.unregister(newToken)
                    if (activeMediaToken == newToken) {
                        activeMediaToken = previousToken
                    }
                    throw t
                }
                if (previousToken != null && previousToken != newToken) {
                    server.unregister(previousToken)
                }
            }
        }
    }

    fun onPhotosPicked(items: List<PhotoSlideItem>) {
        if (items.isEmpty()) return
        _uiState.update {
            it.copy(
                photoQueue = items,
                currentPhotoIndex = 0,
                errorMessage = null,
            )
        }
    }

    fun castPhotoAt(index: Int) {
        val queue = _uiState.value.photoQueue
        if (index !in queue.indices) return
        val item = queue[index]
        val assetKey = photoAssetKeys.getOrPut(item.uriString) { UUID.randomUUID().toString() }

        _uiState.update {
            it.copy(
                activeTab = AirPlayTab.Photos,
                currentPhotoIndex = index,
                errorMessage = null,
            )
        }

        enqueueOrRunCast(
            title = item.displayName,
            subtitle = "Photo ${index + 1} of ${queue.size}",
            kind = AirPlayMediaKind.Photo,
        ) { controller ->
            castPhotoWithFallback(
                controller = controller,
                uriString = item.uriString,
                displayName = item.displayName,
                assetKey = assetKey,
            )
        }
    }

    fun nextPhoto() {
        val state = _uiState.value
        val queue = state.photoQueue
        if (queue.isEmpty()) return
        val nextIndex = if (state.currentPhotoIndex < 0) {
            0
        } else {
            (state.currentPhotoIndex + 1).coerceAtMost(queue.lastIndex)
        }
        if (nextIndex == state.currentPhotoIndex &&
            state.isActivelyCasting &&
            state.nowCastingKind == AirPlayMediaKind.Photo
        ) {
            return
        }
        castPhotoAt(nextIndex)
    }

    fun previousPhoto() {
        val state = _uiState.value
        val queue = state.photoQueue
        if (queue.isEmpty()) return
        val prevIndex = if (state.currentPhotoIndex < 0) {
            0
        } else {
            (state.currentPhotoIndex - 1).coerceAtLeast(0)
        }
        if (prevIndex == state.currentPhotoIndex &&
            state.isActivelyCasting &&
            state.nowCastingKind == AirPlayMediaKind.Photo
        ) {
            return
        }
        castPhotoAt(prevIndex)
    }

    fun setPhotoTransition(transition: AirPlayPhotoTransition) {
        _uiState.update { it.copy(photoTransition = transition) }
    }

    // ---- Playback Controls ----

    fun togglePlayPause() {
        val controller = activeController ?: return
        val state = _uiState.value
        if (!state.isConnected) return

        viewModelScope.launch {
            try {
                if (state.playbackInfo.isPlaying) {
                    controller.pause()
                } else {
                    controller.play()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                _uiState.update { it.copy(errorMessage = e.message ?: "Playback control failed") }
            }
        }
    }

    fun scrubTo(positionSeconds: Double) {
        val controller = activeController ?: return
        val state = _uiState.value
        if (!state.isConnected) return
        val duration = state.playbackInfo.durationSeconds
        val targetPosition = if (duration > 0.0) {
            positionSeconds.coerceIn(0.0, duration)
        } else {
            positionSeconds.coerceAtLeast(0.0)
        }

        viewModelScope.launch {
            try {
                controller.scrub(targetPosition)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                _uiState.update { it.copy(errorMessage = e.message ?: "Seek failed") }
            }
        }
    }

    fun skipBy(deltaSeconds: Double) {
        val currentPosition = _uiState.value.playbackInfo.positionSeconds
        scrubTo(currentPosition + deltaSeconds)
    }

    fun stopCasting() {
        castJob?.cancel()
        castJob = null
        pendingCastAction = null

        val controller = activeController
        val wasConnected = _uiState.value.isConnected

        _uiState.update {
            it.copy(
                nowCastingTitle = null,
                nowCastingSubtitle = null,
                nowCastingKind = null,
                isCastingBusy = false,
                playbackInfo = AirPlayPlaybackInfo(),
            )
        }

        viewModelScope.launch {
            releaseLocalMediaServerAsync(closeServer = true)
            if (controller != null && wasConnected) {
                try {
                    controller.stop()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (e is VirtualMachineError) throw e
                    _uiState.update { it.copy(errorMessage = e.message ?: "Failed to stop casting") }
                }
            }
        }
    }

    // ---- PIN Pairing ----

    fun onPinDigit(digit: Char) {
        if (!digit.isDigit()) return
        val current = _uiState.value.pinPairingState
        if (!current.isActive || current.isStarting || current.isSubmitting || current.needsRetrySession) {
            return
        }
        if (current.pin.length >= PairingUiState.PIN_LENGTH) return

        val nextPin = current.pin + digit
        _uiState.update {
            it.copy(
                pinPairingState = it.pinPairingState.copy(
                    pin = nextPin,
                    errorMessage = null,
                    rateLimitSeconds = null,
                ),
            )
        }

        if (nextPin.length == PairingUiState.PIN_LENGTH) {
            submitAirPlayPin(nextPin)
        }
    }

    fun onPinBackspace() {
        val current = _uiState.value.pinPairingState
        if (!current.isActive || current.isStarting || current.isSubmitting || current.pin.isEmpty()) {
            return
        }
        _uiState.update {
            it.copy(
                pinPairingState = it.pinPairingState.copy(
                    pin = current.pin.dropLast(1),
                    errorMessage = null,
                ),
            )
        }
    }

    fun retryPinPairing() {
        val pinState = _uiState.value.pinPairingState
        if (!pinState.isActive) return
        val target = _uiState.value.selectedTarget ?: AirPlayTarget(
            id = "${pinState.host}:${pinState.port}",
            name = pinState.deviceName,
            host = pinState.host,
            port = pinState.port,
            model = pinState.model,
        )
        val controller = activeController ?: controllerFactory().also { attachController(it) }
        beginAirPlayPinPairing(
            target = target,
            pairedId = pinState.existingId ?: _uiState.value.pairedDeviceId,
            controller = controller,
        )
    }

    fun cancelPinPairing() {
        pinPairingJob?.cancel()
        pinPairingJob = null
        cancelStalePinSessionAsync()
        pendingCastAction = null
        _uiState.update {
            it.copy(
                pinPairingState = PairingUiState(),
                isCastingBusy = false,
            )
        }
    }

    private fun beginAirPlayPinPairing(
        target: AirPlayTarget,
        pairedId: String?,
        controller: AirPlayController,
    ) {
        pinPairingJob?.cancel()
        val staleSession = activePinSession
        activePinSession = null

        _uiState.update {
            it.copy(
                isCastingBusy = false,
                connectionState = AirPlayConnectionState.PinRequired(target.host, target.port),
                pinPairingState = PairingUiState(
                    isActive = true,
                    deviceName = target.name,
                    host = target.host,
                    port = target.port,
                    model = target.model,
                    existingId = pairedId,
                    pin = "",
                    isStarting = true,
                    isSubmitting = false,
                    errorMessage = null,
                    rateLimitSeconds = null,
                    shakeTrigger = it.pinPairingState.shakeTrigger,
                    needsRetrySession = false,
                ),
            )
        }

        pinPairingJob = viewModelScope.launch {
            try {
                staleSession?.cancel()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Ignore stale session cleanup errors.
            }

            try {
                val session = controller.beginPinPairing(
                    host = target.host,
                    port = target.port,
                )
                activePinSession = session
                _uiState.update {
                    it.copy(
                        pinPairingState = it.pinPairingState.copy(
                            isStarting = false,
                            needsRetrySession = false,
                            errorMessage = null,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                _uiState.update {
                    it.copy(
                        pinPairingState = it.pinPairingState.copy(
                            isStarting = false,
                            isSubmitting = false,
                            needsRetrySession = true,
                            errorMessage = e.message?.takeIf { msg -> msg.isNotBlank() }
                                ?: "Could not start AirPlay PIN pairing with ${target.name}",
                        ),
                    )
                }
            }
        }
    }

    private fun submitAirPlayPin(pin: String) {
        val current = _uiState.value.pinPairingState
        if (!current.isActive || current.isSubmitting) return

        val session = activePinSession ?: run {
            _uiState.update {
                it.copy(
                    pinPairingState = it.pinPairingState.copy(
                        needsRetrySession = true,
                        errorMessage = "Session expired. Tap Try Again for a new code.",
                    ),
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                pinPairingState = it.pinPairingState.copy(
                    pin = pin,
                    isSubmitting = true,
                    errorMessage = null,
                    rateLimitSeconds = null,
                ),
            )
        }

        pinPairingJob = viewModelScope.launch {
            try {
                val credentials = session.submitPin(pin)
                activePinSession = null

                val stateAfterAuth = _uiState.value
                val target = stateAfterAuth.selectedTarget ?: AirPlayTarget(
                    id = "${current.host}:${current.port}",
                    name = current.deviceName,
                    host = current.host,
                    port = current.port,
                    model = current.model,
                )
                val pairedId = current.existingId
                    ?: stateAfterAuth.pairedDeviceId
                    ?: findMatchingPairedDevice(target, null, pairedDeviceStore.pairedDevices.value)?.id

                if (pairedId != null) {
                    pairedDeviceStore.updateAirPlayConfig(
                        id = pairedId,
                        airplayPort = target.port,
                        credentials = credentials,
                    )
                }

                _uiState.update {
                    it.copy(
                        pairedDeviceId = pairedId ?: it.pairedDeviceId,
                        pinPairingState = PairingUiState(),
                        connectionState = AirPlayConnectionState.Connecting,
                        statusToast = "Paired AirPlay with ${target.name}",
                    )
                }

                val controller = activeController ?: controllerFactory().also { attachController(it) }
                val serverInfo = controller.connect(
                    host = target.host,
                    port = target.port,
                    credentials = credentials,
                    preferTransient = false,
                )

                if (activeController === controller) {
                    _uiState.update { state ->
                        val nextConn = if (state.connectionState is AirPlayConnectionState.Connected) {
                            state.connectionState
                        } else {
                            AirPlayConnectionState.Connected(serverInfo = serverInfo, encrypted = true)
                        }
                        state.copy(connectionState = nextConn)
                    }
                    executePendingCastIfAny(controller)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AirPlayException.InvalidPin) {
                activePinSession = null
                _uiState.update {
                    it.copy(
                        pinPairingState = it.pinPairingState.copy(
                            isStarting = false,
                            isSubmitting = false,
                            pin = "",
                            shakeTrigger = it.pinPairingState.shakeTrigger + 1,
                            needsRetrySession = true,
                            errorMessage = "Incorrect code. Check your TV and try again.",
                            rateLimitSeconds = null,
                        ),
                    )
                }
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                activePinSession = null
                _uiState.update {
                    it.copy(
                        pinPairingState = it.pinPairingState.copy(
                            isStarting = false,
                            isSubmitting = false,
                            pin = "",
                            needsRetrySession = true,
                            errorMessage = e.message?.takeIf { msg -> msg.isNotBlank() }
                                ?: "AirPlay pairing failed. Please try again.",
                        ),
                    )
                }
            }
        }
    }

    // ---- Share Intents ----

    fun handleSharedUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        _uiState.update {
            it.copy(
                activeTab = AirPlayTab.VideoUrl,
                urlInput = trimmed,
                errorMessage = null,
            )
        }
        castVideoUrl(url = trimmed)
    }

    fun handleSharedMedia(uriString: String, displayName: String, mimeType: String) {
        val (resolvedName, resolvedMime) = if (displayName.isBlank() || mimeType.isBlank()) {
            val resolved = localMediaBridge.resolveDisplayInfo(
                uriString = uriString,
                fallbackMime = mimeType.takeIf { it.isNotBlank() },
            )
            (displayName.takeIf { it.isNotBlank() } ?: resolved.first) to
                (mimeType.takeIf { it.isNotBlank() } ?: resolved.second)
        } else {
            displayName to mimeType
        }

        val kind = mediaKindFromMime(resolvedMime)
        if (kind == AirPlayMediaKind.Photo) {
            val item = PhotoSlideItem(uriString = uriString, displayName = resolvedName)
            _uiState.update {
                it.copy(
                    activeTab = AirPlayTab.Photos,
                    photoQueue = listOf(item),
                    currentPhotoIndex = 0,
                    errorMessage = null,
                )
            }
            castPhotoAt(0)
        } else {
            _uiState.update {
                it.copy(
                    activeTab = AirPlayTab.LocalMedia,
                    selectedLocalMedia = LocalMediaSelection(
                        uriString = uriString,
                        displayName = resolvedName,
                        mimeType = resolvedMime,
                        kind = kind,
                    ),
                    errorMessage = null,
                )
            }
            castSelectedLocalMedia()
        }
    }

    // ---- UI Helpers ----

    fun dismissToast() {
        _uiState.update { it.copy(statusToast = null) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    // ---- Internal Helpers ----

    private fun enqueueOrRunCast(
        title: String,
        subtitle: String?,
        kind: AirPlayMediaKind,
        block: suspend (AirPlayController) -> Unit,
    ) {
        val action = PendingCastAction(
            title = title,
            subtitle = subtitle,
            kind = kind,
            block = block,
        )

        val state = _uiState.value
        val controller = activeController
        if (state.isConnected && controller != null) {
            runCastAction(controller, action)
            return
        }

        pendingCastAction = action

        if (state.connectionState is AirPlayConnectionState.Connecting) {
            _uiState.update { it.copy(isCastingBusy = true, errorMessage = null) }
            return
        }

        val target = state.selectedTarget
        if (target == null) {
            _uiState.update { it.copy(statusToast = "Select an AirPlay receiver to cast") }
            openReceiverPicker()
            return
        }

        if (state.isDemoMode) {
            activateDemoModeWithPending(action)
            return
        }

        val paired = state.pairedDeviceId?.let { id ->
            pairedDeviceStore.pairedDevices.value.find { it.id == id }
        } ?: findMatchingPairedDevice(target, null, pairedDeviceStore.pairedDevices.value)

        connectToTarget(target, paired)
    }

    private fun activateDemoModeWithPending(action: PendingCastAction) {
        activateDemoMode()
        pendingCastAction = action
    }

    private suspend fun executePendingCastIfAny(controller: AirPlayController) {
        val pending = pendingCastAction ?: return
        pendingCastAction = null
        executeCastSuspended(controller, pending)
    }

    private fun runCastAction(controller: AirPlayController, action: PendingCastAction) {
        castJob?.cancel()
        castJob = viewModelScope.launch {
            executeCastSuspended(controller, action)
        }
    }

    private suspend fun executeCastSuspended(
        controller: AirPlayController,
        action: PendingCastAction,
        allowReconnect: Boolean = true,
    ) {
        _uiState.update { it.copy(isCastingBusy = true, errorMessage = null) }
        try {
            action.block(controller)
            if (activeController === controller) {
                _uiState.update {
                    it.copy(
                        isCastingBusy = false,
                        nowCastingTitle = action.title,
                        nowCastingSubtitle = action.subtitle,
                        nowCastingKind = action.kind,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AirPlayException.PinRequired) {
            if (activeController === controller) {
                pendingCastAction = action
                val target = _uiState.value.selectedTarget
                if (target != null) {
                    beginAirPlayPinPairing(target, _uiState.value.pairedDeviceId, controller)
                } else {
                    _uiState.update {
                        it.copy(
                            isCastingBusy = false,
                            errorMessage = e.message ?: "AirPlay PIN required",
                        )
                    }
                }
            }
        } catch (e: AirPlayException.HttpError) {
            if (activeController === controller) {
                if (e.statusCode == 401 || e.statusCode == 403 || e.statusCode == 470) {
                    pendingCastAction = action
                    val target = _uiState.value.selectedTarget
                    if (target != null) {
                        beginAirPlayPinPairing(target, _uiState.value.pairedDeviceId, controller)
                        return
                    }
                }
                _uiState.update {
                    it.copy(
                        isCastingBusy = false,
                        errorMessage = e.message ?: "Failed to cast ${action.title}",
                    )
                }
            }
        } catch (e: AirPlayException.ConnectionFailed) {
            if (activeController === controller) {
                val state = _uiState.value
                val target = state.selectedTarget
                if (allowReconnect && !state.isDemoMode && target != null) {
                    val paired = state.pairedDeviceId?.let { id ->
                        pairedDeviceStore.pairedDevices.value.find { it.id == id }
                    } ?: findMatchingPairedDevice(target, null, pairedDeviceStore.pairedDevices.value)
                    val savedCredentials = paired?.airplayCredentials
                    try {
                        val serverInfo = controller.connect(
                            host = target.host,
                            port = target.port,
                            credentials = savedCredentials,
                            preferTransient = savedCredentials == null,
                        )
                        if (activeController === controller) {
                            _uiState.update { s ->
                                val nextConn = if (s.connectionState is AirPlayConnectionState.Connected) {
                                    s.connectionState
                                } else {
                                    AirPlayConnectionState.Connected(
                                        serverInfo = serverInfo,
                                        encrypted = savedCredentials != null,
                                    )
                                }
                                s.copy(connectionState = nextConn)
                            }
                            executeCastSuspended(controller, action, allowReconnect = false)
                            return
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: AirPlayException.PinRequired) {
                        if (activeController === controller) {
                            pendingCastAction = action
                            beginAirPlayPinPairing(target, paired?.id ?: _uiState.value.pairedDeviceId, controller)
                            return
                        }
                    } catch (re: Throwable) {
                        if (re is VirtualMachineError) throw re
                        if (activeController === controller) {
                            _uiState.update {
                                it.copy(
                                    isCastingBusy = false,
                                    errorMessage = re.message ?: "Failed to cast ${action.title}",
                                )
                            }
                        }
                        return
                    }
                }
                _uiState.update {
                    it.copy(
                        isCastingBusy = false,
                        errorMessage = e.message ?: "Failed to cast ${action.title}",
                    )
                }
            }
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            if (activeController === controller) {
                _uiState.update {
                    it.copy(
                        isCastingBusy = false,
                        errorMessage = e.message ?: "Failed to cast ${action.title}",
                    )
                }
            }
        }
    }

    private fun launchPairedProbes(devices: List<PairedAppleTv>) {
        probeJob?.cancel()
        probeJob = viewModelScope.launch {
            val probed = coroutineScope {
                devices.map { paired ->
                    async {
                        val port = paired.airplayPort ?: DEFAULT_AIRPLAY_PORT
                        val result = try {
                            airPlayProber(paired.host, port)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            null
                        }
                        result?.let { probeResultToDiscovered(paired, it) }
                    }
                }.awaitAll().filterNotNull()
            }
            if (probed.isNotEmpty()) {
                probed.forEach { device ->
                    probedReceiversByHost[device.host.lowercase(Locale.ROOT)] = device
                }
                publishMergedReceivers(clearDiscoveryError = false)
            }
        }
    }

    private fun publishMergedReceivers(clearDiscoveryError: Boolean) {
        val merged = mergeReceivers(mdnsReceivers, probedReceiversByHost.values.toList())
        _uiState.update { state ->
            val currentTarget = state.selectedTarget
            val matchedDiscovered = if (!state.isDemoMode && currentTarget != null) {
                merged.find { discovered ->
                    targetsMatch(currentTarget, discovered)
                }
            } else {
                null
            }
            val updatedTarget = if (matchedDiscovered != null && currentTarget != null) {
                currentTarget.copy(
                    name = matchedDiscovered.name,
                    host = matchedDiscovered.host,
                    port = matchedDiscovered.port,
                    model = matchedDiscovered.model ?: currentTarget.model,
                    supportsTransientPairing = matchedDiscovered.supportsTransientPairing,
                    supportsNormalPairing = matchedDiscovered.supportsNormalPairing,
                    pinRequired = matchedDiscovered.pinRequired,
                    passwordRequired = matchedDiscovered.passwordRequired,
                )
            } else {
                currentTarget
            }
            val pairedId = state.pairedDeviceId
                ?: updatedTarget?.let {
                    findMatchingPairedDevice(
                        target = it,
                        deviceIdRaw = matchedDiscovered?.deviceId,
                        pairedList = pairedDeviceStore.pairedDevices.value,
                    )?.id
                }
            state.copy(
                discoveredReceivers = merged,
                discoveryError = if (clearDiscoveryError) null else state.discoveryError,
                selectedTarget = updatedTarget,
                pairedDeviceId = pairedId,
            )
        }
    }

    private fun mergeReceivers(
        mdnsList: List<DiscoveredAirPlayDevice>,
        probedList: List<DiscoveredAirPlayDevice>,
    ): List<DiscoveredAirPlayDevice> {
        if (probedList.isEmpty()) return mdnsList
        val result = ArrayList<DiscoveredAirPlayDevice>(mdnsList.size + probedList.size)
        result.addAll(mdnsList)
        for (probed in probedList) {
            val probedNormId = normalizeDeviceId(probed.deviceId) ?: normalizeDeviceId(probed.id)
            val alreadyPresent = result.any { existing ->
                val existingNormId = normalizeDeviceId(existing.deviceId) ?: normalizeDeviceId(existing.id)
                existing.id == probed.id ||
                    (probedNormId != null && existingNormId == probedNormId) ||
                    existing.host.equals(probed.host, ignoreCase = true)
            }
            if (!alreadyPresent) {
                result.add(probed)
            }
        }
        return result.sortedWith(
            compareByDescending<DiscoveredAirPlayDevice> { it.isAppleTvModel }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                .thenBy { it.id },
        )
    }

    private fun probeResultToDiscovered(
        paired: PairedAppleTv,
        result: AirPlayProbeResult,
    ): DiscoveredAirPlayDevice {
        val info = result.serverInfo
        val model = info?.model ?: paired.model
        val isAppleTv = model?.startsWith("AppleTV", ignoreCase = true) ?: true
        val features = info?.features ?: 0L
        return DiscoveredAirPlayDevice(
            id = paired.id,
            name = paired.name,
            host = result.host,
            port = result.port,
            model = model,
            deviceId = info?.deviceId ?: paired.credentials.atvId,
            sourceVersion = info?.sourceVersion,
            features = features,
            flags = info?.statusFlags ?: 0L,
            isAppleTvModel = isAppleTv,
            supportsVideo = isAppleTv || hasFeatureBit(features, 0) || hasFeatureBit(features, 49),
            supportsPhoto = isAppleTv || hasFeatureBit(features, 1),
            supportsAudio = isAppleTv || hasFeatureBit(features, 9),
            supportsTransientPairing = info?.supportsTransientPairing ?: true,
            supportsNormalPairing = true,
            pinRequired = result.requiresAuth || (info?.pinRequired == true),
            passwordRequired = info?.passwordRequired == true,
        )
    }

    private fun probeResultToDiscovered(
        atv: DiscoveredAppleTv,
        result: AirPlayProbeResult,
    ): DiscoveredAirPlayDevice {
        val info = result.serverInfo
        val model = info?.model ?: atv.model
        val isAppleTv = atv.isAppleTvModel || (model?.startsWith("AppleTV", ignoreCase = true) ?: true)
        val features = info?.features ?: 0L
        return DiscoveredAirPlayDevice(
            id = atv.id,
            name = atv.name,
            host = result.host,
            port = result.port,
            model = model,
            deviceId = info?.deviceId ?: atv.macAddress,
            sourceVersion = info?.sourceVersion,
            features = features,
            flags = info?.statusFlags ?: 0L,
            isAppleTvModel = isAppleTv,
            supportsVideo = isAppleTv || hasFeatureBit(features, 0) || hasFeatureBit(features, 49),
            supportsPhoto = isAppleTv || hasFeatureBit(features, 1),
            supportsAudio = isAppleTv || hasFeatureBit(features, 9),
            supportsTransientPairing = info?.supportsTransientPairing ?: true,
            supportsNormalPairing = true,
            pinRequired = result.requiresAuth || (info?.pinRequired == true),
            passwordRequired = info?.passwordRequired == true,
        )
    }

    private fun hasFeatureBit(mask: Long, bit: Int): Boolean =
        ((mask ushr bit) and 1L) == 1L

    private fun attachController(controller: AirPlayController) {
        activeController = controller
        controllerObserverJobs += viewModelScope.launch {
            controller.connectionState.collect { conn ->
                if (activeController === controller) {
                    _uiState.update { state ->
                        if (state.pinPairingState.isActive && conn is AirPlayConnectionState.Error) {
                            state
                        } else {
                            state.copy(connectionState = conn)
                        }
                    }
                }
            }
        }
        controllerObserverJobs += viewModelScope.launch {
            controller.playbackInfo.collect { info ->
                if (activeController === controller) {
                    _uiState.update { it.copy(playbackInfo = info) }
                }
            }
        }
    }

    private fun detachController(): AirPlayController? {
        val old = activeController
        activeController = null
        controllerObserverJobs.forEach { it.cancel() }
        controllerObserverJobs.clear()
        return old
    }

    private suspend fun ensureMediaServerStarted(): LocalMediaHttpServer = withContext(Dispatchers.IO) {
        val existing = mediaServer
        if (existing != null) {
            existing.start()
            return@withContext existing
        }
        val created = mediaServerFactory()
        created.start()
        mediaServer = created
        created
    }

    private suspend fun releaseLocalMediaServerAsync(closeServer: Boolean) {
        val token = activeMediaToken
        activeMediaToken = null
        val server = if (closeServer) {
            val s = mediaServer
            mediaServer = null
            s
        } else {
            mediaServer
        }

        if (token != null || (closeServer && server != null)) {
            withContext(NonCancellable + Dispatchers.IO) {
                if (token != null) {
                    runCatching { server?.unregister(token) }
                }
                if (closeServer) {
                    runCatching { server?.close() }
                }
            }
        }
    }

    private suspend fun castPhotoWithFallback(
        controller: AirPlayController,
        uriString: String,
        displayName: String,
        assetKey: String,
    ) {
        val serverInfo = (_uiState.value.connectionState as? AirPlayConnectionState.Connected)?.serverInfo
        val skipPutPhoto = !_uiState.value.isDemoMode &&
            (putPhotoFallbackActive || (serverInfo != null && serverInfo.features != 0L && !serverInfo.supportsPhoto))
        if (skipPutPhoto) {
            castPhotoAsStillVideo(controller, uriString, displayName)
            return
        }

        releaseLocalMediaServerAsync(closeServer = false)
        val jpegBytes = loadPhotoBytesSafely(uriString)
        try {
            controller.castPhoto(jpegBytes, assetKey, _uiState.value.photoTransition)
        } catch (e: AirPlayException.HttpError) {
            if (!_uiState.value.isDemoMode && e.statusCode in PHOTO_FALLBACK_STATUS_CODES) {
                putPhotoFallbackActive = true
                castPhotoAsStillVideo(controller, uriString, displayName)
            } else {
                throw e
            }
        }
    }

    private suspend fun castPhotoAsStillVideo(
        controller: AirPlayController,
        uriString: String,
        displayName: String,
    ) {
        val lanIp = lanAddressResolver.resolveLanIpv4()
            ?: throw IllegalStateException(
                "Unable to determine phone Wi-Fi IP address. Connect to the same Wi-Fi network as your Apple TV.",
            )
        val source = localMediaBridge.createStillPhotoVideoSource(
            uriString = uriString,
            displayName = displayName,
        )
        val server = ensureMediaServerStarted()
        val previousToken = activeMediaToken
        val newToken = server.register(source)
        activeMediaToken = newToken
        try {
            val streamUrl = server.buildUrl(lanIp, newToken)
            controller.playUrl(streamUrl)
        } catch (t: Throwable) {
            server.unregister(newToken)
            if (activeMediaToken == newToken) {
                activeMediaToken = previousToken
            }
            throw t
        }
        if (previousToken != null && previousToken != newToken) {
            server.unregister(previousToken)
        }
    }

    private suspend fun loadPhotoBytesSafely(uriString: String): ByteArray {
        return try {
            localMediaBridge.loadPhotoAsJpeg(uriString)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            if (_uiState.value.isDemoMode) {
                ByteArray(0)
            } else {
                throw e
            }
        }
    }

    private fun cancelStalePinSessionAsync() {
        val session = activePinSession ?: return
        activePinSession = null
        viewModelScope.launch {
            runCatching { session.cancel() }
        }
    }

    private fun buildTargetForPairedDevice(
        device: PairedAppleTv,
        discovered: List<DiscoveredAirPlayDevice>,
    ): AirPlayTarget {
        val normalizedId = normalizeDeviceId(device.id)
        val normalizedAtvId = normalizeDeviceId(device.credentials.atvId)
        val matched = discovered.find { candidate ->
            val candidateNorm = normalizeDeviceId(candidate.deviceId) ?: normalizeDeviceId(candidate.id)
            (normalizedId != null && candidateNorm == normalizedId) ||
                (normalizedAtvId != null && candidateNorm == normalizedAtvId) ||
                candidate.host.equals(device.host, ignoreCase = true)
        }
        return matched?.toAirPlayTarget() ?: AirPlayTarget(
            id = device.id,
            name = device.name,
            host = device.host,
            port = device.airplayPort ?: DEFAULT_AIRPLAY_PORT,
            model = device.model,
        )
    }

    private fun findMatchingPairedDevice(
        target: AirPlayTarget,
        deviceIdRaw: String?,
        pairedList: List<PairedAppleTv>,
    ): PairedAppleTv? {
        val targetNormId = normalizeDeviceId(deviceIdRaw) ?: normalizeDeviceId(target.id)
        if (targetNormId != null) {
            pairedList.firstOrNull { paired ->
                normalizeDeviceId(paired.id) == targetNormId ||
                    normalizeDeviceId(paired.credentials.atvId) == targetNormId
            }?.let { return it }
        }
        return pairedList.firstOrNull { paired ->
            paired.host.equals(target.host, ignoreCase = true)
        }
    }

    private fun targetsMatch(
        target: AirPlayTarget,
        discovered: DiscoveredAirPlayDevice,
    ): Boolean {
        if (target.id == discovered.id) return true
        val tNorm = normalizeDeviceId(target.id)
        val dNorm = normalizeDeviceId(discovered.deviceId) ?: normalizeDeviceId(discovered.id)
        if (tNorm != null && dNorm != null && tNorm == dNorm) return true
        return target.host.equals(discovered.host, ignoreCase = true)
    }

    private fun normalizeDeviceId(raw: String?): String? {
        val cleaned = raw?.lowercase(Locale.ROOT)?.filter { it.isLetterOrDigit() }.orEmpty()
        return cleaned.takeIf { it.length >= 6 }
    }

    private fun DiscoveredAirPlayDevice.toAirPlayTarget(): AirPlayTarget = AirPlayTarget(
        id = id,
        name = name,
        host = host,
        port = port,
        model = model,
        supportsTransientPairing = supportsTransientPairing,
        supportsNormalPairing = supportsNormalPairing,
        pinRequired = pinRequired,
        passwordRequired = passwordRequired,
    )

    private fun inferTitleFromUrl(url: String): String {
        val lastSegment = runCatching {
            URI(url).path?.substringAfterLast('/')
        }.getOrNull()?.takeIf { it.isNotBlank() }
        return lastSegment ?: "Web Stream"
    }

    private fun inferMediaKindFromUrl(url: String): AirPlayMediaKind {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            path.endsWith(".mp3") ||
                path.endsWith(".m4a") ||
                path.endsWith(".aac") ||
                path.endsWith(".wav") ||
                path.endsWith(".flac") -> AirPlayMediaKind.Audio
            else -> AirPlayMediaKind.Video
        }
    }

    private fun mediaKindFromMime(mimeType: String): AirPlayMediaKind {
        val lower = mimeType.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("audio/") -> AirPlayMediaKind.Audio
            lower.startsWith("image/") -> AirPlayMediaKind.Photo
            else -> AirPlayMediaKind.Video
        }
    }

    override fun onCleared() {
        connectJob?.cancel()
        castJob?.cancel()
        discoveryJob?.cancel()
        companionDiscoveryJob?.cancel()
        probeJob?.cancel()
        pinPairingJob?.cancel()
        val session = activePinSession
        activePinSession = null
        val controller = detachController()
        val token = activeMediaToken
        activeMediaToken = null
        val server = mediaServer
        mediaServer = null

        if (session != null || controller != null || server != null) {
            CoroutineScope(Dispatchers.IO).launch {
                if (token != null) runCatching { server?.unregister(token) }
                runCatching { server?.close() }
                runCatching { session?.cancel() }
                runCatching { controller?.disconnect() }
            }
        }
        super.onCleared()
    }

    companion object {
        const val DEFAULT_AIRPLAY_PORT = 7000
        private val PHOTO_FALLBACK_STATUS_CODES = setOf(404, 405, 500, 501)
    }
}
