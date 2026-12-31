package com.atvremote.app.viewmodel

import com.atvremote.app.airplay.DeviceGalleryRepository
import com.atvremote.app.airplay.GalleryMediaFilter
import com.atvremote.app.airplay.GalleryMediaItem
import com.atvremote.app.airplay.GalleryPermissionState
import com.atvremote.app.airplay.LanAddressResolver
import com.atvremote.app.airplay.LocalMediaBridge
import com.atvremote.app.airplay.SlideshowInterval
import com.atvremote.app.demo.DemoAirPlayController
import com.atvremote.core.airplay.AirPlayConnectionState
import com.atvremote.core.airplay.AirPlayController
import com.atvremote.core.airplay.AirPlayException
import com.atvremote.core.airplay.AirPlayMediaKind
import com.atvremote.core.airplay.AirPlayPhotoTransition
import com.atvremote.core.airplay.AirPlayPinSession
import com.atvremote.core.airplay.AirPlayPlaybackInfo
import com.atvremote.core.airplay.AirPlayProbeResult
import com.atvremote.core.airplay.AirPlayServerInfo
import com.atvremote.core.airplay.ByteArrayMediaSource
import com.atvremote.core.airplay.LocalMediaHttpServer
import com.atvremote.core.airplay.MediaContentSource
import com.atvremote.core.discovery.model.DiscoveredAppleTv
import com.atvremote.core.discovery.model.PairedAppleTv
import com.atvremote.core.discovery.nsd.AirPlayDiscovery
import com.atvremote.core.discovery.nsd.AppleTvDiscovery
import com.atvremote.core.discovery.nsd.DiscoveredAirPlayDevice
import com.atvremote.core.discovery.storage.InMemoryPairedDeviceStore
import com.atvremote.core.protocol.companion.HapCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AirPlayViewModelTest {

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
    fun selectDiscoveredReceiver_connectsAndCastsVideoWithPlaybackControls() = runTest(testDispatcher) {
        val store = InMemoryPairedDeviceStore()
        val discovery = FakeAirPlayDiscovery()
        val controller = FakeAirPlayController()
        val vm = AirPlayViewModel(
            airPlayDiscovery = discovery,
            pairedDeviceStore = store,
            localMediaBridge = FakeLocalMediaBridge(),
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
        )

        val receiver = sampleDiscoveredAirPlay(
            id = "aabbccddeeff",
            name = "Living Room Apple TV",
            host = "192.168.1.25",
        )
        vm.openReceiverPicker()
        discovery.emit(listOf(receiver))
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.discoveredReceivers.size)

        vm.selectReceiver(receiver)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isConnected)
        assertFalse(vm.uiState.value.showReceiverPicker)
        assertEquals("Living Room Apple TV", vm.uiState.value.selectedTarget?.name)

        val streamUrl = "https://example.com/videos/trailer.mp4"
        vm.castVideoUrl(url = streamUrl, title = "Movie Trailer")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isActivelyCasting)
        assertEquals("Movie Trailer", vm.uiState.value.nowCastingTitle)
        assertEquals(AirPlayMediaKind.Video, vm.uiState.value.nowCastingKind)
        assertEquals(listOf(streamUrl), controller.playedUrls)
        assertTrue(vm.uiState.value.playbackInfo.isPlaying)

        // Pause and resume
        vm.togglePlayPause()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.playbackInfo.isPlaying)

        vm.togglePlayPause()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.playbackInfo.isPlaying)

        // Scrub and skip
        vm.scrubTo(42.0)
        advanceUntilIdle()
        assertEquals(42.0, vm.uiState.value.playbackInfo.positionSeconds, 0.001)

        vm.skipBy(15.0)
        advanceUntilIdle()
        assertEquals(57.0, vm.uiState.value.playbackInfo.positionSeconds, 0.001)

        // Stop
        vm.stopCasting()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isActivelyCasting)
        assertNull(vm.uiState.value.nowCastingTitle)
        assertEquals(1, controller.stopCalls)
    }

    @Test
    fun pinRequiredReceiver_handlesWrongPinRetryAndCompletesPendingCast() = runTest(testDispatcher) {
        val paired = samplePaired(
            id = "aabbccddeeff",
            name = "Bedroom Apple TV",
            host = "192.168.1.30",
        )
        val store = InMemoryPairedDeviceStore(initial = listOf(paired))
        val discovery = FakeAirPlayDiscovery()
        val expectedCreds = sampleCredentials("airplay-paired")

        var pinAttempt = 0
        var hasValidCreds = false
        val controller = FakeAirPlayController(
            onConnect = { _, _, credentials ->
                if (credentials == expectedCreds) {
                    hasValidCreds = true
                    AirPlayServerInfo(deviceId = "AA:BB:CC:DD:EE:FF", name = "Bedroom Apple TV")
                } else {
                    throw AirPlayException.PinRequired("PIN required")
                }
            },
            onBeginPinPairing = {
                pinAttempt++
                if (pinAttempt == 1) {
                    FakeAirPlayPinSession { throw AirPlayException.InvalidPin("Wrong PIN") }
                } else {
                    FakeAirPlayPinSession { expectedCreds }
                }
            },
        )

        val vm = AirPlayViewModel(
            airPlayDiscovery = discovery,
            pairedDeviceStore = store,
            localMediaBridge = FakeLocalMediaBridge(),
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
        )

        vm.syncActivePairedDevice(paired, isRemoteDemoMode = false)
        advanceUntilIdle()
        assertEquals("aabbccddeeff", vm.uiState.value.pairedDeviceId)

        // Trigger cast while disconnected -> connects -> PinRequired -> opens PIN sheet
        val pendingUrl = "https://example.com/live/stream.m3u8"
        vm.castVideoUrl(url = pendingUrl, title = "Live Stream")
        advanceUntilIdle()

        val initialPinState = vm.uiState.value.pinPairingState
        assertTrue(initialPinState.isActive)
        assertFalse(initialPinState.isStarting)

        // Wrong PIN increments shakeTrigger and marks needsRetrySession
        "0000".forEach { vm.onPinDigit(it) }
        advanceUntilIdle()

        val wrongPinState = vm.uiState.value.pinPairingState
        assertTrue(wrongPinState.isActive)
        assertEquals("", wrongPinState.pin)
        assertEquals(1, wrongPinState.shakeTrigger)
        assertTrue(wrongPinState.needsRetrySession)
        assertNotNull(wrongPinState.errorMessage)
        assertNull(store.pairedDevices.value.first().airplayCredentials)

        // Retry PIN session and enter valid PIN
        vm.retryPinPairing()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.pinPairingState.needsRetrySession)

        "4927".forEach { vm.onPinDigit(it) }
        advanceUntilIdle()

        assertTrue(hasValidCreds)
        assertFalse(vm.uiState.value.pinPairingState.isActive)
        assertTrue(vm.uiState.value.isConnected)

        val updatedPaired = store.pairedDevices.value.first()
        assertEquals(7000, updatedPaired.airplayPort)
        assertEquals(expectedCreds, updatedPaired.airplayCredentials)

        // Pending cast executed automatically after PIN pairing
        assertEquals(listOf(pendingUrl), controller.playedUrls)
        assertEquals("Live Stream", vm.uiState.value.nowCastingTitle)
    }

    @Test
    fun localMediaCasting_startsHttpServerServesBytesAndCleansUpOnStop() = runTest(testDispatcher) {
        val store = InMemoryPairedDeviceStore()
        val controller = FakeAirPlayController()
        val payload = "FAKE_MP4_STREAM_PAYLOAD".toByteArray(Charsets.UTF_8)
        val bridge = FakeLocalMediaBridge(
            mediaSource = ByteArrayMediaSource(
                displayName = "holiday_clip.mp4",
                mimeType = "video/mp4",
                bytes = payload,
            ),
        )
        var createdServer: LocalMediaHttpServer? = null
        val vm = AirPlayViewModel(
            airPlayDiscovery = FakeAirPlayDiscovery(),
            pairedDeviceStore = store,
            localMediaBridge = bridge,
            lanAddressResolver = FakeLanAddressResolver("192.168.1.77"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
            mediaServerFactory = {
                LocalMediaHttpServer(bindAddress = "127.0.0.1", port = 0).also {
                    createdServer = it
                }
            },
        )

        try {
            vm.selectReceiver(sampleDiscoveredAirPlay("tv-local", "Den TV", "192.168.1.40"))
            advanceUntilIdle()

            vm.onLocalMediaPicked("content://media/external/video/42", "holiday_clip.mp4", "video/mp4")
            vm.castSelectedLocalMedia()
            awaitCondition { controller.playedUrls.isNotEmpty() && !vm.uiState.value.isCastingBusy }

            val castUrl = controller.playedUrls.single()
            assertTrue(
                Regex("^http://192\\.168\\.1\\.77:\\d+/media/[0-9a-f]+/holiday_clip\\.mp4$").matches(castUrl),
                "Unexpected local stream URL: $castUrl",
            )
            assertEquals("holiday_clip.mp4", vm.uiState.value.nowCastingTitle)

            // Verify real HTTP server serves the registered content on loopback port
            val parsedUri = URI(castUrl)
            val localUrl = URI("http", null, "127.0.0.1", parsedUri.port, parsedUri.rawPath, null, null).toURL()
            val conn = (localUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 2_000
                readTimeout = 2_000
            }
            val servedBytes = try {
                assertEquals(200, conn.responseCode)
                conn.inputStream.use { it.readBytes() }
            } finally {
                conn.disconnect()
            }
            assertEquals(payload.toList(), servedBytes.toList())

            // Stop casting closes the HTTP server and cleans up
            vm.stopCasting()
            awaitCondition { controller.stopCalls == 1 }
            // Give Dispatchers.IO a moment if stop() returned before server.close()
            awaitCondition {
                try {
                    val probe = (localUrl.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 500
                        readTimeout = 500
                    }
                    probe.responseCode
                    probe.disconnect()
                    false
                } catch (_: IOException) {
                    true
                }
            }

            assertFailsWith<IOException> {
                val closedProbe = (localUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 500
                    readTimeout = 500
                }
                closedProbe.responseCode
            }
        } finally {
            createdServer?.close()
        }
    }

    @Test
    fun multiPhotoQueue_castsPhotosNavigatesNextPreviousAndUpdatesTransition() = runTest(testDispatcher) {
        val controller = FakeAirPlayController()
        val bridge = FakeLocalMediaBridge()
        val vm = AirPlayViewModel(
            airPlayDiscovery = FakeAirPlayDiscovery(),
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            localMediaBridge = bridge,
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
        )

        vm.selectReceiver(sampleDiscoveredAirPlay("tv-photo", "Gallery TV", "192.168.1.45"))
        advanceUntilIdle()

        val photos = listOf(
            PhotoSlideItem("content://photos/1", "Sunset.jpg"),
            PhotoSlideItem("content://photos/2", "Mountains.jpg"),
            PhotoSlideItem("content://photos/3", "Beach.jpg"),
        )
        vm.onPhotosPicked(photos)
        vm.setPhotoTransition(AirPlayPhotoTransition.SlideLeft)
        vm.castPhotoAt(0)
        advanceUntilIdle()

        assertEquals(0, vm.uiState.value.currentPhotoIndex)
        assertEquals("Sunset.jpg", vm.uiState.value.nowCastingTitle)
        assertEquals(AirPlayMediaKind.Photo, vm.uiState.value.nowCastingKind)
        assertEquals(1, controller.castedPhotos.size)
        assertEquals(AirPlayPhotoTransition.SlideLeft, controller.castedPhotos[0].transition)

        vm.nextPhoto()
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.currentPhotoIndex)
        assertEquals("Mountains.jpg", vm.uiState.value.nowCastingTitle)
        assertEquals(2, controller.castedPhotos.size)

        vm.previousPhoto()
        advanceUntilIdle()
        assertEquals(0, vm.uiState.value.currentPhotoIndex)
        assertEquals("Sunset.jpg", vm.uiState.value.nowCastingTitle)
        assertEquals(3, controller.castedPhotos.size)
        // Re-casting photo 0 preserves its assetKey
        assertEquals(controller.castedPhotos[0].assetKey, controller.castedPhotos[2].assetKey)
    }

    @Test
    fun demoMode_activatesAndCastsWithoutModifyingPairedDeviceStore() = runTest(testDispatcher) {
        val initialPaired = samplePaired("existing-1", "Home TV", "192.168.1.10")
        val store = InMemoryPairedDeviceStore(initial = listOf(initialPaired))
        val vm = AirPlayViewModel(
            airPlayDiscovery = FakeAirPlayDiscovery(),
            pairedDeviceStore = store,
            localMediaBridge = FakeLocalMediaBridge(),
            lanAddressResolver = FakeLanAddressResolver(null),
            controllerFactory = { FakeAirPlayController() },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
        )

        vm.activateDemoMode()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isDemoMode)
        assertTrue(vm.uiState.value.isConnected)
        assertEquals(DemoAirPlayController.DEMO_DEVICE_NAME, vm.uiState.value.selectedTarget?.name)

        vm.castSampleStream(DEFAULT_SAMPLE_STREAMS.first())
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isActivelyCasting)
        assertEquals(DEFAULT_SAMPLE_STREAMS.first().title, vm.uiState.value.nowCastingTitle)
        assertEquals(180.0, vm.uiState.value.playbackInfo.durationSeconds, 0.001)
        assertTrue(vm.uiState.value.playbackInfo.isPlaying)

        vm.togglePlayPause()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.playbackInfo.isPlaying)

        // Paired device store remains untouched
        assertEquals(listOf(initialPaired), store.pairedDevices.value)
    }

    @Test
    fun shareIntents_switchTabsPopulateAndCastCleanly() = runTest(testDispatcher) {
        val controller = FakeAirPlayController()
        val vm = AirPlayViewModel(
            airPlayDiscovery = FakeAirPlayDiscovery(),
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            localMediaBridge = FakeLocalMediaBridge(),
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
        )

        vm.selectReceiver(sampleDiscoveredAirPlay("tv-share", "Office TV", "192.168.1.55"))
        advanceUntilIdle()

        // Share URL -> switches to VideoUrl, populates urlInput, casts
        vm.selectTab(AirPlayTab.Gallery)
        val sharedUrl = "https://cdn.example.com/clip.m3u8"
        vm.handleSharedUrl(sharedUrl)
        advanceUntilIdle()

        assertEquals(AirPlayTab.VideoUrl, vm.uiState.value.activeTab)
        assertEquals(sharedUrl, vm.uiState.value.urlInput)
        assertEquals(listOf(sharedUrl), controller.playedUrls)

        // Share photo -> switches to Gallery, populates queue, casts photo
        vm.handleSharedMedia("content://share/photo1", "SharedPhoto.jpg", "image/jpeg")
        advanceUntilIdle()

        assertEquals(AirPlayTab.Gallery, vm.uiState.value.activeTab)
        assertEquals(1, vm.uiState.value.photoQueue.size)
        assertEquals(0, vm.uiState.value.currentPhotoIndex)
        assertEquals("SharedPhoto.jpg", vm.uiState.value.nowCastingTitle)
        assertEquals(1, controller.castedPhotos.size)

        // Share audio -> switches to LocalMedia, populates selection, casts via HTTP server
        vm.handleSharedMedia("content://share/audio1", "Track.mp3", "audio/mpeg")
        awaitCondition { controller.playedUrls.size == 2 && !vm.uiState.value.isCastingBusy }

        assertEquals(AirPlayTab.LocalMedia, vm.uiState.value.activeTab)
        assertEquals("Track.mp3", vm.uiState.value.selectedLocalMedia?.displayName)
        assertEquals(AirPlayMediaKind.Audio, vm.uiState.value.selectedLocalMedia?.kind)
        assertEquals("Track.mp3", vm.uiState.value.nowCastingTitle)

        // Share video -> switches to Gallery, populates 1-item queue, casts via HTTP server
        vm.handleSharedMedia("content://share/video1", "Clip.mp4", "video/mp4")
        awaitCondition { controller.playedUrls.size == 3 && !vm.uiState.value.isCastingBusy }

        assertEquals(AirPlayTab.Gallery, vm.uiState.value.activeTab)
        assertEquals(1, vm.uiState.value.castQueue.size)
        assertEquals(AirPlayMediaKind.Video, vm.uiState.value.nowCastingKind)
        assertEquals("Clip.mp4", vm.uiState.value.nowCastingTitle)

        vm.stopCasting()
        awaitCondition { controller.stopCalls == 1 }
    }

    @Test
    fun pairedDevicesAppearInUiStateAndSelectPairedDeviceConnectsWithoutMdns() = runTest(testDispatcher) {
        val paired = samplePaired(
            id = "aabbccddeeff",
            name = "Living Room Apple TV",
            host = "192.168.1.25",
        )
        val store = InMemoryPairedDeviceStore(initial = listOf(paired))
        val discovery = FakeAirPlayDiscovery() // emits nothing
        var connectedHost: String? = null
        var connectedPort: Int? = null
        val controller = FakeAirPlayController(
            onConnect = { host, port, _ ->
                connectedHost = host
                connectedPort = port
                AirPlayServerInfo(deviceId = "AA:BB:CC:DD:EE:FF", name = "Living Room Apple TV")
            },
        )
        val vm = AirPlayViewModel(
            airPlayDiscovery = discovery,
            pairedDeviceStore = store,
            localMediaBridge = FakeLocalMediaBridge(),
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
        )

        advanceUntilIdle()
        assertEquals(listOf(paired), vm.uiState.value.pairedDevices)
        assertTrue(vm.uiState.value.discoveredReceivers.isEmpty())

        vm.selectPairedDevice(paired)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isConnected)
        assertEquals("192.168.1.25", connectedHost)
        assertEquals(7000, connectedPort)
        assertEquals(paired.id, vm.uiState.value.pairedDeviceId)
        assertFalse(vm.uiState.value.showReceiverPicker)

        vm.onPhotosPicked(listOf(PhotoSlideItem("content://photos/1", "Family.jpg")))
        vm.castPhotoAt(0)
        advanceUntilIdle()
        assertEquals(1, controller.castedPhotos.size)
        assertEquals("Family.jpg", vm.uiState.value.nowCastingTitle)
    }

    @Test
    fun openReceiverPickerDoesNotWipeAlreadyDiscoveredReceivers() = runTest(testDispatcher) {
        val discovery = FakeAirPlayDiscovery()
        val vm = AirPlayViewModel(
            airPlayDiscovery = discovery,
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            localMediaBridge = FakeLocalMediaBridge(),
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { FakeAirPlayController() },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
        )

        val receiver = sampleDiscoveredAirPlay("tv-1", "Living Room TV", "192.168.1.20")
        vm.startDiscovery()
        discovery.emit(listOf(receiver))
        advanceUntilIdle()
        assertEquals(listOf(receiver), vm.uiState.value.discoveredReceivers)
        assertEquals(1, discovery.collectCount)

        vm.openReceiverPicker()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.showReceiverPicker)
        assertEquals(listOf(receiver), vm.uiState.value.discoveredReceivers)
        assertEquals(1, discovery.collectCount)

        vm.dismissReceiverPicker()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.showReceiverPicker)
        assertEquals(listOf(receiver), vm.uiState.value.discoveredReceivers)
        assertTrue(vm.uiState.value.isScanning)
    }

    @Test
    fun companionDiscoveryAndDirectProbeAddReceiversWhenAirPlayMdnsIsEmpty() = runTest(testDispatcher) {
        val airPlayDiscovery = FakeAirPlayDiscovery() // stays empty
        val companionDiscovery = FakeCompanionDiscovery()
        val probedHosts = mutableListOf<Pair<String, Int>>()
        val vm = AirPlayViewModel(
            airPlayDiscovery = airPlayDiscovery,
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            localMediaBridge = FakeLocalMediaBridge(),
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { FakeAirPlayController() },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
            companionDiscovery = companionDiscovery,
            airPlayProber = { host, port ->
                probedHosts += host to port
                AirPlayProbeResult(
                    host = host,
                    port = port,
                    serverInfo = AirPlayServerInfo(
                        deviceId = "11:22:33:44:55:66",
                        model = "AppleTV14,1",
                        name = "Den Apple TV",
                        features = 0x3C155FDE5A7FDFD5L,
                    ),
                    requiresAuth = false,
                )
            },
        )

        vm.startDiscovery()
        companionDiscovery.emit(
            listOf(
                DiscoveredAppleTv(
                    id = "112233445566",
                    name = "Den Apple TV",
                    host = "192.168.1.88",
                    port = 49153,
                    model = "AppleTV14,1",
                    rapportVersion = "420.1",
                    bluetoothAddress = null,
                    macAddress = "11:22:33:44:55:66",
                    isAppleTvModel = true,
                ),
            ),
        )
        advanceUntilIdle()

        assertEquals(listOf("192.168.1.88" to 7000), probedHosts)
        assertEquals(1, vm.uiState.value.discoveredReceivers.size)
        val discovered = vm.uiState.value.discoveredReceivers.single()
        assertEquals("Den Apple TV", discovered.name)
        assertEquals("192.168.1.88", discovered.host)
        assertEquals(7000, discovered.port)
        assertTrue(discovered.supportsPhoto)
        assertTrue(discovered.supportsVideo)
    }

    @Test
    fun castPhotoAutoReconnectsOnceOnStaleConnectionFailure() = runTest(testDispatcher) {
        var connectCalls = 0
        var photoAttempt = 0
        val controller = FakeAirPlayController(
            onConnect = { _, _, _ ->
                connectCalls++
                AirPlayServerInfo(deviceId = "AA:BB:CC:DD:EE:FF", name = "Living Room TV")
            },
            onCastPhoto = {
                photoAttempt++
                if (photoAttempt == 1) {
                    throw AirPlayException.ConnectionFailed("Broken pipe")
                }
            },
        )
        val vm = AirPlayViewModel(
            airPlayDiscovery = FakeAirPlayDiscovery(),
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            localMediaBridge = FakeLocalMediaBridge(),
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
        )

        vm.selectReceiver(sampleDiscoveredAirPlay("tv-stale", "Living Room TV", "192.168.1.45"))
        advanceUntilIdle()
        assertEquals(1, connectCalls)

        vm.onPhotosPicked(listOf(PhotoSlideItem("content://photos/9", "Sunset.jpg")))
        vm.castPhotoAt(0)
        advanceUntilIdle()

        assertEquals(2, connectCalls)
        assertEquals(2, photoAttempt)
        assertEquals(1, controller.castedPhotos.size)
        assertEquals("Sunset.jpg", vm.uiState.value.nowCastingTitle)
        assertNull(vm.uiState.value.errorMessage)
        assertFalse(vm.uiState.value.isCastingBusy)
    }

    @Test
    fun castPhoto_fallsBackToStillVideoMp4OnHttp501AndSkipsPutPhotoOnNextPhoto() = runTest(testDispatcher) {
        val store = InMemoryPairedDeviceStore()
        val discovery = FakeAirPlayDiscovery()
        val bridge = FakeLocalMediaBridge()
        var photoCalls = 0
        val controller = FakeAirPlayController(
            onConnect = { _, _, _ ->
                // features == 0L so ViewModel tries PUT /photo first.
                AirPlayServerInfo(deviceId = "AA:BB:CC:DD:EE:FF", name = "Living Room", features = 0L)
            },
            onCastPhoto = {
                photoCalls++
                throw AirPlayException.HttpError(501, "PUT /photo failed with HTTP 501 Not Implemented")
            },
        )
        var createdServer: LocalMediaHttpServer? = null
        val vm = AirPlayViewModel(
            airPlayDiscovery = discovery,
            pairedDeviceStore = store,
            localMediaBridge = bridge,
            lanAddressResolver = FakeLanAddressResolver("192.168.101.38"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
            mediaServerFactory = {
                LocalMediaHttpServer(bindAddress = "127.0.0.1", port = 0).also {
                    createdServer = it
                }
            },
        )

        try {
            vm.selectReceiver(sampleDiscoveredAirPlay("aabbccddeeff", "Living Room", "192.168.101.10"))
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isConnected)

            vm.onPhotosPicked(
                listOf(
                    PhotoSlideItem("content://photos/1", "One.jpg"),
                    PhotoSlideItem("content://photos/2", "Two.jpg"),
                ),
            )
            vm.castPhotoAt(0)
            awaitCondition { controller.playedUrls.size == 1 && !vm.uiState.value.isCastingBusy }

            assertEquals(1, photoCalls)
            assertEquals(1, bridge.stillVideoCalls.size)
            assertEquals("One.jpg", bridge.stillVideoCalls.first().second)
            assertEquals(1, controller.playedUrls.size)
            assertTrue(controller.playedUrls[0].startsWith("http://192.168.101.38:"))
            assertTrue(controller.playedUrls[0].endsWith("/One.mp4"))
            assertEquals(AirPlayMediaKind.Photo, vm.uiState.value.nowCastingKind)
            assertEquals("One.jpg", vm.uiState.value.nowCastingTitle)
            assertNull(vm.uiState.value.errorMessage)
            assertFalse(vm.uiState.value.isCastingBusy)

            // Next photo should go straight to still-frame MP4 without calling PUT /photo again.
            vm.nextPhoto()
            awaitCondition { controller.playedUrls.size == 2 && !vm.uiState.value.isCastingBusy }

            assertEquals(1, photoCalls)
            assertEquals(2, bridge.stillVideoCalls.size)
            assertEquals(2, controller.playedUrls.size)
            assertTrue(controller.playedUrls[1].endsWith("/Two.mp4"))
            assertEquals(AirPlayMediaKind.Photo, vm.uiState.value.nowCastingKind)
            assertEquals("Two.jpg", vm.uiState.value.nowCastingTitle)
            assertNull(vm.uiState.value.errorMessage)

            vm.disconnect()
            awaitCondition { controller.connectionState.value == AirPlayConnectionState.Disconnected }
        } finally {
            createdServer?.close()
        }
    }

    @Test
    fun castPhoto_skipsPutPhotoWhenServerInfoReportsNoPhotoSupport() = runTest(testDispatcher) {
        val store = InMemoryPairedDeviceStore()
        val discovery = FakeAirPlayDiscovery()
        val bridge = FakeLocalMediaBridge()
        var photoCalls = 0
        val controller = FakeAirPlayController(
            onConnect = { _, _, _ ->
                // AirPlay 2 features with bit 1 (SupportsAirPlayPhoto) = 0.
                AirPlayServerInfo(
                    deviceId = "AA:BB:CC:DD:EE:FF",
                    name = "Living Room",
                    features = 0x0003004000000200L,
                )
            },
            onCastPhoto = {
                photoCalls++
                throw AssertionError("PUT /photo should not be attempted when supportsPhoto is false")
            },
        )
        var createdServer: LocalMediaHttpServer? = null
        val vm = AirPlayViewModel(
            airPlayDiscovery = discovery,
            pairedDeviceStore = store,
            localMediaBridge = bridge,
            lanAddressResolver = FakeLanAddressResolver("192.168.101.38"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
            mediaServerFactory = {
                LocalMediaHttpServer(bindAddress = "127.0.0.1", port = 0).also {
                    createdServer = it
                }
            },
        )

        try {
            vm.selectReceiver(sampleDiscoveredAirPlay("aabbccddeeff", "Living Room", "192.168.101.10"))
            advanceUntilIdle()

            vm.onPhotosPicked(listOf(PhotoSlideItem("content://photos/5", "Family.heic")))
            vm.castPhotoAt(0)
            awaitCondition { controller.playedUrls.size == 1 && !vm.uiState.value.isCastingBusy }

            assertEquals(0, photoCalls)
            assertEquals(1, bridge.stillVideoCalls.size)
            assertEquals(1, controller.playedUrls.size)
            assertTrue(controller.playedUrls[0].endsWith("/Family.mp4"))
            assertEquals(AirPlayMediaKind.Photo, vm.uiState.value.nowCastingKind)
            assertNull(vm.uiState.value.errorMessage)

            vm.disconnect()
            awaitCondition { controller.connectionState.value == AirPlayConnectionState.Disconnected }
        } finally {
            createdServer?.close()
        }
    }

    @Test
    fun galleryLoad_filtersByTypeAndAlbum_andCastAllAutoAdvancesThroughMixedPhotosAndVideos() = runTest(testDispatcher) {
        val controller = FakeAirPlayController()
        val bridge = FakeLocalMediaBridge()
        val galleryItems = listOf(
            GalleryMediaItem(1L, "content://gallery/p1", "Beach.jpg", "image/jpeg", AirPlayMediaKind.Photo, "camera", "Camera", 300L),
            GalleryMediaItem(2L, "content://gallery/v1", "Waves.mp4", "video/mp4", AirPlayMediaKind.Video, "camera", "Camera", 200L, durationMs = 30_000L),
            GalleryMediaItem(3L, "content://gallery/p2", "Sunset.jpg", "image/jpeg", AirPlayMediaKind.Photo, "trips", "Trips", 100L),
        )
        var createdServer: LocalMediaHttpServer? = null
        val vm = AirPlayViewModel(
            airPlayDiscovery = FakeAirPlayDiscovery(),
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            localMediaBridge = bridge,
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
            mediaServerFactory = {
                LocalMediaHttpServer(bindAddress = "127.0.0.1", port = 0).also { createdServer = it }
            },
            galleryRepository = FakeGalleryRepository(galleryItems),
        )

        try {
            vm.selectReceiver(sampleDiscoveredAirPlay("tv-gal", "Living Room TV", "192.168.1.45"))
            advanceUntilIdle()

            vm.updateGalleryPermission(GalleryPermissionState.FullGranted)
            awaitCondition { vm.uiState.value.galleryItems.size == 3 && !vm.uiState.value.isLoadingGallery }
            assertEquals(3, vm.uiState.value.galleryAlbums.size)
            assertEquals("Camera", vm.uiState.value.galleryAlbums[1].name)

            vm.setGalleryFilter(GalleryMediaFilter.Videos)
            assertEquals(listOf("Waves.mp4"), vm.uiState.value.visibleGalleryItems.map { it.displayName })
            vm.setGalleryFilter(GalleryMediaFilter.All)
            vm.selectGalleryAlbum("trips")
            assertEquals(listOf("Sunset.jpg"), vm.uiState.value.visibleGalleryItems.map { it.displayName })
            vm.selectGalleryAlbum("")
            assertEquals(3, vm.uiState.value.visibleGalleryItems.size)

            vm.setSlideshowInterval(SlideshowInterval.Fast)
            vm.castAllVisibleGallery()
            awaitCurrentCondition { controller.castedPhotos.size == 1 && !vm.uiState.value.isCastingBusy }
            assertTrue(vm.uiState.value.autoAdvanceEnabled)
            assertEquals("Beach.jpg", vm.uiState.value.nowCastingTitle)

            // Photo 1 advances after 4s to Video 2
            advanceTimeBy(4_050L)
            awaitCurrentCondition { controller.playedUrls.size == 1 && !vm.uiState.value.isCastingBusy }
            assertEquals("Waves.mp4", vm.uiState.value.nowCastingTitle)
            assertEquals(AirPlayMediaKind.Video, vm.uiState.value.nowCastingKind)

            // Video 2 finishes -> advances to Photo 3
            controller.emitPlaybackInfo(
                AirPlayPlaybackInfo(durationSeconds = 30.0, positionSeconds = 30.0, rate = 0.0, finished = true),
            )
            advanceTimeBy(450L)
            awaitCurrentCondition { controller.castedPhotos.size == 2 && !vm.uiState.value.isCastingBusy }
            assertEquals("Sunset.jpg", vm.uiState.value.nowCastingTitle)

            // Photo 3 finishes -> stops auto-advance with completion toast
            advanceTimeBy(4_050L)
            runCurrent()
            assertFalse(vm.uiState.value.autoAdvanceEnabled)
            assertEquals("Finished casting all 3 items", vm.uiState.value.statusToast)

            vm.disconnect()
            awaitCondition { controller.connectionState.value == AirPlayConnectionState.Disconnected }
        } finally {
            createdServer?.close()
        }
    }

    @Test
    fun galleryCast_manualPauseDoesNotAutoAdvanceVideo() = runTest(testDispatcher) {
        val controller = FakeAirPlayController()
        val items = listOf(
            GalleryMediaItem(1L, "content://gallery/v1", "First.mp4", "video/mp4", AirPlayMediaKind.Video, durationMs = 60_000L),
            GalleryMediaItem(2L, "content://gallery/p2", "Second.jpg", "image/jpeg", AirPlayMediaKind.Photo),
        )
        var createdServer: LocalMediaHttpServer? = null
        val vm = AirPlayViewModel(
            airPlayDiscovery = FakeAirPlayDiscovery(),
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            localMediaBridge = FakeLocalMediaBridge(),
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
            mediaServerFactory = {
                LocalMediaHttpServer(bindAddress = "127.0.0.1", port = 0).also { createdServer = it }
            },
            galleryRepository = FakeGalleryRepository(items),
        )

        try {
            vm.selectReceiver(sampleDiscoveredAirPlay("tv-pause", "Den TV", "192.168.1.45"))
            advanceUntilIdle()
            vm.castQueue(items, startIndex = 0, enableAutoAdvance = true)
            awaitCurrentCondition { controller.playedUrls.size == 1 && !vm.uiState.value.isCastingBusy }

            // User manually pauses mid-video
            vm.togglePlayPause()
            advanceTimeBy(2_000L)
            runCurrent()
            assertFalse(vm.uiState.value.playbackInfo.isPlaying)
            assertEquals(0, vm.uiState.value.currentQueueIndex)
            assertEquals(0, controller.castedPhotos.size)

            vm.disconnect()
            awaitCondition { controller.connectionState.value == AirPlayConnectionState.Disconnected }
        } finally {
            createdServer?.close()
        }
    }

    @Test
    fun galleryMultiSelect_castsOnlySelectedSubsetAndSupportsLoop() = runTest(testDispatcher) {
        val controller = FakeAirPlayController()
        val items = listOf(
            GalleryMediaItem(1L, "content://g/1", "A.jpg", "image/jpeg", AirPlayMediaKind.Photo),
            GalleryMediaItem(2L, "content://g/2", "B.jpg", "image/jpeg", AirPlayMediaKind.Photo),
            GalleryMediaItem(3L, "content://g/3", "C.jpg", "image/jpeg", AirPlayMediaKind.Photo),
        )
        val vm = AirPlayViewModel(
            airPlayDiscovery = FakeAirPlayDiscovery(),
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            localMediaBridge = FakeLocalMediaBridge(),
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
            galleryRepository = FakeGalleryRepository(items),
        )

        vm.selectReceiver(sampleDiscoveredAirPlay("tv-sel", "Bedroom TV", "192.168.1.46"))
        advanceUntilIdle()
        vm.updateGalleryPermission(GalleryPermissionState.FullGranted)
        awaitCurrentCondition { vm.uiState.value.galleryItems.size == 3 }

        vm.toggleSelectionMode(true)
        vm.toggleGalleryItemSelection("content://g/1")
        vm.toggleGalleryItemSelection("content://g/3")
        vm.castSelectedGalleryItems()
        advanceTimeBy(10L)
        runCurrent()

        assertFalse(vm.uiState.value.isSelectionMode)
        assertEquals(listOf("A.jpg", "C.jpg"), vm.uiState.value.castQueue.map { it.displayName })
        assertEquals(0, vm.uiState.value.currentQueueIndex)
        assertEquals("A.jpg", vm.uiState.value.nowCastingTitle)

        vm.setLoopQueueEnabled(true)
        vm.previousQueueItem()
        runCurrent()
        assertEquals(1, vm.uiState.value.currentQueueIndex)
        assertEquals("C.jpg", vm.uiState.value.nowCastingTitle)

        vm.nextQueueItem()
        runCurrent()
        assertEquals(0, vm.uiState.value.currentQueueIndex)
        assertEquals("A.jpg", vm.uiState.value.nowCastingTitle)

        vm.stopCasting()
        runCurrent()
        assertFalse(vm.uiState.value.autoAdvanceEnabled)
    }

    @Test
    fun handleSharedMediaBatch_castsMixedPhotosAndVideosWithAutoAdvance() = runTest(testDispatcher) {
        val controller = FakeAirPlayController()
        var createdServer: LocalMediaHttpServer? = null
        val vm = AirPlayViewModel(
            airPlayDiscovery = FakeAirPlayDiscovery(),
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            localMediaBridge = FakeLocalMediaBridge(),
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
            mediaServerFactory = {
                LocalMediaHttpServer(bindAddress = "127.0.0.1", port = 0).also { createdServer = it }
            },
        )

        try {
            vm.selectReceiver(sampleDiscoveredAirPlay("tv-batch", "Office TV", "192.168.1.55"))
            advanceUntilIdle()
            val batch = listOf(
                GalleryMediaItem(-1L, "content://share/p1", "Shared1.jpg", "image/jpeg", AirPlayMediaKind.Photo),
                GalleryMediaItem(-2L, "content://share/v1", "Shared2.mp4", "video/mp4", AirPlayMediaKind.Video),
            )
            vm.handleSharedMediaBatch(batch)
            runCurrent()

            assertEquals(AirPlayTab.Gallery, vm.uiState.value.activeTab)
            assertTrue(vm.uiState.value.autoAdvanceEnabled)
            assertEquals(2, vm.uiState.value.castQueue.size)
            assertEquals("Shared1.jpg", vm.uiState.value.nowCastingTitle)

            vm.disconnect()
            awaitCondition { controller.connectionState.value == AirPlayConnectionState.Disconnected }
        } finally {
            createdServer?.close()
        }
    }

    @Test
    fun galleryAutoAdvance_skipsSingleBrokenItemAndContinuesQueue() = runTest(testDispatcher) {
        var photoAttempt = 0
        val controller = FakeAirPlayController(
            onCastPhoto = {
                photoAttempt++
                if (photoAttempt == 1) {
                    throw IOException("Corrupt photo file")
                }
            },
        )
        val items = listOf(
            GalleryMediaItem(1L, "content://g/broken", "Broken.jpg", "image/jpeg", AirPlayMediaKind.Photo),
            GalleryMediaItem(2L, "content://g/good", "Good.jpg", "image/jpeg", AirPlayMediaKind.Photo),
        )
        val vm = AirPlayViewModel(
            airPlayDiscovery = FakeAirPlayDiscovery(),
            pairedDeviceStore = InMemoryPairedDeviceStore(),
            localMediaBridge = FakeLocalMediaBridge(),
            lanAddressResolver = FakeLanAddressResolver("192.168.1.50"),
            controllerFactory = { controller },
            demoControllerFactory = { DemoAirPlayController(connectLatencyMs = 0L, pollIntervalMs = 0L) },
        )

        vm.selectReceiver(sampleDiscoveredAirPlay("tv-skip", "TV", "192.168.1.60"))
        advanceUntilIdle()
        vm.castQueue(items, startIndex = 0, enableAutoAdvance = true)
        runCurrent()

        assertEquals("Skipped Broken.jpg", vm.uiState.value.statusToast)
        assertTrue(vm.uiState.value.autoAdvanceEnabled)

        advanceTimeBy(550L)
        runCurrent()
        assertEquals(2, photoAttempt)
        assertEquals(1, vm.uiState.value.currentQueueIndex)
        assertEquals("Good.jpg", vm.uiState.value.nowCastingTitle)
        assertNull(vm.uiState.value.errorMessage)

        vm.stopCasting()
        runCurrent()
    }

    private fun TestScope.awaitCurrentCondition(
        timeoutMs: Long = 2_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            runCurrent()
            if (predicate()) return
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("Timed out waiting for condition after ${timeoutMs}ms")
            }
            Thread.sleep(10L)
        }
    }

    private fun TestScope.awaitCondition(
        timeoutMs: Long = 2_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            advanceUntilIdle()
            if (predicate()) return
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("Timed out waiting for condition after ${timeoutMs}ms")
            }
            Thread.sleep(10L)
        }
    }

    // ---- Fakes ----

    private class FakeGalleryRepository(
        private val items: List<GalleryMediaItem>,
    ) : DeviceGalleryRepository {
        override suspend fun loadGalleryMedia(limit: Int): List<GalleryMediaItem> = items.take(limit)
    }

    private class FakeAirPlayDiscovery : AirPlayDiscovery {
        private val devicesFlow = MutableStateFlow<List<DiscoveredAirPlayDevice>>(emptyList())
        var collectCount = 0
        override fun discoverAirPlayDevices(includeNonAppleTv: Boolean): Flow<List<DiscoveredAirPlayDevice>> {
            collectCount++
            return devicesFlow
        }
        fun emit(devices: List<DiscoveredAirPlayDevice>) {
            devicesFlow.value = devices
        }
    }

    private class FakeCompanionDiscovery : AppleTvDiscovery {
        private val devicesFlow = MutableStateFlow<List<DiscoveredAppleTv>>(emptyList())
        override fun discoverDevices(includeNonAppleTv: Boolean): Flow<List<DiscoveredAppleTv>> = devicesFlow
        fun emit(devices: List<DiscoveredAppleTv>) {
            devicesFlow.value = devices
        }
    }

    private class FakeLanAddressResolver(
        private val ip: String?,
    ) : LanAddressResolver {
        override fun resolveLanIpv4(): String? = ip
    }

    private class FakeLocalMediaBridge(
        private val mediaSource: MediaContentSource = ByteArrayMediaSource(
            displayName = "sample.mp4",
            mimeType = "video/mp4",
            bytes = "SAMPLE".toByteArray(),
        ),
        private val photoBytes: ByteArray = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()),
    ) : LocalMediaBridge {
        val stillVideoCalls = mutableListOf<Pair<String, String>>()

        override suspend fun createMediaSource(
            uriString: String,
            displayName: String,
            mimeType: String,
        ): MediaContentSource = mediaSource

        override suspend fun loadPhotoAsJpeg(
            uriString: String,
            maxDimensionPx: Int,
            quality: Int,
        ): ByteArray = photoBytes

        override suspend fun createStillPhotoVideoSource(
            uriString: String,
            displayName: String,
        ): MediaContentSource {
            stillVideoCalls += uriString to displayName
            val mp4Name = displayName.substringBeforeLast('.') + ".mp4"
            return ByteArrayMediaSource(
                displayName = mp4Name,
                mimeType = "video/mp4",
                bytes = byteArrayOf(0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()),
            )
        }

        override fun resolveDisplayInfo(uriString: String, fallbackMime: String?): Pair<String, String> =
            "resolved_media" to (fallbackMime ?: "video/mp4")
    }

    private class FakeAirPlayPinSession(
        private val onSubmit: suspend (String) -> HapCredentials,
    ) : AirPlayPinSession {
        override suspend fun submitPin(pin: String): HapCredentials = onSubmit(pin)
        override suspend fun cancel() {}
    }

    private data class CastedPhotoCall(
        val bytes: ByteArray,
        val assetKey: String,
        val transition: AirPlayPhotoTransition,
    )

    private class FakeAirPlayController(
        private val onConnect: suspend (host: String, port: Int, credentials: HapCredentials?) -> AirPlayServerInfo? = { _, _, _ ->
            AirPlayServerInfo(deviceId = "AA:BB:CC:DD:EE:FF", name = "Fake Apple TV")
        },
        private val onBeginPinPairing: suspend (host: String) -> AirPlayPinSession = {
            FakeAirPlayPinSession { sampleCredentials("pin") }
        },
        private val onCastPhoto: suspend () -> Unit = {},
    ) : AirPlayController {

        private val _connectionState = MutableStateFlow<AirPlayConnectionState>(AirPlayConnectionState.Disconnected)
        override val connectionState: StateFlow<AirPlayConnectionState> = _connectionState.asStateFlow()

        private val _playbackInfo = MutableStateFlow(AirPlayPlaybackInfo())
        override val playbackInfo: StateFlow<AirPlayPlaybackInfo> = _playbackInfo.asStateFlow()

        val playedUrls = mutableListOf<String>()
        val castedPhotos = mutableListOf<CastedPhotoCall>()
        var stopCalls = 0

        fun emitPlaybackInfo(info: AirPlayPlaybackInfo) {
            _playbackInfo.value = info
        }

        override suspend fun connect(
            host: String,
            port: Int,
            credentials: HapCredentials?,
            preferTransient: Boolean,
            password: String?,
            clientName: String,
        ): AirPlayServerInfo? {
            _connectionState.value = AirPlayConnectionState.Connecting
            return try {
                val info = onConnect(host, port, credentials)
                _connectionState.value = AirPlayConnectionState.Connected(
                    serverInfo = info,
                    encrypted = credentials != null || preferTransient,
                )
                info
            } catch (e: AirPlayException.PinRequired) {
                _connectionState.value = AirPlayConnectionState.PinRequired(host, port)
                throw e
            }
        }

        override suspend fun beginPinPairing(
            host: String,
            port: Int,
            clientName: String,
        ): AirPlayPinSession = onBeginPinPairing(host)

        override suspend fun playUrl(url: String, startPositionFraction: Double) {
            playedUrls += url
            _playbackInfo.value = AirPlayPlaybackInfo(
                durationSeconds = 120.0,
                positionSeconds = 120.0 * startPositionFraction,
                rate = 1.0,
                readyToPlay = true,
            )
        }

        override suspend fun castPhoto(
            jpegBytes: ByteArray,
            assetKey: String,
            transition: AirPlayPhotoTransition,
        ) {
            onCastPhoto()
            castedPhotos += CastedPhotoCall(jpegBytes, assetKey, transition)
            _playbackInfo.value = AirPlayPlaybackInfo()
        }

        override suspend fun setRate(rate: Double) {
            _playbackInfo.update { it.copy(rate = rate) }
        }

        override suspend fun play() {
            setRate(1.0)
        }

        override suspend fun pause() {
            setRate(0.0)
        }

        override suspend fun scrub(positionSeconds: Double) {
            _playbackInfo.update { it.copy(positionSeconds = positionSeconds) }
        }

        override suspend fun stop() {
            stopCalls++
            _playbackInfo.value = AirPlayPlaybackInfo()
        }

        override suspend fun fetchPlaybackInfo(): AirPlayPlaybackInfo = _playbackInfo.value

        override suspend fun disconnect() {
            _playbackInfo.value = AirPlayPlaybackInfo()
            _connectionState.value = AirPlayConnectionState.Disconnected
        }
    }

    companion object {
        private fun sampleCredentials(id: String) = HapCredentials(
            atvId = id,
            atvLtpkHex = "aa".repeat(32),
            clientId = "client-$id",
            clientLtskHex = "bb".repeat(32),
            rpId = "010203040506",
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

        private fun sampleDiscoveredAirPlay(
            id: String,
            name: String,
            host: String,
            port: Int = 7000,
        ) = DiscoveredAirPlayDevice(
            id = id,
            name = name,
            host = host,
            port = port,
            model = "AppleTV14,1",
            deviceId = id,
            sourceVersion = "690.7.1",
            features = 0L,
            flags = 0L,
            isAppleTvModel = true,
            supportsVideo = true,
            supportsPhoto = true,
            supportsAudio = true,
            supportsTransientPairing = true,
            supportsNormalPairing = true,
            pinRequired = false,
            passwordRequired = false,
        )
    }
}
