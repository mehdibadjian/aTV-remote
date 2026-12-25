package com.atvremote.core.findremote.ble

import com.atvremote.core.findremote.proximity.ProximityZone
import com.atvremote.core.findremote.proximity.RssiProximityEngine
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SimulatedFindRemoteScannerTest {

    @Test
    fun `emits High-confidence Siri Remote and background Apple candidates`() = runTest {
        var fakeTime = 1_000L
        val scanner = SimulatedFindRemoteScanner(
            stepDelayMs = 10L,
            nowMs = {
                fakeTime += 300L
                fakeTime
            },
        )

        assertTrue(scanner.requiredPermissions().isEmpty())
        assertTrue(scanner.hasRequiredPermissions())
        assertEquals(BleScanState.Idle, scanner.scanState.value)

        val emitted = scanner.startScanning().take(50).toList()

        assertEquals(BleScanState.Idle, scanner.scanState.value)

        val classified = emitted.mapNotNull { SiriRemoteBleMatcher.classify(it, pinnedAddress = null) }
        val byAddress = classified.groupBy { it.address }

        val demoRemote = byAddress[SimulatedFindRemoteScanner.DEMO_REMOTE_ADDRESS].orEmpty()
        assertTrue(demoRemote.isNotEmpty())
        assertTrue(demoRemote.all { it.confidence == RemoteConfidence.High })
        assertTrue(demoRemote.all { it.displayName == "Siri Remote (Demo)" })
        assertTrue(demoRemote.all { it.applePayloadType == "Find My" })

        val backgroundMedium = byAddress.values
            .flatten()
            .filter { it.address != SimulatedFindRemoteScanner.DEMO_REMOTE_ADDRESS && it.confidence == RemoteConfidence.Medium }
        val backgroundLow = byAddress.values
            .flatten()
            .filter { it.address != SimulatedFindRemoteScanner.DEMO_REMOTE_ADDRESS && it.confidence == RemoteConfidence.Low }

        assertTrue(backgroundMedium.isNotEmpty(), "Expected background Medium-confidence Apple devices")
        assertTrue(backgroundLow.isNotEmpty(), "Expected background Low-confidence Apple devices")
    }

    @Test
    fun `simulated remote signal sweeps across Far Near VeryClose and Here zones`() = runTest {
        var fakeTime = 0L
        val scanner = SimulatedFindRemoteScanner(
            stepDelayMs = 0L,
            nowMs = {
                fakeTime += 300L
                fakeTime
            },
        )
        val engine = RssiProximityEngine()

        val ads = scanner.startScanning()
            .take(60)
            .toList()
            .filter { it.address == SimulatedFindRemoteScanner.DEMO_REMOTE_ADDRESS }

        val visitedZones = ads.map { ad -> engine.recordSample(ad.rssi, ad.timestampMs).zone }.toSet()

        assertTrue(ProximityZone.Far in visitedZones, "Expected Far zone in $visitedZones")
        assertTrue(ProximityZone.Near in visitedZones, "Expected Near zone in $visitedZones")
        assertTrue(ProximityZone.VeryClose in visitedZones, "Expected VeryClose zone in $visitedZones")
        assertTrue(ProximityZone.Here in visitedZones, "Expected Here zone in $visitedZones")
    }

    @Test
    fun `stopScanning transitions state back to Idle and terminates flow`() = runTest {
        val scanner = SimulatedFindRemoteScanner(stepDelayMs = 1_000L)

        val collected = mutableListOf<BleAdvertisement>()
        scanner.startScanning().collect { ad ->
            collected.add(ad)
            assertEquals(BleScanState.Scanning, scanner.scanState.value)
            scanner.stopScanning()
        }

        assertEquals(1, collected.size)
        assertEquals(BleScanState.Idle, scanner.scanState.value)
    }
}
