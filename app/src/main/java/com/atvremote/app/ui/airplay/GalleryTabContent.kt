package com.atvremote.app.ui.airplay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Airplay
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atvremote.app.airplay.GalleryMediaFilter
import com.atvremote.app.airplay.GalleryMediaItem
import com.atvremote.app.airplay.GalleryPermissionState
import com.atvremote.app.airplay.computeInSampleSize
import com.atvremote.app.airplay.computeTargetDimensions
import com.atvremote.app.airplay.formatGalleryDurationMs
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.app.viewmodel.AirPlayUiState
import com.atvremote.core.airplay.AirPlayMediaKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

object GalleryThumbnailCache {
    private const val MAX_CACHE_BYTES = 24 * 1024 * 1024
    private const val THUMBNAIL_PX = 280
    private const val MAX_CONCURRENT_LOADS = 4

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }

    private val loadSemaphore = Semaphore(MAX_CONCURRENT_LOADS)

    fun getCached(uriString: String): Bitmap? = cache.get(uriString)

    suspend fun loadThumbnail(
        context: Context,
        uriString: String,
        isVideo: Boolean,
    ): Bitmap? {
        cache.get(uriString)?.let { return it }
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            loadSemaphore.withPermit {
                cache.get(uriString)?.let { return@withPermit it }
                val uri = Uri.parse(uriString)
                val bitmap = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val signal = CancellationSignal()
                        val job = currentCoroutineContext().job
                        val handle = job.invokeOnCompletion { cause ->
                            if (cause != null) {
                                signal.cancel()
                            }
                        }
                        try {
                            appContext.contentResolver.loadThumbnail(
                                uri,
                                Size(THUMBNAIL_PX, THUMBNAIL_PX),
                                signal,
                            )
                        } finally {
                            handle.dispose()
                        }
                    } else {
                        loadThumbnailLegacy(appContext, uri, isVideo)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: VirtualMachineError) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                if (bitmap != null && !bitmap.isRecycled) {
                    cache.put(uriString, bitmap)
                }
                bitmap
            }
        }
    }

    private fun loadThumbnailLegacy(
        context: Context,
        uri: Uri,
        isVideo: Boolean,
    ): Bitmap? {
        return if (isVideo) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: return null
                val (targetW, targetH) = computeTargetDimensions(frame.width, frame.height, THUMBNAIL_PX)
                if (targetW != frame.width || targetH != frame.height) {
                    val scaled = Bitmap.createScaledBitmap(frame, targetW, targetH, true)
                    if (scaled !== frame) {
                        frame.recycle()
                    }
                    scaled
                } else {
                    frame
                }
            } finally {
                runCatching { retriever.release() }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val (targetW, targetH) = computeTargetDimensions(
                    width = info.size.width,
                    height = info.size.height,
                    maxDimensionPx = THUMBNAIL_PX,
                )
                if (targetW != info.size.width || targetH != info.size.height) {
                    decoder.setTargetSize(targetW, targetH)
                }
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val boundsStream = context.contentResolver.openInputStream(uri) ?: return null
            boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, THUMBNAIL_PX)
            }
            val decodeStream = context.contentResolver.openInputStream(uri) ?: return null
            decodeStream.use { BitmapFactory.decodeStream(it, null, opts) }
        }
    }
}

