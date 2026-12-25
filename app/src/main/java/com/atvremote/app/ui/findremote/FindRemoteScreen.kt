package com.atvremote.app.ui.findremote

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HorizontalRule
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SouthEast
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.app.viewmodel.FindRemoteViewModel
import com.atvremote.core.discovery.model.PairedAppleTv
import com.atvremote.core.findremote.ble.BleScanState
import com.atvremote.core.findremote.proximity.ProximityTrend
import com.atvremote.core.findremote.proximity.ProximityZone
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * Full-screen OLED Find Remote experience with Apple Find My inspired proximity radar,
 * adaptive haptic heartbeat pulses, permission/Bluetooth recovery cards, and device pinning.
 */
@Composable
fun FindRemoteScreen(
    viewModel: FindRemoteViewModel,
    activeDevice: PairedAppleTv?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(activeDevice) {
        viewModel.setActiveDevice(activeDevice)
    }

    // Lifecycle-aware scanning guarantees BLE scanning stops when leaving the screen or backgrounding.
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.start()
                Lifecycle.Event.ON_PAUSE -> viewModel.stop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            viewModel.start()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stop()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.onPermissionsUpdated()
    }

    val blockingState = if (!uiState.useDemoMode) {
        when (val state = uiState.scanState) {
            is BleScanState.PermissionRequired,
            BleScanState.BluetoothDisabled,
            BleScanState.UnsupportedHardware,
            is BleScanState.Error,
            -> state

            BleScanState.Idle,
            BleScanState.Scanning,
            -> null
        }
    } else {
        null
    }

    // Adaptive Find My haptic heartbeat scaling interval, pulse duration, and amplitude with proximity.
    LaunchedEffect(
        uiState.proximity.hapticIntervalMs,
        uiState.proximity.zone,
        uiState.hapticsEnabled,
        blockingState,
    ) {
        val intervalMs = uiState.proximity.hapticIntervalMs ?: return@LaunchedEffect
        if (!uiState.hapticsEnabled || blockingState != null) return@LaunchedEffect

        val vibrator = resolveVibrator(context) ?: return@LaunchedEffect
        if (!vibrator.hasVibrator()) return@LaunchedEffect

        while (true) {
            val (durationMs, amplitude) = hapticPulseForZone(uiState.proximity.zone)
            triggerHapticPulse(vibrator, durationMs, amplitude)
            delay(intervalMs)
        }
    }

    val ambientTint by animateColorAsState(
        targetValue = when {
            blockingState != null -> Color.Transparent
            uiState.proximity.zone == ProximityZone.Here -> AtvColors.Green.copy(alpha = 0.24f)
            uiState.proximity.zone == ProximityZone.VeryClose -> AtvColors.Green.copy(alpha = 0.14f)
            uiState.proximity.zone == ProximityZone.Near -> Color(0xFF64D2FF).copy(alpha = 0.12f)
            uiState.proximity.zone == ProximityZone.Far -> AtvColors.Cyan.copy(alpha = 0.08f)
            else -> Color.White.copy(alpha = 0.025f)
        },
        animationSpec = tween(durationMillis = 550),
        label = "screen_ambient_tint",
    )

    val subtitleText = when {
        uiState.lockedCandidate != null -> uiState.lockedCandidate!!.displayName
        !uiState.pinnedName.isNullOrBlank() -> "${uiState.pinnedName} (Searching)"
        !uiState.pinnedAddress.isNullOrBlank() -> "Pinned Remote (Searching)"
        uiState.useDemoMode -> "Simulated Siri Remote"
        else -> "Listening for Apple BLE"
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AtvColors.Background)
            .background(
                Brush.radialGradient(
                    colors = listOf(ambientTint, Color.Transparent),
                    radius = 1200f,
                ),
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FindRemoteTopBar(
                subtitle = subtitleText,
                candidateCount = uiState.candidates.size,
                isPinned = !uiState.pinnedAddress.isNullOrBlank(),
                onClose = onClose,
                onOpenDevices = { viewModel.setShowCandidatePicker(true) },
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                // Keep subtle breathing radar canvas behind cards for continuous OLED elegance.
                ProximityRadarCanvas(
                    reading = uiState.proximity,
                    isMuted = blockingState != null,
                    modifier = Modifier.fillMaxSize(),
                )

                if (blockingState != null) {
                    ScannerStatusCard(
                        state = blockingState,
                        onGrantPermission = {
                            val permissions = viewModel.requiredPermissions()
                            if (permissions.isNotEmpty()) {
                                permissionLauncher.launch(permissions.toTypedArray())
                            } else {
                                viewModel.onPermissionsUpdated()
                            }
                        },
                        onOpenBluetoothSettings = { openBluetoothSettings(context) },
                        onRetry = { viewModel.start() },
                        onEnableDemo = { viewModel.setDemoMode(true) },
                    )
                }
            }

            if (blockingState == null) {
                ProximityReadoutSection(
                    zone = uiState.proximity.zone,
                    trend = uiState.proximity.trend,
                    smoothedRssi = uiState.proximity.smoothedRssi,
                    useDemoMode = uiState.useDemoMode,
                )
                Spacer(modifier = Modifier.height(22.dp))
            } else {
                Spacer(modifier = Modifier.height(14.dp))
            }

            BottomControlsBar(
                hapticsEnabled = uiState.hapticsEnabled,
                useDemoMode = uiState.useDemoMode,
                candidateCount = uiState.candidates.size,
                onToggleHaptics = viewModel::toggleHaptics,
                onToggleDemoMode = { viewModel.setDemoMode(!uiState.useDemoMode) },
                onOpenDevices = { viewModel.setShowCandidatePicker(true) },
            )

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = "Uses BLE signal strength · Apple UWB Find My is not available on Android.",
                color = AtvColors.TextSecondary.copy(alpha = 0.65f),
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }

        if (uiState.showCandidatePicker) {
            BleCandidatePickerSheet(
                candidates = uiState.candidates,
                pinnedAddress = uiState.pinnedAddress,
                pinnedName = uiState.pinnedName,
                useDemoMode = uiState.useDemoMode,
                hasActiveAppleTv = uiState.activeDevice != null,
                onPinCandidate = viewModel::pinCandidate,
                onUnpin = viewModel::unpinRemote,
                onDismiss = { viewModel.setShowCandidatePicker(false) },
            )
        }
    }
}

