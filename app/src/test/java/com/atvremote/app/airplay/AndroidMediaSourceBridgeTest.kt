package com.atvremote.app.airplay

import org.junit.Assert.assertEquals
import org.junit.Test

class AndroidMediaSourceBridgeTest {

    @Test
    fun computeTargetDimensions_preservesDimensionsWithinLimitOrDisabled() {
        assertEquals(1920 to 1080, computeTargetDimensions(1920, 1080, 3840))
        assertEquals(3840 to 2160, computeTargetDimensions(3840, 2160, 3840))
        assertEquals(6000 to 4000, computeTargetDimensions(6000, 4000, 0))
        assertEquals(6000 to 4000, computeTargetDimensions(6000, 4000, -1))
    }

    @Test
    fun computeTargetDimensions_downscalesLandscapeAndPortraitPreservingAspectRatio() {
        assertEquals(3840 to 2560, computeTargetDimensions(6000, 4000, 3840))
        assertEquals(1920 to 3840, computeTargetDimensions(3000, 6000, 3840))
    }

    @Test
    fun computeTargetDimensions_clampsMinimumDimensionToOne() {
        assertEquals(100 to 1, computeTargetDimensions(10000, 1, 100))
        assertEquals(1 to 100, computeTargetDimensions(1, 10000, 100))
    }

    @Test
    fun computeInSampleSize_returnsPowerOfTwoForOversizedImages() {
        assertEquals(1, computeInSampleSize(1920, 1080, 3840))
        assertEquals(1, computeInSampleSize(3840, 2160, 3840))
        assertEquals(1, computeInSampleSize(6000, 4000, 3840))
        assertEquals(2, computeInSampleSize(8000, 6000, 3840))
        assertEquals(4, computeInSampleSize(16000, 12000, 3840))
        assertEquals(1, computeInSampleSize(8000, 6000, 0))
    }
}