fun LazyGridScope.galleryTabGridItems(
    state: AirPlayUiState,
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onPickPhotosAndVideos: () -> Unit,
    onRefreshGallery: () -> Unit,
    onSelectFilter: (GalleryMediaFilter) -> Unit,
    onSelectAlbum: (String) -> Unit,
    onCycleSlideshowInterval: () -> Unit,
    onToggleLoopQueue: () -> Unit,
    onToggleAutoAdvance: () -> Unit,
    onCastAllVisible: () -> Unit,
    onCastSelected: () -> Unit,
    onToggleSelectionMode: (Boolean) -> Unit,
    onToggleItemSelection: (String) -> Unit,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onCastItem: (GalleryMediaItem) -> Unit,
) {
    val visibleItems = state.visibleGalleryItems
    val photoCount = state.galleryItems.count { it.kind == AirPlayMediaKind.Photo }
    val videoCount = state.galleryItems.count { it.kind == AirPlayMediaKind.Video }
    val activeUri = state.activeQueueUri
    val hasPermission = state.galleryPermissionState == GalleryPermissionState.FullGranted ||
        state.galleryPermissionState == GalleryPermissionState.PartialGranted
    val needsPermissionHero = !hasPermission && state.galleryItems.isEmpty()

    if (needsPermissionHero) {
        item(key = "gallery_permission_hero", span = { GridItemSpan(maxLineSpan) }) {
            GalleryPermissionHeroCard(
                isPermanentlyDenied = state.galleryPermissionState == GalleryPermissionState.PermanentlyDenied,
                onRequestPermission = onRequestPermission,
                onOpenAppSettings = onOpenAppSettings,
                onPickPhotosAndVideos = onPickPhotosAndVideos,
            )
        }
        return
    }

    if (state.galleryPermissionState == GalleryPermissionState.PartialGranted) {
        item(key = "gallery_partial_strip", span = { GridItemSpan(maxLineSpan) }) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AtvColors.Surface)
                    .border(0.75.dp, AtvColors.Amber.copy(alpha = 0.30f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                Text(
                    text = "Showing selected photos & videos",
                    color = AtvColors.TextSecondary,
                    fontSize = 12.5.sp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "Allow All",
                    color = AtvColors.Amber,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onRequestPermission)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }

    if (state.galleryError != null) {
        item(key = "gallery_error_banner", span = { GridItemSpan(maxLineSpan) }) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AtvColors.Surface)
                    .border(0.75.dp, AtvColors.Red.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = AtvColors.Red,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = state.galleryError,
                    color = AtvColors.TextPrimary,
                    fontSize = 12.5.sp,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onRefreshGallery,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text("Retry", color = AtvColors.Blue, fontSize = 12.5.sp)
                }
            }
        }
    }

    item(key = "gallery_controls", span = { GridItemSpan(maxLineSpan) }) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Button(
                onClick = if (state.isSelectionMode) onCastSelected else onCastAllVisible,
                enabled = !state.isCastingBusy && if (state.isSelectionMode) {
                    state.selectedGalleryUris.isNotEmpty()
                } else {
                    visibleItems.isNotEmpty()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = AtvColors.Blue,
                    contentColor = Color.White,
                    disabledContainerColor = AtvColors.ButtonFill,
                    disabledContentColor = AtvColors.TextSecondary,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                if (state.isCastingBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = Color.White,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Preparing…",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Airplay,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (state.isSelectionMode) {
                            "Cast Selected (${state.selectedGalleryUris.size})"
                        } else {
                            "Cast All (${visibleItems.size})"
                        },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (state.isSelectionMode) {
                    GalleryActionChip(
                        icon = Icons.Rounded.SelectAll,
                        label = "Select All",
                        onClick = onSelectAllVisible,
                        enabled = visibleItems.isNotEmpty(),
                    )
                    GalleryActionChip(
                        icon = Icons.Rounded.Close,
                        label = "Clear",
                        onClick = onClearSelection,
                        enabled = state.selectedGalleryUris.isNotEmpty(),
                    )
                    Spacer(Modifier.weight(1f))
                    GalleryActionChip(
                        icon = Icons.Rounded.Check,
                        label = "Done",
                        highlighted = true,
                        onClick = { onToggleSelectionMode(false) },
                    )
                } else {
                    GalleryActionChip(
                        icon = Icons.Rounded.Checklist,
                        label = "Select",
                        enabled = visibleItems.isNotEmpty(),
                        onClick = { onToggleSelectionMode(true) },
                    )
                    GalleryActionChip(
                        icon = Icons.Rounded.PhotoLibrary,
                        label = "Pick",
                        onClick = onPickPhotosAndVideos,
                    )
                    Spacer(Modifier.weight(1f))
                    if (hasPermission) {
                        IconButton(
                            onClick = onRefreshGallery,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(AtvColors.SurfaceElevated),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh gallery",
                                tint = AtvColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                item {
                    GalleryFilterChip(
                        label = "All (${state.galleryItems.size})",
                        selected = state.galleryFilter == GalleryMediaFilter.All,
                        onClick = { onSelectFilter(GalleryMediaFilter.All) },
                    )
                }
                item {
                    GalleryFilterChip(
                        label = "Photos ($photoCount)",
                        selected = state.galleryFilter == GalleryMediaFilter.Photos,
                        onClick = { onSelectFilter(GalleryMediaFilter.Photos) },
                    )
                }
                item {
                    GalleryFilterChip(
                        label = "Videos ($videoCount)",
                        selected = state.galleryFilter == GalleryMediaFilter.Videos,
                        onClick = { onSelectFilter(GalleryMediaFilter.Videos) },
                    )
                }
                item {
                    GalleryToggleChip(
                        icon = Icons.Rounded.Timer,
                        label = state.slideshowInterval.label,
                        selected = false,
                        onClick = onCycleSlideshowInterval,
                    )
                }
                item {
                    GalleryToggleChip(
                        icon = Icons.Rounded.Repeat,
                        label = "Loop",
                        selected = state.loopQueueEnabled,
                        onClick = onToggleLoopQueue,
                    )
                }
                item {
                    GalleryToggleChip(
                        icon = Icons.Rounded.PlayArrow,
                        label = "Auto",
                        selected = state.autoAdvanceEnabled,
                        onClick = onToggleAutoAdvance,
                    )
                }
            }

            if (state.galleryAlbums.size > 1) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(items = state.galleryAlbums, key = { "album_${it.id}" }) { album ->
                        GalleryFilterChip(
                            label = "${album.name} (${album.count})",
                            selected = album.id == state.selectedAlbumId,
                            onClick = { onSelectAlbum(album.id) },
                            compact = true,
                        )
                    }
                }
            }
        }
    }

    when {
        state.isLoadingGallery && state.galleryItems.isEmpty() -> {
            item(key = "gallery_loading", span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 40.dp),
                ) {
                    CircularProgressIndicator(
                        color = AtvColors.Blue,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(28.dp),
                    )
                    Text(
                        text = "Loading gallery…",
                        color = AtvColors.TextSecondary,
                        fontSize = 13.5.sp,
                    )
                }
            }
        }

        state.galleryItems.isNotEmpty() && visibleItems.isEmpty() -> {
            item(key = "gallery_filter_empty", span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(AtvColors.SurfaceElevated)
                        .border(0.75.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 20.dp, vertical = 28.dp),
                ) {
                    Text(
                        text = "No matching photos or videos",
                        color = AtvColors.TextPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Try switching the media filter or album above.",
                        color = AtvColors.TextSecondary,
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        visibleItems.isEmpty() -> {
            item(key = "gallery_empty", span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(AtvColors.SurfaceElevated)
                        .border(0.75.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 20.dp, vertical = 28.dp),
                ) {
                    Text(
                        text = "No photos or videos found",
                        color = AtvColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Pick photos and videos directly or refresh after adding media.",
                        color = AtvColors.TextSecondary,
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedButton(
                        onClick = onPickPhotosAndVideos,
                        border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.14f)),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Pick Photos & Videos", color = AtvColors.TextPrimary, fontSize = 13.5.sp)
                    }
                }
            }
        }

        else -> {
            val selectedOrderMap = state.selectedGalleryUris
                .withIndex()
                .associate { (idx, uri) -> uri to (idx + 1) }

            items(
                items = visibleItems,
                key = { it.uriString },
                contentType = { it.kind },
            ) { item ->
                val selectedOrder = selectedOrderMap[item.uriString]
                GalleryGridTile(
                    item = item,
                    isOnTv = item.uriString == activeUri,
                    isSelectionMode = state.isSelectionMode,
                    selectedOrder = selectedOrder,
                    onClick = {
                        if (state.isSelectionMode) {
                            onToggleItemSelection(item.uriString)
                        } else {
                            onCastItem(item)
                        }
                    },
                    onLongClick = {
                        if (!state.isSelectionMode) {
                            onToggleSelectionMode(true)
                        }
                        onToggleItemSelection(item.uriString)
                    },
                )
            }
        }
    }
}

