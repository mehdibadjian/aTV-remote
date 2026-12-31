package com.atvremote.app.ui.remote

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Airplay
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.atvremote.app.ui.apps.AppsSheet
import com.atvremote.app.ui.keyboard.KeyboardSheet
import com.atvremote.app.ui.pairing.DevicePickerSheet
import com.atvremote.app.ui.pairing.ManualConnectDialog
import com.atvremote.app.ui.pairing.PairingPinSheet
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.app.viewmodel.RemoteInputMode
import com.atvremote.app.viewmodel.RemoteUiState
import com.atvremote.app.viewmodel.RemoteViewModel
import com.atvremote.core.protocol.companion.AttentionState
import com.atvremote.core.protocol.companion.ConnectionState
import com.atvremote.core.protocol.companion.HidCommand
import kotlinx.coroutines.delay

@Composable
fun RemoteScreen(
    viewModel: RemoteViewModel,
    onOpenFindRemote: () -> Unit,
    onOpenAirPlay: () -> Unit,
    isAirPlayCasting: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val isConnected = state.connectionState == ConnectionState.Connected

    // Auto-dismiss transient toast feedback
    LaunchedEffect(state.statusToast) {
        if (state.statusToast != null) {
            delay(2_200L)
            viewModel.dismissToast()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AtvColors.Background),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(top = 10.dp, bottom = 14.dp),
        ) {
            // Top bar: Power | Device Selector Pill | Find Pill + Keyboard
            TopControlBar(
                state = state,
                isConnected = isConnected,
                onPowerClick = { viewModel.togglePower() },
                onSelectorClick = { viewModel.openDevicePicker() },
                onFindClick = onOpenFindRemote,
                onKeyboardClick = { viewModel.openKeyboardSheet() },
            )

            // Status / Error Banner
            AnimatedVisibility(
                visible = state.connectionState != ConnectionState.Connected,
                enter = fadeIn() + slideInVertically { -it / 2 },
                exit = fadeOut() + slideOutVertically { -it / 2 },
            ) {
                ConnectionBanner(
                    state = state,
                    onChooseTv = { viewModel.openDevicePicker() },
                    onReconnect = { viewModel.reconnectActiveDevice() },
                    onRepair = { viewModel.repairActiveDevice() },
                    modifier = Modifier.padding(top = 12.dp),
                )
            }

            Spacer(Modifier.height(14.dp))

            // Centerpiece Navigation Surface (Touchpad <-> Clickpad)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                AnimatedContent(
                    targetState = state.inputMode,
                    transitionSpec = {
                        (fadeIn() + scaleIn(initialScale = 0.96f)) togetherWith
                            (fadeOut() + scaleOut(targetScale = 0.96f))
                    },
                    label = "inputModeTransition",
                ) { mode ->
                    when (mode) {
                        RemoteInputMode.Touchpad -> {
                            TouchpadSurface(
                                enabled = isConnected,
                                onTouch = { x, y, phase -> viewModel.sendTouch(x, y, phase) },
                                onSwipe = { sx, sy, ex, ey, dur ->
                                    viewModel.sendSwipe(sx, sy, ex, ey, dur)
                                },
                                onSelect = { viewModel.pressButton(HidCommand.Select) },
                                onLongPress = { viewModel.holdButton(HidCommand.Select, 650L) },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(vertical = 4.dp),
                            )
                        }
                        RemoteInputMode.Clickpad -> {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                ClickpadSurface(
                                    enabled = isConnected,
                                    onDirection = { cmd -> viewModel.pressButton(cmd) },
                                    onSelect = { viewModel.pressButton(HidCommand.Select) },
                                    onSelectLongPress = { viewModel.holdButton(HidCommand.Select, 650L) },
                                    modifier = Modifier
                                        .widthIn(max = 290.dp)
                                        .fillMaxWidth(0.86f),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(22.dp))

            // Authentic iOS Button Cluster
            RemoteButtonCluster(
                enabled = isConnected,
                onBack = { viewModel.pressButton(HidCommand.Menu) },
                onBackLongPress = { viewModel.pressButton(HidCommand.Home) },
                onHome = { viewModel.pressButton(HidCommand.Home) },
                onHomeDoubleTap = { viewModel.doubleTapButton(HidCommand.Home) },
                onHomeLongPress = { viewModel.holdButton(HidCommand.Home, 800L) },
                onSkipBack = { viewModel.skipBy(-10.0) },
                onPlayPause = { viewModel.pressButton(HidCommand.PlayPause) },
                onSkipForward = { viewModel.skipBy(10.0) },
                onVolumeDown = { viewModel.pressButton(HidCommand.VolumeDown) },
                onVolumeUp = { viewModel.pressButton(HidCommand.VolumeUp) },
                onCaptions = { viewModel.toggleCaptions() },
                onSiriHold = { viewModel.holdButton(HidCommand.Siri, 900L) },
            )

            Spacer(Modifier.height(18.dp))

            // Bottom Compact Pill Bar
            BottomUtilityBar(
                inputMode = state.inputMode,
                isConnected = isConnected,
                isDemoMode = state.isDemoMode,
                hasActiveDevice = state.activeDevice != null,
                isAirPlayCasting = isAirPlayCasting,
                onToggleInputMode = { viewModel.toggleInputMode() },
                onOpenApps = { viewModel.openAppsSheet() },
                onOpenAirPlay = onOpenAirPlay,
                onSiri = { viewModel.holdButton(HidCommand.Siri, 900L) },
                onDisconnectOrSwitch = {
                    if (isConnected) {
                        viewModel.disconnect()
                    } else {
                        viewModel.openDevicePicker()
                    }
                },
            )
        }

        // Transient floating toast pill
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

    // ---- Modal Sheets & Dialogs ----

    if (state.showDevicePicker && !state.pairingState.isActive) {
        DevicePickerSheet(
            pairedDevices = state.pairedDevices,
            discoveredDevices = state.discoveredDevices,
            activeDeviceId = state.activeDevice?.id,
            connectionState = state.connectionState,
            isDemoMode = state.isDemoMode,
            isScanning = state.isScanning,
            discoveryError = state.discoveryError,
            onSelectPaired = { viewModel.selectPairedDevice(it) },
            onForgetPaired = { viewModel.forgetDevice(it) },
            onSelectDiscovered = { viewModel.startPairing(it) },
            onRefreshDiscovery = { viewModel.refreshDiscovery() },
            onOpenManualConnect = { viewModel.openManualConnect() },
            onTryDemo = { viewModel.connectDemoMode() },
            onDismiss = { viewModel.dismissDevicePicker() },
        )
    }

    if (state.pairingState.isActive) {
        PairingPinSheet(
            state = state.pairingState,
            onDigit = { viewModel.onPinDigit(it) },
            onBackspace = { viewModel.onPinBackspace() },
            onRetry = { viewModel.retryPairing() },
            onDismiss = { viewModel.cancelPairing() },
        )
    }

    if (state.showManualConnect && !state.pairingState.isActive) {
        ManualConnectDialog(
            onConnect = { host, port, name -> viewModel.startManualPairing(host, port, name) },
            onDismiss = { viewModel.dismissManualConnect() },
        )
    }

    if (state.showAppsSheet) {
        AppsSheet(
            apps = state.apps,
            isLoading = state.isLoadingApps,
            errorMessage = state.appsError,
            onLaunchApp = { viewModel.launchApp(it) },
            onRefresh = { viewModel.refreshApps() },
            onDismiss = { viewModel.dismissAppsSheet() },
        )
    }

    if (state.showKeyboardSheet) {
        KeyboardSheet(
            textInputState = state.textInputState,
            draft = state.keyboardDraft,
            isConnected = isConnected,
            onDraftChange = { viewModel.onKeyboardDraftChange(it) },
            onClear = { viewModel.clearKeyboardText() },
            onSend = { submit -> viewModel.sendKeyboardText(submit = submit) },
            onDismiss = { viewModel.dismissKeyboardSheet() },
        )
    }
}

@Composable
private fun TopControlBar(
    state: RemoteUiState,
    isConnected: Boolean,
    onPowerClick: () -> Unit,
    onSelectorClick: () -> Unit,
    onFindClick: () -> Unit,
    onKeyboardClick: () -> Unit,
) {
    val powerDotColor = when {
        !isConnected -> Color.Transparent
        state.attentionState == AttentionState.Awake -> AtvColors.Green
        state.attentionState == AttentionState.Screensaver -> AtvColors.Amber
        state.attentionState == AttentionState.Asleep -> AtvColors.TextTertiary
        else -> AtvColors.TextSecondary
    }

    val statusDotColor = when (state.connectionState) {
        ConnectionState.Connected -> if (state.isDemoMode) AtvColors.Cyan else AtvColors.Green
        ConnectionState.Connecting -> AtvColors.Amber
        is ConnectionState.Error -> AtvColors.Red
        ConnectionState.Disconnected -> if (state.activeDevice != null) AtvColors.Red else AtvColors.TextTertiary
    }

    val keyboardActive = state.textInputState.active

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        // Power button with subtle attention dot
        Box(contentAlignment = Alignment.Center) {
            IosRemoteButton(
                onClick = onPowerClick,
                contentDescription = if (state.attentionState == AttentionState.Asleep) "Wake Apple TV" else "Sleep Apple TV",
                size = 40.dp,
                enabled = isConnected,
                containerColor = AtvColors.SurfaceElevated,
                pressedColor = AtvColors.ButtonPressed,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PowerSettingsNew,
                    contentDescription = null,
                    tint = if (state.attentionState == AttentionState.Asleep && isConnected) {
                        AtvColors.Red
                    } else {
                        AtvColors.TextPrimary
                    },
                    modifier = Modifier.size(19.dp),
                )
            }
            if (isConnected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(3.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(powerDotColor),
                )
            }
        }

        // Center Apple TV selector pill
        IosRemotePillButton(
            onClick = onSelectorClick,
            height = 40.dp,
            contentPaddingHorizontal = 12.dp,
            containerColor = AtvColors.SurfaceElevated,
            contentDescription = "Choose Apple TV",
            modifier = Modifier.weight(1f),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusDotColor),
            )
            Text(
                text = state.activeDevice?.name ?: "Choose a TV",
                color = AtvColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = AtvColors.TextSecondary,
                modifier = Modifier.size(17.dp),
            )
        }

        // Find Remote pill button
        IosRemotePillButton(
            onClick = onFindClick,
            height = 40.dp,
            contentPaddingHorizontal = 11.dp,
            containerColor = AtvColors.SurfaceElevated,
            contentDescription = "Find Siri Remote",
        ) {
            Icon(
                imageVector = Icons.Rounded.Radar,
                contentDescription = null,
                tint = AtvColors.Blue,
                modifier = Modifier.size(17.dp),
            )
            Text(
                text = "Find",
                color = AtvColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        // Keyboard button (lights up iOS Blue with dot when tvOS text field is focused)
        Box(contentAlignment = Alignment.Center) {
            IosRemoteButton(
                onClick = onKeyboardClick,
                contentDescription = "Keyboard",
                size = 40.dp,
                enabled = isConnected || keyboardActive,
                containerColor = if (keyboardActive) AtvColors.Blue else AtvColors.SurfaceElevated,
                pressedColor = if (keyboardActive) AtvColors.Blue.copy(alpha = 0.8f) else AtvColors.ButtonPressed,
                borderColor = if (keyboardActive) AtvColors.Blue.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.08f),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Keyboard,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(19.dp),
                )
            }
            if (keyboardActive) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(3.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(Color.White),
                )
            }
        }
    }
}