@Composable
private fun FindRemoteTopBar(
    subtitle: String,
    candidateCount: Int,
    isPinned: Boolean,
    onClose: () -> Unit,
    onOpenDevices: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            onClick = onClose,
            shape = CircleShape,
            color = AtvColors.ButtonFill,
            border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.14f)),
            modifier = Modifier.size(42.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close Find Remote",
                    tint = AtvColors.TextPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Find Remote",
                color = AtvColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp,
                maxLines = 1,
            )
            Spacer(modifier = Modifier.height(1.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (isPinned) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(AtvColors.Green),
                    )
                }
                Text(
                    text = subtitle,
                    color = AtvColors.TextSecondary,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Surface(
            onClick = onOpenDevices,
            shape = RoundedCornerShape(50),
            color = AtvColors.ButtonFill,
            border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.14f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Devices",
                    color = AtvColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                if (candidateCount > 0) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(AtvColors.Cyan.copy(alpha = 0.22f))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = candidateCount.toString(),
                            color = AtvColors.Cyan,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProximityReadoutSection(
    zone: ProximityZone,
    trend: ProximityTrend,
    smoothedRssi: Float?,
    useDemoMode: Boolean,
) {
    val headline = when (zone) {
        ProximityZone.Searching -> "Searching…"
        ProximityZone.Far -> "Far"
        ProximityZone.Near -> "Near"
        ProximityZone.VeryClose -> "Very Close"
        ProximityZone.Here -> "Here"
    }
    val headlineColor by animateColorAsState(
        targetValue = when (zone) {
            ProximityZone.Searching -> AtvColors.TextPrimary
            ProximityZone.Far -> AtvColors.Cyan
            ProximityZone.Near -> Color(0xFF9EE4FF)
            ProximityZone.VeryClose -> AtvColors.Green
            ProximityZone.Here -> AtvColors.Green
        },
        animationSpec = tween(durationMillis = 400),
        label = "proximity_headline_color",
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (useDemoMode) {
            Surface(
                color = AtvColors.Cyan.copy(alpha = 0.14f),
                shape = RoundedCornerShape(50),
                border = BorderStroke(0.5.dp, AtvColors.Cyan.copy(alpha = 0.38f)),
            ) {
                Text(
                    text = "DEMO SIGNAL",
                    color = AtvColors.Cyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        Text(
            text = headline,
            color = headlineColor,
            fontSize = 42.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-1.0).sp,
            textAlign = TextAlign.Center,
        )

        Spacer(modifier = Modifier.height(10.dp))

        if (smoothedRssi != null) {
            val (trendLabel, trendColor, trendIcon) = when (trend) {
                ProximityTrend.GettingCloser ->
                    Triple("Getting closer", AtvColors.Green, Icons.Rounded.NorthEast)
                ProximityTrend.MovingAway ->
                    Triple("Moving away", AtvColors.Amber, Icons.Rounded.SouthEast)
                ProximityTrend.Steady ->
                    Triple("Hold steady", AtvColors.TextSecondary, Icons.Rounded.HorizontalRule)
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    color = trendColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(0.5.dp, trendColor.copy(alpha = 0.35f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = trendIcon,
                            contentDescription = null,
                            tint = trendColor,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = trendLabel,
                            color = trendColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

                Surface(
                    color = AtvColors.SurfaceElevated,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(0.5.dp, AtvColors.Hairline),
                ) {
                    Text(
                        text = "${smoothedRssi.roundToInt()} dBm",
                        color = AtvColors.TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        } else {
            Text(
                text = "Move around slowly and press a button on your remote.",
                color = AtvColors.TextSecondary,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
    }
}

@Composable
private fun ScannerStatusCard(
    state: BleScanState,
    onGrantPermission: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onRetry: () -> Unit,
    onEnableDemo: () -> Unit,
) {
    val icon: ImageVector
    val iconTint: Color
    val title: String
    val body: String
    val primaryActionLabel: String?
    val onPrimaryAction: (() -> Unit)?

    when (state) {
        is BleScanState.PermissionRequired -> {
            icon = Icons.Rounded.Security
            iconTint = AtvColors.Blue
            title = "Bluetooth Permission Needed"
            body = "Allow nearby device access so your phone can measure Siri Remote BLE signal strength."
            primaryActionLabel = "Grant Permission"
            onPrimaryAction = onGrantPermission
        }

        BleScanState.BluetoothDisabled -> {
            icon = Icons.Rounded.BluetoothDisabled
            iconTint = AtvColors.Amber
            title = "Bluetooth Is Turned Off"
            body = "Turn on Bluetooth to scan for nearby Apple BLE beacons from your Siri Remote."
            primaryActionLabel = "Open Bluetooth Settings"
            onPrimaryAction = onOpenBluetoothSettings
        }

        BleScanState.UnsupportedHardware -> {
            icon = Icons.Rounded.Sensors
            iconTint = AtvColors.TextSecondary
            title = "BLE Hardware Unavailable"
            body = "This device does not support Bluetooth LE scanning. You can preview the radar using Demo Mode."
            primaryActionLabel = null
            onPrimaryAction = null
        }

        is BleScanState.Error -> {
            icon = Icons.Rounded.ErrorOutline
            iconTint = AtvColors.Red
            title = "Scan Interrupted"
            body = state.message
            primaryActionLabel = "Try Again"
            onPrimaryAction = onRetry
        }

        BleScanState.Idle,
        BleScanState.Scanning,
        -> return
    }

    Surface(
        color = AtvColors.SurfaceElevated.copy(alpha = 0.94f),
        shape = RoundedCornerShape(26.dp),
        border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.10f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(iconTint.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(28.dp),
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = title,
                color = AtvColors.TextPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = body,
                color = AtvColors.TextSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(20.dp))

            if (primaryActionLabel != null && onPrimaryAction != null) {
                Button(
                    onClick = onPrimaryAction,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AtvColors.Blue,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(
                        text = primaryActionLabel,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(onClick = onEnableDemo) {
                    Text(
                        text = "Try Demo Radar",
                        color = AtvColors.Cyan,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            } else {
                Button(
                    onClick = onEnableDemo,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AtvColors.Cyan.copy(alpha = 0.22f),
                        contentColor = AtvColors.Cyan,
                    ),
                    border = BorderStroke(0.75.dp, AtvColors.Cyan.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(
                        text = "Try Demo Radar",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomControlsBar(
    hapticsEnabled: Boolean,
    useDemoMode: Boolean,
    candidateCount: Int,
    onToggleHaptics: () -> Unit,
    onToggleDemoMode: () -> Unit,
    onOpenDevices: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ControlPill(
            label = if (hapticsEnabled) "Haptics On" else "Haptics Off",
            icon = Icons.Rounded.Vibration,
            active = hapticsEnabled,
            activeTint = AtvColors.Green,
            onClick = onToggleHaptics,
            modifier = Modifier.weight(1f),
        )
        ControlPill(
            label = if (useDemoMode) "Demo Radar" else "Live BLE",
            icon = if (useDemoMode) Icons.Rounded.Radar else Icons.AutoMirrored.Rounded.BluetoothSearching,
            active = useDemoMode,
            activeTint = AtvColors.Cyan,
            onClick = onToggleDemoMode,
            modifier = Modifier.weight(1f),
        )
        ControlPill(
            label = if (candidateCount > 0) "Devices ($candidateCount)" else "Devices",
            icon = Icons.Rounded.Sensors,
            active = false,
            activeTint = AtvColors.Blue,
            onClick = onOpenDevices,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ControlPill(
    label: String,
    icon: ImageVector,
    active: Boolean,
    activeTint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgColor = if (active) activeTint.copy(alpha = 0.16f) else AtvColors.ButtonFill
    val borderColor = if (active) activeTint.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.10f)
    val contentColor = if (active) activeTint else AtvColors.TextPrimary

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = bgColor,
        border = BorderStroke(0.75.dp, borderColor),
        modifier = modifier.height(58.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(19.dp),
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = label,
                color = contentColor,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun hapticPulseForZone(zone: ProximityZone): Pair<Long, Int> = when (zone) {
    ProximityZone.Far -> 14L to 70
    ProximityZone.Near -> 18L to 125
    ProximityZone.VeryClose -> 22L to 185
    ProximityZone.Here -> 28L to 245
    ProximityZone.Searching -> 0L to 0
}

private fun resolveVibrator(context: Context): Vibrator? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
}

private fun triggerHapticPulse(vibrator: Vibrator, durationMs: Long, amplitude: Int) {
    if (durationMs <= 0L || amplitude <= 0) return
    try {
        val effect = VibrationEffect.createOneShot(
            durationMs,
            amplitude.coerceIn(1, 255),
        )
        vibrator.vibrate(effect)
    } catch (_: Throwable) {
        // Guard against OEM vibration permission or hardware exceptions.
    }
}

private fun openBluetoothSettings(context: Context) {
    val bluetoothIntent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(bluetoothIntent)
    } catch (_: ActivityNotFoundException) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
        }
    }
}
