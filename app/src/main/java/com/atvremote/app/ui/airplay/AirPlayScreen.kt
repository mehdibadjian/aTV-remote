package com.atvremote.app.ui.airplay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Airplay
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.PhotoLibrary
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.atvremote.app.ui.pairing.PairingPinSheet
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.app.viewmodel.AirPlaySampleStream
import com.atvremote.app.viewmodel.AirPlayTab
import com.atvremote.app.viewmodel.AirPlayUiState
import com.atvremote.app.viewmodel.AirPlayViewModel
import com.atvremote.app.viewmodel.LocalMediaSelection
import com.atvremote.app.viewmodel.PhotoSlideItem
import com.atvremote.core.airplay.AirPlayConnectionState
import com.atvremote.core.airplay.AirPlayMediaKind
import com.atvremote.core.airplay.AirPlayPhotoTransition
import com.atvremote.core.airplay.AirPlayPlaybackInfo
import com.atvremote.core.discovery.model.PairedAppleTv
import java.util.Locale
import kotlinx.coroutines.delay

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

    LaunchedEffect(activePairedDevice, isRemoteDemoMode) {
        viewModel.syncActivePairedDevice(activePairedDevice, isRemoteDemoMode)
    }

    LaunchedEffect(state.statusToast) {
        if (state.statusToast != null) {
            delay(2_200L)
            viewModel.dismissToast()
        }
    }

    // Lifecycle-aware mDNS discovery; intentionally leaves active AirPlay playback intact on pause.
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.startDiscovery()
                Lifecycle.Event.ON_PAUSE -> viewModel.stopDiscovery()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            viewModel.startDiscovery()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stopDiscovery()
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

    val photosLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            val items = uris.mapIndexed { index, uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                PhotoSlideItem(
                    uriString = uri.toString(),
                    displayName = resolveDisplayName(context, uri) ?: "Photo ${index + 1}",
                )
            }
            viewModel.onPhotosPicked(items)
        }
    }

    val showStatusBanner = state.errorMessage != null ||
        state.connectionState is AirPlayConnectionState.Connecting ||
        state.connectionState is AirPlayConnectionState.Error ||
        !state.isConnected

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

            Spacer(Modifier.height(12.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                AnimatedVisibility(
                    visible = showStatusBanner,
                    enter = fadeIn() + slideInVertically { -it / 2 },
                    exit = fadeOut() + slideOutVertically { -it / 2 },
                ) {
                    AirPlayStatusBanner(
                        state = state,
                        onDismissError = { viewModel.clearError() },
                        onConnectSelected = { viewModel.connectSelectedTarget() },
                        onChooseReceiver = { viewModel.openReceiverPicker() },
                    )
                }

                AnimatedVisibility(
                    visible = state.nowCastingTitle != null || state.playbackInfo.durationSeconds > 0,
                    enter = fadeIn() + slideInVertically { -it / 3 },
                    exit = fadeOut() + slideOutVertically { -it / 3 },
                ) {
                    NowCastingCard(
                        title = state.nowCastingTitle ?: "Active AirPlay Playback",
                        subtitle = state.nowCastingSubtitle,
                        kind = state.nowCastingKind,
                        isDemoMode = state.isDemoMode,
                        isConnected = state.isConnected,
                        playbackInfo = state.playbackInfo,
                        photoIndex = state.currentPhotoIndex,
                        photoCount = state.photoQueue.size,
                        onTogglePlayPause = { viewModel.togglePlayPause() },
                        onScrubTo = { viewModel.scrubTo(it) },
                        onSkipBy = { viewModel.skipBy(it) },
                        onPreviousPhoto = { viewModel.previousPhoto() },
                        onNextPhoto = { viewModel.nextPhoto() },
                        onStopCasting = { viewModel.stopCasting() },
                    )
                }

                AirPlayModeSegmentedControl(
                    activeTab = state.activeTab,
                    onSelectTab = { viewModel.selectTab(it) },
                )

                when (state.activeTab) {
                    AirPlayTab.VideoUrl -> VideoUrlTabContent(
                        urlInput = state.urlInput,
                        isCastingBusy = state.isCastingBusy,
                        sampleStreams = state.sampleStreams,
                        onUrlChange = { viewModel.onUrlInputChange(it) },
                        onCastUrl = { viewModel.castVideoUrl() },
                        onCastSample = { viewModel.castSampleStream(it) },
                    )

                    AirPlayTab.LocalMedia -> LocalMediaTabContent(
                        selectedMedia = state.selectedLocalMedia,
                        isCastingBusy = state.isCastingBusy,
                        onPickFile = { localMediaLauncher.launch(arrayOf("video/*", "audio/*")) },
                        onCastSelected = { viewModel.castSelectedLocalMedia() },
                    )

                    AirPlayTab.Photos -> PhotosTabContent(
                        photoQueue = state.photoQueue,
                        currentPhotoIndex = state.currentPhotoIndex,
                        nowCastingKind = state.nowCastingKind,
                        transition = state.photoTransition,
                        isCastingBusy = state.isCastingBusy,
                        onSelectTransition = { viewModel.setPhotoTransition(it) },
                        onPickPhotos = { photosLauncher.launch(arrayOf("image/*")) },
                        onCastPhotoAt = { viewModel.castPhotoAt(it) },
                        onPreviousPhoto = { viewModel.previousPhoto() },
                        onNextPhoto = { viewModel.nextPhoto() },
                        onStopCasting = { viewModel.stopCasting() },
                    )
                }
            }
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
    photoIndex: Int,
    photoCount: Int,
    onTogglePlayPause: () -> Unit,
    onScrubTo: (Double) -> Unit,
    onSkipBy: (Double) -> Unit,
    onPreviousPhoto: () -> Unit,
    onNextPhoto: () -> Unit,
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
                Text(
                    text = when (kind) {
                        AirPlayMediaKind.Video -> "Video"
                        AirPlayMediaKind.Audio -> "Audio"
                        AirPlayMediaKind.Photo -> "Photo"
                    },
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
            val safeTotal = photoCount.coerceAtLeast(1)
            val safeNumber = if (photoIndex >= 0) (photoIndex + 1).coerceIn(1, safeTotal) else 1

            Text(
                text = "Photo $safeNumber of $safeTotal",
                color = AtvColors.TextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )

            Spacer(Modifier.height(12.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TransportPillButton(
                    icon = Icons.Rounded.SkipPrevious,
                    label = "Prev",
                    enabled = photoCount > 1 && photoIndex > 0,
                    onClick = onPreviousPhoto,
                    modifier = Modifier.weight(1f),
                )
                TransportPillButton(
                    icon = Icons.Rounded.SkipNext,
                    label = "Next",
                    enabled = photoCount > 1 && photoIndex < photoCount - 1,
                    onClick = onNextPhoto,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    onClick = onStopCasting,
                    shape = RoundedCornerShape(14.dp),
                    color = AtvColors.Red.copy(alpha = 0.16f),
                    border = BorderStroke(0.75.dp, AtvColors.Red.copy(alpha = 0.32f)),
                    modifier = Modifier.height(44.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 14.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = "Stop casting",
                            tint = AtvColors.Red,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Stop",
                            color = AtvColors.Red,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhotosTabContent(
    photoQueue: List<PhotoSlideItem>,
    currentPhotoIndex: Int,
    nowCastingKind: AirPlayMediaKind?,
    transition: AirPlayPhotoTransition,
    isCastingBusy: Boolean,
    onSelectTransition: (AirPlayPhotoTransition) -> Unit,
    onPickPhotos: () -> Unit,
    onCastPhotoAt: (Int) -> Unit,
    onPreviousPhoto: () -> Unit,
    onNextPhoto: () -> Unit,
    onStopCasting: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        SectionHeader("SLIDE TRANSITION")

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            AirPlayPhotoTransition.entries.forEach { option ->
                val selected = option == transition
                Surface(
                    onClick = { onSelectTransition(option) },
                    shape = RoundedCornerShape(50),
                    color = if (selected) AtvColors.Blue.copy(alpha = 0.20f) else AtvColors.SurfaceElevated,
                    border = BorderStroke(
                        width = 0.75.dp,
                        color = if (selected) AtvColors.Blue else Color.White.copy(alpha = 0.08f),
                    ),
                ) {
                    Text(
                        text = option.label,
                        color = if (selected) AtvColors.Blue else AtvColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }

        if (photoQueue.isNotEmpty() && nowCastingKind != AirPlayMediaKind.Photo) {
            val targetIndex = currentPhotoIndex.coerceIn(0, photoQueue.lastIndex)
            Button(
                onClick = { onCastPhotoAt(targetIndex) },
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
                        text = "Sending to TV…",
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
                        text = if (photoQueue.size > 1) "Cast Slideshow to TV" else "Cast Photo to TV",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            OutlinedButton(
                onClick = onPickPhotos,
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
                    text = "Choose Different Photos",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        } else {
            Button(
                onClick = onPickPhotos,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AtvColors.Blue,
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (photoQueue.isEmpty()) "Choose Photos" else "Choose Different Photos",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (photoQueue.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                SectionHeader("PHOTO QUEUE (${photoQueue.size})")
                if (currentPhotoIndex >= 0) {
                    Text(
                        text = "Showing ${currentPhotoIndex + 1} of ${photoQueue.size}",
                        color = AtvColors.TextSecondary,
                        fontSize = 12.sp,
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TransportPillButton(
                    icon = Icons.Rounded.SkipPrevious,
                    label = "Previous",
                    enabled = !isCastingBusy && photoQueue.size > 1 && currentPhotoIndex > 0,
                    onClick = onPreviousPhoto,
                    modifier = Modifier.weight(1f),
                )
                TransportPillButton(
                    icon = Icons.Rounded.SkipNext,
                    label = "Next",
                    enabled = !isCastingBusy && photoQueue.size > 1 && currentPhotoIndex < photoQueue.lastIndex,
                    onClick = onNextPhoto,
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
                        modifier = Modifier.padding(horizontal = 14.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = "Stop photo slideshow",
                            tint = AtvColors.Red,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(AtvColors.SurfaceElevated)
                    .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp)),
            ) {
                photoQueue.forEachIndexed { index, item ->
                    val isCurrent = index == currentPhotoIndex && nowCastingKind == AirPlayMediaKind.Photo
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isCastingBusy) { onCastPhotoAt(index) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(
                                    if (isCurrent) AtvColors.Green.copy(alpha = 0.18f)
                                    else AtvColors.ButtonFill,
                                ),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Photo,
                                contentDescription = null,
                                tint = if (isCurrent) AtvColors.Green else AtvColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.displayName,
                                color = AtvColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "Slide ${index + 1}",
                                color = AtvColors.TextSecondary,
                                fontSize = 11.5.sp,
                            )
                        }
                        if (isCurrent) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(AtvColors.Green.copy(alpha = 0.16f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) {
                                Text(
                                    text = "On TV",
                                    color = AtvColors.Green,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                    if (index < photoQueue.lastIndex) {
                        HorizontalDivider(
                            color = AtvColors.Hairline.copy(alpha = 0.65f),
                            modifier = Modifier.padding(start = 60.dp),
                        )
                    }
                }
            }
        }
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
