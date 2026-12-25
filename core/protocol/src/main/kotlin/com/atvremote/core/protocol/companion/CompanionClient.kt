package com.atvremote.core.protocol.companion

import com.atvremote.core.protocol.crypto.HapCrypto
import com.atvremote.core.protocol.opack.OpackBytes
import com.atvremote.core.protocol.opack.OpackDict
import com.atvremote.core.protocol.opack.OpackFloat64
import com.atvremote.core.protocol.opack.OpackInt
import com.atvremote.core.protocol.opack.OpackString
import com.atvremote.core.protocol.opack.getBool
import com.atvremote.core.protocol.opack.getBytes
import com.atvremote.core.protocol.opack.getInt
import com.atvremote.core.protocol.opack.opackArray
import com.atvremote.core.protocol.opack.opackDict
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.UUID

class CompanionClient(
    private val requestTimeoutMs: Long = CompanionTransport.DEFAULT_REQUEST_TIMEOUT_MS,
) : AppleTvRemoteController {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lifecycleMutex = Mutex()
    private val inputMutex = Mutex()

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _attentionState = MutableStateFlow(AttentionState.Unknown)
    override val attentionState: StateFlow<AttentionState> = _attentionState.asStateFlow()

    private val _textInputState = MutableStateFlow(TextInputState())
    override val textInputState: StateFlow<TextInputState> = _textInputState.asStateFlow()

    private val _mediaControlFlags = MutableStateFlow(0L)
    override val mediaControlFlags: StateFlow<Long> = _mediaControlFlags.asStateFlow()

    @Volatile
    private var transport: CompanionTransport? = null

    @Volatile
    private var eventJob: Job? = null

    @Volatile
    private var intentionalDisconnect = false

    @Volatile
    private var sessionId: Long = 0L

    @Volatile
    private var tvrcMode: Boolean = false

    @Volatile
    private var touchSessionOpen: Boolean = false

    @Volatile
    private var currentSessionUuid: UUID? = null

    override suspend fun connect(
        host: String,
        port: Int,
        credentials: HapCredentials,
        clientName: String,
    ) {
        lifecycleMutex.withLock {
            withContext(Dispatchers.IO) {
                disconnectLocked()
                intentionalDisconnect = false
                _connectionState.value = ConnectionState.Connecting

                lateinit var newTransport: CompanionTransport
                newTransport = CompanionTransport(
                    requestTimeoutMs = requestTimeoutMs,
                    onDisconnect = { cause ->
                        if (transport === newTransport && !intentionalDisconnect) {
                            transport = null
                            touchSessionOpen = false
                            currentSessionUuid = null
                            _connectionState.value = if (cause != null) {
                                ConnectionState.Error(cause.message ?: "Disconnected", requiresRepair = false)
                            } else {
                                ConnectionState.Disconnected
                            }
                        }
                    },
                )

                transport = newTransport
                eventJob = scope.launch {
                    newTransport.events.collect { event ->
                        handleEvent(event)
                    }
                }

                try {
                    newTransport.connect(host, port)
                    PairVerifyClient(requestTimeoutMs = requestTimeoutMs).verify(newTransport, credentials)

                    // _systemInfo
                    newTransport.sendRequest(
                        identifier = "_systemInfo",
                        content = opackDict(
                            "_i" to OpackString(credentials.rpId),
                            "_idsID" to OpackString(credentials.clientId),
                            "_pubID" to OpackString(credentials.clientId),
                            "_bf" to OpackInt(0),
                            "_cf" to OpackInt(512),
                            "_clFl" to OpackInt(128),
                            "_sf" to OpackInt(256),
                            "_sv" to OpackString("170.18"),
                            "model" to OpackString("iPhone17,1"),
                            "name" to OpackString(clientName),
                        ),
                    )

                    // _sessionStart: combine remoteSid (upper 32 bits) | localSid (lower 32 bits)
                    val localSid = generateLocalSid()
                    val sessionResp = newTransport.sendRequest(
                        identifier = "_sessionStart",
                        content = opackDict(
                            "_srvT" to OpackString("com.apple.tvremoteservices"),
                            "_sid" to OpackInt(localSid),
                        ),
                    )
                    val remoteSid = (sessionResp.getInt("_sid") ?: 0L) and 0xFFFFFFFFL
                    sessionId = (remoteSid shl 32) or localSid

                    // Negotiate TVRC v1.2 when supported; fall back to legacy HID commands otherwise.
                    tvrcMode = try {
                        newTransport.sendRequest(
                            identifier = "TVRCSessionStart",
                            content = opackDict("ProtocolVersionKey" to OpackString("1.2")),
                        )
                        true
                    } catch (e: CompanionCommandException) {
                        false
                    }

                    // Register for state/media events.
                    newTransport.sendEvent(
                        identifier = "_interest",
                        content = opackDict(
                            "_regEvents" to opackArray(
                                OpackString("_iMC"),
                                OpackString("MediaControlStatus"),
                                OpackString("SystemStatus"),
                                OpackString("TVSystemStatus"),
                                OpackString("NowPlayingInfo"),
                            ),
                        ),
                    )

                    // Start Remote Text Input monitoring (non-fatal).
                    try {
                        val tiResp = newTransport.sendRequest("_tiStart", opackDict())
                        tiResp.getBytes("_tiD")?.let { applyTextInputPayload(it, active = true) }
                    } catch (_: CompanionCommandException) {
                        // Non-fatal if device does not support or has no active text input.
                    }

                    // Fetch initial attention state (non-fatal).
                    try {
                        refreshAttentionStateWith(newTransport)
                    } catch (_: CompanionCommandException) {
                        // Non-fatal.
                    }

                    touchSessionOpen = false
                    _connectionState.value = ConnectionState.Connected
                } catch (e: CancellationException) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        disconnectLocked()
                    }
                    throw e
                } catch (e: PairingException.AuthenticationFailed) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        disconnectLocked(updateState = false)
                    }
                    _connectionState.value = ConnectionState.Error(
                        message = e.message ?: "Authentication failed",
                        requiresRepair = true,
                    )
                    throw e
                } catch (e: Exception) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        disconnectLocked(updateState = false)
                    }
                    _connectionState.value = ConnectionState.Error(
                        message = e.message ?: "Connection failed",
                        requiresRepair = false,
                    )
                    throw e
                }
            }
        }
    }

    override suspend fun disconnect() {
        lifecycleMutex.withLock {
            withContext(NonCancellable + Dispatchers.IO) {
                disconnectLocked(updateState = true)
            }
        }
    }

    private fun disconnectLocked(updateState: Boolean = true) {
        intentionalDisconnect = true
        eventJob?.cancel()
        eventJob = null
        transport?.close()
        transport = null
        touchSessionOpen = false
        sessionId = 0L
        tvrcMode = false
        currentSessionUuid = null
        _textInputState.value = TextInputState()
        if (updateState) {
            _connectionState.value = ConnectionState.Disconnected
        }
    }

    override suspend fun pressButton(cmd: HidCommand) {
        inputMutex.withLock {
            val t = requireTransport()
            if (cmd.isArrow) {
                closeTouchSessionIfOpenLocked(t)
            }
            sendHidButtonLocked(t, cmd, BUTTON_STATE_DOWN)
            sendHidButtonLocked(t, cmd, BUTTON_STATE_UP)
        }
    }

    override suspend fun holdButton(cmd: HidCommand, durationMs: Long) {
        inputMutex.withLock {
            val t = requireTransport()
            if (cmd.isArrow) {
                closeTouchSessionIfOpenLocked(t)
            }
            sendHidButtonLocked(t, cmd, BUTTON_STATE_DOWN)
            try {
                delay(durationMs.coerceAtLeast(0L))
            } finally {
                withContext(NonCancellable) {
                    if (!t.isClosed) {
                        try {
                            sendHidButtonLocked(t, cmd, BUTTON_STATE_UP)
                        } catch (_: Exception) {
                            // Best-effort release if socket dropped during hold.
                        }
                    }
                }
            }
        }
    }

    override suspend fun buttonDown(cmd: HidCommand) {
        inputMutex.withLock {
            val t = requireTransport()
            if (cmd.isArrow) {
                closeTouchSessionIfOpenLocked(t)
            }
            sendHidButtonLocked(t, cmd, BUTTON_STATE_DOWN)
        }
    }

    override suspend fun buttonUp(cmd: HidCommand) {
        inputMutex.withLock {
            val t = requireTransport()
            sendHidButtonLocked(t, cmd, BUTTON_STATE_UP)
        }
    }

    override suspend fun doubleTapButton(cmd: HidCommand) {
        inputMutex.withLock {
            val t = requireTransport()
            if (cmd.isArrow) {
                closeTouchSessionIfOpenLocked(t)
            }
            sendHidButtonLocked(t, cmd, BUTTON_STATE_DOWN)
            sendHidButtonLocked(t, cmd, BUTTON_STATE_UP)
            delay(DOUBLE_TAP_GAP_MS)
            sendHidButtonLocked(t, cmd, BUTTON_STATE_DOWN)
            sendHidButtonLocked(t, cmd, BUTTON_STATE_UP)
        }
    }

    override suspend fun sendTouch(x: Float, y: Float, phase: TouchPhase) {
        inputMutex.withLock {
            val t = requireTransport()
            ensureTouchSessionOpenLocked(t)
            sendTouchEventLocked(t, x, y, phase)
        }
    }

    override suspend fun sendSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
    ) {
        val steps = SWIPE_STEPS
        val stepDelayMs = if (durationMs > 0L) durationMs / steps else 0L
        inputMutex.withLock {
            val t = requireTransport()
            ensureTouchSessionOpenLocked(t)
            sendTouchEventLocked(t, startX, startY, TouchPhase.Began)
            for (i in 1 until steps) {
                if (stepDelayMs > 0L) delay(stepDelayMs)
                val frac = i.toFloat() / steps.toFloat()
                val cx = startX + (endX - startX) * frac
                val cy = startY + (endY - startY) * frac
                sendTouchEventLocked(t, cx, cy, TouchPhase.Moved)
            }
            if (stepDelayMs > 0L) delay(stepDelayMs)
            sendTouchEventLocked(t, endX, endY, TouchPhase.Ended)
        }
    }

    override suspend fun skipBy(seconds: Double) {
        val t = requireTransport()
        t.sendRequest(
            identifier = "_mcc",
            content = opackDict(
                "_mcc" to OpackInt(MediaControlCommand.SkipBy.value.toLong()),
                "_skpS" to OpackFloat64(seconds),
                "_sid" to OpackInt(sessionId),
            ),
        )
    }

    override suspend fun toggleCaptions() {
        val t = requireTransport()
        val status = t.sendRequest(
            identifier = "_mcc",
            content = opackDict(
                "_mcc" to OpackInt(MediaControlCommand.GetCaptions.value.toLong()),
                "_sid" to OpackInt(sessionId),
            ),
        )
        val currentlyEnabled = status.getBool("_cap")
            ?: (status.getInt("_cap")?.let { it != 0L })
            ?: false
        t.sendRequest(
            identifier = "_mcc",
            content = opackDict(
                "_mcc" to OpackInt(MediaControlCommand.SetCaptions.value.toLong()),
                "_cap" to OpackInt(if (currentlyEnabled) 0L else 1L),
                "_sid" to OpackInt(sessionId),
            ),
        )
    }

    override suspend fun setVolume(volume: Double) {
        val t = requireTransport()
        t.sendRequest(
            identifier = "_mcc",
            content = opackDict(
                "_mcc" to OpackInt(MediaControlCommand.SetVolume.value.toLong()),
                "_vol" to OpackFloat64(volume.coerceIn(0.0, 1.0)),
                "_sid" to OpackInt(sessionId),
            ),
        )
    }

    override suspend fun wake() {
        pressButton(HidCommand.Wake)
    }

    override suspend fun sleep() {
        pressButton(HidCommand.Sleep)
    }

    override suspend fun fetchApps(): List<LaunchableApp> {
        val t = requireTransport()
        val resp = t.sendRequest(
            identifier = "FetchLaunchableApplicationsEvent",
            content = opackDict(),
        )
        return resp.entries.entries.mapNotNull { (k, v) ->
            val bundleId = (k as? OpackString)?.value
            val name = (v as? OpackString)?.value
            if (bundleId != null && name != null) {
                LaunchableApp(bundleId = bundleId, name = name)
            } else {
                null
            }
        }.sortedBy { it.name.lowercase() }
    }

    override suspend fun launchApp(bundleId: String) {
        val t = requireTransport()
        t.sendRequest(
            identifier = "_launchApp",
            content = opackDict(
                "_bundleID" to OpackString(bundleId),
                "_sid" to OpackInt(sessionId),
            ),
        )
    }

    override suspend fun setText(text: String, submit: Boolean) {
        val t = requireTransport()
        var uuid = currentSessionUuid
        if (uuid == null) {
            try {
                val tiResp = t.sendRequest("_tiStart", opackDict())
                tiResp.getBytes("_tiD")?.let { applyTextInputPayload(it, active = true) }
                uuid = currentSessionUuid
            } catch (_: CompanionCommandException) {
                // Fall through to error below.
            }
        }
        val activeUuid = uuid ?: throw IllegalStateException("No active Remote Text Input session")

        sendTiCommand(t, RtiKeyboardCodec.clearTextPayload(activeUuid))
        if (text.isNotEmpty()) {
            sendTiCommand(t, RtiKeyboardCodec.insertTextPayload(activeUuid, text))
        }
        if (submit) {
            sendTiCommand(t, RtiKeyboardCodec.insertTextPayload(activeUuid, "\n"))
        }
    }

    override suspend fun refreshAttentionState() {
        val t = requireTransport()
        refreshAttentionStateWith(t)
    }

    private suspend fun refreshAttentionStateWith(t: CompanionTransport) {
        val resp = t.sendRequest(
            identifier = "FetchAttentionState",
            content = opackDict(),
        )
        val stateCode = resp.getInt("state") ?: return
        _attentionState.value = AttentionState.fromCode(stateCode.toInt())
    }

    private suspend fun sendTiCommand(t: CompanionTransport, payload: ByteArray) {
        t.sendRequest(
            identifier = "_tiC",
            content = opackDict("_tiD" to OpackBytes(payload)),
        )
    }

    private suspend fun sendHidButtonLocked(t: CompanionTransport, cmd: HidCommand, state: Long) {
        if (tvrcMode) {
            t.sendRequest(
                identifier = "HIDCommand",
                content = opackDict(
                    "HIDCommand" to OpackInt(cmd.value.toLong()),
                    "HIDButtonState" to OpackInt(state),
                    "_sid" to OpackInt(sessionId),
                ),
            )
        } else {
            t.sendRequest(
                identifier = "_hidC",
                content = opackDict(
                    "_hidC" to OpackInt(cmd.value.toLong()),
                    "_hBtS" to OpackInt(state),
                    "_sid" to OpackInt(sessionId),
                ),
            )
        }
    }

    private suspend fun ensureTouchSessionOpenLocked(t: CompanionTransport) {
        if (touchSessionOpen) return
        if (tvrcMode) {
            t.sendRequest(
                identifier = "HIDTouchStart",
                content = opackDict(
                    "TouchFlags" to OpackInt(0),
                    "Height" to OpackInt(TOUCH_SURFACE_SIZE.toLong()),
                    "Width" to OpackInt(TOUCH_SURFACE_SIZE.toLong()),
                    "_sid" to OpackInt(sessionId),
                ),
            )
        } else {
            t.sendRequest(
                identifier = "_touchStart",
                content = opackDict(
                    "_height" to OpackFloat64(TOUCH_SURFACE_SIZE.toDouble()),
                    "_tFl" to OpackInt(0),
                    "_width" to OpackFloat64(TOUCH_SURFACE_SIZE.toDouble()),
                    "_sid" to OpackInt(sessionId),
                ),
            )
        }
        touchSessionOpen = true
    }

    private suspend fun closeTouchSessionIfOpenLocked(t: CompanionTransport) {
        if (!touchSessionOpen) return
        val identifier = if (tvrcMode) "HIDTouchStop" else "_touchStop"
        t.sendRequest(
            identifier = identifier,
            content = opackDict("_sid" to OpackInt(sessionId)),
        )
        touchSessionOpen = false
    }

    private suspend fun sendTouchEventLocked(t: CompanionTransport, x: Float, y: Float, phase: TouchPhase) {
        if (tvrcMode) {
            t.sendRequest(
                identifier = "HIDTouch",
                content = opackDict(
                    "X" to OpackFloat64(x.toDouble()),
                    "Y" to OpackFloat64(y.toDouble()),
                    "Phase" to OpackInt(phase.tvrcCode.toLong()),
                    "Timestamp" to OpackInt(System.nanoTime()),
                    "_sid" to OpackInt(sessionId),
                ),
            )
        } else {
            t.sendRequest(
                identifier = "_hidT",
                content = opackDict(
                    "_cx" to OpackFloat64(x.toDouble()),
                    "_cy" to OpackFloat64(y.toDouble()),
                    "_tPh" to OpackInt(phase.legacyCode.toLong()),
                    "_tMs" to OpackInt(System.currentTimeMillis()),
                    "_sid" to OpackInt(sessionId),
                ),
            )
        }
    }

    private fun handleEvent(event: CompanionEvent) {
        when (event.identifier) {
            "_iMC", "MediaControlStatus" -> {
                event.content.getInt("_mcF")?.let { _mediaControlFlags.value = it }
            }
            "SystemStatus", "TVSystemStatus" -> {
                val code = event.content.getInt("state") ?: event.content.getInt("attentionState")
                if (code != null) {
                    _attentionState.value = AttentionState.fromCode(code.toInt())
                }
            }
            "_tiStarted" -> {
                val payload = event.content.getBytes("_tiD")
                if (payload != null) {
                    applyTextInputPayload(payload, active = true)
                } else {
                    _textInputState.value = _textInputState.value.copy(active = true)
                }
            }
            "_tiStopped" -> {
                currentSessionUuid = null
                _textInputState.value = TextInputState(active = false, text = "", title = null)
            }
            "_tiD", "_tiUpdate" -> {
                event.content.getBytes("_tiD")?.let { applyTextInputPayload(it, active = true) }
            }
        }
    }

    private fun applyTextInputPayload(bplist: ByteArray, active: Boolean) {
        val parsed = RtiKeyboardCodec.parseTextInputData(bplist) ?: return
        if (parsed.sessionUuid != null) {
            currentSessionUuid = parsed.sessionUuid
        }
        _textInputState.value = TextInputState(
            active = active,
            text = parsed.text,
            title = parsed.title,
        )
    }

    private fun requireTransport(): CompanionTransport {
        val t = transport
        if (t == null || t.isClosed) {
            throw PairingException.ConnectionFailed("Not connected to Apple TV")
        }
        return t
    }

    private fun generateLocalSid(): Long {
        while (true) {
            val raw = ByteBuffer.wrap(HapCrypto.randomBytes(4)).int.toLong() and 0xFFFFFFFFL
            if (raw != 0L) return raw
        }
    }

    companion object {
        private const val BUTTON_STATE_DOWN = 1L
        private const val BUTTON_STATE_UP = 2L
        private const val TOUCH_SURFACE_SIZE = 1000
        private const val DOUBLE_TAP_GAP_MS = 100L
        private const val SWIPE_STEPS = 8
    }
}
