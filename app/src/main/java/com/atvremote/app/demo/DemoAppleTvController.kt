package com.atvremote.app.demo

import com.atvremote.core.protocol.companion.AppleTvRemoteController
import com.atvremote.core.protocol.companion.AttentionState
import com.atvremote.core.protocol.companion.ConnectionState
import com.atvremote.core.protocol.companion.HapCredentials
import com.atvremote.core.protocol.companion.HidCommand
import com.atvremote.core.protocol.companion.LaunchableApp
import com.atvremote.core.protocol.companion.TextInputState
import com.atvremote.core.protocol.companion.TouchPhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory simulated Apple TV controller so users can preview the full remote,
 * power state, keyboard prompt, and app launcher UX without physical hardware.
 */
class DemoAppleTvController(
    private val connectLatencyMs: Long = 260L,
    private val appFetchLatencyMs: Long = 180L,
) : AppleTvRemoteController {

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _attentionState = MutableStateFlow(AttentionState.Awake)
    override val attentionState: StateFlow<AttentionState> = _attentionState.asStateFlow()

    private val _textInputState = MutableStateFlow(TextInputState())
    override val textInputState: StateFlow<TextInputState> = _textInputState.asStateFlow()

    private val _mediaControlFlags = MutableStateFlow(DEMO_MEDIA_FLAGS)
    override val mediaControlFlags: StateFlow<Long> = _mediaControlFlags.asStateFlow()

    private val _lastActionLabel = MutableStateFlow("Ready")
    val lastActionLabel: StateFlow<String> = _lastActionLabel.asStateFlow()

    var currentVolume: Double = 0.5
        private set

    var captionsEnabled: Boolean = false
        private set

    var lastLaunchedBundleId: String? = null
        private set

    override suspend fun connect(
        host: String,
        port: Int,
        credentials: HapCredentials,
        clientName: String,
    ) {
        _connectionState.value = ConnectionState.Connecting
        if (connectLatencyMs > 0L) delay(connectLatencyMs)
        _attentionState.value = AttentionState.Awake
        _textInputState.value = TextInputState(active = false, text = "", title = null)
        _connectionState.value = ConnectionState.Connected
        _lastActionLabel.value = "Connected (Demo)"
    }

    override suspend fun disconnect() {
        _connectionState.value = ConnectionState.Disconnected
        _textInputState.value = TextInputState()
        _lastActionLabel.value = "Disconnected"
    }

    override suspend fun pressButton(cmd: HidCommand) {
        ensureConnected()
        when (cmd) {
            HidCommand.Wake -> _attentionState.value = AttentionState.Awake
            HidCommand.Sleep -> _attentionState.value = AttentionState.Asleep
            HidCommand.Screensaver -> _attentionState.value = AttentionState.Screensaver
            HidCommand.VolumeUp -> currentVolume = (currentVolume + 0.06).coerceIn(0.0, 1.0)
            HidCommand.VolumeDown -> currentVolume = (currentVolume - 0.06).coerceIn(0.0, 1.0)
            else -> {
                if (_attentionState.value != AttentionState.Awake) {
                    _attentionState.value = AttentionState.Awake
                }
            }
        }
        _lastActionLabel.value = cmd.name
    }

    override suspend fun holdButton(cmd: HidCommand, durationMs: Long) {
        ensureConnected()
        if (cmd == HidCommand.Siri) {
            _lastActionLabel.value = "Siri"
            return
        }
        pressButton(cmd)
    }

    override suspend fun buttonDown(cmd: HidCommand) {
        ensureConnected()
        _lastActionLabel.value = "${cmd.name} down"
    }

    override suspend fun buttonUp(cmd: HidCommand) {
        ensureConnected()
        _lastActionLabel.value = "${cmd.name} up"
    }

    override suspend fun doubleTapButton(cmd: HidCommand) {
        ensureConnected()
        _lastActionLabel.value = "${cmd.name} ×2"
    }

    override suspend fun sendTouch(x: Float, y: Float, phase: TouchPhase) {
        ensureConnected()
        if (phase == TouchPhase.Began) {
            _lastActionLabel.value = "Touch"
        }
    }

    override suspend fun sendSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
    ) {
        ensureConnected()
        val dx = endX - startX
        val dy = endY - startY
        _lastActionLabel.value = if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
            if (dx > 0) "Swipe Right" else "Swipe Left"
        } else {
            if (dy > 0) "Swipe Down" else "Swipe Up"
        }
    }

    override suspend fun skipBy(seconds: Double) {
        ensureConnected()
        val rounded = seconds.toInt()
        _lastActionLabel.value = if (rounded >= 0) "+${rounded}s" else "${rounded}s"
    }

    override suspend fun toggleCaptions() {
        ensureConnected()
        captionsEnabled = !captionsEnabled
        _lastActionLabel.value = if (captionsEnabled) "Captions On" else "Captions Off"
    }

    override suspend fun setVolume(volume: Double) {
        ensureConnected()
        currentVolume = volume.coerceIn(0.0, 1.0)
        _lastActionLabel.value = "Volume ${(currentVolume * 100).toInt()}%"
    }

    override suspend fun wake() {
        ensureConnected()
        _attentionState.value = AttentionState.Awake
        _lastActionLabel.value = "Awake"
    }

    override suspend fun sleep() {
        ensureConnected()
        _attentionState.value = AttentionState.Asleep
        _lastActionLabel.value = "Asleep"
    }

    override suspend fun fetchApps(): List<LaunchableApp> {
        ensureConnected()
        if (appFetchLatencyMs > 0L) delay(appFetchLatencyMs)
        return DEMO_APPS
    }

    override suspend fun launchApp(bundleId: String) {
        ensureConnected()
        lastLaunchedBundleId = bundleId
        _attentionState.value = AttentionState.Awake
        val appName = DEMO_APPS.find { it.bundleId == bundleId }?.name ?: bundleId
        _lastActionLabel.value = "Launched $appName"
        // Simulate tvOS opening an on-screen search prompt when launching Settings? No, keep manual helper
        // plus allow demo users to test keyboard anytime.
    }

    override suspend fun setText(text: String, submit: Boolean) {
        ensureConnected()
        _textInputState.value = if (submit) {
            TextInputState(active = false, text = "", title = null)
        } else {
            _textInputState.value.copy(text = text)
        }
        _lastActionLabel.value = if (submit) "Sent text" else "Updated text"
    }

    override suspend fun refreshAttentionState() {
        ensureConnected()
        // Keep current simulated attention state.
    }

    fun simulateKeyboardPrompt(
        title: String = "Search",
        initialText: String = "",
    ) {
        _textInputState.value = TextInputState(
            active = true,
            text = initialText,
            title = title,
        )
    }

    private fun ensureConnected() {
        if (_connectionState.value != ConnectionState.Connected) {
            throw IllegalStateException("Demo Apple TV is not connected")
        }
    }

    companion object {
        const val DEMO_DEVICE_ID = "demo-apple-tv"
        const val DEMO_DEVICE_NAME = "Living Room Demo"
        const val DEMO_HOST = "demo.local"
        const val DEMO_PORT = 49153
        const val DEMO_MODEL = "AppleTV14,1"

        private const val DEMO_MEDIA_FLAGS = 0x3FFFL

        val DEMO_APPS: List<LaunchableApp> = listOf(
            LaunchableApp("com.apple.TVWatchList", "TV"),
            LaunchableApp("com.netflix.Netflix", "Netflix"),
            LaunchableApp("com.google.ios.youtube", "YouTube"),
            LaunchableApp("com.disney.disneyplus", "Disney+"),
            LaunchableApp("com.plexapp.plex", "Plex"),
            LaunchableApp("com.spotify.client", "Spotify"),
            LaunchableApp("com.apple.TVPhotos", "Photos"),
            LaunchableApp("com.apple.TVSettings", "Settings"),
        )
    }
}
