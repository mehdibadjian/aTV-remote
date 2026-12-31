package com.atvremote.core.airplay

import com.atvremote.core.protocol.companion.HapCredentials
import com.atvremote.core.protocol.crypto.HapCrypto
import com.atvremote.core.protocol.crypto.toHex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class AirPlayClient : AirPlayController {
    private val lifecycleMutex = Mutex()
    private val pollScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _connectionState = MutableStateFlow<AirPlayConnectionState>(AirPlayConnectionState.Disconnected)
    override val connectionState: StateFlow<AirPlayConnectionState> = _connectionState.asStateFlow()

    private val _playbackInfo = MutableStateFlow(AirPlayPlaybackInfo())
    override val playbackInfo: StateFlow<AirPlayPlaybackInfo> = _playbackInfo.asStateFlow()

    @Volatile
    private var activeConnection: AirPlayHttpConnection? = null

    @Volatile
    private var activeSessionId: String? = null

    @Volatile
    private var activeHost: String? = null

    @Volatile
    private var activeClientName: String = "aTV Remote"

    @Volatile
    private var activeSharedSecret: ByteArray? = null

    @Volatile
    private var activeServerInfo: AirPlayServerInfo? = null

    @Volatile
    private var pollJob: Job? = null

    @Volatile
    private var feedbackJob: Job? = null

    @Volatile
    private var timingServer: AirPlayTimingServer? = null

    @Volatile
    private var eventChannel: AirPlayEventChannel? = null

    @Volatile
    private var playQueueActive: Boolean = false

    @Volatile
    private var playQueueUnsupported: Boolean = false

    @Volatile
    private var playQueueStreamId: Long? = null

    @Volatile
    private var activePlayQueueItemUuid: String? = null

    private val cseq = AtomicInteger(1)
    private val messageIdCounter = AtomicLong(1L)
    private val pendingInfoWaiters = ConcurrentHashMap<Long, CompletableDeferred<Map<String, Any?>>>()
    private val removalLock = Any()
    private var pendingRemovalUuid: String? = null
    private var pendingRemovalAck: CompletableDeferred<Unit>? = null

    @Volatile
    private var dacpId: String = randomDacpId()

    @Volatile
    private var activeRemote: String = randomUint32String()

    @Volatile
    private var rtspSessionId: String = randomUint32String()

    @Volatile
    private var senderDeviceId: String = randomLocallyAdministeredMac()

    override suspend fun connect(
        host: String,
        port: Int,
        credentials: HapCredentials?,
        preferTransient: Boolean,
        password: String?,
        clientName: String,
    ): AirPlayServerInfo? = lifecycleMutex.withLock {
        tearDownPlayQueue(sendTeardown = false)
        activeConnection?.closeAsync()
        resetSessionState()
        _playbackInfo.value = AirPlayPlaybackInfo()
        _connectionState.value = AirPlayConnectionState.Connecting

        val sessionId = UUID.randomUUID().toString().uppercase(Locale.US)
        val conn = AirPlayHttpConnection()

        try {
            conn.connect(host, port)
            var encrypted = false
            var sharedSecret: ByteArray? = null
            var infoBytes: ByteArray? = null

            if (credentials != null) {
                val auth = AirPlayAuthenticator.performPairVerifySession(conn, credentials)
                conn.enableEncryption(auth.controlCipher)
                sharedSecret = auth.sharedSecret
                encrypted = true
            } else {
                val probe = probeServerInfo(conn, sessionId)
                val authChallengeStatus = probe.statusCode in AUTH_REQUIRED_STATUS_CODES
                val probedServerInfo = probe.body
                    .takeIf { probe.statusCode in 200..299 && it.isNotEmpty() }
                    ?.let { runCatching { AirPlayPlistCodec.parseServerInfo(it) }.getOrNull() }

                if (probe.statusCode !in 200..299 && !authChallengeStatus && probe.statusCode != 404) {
                    throw AirPlayException.HttpError(
                        probe.statusCode,
                        "AirPlay probe failed with HTTP ${probe.statusCode} ${probe.reason}".trim(),
                    )
                }

                if (probe.statusCode in 200..299) {
                    infoBytes = probe.body
                }

                val needsHapUpgrade = authChallengeStatus || (probedServerInfo?.requiresHapEncryption == true)
                if (needsHapUpgrade) {
                    if (!preferTransient) {
                        throw AirPlayException.PinRequired("AirPlay authentication required")
                    }
                    try {
                        val auth = AirPlayAuthenticator.performTransientPairSetupSession(
                            conn = conn,
                            pin = password ?: "3939",
                            clientName = clientName,
                        )
                        conn.enableEncryption(auth.controlCipher)
                        sharedSecret = auth.sharedSecret
                        encrypted = true
                    } catch (e: AirPlayException.InvalidPin) {
                        throw AirPlayException.PinRequired(e.message ?: "AirPlay PIN required")
                    } catch (e: AirPlayException.AuthenticationFailed) {
                        throw AirPlayException.PinRequired(e.message ?: "AirPlay PIN required")
                    } catch (e: AirPlayException.HttpError) {
                        if (e.statusCode in AUTH_REQUIRED_STATUS_CODES) {
                            throw AirPlayException.PinRequired("AirPlay PIN required (HTTP ${e.statusCode})")
                        }
                        if (e.statusCode == 404 && !authChallengeStatus) {
                            // Legacy receiver that advertises features without /pair-setup; stay unencrypted.
                        } else {
                            throw e
                        }
                    }
                }
            }

            if (infoBytes == null) {
                val infoResp = fetchServerInfoResponse(conn, sessionId)
                if (infoResp.statusCode in 200..299) {
                    infoBytes = infoResp.body
                } else if (infoResp.statusCode in AUTH_REQUIRED_STATUS_CODES) {
                    throw AirPlayException.PinRequired("AirPlay authentication required")
                } else if (infoResp.statusCode != 404) {
                    throw AirPlayException.HttpError(
                        infoResp.statusCode,
                        "Failed to fetch AirPlay server info: HTTP ${infoResp.statusCode}",
                    )
                }
            }

            val serverInfo = infoBytes?.takeIf { it.isNotEmpty() }?.let { AirPlayPlistCodec.parseServerInfo(it) }
            activeConnection = conn
            activeSessionId = sessionId
            activeHost = host
            activeClientName = clientName
            activeSharedSecret = sharedSecret
            activeServerInfo = serverInfo
            cseq.set(1)
            messageIdCounter.set(1L)
            dacpId = randomDacpId()
            activeRemote = randomUint32String()
            rtspSessionId = randomUint32String()
            senderDeviceId = randomLocallyAdministeredMac()
            playQueueUnsupported = false
            _connectionState.value = AirPlayConnectionState.Connected(serverInfo = serverInfo, encrypted = encrypted)
            serverInfo
        } catch (e: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { conn.closeAsync() }
            _connectionState.value = AirPlayConnectionState.Disconnected
            throw e
        } catch (e: AirPlayException.PinRequired) {
            withContext(NonCancellable + Dispatchers.IO) { conn.closeAsync() }
            _connectionState.value = AirPlayConnectionState.PinRequired(host, port)
            throw e
        } catch (e: AirPlayException) {
            withContext(NonCancellable + Dispatchers.IO) { conn.closeAsync() }
            _connectionState.value = AirPlayConnectionState.Error(
                message = e.message ?: "AirPlay connection failed",
                requiresPin = e is AirPlayException.InvalidPin,
            )
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable + Dispatchers.IO) { conn.closeAsync() }
            val message = e.message ?: "AirPlay connection failed"
            _connectionState.value = AirPlayConnectionState.Error(message)
            throw AirPlayException.ConnectionFailed(message, e)
        }
    }

    override suspend fun beginPinPairing(
        host: String,
        port: Int,
        clientName: String,
    ): AirPlayPinSession {
        val conn = AirPlayHttpConnection()
        return try {
            conn.connect(host, port)
            AirPlayAuthenticator.beginPersistentPinPairing(conn, clientName)
        } catch (e: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { conn.closeAsync() }
            throw e
        } catch (e: AirPlayException) {
            withContext(NonCancellable + Dispatchers.IO) { conn.closeAsync() }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable + Dispatchers.IO) { conn.closeAsync() }
            throw AirPlayException.ConnectionFailed(e.message ?: "Failed to start PIN pairing", e)
        }
    }

    override suspend fun playUrl(url: String, startPositionFraction: Double) {
        val (conn, sessionId) = requireSession()
        val serverInfo = activeServerInfo
        val canTryPlayQueue = activeSharedSecret != null &&
            !playQueueUnsupported &&
            (serverInfo == null || serverInfo.supportsAirPlay2PlayQueue)

        if (canTryPlayQueue && ensurePlayQueueSession(conn, sessionId)) {
            playUrlOverPlayQueue(conn, sessionId, url)
            return
        }

        val headers = baseMediaHeaders(sessionId) + ("Content-Type" to CONTENT_TYPE_BPLIST)
        val bplistBody = AirPlayPlistCodec.encodePlayBplist(url, startPositionFraction)
        var resp = conn.request("POST", "/play", headers = headers, body = bplistBody)
        if (resp.statusCode in FALLBACK_PLAY_STATUS_CODES) {
            val textHeaders = baseMediaHeaders(sessionId) + ("Content-Type" to "text/parameters")
            val textBody = AirPlayPlistCodec.encodePlayTextParameters(url, startPositionFraction)
            resp = conn.request("POST", "/play", headers = textHeaders, body = textBody)
        }
        ensureSuccess(resp, "POST /play")
        _playbackInfo.value = AirPlayPlaybackInfo(
            rate = 1.0,
            readyToPlay = true,
            playbackBufferEmpty = false,
            playbackLikelyToKeepUp = true,
            finished = false,
        )
        startLegacyPolling()
    }

    override suspend fun castPhoto(
        jpegBytes: ByteArray,
        assetKey: String,
        transition: AirPlayPhotoTransition,
    ) {
        val (conn, sessionId) = requireSession()
        val headers = baseMediaHeaders(sessionId) + mapOf(
            "X-Apple-AssetKey" to assetKey,
            "X-Apple-Transition" to transition.wireValue,
            "Content-Type" to "image/jpeg",
        )
        val resp = conn.request("PUT", "/photo", headers = headers, body = jpegBytes)
        ensureSuccess(resp, "PUT /photo")
    }

    override suspend fun setRate(rate: Double) {
        val (conn, sessionId) = requireSession()
        if (playQueueActive && playQueueStreamId != null) {
            val resp = sendPlayQueueCommand(
                conn = conn,
                sessionId = sessionId,
                command = mapOf("type" to "setRate", "rate" to rate),
            )
            ensureSuccess(resp, "POST /command setRate")
            _playbackInfo.value = _playbackInfo.value.copy(rate = rate.coerceAtLeast(0.0))
            return
        }
        val formatted = String.format(Locale.US, "%.6f", rate)
        val resp = conn.request("POST", "/rate?value=$formatted", headers = baseMediaHeaders(sessionId))
        ensureSuccess(resp, "POST /rate")
    }

    override suspend fun play() {
        setRate(1.0)
    }

    override suspend fun pause() {
        setRate(0.0)
    }

    override suspend fun scrub(positionSeconds: Double) {
        val (conn, sessionId) = requireSession()
        if (playQueueActive && playQueueStreamId != null) {
            val itemUuid = activePlayQueueItemUuid
                ?: throw AirPlayException.ProtocolError("No active AirPlay play-queue item to seek")
            val command = linkedMapOf<String, Any>(
                "type" to "seek",
                "kind" to "request",
                "messageID" to messageIdCounter.getAndIncrement(),
                "item" to mapOf("uuid" to itemUuid),
                "time" to AirPlayPlistCodec.cmTime(positionSeconds),
            )
            val resp = sendPlayQueueCommand(conn, sessionId, command)
            ensureSuccess(resp, "POST /command seek")
            _playbackInfo.value = _playbackInfo.value.copy(
                positionSeconds = positionSeconds.coerceAtLeast(0.0),
                finished = false,
            )
            return
        }
        val formatted = String.format(Locale.US, "%.6f", positionSeconds)
        val resp = conn.request("POST", "/scrub?position=$formatted", headers = baseMediaHeaders(sessionId))
        ensureSuccess(resp, "POST /scrub")
    }

    override suspend fun stop() {
        stopPolling()
        val (conn, sessionId) = requireSession()
        if (playQueueActive && playQueueStreamId != null) {
            val itemUuid = activePlayQueueItemUuid
            activePlayQueueItemUuid = null
            if (itemUuid != null) {
                val resp = sendPlayQueueCommand(
                    conn = conn,
                    sessionId = sessionId,
                    command = mapOf(
                        "type" to "removePlayQueueItem",
                        "item" to mapOf("uuid" to itemUuid),
                    ),
                )
                _playbackInfo.value = AirPlayPlaybackInfo()
                ensureSuccess(resp, "POST /command removePlayQueueItem")
            } else {
                val resp = sendPlayQueueCommand(
                    conn = conn,
                    sessionId = sessionId,
                    command = mapOf("type" to "stop"),
                )
                _playbackInfo.value = AirPlayPlaybackInfo()
                ensureSuccess(resp, "POST /command stop")
            }
            return
        }
        val resp = conn.request("POST", "/stop", headers = baseMediaHeaders(sessionId))
        _playbackInfo.value = AirPlayPlaybackInfo()
        ensureSuccess(resp, "POST /stop")
    }

    override suspend fun fetchPlaybackInfo(): AirPlayPlaybackInfo {
        val (conn, sessionId) = requireSession()
        if (playQueueActive && playQueueStreamId != null) {
            val msgId = messageIdCounter.getAndIncrement()
            val waiter = CompletableDeferred<Map<String, Any?>>()
            pendingInfoWaiters[msgId] = waiter
            try {
                val resp = sendPlayQueueCommand(
                    conn = conn,
                    sessionId = sessionId,
                    command = linkedMapOf(
                        "type" to "playbackInfo",
                        "kind" to "request",
                        "messageID" to msgId,
                    ),
                )
                ensureSuccess(resp, "POST /command playbackInfo")
                withTimeoutOrNull(PLAYBACK_INFO_WAIT_MS) {
                    waiter.await()
                }
                return _playbackInfo.value
            } finally {
                pendingInfoWaiters.remove(msgId)
            }
        }
        var resp = conn.request("GET", "/playback-info", headers = baseMediaHeaders(sessionId))
        if (resp.statusCode == 404) {
            resp = conn.request("GET", "/scrub", headers = baseMediaHeaders(sessionId))
        }
        ensureSuccess(resp, "GET /playback-info")
        val parsed = AirPlayPlistCodec.parsePlaybackInfo(resp.body)
        _playbackInfo.value = parsed
        return parsed
    }

    override suspend fun disconnect() = lifecycleMutex.withLock {
        tearDownPlayQueue(sendTeardown = true)
        val conn = activeConnection
        resetSessionState()
        conn?.closeAsync()
        _playbackInfo.value = AirPlayPlaybackInfo()
        _connectionState.value = AirPlayConnectionState.Disconnected
    }

    private suspend fun ensurePlayQueueSession(
        conn: AirPlayHttpConnection,
        sessionId: String,
    ): Boolean {
        val existingChannel = eventChannel
        if (playQueueActive && playQueueStreamId != null && existingChannel != null && !existingChannel.isClosed) {
            return true
        }
        tearDownPlayQueue(sendTeardown = false)

        val sharedSecret = activeSharedSecret ?: return false
        val host = activeHost ?: return false
        val uri = rtspUri(conn)

        var newTiming: AirPlayTimingServer? = null
        var newEvents: AirPlayEventChannel? = null
        try {
            val timing = AirPlayTimingServer()
            val timingPort = withContext(Dispatchers.IO) {
                timing.start(conn.localInetAddress)
            }
            newTiming = timing

            val sessionSetupBody = linkedMapOf<String, Any>(
                "deviceID" to senderDeviceId,
                "sessionUUID" to sessionId,
                "sessionCorrelationUUID" to UUID.randomUUID().toString().uppercase(Locale.US),
                "timingPort" to timingPort,
                "timingProtocol" to "NTP",
                "isMultiSelectAirPlay" to true,
                "groupContainsGroupLeader" to false,
                "macAddress" to senderDeviceId,
                "model" to "iPhone14,3",
                "name" to activeClientName,
                "osBuildVersion" to "20F66",
                "osName" to "iPhone OS",
                "osVersion" to "16.5",
                "senderSupportsRelay" to false,
                "sourceVersion" to "690.7.1",
                "statsCollectionEnabled" to false,
            )

            val setupResp = conn.request(
                method = "SETUP",
                path = uri,
                headers = rtspHeaders(mapOf("Content-Type" to CONTENT_TYPE_BPLIST)),
                body = AirPlayPlistCodec.encodeBplistDict(sessionSetupBody),
                protocol = RTSP_PROTOCOL,
            )
            if (setupResp.statusCode in PLAY_QUEUE_UNSUPPORTED_STATUS_CODES) {
                withContext(NonCancellable + Dispatchers.IO) { timing.close() }
                newTiming = null
                playQueueUnsupported = true
                return false
            }
            ensureSuccess(setupResp, "RTSP SETUP")

            val setupDict = AirPlayPlistCodec.decodePlistDict(setupResp.body)
            val eventPort = (setupDict["eventPort"] as? Number)?.toInt()
                ?: throw AirPlayException.ProtocolError("Missing eventPort in AirPlay 2 SETUP response")

            val events = AirPlayEventChannel()
            events.connect(
                host = host,
                port = eventPort,
                sharedSecret = sharedSecret,
                onEvent = ::handlePlayQueueEvent,
                onClosed = {
                    if (eventChannel === events) {
                        playQueueActive = false
                        playQueueStreamId = null
                        activePlayQueueItemUuid = null
                        feedbackJob?.cancel()
                        feedbackJob = null
                        stopPolling()
                        cancelPendingWaiters()
                    }
                },
            )
            newEvents = events
            timingServer = timing
            eventChannel = events

            startFeedbackLoop(conn)

            // Informational /info over RTSP; receivers that reject or omit it are still valid.
            runCatching {
                conn.request("GET", "/info", headers = rtspHeaders(), protocol = RTSP_PROTOCOL)
            }

            val recordResp = conn.request(
                method = "RECORD",
                path = uri,
                headers = rtspHeaders(),
                protocol = RTSP_PROTOCOL,
            )
            ensureSuccess(recordResp, "RTSP RECORD")

            val streamSetupBody = mapOf(
                "streams" to listOf(
                    mapOf(
                        "clientUUID" to UUID.randomUUID().toString().uppercase(Locale.US),
                        "clientTypeUUID" to REMOTE_CONTROL_CLIENT_TYPE_UUID,
                        "channelID" to "$senderDeviceId-RCS-1",
                        "controlType" to 1L,
                        "type" to 130L,
                    ),
                ),
            )
            val streamResp = conn.request(
                method = "SETUP",
                path = uri,
                headers = rtspHeaders(mapOf("Content-Type" to CONTENT_TYPE_BPLIST)),
                body = AirPlayPlistCodec.encodeBplistDict(streamSetupBody),
                protocol = RTSP_PROTOCOL,
            )
            ensureSuccess(streamResp, "RTSP SETUP stream 130")

            val streamDict = AirPlayPlistCodec.decodePlistDict(streamResp.body)
            val streams = streamDict["streams"] as? List<*>
            val firstStream = streams?.firstOrNull() as? Map<*, *>
            val streamId = (firstStream?.get("streamID") as? Number)?.toLong()
                ?: throw AirPlayException.ProtocolError("Missing streamID in AirPlay 2 stream-130 SETUP response")

            playQueueStreamId = streamId
            playQueueActive = true
            return true
        } catch (e: CancellationException) {
            cleanupFailedPlayQueueSetup(newEvents, newTiming)
            throw e
        } catch (e: Exception) {
            cleanupFailedPlayQueueSetup(newEvents, newTiming)
            throw e
        }
    }

    private suspend fun cleanupFailedPlayQueueSetup(
        events: AirPlayEventChannel?,
        timing: AirPlayTimingServer?,
    ) {
        feedbackJob?.cancel()
        feedbackJob = null
        playQueueActive = false
        playQueueStreamId = null
        activePlayQueueItemUuid = null
        if (eventChannel === events) eventChannel = null
        if (timingServer === timing) timingServer = null
        cancelPendingWaiters()
        withContext(NonCancellable + Dispatchers.IO) {
            events?.close()
            timing?.close()
        }
    }

    private suspend fun playUrlOverPlayQueue(
        conn: AirPlayHttpConnection,
        sessionId: String,
        url: String,
    ) {
        if (activePlayQueueItemUuid != null) {
            removeActivePlayQueueItem(conn, sessionId)
        }

        val itemUuid = UUID.randomUUID().toString().uppercase(Locale.US)
        val pathNoQuery = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        val isHls = pathNoQuery.endsWith(".m3u8") || pathNoQuery.endsWith(".m3u")
        val mediaType = if (isHls) "streaming" else "file"

        val item = linkedMapOf<String, Any>(
            "uuid" to itemUuid,
            "Content-Location" to url,
            "mediaType" to mediaType,
            "playbackRestrictions" to 0L,
            "referenceRestrictions" to 3L,
            "supportsIntegratedTimeline" to false,
            "allowedCommonMediaClientDataKeys" to 0L,
            "snapTimeToPausePlayback" to false,
            "clientBundleID" to "com.atvremote.app",
        )
        if (isHls) {
            item["timeToPausePlayback"] = AirPlayPlistCodec.invalidCmTime()
            item["timeToPauseBuffering"] = AirPlayPlistCodec.invalidCmTime()
        } else {
            item["Start-Position"] = AirPlayPlistCodec.cmTime(0.0)
        }

        val commands = listOf(
            linkedMapOf<String, Any?>(
                "type" to "insertPlayQueueItem",
                "item" to item,
            ),
            linkedMapOf<String, Any?>(
                "type" to "setProperty",
                "property" to "isInterestedInDateRange",
                "value" to true,
                "item" to mapOf("uuid" to itemUuid),
            ),
            linkedMapOf<String, Any?>(
                "type" to "setProperty",
                "property" to "actionAtItemEnd",
                "value" to 1L,
            ),
            linkedMapOf<String, Any?>(
                "type" to "setRate",
                "rate" to 1.0,
            ),
        )

        for (command in commands) {
            val type = command["type"] as? String ?: "command"
            val resp = sendPlayQueueCommand(conn, sessionId, command)
            ensureSuccess(resp, "POST /command $type")
        }

        activePlayQueueItemUuid = itemUuid
        _playbackInfo.value = AirPlayPlaybackInfo(
            rate = 1.0,
            readyToPlay = true,
            playbackBufferEmpty = false,
            playbackLikelyToKeepUp = true,
        )
        startPlayQueuePolling()
    }

    private suspend fun removeActivePlayQueueItem(
        conn: AirPlayHttpConnection,
        sessionId: String,
    ) {
        val itemUuid = activePlayQueueItemUuid ?: return
        val ack = CompletableDeferred<Unit>()
        synchronized(removalLock) {
            pendingRemovalUuid = itemUuid
            pendingRemovalAck = ack
        }
        try {
            runCatching {
                sendPlayQueueCommand(
                    conn = conn,
                    sessionId = sessionId,
                    command = mapOf(
                        "type" to "removePlayQueueItem",
                        "item" to mapOf("uuid" to itemUuid),
                    ),
                )
            }
            withTimeoutOrNull(REMOVE_ACK_WAIT_MS) {
                ack.await()
            }
        } finally {
            synchronized(removalLock) {
                if (pendingRemovalUuid == itemUuid) {
                    pendingRemovalUuid = null
                    pendingRemovalAck = null
                }
            }
            if (activePlayQueueItemUuid == itemUuid) {
                activePlayQueueItemUuid = null
            }
        }
    }

    private suspend fun sendPlayQueueCommand(
        conn: AirPlayHttpConnection,
        sessionId: String,
        command: Map<String, Any?>,
    ): AirPlayHttpResponse {
        val streamId = playQueueStreamId
            ?: throw AirPlayException.ProtocolError("AirPlay 2 control stream is not initialized")
        val body = AirPlayPlistCodec.encodeCommandEnvelope(command)
        return conn.request(
            method = "POST",
            path = "/command",
            headers = commandHeaders(sessionId, streamId),
            body = body,
            protocol = "HTTP/1.1",
        )
    }

    private fun handlePlayQueueEvent(event: Map<String, Any?>) {
        val ackToComplete: CompletableDeferred<Unit>? = synchronized(removalLock) {
            val uuid = pendingRemovalUuid
            if (uuid == null) {
                null
            } else {
                val itemBeforeUuid = (event["itemBefore"] as? Map<*, *>)?.get("uuid") as? String
                val itemUuid = (event["item"] as? Map<*, *>)?.get("uuid") as? String
                val matchesBefore = itemBeforeUuid == uuid
                val matchesRemoved = event["name"] == "itemRemoved" && itemUuid == uuid
                val matchesUnnamedStop = event["type"] == "playbackState" &&
                    event["name"] == "stopped" &&
                    !hasEventItem(event)
                if (matchesBefore || matchesRemoved || matchesUnnamedStop) {
                    val ack = pendingRemovalAck
                    pendingRemovalUuid = null
                    pendingRemovalAck = null
                    ack
                } else {
                    null
                }
            }
        }
        ackToComplete?.complete(Unit)

        val currentUuid = activePlayQueueItemUuid
        val eventItemUuid = (event["item"] as? Map<*, *>)?.get("uuid") as? String
            ?: ((event["params"] as? Map<*, *>)?.get("item") as? Map<*, *>)?.get("uuid") as? String
        if (currentUuid == null || eventItemUuid == null || eventItemUuid == currentUuid) {
            _playbackInfo.value = AirPlayPlistCodec.applyPlayQueueEvent(event, _playbackInfo.value)
        }

        if (event["kind"] == "response") {
            val msgId = (event["messageID"] as? Number)?.toLong()
            if (msgId != null) {
                val infoMap = (event["info"] as? Map<*, *>)
                    ?.entries
                    ?.mapNotNull { (k, v) -> (k as? String)?.let { it to v } }
                    ?.toMap()
                    ?: emptyMap()
                pendingInfoWaiters.remove(msgId)?.complete(infoMap)
            }
        }
    }

    private fun hasEventItem(event: Map<String, Any?>): Boolean {
        for (key in listOf("item", "itemCurrent", "itemBefore")) {
            if ((event[key] as? Map<*, *>)?.get("uuid") is String) return true
        }
        if (((event["params"] as? Map<*, *>)?.get("item") as? Map<*, *>)?.get("uuid") is String) return true
        return event["uuid"] != null
    }

    private fun startFeedbackLoop(conn: AirPlayHttpConnection) {
        feedbackJob?.cancel()
        feedbackJob = pollScope.launch {
            while (isActive) {
                delay(FEEDBACK_INTERVAL_MS)
                if (activeConnection !== conn || !playQueueActive) break
                try {
                    conn.tryRequest(
                        method = "POST",
                        path = "/feedback",
                        headers = rtspHeaders(),
                        protocol = RTSP_PROTOCOL,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort keep-alive; actual failures surface on foreground requests or event EOF.
                }
            }
        }
    }

    private suspend fun tearDownPlayQueue(sendTeardown: Boolean) {
        stopPolling()
        feedbackJob?.cancel()
        feedbackJob = null

        val wasActive = playQueueActive
        val conn = activeConnection
        playQueueActive = false
        playQueueStreamId = null
        activePlayQueueItemUuid = null

        if (sendTeardown && wasActive && conn != null) {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching {
                    withTimeoutOrNull(TEARDOWN_TIMEOUT_MS) {
                        conn.tryRequest(
                            method = "TEARDOWN",
                            path = rtspUri(conn),
                            headers = rtspHeaders(mapOf("Session" to rtspSessionId)),
                            protocol = RTSP_PROTOCOL,
                        )
                    }
                }
            }
        }

        val events = eventChannel
        eventChannel = null
        val timing = timingServer
        timingServer = null
        cancelPendingWaiters()

        withContext(NonCancellable + Dispatchers.IO) {
            events?.close()
            timing?.close()
        }
    }

    private fun cancelPendingWaiters() {
        pendingInfoWaiters.values.forEach { it.cancel() }
        pendingInfoWaiters.clear()
        synchronized(removalLock) {
            pendingRemovalAck?.cancel()
            pendingRemovalAck = null
            pendingRemovalUuid = null
        }
    }

    private fun resetSessionState() {
        activeConnection = null
        activeSessionId = null
        activeHost = null
        activeSharedSecret = null
        activeServerInfo = null
        playQueueUnsupported = false
    }

    private suspend fun probeServerInfo(conn: AirPlayHttpConnection, sessionId: String): AirPlayHttpResponse {
        val resp = conn.request("GET", "/info", headers = baseMediaHeaders(sessionId))
        return if (resp.statusCode == 404) {
            conn.request("GET", "/server-info", headers = baseMediaHeaders(sessionId))
        } else {
            resp
        }
    }

    private suspend fun fetchServerInfoResponse(conn: AirPlayHttpConnection, sessionId: String): AirPlayHttpResponse {
        val resp = conn.request("GET", "/info", headers = baseMediaHeaders(sessionId))
        return if (resp.statusCode == 404) {
            conn.request("GET", "/server-info", headers = baseMediaHeaders(sessionId))
        } else {
            resp
        }
    }

    private fun startLegacyPolling() {
        stopPolling()
        pollJob = pollScope.launch {
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                if (activeConnection == null || playQueueActive) break
                try {
                    fetchPlaybackInfo()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Swallow transient polling errors safely.
                }
            }
        }
    }

    private fun startPlayQueuePolling() {
        stopPolling()
        pollJob = pollScope.launch {
            while (isActive) {
                delay(PLAY_QUEUE_POLL_INTERVAL_MS)
                if (activeConnection == null || !playQueueActive) break
                try {
                    fetchPlaybackInfo()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Swallow transient polling errors safely.
                }
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun requireSession(): Pair<AirPlayHttpConnection, String> {
        val conn = activeConnection ?: throw AirPlayException.ConnectionFailed("Not connected to an AirPlay target")
        val sessionId = activeSessionId ?: throw AirPlayException.ConnectionFailed("Missing AirPlay session ID")
        return conn to sessionId
    }

    private fun baseMediaHeaders(sessionId: String): Map<String, String> = mapOf(
        "User-Agent" to "MediaControl/1.0",
        "X-Apple-Session-ID" to sessionId,
    )

    private fun rtspHeaders(extra: Map<String, String> = emptyMap()): Map<String, String> =
        LinkedHashMap<String, String>().apply {
            put("CSeq", cseq.getAndIncrement().toString())
            put("DACP-ID", dacpId)
            put("Active-Remote", activeRemote)
            put("Client-Instance", dacpId)
            put("User-Agent", RTSP_USER_AGENT)
            putAll(extra)
        }

    private fun commandHeaders(sessionId: String, streamId: Long): Map<String, String> =
        LinkedHashMap<String, String>().apply {
            put("CSeq", cseq.getAndIncrement().toString())
            put("DACP-ID", dacpId)
            put("Active-Remote", activeRemote)
            put("Client-Instance", dacpId)
            put("User-Agent", COMMAND_USER_AGENT)
            put("X-Apple-ProtocolVersion", "1")
            put("X-Apple-Session-ID", sessionId)
            put("X-Apple-StreamID", streamId.toString())
            put("Content-Type", CONTENT_TYPE_BPLIST)
        }

    private fun rtspUri(conn: AirPlayHttpConnection): String {
        val localIp = conn.localHostAddress?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
        val host = if (localIp.contains(':')) "[$localIp]" else localIp
        return "rtsp://$host/$rtspSessionId"
    }

    private fun ensureSuccess(resp: AirPlayHttpResponse, operation: String) {
        if (resp.statusCode !in 200..299) {
            throw AirPlayException.HttpError(
                resp.statusCode,
                "$operation failed with HTTP ${resp.statusCode} ${resp.reason}".trim(),
            )
        }
    }

    companion object {
        private const val POLL_INTERVAL_MS = 1000L
        private const val PLAY_QUEUE_POLL_INTERVAL_MS = 2000L
        private const val FEEDBACK_INTERVAL_MS = 2000L
        private const val PLAYBACK_INFO_WAIT_MS = 1500L
        private const val REMOVE_ACK_WAIT_MS = 400L
        private const val TEARDOWN_TIMEOUT_MS = 1000L
        private const val RTSP_PROTOCOL = "RTSP/1.0"
        private const val RTSP_USER_AGENT = "AirPlay/550.10"
        private const val COMMAND_USER_AGENT = "AirPlay/870.14.1"
        private const val CONTENT_TYPE_BPLIST = "application/x-apple-binary-plist"
        private const val REMOTE_CONTROL_CLIENT_TYPE_UUID = "A6B27562-B43A-4F2D-B75F-82391E250194"
        private val FALLBACK_PLAY_STATUS_CODES = setOf(400, 415, 500)
        private val PLAY_QUEUE_UNSUPPORTED_STATUS_CODES = setOf(404, 405, 501)
        internal val AUTH_REQUIRED_STATUS_CODES = setOf(401, 403, 470)

        private fun randomDacpId(): String =
            HapCrypto.randomBytes(8).toHex().uppercase(Locale.US)

        private fun randomUint32String(): String {
            val value = ByteBuffer.wrap(HapCrypto.randomBytes(4)).int.toLong() and 0xFFFFFFFFL
            return value.toString()
        }

        private fun randomLocallyAdministeredMac(): String {
            val bytes = HapCrypto.randomBytes(6)
            bytes[0] = ((bytes[0].toInt() and 0xFC) or 0x02).toByte()
            return bytes.joinToString(":") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
        }

        suspend fun probeDevice(
            host: String,
            port: Int = 7000,
            timeoutMs: Int = 2_000,
        ): AirPlayProbeResult? {
            val conn = AirPlayHttpConnection()
            val headers = mapOf(
                "User-Agent" to "MediaControl/1.0",
                "X-Apple-Session-ID" to UUID.randomUUID().toString().uppercase(Locale.US),
            )
            return try {
                conn.connect(host = host, port = port, connectTimeoutMs = timeoutMs, readTimeoutMs = timeoutMs)
                var resp = conn.request("GET", "/info", headers = headers)
                if (resp.statusCode == 404) {
                    resp = conn.request("GET", "/server-info", headers = headers)
                }
                when {
                    resp.statusCode in 200..299 -> {
                        val info = resp.body.takeIf { it.isNotEmpty() }?.let {
                            runCatching { AirPlayPlistCodec.parseServerInfo(it) }.getOrNull()
                        }
                        AirPlayProbeResult(
                            host = host,
                            port = port,
                            serverInfo = info,
                            requiresAuth = false,
                        )
                    }
                    resp.statusCode in AUTH_REQUIRED_STATUS_CODES -> {
                        AirPlayProbeResult(
                            host = host,
                            port = port,
                            serverInfo = null,
                            requiresAuth = true,
                        )
                    }
                    else -> null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    conn.closeAsync()
                }
            }
        }
    }
}
