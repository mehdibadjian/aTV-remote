package com.atvremote.core.protocol.companion

import kotlinx.coroutines.flow.StateFlow

interface AppleTvRemoteController {
    val connectionState: StateFlow<ConnectionState>
    val attentionState: StateFlow<AttentionState>
    val textInputState: StateFlow<TextInputState>
    val mediaControlFlags: StateFlow<Long>

    suspend fun connect(
        host: String,
        port: Int,
        credentials: HapCredentials,
        clientName: String = "aTV Remote",
    )

    suspend fun disconnect()

    suspend fun pressButton(cmd: HidCommand)

    suspend fun holdButton(cmd: HidCommand, durationMs: Long)

    suspend fun buttonDown(cmd: HidCommand)

    suspend fun buttonUp(cmd: HidCommand)

    suspend fun doubleTapButton(cmd: HidCommand)

    suspend fun sendTouch(x: Float, y: Float, phase: TouchPhase)

    suspend fun sendSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 250L,
    )

    suspend fun skipBy(seconds: Double)

    suspend fun toggleCaptions()

    suspend fun setVolume(volume: Double)

    suspend fun wake()

    suspend fun sleep()

    suspend fun fetchApps(): List<LaunchableApp>

    suspend fun launchApp(bundleId: String)

    suspend fun setText(text: String, submit: Boolean = false)

    suspend fun refreshAttentionState()
}
