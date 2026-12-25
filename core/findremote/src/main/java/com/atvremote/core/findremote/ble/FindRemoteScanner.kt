package com.atvremote.core.findremote.ble

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Current lifecycle and readiness state of a [FindRemoteScanner].
 */
sealed interface BleScanState {
    data object Idle : BleScanState
    data object Scanning : BleScanState
    data object BluetoothDisabled : BleScanState
    data class PermissionRequired(val missingPermissions: List<String>) : BleScanState
    data object UnsupportedHardware : BleScanState
    data class Error(val message: String) : BleScanState
}

/**
 * Contract for scanning nearby BLE advertisements to locate a Siri Remote.
 */
interface FindRemoteScanner {
    val scanState: StateFlow<BleScanState>
    fun requiredPermissions(): List<String>
    fun hasRequiredPermissions(): Boolean
    fun startScanning(): Flow<BleAdvertisement>
    fun stopScanning()
}
