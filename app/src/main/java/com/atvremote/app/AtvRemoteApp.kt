package com.atvremote.app

import android.app.Application
import com.atvremote.core.discovery.nsd.AndroidNsdAppleTvDiscovery
import com.atvremote.core.discovery.nsd.AppleTvDiscovery
import com.atvremote.core.discovery.storage.AndroidKeystorePairedDeviceStore
import com.atvremote.core.discovery.storage.PairedDeviceStore
import com.atvremote.core.findremote.ble.AndroidBleFindRemoteScanner
import com.atvremote.core.findremote.ble.FindRemoteScanner
import com.atvremote.core.findremote.ble.SimulatedFindRemoteScanner
import com.atvremote.core.protocol.companion.AppleTvRemoteController
import com.atvremote.core.protocol.companion.CompanionClient
import com.atvremote.core.protocol.companion.PairSetupClient

/**
 * Application container providing lazy app-wide dependencies for discovery, pairing,
 * Companion remote control, and BLE Find Remote scanning.
 */
class AtvRemoteApp : Application() {
    val pairedDeviceStore: PairedDeviceStore by lazy {
        AndroidKeystorePairedDeviceStore(this)
    }

    val discovery: AppleTvDiscovery by lazy {
        AndroidNsdAppleTvDiscovery(this)
    }

    val bleScanner: FindRemoteScanner by lazy {
        AndroidBleFindRemoteScanner(this)
    }

    val demoBleScanner: FindRemoteScanner by lazy {
        SimulatedFindRemoteScanner()
    }

    val pairSetupClient: PairSetupClient by lazy {
        PairSetupClient()
    }

    val companionClientFactory: () -> AppleTvRemoteController = {
        CompanionClient()
    }
}
