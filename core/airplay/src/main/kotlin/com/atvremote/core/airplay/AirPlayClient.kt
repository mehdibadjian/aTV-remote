package com.atvremote.core.airplay

import com.atvremote.core.protocol.companion.HapCredentials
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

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
    private var pollJob: Job? = null

    override suspend fun connect(
        host: String,
        port: Int,
        credentials: HapCredentials?,
        preferTransient: Boolean,
        password: String?,
        clientName: String,
    ): AirPlayServerInfo? = lifecycleMutex.withLock {
        stopPolling()
        activeConnection?.closeAsync()
        activeConnection = null
        activeSessionId = null
        _playbackInfo.value = AirPlayPlaybackInfo()
        _connectionState.value = AirPlayConnectionState.Connecting

        val sessionId = UUID.randomUUID().toString().uppercase()
        val conn = AirPlayHttpConnection()

        try {
            conn.connect(host, port)
            var encrypted = false
            var infoBytes: ByteArray? = null

            if (credentials != null) {
                val cipher = AirPlayAuthenticator.performPairVerify(conn, credentials)
                conn.enableEncryption(cipher)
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
                        val cipher = AirPlayAuthenticator.performTransientPairSetup(
                            conn = conn,
                            pin = password ?: "3939",
                            clientName = clientName,
                        )
                        conn.enableEncryption(cipher)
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
        val headers = baseMediaHeaders(sessionId) + ("Content-Type" to "application/x-apple-binary-plist")
        val bplistBody = AirPlayPlistCodec.encodePlayBplist(url, startPositionFraction)
        var resp = conn.request("POST", "/play", headers = headers, body = bplistBody)
        if (resp.statusCode in FALLBACK_PLAY_STATUS_CODES) {
            val textHeaders = baseMediaHeaders(sessionId) + ("Content-Type" to "text/parameters")
            val textBody = AirPlayPlistCodec.encodePlayTextParameters(url, startPositionFraction)
            resp = conn.request("POST", "/play", headers = textHeaders, body = textBody)
        }
        ensureSuccess(resp, "POST /play")
        startPolling()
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
        val formatted = String.format(Locale.US, "%.6f", positionSeconds)
        val resp = conn.request("POST", "/scrub?position=$formatted", headers = baseMediaHeaders(sessionId))
        ensureSuccess(resp, "POST /scrub")
    }

    override suspend fun stop() {
        stopPolling()
        val (conn, sessionId) = requireSession()
        val resp = conn.request("POST", "/stop", headers = baseMediaHeaders(sessionId))
        _playbackInfo.value = AirPlayPlaybackInfo()
        ensureSuccess(resp, "POST /stop")
    }

    override suspend fun fetchPlaybackInfo(): AirPlayPlaybackInfo {
        val (conn, sessionId) = requireSession()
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
        stopPolling()
        val conn = activeConnection
        activeConnection = null
        activeSessionId = null
        conn?.closeAsync()
        _playbackInfo.value = AirPlayPlaybackInfo()
        _connectionState.value = AirPlayConnectionState.Disconnected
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

    private fun startPolling() {
        stopPolling()
        pollJob = pollScope.launch {
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                if (activeConnection == null) break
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
        private val FALLBACK_PLAY_STATUS_CODES = setOf(400, 415, 500)
        internal val AUTH_REQUIRED_STATUS_CODES = setOf(401, 403, 470)

        suspend fun probeDevice(
            host: String,
            port: Int = 7000,
            timeoutMs: Int = 2_000,
        ): AirPlayProbeResult? {
            val conn = AirPlayHttpConnection()
            val headers = mapOf(
                "User-Agent" to "MediaControl/1.0",
                "X-Apple-Session-ID" to UUID.randomUUID().toString().uppercase(),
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