@Composable
private fun ConnectionBanner(
    state: RemoteUiState,
    onChooseTv: () -> Unit,
    onReconnect: () -> Unit,
    onRepair: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val conn = state.connectionState
    val hasDevice = state.activeDevice != null

    val (accent, message, actionLabel, onAction) = when {
        conn is ConnectionState.Connecting -> BannerSpec(
            accent = AtvColors.Amber,
            message = "Connecting to ${state.activeDevice?.name ?: "Apple TV"}…",
            actionLabel = null,
            onAction = null,
        )
        conn is ConnectionState.Error && conn.requiresRepair -> BannerSpec(
            accent = AtvColors.Red,
            message = conn.message,
            actionLabel = "Re-pair",
            onAction = onRepair,
        )
        conn is ConnectionState.Error -> BannerSpec(
            accent = AtvColors.Red,
            message = conn.message,
            actionLabel = "Reconnect",
            onAction = onReconnect,
        )
        !hasDevice -> BannerSpec(
            accent = AtvColors.Blue,
            message = "No Apple TV selected",
            actionLabel = "Choose TV",
            onAction = onChooseTv,
        )
        else -> BannerSpec(
            accent = AtvColors.TextSecondary,
            message = "Disconnected from ${state.activeDevice?.name}",
            actionLabel = "Reconnect",
            onAction = onReconnect,
        )
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(AtvColors.Surface)
            .border(0.75.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (conn is ConnectionState.Connecting) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = accent,
            )
        } else {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = message,
            color = AtvColors.TextPrimary,
            fontSize = 13.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.width(10.dp))
            Text(
                text = actionLabel,
                color = AtvColors.Blue,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

private data class BannerSpec(
    val accent: Color,
    val message: String,
    val actionLabel: String?,
    val onAction: (() -> Unit)?,
)

@Composable
private fun RemoteButtonCluster(
    enabled: Boolean,
    onBack: () -> Unit,
    onBackLongPress: () -> Unit,
    onHome: () -> Unit,
    onHomeDoubleTap: () -> Unit,
    onHomeLongPress: () -> Unit,
    onSkipBack: () -> Unit,
    onPlayPause: () -> Unit,
    onSkipForward: () -> Unit,
    onVolumeDown: () -> Unit,
    onVolumeUp: () -> Unit,
    onCaptions: () -> Unit,
    onSiriHold: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        // Row 1: 2 large 68.dp buttons — Back (<) & TV/Home
        Row(
            horizontalArrangement = Arrangement.spacedBy(44.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            IosRemoteButton(
                onClick = onBack,
                onLongClick = onBackLongPress,
                contentDescription = "Back",
                size = 68.dp,
                enabled = enabled,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ChevronLeft,
                    contentDescription = null,
                    tint = AtvColors.TextPrimary,
                    modifier = Modifier.size(34.dp),
                )
            }

            IosRemoteButton(
                onClick = onHome,
                onDoubleClick = onHomeDoubleTap,
                onLongClick = onHomeLongPress,
                contentDescription = "TV Home",
                size = 68.dp,
                enabled = enabled,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tv,
                    contentDescription = null,
                    tint = AtvColors.TextPrimary,
                    modifier = Modifier.size(27.dp),
                )
            }
        }

        // Row 2: 3 60.dp buttons — -10s, Play/Pause, +10s
        Row(
            horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            IosRemoteButton(
                onClick = onSkipBack,
                contentDescription = "Skip back 10 seconds",
                size = 60.dp,
                enabled = enabled,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Replay10,
                    contentDescription = null,
                    tint = AtvColors.TextPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }

            IosRemoteButton(
                onClick = onPlayPause,
                contentDescription = "Play or Pause",
                size = 60.dp,
                enabled = enabled,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = AtvColors.TextPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                    Icon(
                        imageVector = Icons.Rounded.Pause,
                        contentDescription = null,
                        tint = AtvColors.TextPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            IosRemoteButton(
                onClick = onSkipForward,
                contentDescription = "Skip forward 10 seconds",
                size = 60.dp,
                enabled = enabled,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Forward10,
                    contentDescription = null,
                    tint = AtvColors.TextPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }
        }

        // Row 3: 3 60.dp buttons — Vol -, CC / Siri, Vol +
        Row(
            horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            IosRemoteButton(
                onClick = onVolumeDown,
                contentDescription = "Volume down",
                size = 60.dp,
                enabled = enabled,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.VolumeDown,
                    contentDescription = null,
                    tint = AtvColors.TextPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }

            IosRemoteButton(
                onClick = onCaptions,
                onLongClick = onSiriHold,
                contentDescription = "Captions, hold for Siri",
                size = 60.dp,
                enabled = enabled,
                glowColor = AtvColors.Cyan,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ClosedCaption,
                    contentDescription = null,
                    tint = AtvColors.TextPrimary,
                    modifier = Modifier.size(25.dp),
                )
            }

            IosRemoteButton(
                onClick = onVolumeUp,
                contentDescription = "Volume up",
                size = 60.dp,
                enabled = enabled,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = null,
                    tint = AtvColors.TextPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}

@Composable
private fun BottomUtilityBar(
    inputMode: RemoteInputMode,
    isConnected: Boolean,
    isDemoMode: Boolean,
    hasActiveDevice: Boolean,
    isAirPlayCasting: Boolean,
    onToggleInputMode: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenAirPlay: () -> Unit,
    onSiri: () -> Unit,
    onDisconnectOrSwitch: () -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        // Touchpad / Clickpad icon-only toggle so all 5 pills fit cleanly on 360dp widths
        IosRemotePillButton(
            onClick = onToggleInputMode,
            height = 38.dp,
            contentPaddingHorizontal = 10.dp,
            containerColor = AtvColors.SurfaceElevated,
            contentDescription = if (inputMode == RemoteInputMode.Touchpad) {
                "Switch to Clickpad"
            } else {
                "Switch to Touchpad"
            },
        ) {
            Icon(
                imageVector = if (inputMode == RemoteInputMode.Touchpad) {
                    Icons.Rounded.RadioButtonChecked
                } else {
                    Icons.Rounded.TouchApp
                },
                contentDescription = null,
                tint = AtvColors.TextPrimary,
                modifier = Modifier.size(16.dp),
            )
        }

        // Apps button
        IosRemotePillButton(
            onClick = onOpenApps,
            height = 38.dp,
            enabled = isConnected,
            contentPaddingHorizontal = 9.dp,
            containerColor = AtvColors.SurfaceElevated,
            contentDescription = "Open apps",
        ) {
            Icon(
                imageVector = Icons.Rounded.Apps,
                contentDescription = null,
                tint = AtvColors.TextPrimary,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = "Apps",
                color = AtvColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }

        // AirPlay button (glows iOS Blue while casting)
        IosRemotePillButton(
            onClick = onOpenAirPlay,
            height = 38.dp,
            contentPaddingHorizontal = 9.dp,
            containerColor = if (isAirPlayCasting) {
                AtvColors.Blue.copy(alpha = 0.22f)
            } else {
                AtvColors.SurfaceElevated
            },
            borderColor = if (isAirPlayCasting) {
                AtvColors.Blue.copy(alpha = 0.72f)
            } else {
                Color.White.copy(alpha = 0.1f)
            },
            contentDescription = if (isAirPlayCasting) "AirPlay casting active" else "Open AirPlay",
        ) {
            Icon(
                imageVector = Icons.Rounded.Airplay,
                contentDescription = null,
                tint = if (isAirPlayCasting) AtvColors.Blue else AtvColors.TextPrimary,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = "AirPlay",
                color = if (isAirPlayCasting) AtvColors.Blue else AtvColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }

        // Siri button
        IosRemotePillButton(
            onClick = onSiri,
            onLongClick = onSiri,
            height = 38.dp,
            enabled = isConnected,
            contentPaddingHorizontal = 9.dp,
            containerColor = AtvColors.SurfaceElevated,
            borderColor = AtvColors.Cyan.copy(alpha = 0.25f),
            contentDescription = "Siri",
        ) {
            Icon(
                imageVector = Icons.Rounded.Mic,
                contentDescription = null,
                tint = AtvColors.Cyan,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = "Siri",
                color = AtvColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }

        // Disconnect / Switch TV (or Demo badge)
        IosRemotePillButton(
            onClick = onDisconnectOrSwitch,
            height = 38.dp,
            contentPaddingHorizontal = 9.dp,
            containerColor = if (isDemoMode) {
                AtvColors.Cyan.copy(alpha = 0.16f)
            } else {
                AtvColors.SurfaceElevated
            },
            borderColor = if (isDemoMode) {
                AtvColors.Cyan.copy(alpha = 0.4f)
            } else {
                Color.White.copy(alpha = 0.1f)
            },
            contentDescription = if (isConnected) "Disconnect" else "Switch TV",
        ) {
            if (isDemoMode) {
                Text(
                    text = "Demo",
                    color = AtvColors.Cyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            } else if (isConnected) {
                Icon(
                    imageVector = Icons.Rounded.LinkOff,
                    contentDescription = null,
                    tint = AtvColors.TextSecondary,
                    modifier = Modifier.size(16.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Tv,
                    contentDescription = null,
                    tint = if (hasActiveDevice) AtvColors.TextSecondary else AtvColors.Blue,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
