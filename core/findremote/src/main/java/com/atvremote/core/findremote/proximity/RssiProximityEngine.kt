package com.atvremote.core.findremote.proximity

/**
 * Coarse proximity buckets derived from smoothed BLE RSSI with exit hysteresis.
 */
enum class ProximityZone {
    Searching,
    Far,
    Near,
    VeryClose,
    Here,
}

/**
 * Directional movement hint comparing recent filtered RSSI samples against prior samples.
 */
enum class ProximityTrend {
    Steady,
    GettingCloser,
    MovingAway,
}

/**
 * Processed proximity snapshot ready for UI rendering and haptic pulsing.
 */
data class ProximityReading(
    val zone: ProximityZone,
    val smoothedRssi: Float?,
    val normalizedStrength: Float,
    val trend: ProximityTrend,
    val hapticIntervalMs: Long?,
    val lastSeenAgeMs: Long?,
    val signalLabel: String,
)

/**
 * Pure Kotlin RSSI signal processor with median-of-3 spike rejection, exponential moving average
 * smoothing, hysteresis-stabilized proximity zones, trend detection, and stale-signal decay.
 */
class RssiProximityEngine(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val rawWindow = ArrayDeque<Int>(MEDIAN_WINDOW_SIZE)
    private val recentFilteredSamples = ArrayDeque<Float>(TREND_WINDOW_SIZE * 2)

    private var smoothedRssi: Float? = null
    private var currentZone: ProximityZone = ProximityZone.Searching
    private var lastSampleTimestampMs: Long? = null

    /**
     * Records a new raw BLE RSSI measurement (in dBm) and returns the updated [ProximityReading].
     */
    @Synchronized
    fun recordSample(rssi: Int, timestampMs: Long = nowMs()): ProximityReading {
        val previousTimestamp = lastSampleTimestampMs
        if (previousTimestamp != null && (timestampMs - previousTimestamp) > STALE_TIMEOUT_MS) {
            clearInternalState()
        }

        lastSampleTimestampMs = timestampMs

        if (rawWindow.size == MEDIAN_WINDOW_SIZE) {
            rawWindow.removeFirst()
        }
        rawWindow.addLast(rssi)

        val medianRssi = computeMedian(rawWindow)
        val previousSmoothed = smoothedRssi
        val nextSmoothed = if (previousSmoothed == null) {
            medianRssi
        } else {
            EMA_ALPHA * medianRssi + (1f - EMA_ALPHA) * previousSmoothed
        }
        smoothedRssi = nextSmoothed

        if (recentFilteredSamples.size == TREND_WINDOW_SIZE * 2) {
            recentFilteredSamples.removeFirst()
        }
        recentFilteredSamples.addLast(medianRssi)

        currentZone = resolveZone(nextSmoothed, currentZone)

        return buildActiveReading(
            rssi = nextSmoothed,
            zone = currentZone,
            ageMs = 0L,
        )
    }

    /**
     * Re-evaluates the current proximity reading at [timestampMs], decaying to
     * [ProximityZone.Searching] if no sample exists or the latest sample is stale.
     */
    @Synchronized
    fun evaluate(timestampMs: Long = nowMs()): ProximityReading {
        val lastTimestamp = lastSampleTimestampMs
        val currentSmoothed = smoothedRssi
        if (lastTimestamp == null || currentSmoothed == null) {
            return searchingReading(lastSeenAgeMs = null)
        }

        val ageMs = (timestampMs - lastTimestamp).coerceAtLeast(0L)
        if (ageMs > STALE_TIMEOUT_MS) {
            currentZone = ProximityZone.Searching
            return searchingReading(lastSeenAgeMs = ageMs)
        }

        return buildActiveReading(
            rssi = currentSmoothed,
            zone = currentZone,
            ageMs = ageMs,
        )
    }

    /**
     * Clears all buffered RSSI samples, smoothing state, and zone history.
     */
    @Synchronized
    fun reset() {
        clearInternalState()
    }

    private fun clearInternalState() {
        rawWindow.clear()
        recentFilteredSamples.clear()
        smoothedRssi = null
        currentZone = ProximityZone.Searching
        lastSampleTimestampMs = null
    }

    private fun buildActiveReading(
        rssi: Float,
        zone: ProximityZone,
        ageMs: Long,
    ): ProximityReading = ProximityReading(
        zone = zone,
        smoothedRssi = rssi,
        normalizedStrength = normalizeStrength(rssi),
        trend = computeTrend(),
        hapticIntervalMs = zone.hapticIntervalMs(),
        lastSeenAgeMs = ageMs,
        signalLabel = zone.signalLabel(),
    )

    private fun computeTrend(): ProximityTrend {
        val requiredSamples = TREND_WINDOW_SIZE * 2
        if (recentFilteredSamples.size < requiredSamples) {
            return ProximityTrend.Steady
        }

        var priorSum = 0f
        var recentSum = 0f
        for (i in 0 until TREND_WINDOW_SIZE) {
            priorSum += recentFilteredSamples[i]
            recentSum += recentFilteredSamples[i + TREND_WINDOW_SIZE]
        }

        val delta = (recentSum / TREND_WINDOW_SIZE) - (priorSum / TREND_WINDOW_SIZE)
        return when {
            delta >= TREND_DELTA_THRESHOLD_DB -> ProximityTrend.GettingCloser
            delta <= -TREND_DELTA_THRESHOLD_DB -> ProximityTrend.MovingAway
            else -> ProximityTrend.Steady
        }
    }

    private fun computeMedian(samples: ArrayDeque<Int>): Float {
        return when (samples.size) {
            1 -> samples[0].toFloat()
            2 -> (samples[0] + samples[1]) / 2f
            else -> {
                val sorted = samples.sorted()
                sorted[sorted.size / 2].toFloat()
            }
        }
    }

    private fun normalizeStrength(rssi: Float): Float {
        return ((rssi - MIN_RSSI_DBM) / (MAX_RSSI_DBM - MIN_RSSI_DBM)).coerceIn(0f, 1f)
    }

    private fun resolveZone(rssi: Float, previousZone: ProximityZone): ProximityZone {
        val hereExit = HERE_THRESHOLD_DBM - HYSTERESIS_DB
        val veryCloseExit = VERY_CLOSE_THRESHOLD_DBM - HYSTERESIS_DB
        val nearExit = NEAR_THRESHOLD_DBM - HYSTERESIS_DB

        return when (previousZone) {
            ProximityZone.Here -> when {
                rssi >= hereExit -> ProximityZone.Here
                rssi >= VERY_CLOSE_THRESHOLD_DBM -> ProximityZone.VeryClose
                rssi >= NEAR_THRESHOLD_DBM -> ProximityZone.Near
                else -> ProximityZone.Far
            }

            ProximityZone.VeryClose -> when {
                rssi >= HERE_THRESHOLD_DBM -> ProximityZone.Here
                rssi >= veryCloseExit -> ProximityZone.VeryClose
                rssi >= NEAR_THRESHOLD_DBM -> ProximityZone.Near
                else -> ProximityZone.Far
            }

            ProximityZone.Near -> when {
                rssi >= HERE_THRESHOLD_DBM -> ProximityZone.Here
                rssi >= VERY_CLOSE_THRESHOLD_DBM -> ProximityZone.VeryClose
                rssi >= nearExit -> ProximityZone.Near
                else -> ProximityZone.Far
            }

            ProximityZone.Far,
            ProximityZone.Searching,
            -> when {
                rssi >= HERE_THRESHOLD_DBM -> ProximityZone.Here
                rssi >= VERY_CLOSE_THRESHOLD_DBM -> ProximityZone.VeryClose
                rssi >= NEAR_THRESHOLD_DBM -> ProximityZone.Near
                else -> ProximityZone.Far
            }
        }
    }

    private fun searchingReading(lastSeenAgeMs: Long?): ProximityReading = ProximityReading(
        zone = ProximityZone.Searching,
        smoothedRssi = null,
        normalizedStrength = 0f,
        trend = ProximityTrend.Steady,
        hapticIntervalMs = null,
        lastSeenAgeMs = lastSeenAgeMs,
        signalLabel = LABEL_SEARCHING,
    )

    private fun ProximityZone.hapticIntervalMs(): Long? = when (this) {
        ProximityZone.Here -> HAPTIC_HERE_MS
        ProximityZone.VeryClose -> HAPTIC_VERY_CLOSE_MS
        ProximityZone.Near -> HAPTIC_NEAR_MS
        ProximityZone.Far -> HAPTIC_FAR_MS
        ProximityZone.Searching -> null
    }

    private fun ProximityZone.signalLabel(): String = when (this) {
        ProximityZone.Here -> LABEL_HERE
        ProximityZone.VeryClose -> LABEL_VERY_CLOSE
        ProximityZone.Near -> LABEL_NEAR
        ProximityZone.Far -> LABEL_FAR
        ProximityZone.Searching -> LABEL_SEARCHING
    }

    companion object {
        const val MEDIAN_WINDOW_SIZE = 3
        const val EMA_ALPHA = 0.30f

        const val MIN_RSSI_DBM = -92f
        const val MAX_RSSI_DBM = -38f

        const val HERE_THRESHOLD_DBM = -46f
        const val VERY_CLOSE_THRESHOLD_DBM = -58f
        const val NEAR_THRESHOLD_DBM = -72f
        const val HYSTERESIS_DB = 2.5f

        const val STALE_TIMEOUT_MS = 5_000L
        const val TREND_WINDOW_SIZE = 4
        const val TREND_DELTA_THRESHOLD_DB = 2.5f

        const val HAPTIC_HERE_MS = 180L
        const val HAPTIC_VERY_CLOSE_MS = 340L
        const val HAPTIC_NEAR_MS = 620L
        const val HAPTIC_FAR_MS = 1150L

        const val LABEL_SEARCHING = "Searching…"
        const val LABEL_FAR = "Far"
        const val LABEL_NEAR = "Near"
        const val LABEL_VERY_CLOSE = "Very close"
        const val LABEL_HERE = "Right here"
    }
}
