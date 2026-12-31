package com.atvremote.core.airplay

import com.atvremote.core.protocol.companion.HapCredentials
import kotlinx.coroutines.flow.StateFlow

enum class AirPlayPhotoTransition(val wireValue: String, val label: String) {
    None("None", "None"),
    Dissolve("Dissolve", "Dissolve"),
    SlideLeft("SlideLeft", "Slide Left"),
    SlideRight("SlideRight", "Slide Right"),
}

enum class AirPlayMediaKind {
    Video,
    Audio,
    Photo,
}

data class AirPlayTarget(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = 7000,
    val model: String? = null,
    val supportsTransientPairing: Boolean = true,
    val supportsNormalPairing: Boolean = true,
    val pinRequired: Boolean = false,
    val passwordRequired: Boolean = false,
)

data class AirPlayServerInfo(
    val deviceId: String? = null,
    val model: String? = null,
    val name: String? = null,
    val sourceVersion: String? = null,
    val protocolVersion: String? = null,
    val features: Long = 0L,
)

data class AirPlayPlaybackInfo(
    val durationSeconds: Double = 0.0,
    val positionSeconds: Double = 0.0,
    val rate: Double = 0.0,
    val readyToPlay: Boolean = false,
    val playbackBufferEmpty: Boolean = false,
    val playbackLikelyToKeepUp: Boolean = true,
) {
    val isPlaying: Boolean
        get() = rate > 0.01
}

sealed interface AirPlayConnectionState {
    data object Disconnected : AirPlayConnectionState
    data object Connecting : AirPlayConnectionState
    data class PinRequired(val host: String, val port: Int) : AirPlayConnectionState
    data class Connected(val serverInfo: AirPlayServerInfo?, val encrypted: Boolean) : AirPlayConnectionState
    data class Error(val message: String, val requiresPin: Boolean = false) : AirPlayConnectionState
}

sealed class AirPlayException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class ConnectionFailed(message: String, cause: Throwable? = null) : AirPlayException(message, cause)
    class PinRequired(message: String = "AirPlay PIN required") : AirPlayException(message)
    class InvalidPin(message: String = "Incorrect AirPlay PIN") : AirPlayException(message)
    class AuthenticationFailed(message: String, cause: Throwable? = null) : AirPlayException(message, cause)
    class HttpError(val statusCode: Int, message: String) : AirPlayException(message)
    class ProtocolError(message: String, cause: Throwable? = null) : AirPlayException(message, cause)
}

interface AirPlayPinSession {
    suspend fun submitPin(pin: String): HapCredentials
    suspend fun cancel()
}

interface AirPlayController {
    val connectionState: StateFlow<AirPlayConnectionState>
    val playbackInfo: StateFlow<AirPlayPlaybackInfo>

    suspend fun connect(
        host: String,
        port: Int = 7000,
        credentials: HapCredentials? = null,
        preferTransient: Boolean = true,
        password: String? = null,
        clientName: String = "aTV Remote",
    ): AirPlayServerInfo?

    suspend fun beginPinPairing(
        host: String,
        port: Int = 7000,
        clientName: String = "aTV Remote",
    ): AirPlayPinSession

    suspend fun playUrl(url: String, startPositionFraction: Double = 0.0)

    suspend fun castPhoto(
        jpegBytes: ByteArray,
        assetKey: String,
        transition: AirPlayPhotoTransition = AirPlayPhotoTransition.None,
    )

    suspend fun setRate(rate: Double)
    suspend fun play()
    suspend fun pause()
    suspend fun scrub(positionSeconds: Double)
    suspend fun stop()
    suspend fun fetchPlaybackInfo(): AirPlayPlaybackInfo
    suspend fun disconnect()
}
