package com.atvremote.core.protocol.companion

enum class FrameType(val value: Int) {
    NoOp(0x01),
    PS_Start(0x03),
    PS_Next(0x04),
    PV_Start(0x05),
    PV_Next(0x06),
    U_OPACK(0x07),
    E_OPACK(0x08),
    P_OPACK(0x09),
    ;

    companion object {
        fun fromValue(value: Int): FrameType? = entries.find { it.value == value }
    }
}

enum class HidCommand(val value: Int) {
    Up(1),
    Down(2),
    Left(3),
    Right(4),
    Menu(5),
    Select(6),
    Home(7),
    VolumeUp(8),
    VolumeDown(9),
    Siri(10),
    Screensaver(11),
    Sleep(12),
    Wake(13),
    PlayPause(14),
    ChannelUp(15),
    ChannelDown(16),
    Guide(17),
    PageUp(18),
    PageDown(19),
    ;

    val isArrow: Boolean
        get() = this == Up || this == Down || this == Left || this == Right
}

enum class MediaControlCommand(val value: Int) {
    Play(1),
    Pause(2),
    NextTrack(3),
    PreviousTrack(4),
    GetVolume(5),
    SetVolume(6),
    SkipBy(7),
    FastForwardBegin(8),
    FastForwardEnd(9),
    RewindBegin(10),
    RewindEnd(11),
    GetCaptions(12),
    SetCaptions(13),
    ;
}

enum class AttentionState(val code: Int) {
    Unknown(0),
    Asleep(1),
    Screensaver(2),
    Awake(3),
    Idle(4),
    ;

    companion object {
        fun fromCode(code: Int): AttentionState = entries.find { it.code == code } ?: Unknown
    }
}

enum class TouchPhase(val legacyCode: Int, val tvrcCode: Int) {
    Began(1, 1),
    Moved(3, 2),
    Ended(4, 3),
    Cancelled(4, 4),
    Stationary(5, 5),
}

enum class InputAction {
    SingleTap,
    DoubleTap,
    Hold,
}

data class LaunchableApp(
    val bundleId: String,
    val name: String,
)

data class TextInputState(
    val active: Boolean = false,
    val text: String = "",
    val title: String? = null,
)

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data object Connected : ConnectionState
    data class Error(
        val message: String,
        val requiresRepair: Boolean = false,
    ) : ConnectionState
}

sealed class PairingException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidPin(message: String = "Invalid pairing PIN", cause: Throwable? = null) :
        PairingException(message, cause)

    class RateLimited(
        val retryDelaySeconds: Int? = null,
        message: String = "Too many pairing attempts",
        cause: Throwable? = null,
    ) : PairingException(message, cause)

    class ConnectionFailed(message: String = "Connection failed", cause: Throwable? = null) :
        PairingException(message, cause)

    class ProtocolError(message: String = "Protocol error", cause: Throwable? = null) :
        PairingException(message, cause)

    class Busy(message: String = "Apple TV is busy pairing", cause: Throwable? = null) :
        PairingException(message, cause)

    class AuthenticationFailed(message: String = "Authentication failed", cause: Throwable? = null) :
        PairingException(message, cause)
}
