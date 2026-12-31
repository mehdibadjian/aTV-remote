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

    @Test
    fun computeLetterboxRect_fitsLandscapePortraitSquareAndExact16x9() {
        val exact = computeLetterboxRect(1920, 1080, 1920, 1080)
        assertEquals(0f, exact[0], 0.01f)
        assertEquals(0f, exact[1], 0.01f)
        assertEquals(1920f, exact[2], 0.01f)
        assertEquals(1080f, exact[3], 0.01f)

        val portrait = computeLetterboxRect(1080, 1920, 1920, 1080)
        assertEquals(656.25f, portrait[0], 0.01f)
        assertEquals(0f, portrait[1], 0.01f)
        assertEquals(1263.75f, portrait[2], 0.01f)
        assertEquals(1080f, portrait[3], 0.01f)

        val square = computeLetterboxRect(1000, 1000, 1920, 1080)
        assertEquals(420f, square[0], 0.01f)
        assertEquals(0f, square[1], 0.01f)
        assertEquals(1500f, square[2], 0.01f)
        assertEquals(1080f, square[3], 0.01f)

        val ultrawide = computeLetterboxRect(3840, 1080, 1920, 1080)
        assertEquals(0f, ultrawide[0], 0.01f)
        assertEquals(270f, ultrawide[1], 0.01f)
        assertEquals(1920f, ultrawide[2], 0.01f)
        assertEquals(810f, ultrawide[3], 0.01f)
    }

    @Test
    fun buildStillPhotoMp4Name_normalizesExtensionAndBlankNames() {
        assertEquals("Sunset.mp4", buildStillPhotoMp4Name("Sunset.jpg"))
        assertEquals("image.mp4", buildStillPhotoMp4Name("image.HEIC"))
        assertEquals("IMG_001.mp4", buildStillPhotoMp4Name("IMG_001"))
        assertEquals("photo.mp4", buildStillPhotoMp4Name("   "))
    }
}
