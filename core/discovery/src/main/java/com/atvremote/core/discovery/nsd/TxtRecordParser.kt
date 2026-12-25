package com.atvremote.core.discovery.nsd

data class ParsedCompanionTxt(
    val model: String?,
    val rapportVersion: String?,
    val flags: String?,
    val bluetoothAddress: String?,
    val macAddress: String?,
    val isAppleTvModel: Boolean,
)

object TxtRecordParser {
    const val KEY_MODEL = "rpMd"
    const val KEY_RAPPORT_VERSION = "rpVr"
    const val KEY_FLAGS = "rpFl"
    const val KEY_BLUETOOTH_ADDRESS = "rpBA"
    const val KEY_MAC_ADDRESS = "rpMac"

    fun parse(attributes: Map<String, ByteArray?>): ParsedCompanionTxt {
        val model = findValue(attributes, KEY_MODEL)
        val rapportVersion = findValue(attributes, KEY_RAPPORT_VERSION)
        val flags = findValue(attributes, KEY_FLAGS)
        val bluetoothAddress = findValue(attributes, KEY_BLUETOOTH_ADDRESS)
        val macAddress = findValue(attributes, KEY_MAC_ADDRESS)
        val isAppleTvModel = model?.startsWith("AppleTV", ignoreCase = true) == true
        return ParsedCompanionTxt(
            model = model,
            rapportVersion = rapportVersion,
            flags = flags,
            bluetoothAddress = bluetoothAddress,
            macAddress = macAddress,
            isAppleTvModel = isAppleTvModel,
        )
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
