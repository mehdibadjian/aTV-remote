package com.atvremote.core.findremote.ble

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Deterministic demo/testing [FindRemoteScanner] that emits a cycling Siri Remote BLE signal
 * (Far -> Near -> Very Close -> Here -> Near) along with lower-confidence Apple background devices.
 */
class SimulatedFindRemoteScanner(
    private val stepDelayMs: Long = DEFAULT_STEP_DELAY_MS,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : FindRemoteScanner {

    private val _scanState = MutableStateFlow<BleScanState>(BleScanState.Idle)
    override val scanState: StateFlow<BleScanState> = _scanState.asStateFlow()

    private val sessionLock = Any()
    private var activeSession: SimulatedSession? = null

    override fun requiredPermissions(): List<String> = emptyList()

    override fun hasRequiredPermissions(): Boolean = true

    override fun startScanning(): Flow<BleAdvertisement> = callbackFlow {
        stopScanning()

        val session = SimulatedSession(producer = this)
        val emitterJob = launch(start = CoroutineStart.LAZY) {
            var step = 0
            while (isActive) {
                val timestamp = nowMs()
                val baseRssi = RSSI_CYCLE[step % RSSI_CYCLE.size]
                val noise = NOISE_PATTERN[step % NOISE_PATTERN.size]
                val targetRssi = (baseRssi + noise).coerceIn(MIN_SIMULATED_RSSI, MAX_SIMULATED_RSSI)

                send(
                    BleAdvertisement(
                        address = DEMO_REMOTE_ADDRESS,
                        name = DEMO_REMOTE_NAME,
                        rssi = targetRssi,
                        serviceUuids = listOf(SiriRemoteBleMatcher.HID_SERVICE_UUID_FULL),
                        manufacturerData = mapOf(
                            SiriRemoteBleMatcher.APPLE_COMPANY_ID to FIND_MY_PAYLOAD.copyOf(),
                        ),
                        timestampMs = timestamp,
                    ),
                )

                // Periodically emit lower-confidence Apple devices so the candidate picker is populated.
                if (step > 0 && step % BACKGROUND_EMIT_INTERVAL_STEPS == 0) {
                    val bgIndex = ((step / BACKGROUND_EMIT_INTERVAL_STEPS) - 1) % BACKGROUND_DEVICES.size
                    val bgDevice = BACKGROUND_DEVICES[bgIndex]
                    val bgNoise = NOISE_PATTERN[(step + bgIndex) % NOISE_PATTERN.size]
                    send(
                        BleAdvertisement(
                            address = bgDevice.address,
                            name = bgDevice.name,
                            rssi = bgDevice.baseRssi + bgNoise,
                            serviceUuids = emptyList(),
                            manufacturerData = mapOf(
                                SiriRemoteBleMatcher.APPLE_COMPANY_ID to bgDevice.applePayload.copyOf(),
                            ),
                            timestampMs = timestamp,
                        ),
                    )
                }

                step += 1
                if (stepDelayMs > 0L) {
                    delay(stepDelayMs)
                }
            }
        }

        synchronized(sessionLock) {
            activeSession = session
            session.job = emitterJob
            _scanState.value = BleScanState.Scanning
        }
        emitterJob.start()

        awaitClose {
            synchronized(sessionLock) {
                if (activeSession === session) {
                    session.job?.cancel()
                    session.job = null
                    activeSession = null
                    _scanState.value = BleScanState.Idle
                }
            }
        }
    }

    override fun stopScanning() {
        val sessionToStop: SimulatedSession?
        synchronized(sessionLock) {
            sessionToStop = activeSession
            activeSession = null
            sessionToStop?.job?.cancel()
            sessionToStop?.job = null
            _scanState.value = BleScanState.Idle
        }
        sessionToStop?.producer?.close()
    }

    private class SimulatedSession(
        val producer: ProducerScope<BleAdvertisement>,
        var job: Job? = null,
    )

    private data class BackgroundDevice(
        val address: String,
        val name: String?,
        val baseRssi: Int,
        val applePayload: ByteArray,
    )

    companion object {
        const val DEFAULT_STEP_DELAY_MS = 300L
        const val DEMO_REMOTE_ADDRESS = "AA:BB:CC:DD:EE:01"
        const val DEMO_REMOTE_NAME = "Siri Remote (Demo)"

        private const val MIN_SIMULATED_RSSI = -90
        private const val MAX_SIMULATED_RSSI = -39
        private const val BACKGROUND_EMIT_INTERVAL_STEPS = 3

        // Apple Continuity Find My (0x12) TLV with 2-byte payload.
        private val FIND_MY_PAYLOAD = byteArrayOf(0x12, 0x02, 0x00, 0x01)

        // Smooth cycle: Far (-82) -> Near (-64) -> Very Close (-51) -> Here (-41) -> Near (-65).
        private val RSSI_CYCLE = listOf(
            // Far -> Near
            -82, -80, -77, -75, -73, -70, -67, -64,
            // Near -> Very Close
            -62, -60, -58, -56, -54, -52, -51,
            // Very Close -> Here
            -49, -47, -45, -43, -41, -41, -41, -42,
            // Here -> Near
            -44, -47, -50, -53, -57, -61, -65,
            // Near -> Far
            -68, -71, -74, -77, -80,
        )

        private val NOISE_PATTERN = listOf(0, 1, -1, 2, -2, 1, 0, -1)

        private val BACKGROUND_DEVICES = listOf(
            BackgroundDevice(
                address = "AA:BB:CC:DD:EE:02",
                name = null,
                baseRssi = -74,
                applePayload = byteArrayOf(0x10, 0x03, 0x01, 0x02, 0x03), // Nearby Info (Medium)
            ),
            BackgroundDevice(
                address = "AA:BB:CC:DD:EE:03",
                name = null,
                baseRssi = -79,
                applePayload = byteArrayOf(0x0F, 0x02, 0x05, 0x01), // Nearby Action (Medium)
            ),
            BackgroundDevice(
                address = "AA:BB:CC:DD:EE:04",
                name = null,
                baseRssi = -85,
                applePayload = byteArrayOf(0x07, 0x02, 0x01, 0x09), // Proximity Pairing (Low)
            ),
        )
    }
}
