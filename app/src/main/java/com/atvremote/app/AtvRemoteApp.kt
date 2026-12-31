package com.atvremote.app

import android.app.Application
import com.atvremote.app.airplay.AndroidDeviceGalleryRepository
import com.atvremote.app.airplay.AndroidLanAddressResolver
import com.atvremote.app.airplay.AndroidLocalMediaBridge
import com.atvremote.app.airplay.DeviceGalleryRepository
import com.atvremote.app.airplay.LanAddressResolver
import com.atvremote.app.airplay.LocalMediaBridge
import com.atvremote.core.airplay.AirPlayClient
import com.atvremote.core.airplay.AirPlayController
import com.atvremote.core.discovery.nsd.AirPlayDiscovery
import com.atvremote.core.discovery.nsd.AndroidNsdAirPlayDiscovery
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
 * Companion remote control, AirPlay casting, and BLE Find Remote scanning.
 */
class AtvRemoteApp : Application() {
    val pairedDeviceStore: PairedDeviceStore by lazy {
        AndroidKeystorePairedDeviceStore(this)
    }

    val discovery: AppleTvDiscovery by lazy {
        AndroidNsdAppleTvDiscovery(this)
    }

    val airPlayDiscovery: AirPlayDiscovery by lazy {
        AndroidNsdAirPlayDiscovery(this)
    }

    val localMediaBridge: LocalMediaBridge by lazy {
        AndroidLocalMediaBridge(this)
    }

    val galleryRepository: DeviceGalleryRepository by lazy {
        AndroidDeviceGalleryRepository(this)
    }

    val lanAddressResolver: LanAddressResolver by lazy {
        AndroidLanAddressResolver(this)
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

    val airPlayControllerFactory: () -> AirPlayController = {
        AirPlayClient()
    }
}
