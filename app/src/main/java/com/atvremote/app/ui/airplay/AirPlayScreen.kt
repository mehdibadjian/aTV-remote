package com.atvremote.app.ui.airplay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Airplay
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.atvremote.app.airplay.GalleryMediaItem
import com.atvremote.app.airplay.GalleryPermissionState
import com.atvremote.app.airplay.evaluateGalleryPermissionState
import com.atvremote.app.airplay.requiredGalleryPermissions
import com.atvremote.app.ui.pairing.PairingPinSheet
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.app.viewmodel.AirPlaySampleStream
import com.atvremote.app.viewmodel.AirPlayTab
import com.atvremote.app.viewmodel.AirPlayUiState
import com.atvremote.app.viewmodel.AirPlayViewModel
import com.atvremote.app.viewmodel.LocalMediaSelection
import com.atvremote.core.airplay.AirPlayConnectionState
import com.atvremote.core.airplay.AirPlayMediaKind
import com.atvremote.core.airplay.AirPlayPlaybackInfo
import com.atvremote.core.discovery.model.PairedAppleTv
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun AirPlayScreen(
    viewModel: AirPlayViewModel,
    activePairedDevice: PairedAppleTv?,
    isRemoteDemoMode: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()
    val coroutineScope = rememberCoroutineScope()
    var askedGalleryPermission by remember { mutableStateOf(false) }

    fun syncGalleryPermission(fromUserRequest: Boolean = false) {
        val perms = requiredGalleryPermissions()
        val hasImages = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            isPermissionGranted(context, Manifest.permission.READ_MEDIA_IMAGES)
        val hasVideos = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            isPermissionGranted(context, Manifest.permission.READ_MEDIA_VIDEO)
        val hasVisualSelected = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            isPermissionGranted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        val hasLegacyRead = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
            isPermissionGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)

        val activity = context.findActivity()
        val canShowRationale = activity != null && perms.any { perm ->
            ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
        }
        val permanentlyDenied = (fromUserRequest || askedGalleryPermission) &&
            !hasImages && !hasVideos && !hasVisualSelected && !hasLegacyRead &&
            activity != null && !canShowRationale

        val evaluated = evaluateGalleryPermissionState(
            sdkInt = Build.VERSION.SDK_INT,
            hasImages = hasImages,
            hasVideos = hasVideos,
            hasVisualUserSelected = hasVisualSelected,
            hasReadExternalStorage = hasLegacyRead,
            permanentlyDenied = permanentlyDenied,
        )
        viewModel.updateGalleryPermission(evaluated)
    }

    LaunchedEffect(activePairedDevice, isRemoteDemoMode) {
        viewModel.syncActivePairedDevice(activePairedDevice, isRemoteDemoMode)
    }

    LaunchedEffect(state.statusToast) {
        if (state.statusToast != null) {
            delay(2_200L)
            viewModel.dismissToast()
        }
    }

    // Lifecycle-aware mDNS discovery and gallery permission sync; leaves active AirPlay playback intact on pause.
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    viewModel.startDiscovery()
                    syncGalleryPermission(fromUserRequest = false)
                }
                Lifecycle.Event.ON_PAUSE -> viewModel.stopDiscovery()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            viewModel.startDiscovery()
            syncGalleryPermission(fromUserRequest = false)
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stopDiscovery()
        }
    }

    val galleryPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        askedGalleryPermission = true
        syncGalleryPermission(fromUserRequest = true)
    }

    val pickGalleryMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            val items = uris.mapIndexed { index, uri ->
                val displayName = resolveDisplayName(context, uri) ?: "Item ${index + 1}"
                val mimeType = context.contentResolver.getType(uri)
                    ?: guessMediaMimeFromName(displayName)
                val kind = if (mimeType.startsWith("video/", ignoreCase = true)) {
                    AirPlayMediaKind.Video
                } else {
                    AirPlayMediaKind.Photo
                }
                GalleryMediaItem(
                    id = -(index + 1L),
                    uriString = uri.toString(),
                    displayName = displayName,
                    mimeType = mimeType,
                    kind = kind,
                    bucketId = "picked",
                    bucketName = "Picked",
                )
            }
            viewModel.onGalleryMediaPicked(items, autoCastAll = true)
        }
    }

    val localMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            val displayName = resolveDisplayName(context, uri) ?: "Selected Media"
            val mimeType = context.contentResolver.getType(uri) ?: "video/mp4"
            viewModel.onLocalMediaPicked(
                uriString = uri.toString(),
                displayName = displayName,
                mimeType = mimeType,
            )
        }
    }

    val showStatusBanner = state.errorMessage != null ||
        state.connectionState is AirPlayConnectionState.Connecting ||
        state.connectionState is AirPlayConnectionState.Error ||
        !state.isConnected

    val showMiniBar by remember {
        derivedStateOf {
            gridState.firstVisibleItemIndex > 1
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AtvColors.Background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(top = 10.dp),
        ) {
            AirPlayTopBar(
                state = state,
                onOpenReceiverPicker = { viewModel.openReceiverPicker() },
                onClose = onClose,
            )

            Spacer(Modifier.height(10.dp))

            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                state = gridState,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(
                    top = 2.dp,
                    bottom = if (state.nowCastingTitle != null && showMiniBar) 96.dp else 28.dp,
                ),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                if (showStatusBanner) {
                    item(key = "status_banner", span = { GridItemSpan(maxLineSpan) }) {
                        Box(modifier = Modifier.padding(bottom = 4.dp)) {
                            AirPlayStatusBanner(
                                state = state,
                                onDismissError = { viewModel.clearError() },
                                onConnectSelected = { viewModel.connectSelectedTarget() },
                                onChooseReceiver = { viewModel.openReceiverPicker() },
                            )
                        }
                    }
                }

                if (state.nowCastingTitle != null || state.playbackInfo.durationSeconds > 0) {
                    item(key = "now_casting_card", span = { GridItemSpan(maxLineSpan) }) {
                        Box(modifier = Modifier.padding(bottom = 4.dp)) {
                            NowCastingCard(
                                title = state.nowCastingTitle ?: "Active AirPlay Playback",
                                subtitle = state.nowCastingSubtitle,
                                kind = state.nowCastingKind,
                                isDemoMode = state.isDemoMode,
                                isConnected = state.isConnected,
                                playbackInfo = state.playbackInfo,
                                queueIndex = state.currentQueueIndex,
                                queueCount = state.castQueue.size,
                                autoAdvanceEnabled = state.autoAdvanceEnabled,
                                hasPrevious = state.hasPreviousQueueItem,
                                hasNext = state.hasNextQueueItem,
                                onTogglePlayPause = { viewModel.togglePlayPause() },
                                onToggleAutoAdvance = {
                                    viewModel.setAutoAdvanceEnabled(!state.autoAdvanceEnabled)
                                },
                                onScrubTo = { viewModel.scrubTo(it) },
                                onSkipBy = { viewModel.skipBy(it) },
                                onPreviousItem = { viewModel.previousQueueItem() },
                                onNextItem = { viewModel.nextQueueItem() },
                                onStopCasting = { viewModel.stopCasting() },
                            )
                        }
                    }
                }

                item(key = "mode_tabs", span = { GridItemSpan(maxLineSpan) }) {
                    Box(modifier = Modifier.padding(bottom = 4.dp)) {
                        AirPlayModeSegmentedControl(
                            activeTab = state.activeTab,
                            onSelectTab = { viewModel.selectTab(it) },
                        )
                    }
                }

                when (state.activeTab) {
                    AirPlayTab.Gallery -> galleryTabGridItems(
                        state = state,
                        onRequestPermission = {
                            galleryPermissionLauncher.launch(requiredGalleryPermissions())
                        },
                        onOpenAppSettings = {
                            val intent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            )
                            runCatching { context.startActivity(intent) }
                        },
                        onPickPhotosAndVideos = {
                            pickGalleryMediaLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                            )
                        },
                        onRefreshGallery = { viewModel.refreshGallery() },
                        onSelectFilter = { viewModel.setGalleryFilter(it) },
                        onSelectAlbum = { viewModel.selectGalleryAlbum(it) },
                        onCycleSlideshowInterval = {
                            viewModel.setSlideshowInterval(state.slideshowInterval.next())
                        },
                        onToggleLoopQueue = {
                            viewModel.setLoopQueueEnabled(!state.loopQueueEnabled)
                        },
                        onToggleAutoAdvance = {
                            viewModel.setAutoAdvanceEnabled(!state.autoAdvanceEnabled)
                        },
                        onCastAllVisible = { viewModel.castAllVisibleGallery() },
                        onCastSelected = { viewModel.castSelectedGalleryItems() },
                        onToggleSelectionMode = { viewModel.toggleSelectionMode(it) },
                        onToggleItemSelection = { viewModel.toggleGalleryItemSelection(it) },
                        onSelectAllVisible = { viewModel.selectAllVisibleGalleryItems() },
                        onClearSelection = { viewModel.clearGallerySelection() },
                        onCastItem = { viewModel.castGalleryItem(it) },
                    )

                    AirPlayTab.LocalMedia -> item(key = "local_media_tab", span = { GridItemSpan(maxLineSpan) }) {
                        LocalMediaTabContent(
                            selectedMedia = state.selectedLocalMedia,
                            isCastingBusy = state.isCastingBusy,
                            onPickFile = { localMediaLauncher.launch(arrayOf("video/*", "audio/*")) },
                            onCastSelected = { viewModel.castSelectedLocalMedia() },
                        )
                    }

                    AirPlayTab.VideoUrl -> item(key = "video_url_tab", span = { GridItemSpan(maxLineSpan) }) {
                        VideoUrlTabContent(
                            urlInput = state.urlInput,
                            isCastingBusy = state.isCastingBusy,
                            sampleStreams = state.sampleStreams,
                            onUrlChange = { viewModel.onUrlInputChange(it) },
                            onCastUrl = { viewModel.castVideoUrl() },
                            onCastSample = { viewModel.castSampleStream(it) },
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = state.nowCastingTitle != null && showMiniBar,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            MiniNowCastingBar(
                title = state.nowCastingTitle ?: "",
                subtitle = state.nowCastingSubtitle,
                kind = state.nowCastingKind,
                isPlaying = state.playbackInfo.isPlaying,
                autoAdvanceEnabled = state.autoAdvanceEnabled,
                hasPrevious = state.hasPreviousQueueItem,
                hasNext = state.hasNextQueueItem,
                onTapExpand = {
                    coroutineScope.launch { gridState.animateScrollToItem(0) }
                },
                onPrevious = { viewModel.previousQueueItem() },
                onPrimaryAction = {
                    if (state.nowCastingKind == AirPlayMediaKind.Photo) {
                        viewModel.setAutoAdvanceEnabled(!state.autoAdvanceEnabled)
                    } else {
                        viewModel.togglePlayPause()
                    }
                },
                onNext = { viewModel.nextQueueItem() },
                onStop = { viewModel.stopCasting() },
            )
        }

        AnimatedVisibility(
            visible = state.statusToast != null,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 62.dp),
        ) {
            state.statusToast?.let { toast ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(AtvColors.ButtonFill.copy(alpha = 0.96f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = toast,
                        color = AtvColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }

    if (state.showReceiverPicker && !state.pinPairingState.isActive) {
        AirPlayReceiverPickerSheet(
            pairedDevices = state.pairedDevices,
            pairedDeviceId = state.pairedDeviceId,
            receivers = state.discoveredReceivers,
            selectedTargetId = state.selectedTarget?.id,
            isConnected = state.isConnected,
            isDemoMode = state.isDemoMode,
            isScanning = state.isScanning,
            discoveryError = state.discoveryError,
            onSelectPairedDevice = { viewModel.selectPairedDevice(it) },
            onSelectReceiver = { viewModel.selectReceiver(it) },
            onManualConnect = { host, port, name -> viewModel.selectManualReceiver(host, port, name) },
            onRefreshDiscovery = { viewModel.refreshDiscovery() },
            onTryDemo = { viewModel.activateDemoMode() },
            onDisconnect = { viewModel.disconnect() },
            onDismiss = { viewModel.dismissReceiverPicker() },
        )
    }

    if (state.pinPairingState.isActive) {
        PairingPinSheet(
            state = state.pinPairingState,
            onDigit = { viewModel.onPinDigit(it) },
            onBackspace = { viewModel.onPinBackspace() },
            onRetry = { viewModel.retryPinPairing() },
            onDismiss = { viewModel.cancelPinPairing() },
        )
    }
}

@Composable
private fun AirPlayTopBar(
    state: AirPlayUiState,
    onOpenReceiverPicker: () -> Unit,
    onClose: () -> Unit,
) {
    val dotColor = when {
        state.isDemoMode && state.isConnected -> AtvColors.Cyan
        state.connectionState is AirPlayConnectionState.Connected -> AtvColors.Green
        state.errorMessage != null -> AtvColors.Red
        state.connectionState is AirPlayConnectionState.Connecting ||
            state.connectionState is AirPlayConnectionState.PinRequired -> AtvColors.Amber
        state.connectionState is AirPlayConnectionState.Error -> AtvColors.Red
        else -> AtvColors.TextTertiary
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Airplay,
                contentDescription = null,
                tint = AtvColors.Blue,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = "AirPlay",
                color = AtvColors.TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
        }

        Surface(
            onClick = onOpenReceiverPicker,
            shape = RoundedCornerShape(50),
            color = AtvColors.SurfaceElevated,
            border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.10f)),
            modifier = Modifier
                .weight(1f)
                .height(40.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = state.selectedTarget?.name ?: "Choose TV",
                    color = AtvColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = "Choose AirPlay receiver",
                    tint = AtvColors.TextSecondary,
                    modifier = Modifier.size(17.dp),
                )
            }
        }

        Surface(
            onClick = onClose,
            shape = CircleShape,
            color = AtvColors.SurfaceElevated,
            border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.10f)),
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close AirPlay",
                    tint = AtvColors.TextPrimary,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AirPlayStatusBanner(
    state: AirPlayUiState,
    onDismissError: () -> Unit,
    onConnectSelected: () -> Unit,
    onChooseReceiver: () -> Unit,
) {
    val conn = state.connectionState
    val errorText = state.errorMessage ?: (conn as? AirPlayConnectionState.Error)?.message

    when {
        errorText != null -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(AtvColors.Surface)
                    .border(0.75.dp, AtvColors.Red.copy(alpha = 0.36f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = AtvColors.Red,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(18.dp),
                    )
                    Text(
                        text = errorText,
                        color = AtvColors.TextPrimary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!state.isConnected && state.selectedTarget != null) {
                        TextButton(
                            onClick = onConnectSelected,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "Retry",
                                color = AtvColors.Blue,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    if (state.errorMessage != null) {
                        TextButton(
                            onClick = onDismissError,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "Dismiss",
                                color = AtvColors.TextSecondary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                    TextButton(
                        onClick = onChooseReceiver,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "Choose Receiver",
                            color = AtvColors.Blue,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        conn is AirPlayConnectionState.Connecting -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AtvColors.Surface)
                    .border(0.75.dp, AtvColors.Amber.copy(alpha = 0.30f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 11.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(15.dp),
                    strokeWidth = 2.dp,
                    color = AtvColors.Amber,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Connecting to ${state.selectedTarget?.name ?: "AirPlay TV"}…",
                    color = AtvColors.TextPrimary,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        conn is AirPlayConnectionState.PinRequired -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AtvColors.Surface)
                    .border(0.75.dp, AtvColors.Amber.copy(alpha = 0.38f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(AtvColors.Amber),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "${state.selectedTarget?.name ?: "Apple TV"} requires an AirPlay code",
                    color = AtvColors.TextPrimary,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Enter PIN",
                    color = AtvColors.Amber,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onConnectSelected)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
                Text(
                    text = "Switch",
                    color = AtvColors.TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onChooseReceiver)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }

        else -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AtvColors.Surface)
                    .border(0.75.dp, AtvColors.Blue.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(AtvColors.Blue),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = if (state.selectedTarget != null) {
                        "Ready for ${state.selectedTarget.name}"
                    } else {
                        "Choose an AirPlay receiver to start casting"
                    },
                    color = AtvColors.TextPrimary,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                if (state.selectedTarget != null) {
                    Text(
                        text = "Connect",
                        color = AtvColors.Blue,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onConnectSelected)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                    Text(
                        text = "Switch",
                        color = AtvColors.TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onChooseReceiver)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                } else {
                    Text(
                        text = "Choose Receiver",
                        color = AtvColors.Blue,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onChooseReceiver)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun NowCastingCard(
    title: String,
    subtitle: String?,
    kind: AirPlayMediaKind?,
    isDemoMode: Boolean,
    isConnected: Boolean,
    playbackInfo: AirPlayPlaybackInfo,
    queueIndex: Int,
    queueCount: Int,
    autoAdvanceEnabled: Boolean,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onTogglePlayPause: () -> Unit,
    onToggleAutoAdvance: () -> Unit,
    onScrubTo: (Double) -> Unit,
    onSkipBy: (Double) -> Unit,
    onPreviousItem: () -> Unit,
    onNextItem: () -> Unit,
    onStopCasting: () -> Unit,
) {
    val badgeAccent = if (isDemoMode) AtvColors.Cyan else AtvColors.Green

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(AtvColors.SurfaceElevated)
            .border(0.75.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(22.dp))
            .padding(16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(badgeAccent.copy(alpha = 0.16f))
                    .border(0.5.dp, badgeAccent.copy(alpha = 0.35f), RoundedCornerShape(50))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Airplay,
                    contentDescription = null,
                    tint = badgeAccent,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = if (isDemoMode) "DEMO CASTING" else "NOW CASTING",
                    color = badgeAccent,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                )
            }

            if (kind != null) {
                val kindLabel = when (kind) {
                    AirPlayMediaKind.Video -> "Video"
                    AirPlayMediaKind.Audio -> "Audio"
                    AirPlayMediaKind.Photo -> "Photo"
                }
                val headerLabel = if (queueCount > 1 && queueIndex >= 0) {
                    "$kindLabel · ${queueIndex + 1} / $queueCount"
                } else {
                    kindLabel
                }
                Text(
                    text = headerLabel,
                    color = AtvColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        Text(
            text = title,
            color = AtvColors.TextPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = AtvColors.TextSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.height(14.dp))

        if (kind == AirPlayMediaKind.Photo) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TransportPillButton(
                    icon = Icons.Rounded.SkipPrevious,
                    label = "Prev",
                    enabled = hasPrevious,
                    onClick = onPreviousItem,
                    modifier = Modifier.weight(1f),
                )
                if (queueCount > 1) {
                    Surface(
                        onClick = onToggleAutoAdvance,
                        shape = RoundedCornerShape(14.dp),
                        color = if (autoAdvanceEnabled) {
                            AtvColors.Green.copy(alpha = 0.20f)
                        } else {
                            AtvColors.ButtonFill
                        },
                        border = BorderStroke(
                            0.75.dp,
                            if (autoAdvanceEnabled) {
                                AtvColors.Green.copy(alpha = 0.50f)
                            } else {
                                Color.White.copy(alpha = 0.08f)
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = if (autoAdvanceEnabled) AtvColors.Green else AtvColors.TextPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Auto",
                                color = if (autoAdvanceEnabled) AtvColors.Green else AtvColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
                TransportPillButton(
                    icon = Icons.Rounded.SkipNext,
                    label = "Next",
                    enabled = hasNext,
                    onClick = onNextItem,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    onClick = onStopCasting,
                    shape = RoundedCornerShape(14.dp),
                    color = AtvColors.Red.copy(alpha = 0.16f),
                    border = BorderStroke(0.75.dp, AtvColors.Red.copy(alpha = 0.32f)),
                    modifier = Modifier.height(44.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 13.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = "Stop casting",
                            tint = AtvColors.Red,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        } else {
            val duration = playbackInfo.durationSeconds.coerceAtLeast(0.0)
            val remotePosition = if (duration > 0.0) {
                playbackInfo.positionSeconds.coerceIn(0.0, duration)
            } else {
                playbackInfo.positionSeconds.coerceAtLeast(0.0)
            }

            var isDragging by remember { mutableStateOf(false) }
            var dragPositionSeconds by remember { mutableFloatStateOf(0f) }

            LaunchedEffect(remotePosition, isDragging) {
                if (!isDragging) {
                    dragPositionSeconds = remotePosition.toFloat()
                }
            }

            val displayedSeconds = if (isDragging) {
                dragPositionSeconds.toDouble()
            } else {
                remotePosition
            }
            val maxRange = duration.toFloat().coerceAtLeast(1f)
            val sliderValue = if (duration > 0.0) {
                (if (isDragging) dragPositionSeconds else remotePosition.toFloat()).coerceIn(0f, maxRange)
            } else {
                0f
            }

            Slider(
                value = sliderValue,
                onValueChange = { newValue ->
                    isDragging = true
                    dragPositionSeconds = newValue
                },
                onValueChangeFinished = {
                    val target = dragPositionSeconds.toDouble()
                    isDragging = false
                    onScrubTo(target)
                },
                valueRange = 0f..maxRange,
                enabled = duration > 0.0 && isConnected,
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = AtvColors.Blue,
                    inactiveTrackColor = AtvColors.ButtonFill,
                    disabledThumbColor = AtvColors.TextTertiary,
                    disabledActiveTrackColor = AtvColors.TextTertiary,
                    disabledInactiveTrackColor = AtvColors.ButtonFill,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = formatDuration(displayedSeconds),
                    color = AtvColors.TextSecondary,
                    fontSize = 12.sp,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                )
                Text(
                    text = if (duration > 0.0) formatDuration(duration) else "--:--",
                    color = AtvColors.TextSecondary,
                    fontSize = 12.sp,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                )
            }

            Spacer(Modifier.height(14.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    onClick = { onSkipBy(-10.0) },
                    enabled = isConnected,
                    shape = CircleShape,
                    color = AtvColors.ButtonFill,
                    border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.08f)),
                    modifier = Modifier.size(46.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Replay10,
                            contentDescription = "Skip back 10 seconds",
                            tint = if (isConnected) AtvColors.TextPrimary else AtvColors.TextTertiary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                Surface(
                    onClick = onTogglePlayPause,
                    enabled = isConnected,
                    shape = CircleShape,
                    color = if (isConnected) AtvColors.Blue else AtvColors.ButtonFill,
                    modifier = Modifier.size(58.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (playbackInfo.isPlaying) {
                                Icons.Rounded.Pause
                            } else {
                                Icons.Rounded.PlayArrow
                            },
                            contentDescription = if (playbackInfo.isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                }

                Surface(
                    onClick = { onSkipBy(10.0) },
                    enabled = isConnected,
                    shape = CircleShape,
                    color = AtvColors.ButtonFill,
                    border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.08f)),
                    modifier = Modifier.size(46.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Forward10,
                            contentDescription = "Skip forward 10 seconds",
                            tint = if (isConnected) AtvColors.TextPrimary else AtvColors.TextTertiary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                Surface(
                    onClick = onStopCasting,
                    shape = CircleShape,
                    color = AtvColors.Red.copy(alpha = 0.16f),
                    border = BorderStroke(0.75.dp, AtvColors.Red.copy(alpha = 0.32f)),
                    modifier = Modifier.size(46.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = "Stop casting",
                            tint = AtvColors.Red,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }

            if (queueCount > 1) {
                Spacer(Modifier.height(12.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    TransportPillButton(
                        icon = Icons.Rounded.SkipPrevious,
                        label = "Prev",
                        enabled = hasPrevious,
                        onClick = onPreviousItem,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        onClick = onToggleAutoAdvance,
                        shape = RoundedCornerShape(14.dp),
                        color = if (autoAdvanceEnabled) {
                            AtvColors.Green.copy(alpha = 0.20f)
                        } else {
                            AtvColors.ButtonFill
                        },
                        border = BorderStroke(
                            0.75.dp,
                            if (autoAdvanceEnabled) {
                                AtvColors.Green.copy(alpha = 0.50f)
                            } else {
                                Color.White.copy(alpha = 0.08f)
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = if (autoAdvanceEnabled) AtvColors.Green else AtvColors.TextPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Auto",
                                color = if (autoAdvanceEnabled) AtvColors.Green else AtvColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                    TransportPillButton(
                        icon = Icons.Rounded.SkipNext,
                        label = "Next",
                        enabled = hasNext,
                        onClick = onNextItem,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun TransportPillButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        color = AtvColors.ButtonFill,
        border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.08f)),
        modifier = modifier.height(44.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            modifier = Modifier.padding(horizontal = 10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) AtvColors.TextPrimary else AtvColors.TextTertiary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = label,
                color = if (enabled) AtvColors.TextPrimary else AtvColors.TextTertiary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AirPlayModeSegmentedControl(
    activeTab: AirPlayTab,
    onSelectTab: (AirPlayTab) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(AtvColors.Surface)
            .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
            .padding(4.dp),
    ) {
        AirPlayTab.entries.forEach { tab ->
            val selected = tab == activeTab
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) AtvColors.ButtonFill else Color.Transparent)
                    .then(
                        if (selected) {
                            Modifier.border(
                                0.5.dp,
                                Color.White.copy(alpha = 0.12f),
                                RoundedCornerShape(10.dp),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .clickable { onSelectTab(tab) }
                    .padding(vertical = 9.dp, horizontal = 4.dp),
            ) {
                Text(
                    text = tab.label,
                    color = if (selected) AtvColors.TextPrimary else AtvColors.TextSecondary,
                    fontSize = 12.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun VideoUrlTabContent(
    urlInput: String,
    isCastingBusy: Boolean,
    sampleStreams: List<AirPlaySampleStream>,
    onUrlChange: (String) -> Unit,
    onCastUrl: () -> Unit,
    onCastSample: (AirPlaySampleStream) -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = urlInput,
            onValueChange = onUrlChange,
            placeholder = {
                Text(
                    text = "https://example.com/video.mp4 or .m3u8",
                    color = AtvColors.TextTertiary,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            singleLine = true,
            trailingIcon = {
                if (urlInput.isNotEmpty()) {
                    IconButton(onClick = { onUrlChange("") }) {
                        Icon(
                            imageVector = Icons.Rounded.Clear,
                            contentDescription = "Clear URL",
                            tint = AtvColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(
                onGo = {
                    if (urlInput.isNotBlank() && !isCastingBusy) {
                        onCastUrl()
                    }
                },
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = AtvColors.Blue,
                unfocusedBorderColor = AtvColors.Hairline,
                focusedTextColor = AtvColors.TextPrimary,
                unfocusedTextColor = AtvColors.TextPrimary,
                cursorColor = AtvColors.Blue,
                focusedContainerColor = AtvColors.SurfaceElevated,
                unfocusedContainerColor = AtvColors.SurfaceElevated,
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        Button(
            onClick = onCastUrl,
            enabled = urlInput.isNotBlank() && !isCastingBusy,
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
            if (isCastingBusy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = Color.White,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Starting Stream…",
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
                    text = "Cast to TV",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (sampleStreams.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            SectionHeader("QUICK TEST STREAMS")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(AtvColors.SurfaceElevated)
                    .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp)),
            ) {
                sampleStreams.forEachIndexed { index, sample ->
                    val isAudio = sample.kind == AirPlayMediaKind.Audio
                    val iconTint = if (isAudio) AtvColors.Cyan else AtvColors.Blue
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isCastingBusy) { onCastSample(sample) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(iconTint.copy(alpha = 0.16f)),
                        ) {
                            Icon(
                                imageVector = if (isAudio) Icons.Rounded.MusicNote else Icons.Rounded.Movie,
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = sample.title,
                                color = AtvColors.TextPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = sample.subtitle,
                                color = AtvColors.TextSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(AtvColors.Blue.copy(alpha = 0.16f)),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Play ${sample.title}",
                                tint = AtvColors.Blue,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (index < sampleStreams.lastIndex) {
                        HorizontalDivider(
                            color = AtvColors.Hairline.copy(alpha = 0.65f),
                            modifier = Modifier.padding(start = 64.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalMediaTabContent(
    selectedMedia: LocalMediaSelection?,
    isCastingBusy: Boolean,
    onPickFile: () -> Unit,
    onCastSelected: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (selectedMedia == null) {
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
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(AtvColors.Blue.copy(alpha = 0.16f)),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        tint = AtvColors.Blue,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "Cast Local Video or Audio",
                    color = AtvColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Select a video or audio file stored on your device to stream to Apple TV.",
                    color = AtvColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = onPickFile,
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
                        text = "Choose Video or Audio",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        } else {
            val isAudio = selectedMedia.kind == AirPlayMediaKind.Audio
            val accent = if (isAudio) AtvColors.Cyan else AtvColors.Blue
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(AtvColors.SurfaceElevated)
                    .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
                    .padding(14.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = 0.16f)),
                ) {
                    Icon(
                        imageVector = if (isAudio) Icons.Rounded.MusicNote else Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selectedMedia.displayName,
                        color = AtvColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = selectedMedia.mimeType,
                        color = AtvColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Button(
                onClick = onCastSelected,
                enabled = !isCastingBusy,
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
                if (isCastingBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = Color.White,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Preparing Stream…",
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
                        text = "Cast to TV",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            OutlinedButton(
                onClick = onPickFile,
                border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.14f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = AtvColors.TextPrimary,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Text(
                    text = "Choose Different File",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(AtvColors.Surface)
                .border(0.75.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(14.dp))
                .padding(12.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Wifi,
                contentDescription = null,
                tint = AtvColors.TextSecondary,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(16.dp),
            )
            Text(
                text = "Local media streams directly from your phone over Wi-Fi. Keep your phone on the same network while watching.",
                color = AtvColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun MiniNowCastingBar(
    title: String,
    subtitle: String?,
    kind: AirPlayMediaKind?,
    isPlaying: Boolean,
    autoAdvanceEnabled: Boolean,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onTapExpand: () -> Unit,
    onPrevious: () -> Unit,
    onPrimaryAction: () -> Unit,
    onNext: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = AtvColors.SurfaceElevated.copy(alpha = 0.96f),
        border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.14f)),
        shadowElevation = 8.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onTapExpand),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(AtvColors.Green),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = AtvColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            color = AtvColors.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            IconButton(
                onClick = onPrevious,
                enabled = hasPrevious,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = "Previous",
                    tint = if (hasPrevious) AtvColors.TextPrimary else AtvColors.TextTertiary,
                    modifier = Modifier.size(19.dp),
                )
            }

            IconButton(
                onClick = onPrimaryAction,
                modifier = Modifier.size(34.dp),
            ) {
                val isPhoto = kind == AirPlayMediaKind.Photo
                Icon(
                    imageVector = when {
                        isPhoto -> Icons.Rounded.AutoAwesome
                        isPlaying -> Icons.Rounded.Pause
                        else -> Icons.Rounded.PlayArrow
                    },
                    contentDescription = when {
                        isPhoto -> "Toggle auto-advance"
                        isPlaying -> "Pause"
                        else -> "Play"
                    },
                    tint = when {
                        isPhoto && autoAdvanceEnabled -> AtvColors.Green
                        else -> AtvColors.TextPrimary
                    },
                    modifier = Modifier.size(19.dp),
                )
            }

            IconButton(
                onClick = onNext,
                enabled = hasNext,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "Next",
                    tint = if (hasNext) AtvColors.TextPrimary else AtvColors.TextTertiary,
                    modifier = Modifier.size(19.dp),
                )
            }

            IconButton(
                onClick = onStop,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Stop,
                    contentDescription = "Stop casting",
                    tint = AtvColors.Red,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

private fun isPermissionGranted(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun guessMediaMimeFromName(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return when (ext) {
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "heic", "heif" -> "image/heic"
        else -> "image/jpeg"
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        color = AtvColors.TextSecondary,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.7.sp,
        modifier = Modifier.padding(start = 4.dp),
    )
}

private fun resolveDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIndex >= 0 && cursor.moveToFirst()) {
                cursor.getString(nameIndex)?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
}

private fun formatDuration(seconds: Double): String {
    val totalSeconds = seconds.toInt().coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val secs = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, secs)
    }
}
