package com.atvremote.core.airplay

import com.atvremote.core.protocol.companion.RtiKeyboardCodec
import com.atvremote.core.protocol.companion.RtiKeyboardCodec.PlistValue
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AirPlayPlistCodecTest {
    @Test
    fun `xml plist with doctype parses all supported value types`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
                <key>name</key>
                <string>Living Room</string>
                <key>count</key>
                <integer>42</integer>
                <key>ratio</key>
                <real>0.75</real>
                <key>enabled</key>
                <true/>
                <key>disabled</key>
                <false/>
                <key>tags</key>
                <array>
                    <string>alpha</string>
                    <integer>7</integer>
                </array>
                <key>blob</key>
                <data>AQIDBA==</data>
            </dict>
            </plist>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val dict = AirPlayPlistCodec.decodePlistDict(xml)
        assertEquals("Living Room", dict["name"])
        assertEquals(42L, dict["count"])
        assertEquals(0.75, dict["ratio"])
        assertEquals(true, dict["enabled"])
        assertEquals(false, dict["disabled"])
        assertEquals(listOf("alpha", 7L), dict["tags"])
        assertContentEquals(byteArrayOf(1, 2, 3, 4), dict["blob"] as ByteArray)
    }

    @Test
    fun `bplist play payload round trip`() {
        val encoded = AirPlayPlistCodec.encodePlayBplist("http://192.168.1.10:8080/media/1/video.mp4", 0.25)
        val decoded = AirPlayPlistCodec.decodePlistDict(encoded)
        assertEquals("http://192.168.1.10:8080/media/1/video.mp4", decoded["Content-Location"])
        assertEquals(0.25, decoded["Start-Position"])
    }

    @Test
    fun `parsePlaybackInfo handles xml bplist and text parameters`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
                <key>duration</key><real>120.5</real>
                <key>position</key><real>33.25</real>
                <key>rate</key><real>1.0</real>
                <key>readyToPlay</key><true/>
                <key>playbackBufferEmpty</key><false/>
                <key>playbackLikelyToKeepUp</key><true/>
            </dict>
            </plist>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val fromXml = AirPlayPlistCodec.parsePlaybackInfo(xml)
        assertEquals(120.5, fromXml.durationSeconds)
        assertEquals(33.25, fromXml.positionSeconds)
        assertEquals(1.0, fromXml.rate)
        assertTrue(fromXml.isPlaying)
        assertTrue(fromXml.readyToPlay)
        assertFalse(fromXml.playbackBufferEmpty)
        assertTrue(fromXml.playbackLikelyToKeepUp)

        val bplist = RtiKeyboardCodec.encodeBplist(
            PlistValue.Dict(
                linkedMapOf(
                    "duration" to PlistValue.Real(90.0),
                    "position" to PlistValue.Real(15.0),
                    "rate" to PlistValue.Real(0.0),
                    "readyToPlay" to PlistValue.Bool(true),
                    "playbackBufferEmpty" to PlistValue.Bool(true),
                    "playbackLikelyToKeepUp" to PlistValue.Bool(false),
                )
            )
        )
        val fromBplist = AirPlayPlistCodec.parsePlaybackInfo(bplist)
        assertEquals(90.0, fromBplist.durationSeconds)
        assertEquals(15.0, fromBplist.positionSeconds)
        assertFalse(fromBplist.isPlaying)
        assertTrue(fromBplist.playbackBufferEmpty)
        assertFalse(fromBplist.playbackLikelyToKeepUp)

        val textParams = "duration: 240.000000\nposition: 60.500000\n".toByteArray(Charsets.UTF_8)
        val fromText = AirPlayPlistCodec.parsePlaybackInfo(textParams)
        assertEquals(240.0, fromText.durationSeconds)
        assertEquals(60.5, fromText.positionSeconds)
        assertTrue(fromText.readyToPlay)
    }

    @Test
    fun `parseServerInfo extracts fields from info and server-info payloads`() {
        val infoBplist = RtiKeyboardCodec.encodeBplist(
            PlistValue.Dict(
                linkedMapOf(
                    "deviceid" to PlistValue.Str("AA:BB:CC:DD:EE:FF"),
                    "model" to PlistValue.Str("AppleTV14,1"),
                    "name" to PlistValue.Str("Bedroom Apple TV"),
                    "sourceVersion" to PlistValue.Str("690.10.2"),
                    "pi" to PlistValue.Str("1.1"),
                    "features" to PlistValue.IntVal(0x1E5A7FFFF7L),
                    "statusFlags" to PlistValue.IntVal(0x18644L),
                )
            )
        )
        val info = AirPlayPlistCodec.parseServerInfo(infoBplist)
        assertEquals("AA:BB:CC:DD:EE:FF", info.deviceId)
        assertEquals("AppleTV14,1", info.model)
        assertEquals("Bedroom Apple TV", info.name)
        assertEquals("690.10.2", info.sourceVersion)
        assertEquals("1.1", info.protocolVersion)
        assertEquals(0x1E5A7FFFF7L, info.features)
        assertEquals(0x18644L, info.statusFlags)
        assertFalse(info.requiresHapEncryption)
        assertFalse(info.supportsTransientPairing)
        assertTrue(info.pinRequired)
        assertFalse(info.passwordRequired)

        val tvOsBplist = RtiKeyboardCodec.encodeBplist(
            PlistValue.Dict(
                linkedMapOf(
                    "deviceid" to PlistValue.Str("AA:BB:CC:DD:EE:FF"),
                    "model" to PlistValue.Str("AppleTV14,1"),
                    "features" to PlistValue.IntVal(0x3C155FDE5A7FDFD5L),
                    "flags" to PlistValue.IntVal(0x84L),
                )
            )
        )
        val tvOsInfo = AirPlayPlistCodec.parseServerInfo(tvOsBplist)
        assertEquals(0x3C155FDE5A7FDFD5L, tvOsInfo.features)
        assertEquals(0x84L, tvOsInfo.statusFlags)
        assertTrue(tvOsInfo.requiresHapEncryption)
        assertTrue(tvOsInfo.supportsTransientPairing)
        assertFalse(tvOsInfo.pinRequired)
        assertTrue(tvOsInfo.passwordRequired)

        val serverInfoXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
                <key>macAddress</key><string>11:22:33:44:55:66</string>
                <key>model</key><string>AppleTV6,2</string>
                <key>srcvers</key><string>366.0</string>
                <key>protovers</key><string>1.0</string>
                <key>features</key><string>0x5A7FFFF7,0x1E</string>
            </dict>
            </plist>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val legacyInfo = AirPlayPlistCodec.parseServerInfo(serverInfoXml)
        assertEquals("11:22:33:44:55:66", legacyInfo.deviceId)
        assertEquals("AppleTV6,2", legacyInfo.model)
        assertEquals("366.0", legacyInfo.sourceVersion)
        assertEquals("1.0", legacyInfo.protocolVersion)
        assertEquals(0x1E5A7FFFF7L, legacyInfo.features)
        assertEquals(0L, legacyInfo.statusFlags)
        assertTrue(legacyInfo.supportsPhoto)
        assertFalse(legacyInfo.supportsAirPlay2PlayQueue)
    }

    @Test
    fun `encodeBplistDict and encodeCommandEnvelope round trip nested values`() {
        val command = linkedMapOf<String, Any?>(
            "type" to "insertPlayQueueItem",
            "item" to mapOf(
                "uuid" to "ITEM-1",
                "Content-Location" to "http://192.168.1.5:8080/media/tok/photo.mp4",
                "mediaType" to "file",
                "Start-Position" to AirPlayPlistCodec.cmTime(12.5),
                "enabled" to true,
                "flags" to 3L,
                "nested" to listOf("alpha", 7L, null),
            ),
        )
        val envelope = AirPlayPlistCodec.encodeCommandEnvelope(command)
        val decoded = AirPlayPlistCodec.decodeEventPayload(envelope)
        assertEquals("insertPlayQueueItem", decoded?.get("type"))
        val item = decoded?.get("item") as Map<*, *>
        assertEquals("ITEM-1", item["uuid"])
        assertEquals(12.5, AirPlayPlistCodec.parseCmTimeSeconds(item["Start-Position"]))
        assertEquals(true, item["enabled"])
        assertEquals(3L, item["flags"])
        assertEquals(listOf("alpha", 7L, null), item["nested"])
    }

    @Test
    fun `parseCmTimeSeconds rejects invalid, indefinite, infinite, and negative times`() {
        assertEquals(null, AirPlayPlistCodec.parseCmTimeSeconds(AirPlayPlistCodec.invalidCmTime()))
        assertEquals(
            null,
            AirPlayPlistCodec.parseCmTimeSeconds(mapOf("value" to 0L, "timescale" to 1000L, "flags" to 17L)),
        )
        assertEquals(
            null,
            AirPlayPlistCodec.parseCmTimeSeconds(mapOf("value" to 100L, "timescale" to 1000L, "flags" to 5L)),
        )
        assertEquals(
            null,
            AirPlayPlistCodec.parseCmTimeSeconds(mapOf("value" to -500L, "timescale" to 1000L, "flags" to 1L)),
        )
        assertEquals(
            null,
            AirPlayPlistCodec.parseCmTimeSeconds(mapOf("value" to 100L, "timescale" to 0L, "flags" to 1L)),
        )
        assertEquals(
            42.25,
            AirPlayPlistCodec.parseCmTimeSeconds(AirPlayPlistCodec.cmTime(42.25)),
        )
    }

    @Test
    fun `applyPlayQueueEvent handles playbackState, response, and notification events`() {
        val playing = AirPlayPlistCodec.applyPlayQueueEvent(
            mapOf(
                "type" to "playbackState",
                "name" to "playing",
                "params" to mapOf(
                    "duration" to AirPlayPlistCodec.cmTime(180.0),
                    "position" to AirPlayPlistCodec.cmTime(10.0),
                    "rate" to 1.0,
                    "playbackLikelyToKeepUp" to true,
                ),
            ),
            AirPlayPlaybackInfo(),
        )
        assertEquals(180.0, playing.durationSeconds)
        assertEquals(10.0, playing.positionSeconds)
        assertEquals(1.0, playing.rate)
        assertTrue(playing.isPlaying)
        assertTrue(playing.readyToPlay)

        val paused = AirPlayPlistCodec.applyPlayQueueEvent(
            mapOf("type" to "playbackState", "name" to "paused"),
            playing,
        )
        assertFalse(paused.isPlaying)
        assertEquals(10.0, paused.positionSeconds)

        val infoResp = AirPlayPlistCodec.applyPlayQueueEvent(
            mapOf(
                "kind" to "response",
                "messageID" to 7L,
                "info" to mapOf(
                    "playbackState" to "playing",
                    "position" to AirPlayPlistCodec.cmTime(55.5),
                    "duration" to AirPlayPlistCodec.cmTime(180.0),
                    "rate" to 1.0,
                ),
            ),
            paused,
        )
        assertTrue(infoResp.isPlaying)
        assertEquals(55.5, infoResp.positionSeconds)

        val ended = AirPlayPlistCodec.applyPlayQueueEvent(
            mapOf("type" to "notification", "name" to "itemPlayedToEnd"),
            infoResp,
        )
        assertFalse(ended.isPlaying)
        assertFalse(ended.readyToPlay)
        assertTrue(ended.finished)

        val pausedAfterEnd = AirPlayPlistCodec.applyPlayQueueEvent(
            mapOf("type" to "playbackState", "name" to "paused"),
            ended,
        )
        assertFalse(pausedAfterEnd.isPlaying)
        assertTrue(pausedAfterEnd.finished)

        val resumed = AirPlayPlistCodec.applyPlayQueueEvent(
            mapOf("type" to "playbackState", "name" to "playing"),
            pausedAfterEnd,
        )
        assertTrue(resumed.isPlaying)
        assertFalse(resumed.finished)

        val stateEnded = AirPlayPlistCodec.applyPlayQueueEvent(
            mapOf("type" to "playbackState", "name" to "ended"),
            resumed,
        )
        assertFalse(stateEnded.isPlaying)
        assertFalse(stateEnded.readyToPlay)
        assertTrue(stateEnded.finished)

        val removed = AirPlayPlistCodec.applyPlayQueueEvent(
            mapOf("type" to "notification", "name" to "itemRemoved"),
            infoResp,
        )
        assertFalse(removed.isPlaying)
        assertFalse(removed.readyToPlay)
        assertFalse(removed.finished)
    }

    @Test
    fun `AirPlayTimingServer buildTimingReply produces valid 32-byte NTP timing packet`() {
        val request = ByteArray(32).apply {
            this[0] = 0x80.toByte()
            this[1] = 0x52.toByte()
            for (i in 24..31) this[i] = (i - 20).toByte()
        }
        val reply = AirPlayTimingServer.buildTimingReply(request, nowMillis = 1_700_000_000_500L)
        assertEquals(32, reply.size)
        assertEquals(0x80.toByte(), reply[0])
        assertEquals(0xD3.toByte(), reply[1])
        assertEquals(0x00.toByte(), reply[2])
        assertEquals(0x07.toByte(), reply[3])
        assertContentEquals(request.copyOfRange(24, 32), reply.copyOfRange(8, 16))
        val expectedSec = 1_700_000_000L + 2_208_988_800L
        val actualSec = ((reply[16].toLong() and 0xFFL) shl 24) or
            ((reply[17].toLong() and 0xFFL) shl 16) or
            ((reply[18].toLong() and 0xFFL) shl 8) or
            (reply[19].toLong() and 0xFFL)
        assertEquals(expectedSec, actualSec)
        assertContentEquals(reply.copyOfRange(16, 24), reply.copyOfRange(24, 32))
    }

    @Test
    fun `RtiKeyboardCodec decodeBplist supports UTF-8 string, fill byte, and set markers`() {
        // Minimal handcrafted bplist00 containing a set [UTF-8 "café", fill byte 0x0F]
        val utf8Bytes = "caf\u00E9".toByteArray(Charsets.UTF_8)
        val obj0Offset = 8
        val obj0 = byteArrayOf((0xC0 or 2).toByte(), 1, 2) // Set with 2 refs
        val obj1Offset = obj0Offset + obj0.size
        val obj1 = byteArrayOf((0x70 or utf8Bytes.size).toByte()) + utf8Bytes // UTF-8 string
        val obj2Offset = obj1Offset + obj1.size
        val obj2 = byteArrayOf(0x0F) // fill byte -> Null
        val offsetTableOffset = obj2Offset + obj2.size
        val offsetTable = byteArrayOf(obj0Offset.toByte(), obj1Offset.toByte(), obj2Offset.toByte())
        val trailer = ByteArray(32).apply {
            this[6] = 1 // offsetIntSize
            this[7] = 1 // objectRefSize
            this[15] = 3 // numObjects = 3
            this[23] = 0 // topObject = 0
            this[31] = offsetTableOffset.toByte()
        }
        val bplist = "bplist00".toByteArray(Charsets.US_ASCII) + obj0 + obj1 + obj2 + offsetTable + trailer
        val decoded = RtiKeyboardCodec.decodeBplist(bplist)
        assertEquals(PlistValue.Arr(listOf(PlistValue.Str("caf\u00E9"), PlistValue.Null)), decoded)
    }
}
