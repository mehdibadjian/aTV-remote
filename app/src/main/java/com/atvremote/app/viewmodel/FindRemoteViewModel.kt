package com.atvremote.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.atvremote.core.discovery.model.PairedAppleTv
import com.atvremote.core.discovery.storage.PairedDeviceStore
import com.atvremote.core.findremote.ble.BleAdvertisement
import com.atvremote.core.findremote.ble.BleScanState
import com.atvremote.core.findremote.ble.DetectedBleCandidate
import com.atvremote.core.findremote.ble.FindRemoteScanner
import com.atvremote.core.findremote.ble.SiriRemoteBleMatcher
import com.atvremote.core.findremote.proximity.ProximityReading
import com.atvremote.core.findremote.proximity.ProximityTrend
import com.atvremote.core.findremote.proximity.ProximityZone
import com.atvremote.core.findremote.proximity.RssiProximityEngine
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * UI state for the Find Remote proximity radar screen and candidate picker sheet.
 */
data class FindRemoteUiState(
    val activeDevice: PairedAppleTv? = null,
    val pinnedAddress: String? = null,
    val pinnedName: String? = null,
    val useDemoMode: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val scanState: BleScanState = BleScanState.Idle,
    val candidates: List<DetectedBleCandidate> = emptyList(),
    val lockedCandidate: DetectedBleCandidate? = null,
    val proximity: ProximityReading = initialSearchingReading(),
    val showCandidatePicker: Boolean = false,
)

/**
 * Drives the Find Remote BLE scanning lifecycle, candidate classification/pinning,
 * RSSI smoothing, auto-locking, and stale signal decay.
 */
