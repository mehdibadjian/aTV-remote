package com.atvremote.core.findremote.ble

/**
 * Platform-independent representation of a scanned BLE advertisement packet.
 */
data class BleAdvertisement(
    val address: String,
    val name: String?,
    val rssi: Int,
    val serviceUuids: List<String>,
    val manufacturerData: Map<Int, ByteArray>,
    val timestampMs: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BleAdvertisement) return false

        if (address != other.address) return false
        if (name != other.name) return false
        if (rssi != other.rssi) return false
        if (serviceUuids != other.serviceUuids) return false
        if (timestampMs != other.timestampMs) return false
        if (manufacturerData.size != other.manufacturerData.size) return false

        return manufacturerData.all { (companyId, bytes) ->
            val otherBytes = other.manufacturerData[companyId] ?: return@all false
            bytes.contentEquals(otherBytes)
        }
    }

    override fun hashCode(): Int {
        var result = address.hashCode()
        result = 31 * result + (name?.hashCode() ?: 0)
        result = 31 * result + rssi
        result = 31 * result + serviceUuids.hashCode()
        // Order-independent hash so equal maps produce the same hash regardless of insertion order.
        val manufacturerHash = manufacturerData.entries.sumOf { (companyId, bytes) ->
            31 * companyId + bytes.contentHashCode()
        }
        result = 31 * result + manufacturerHash
        result = 31 * result + timestampMs.hashCode()
        return result
    }
}

/**
 * Confidence level that a BLE advertisement belongs to the user's Siri Remote.
 * Ordered ascending so higher ordinal represents higher confidence.
 */
enum class RemoteConfidence {
    Low,
    Medium,
    High,
    Pinned,
}

/**
 * Classified BLE device candidate suitable for ranking and display in the Find Remote UI.
 */
data class DetectedBleCandidate(
    val address: String,
    val displayName: String,
    val rawName: String?,
    val rssi: Int,
    val confidence: RemoteConfidence,
    val applePayloadType: String?,
    val lastSeenMs: Long,
    val isPinned: Boolean,
)

/**
 * Pure Kotlin classifier for identifying and ranking potential Siri Remote BLE advertisements.
 */
object SiriRemoteBleMatcher {
    const val APPLE_COMPANY_ID = 0x004C
    const val HID_SERVICE_UUID_SHORT = "1812"
    const val HID_SERVICE_UUID_FULL = "00001812-0000-1000-8000-00805f9b34fb"

    private const val PAYLOAD_FIND_MY = "Find My"
    private const val PAYLOAD_NEARBY_INFO = "Nearby Info"
    private const val PAYLOAD_NEARBY_ACTION = "Nearby Action"
    private const val PAYLOAD_AIRPLAY_TARGET = "AirPlay Target"
    private const val PAYLOAD_PROXIMITY_PAIRING = "Proximity Pairing"
    private const val PAYLOAD_AIRDROP = "AirDrop"
    private const val PAYLOAD_IBEACON = "iBeacon"

    private val REMOTE_NAME_KEYWORDS = listOf(
        "siri remote",
        "apple tv remote",
        "appletv remote",
    )

    private val APPLE_CONTINUITY_TYPES = mapOf(
        0x12 to PAYLOAD_FIND_MY,
        0x10 to PAYLOAD_NEARBY_INFO,
        0x0F to PAYLOAD_NEARBY_ACTION,
        0x09 to PAYLOAD_AIRPLAY_TARGET,
        0x07 to PAYLOAD_PROXIMITY_PAIRING,
        0x05 to PAYLOAD_AIRDROP,
        0x02 to PAYLOAD_IBEACON,
    )

    private val MEDIUM_CONFIDENCE_PAYLOAD_TYPES = setOf(
        PAYLOAD_FIND_MY,
        PAYLOAD_NEARBY_INFO,
        PAYLOAD_NEARBY_ACTION,
    )