@Composable
private fun GalleryPermissionHeroCard(
    isPermanentlyDenied: Boolean,
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onPickPhotosAndVideos: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(AtvColors.SurfaceElevated)
            .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
            .padding(horizontal = 20.dp, vertical = 24.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(AtvColors.Blue.copy(alpha = 0.16f)),
        ) {
            Icon(
                imageVector = Icons.Rounded.PhotoLibrary,
                contentDescription = null,
                tint = AtvColors.Blue,
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Cast Your Phone Gallery",
            color = AtvColors.TextPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (isPermanentlyDenied) {
                "Gallery permission is turned off. Open Settings to allow access, or pick specific photos and videos below."
            } else {
                "Allow access to browse all your photos and videos here and cast them continuously to Apple TV."
            },
            color = AtvColors.TextSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        Button(
            onClick = if (isPermanentlyDenied) onOpenAppSettings else onRequestPermission,
            colors = ButtonDefaults.buttonColors(
                containerColor = AtvColors.Blue,
                contentColor = Color.White,
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Text(
                text = if (isPermanentlyDenied) "Open App Settings" else "Allow Gallery Access",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onPickPhotosAndVideos,
            border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.14f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = AtvColors.TextPrimary),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
        ) {
            Text(
                text = "Pick Photos & Videos",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun GalleryActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean = true,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val bg = if (highlighted) AtvColors.Blue.copy(alpha = 0.20f) else AtvColors.SurfaceElevated
    val fg = when {
        !enabled -> AtvColors.TextTertiary
        highlighted -> AtvColors.Blue
        else -> AtvColors.TextPrimary
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(50),
        color = bg,
        border = BorderStroke(
            width = 0.75.dp,
            color = if (highlighted) AtvColors.Blue.copy(alpha = 0.50f) else Color.White.copy(alpha = 0.09f),
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                color = fg,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun GalleryFilterChip(
    label: String,
    selected: Boolean,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) AtvColors.Blue.copy(alpha = 0.22f) else AtvColors.SurfaceElevated,
        border = BorderStroke(
            width = 0.75.dp,
            color = if (selected) AtvColors.Blue else Color.White.copy(alpha = 0.08f),
        ),
    ) {
        Text(
            text = label,
            color = if (selected) AtvColors.Blue else AtvColors.TextPrimary,
            fontSize = if (compact) 12.sp else 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(
                horizontal = if (compact) 11.dp else 12.dp,
                vertical = if (compact) 6.dp else 7.dp,
            ),
        )
    }
}

@Composable
private fun GalleryToggleChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) AtvColors.Green.copy(alpha = 0.20f) else AtvColors.SurfaceElevated,
        border = BorderStroke(
            width = 0.75.dp,
            color = if (selected) AtvColors.Green else Color.White.copy(alpha = 0.08f),
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) AtvColors.Green else AtvColors.TextSecondary,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                color = if (selected) AtvColors.Green else AtvColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryGridTile(
    item: GalleryMediaItem,
    isOnTv: Boolean,
    isSelectionMode: Boolean,
    selectedOrder: Int?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val isVideo = item.kind == AirPlayMediaKind.Video
    var thumbnail by remember(item.uriString) {
        mutableStateOf(GalleryThumbnailCache.getCached(item.uriString))
    }
    LaunchedEffect(item.uriString) {
        val current = thumbnail
        if (current == null || current.isRecycled) {
            thumbnail = GalleryThumbnailCache.loadThumbnail(
                context = context,
                uriString = item.uriString,
                isVideo = isVideo,
            )
        }
    }

    val isSelected = selectedOrder != null
    val borderColor = when {
        isOnTv -> AtvColors.Green
        isSelected -> AtvColors.Blue
        else -> Color.White.copy(alpha = 0.06f)
    }
    val borderWidth = if (isOnTv || isSelected) 2.dp else 0.5.dp

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(AtvColors.SurfaceElevated)
            .border(borderWidth, borderColor, RoundedCornerShape(10.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        val bmp = thumbnail
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = if (isVideo) Icons.Rounded.Movie else Icons.Rounded.Photo,
                contentDescription = item.displayName,
                tint = AtvColors.TextTertiary,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(28.dp),
            )
        }

        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(AtvColors.Blue.copy(alpha = 0.22f)),
            )
        }

        if (isOnTv) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(50))
                    .background(AtvColors.Green)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = "On TV",
                    color = Color.Black,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        if (isVideo) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(11.dp),
                )
                Text(
                    text = if (item.durationMs > 0L) formatGalleryDurationMs(item.durationMs) else "VIDEO",
                    color = Color.White,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (isSelectionMode) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) AtvColors.Blue else Color.Black.copy(alpha = 0.45f),
                    )
                    .border(
                        width = 1.5.dp,
                        color = if (isSelected) AtvColors.Blue else Color.White.copy(alpha = 0.85f),
                        shape = CircleShape,
                    ),
            ) {
                if (isSelected) {
                    Text(
                        text = selectedOrder.toString(),
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}