class FindRemoteViewModel(
    private val scanner: FindRemoteScanner,
    private val demoScanner: FindRemoteScanner,
    private val pairedDeviceStore: PairedDeviceStore,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val proximityEngine = RssiProximityEngine(nowMs)
    private val rawAdvertisementsByKey = LinkedHashMap<String, BleAdvertisement>()
    private val candidatesByKey = LinkedHashMap<String, DetectedBleCandidate>()

    private val _uiState = MutableStateFlow(FindRemoteUiState())
    val uiState: StateFlow<FindRemoteUiState> = _uiState.asStateFlow()

    private var isActive = false
    private var sessionPinnedAddress: String? = null
    private var sessionPinnedName: String? = null
    private var lockedAddressKey: String? = null

    private var scanJob: Job? = null
    private var scanStateJob: Job? = null
    private var decayJob: Job? = null

    private val activeScanner: FindRemoteScanner
        get() = if (_uiState.value.useDemoMode) demoScanner else scanner

    /**
     * Syncs the active paired Apple TV whose pinned Siri Remote BLE address should be used.
     */
    fun setActiveDevice(device: PairedAppleTv?) {
        val previousState = _uiState.value
        val previousDevice = previousState.activeDevice
        val previousEffectivePin = previousState.pinnedAddress

        val nextPinnedAddress = if (device != null) {
            sessionPinnedAddress = null
            sessionPinnedName = null
            device.pinnedRemoteBleAddress
        } else {
            sessionPinnedAddress
        }
        val nextPinnedName = if (device != null) {
            device.pinnedRemoteName
        } else {
            sessionPinnedName
        }

        val deviceChanged = previousDevice?.id != device?.id ||
            previousDevice?.pinnedRemoteBleAddress != device?.pinnedRemoteBleAddress ||
            previousDevice?.pinnedRemoteName != device?.pinnedRemoteName
        val pinChanged = !addressesEqual(previousEffectivePin, nextPinnedAddress)

        if (!deviceChanged && !pinChanged) {
            if (previousDevice != device) {
                _uiState.update { it.copy(activeDevice = device) }
            }
            return
        }

        _uiState.update {
            it.copy(
                activeDevice = device,
                pinnedAddress = nextPinnedAddress,
                pinnedName = nextPinnedName,
            )
        }

        if (pinChanged) {
            reclassifyAllAndRefresh(nowMs())
        }
    }

    /**
     * Starts BLE scanning (or demo radar scanning) and periodic stale-signal decay ticks.
     */
    fun start() {
        isActive = true
        if (scanJob?.isActive == true && scanStateJob?.isActive == true && decayJob?.isActive == true) {
            return
        }
        restartActiveScanner()
    }

    /**
     * Stops scanning and cancels all background collector and decay jobs.
     */
    fun stop() {
        isActive = false
        cancelSessionJobs()
        scanner.stopScanning()
        demoScanner.stopScanning()
        _uiState.update { it.copy(scanState = activeScanner.scanState.value) }
    }

    /**
     * Toggles between the live Android BLE scanner and the simulated demo radar scanner.
     */
    fun setDemoMode(enabled: Boolean) {
        if (_uiState.value.useDemoMode == enabled) return

        val previousScanner = activeScanner
        cancelSessionJobs()
        previousScanner.stopScanning()

        rawAdvertisementsByKey.clear()
        candidatesByKey.clear()
        lockedAddressKey = null
        proximityEngine.reset()

        val nextScanner = if (enabled) demoScanner else scanner
        _uiState.update {
            it.copy(
                useDemoMode = enabled,
                scanState = nextScanner.scanState.value,
                candidates = emptyList(),
                lockedCandidate = null,
                proximity = initialSearchingReading(),
            )
        }

        if (isActive) {
            restartActiveScanner()
        }
    }

    /**
     * Toggles adaptive haptic heartbeat pulsing on the Find Remote screen.
     */
    fun toggleHaptics() {
        _uiState.update { it.copy(hapticsEnabled = !it.hapticsEnabled) }
    }

    /**
     * Pins [candidate] as the user's Siri Remote and persists it on the active paired Apple TV.
     */
    fun pinCandidate(candidate: DetectedBleCandidate) {
        val device = _uiState.value.activeDevice
        val pinnedName = candidate.displayName

        if (device != null) {
            val updatedDevice = device.copy(
                pinnedRemoteBleAddress = candidate.address,
                pinnedRemoteName = pinnedName,
            )
            _uiState.update {
                it.copy(
                    activeDevice = updatedDevice,
                    pinnedAddress = candidate.address,
                    pinnedName = pinnedName,
                    showCandidatePicker = false,
                )
            }
            viewModelScope.launch {
                pairedDeviceStore.updatePinnedRemote(
                    id = device.id,
                    bleAddress = candidate.address,
                    remoteName = pinnedName,
                )
            }
        } else {
            sessionPinnedAddress = candidate.address
            sessionPinnedName = pinnedName
            _uiState.update {
                it.copy(
                    pinnedAddress = candidate.address,
                    pinnedName = pinnedName,
                    showCandidatePicker = false,
                )
            }
        }

        reclassifyAllAndRefresh(nowMs())
    }

    /**
     * Clears any pinned Siri Remote address and persists the unpin on the active paired Apple TV.
     */
    fun unpinRemote() {
        val device = _uiState.value.activeDevice

        if (device != null) {
            val updatedDevice = device.copy(
                pinnedRemoteBleAddress = null,
                pinnedRemoteName = null,
            )
            _uiState.update {
                it.copy(
                    activeDevice = updatedDevice,
                    pinnedAddress = null,
                    pinnedName = null,
                )
            }
            viewModelScope.launch {
                pairedDeviceStore.updatePinnedRemote(
                    id = device.id,
                    bleAddress = null,
                    remoteName = null,
                )
            }
        } else {
            sessionPinnedAddress = null
            sessionPinnedName = null
            _uiState.update {
                it.copy(
                    pinnedAddress = null,
                    pinnedName = null,
                )
            }
        }

        reclassifyAllAndRefresh(nowMs())
    }

    /**
     * Controls visibility of the BLE candidate picker modal sheet.
     */
    fun setShowCandidatePicker(show: Boolean) {
        _uiState.update { it.copy(showCandidatePicker = show) }
    }

    /**
     * Called after runtime BLE permission results return so live scanning can resume immediately.
     */
    fun onPermissionsUpdated() {
        if (!isActive || _uiState.value.useDemoMode) return
        if (scanner.hasRequiredPermissions()) {
            restartActiveScanner()
        } else {
            _uiState.update {
                it.copy(scanState = BleScanState.PermissionRequired(scanner.requiredPermissions()))
            }
        }
    }

    /**
     * Returns the runtime permissions required by the real BLE scanner on this Android version.
     */
    fun requiredPermissions(): List<String> = scanner.requiredPermissions()

    override fun onCleared() {
        stop()
        super.onCleared()
    }

    private fun restartActiveScanner() {
        cancelSessionJobs()
        val currentScanner = activeScanner
        _uiState.update { it.copy(scanState = currentScanner.scanState.value) }

        scanStateJob = viewModelScope.launch {
            currentScanner.scanState.collect { state ->
                _uiState.update { it.copy(scanState = state) }
            }
        }

        scanJob = viewModelScope.launch {
            try {
                currentScanner.startScanning().collect { advertisement ->
                    onAdvertisementReceived(advertisement)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(scanState = BleScanState.Error(e.message ?: "Unable to start BLE scan."))
                }
            }
        }

        decayJob = viewModelScope.launch {
            while (isActive) {
                delay(DECAY_TICK_INTERVAL_MS)
                onDecayTick()
            }
        }
    }

    private fun cancelSessionJobs() {
        scanJob?.cancel()
        scanJob = null
        scanStateJob?.cancel()
        scanStateJob = null
        decayJob?.cancel()
        decayJob = null
    }

    private fun onAdvertisementReceived(ad: BleAdvertisement) {
        val key = normalizeAddress(ad.address)
        val pinnedAddress = _uiState.value.pinnedAddress
        val candidate = SiriRemoteBleMatcher.classify(ad, pinnedAddress) ?: return

        rawAdvertisementsByKey[key] = ad
        candidatesByKey[key] = candidate

        val now = maxOf(nowMs(), ad.timestampMs)
        pruneStaleCandidates(now)

        val ranked = SiriRemoteBleMatcher.rankCandidates(candidatesByKey.values)
        val nextLocked = selectLockedCandidate(ranked, pinnedAddress)
        val nextLockedKey = nextLocked?.let { normalizeAddress(it.address) }

        val updatedReading = when {
            nextLocked == null -> {
                if (lockedAddressKey != null) {
                    lockedAddressKey = null
                    proximityEngine.reset()
                }
                proximityEngine.evaluate(now)
            }

            nextLockedKey != lockedAddressKey -> {
                lockedAddressKey = nextLockedKey
                proximityEngine.reset()
                if (now - nextLocked.lastSeenMs <= RssiProximityEngine.STALE_TIMEOUT_MS) {
                    proximityEngine.recordSample(nextLocked.rssi, nextLocked.lastSeenMs)
                } else {
                    proximityEngine.evaluate(now)
                }
            }

            nextLockedKey == key -> {
                proximityEngine.recordSample(ad.rssi, ad.timestampMs)
            }

            else -> {
                proximityEngine.evaluate(now)
            }
        }

        _uiState.update {
            it.copy(
                candidates = ranked,
                lockedCandidate = nextLocked,
                proximity = updatedReading,
            )
        }
    }

    private fun onDecayTick() {
        val now = nowMs()
        val removedAny = pruneStaleCandidates(now)
        val pinnedAddress = _uiState.value.pinnedAddress
        val ranked = if (removedAny) {
            SiriRemoteBleMatcher.rankCandidates(candidatesByKey.values)
        } else {
            _uiState.value.candidates
        }
        val nextLocked = selectLockedCandidate(ranked, pinnedAddress)
        val nextLockedKey = nextLocked?.let { normalizeAddress(it.address) }

        val updatedReading = if (nextLockedKey != lockedAddressKey) {
            lockedAddressKey = nextLockedKey
            proximityEngine.reset()
            if (nextLocked != null && now - nextLocked.lastSeenMs <= RssiProximityEngine.STALE_TIMEOUT_MS) {
                proximityEngine.recordSample(nextLocked.rssi, nextLocked.lastSeenMs)
            } else {
                proximityEngine.evaluate(now)
            }
        } else {
            proximityEngine.evaluate(now)
        }

        _uiState.update {
            it.copy(
                candidates = ranked,
                lockedCandidate = nextLocked,
                proximity = updatedReading,
            )
        }
    }

    private fun reclassifyAllAndRefresh(now: Long) {
        val pinnedAddress = _uiState.value.pinnedAddress
        val updatedCandidates = LinkedHashMap<String, DetectedBleCandidate>()
        for ((key, ad) in rawAdvertisementsByKey) {
            val classified = SiriRemoteBleMatcher.classify(ad, pinnedAddress)
            if (classified != null) {
                updatedCandidates[key] = classified
            }
        }
        candidatesByKey.clear()
        candidatesByKey.putAll(updatedCandidates)
        pruneStaleCandidates(now)

        val ranked = SiriRemoteBleMatcher.rankCandidates(candidatesByKey.values)
        val nextLocked = selectLockedCandidate(ranked, pinnedAddress)
        val nextLockedKey = nextLocked?.let { normalizeAddress(it.address) }

        val updatedReading = if (nextLockedKey != lockedAddressKey) {
            lockedAddressKey = nextLockedKey
            proximityEngine.reset()
            if (nextLocked != null && now - nextLocked.lastSeenMs <= RssiProximityEngine.STALE_TIMEOUT_MS) {
                proximityEngine.recordSample(nextLocked.rssi, nextLocked.lastSeenMs)
            } else {
                proximityEngine.evaluate(now)
            }
        } else {
            proximityEngine.evaluate(now)
        }

        _uiState.update {
            it.copy(
                candidates = ranked,
                lockedCandidate = nextLocked,
                proximity = updatedReading,
            )
        }
    }

    private fun selectLockedCandidate(
        ranked: List<DetectedBleCandidate>,
        pinnedAddress: String?,
    ): DetectedBleCandidate? {
        if (!pinnedAddress.isNullOrBlank()) {
            return ranked.firstOrNull { it.isPinned || addressesEqual(it.address, pinnedAddress) }
        }
        return ranked.firstOrNull()
    }

    private fun pruneStaleCandidates(now: Long): Boolean {
        val pinnedAddress = _uiState.value.pinnedAddress
        var removed = false
        val iterator = candidatesByKey.entries.iterator()
        while (iterator.hasNext()) {
            val (key, candidate) = iterator.next()
            val isPinned = candidate.isPinned || addressesEqual(candidate.address, pinnedAddress)
            if (!isPinned && (now - candidate.lastSeenMs) > STALE_CANDIDATE_TIMEOUT_MS) {
                iterator.remove()
                rawAdvertisementsByKey.remove(key)
                removed = true
            }
        }
        return removed
    }

    private fun normalizeAddress(address: String): String =
        address.trim().lowercase(Locale.ROOT)

    private fun addressesEqual(first: String?, second: String?): Boolean {
        if (first.isNullOrBlank() || second.isNullOrBlank()) return false
        return normalizeAddress(first) == normalizeAddress(second)
    }

    companion object {
        const val STALE_CANDIDATE_TIMEOUT_MS = 15_000L
        const val DECAY_TICK_INTERVAL_MS = 1_000L
    }
}

private fun initialSearchingReading(): ProximityReading = ProximityReading(
    zone = ProximityZone.Searching,
    smoothedRssi = null,
    normalizedStrength = 0f,
    trend = ProximityTrend.Steady,
    hapticIntervalMs = null,
    lastSeenAgeMs = null,
    signalLabel = RssiProximityEngine.LABEL_SEARCHING,
)
