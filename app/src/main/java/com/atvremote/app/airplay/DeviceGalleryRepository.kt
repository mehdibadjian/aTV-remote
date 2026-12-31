package com.atvremote.app.airplay

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import com.atvremote.core.airplay.AirPlayMediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

data class GalleryMediaItem(
    val id: Long,
    val uriString: String,
    val displayName: String,
    val mimeType: String,
    val kind: AirPlayMediaKind,
    val bucketId: String = "",
    val bucketName: String = "Gallery",
    val dateAddedSeconds: Long = 0L,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
)

data class GalleryAlbum(
    val id: String,
    val name: String,
    val count: Int,
)

enum class GalleryMediaFilter(val label: String) {
    All("All"),
    Photos("Photos"),
    Videos("Videos"),
}

enum class GalleryPermissionState {
    Unknown,
    Denied,
    PermanentlyDenied,
    PartialGranted,
    FullGranted,
}

enum class SlideshowInterval(val seconds: Int, val label: String) {
    Fast(4, "4s"),
    Medium(7, "7s"),
    Slow(12, "12s"),
    Long(20, "20s");

    fun next(): SlideshowInterval {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

interface DeviceGalleryRepository {
    suspend fun loadGalleryMedia(limit: Int = DEFAULT_GALLERY_LIMIT): List<GalleryMediaItem>

    companion object {
        const val DEFAULT_GALLERY_LIMIT = 5_000
    }
}

object EmptyDeviceGalleryRepository : DeviceGalleryRepository {
    override suspend fun loadGalleryMedia(limit: Int): List<GalleryMediaItem> = emptyList()
}

class AndroidDeviceGalleryRepository(
    context: Context,
) : DeviceGalleryRepository {

    private val contentResolver: ContentResolver = context.applicationContext.contentResolver

    override suspend fun loadGalleryMedia(limit: Int): List<GalleryMediaItem> = withContext(Dispatchers.IO) {
        if (limit <= 0) return@withContext emptyList()
        val combined = ArrayList<GalleryMediaItem>()
        combined.addAll(queryImages(limit))
        combined.addAll(queryVideos(limit))
        combined.sortWith(
            compareByDescending<GalleryMediaItem> { it.dateAddedSeconds }
                .thenByDescending { it.id },
        )
        if (combined.size > limit) combined.subList(0, limit).toList() else combined
    }

    private fun queryImages(limit: Int): List<GalleryMediaItem> {
        val projection = ArrayList<String>().apply {
            add(MediaStore.Images.Media._ID)
            add(MediaStore.Images.Media.DISPLAY_NAME)
            add(MediaStore.Images.Media.MIME_TYPE)
            add(MediaStore.Images.Media.DATE_ADDED)
            add(MediaStore.Images.Media.SIZE)
            add(MediaStore.Images.Media.BUCKET_ID)
            add(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
        }.toTypedArray()

        val selectionParts = mutableListOf("${MediaStore.Images.Media.SIZE} > 0")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selectionParts += "${MediaStore.MediaColumns.IS_PENDING} = 0"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            selectionParts += "${MediaStore.MediaColumns.IS_TRASHED} = 0"
        }
        val selection = selectionParts.joinToString(" AND ")
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI

        val results = ArrayList<GalleryMediaItem>()
        try {
            contentResolver.query(
                collection,
                projection,
                selection,
                null,
                sortOrder,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
                val dateCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                val sizeCol = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
                val bucketIdCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_ID)
                val bucketNameCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)

                while (cursor.moveToNext() && results.size < limit) {
                    val id = cursor.getLong(idCol)
                    val displayName = nameCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getString(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
                        ?: "Photo $id"
                    val mimeType = mimeCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getString(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
                        ?: "image/jpeg"
                    val dateAdded = dateCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getLong(it) } ?: 0L
                    val sizeBytes = sizeCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getLong(it) } ?: 0L
                    val bucketId = bucketIdCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getString(it)?.trim().orEmpty() }.orEmpty()
                    val bucketName = bucketNameCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getString(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
                        ?: "Gallery"

                    val uri = ContentUris.withAppendedId(collection, id)
                    results += GalleryMediaItem(
                        id = id,
                        uriString = uri.toString(),
                        displayName = displayName,
                        mimeType = mimeType,
                        kind = AirPlayMediaKind.Photo,
                        bucketId = bucketId,
                        bucketName = bucketName,
                        dateAddedSeconds = dateAdded,
                        durationMs = 0L,
                        sizeBytes = sizeBytes,
                    )
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return results
    }

    private fun queryVideos(limit: Int): List<GalleryMediaItem> {
        val projection = ArrayList<String>().apply {
            add(MediaStore.Video.Media._ID)
            add(MediaStore.Video.Media.DISPLAY_NAME)
            add(MediaStore.Video.Media.MIME_TYPE)
            add(MediaStore.Video.Media.DATE_ADDED)
            add(MediaStore.Video.Media.SIZE)
            add(MediaStore.Video.Media.DURATION)
            add(MediaStore.Video.Media.BUCKET_ID)
            add(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
        }.toTypedArray()

        val selectionParts = mutableListOf("${MediaStore.Video.Media.SIZE} > 0")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selectionParts += "${MediaStore.MediaColumns.IS_PENDING} = 0"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            selectionParts += "${MediaStore.MediaColumns.IS_TRASHED} = 0"
        }
        val selection = selectionParts.joinToString(" AND ")
        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI

        val results = ArrayList<GalleryMediaItem>()
        try {
            contentResolver.query(
                collection,
                projection,
                selection,
                null,
                sortOrder,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
                val dateCol = cursor.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
                val sizeCol = cursor.getColumnIndex(MediaStore.Video.Media.SIZE)
                val durationCol = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
                val bucketIdCol = cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_ID)
                val bucketNameCol = cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)

                while (cursor.moveToNext() && results.size < limit) {
                    val id = cursor.getLong(idCol)
                    val displayName = nameCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getString(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
                        ?: "Video $id"
                    val mimeType = mimeCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getString(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
                        ?: "video/mp4"
                    val dateAdded = dateCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getLong(it) } ?: 0L
                    val sizeBytes = sizeCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getLong(it) } ?: 0L
                    val durationMs = durationCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getLong(it).coerceAtLeast(0L) } ?: 0L
                    val bucketId = bucketIdCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getString(it)?.trim().orEmpty() }.orEmpty()
                    val bucketName = bucketNameCol.takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { cursor.getString(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
                        ?: "Gallery"

                    val uri = ContentUris.withAppendedId(collection, id)
                    results += GalleryMediaItem(
                        id = id,
                        uriString = uri.toString(),
                        displayName = displayName,
                        mimeType = mimeType,
                        kind = AirPlayMediaKind.Video,
                        bucketId = bucketId,
                        bucketName = bucketName,
                        dateAddedSeconds = dateAdded,
                        durationMs = durationMs,
                        sizeBytes = sizeBytes,
                    )
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return results
    }
}

fun requiredGalleryPermissions(sdkInt: Int = Build.VERSION.SDK_INT): Array<String> = when {
    sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    sdkInt >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
    )
    else -> arrayOf(
        Manifest.permission.READ_EXTERNAL_STORAGE,
    )
}

fun evaluateGalleryPermissionState(
    sdkInt: Int,
    hasImages: Boolean,
    hasVideos: Boolean,
    hasVisualUserSelected: Boolean,
    hasReadExternalStorage: Boolean,
    permanentlyDenied: Boolean = false,
): GalleryPermissionState {
    return when {
        sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> when {
            hasImages && hasVideos -> GalleryPermissionState.FullGranted
            hasVisualUserSelected || hasImages || hasVideos -> GalleryPermissionState.PartialGranted
            permanentlyDenied -> GalleryPermissionState.PermanentlyDenied
            else -> GalleryPermissionState.Denied
        }
        sdkInt >= Build.VERSION_CODES.TIRAMISU -> when {
            hasImages && hasVideos -> GalleryPermissionState.FullGranted
            hasImages || hasVideos -> GalleryPermissionState.PartialGranted
            permanentlyDenied -> GalleryPermissionState.PermanentlyDenied
            else -> GalleryPermissionState.Denied
        }
        else -> when {
            hasReadExternalStorage -> GalleryPermissionState.FullGranted
            permanentlyDenied -> GalleryPermissionState.PermanentlyDenied
            else -> GalleryPermissionState.Denied
        }
    }
}

fun buildGalleryAlbums(items: List<GalleryMediaItem>): List<GalleryAlbum> {
    if (items.isEmpty()) return emptyList()
    val grouped = LinkedHashMap<String, Pair<String, Int>>()
    for (item in items) {
        val key = item.bucketId.ifBlank { item.bucketName.lowercase(Locale.ROOT) }
        val name = item.bucketName.ifBlank { "Gallery" }
        val existing = grouped[key]
        if (existing == null) {
            grouped[key] = name to 1
        } else {
            grouped[key] = existing.first to (existing.second + 1)
        }
    }

    val sortedAlbums = grouped.entries
        .map { (id, info) -> GalleryAlbum(id = id, name = info.first, count = info.second) }
        .sortedWith(
            compareByDescending<GalleryAlbum> { it.name.equals("Camera", ignoreCase = true) }
                .thenByDescending { it.count }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
        )

    return buildList(sortedAlbums.size + 1) {
        add(GalleryAlbum(id = ALL_ALBUMS_ID, name = "All Media", count = items.size))
        addAll(sortedAlbums)
    }
}

fun filterGalleryItems(
    items: List<GalleryMediaItem>,
    filter: GalleryMediaFilter,
    albumId: String,
): List<GalleryMediaItem> {
    return items.filter { item ->
        val matchesType = when (filter) {
            GalleryMediaFilter.All -> true
            GalleryMediaFilter.Photos -> item.kind == AirPlayMediaKind.Photo
            GalleryMediaFilter.Videos -> item.kind == AirPlayMediaKind.Video
        }
        val matchesAlbum = albumId.isBlank() ||
            item.bucketId.ifBlank { item.bucketName.lowercase(Locale.ROOT) } == albumId
        matchesType && matchesAlbum
    }
}

fun formatGalleryDurationMs(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

const val ALL_ALBUMS_ID = ""
