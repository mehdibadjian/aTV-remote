package com.atvremote.app

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.atvremote.app.navigation.AppNavigation
import com.atvremote.app.navigation.AppRoutes
import com.atvremote.app.ui.theme.AtvRemoteTheme
import com.atvremote.app.viewmodel.AirPlayViewModel
import com.atvremote.app.viewmodel.FindRemoteViewModel
import com.atvremote.app.viewmodel.RemoteViewModel
import com.atvremote.core.airplay.AirPlayClient

/**
 * Single-activity host for the dark OLED Apple TV Remote, AirPlay casting, and Find Remote radar experience.
 */
class MainActivity : ComponentActivity() {

    private var currentRoute: String = AppRoutes.REMOTE
    private var openAirPlayRequestCount by mutableIntStateOf(0)

    private val remoteViewModel: RemoteViewModel by viewModels {
        val app = application as AtvRemoteApp
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return RemoteViewModel(
                    discovery = app.discovery,
                    pairedDeviceStore = app.pairedDeviceStore,
                    pairSetupClient = app.pairSetupClient,
                    controllerFactory = app.companionClientFactory,
                ) as T
            }
        }
    }

    private val findRemoteViewModel: FindRemoteViewModel by viewModels {
        val app = application as AtvRemoteApp
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return FindRemoteViewModel(
                    scanner = app.bleScanner,
                    demoScanner = app.demoBleScanner,
                    pairedDeviceStore = app.pairedDeviceStore,
                ) as T
            }
        }
    }

    private val airPlayViewModel: AirPlayViewModel by viewModels {
        val app = application as AtvRemoteApp
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return AirPlayViewModel(
                    airPlayDiscovery = app.airPlayDiscovery,
                    pairedDeviceStore = app.pairedDeviceStore,
                    localMediaBridge = app.localMediaBridge,
                    lanAddressResolver = app.lanAddressResolver,
                    controllerFactory = app.airPlayControllerFactory,
                    companionDiscovery = app.discovery,
                    airPlayProber = { host, port -> AirPlayClient.probeDevice(host, port) },
                    galleryRepository = app.galleryRepository,
                ) as T
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        if (savedInstanceState == null) {
            handleShareIntent(intent)
        }

        setContent {
            AtvRemoteTheme {
                AppNavigation(
                    remoteViewModel = remoteViewModel,
                    findRemoteViewModel = findRemoteViewModel,
                    airPlayViewModel = airPlayViewModel,
                    openAirPlayRequestCount = openAirPlayRequestCount,
                    onRouteChanged = { route -> currentRoute = route },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = IntentCompat.getParcelableArrayListExtra(
                    intent,
                    Intent.EXTRA_STREAM,
                    Uri::class.java,
                ).orEmpty()
                if (uris.isEmpty()) return
                val app = application as AtvRemoteApp
                val items = uris.mapIndexedNotNull { index, uri ->
                    val (displayName, resolvedMime) = app.localMediaBridge.resolveDisplayInfo(
                        uriString = uri.toString(),
                        fallbackMime = intent.type,
                    )
                    val lowerMime = resolvedMime.lowercase()
                    val kind = when {
                        lowerMime.startsWith("image/") -> com.atvremote.core.airplay.AirPlayMediaKind.Photo
                        lowerMime.startsWith("video/") -> com.atvremote.core.airplay.AirPlayMediaKind.Video
                        lowerMime.startsWith("audio/") -> com.atvremote.core.airplay.AirPlayMediaKind.Audio
                        else -> null
                    } ?: return@mapIndexedNotNull null
                    com.atvremote.app.airplay.GalleryMediaItem(
                        id = -(index + 1L),
                        uriString = uri.toString(),
                        displayName = displayName,
                        mimeType = resolvedMime,
                        kind = kind,
                        bucketId = "shared",
                        bucketName = "Shared",
                    )
                }
                if (items.isNotEmpty()) {
                    airPlayViewModel.handleSharedMediaBatch(items)
                    openAirPlayRequestCount++
                }
            }

            Intent.ACTION_SEND -> {
                val mimeType = intent.type.orEmpty()
                val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()

                if (streamUri != null && !mimeType.startsWith("text/")) {
                    val app = application as AtvRemoteApp
                    val (displayName, resolvedMime) = app.localMediaBridge.resolveDisplayInfo(
                        uriString = streamUri.toString(),
                        fallbackMime = intent.type,
                    )
                    airPlayViewModel.handleSharedMedia(
                        uriString = streamUri.toString(),
                        displayName = displayName,
                        mimeType = resolvedMime,
                    )
                    openAirPlayRequestCount++
                    return
                }

                if (sharedText.isNotEmpty()) {
                    val extractedUrl = URL_REGEX.find(sharedText)?.value ?: sharedText
                    airPlayViewModel.handleSharedUrl(extractedUrl)
                    openAirPlayRequestCount++
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (currentRoute == AppRoutes.REMOTE && remoteViewModel.isReadyForHardwareVolume()) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    remoteViewModel.onHardwareVolumeUp()
                    return true
                }

                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    remoteViewModel.onHardwareVolumeDown()
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (currentRoute == AppRoutes.REMOTE && remoteViewModel.isReadyForHardwareVolume()) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    private companion object {
        val URL_REGEX = Regex("""https?://\S+""")
    }
}
