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
    }
}
