package com.atvremote.core.protocol

import com.atvremote.core.protocol.companion.AttentionState
import com.atvremote.core.protocol.companion.CompanionClient
import com.atvremote.core.protocol.companion.ConnectionState
import com.atvremote.core.protocol.companion.HapCredentials
import com.atvremote.core.protocol.companion.HidCommand
import com.atvremote.core.protocol.companion.LaunchableApp
import com.atvremote.core.protocol.companion.MediaControlCommand
import com.atvremote.core.protocol.companion.PairSetupClient
import com.atvremote.core.protocol.companion.PairingException
import com.atvremote.core.protocol.companion.RtiKeyboardCodec
import com.atvremote.core.protocol.companion.TouchPhase
import com.atvremote.core.protocol.opack.OpackInt
import com.atvremote.core.protocol.opack.getBytes
import com.atvremote.core.protocol.opack.getFloat
import com.atvremote.core.protocol.opack.getInt
import com.atvremote.core.protocol.opack.getString
import com.atvremote.core.protocol.opack.opackDict
import com.atvremote.core.protocol.tlv8.HapErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.net.ServerSocket
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CompanionEndToEndTest {
    @Test
    fun `full TCP loopback pair setup verify arrow touch fix apps power keyboard and media`(): Unit = runBlocking {
        FakeAppleTvServer(pin = "7391", supportsTvrc = true, initialAttentionState = AttentionState.Awake).use { server ->
            val pairClient = PairSetupClient()
            val session = pairClient.beginPairing("127.0.0.1", server.port, clientName = "Test Phone")
            val creds = session.submitPin("7391")

            assertEquals(server.atvId, creds.atvId)
            assertEquals(12, creds.rpId.length)
            assertEquals("iPhone17,1", server.lastPairedMetadata?.getString("model"))
            assertEquals("Test Phone", server.lastPairedMetadata?.getString("name"))
            assertEquals(1L, server.lastM5PwTy)
            assertEquals(6, server.lastPairedMetadata?.getBytes("wifiMAC")?.size)
            assertEquals(6, server.lastPairedMetadata?.getBytes("mac")?.size)

            val client = CompanionClient()
            client.connect("127.0.0.1", server.port, creds, clientName = "Test Phone")
            try {
                assertEquals(ConnectionState.Connected, client.connectionState.value)
                assertEquals(AttentionState.Awake, client.attentionState.value)
                assertEquals("Search", client.textInputState.value.title)

                // Clear bootstrap commands to verify gesture ordering cleanly.
                server.recordedCommands.clear()

                // 1. Touch gesture lazily opens HIDTouchStart before HIDTouch.
                client.sendTouch(500f, 500f, TouchPhase.Began)
                client.sendTouch(600f, 500f, TouchPhase.Moved)
                client.sendTouch(600f, 500f, TouchPhase.Ended)
                val touchIds = server.recordedCommands.map { it.identifier }
                assertEquals(
                    listOf("HIDTouchStart", "HIDTouch", "HIDTouch", "HIDTouch"),
                    touchIds,
                )

                // 2. CRITICAL tvOS arrow fix: arrow press MUST send HIDTouchStop BEFORE HIDCommand!
                server.recordedCommands.clear()
                client.pressButton(HidCommand.Right)
                val arrowIds = server.recordedCommands.map { it.identifier }
                assertEquals(listOf("HIDTouchStop", "HIDCommand", "HIDCommand"), arrowIds)
                assertEquals(HidCommand.Right.value.toLong(), server.recordedCommands[1].content.getInt("HIDCommand"))
                assertEquals(1L, server.recordedCommands[1].content.getInt("HIDButtonState"))
                assertEquals(2L, server.recordedCommands[2].content.getInt("HIDButtonState"))

                // 3. Subsequent arrow press must NOT send another HIDTouchStop.
                server.recordedCommands.clear()
                client.pressButton(HidCommand.Down)
                assertEquals(listOf("HIDCommand", "HIDCommand"), server.recordedCommands.map { it.identifier })

                // 4. Swipe opens a fresh touch session.
                server.recordedCommands.clear()
                client.sendSwipe(100f, 500f, 900f, 500f, durationMs = 10L)
                assertEquals("HIDTouchStart", server.recordedCommands.first().identifier)
                assertTrue(server.recordedCommands.count { it.identifier == "HIDTouch" } >= 3)

                // 5. Apps fetch & launch.
                val apps = client.fetchApps()
                assertEquals(
                    listOf(
                        LaunchableApp("com.apple.TVShows", "Apple TV"),
                        LaunchableApp("com.netflix.Netflix", "Netflix"),
                        LaunchableApp("com.google.ios.youtube", "YouTube"),
                    ),
                    apps,
                )
                server.recordedCommands.clear()
                client.launchApp("com.netflix.Netflix")
                assertEquals("_launchApp", server.recordedCommands.single().identifier)
                assertEquals("com.netflix.Netflix", server.recordedCommands.single().content.getString("_bundleID"))

                // 6. Power wake/sleep and refreshAttentionState.
                client.sleep()
                client.refreshAttentionState()
                assertEquals(AttentionState.Asleep, client.attentionState.value)
                client.wake()
                client.refreshAttentionState()
                assertEquals(AttentionState.Awake, client.attentionState.value)

                // 7. Media controls: skip, captions toggle, volume.
                server.recordedCommands.clear()
                client.skipBy(15.0)
                val skipCmd = server.recordedCommands.single()
                assertEquals("_mcc", skipCmd.identifier)
                assertEquals(MediaControlCommand.SkipBy.value.toLong(), skipCmd.content.getInt("_mcc"))
                assertEquals(15.0, skipCmd.content.getFloat("_skpS"))

                assertEquals(false, server.captionsEnabled)
                client.toggleCaptions()
                assertEquals(true, server.captionsEnabled)
                client.toggleCaptions()
                assertEquals(false, server.captionsEnabled)

                client.setVolume(0.75)
                assertEquals(0.75, server.currentVolume)

                // 8. Push event updates mediaControlFlags and textInputState.
                server.pushEvent("_iMC", opackDict("_mcF" to OpackInt(0x1F)))
                server.pushTextInputStarted(text = "initial", title = "Username")
                delay(100)
                assertEquals(0x1FL, client.mediaControlFlags.value)
                assertEquals("initial", client.textInputState.value.text)
                assertEquals("Username", client.textInputState.value.title)

                // 9. Keyboard setText(submit = true) sends clear + text + "\n".
                server.recordedTiPayloads.clear()
                client.setText("hello tv", submit = true)
                assertEquals(3, server.recordedTiPayloads.size)
                val insertTextDict = RtiKeyboardCodec.decodeBplist(server.recordedTiPayloads[1]) as RtiKeyboardCodec.PlistValue.Dict
                val insertObjs = (insertTextDict.entries["\$objects"] as RtiKeyboardCodec.PlistValue.Arr).items
                assertEquals("hello tv", (insertObjs[6] as RtiKeyboardCodec.PlistValue.Str).value)
                val returnDict = RtiKeyboardCodec.decodeBplist(server.recordedTiPayloads[2]) as RtiKeyboardCodec.PlistValue.Dict
                val returnObjs = (returnDict.entries["\$objects"] as RtiKeyboardCodec.PlistValue.Arr).items
                assertEquals("\n", (returnObjs[6] as RtiKeyboardCodec.PlistValue.Str).value)

                server.pushTextInputStopped()
                delay(100)
                assertEquals(false, client.textInputState.value.active)
            } finally {
                client.disconnect()
                assertEquals(ConnectionState.Disconnected, client.connectionState.value)
            }
        }
    }

    @Test
    fun `falls back to legacy HID commands when TVRCSessionStart is unsupported`(): Unit = runBlocking {
        FakeAppleTvServer(pin = "2468", supportsTvrc = false).use { server ->
            val creds = PairSetupClient().beginPairing("127.0.0.1", server.port).submitPin("2468")
            val client = CompanionClient()
            client.connect("127.0.0.1", server.port, creds)
            try {
                server.recordedCommands.clear()
                client.sendTouch(250f, 300f, TouchPhase.Began)
                client.pressButton(HidCommand.Left)
                assertEquals(
                    listOf("_touchStart", "_hidT", "_touchStop", "_hidC", "_hidC"),
                    server.recordedCommands.map { it.identifier },
                )
                assertEquals(1000.0, server.recordedCommands[0].content.getFloat("_height"))
                assertEquals(TouchPhase.Began.legacyCode.toLong(), server.recordedCommands[1].content.getInt("_tPh"))
                assertEquals(HidCommand.Left.value.toLong(), server.recordedCommands[3].content.getInt("_hidC"))
            } finally {
                client.disconnect()
            }
        }
    }

    @Test
    fun `maps wrong PIN and HAP pairing errors to typed PairingExceptions`(): Unit = runBlocking {
        FakeAppleTvServer(pin = "5555").use { server ->
            val session = PairSetupClient().beginPairing("127.0.0.1", server.port)
            assertFailsWith<PairingException.InvalidPin> {
                session.submitPin("9999")
            }

            server.forceErrorOnPairSetupM3 = HapErrorCode.BackOff
            val rateSession = PairSetupClient().beginPairing("127.0.0.1", server.port)
            val rateEx = assertFailsWith<PairingException.RateLimited> {
                rateSession.submitPin("5555")
            }
            assertEquals(5, rateEx.retryDelaySeconds)

            server.forceErrorOnPairSetupM3 = null
            server.forceErrorOnPairSetupM1 = HapErrorCode.Busy
            assertFailsWith<PairingException.Busy> {
                PairSetupClient().beginPairing("127.0.0.1", server.port)
            }
        }
    }

    @Test
    fun `marks connection state requiresRepair when PairVerify fails with unknown credentials`(): Unit = runBlocking {
        FakeAppleTvServer(pin = "1111").use { server ->
            val creds = PairSetupClient().beginPairing("127.0.0.1", server.port).submitPin("1111")
            val badCreds = HapCredentials(
                atvId = creds.atvId,
                atvLtpkHex = creds.atvLtpkHex,
                clientId = "UNKNOWN-CLIENT",
                clientLtskHex = creds.clientLtskHex,
                rpId = creds.rpId,
            )
            val client = CompanionClient()
            assertFailsWith<PairingException.AuthenticationFailed> {
                client.connect("127.0.0.1", server.port, badCreds)
            }
            val state = client.connectionState.value
            assertTrue(state is ConnectionState.Error && state.requiresRepair)
        }
    }

    @Test
    fun `beginPairing propagates CancellationException and maps unreachable port to ConnectionFailed`(): Unit = runBlocking {
        // Reserve and immediately close a port so connecting fails immediately.
        val closedPort = ServerSocket(0).use { it.localPort }
        assertFailsWith<PairingException.ConnectionFailed> {
            PairSetupClient(requestTimeoutMs = 1_500L).beginPairing("127.0.0.1", closedPort)
        }

        // Open a silent socket server that never replies to M1, then cancel beginPairing.
        ServerSocket(0).use { silentServer ->
            var caught: Throwable? = null
            val job = launch {
                try {
                    PairSetupClient(requestTimeoutMs = 10_000L).beginPairing("127.0.0.1", silentServer.localPort)
                } catch (t: Throwable) {
                    caught = t
                    throw t
                }
            }
            delay(150)
            job.cancel()
            job.join()
            assertTrue(caught is CancellationException, "Expected CancellationException, got $caught")
        }
    }
}
