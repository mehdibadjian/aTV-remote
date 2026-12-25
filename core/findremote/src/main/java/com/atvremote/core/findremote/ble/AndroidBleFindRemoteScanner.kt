package com.atvremote.core.findremote.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Android BLE scanner implementation using [BluetoothLeScanner] in low-latency aggressive mode
 * with runtime permission checks and Bluetooth adapter state monitoring.
 */
class AndroidBleFindRemoteScanner(
    context: Context,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : FindRemoteScanner {

    private val appContext = context.applicationContext
    private val _scanState = MutableStateFlow<BleScanState>(BleScanState.Idle)
    override val scanState: StateFlow<BleScanState> = _scanState.asStateFlow()

    private val sessionLock = Any()
    private var activeSession: ScanSession? = null

    override fun requiredPermissions(): List<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    override fun hasRequiredPermissions(): Boolean = missingPermissions().isEmpty()

    override fun startScanning(): Flow<BleAdvertisement> = callbackFlow {
        stopScanning()

        if (!appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            _scanState.value = BleScanState.UnsupportedHardware
            close()
            return@callbackFlow
        }

        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            _scanState.value = BleScanState.PermissionRequired(missing)
            close()
            return@callbackFlow
        }

        val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bluetoothManager?.adapter
        if (adapter == null) {
            _scanState.value = BleScanState.UnsupportedHardware
            close()
            return@callbackFlow
        }

        val session = ScanSession(producer = this)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                    BluetoothAdapter.STATE_OFF,
                    BluetoothAdapter.STATE_TURNING_OFF,
                    -> {
                        synchronized(sessionLock) {
                            if (activeSession !== session) return
                            stopLeScanLocked(session)
                            _scanState.value = BleScanState.BluetoothDisabled
                        }
                    }

                    BluetoothAdapter.STATE_ON -> {
                        synchronized(sessionLock) {
                            if (activeSession !== session) return
                            if (session.callback == null) {
                                startLeScanLocked(session, adapter)
                            }
                        }
                    }
                }
            }
        }

        synchronized(sessionLock) {
            activeSession = session
            session.receiver = receiver
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )

            if (!adapter.isEnabled) {
                _scanState.value = BleScanState.BluetoothDisabled
            } else {
                startLeScanLocked(session, adapter)
            }
        }

        awaitClose {
            synchronized(sessionLock) {
                if (activeSession === session) {
                    cleanupSessionLocked(session, resetToIdle = true)
                    activeSession = null
                }
            }
        }
    }

    override fun stopScanning() {
        val sessionToClose: ScanSession?
        synchronized(sessionLock) {
            sessionToClose = activeSession
            activeSession = null
            if (sessionToClose != null) {
                cleanupSessionLocked(sessionToClose, resetToIdle = true)
            } else if (_scanState.value == BleScanState.Scanning) {
                _scanState.value = BleScanState.Idle
            }
        }
        sessionToClose?.producer?.close()
    }

    private fun startLeScanLocked(session: ScanSession, adapter: BluetoothAdapter) {
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            _scanState.value = BleScanState.PermissionRequired(missing)
            return
        }

        startLeScanWithPermission(session, adapter)
    }

    @SuppressLint("MissingPermission")
    private fun startLeScanWithPermission(session: ScanSession, adapter: BluetoothAdapter) {
        val scanner = try {
            adapter.bluetoothLeScanner
        } catch (e: SecurityException) {
            _scanState.value = BleScanState.PermissionRequired(missingPermissions())
            return
        } catch (e: IllegalStateException) {
            _scanState.value = BleScanState.BluetoothDisabled
            return
        }

        if (scanner == null) {
            _scanState.value = if (!adapter.isEnabled) {
                BleScanState.BluetoothDisabled
            } else {
                BleScanState.Error("Bluetooth LE scanner is unavailable.")
            }
            return
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                result.toBleAdvertisement()?.let { session.producer.trySend(it) }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (result in results) {
                    result.toBleAdvertisement()?.let { session.producer.trySend(it) }
                }
            }

            override fun onScanFailed(errorCode: Int) {
                synchronized(sessionLock) {
                    if (activeSession !== session) return
                    session.callback = null
                    session.scanner = null
                    _scanState.value = BleScanState.Error(scanErrorMessage(errorCode))
                }
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .build()

        try {
            scanner.startScan(null, settings, callback)
            session.scanner = scanner
            session.callback = callback
            _scanState.value = BleScanState.Scanning
        } catch (e: SecurityException) {
            _scanState.value = BleScanState.PermissionRequired(missingPermissions())
        } catch (e: IllegalStateException) {
            _scanState.value = BleScanState.BluetoothDisabled
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopLeScanLocked(session: ScanSession) {
        val scanner = session.scanner
        val callback = session.callback
        session.scanner = null
        session.callback = null
        if (scanner != null && callback != null && hasRequiredPermissions()) {
            try {
                scanner.stopScan(callback)
            } catch (_: SecurityException) {
                // Permission may have been revoked while scanning.
            } catch (_: IllegalStateException) {
                // Adapter may already be turned off.
            }
        }
    }

    private fun cleanupSessionLocked(session: ScanSession, resetToIdle: Boolean) {
        stopLeScanLocked(session)
        session.receiver?.let { receiver ->
            session.receiver = null
            try {
                appContext.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // Receiver was already unregistered.
            }
        }
        if (resetToIdle) {
            _scanState.value = BleScanState.Idle
        }
    }

    private fun missingPermissions(): List<String> {
        return requiredPermissions().filter { permission ->
            ContextCompat.checkSelfPermission(appContext, permission) != PackageManager.PERMISSION_GRANTED
        }
    }

    private fun ScanResult.toBleAdvertisement(): BleAdvertisement? {
        val bleDevice = device ?: return null
        val address = bleDevice.address ?: return null
        val safeName = safeDeviceName(bleDevice.nameOrNull(), scanRecord?.deviceName)
        val serviceUuids = scanRecord?.serviceUuids
            ?.map { it.uuid.toString() }
            .orEmpty()
        val manufacturerData = buildMap<Int, ByteArray> {
            val sparse = scanRecord?.manufacturerSpecificData ?: return@buildMap
            for (i in 0 until sparse.size()) {
                val companyId = sparse.keyAt(i)
                val payload = sparse.valueAt(i) ?: continue
                put(companyId, payload.copyOf())
            }
        }

        return BleAdvertisement(
            address = address,
            name = safeName,
            rssi = rssi,
            serviceUuids = serviceUuids,
            manufacturerData = manufacturerData,
            timestampMs = nowMs(),
        )
    }

    @SuppressLint("MissingPermission")
    private fun android.bluetooth.BluetoothDevice.nameOrNull(): String? {
        val hasConnectPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
        if (!hasConnectPermission) return null

        return try {
            name
        } catch (_: SecurityException) {
            null
        }
    }

    private fun safeDeviceName(deviceName: String?, recordName: String?): String? {
        return deviceName?.takeIf { it.isNotBlank() }
            ?: recordName?.takeIf { it.isNotBlank() }
    }

    private fun scanErrorMessage(errorCode: Int): String = when (errorCode) {
        ScanCallback.SCAN_FAILED_ALREADY_STARTED -> "BLE scan is already running."
        ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "BLE scanner registration failed."
        ScanCallback.SCAN_FAILED_INTERNAL_ERROR -> "Internal Bluetooth LE scan error."
        ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED -> "Bluetooth LE scanning is unsupported on this device."
        else -> "BLE scan failed (code $errorCode)."
    }

    private class ScanSession(
        val producer: ProducerScope<BleAdvertisement>,
        var scanner: BluetoothLeScanner? = null,
        var callback: ScanCallback? = null,
        var receiver: BroadcastReceiver? = null,
    )
}
