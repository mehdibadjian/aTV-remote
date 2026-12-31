package com.atvremote.core.airplay

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AirPlayEndToEndTest {
    @Test
    fun `open receiver flow connects plaintext and controls playback`() = runBlocking {
        FakeAirPlayServer(mode = FakeAirPlayServer.Mode.Open).use { server ->
            val client = AirPlayClient()
            try {
                val info = client.connect(host = "127.0.0.1", port = server.port)
                assertNotNull(info)
                assertEquals(server.serverName, info.name)

                val state = assertIs<AirPlayConnectionState.Connected>(client.connectionState.value)
                assertFalse(state.encrypted)

                client.playUrl("https://example.com/movie.mp4", startPositionFraction = 0.1)
                assertEquals("https://example.com/movie.mp4", server.lastPlayedUrl)
                assertEquals(0.1, server.lastPlayStartPosition)

                client.pause()
                assertEquals(0.0, server.currentRate)

                client.play()
                assertEquals(1.0, server.currentRate)

                client.scrub(45.5)
                assertEquals(45.5, server.currentPosition)

                val playback = client.fetchPlaybackInfo()
                assertEquals(180.0, playback.durationSeconds)
                assertEquals(45.5, playback.positionSeconds)
                assertTrue(playback.isPlaying)

                client.stop()
                assertTrue(server.stopped)
                assertEquals(0.0, client.playbackInfo.value.rate)
            } finally {
                client.disconnect()
            }
            assertEquals(AirPlayConnectionState.Disconnected, client.connectionState.value)
        }
    }

    @Test
    fun `transient HAP encrypted flow upgrades connection and casts video and photo`() = runBlocking {
        FakeAirPlayServer(mode = FakeAirPlayServer.Mode.TransientHap).use { server ->
            val client = AirPlayClient()
            try {
                val info = client.connect(
                    host = "127.0.0.1",
                    port = server.port,
                    preferTransient = true,
                    clientName = "TestPhone",
                )
                assertNotNull(info)
                val state = assertIs<AirPlayConnectionState.Connected>(client.connectionState.value)
                assertTrue(state.encrypted)
                assertTrue(server.recordedClientNames.contains("TestPhone"))

                client.playUrl("https://example.com/stream.m3u8", startPositionFraction = 0.0)
                val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
                client.castPhoto(jpeg, assetKey = "asset-1", transition = AirPlayPhotoTransition.Dissolve)

                assertContentEquals(jpeg, server.lastPhotoBytes)
                assertEquals("asset-1", server.lastPhotoAssetKey)
                assertEquals("Dissolve", server.lastPhotoTransition)

                val playback = client.fetchPlaybackInfo()
                assertTrue(playback.isPlaying)

                client.stop()
                assertTrue(server.stopped)

                val postAuthPlay = server.recordedRequests.first { it.path == "/play" }
                assertTrue(postAuthPlay.encrypted)
            } finally {
                client.disconnect()
            }
        }
    }

    @Test
    fun `persistent PIN pairing rejects wrong PIN, issues credentials on right PIN, and reconnects via Pair-Verify`() = runBlocking {
        FakeAirPlayServer(mode = FakeAirPlayServer.Mode.PersistentPinHap, pin = "4321").use { server ->
            val client = AirPlayClient()
            try {
                assertFailsWith<AirPlayException.PinRequired> {
                    client.connect(host = "127.0.0.1", port = server.port, preferTransient = true)
                }
                val pinState = assertIs<AirPlayConnectionState.PinRequired>(client.connectionState.value)
                assertEquals("127.0.0.1", pinState.host)
                assertEquals(server.port, pinState.port)

                // Wrong PIN
                val badSession = client.beginPinPairing("127.0.0.1", server.port, clientName = "Pixel 9")
                assertFailsWith<AirPlayException.InvalidPin> {
                    badSession.submitPin("0000")
                }
                assertTrue(server.recordedClientNames.contains("Pixel 9"))

                // Right PIN
                val goodSession = client.beginPinPairing("127.0.0.1", server.port, clientName = "Pixel 9")
                val credentials = goodSession.submitPin("4321")
                assertEquals(server.atvId, credentials.atvId)

                // Reconnect using Pair-Verify
                val info = client.connect(
                    host = "127.0.0.1",
                    port = server.port,
                    credentials = credentials,
                )
                assertNotNull(info)
                val connected = assertIs<AirPlayConnectionState.Connected>(client.connectionState.value)
                assertTrue(connected.encrypted)

                client.playUrl("https://example.com/paired.mp4", startPositionFraction = 0.5)
                assertEquals("https://example.com/paired.mp4", server.lastPlayedUrl)
                val playback = client.fetchPlaybackInfo()
                assertTrue(playback.isPlaying)
                client.stop()
                assertTrue(server.stopped)
            } finally {
                client.disconnect()
            }
        }
    }

    @Test
    fun `full local media cast serves range slice for recorded URL`() = runBlocking {
        val mediaBytes = ByteArray(256) { (it * 3).toByte() }
        FakeAirPlayServer(mode = FakeAirPlayServer.Mode.TransientHap).use { airPlayServer ->
            LocalMediaHttpServer(bindAddress = "127.0.0.1").use { mediaServer ->
                val token = mediaServer.register(ByteArrayMediaSource("clip.mp4", "video/mp4", mediaBytes))
                val castUrl = mediaServer.buildUrl("127.0.0.1", token)

                val client = AirPlayClient()
                try {
                    client.connect("127.0.0.1", airPlayServer.port)
                    client.playUrl(castUrl)

                    val recordedUrl = airPlayServer.lastPlayedUrl
                    assertEquals(castUrl, recordedUrl)

                    val withoutScheme = recordedUrl!!.removePrefix("http://")
                    val hostPort = withoutScheme.substringBefore('/')
                    val host = hostPort.substringBefore(':')
                    val port = hostPort.substringAfter(':').toInt()
                    val path = "/" + withoutScheme.substringAfter('/')

                    val fetchConn = AirPlayHttpConnection()
                    fetchConn.connect(host, port)
                    try {
                        val rangeResp = fetchConn.request(
                            "GET",
                            path,
                            headers = mapOf(
                                "Range" to "bytes=32-95",
                                "Connection" to "close",
                            ),
                        )
                        assertEquals(206, rangeResp.statusCode)
                        assertEquals("bytes 32-95/256", rangeResp.header("Content-Range"))
                        assertContentEquals(mediaBytes.copyOfRange(32, 96), rangeResp.body)
                    } finally {
                        fetchConn.closeAsync()
                    }
                } finally {
                    client.disconnect()
                }
            }
        }
    }

    @Test
    fun `playUrl falls back to text parameters when receiver rejects binary plist`() = runBlocking {
        FakeAirPlayServer(
            mode = FakeAirPlayServer.Mode.Open,
            rejectBinaryPlistPlay = true,
        ).use { server ->
            val client = AirPlayClient()
            try {
                client.connect("127.0.0.1", server.port)
                client.playUrl("https://example.com/fallback.mp4", startPositionFraction = 0.2)
                assertEquals("https://example.com/fallback.mp4", server.lastPlayedUrl)
                assertEquals(0.2, server.lastPlayStartPosition)
                val playRequests = server.recordedRequests.filter { it.path == "/play" }
                assertEquals(2, playRequests.size)
            } finally {
                client.disconnect()
            }
        }
    }

    @Test
    fun `tvOS receiver returning 200 on plaintext info automatically upgrades to transient HAP encryption for photo and video casting`() = runBlocking {
        FakeAirPlayServer(mode = FakeAirPlayServer.Mode.TvOsTransientHap).use { server ->
            val client = AirPlayClient()
            try {
                val info = client.connect(
                    host = "127.0.0.1",
                    port = server.port,
                    preferTransient = true,
                    clientName = "TestPhone",
                )
                assertNotNull(info)
                assertTrue(info.requiresHapEncryption)
                assertEquals(0x4L, info.statusFlags)

                val state = assertIs<AirPlayConnectionState.Connected>(client.connectionState.value)
                assertTrue(state.encrypted)

                val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 8, 7)
                client.castPhoto(jpeg, assetKey = "tvos-photo-1", transition = AirPlayPhotoTransition.Dissolve)
                assertContentEquals(jpeg, server.lastPhotoBytes)
                assertEquals("tvos-photo-1", server.lastPhotoAssetKey)

                client.playUrl("https://example.com/tvos.m3u8", startPositionFraction = 0.0)
                assertEquals("https://example.com/tvos.m3u8", server.lastPlayedUrl)

                val photoReq = server.recordedRequests.first { it.path == "/photo" }
                val playReq = server.recordedRequests.first { it.path == "/play" }
                assertTrue(photoReq.encrypted)
                assertTrue(playReq.encrypted)
            } finally {
                client.disconnect()
            }
        }
    }

    @Test
    fun `tvOS receiver returning 200 on plaintext info and 470 on transient pair-setup throws PinRequired then pairs and casts photo`() = runBlocking {
        FakeAirPlayServer(mode = FakeAirPlayServer.Mode.TvOsPinRequiredHap, pin = "5678").use { server ->
            val client = AirPlayClient()
            try {
                assertFailsWith<AirPlayException.PinRequired> {
                    client.connect(host = "127.0.0.1", port = server.port, preferTransient = true)
                }
                assertIs<AirPlayConnectionState.PinRequired>(client.connectionState.value)

                val pinSession = client.beginPinPairing("127.0.0.1", server.port, clientName = "Pixel 9")
                val credentials = pinSession.submitPin("5678")

                val info = client.connect(
                    host = "127.0.0.1",
                    port = server.port,
                    credentials = credentials,
                )
                assertNotNull(info)
                assertTrue(info.pinRequired)
                val connected = assertIs<AirPlayConnectionState.Connected>(client.connectionState.value)
                assertTrue(connected.encrypted)

                val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
                client.castPhoto(jpeg, assetKey = "tvos-pin-photo", transition = AirPlayPhotoTransition.None)
                assertContentEquals(jpeg, server.lastPhotoBytes)
                assertTrue(server.recordedRequests.first { it.path == "/photo" }.encrypted)
            } finally {
                client.disconnect()
            }
        }
    }

    @Test
    fun `probeDevice detects live AirPlay receiver on loopback port and returns null on closed port`() = runBlocking {
        val closedPort: Int
        FakeAirPlayServer(mode = FakeAirPlayServer.Mode.TvOsTransientHap).use { server ->
            closedPort = server.port
            val liveProbe = AirPlayClient.probeDevice(host = "127.0.0.1", port = server.port)
            assertNotNull(liveProbe)
            assertEquals("127.0.0.1", liveProbe.host)
            assertEquals(server.port, liveProbe.port)
            assertFalse(liveProbe.requiresAuth)
            assertNotNull(liveProbe.serverInfo)
            assertEquals(server.serverName, liveProbe.serverInfo?.name)
            assertTrue(liveProbe.serverInfo?.requiresHapEncryption == true)
        }

        FakeAirPlayServer(mode = FakeAirPlayServer.Mode.TransientHap).use { authServer ->
            val authProbe = AirPlayClient.probeDevice(host = "127.0.0.1", port = authServer.port)
            assertNotNull(authProbe)
            assertTrue(authProbe.requiresAuth)
        }

        val closedProbe = AirPlayClient.probeDevice(host = "127.0.0.1", port = closedPort, timeoutMs = 500)
        assertEquals(null, closedProbe)
    }

    @Test
    fun `tvOS AirPlay 2 play queue handles NTP timing, event channel, MP4 and HLS playback, controls, replacement, and teardown`() = runBlocking {
        FakeAirPlayServer(mode = FakeAirPlayServer.Mode.TvOsPlayQueueHap, pin = "2468").use { server ->
            val client = AirPlayClient()
            try {
                val pinSession = client.beginPinPairing("127.0.0.1", server.port, clientName = "Pixel 9")
                val credentials = pinSession.submitPin("2468")

                val info = client.connect(
                    host = "127.0.0.1",
                    port = server.port,
                    credentials = credentials,
                    clientName = "Pixel 9",
                )
                assertNotNull(info)
                assertFalse(info.supportsPhoto)
                assertTrue(info.supportsAirPlay2PlayQueue)

                // First item: local MP4 photo video ("file")
                client.playUrl("http://127.0.0.1:8080/media/tok/photo.mp4")
                assertTrue(server.timingReplyValid)
                assertTrue(server.eventChannelConnected)
                assertEquals("http://127.0.0.1:8080/media/tok/photo.mp4", server.lastPlayedUrl)
                assertEquals("file", server.lastPlayQueueMediaType)
                assertEquals("1", server.lastCommandStreamId)

                val firstInsert = server.recordedCommands.first { it["type"] == "insertPlayQueueItem" }
                val firstItem = firstInsert["item"] as Map<*, *>
                assertNotNull(firstItem["Start-Position"])

                val actionAtEnd = server.recordedCommands.first {
                    it["type"] == "setProperty" && it["property"] == "actionAtItemEnd"
                }
                assertEquals(1L, actionAtEnd["value"])

                client.pause()
                assertEquals(0.0, server.currentRate)
                client.play()
                assertEquals(1.0, server.currentRate)
                client.scrub(30.5)
                assertEquals(30.5, server.currentPosition, 0.01)

                val fetchedInfo = client.fetchPlaybackInfo()
                assertEquals(180.0, fetchedInfo.durationSeconds, 0.01)
                assertEquals(30.5, fetchedInfo.positionSeconds, 0.01)
                assertTrue(fetchedInfo.isPlaying)
                assertEquals(0, server.legacyPlaybackInfoCalls)
                assertTrue(server.recordedEventAcks.isNotEmpty())

                // Second item: HLS stream triggers removePlayQueueItem first and uses mediaType "streaming"
                val commandsBeforeSecond = server.recordedCommands.size
                client.playUrl("https://example.com/live/master.m3u8?token=abc")
                val secondCommands = server.recordedCommands.drop(commandsBeforeSecond)
                val removeIdx = secondCommands.indexOfFirst { it["type"] == "removePlayQueueItem" }
                val insertIdx = secondCommands.indexOfFirst { it["type"] == "insertPlayQueueItem" }
                assertTrue(removeIdx >= 0 && removeIdx < insertIdx)
                assertEquals("streaming", server.lastPlayQueueMediaType)
                assertEquals("https://example.com/live/master.m3u8?token=abc", server.lastPlayedUrl)

                client.stop()
                assertTrue(server.stopped)
                assertEquals(0.0, client.playbackInfo.value.rate)
            } finally {
                client.disconnect()
            }
            assertTrue(server.recordedRequests.any { it.method == "TEARDOWN" })
            assertEquals(AirPlayConnectionState.Disconnected, client.connectionState.value)
        }
    }

    @Test
    fun `PUT photo returning 501 throws HttpError 501 while keeping session alive for playUrl`() = runBlocking {
        FakeAirPlayServer(mode = FakeAirPlayServer.Mode.TvOsPlayQueueHap).use { server ->
            val client = AirPlayClient()
            try {
                client.connect("127.0.0.1", server.port, preferTransient = true)
                val err = assertFailsWith<AirPlayException.HttpError> {
                    client.castPhoto(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()), "k1")
                }
                assertEquals(501, err.statusCode)
                assertIs<AirPlayConnectionState.Connected>(client.connectionState.value)

                client.playUrl("http://127.0.0.1:9000/media/abc/still.mp4")
                assertEquals("http://127.0.0.1:9000/media/abc/still.mp4", server.lastPlayedUrl)
            } finally {
                client.disconnect()
            }
        }
    }
}
