package com.atvremote.app.demo

import com.atvremote.core.airplay.AirPlayConnectionState
import com.atvremote.core.airplay.AirPlayController
import com.atvremote.core.airplay.AirPlayException
import com.atvremote.core.airplay.AirPlayPhotoTransition
import com.atvremote.core.airplay.AirPlayPinSession
import com.atvremote.core.airplay.AirPlayPlaybackInfo
import com.atvremote.core.airplay.AirPlayServerInfo
import com.atvremote.core.protocol.companion.HapCredentials
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * In-memory simulated AirPlay controller for testing and demoing video casting,
 * playback scrubbing, and photo casting without physical Apple TV hardware.
 */
class DemoAirPlayController(
    private val connectLatencyMs: Long = 150L,
    private val pollIntervalMs: Long = 500L,
) : AirPlayController {

    private val tickerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tickerJob: Job? = null

    private val _connectionState = MutableStateFlow<AirPlayConnectionState>(AirPlayConnectionState.Disconnected)
    override val connectionState: StateFlow<AirPlayConnectionState> = _connectionState.asStateFlow()

    private val _playbackInfo = MutableStateFlow(AirPlayPlaybackInfo())
    override val playbackInfo: StateFlow<AirPlayPlaybackInfo> = _playbackInfo.asStateFlow()

    var lastPlayedUrl: String? = null
        private set

    var lastPhotoAssetKey: String? = null
        private set

    var lastPhotoTransition: AirPlayPhotoTransition? = null
        private set

    override suspend fun connect(
        host: String,
        port: Int,
        credentials: HapCredentials?,
        preferTransient: Boolean,
        password: String?,
        clientName: String,
    ): AirPlayServerInfo {
        stopTicker()
        _playbackInfo.value = AirPlayPlaybackInfo()
        _connectionState.value = AirPlayConnectionState.Connecting
        if (connectLatencyMs > 0L) delay(connectLatencyMs)
        val info = AirPlayServerInfo(
            deviceId = DEMO_MAC_ADDRESS,
            model = DEMO_MODEL,
            name = DEMO_DEVICE_NAME,
            sourceVersion = "690.7.1",
            protocolVersion = "1.1",
            features = 0x5A7FFFF7L,
        )
        _connectionState.value = AirPlayConnectionState.Connected(serverInfo = info, encrypted = true)
        return info
    }

    override suspend fun beginPinPairing(
        host: String,
        port: Int,
        clientName: String,
    ): AirPlayPinSession {
        return object : AirPlayPinSession {
            override suspend fun submitPin(pin: String): HapCredentials = DEMO_CREDENTIALS
            override suspend fun cancel() {}
        }
    }

    override suspend fun playUrl(url: String, startPositionFraction: Double) {
        ensureConnected()
        lastPlayedUrl = url
        val clampedFraction = startPositionFraction.coerceIn(0.0, 1.0)
        val startPosition = clampedFraction * DEMO_DURATION_SECONDS
        _playbackInfo.value = AirPlayPlaybackInfo(
            durationSeconds = DEMO_DURATION_SECONDS,
            positionSeconds = startPosition,
            rate = 1.0,
            readyToPlay = true,
            playbackBufferEmpty = false,
            playbackLikelyToKeepUp = true,
        )
        startTicker()
    }

    override suspend fun castPhoto(
        jpegBytes: ByteArray,
        assetKey: String,
        transition: AirPlayPhotoTransition,
    ) {
        ensureConnected()
        stopTicker()
        lastPhotoAssetKey = assetKey
        lastPhotoTransition = transition
        _playbackInfo.value = AirPlayPlaybackInfo()
    }

    override suspend fun setRate(rate: Double) {
        ensureConnected()
        _playbackInfo.update { current ->
            val clamped = rate.coerceAtLeast(0.0)
            current.copy(
                rate = clamped,
                finished = if (clamped > 0.01) false else current.finished,
            )
        }
    }

    override suspend fun play() {
        setRate(1.0)
    }

    override suspend fun pause() {
        setRate(0.0)
    }

    override suspend fun scrub(positionSeconds: Double) {
        ensureConnected()
        _playbackInfo.update { current ->
            val duration = if (current.durationSeconds > 0.0) {
                current.durationSeconds
            } else {
                DEMO_DURATION_SECONDS
            }
            current.copy(
                positionSeconds = positionSeconds.coerceIn(0.0, duration),
                finished = false,
            )
        }
    }

    override suspend fun stop() {
        stopTicker()
        ensureConnected()
        _playbackInfo.value = AirPlayPlaybackInfo()
    }

    override suspend fun fetchPlaybackInfo(): AirPlayPlaybackInfo {
        ensureConnected()
        return _playbackInfo.value
    }

    override suspend fun disconnect() {
        stopTicker()
        _playbackInfo.value = AirPlayPlaybackInfo()
        _connectionState.value = AirPlayConnectionState.Disconnected
    }

    private fun startTicker() {
        stopTicker()
        if (pollIntervalMs <= 0L) return
        tickerJob = tickerScope.launch {
            while (isActive) {
                delay(pollIntervalMs)
                if (_connectionState.value !is AirPlayConnectionState.Connected) break
                val stepSeconds = pollIntervalMs / 1000.0
                _playbackInfo.update { info ->
                    if (!info.isPlaying || info.durationSeconds <= 0.0) {
                        info
                    } else {
                        val nextPos = (info.positionSeconds + stepSeconds * info.rate)
                            .coerceAtMost(info.durationSeconds)
                        val reachedEnd = nextPos >= info.durationSeconds
                        val nextRate = if (reachedEnd) 0.0 else info.rate
                        info.copy(
                            positionSeconds = nextPos,
                            rate = nextRate,
                            finished = reachedEnd,
                        )
                    }
                }
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun ensureConnected() {
        if (_connectionState.value !is AirPlayConnectionState.Connected) {
            throw AirPlayException.ConnectionFailed("Demo AirPlay receiver is not connected")
        }
    }

    companion object {
        const val DEMO_DEVICE_ID = "demo-airplay-tv"
        const val DEMO_DEVICE_NAME = "Living Room Demo"
        const val DEMO_HOST = "demo.local"
        const val DEMO_PORT = 7000
        const val DEMO_MODEL = "AppleTV14,1"
        const val DEMO_MAC_ADDRESS = "AA:BB:CC:DD:EE:FF"
        const val DEMO_DURATION_SECONDS = 180.0

        private val DEMO_CREDENTIALS = HapCredentials(
            atvId = "DEMO-AIRPLAY-ID",
            atvLtpkHex = "00".repeat(32),
            clientId = "DEMO-CLIENT-ID",
            clientLtskHex = "00".repeat(32),
            rpId = "000000000000",
        )
    }
}
