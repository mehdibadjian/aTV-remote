package com.atvremote.app

import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.atvremote.app.navigation.AppNavigation
import com.atvremote.app.navigation.AppRoutes
import com.atvremote.app.ui.theme.AtvRemoteTheme
import com.atvremote.app.viewmodel.FindRemoteViewModel
import com.atvremote.app.viewmodel.RemoteViewModel

/**
 * Single-activity host for the dark OLED Apple TV Remote and Find Remote radar experience.
 */
class MainActivity : ComponentActivity() {

    private var currentRoute: String = AppRoutes.REMOTE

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

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        setContent {
            AtvRemoteTheme {
                AppNavigation(
                    remoteViewModel = remoteViewModel,
                    findRemoteViewModel = findRemoteViewModel,
                    onRouteChanged = { route -> currentRoute = route },
                )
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
}
