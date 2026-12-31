package com.atvremote.core.discovery.nsd

data class ParsedAirPlayTxt(
    val deviceId: String?,
    val model: String?,
    val sourceVersion: String?,
    val protocolVersion: String?,
    val features: Long,
    val flags: Long,
    val publicKey: String?,
    val pairingIdentity: String?,
    val osVersion: String?,
    val accessControlLevel: Int?,
    val isAppleTvModel: Boolean,
    val supportsVideo: Boolean,
    val supportsPhoto: Boolean,
    val supportsAudio: Boolean,
    val supportsTransientPairing: Boolean,
    val supportsNormalPairing: Boolean,
    val pinRequired: Boolean,
    val passwordRequired: Boolean,
)

object AirPlayTxtRecordParser {
    const val KEY_DEVICE_ID = "deviceid"
    const val KEY_MODEL = "model"
    const val KEY_SOURCE_VERSION = "srcvers"
    const val KEY_PROTOCOL_VERSION = "protovers"
    const val KEY_FEATURES = "features"
    const val KEY_FLAGS = "flags"
    const val KEY_PUBLIC_KEY = "pk"
    const val KEY_PAIRING_IDENTITY = "pi"
    const val KEY_OS_VERSION = "osvers"
    const val KEY_ACCESS_CONTROL_LEVEL = "acl"

    fun parse(attributes: Map<String, ByteArray?>): ParsedAirPlayTxt {
        val deviceId = findValue(attributes, KEY_DEVICE_ID)
        val model = findValue(attributes, KEY_MODEL)
        val sourceVersion = findValue(attributes, KEY_SOURCE_VERSION)
        val protocolVersion = findValue(attributes, KEY_PROTOCOL_VERSION)
        val features = parseFeaturesMask(findValue(attributes, KEY_FEATURES))
        val flags = parseFlagsMask(findValue(attributes, KEY_FLAGS))
        val publicKey = findValue(attributes, KEY_PUBLIC_KEY)
        val pairingIdentity = findValue(attributes, KEY_PAIRING_IDENTITY)
        val osVersion = findValue(attributes, KEY_OS_VERSION)
        val accessControlLevel = findValue(attributes, KEY_ACCESS_CONTROL_LEVEL)?.let { raw ->
            if (raw.startsWith("0x", ignoreCase = true)) {
                raw.substring(2).toIntOrNull(16)
            } else {
                raw.toIntOrNull()
            }
        }

        val isAppleTvModel = model?.startsWith("AppleTV", ignoreCase = true) == true
        val supportsVideo = hasBit(features, 0) || hasBit(features, 49)
        val supportsPhoto = hasBit(features, 1)
        val supportsAudio = hasBit(features, 9)
        val supportsTransientPairing = hasBit(features, 48) || hasBit(features, 43)
        val supportsNormalPairing = hasBit(features, 46) || hasBit(features, 27) || hasBit(features, 51)
        val pinRequired = hasBit(flags, 3) || hasBit(flags, 9)
        val passwordRequired = hasBit(flags, 7)

        return ParsedAirPlayTxt(
            deviceId = deviceId,
            model = model,
            sourceVersion = sourceVersion,
            protocolVersion = protocolVersion,
            features = features,
            flags = flags,
            publicKey = publicKey,
            pairingIdentity = pairingIdentity,
            osVersion = osVersion,
            accessControlLevel = accessControlLevel,
            isAppleTvModel = isAppleTvModel,
            supportsVideo = supportsVideo,
            supportsPhoto = supportsPhoto,
            supportsAudio = supportsAudio,
            supportsTransientPairing = supportsTransientPairing,
            supportsNormalPairing = supportsNormalPairing,
            pinRequired = pinRequired,
            passwordRequired = passwordRequired,
        )
    }

    fun parseFeaturesMask(raw: String?): Long {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
        if (',' in trimmed) {
            val parts = trimmed.split(',')
            if (parts.size != 2) return 0L
            val lower = parseMaskWord(parts[0]) ?: return 0L
            val upper = parseMaskWord(parts[1]) ?: return 0L
            return (upper shl 32) or (lower and 0xFFFFFFFFL)
        }
        return parseMaskWord(trimmed) ?: 0L
    }

    fun parseFlagsMask(raw: String?): Long {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
        return parseMaskWord(trimmed) ?: 0L
    }

    fun hasBit(mask: Long, bit: Int): Boolean {
        if (bit !in 0..63) return false
        return ((mask ushr bit) and 1L) == 1L
    }

    private fun parseMaskWord(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("0x", ignoreCase = true)) {
            val hex = trimmed.substring(2)
            if (hex.isEmpty()) null else hex.toULongOrNull(16)?.toLong()
        } else {
            trimmed.toULongOrNull(10)?.toLong()
        }
    }

    private fun findValue(attributes: Map<String, ByteArray?>, key: String): String? {
        decodeTxtValue(attributes[key])?.let { return it }
        for ((entryKey, entryValue) in attributes) {
            if (entryKey.equals(key, ignoreCase = true)) {
                decodeTxtValue(entryValue)?.let { return it }
            }
        }
        return null
    }

    private fun decodeTxtValue(raw: ByteArray?): String? {
        if (raw == null || raw.isEmpty()) return null
        return raw.toString(Charsets.UTF_8)
            .trim { it <= ' ' }
            .ifEmpty { null }
    }
}