    /**
     * Classifies [ad] as a [DetectedBleCandidate], or returns `null` for unrelated non-Apple
     * devices unless their MAC address matches [pinnedAddress].
     */
    fun classify(ad: BleAdvertisement, pinnedAddress: String?): DetectedBleCandidate? {
        val isPinned = !pinnedAddress.isNullOrBlank() &&
            ad.address.equals(pinnedAddress.trim(), ignoreCase = true)

        val appleData = ad.manufacturerData[APPLE_COMPANY_ID]
        val hasAppleManufacturerData = appleData != null
        val payloadTypes = if (appleData != null) {
            parseAppleContinuityTypes(appleData)
        } else {
            emptyList()
        }

        val primaryPayloadType = payloadTypes.firstOrNull { it in MEDIUM_CONFIDENCE_PAYLOAD_TYPES }
            ?: payloadTypes.firstOrNull()

        val hasHidUuid = ad.serviceUuids.any(::isHidServiceUuid)
        val matchesRemoteName = ad.name?.let(::isSiriRemoteName) == true

        val confidence = when {
            isPinned -> RemoteConfidence.Pinned
            matchesRemoteName || (hasAppleManufacturerData && hasHidUuid) -> RemoteConfidence.High
            hasAppleManufacturerData && payloadTypes.any { it in MEDIUM_CONFIDENCE_PAYLOAD_TYPES } ->
                RemoteConfidence.Medium
            hasAppleManufacturerData -> RemoteConfidence.Low
            else -> return null
        }

        val displayName = resolveDisplayName(
            rawName = ad.name,
            isPinned = isPinned,
            confidence = confidence,
            applePayloadType = primaryPayloadType,
        )

        return DetectedBleCandidate(
            address = ad.address,
            displayName = displayName,
            rawName = ad.name,
            rssi = ad.rssi,
            confidence = confidence,
            applePayloadType = primaryPayloadType,
            lastSeenMs = ad.timestampMs,
            isPinned = isPinned,
        )
    }

    /**
     * Ranks candidates with pinned devices first, then higher confidence, then stronger RSSI.
     */
    fun rankCandidates(candidates: Collection<DetectedBleCandidate>): List<DetectedBleCandidate> {
        return candidates.sortedWith(
            compareByDescending<DetectedBleCandidate> { it.isPinned }
                .thenByDescending { it.confidence }
                .thenByDescending { it.rssi },
        )
    }

    /**
     * Safely parses Apple Continuity TLV records (`type`, `length`, `value...`) from raw
     * manufacturer data bytes. Never throws on empty, truncated, or malformed payloads.
     */
    internal fun parseAppleContinuityTypes(bytes: ByteArray): List<String> {
        if (bytes.size < 2) return emptyList()

        val discovered = mutableListOf<String>()
        var pos = 0
        while (pos + 1 < bytes.size) {
            val type = bytes[pos].toInt() and 0xFF
            val length = bytes[pos + 1].toInt() and 0xFF
            val payloadEnd = pos + 2 + length
            if (payloadEnd > bytes.size) {
                // Truncated TLV record; stop safely without throwing.
                break
            }

            APPLE_CONTINUITY_TYPES[type]?.let(discovered::add)
            pos = payloadEnd
        }
        return discovered
    }

    private fun isHidServiceUuid(uuid: String): Boolean {
        val normalized = uuid.trim()
        return normalized.equals(HID_SERVICE_UUID_SHORT, ignoreCase = true) ||
            normalized.equals(HID_SERVICE_UUID_FULL, ignoreCase = true)
    }

    private fun isSiriRemoteName(name: String): Boolean {
        val lowered = name.lowercase()
        return REMOTE_NAME_KEYWORDS.any { lowered.contains(it) }
    }

    private fun resolveDisplayName(
        rawName: String?,
        isPinned: Boolean,
        confidence: RemoteConfidence,
        applePayloadType: String?,
    ): String {
        val trimmedName = rawName?.trim()
        if (!trimmedName.isNullOrEmpty()) return trimmedName
        if (isPinned) return "Pinned Siri Remote"
        if (confidence == RemoteConfidence.High) return "Siri Remote"
        if (applePayloadType != null) return "Apple Device ($applePayloadType)"
        return "Apple BLE Device"
    }
}
