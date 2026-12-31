package com.atvremote.app.airplay

import android.Manifest
import com.atvremote.core.airplay.AirPlayMediaKind
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DeviceGalleryRepositoryTest {

    @Test
    fun buildGalleryAlbums_pinsAllMediaFirstAndCameraSecondThenSortsByCount() {
        val items = listOf(
            sampleItem(1, "content://1", AirPlayMediaKind.Photo, bucketId = "downloads", bucketName = "Downloads"),
            sampleItem(2, "content://2", AirPlayMediaKind.Photo, bucketId = "downloads", bucketName = "Downloads"),
            sampleItem(3, "content://3", AirPlayMediaKind.Video, bucketId = "downloads", bucketName = "Downloads"),
            sampleItem(4, "content://4", AirPlayMediaKind.Photo, bucketId = "camera", bucketName = "Camera"),
            sampleItem(5, "content://5", AirPlayMediaKind.Photo, bucketId = "screenshots", bucketName = "Screenshots"),
            sampleItem(6, "content://6", AirPlayMediaKind.Video, bucketId = "alpha", bucketName = "Alpha"),
        )

        val albums = buildGalleryAlbums(items)

        assertEquals(5, albums.size)
        assertEquals(ALL_ALBUMS_ID, albums[0].id)
        assertEquals("All Media", albums[0].name)
        assertEquals(6, albums[0].count)

        assertEquals("camera", albums[1].id)
        assertEquals("Camera", albums[1].name)
        assertEquals(1, albums[1].count)

        assertEquals("downloads", albums[2].id)
        assertEquals(3, albums[2].count)

        // Tied count (1) sorted alphabetically by name
        assertEquals("Alpha", albums[3].name)
        assertEquals("Screenshots", albums[4].name)
    }

    @Test
    fun filterGalleryItems_filtersByMediaKindAndAlbum() {
        val items = listOf(
            sampleItem(1, "content://1", AirPlayMediaKind.Photo, bucketId = "camera", bucketName = "Camera"),
            sampleItem(2, "content://2", AirPlayMediaKind.Video, bucketId = "camera", bucketName = "Camera"),
            sampleItem(3, "content://3", AirPlayMediaKind.Photo, bucketId = "trips", bucketName = "Trips"),
            sampleItem(4, "content://4", AirPlayMediaKind.Video, bucketId = "trips", bucketName = "Trips"),
        )

        assertEquals(4, filterGalleryItems(items, GalleryMediaFilter.All, ALL_ALBUMS_ID).size)
        assertEquals(
            listOf("content://1", "content://3"),
            filterGalleryItems(items, GalleryMediaFilter.Photos, ALL_ALBUMS_ID).map { it.uriString },
        )
        assertEquals(
            listOf("content://2", "content://4"),
            filterGalleryItems(items, GalleryMediaFilter.Videos, ALL_ALBUMS_ID).map { it.uriString },
        )
        assertEquals(
            listOf("content://2"),
            filterGalleryItems(items, GalleryMediaFilter.Videos, "camera").map { it.uriString },
        )
        assertTrue(filterGalleryItems(items, GalleryMediaFilter.Photos, "missing").isEmpty())
    }

    @Test
    fun requiredAndEvaluateGalleryPermissions_coverApi34Api33AndApi32() {
        val api34Perms = requiredGalleryPermissions(34).toSet()
        assertEquals(
            setOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            ),
            api34Perms,
        )
        val api33Perms = requiredGalleryPermissions(33).toSet()
        assertEquals(
            setOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
            ),
            api33Perms,
        )
        assertEquals(
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE),
            requiredGalleryPermissions(32).toList(),
        )

        assertEquals(
            GalleryPermissionState.FullGranted,
            evaluateGalleryPermissionState(34, hasImages = true, hasVideos = true, hasVisualUserSelected = true, hasReadExternalStorage = false),
        )
        assertEquals(
            GalleryPermissionState.PartialGranted,
            evaluateGalleryPermissionState(34, hasImages = false, hasVideos = false, hasVisualUserSelected = true, hasReadExternalStorage = false),
        )
        assertEquals(
            GalleryPermissionState.Denied,
            evaluateGalleryPermissionState(34, hasImages = false, hasVideos = false, hasVisualUserSelected = false, hasReadExternalStorage = false),
        )
        assertEquals(
            GalleryPermissionState.PermanentlyDenied,
            evaluateGalleryPermissionState(34, hasImages = false, hasVideos = false, hasVisualUserSelected = false, hasReadExternalStorage = false, permanentlyDenied = true),
        )
        assertEquals(
            GalleryPermissionState.FullGranted,
            evaluateGalleryPermissionState(33, hasImages = true, hasVideos = true, hasVisualUserSelected = false, hasReadExternalStorage = false),
        )
        assertEquals(
            GalleryPermissionState.PartialGranted,
            evaluateGalleryPermissionState(33, hasImages = true, hasVideos = false, hasVisualUserSelected = false, hasReadExternalStorage = false),
        )
        assertEquals(
            GalleryPermissionState.FullGranted,
            evaluateGalleryPermissionState(32, hasImages = false, hasVideos = false, hasVisualUserSelected = false, hasReadExternalStorage = true),
        )
        assertEquals(
            GalleryPermissionState.Denied,
            evaluateGalleryPermissionState(32, hasImages = false, hasVideos = false, hasVisualUserSelected = false, hasReadExternalStorage = false),
        )
    }

    @Test
    fun formatGalleryDurationMs_formatsMinutesAndHours() {
        assertEquals("0:00", formatGalleryDurationMs(0L))
        assertEquals("0:24", formatGalleryDurationMs(24_900L))
        assertEquals("2:05", formatGalleryDurationMs(125_000L))
        assertEquals("1:05:12", formatGalleryDurationMs((3600L + 5 * 60L + 12L) * 1000L))
    }

    private fun sampleItem(
        id: Long,
        uri: String,
        kind: AirPlayMediaKind,
        bucketId: String,
        bucketName: String,
    ) = GalleryMediaItem(
        id = id,
        uriString = uri,
        displayName = "item_$id",
        mimeType = if (kind == AirPlayMediaKind.Video) "video/mp4" else "image/jpeg",
        kind = kind,
        bucketId = bucketId,
        bucketName = bucketName,
    )
}
