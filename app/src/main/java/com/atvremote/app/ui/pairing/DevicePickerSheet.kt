package com.atvremote.app.ui.pairing

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.core.discovery.model.AppleTvModelNames
import com.atvremote.core.discovery.model.DiscoveredAppleTv
import com.atvremote.core.discovery.model.PairedAppleTv
import com.atvremote.core.protocol.companion.ConnectionState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicePickerSheet(
    pairedDevices: List<PairedAppleTv>,
    discoveredDevices: List<DiscoveredAppleTv>,
    activeDeviceId: String?,
    connectionState: ConnectionState,
    isDemoMode: Boolean,
    isScanning: Boolean,
    discoveryError: String?,
    onSelectPaired: (PairedAppleTv) -> Unit,
    onForgetPaired: (String) -> Unit,
    onSelectDiscovered: (DiscoveredAppleTv) -> Unit,
    onRefreshDiscovery: () -> Unit,
    onOpenManualConnect: () -> Unit,
    onTryDemo: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val pairedIds = pairedDevices.map { it.id }.toSet()
    val nearbyUnpaired = discoveredDevices.filterNot { it.id in pairedIds }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AtvColors.Surface,
        contentColor = AtvColors.TextPrimary,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 36.dp, height = 5.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.22f)),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Choose an Apple TV",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AtvColors.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onRefreshDiscovery) {
                    if (isScanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = AtvColors.Blue,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Rescan",
                            tint = AtvColors.Blue,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Paired Apple TVs
            if (pairedDevices.isNotEmpty()) {
                SectionLabel("PAIRED")
                Spacer(Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(AtvColors.SurfaceElevated)
                        .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp)),
                ) {
                    pairedDevices.forEachIndexed { index, device ->
                        val isActive = !isDemoMode && activeDeviceId == device.id
                        val isConnected = isActive && connectionState == ConnectionState.Connected
                        PairedDeviceRow(
                            device = device,
                            isActive = isActive,
                            isConnected = isConnected,
                            onClick = { onSelectPaired(device) },
                            onForget = { onForgetPaired(device.id) },
                        )
                        if (index < pairedDevices.lastIndex) {
                            HorizontalDivider(
                                color = AtvColors.Hairline.copy(alpha = 0.65f),
                                modifier = Modifier.padding(start = 60.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }

            // Nearby discovered Apple TVs
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SectionLabel("NEARBY APPLE TVS")
                if (isScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 1.6.dp,
                        color = AtvColors.TextSecondary,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(AtvColors.SurfaceElevated)
                    .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp)),
            ) {
                when {
                    discoveryError != null -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Wifi,
                                contentDescription = null,
                                tint = AtvColors.Amber,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = discoveryError,
                                color = AtvColors.TextSecondary,
                                fontSize = 14.sp,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    nearbyUnpaired.isEmpty() -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Wifi,
                                contentDescription = null,
                                tint = AtvColors.TextSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = if (isScanning) {
                                        "Searching your Wi-Fi network…"
                                    } else {
                                        "No new Apple TVs found"
                                    },
                                    color = AtvColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = "Make sure your Apple TV is awake on the same network.",
                                    color = AtvColors.TextSecondary,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                    else -> {
                        nearbyUnpaired.forEachIndexed { index, device ->
                            DiscoveredDeviceRow(
                                device = device,
                                onClick = { onSelectDiscovered(device) },
                            )
                            if (index < nearbyUnpaired.lastIndex) {
                                HorizontalDivider(
                                    color = AtvColors.Hairline.copy(alpha = 0.65f),
                                    modifier = Modifier.padding(start = 60.dp),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            // Secondary actions
            SectionLabel("OTHER OPTIONS")
            Spacer(Modifier.height(8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(AtvColors.SurfaceElevated)
                    .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp)),
            ) {
                ActionRow(
                    icon = Icons.Rounded.Add,
                    iconTint = AtvColors.Blue,
                    title = "Add Manually",
                    subtitle = "Connect by IP address and port",
                    onClick = onOpenManualConnect,
                )
                HorizontalDivider(
                    color = AtvColors.Hairline.copy(alpha = 0.65f),
                    modifier = Modifier.padding(start = 60.dp),
                )
                ActionRow(
                    icon = Icons.Rounded.PlayCircleOutline,
                    iconTint = AtvColors.Cyan,
                    title = if (isDemoMode) "Demo Mode Active" else "Try Demo Apple TV",
                    subtitle = "Explore the remote without hardware",
                    trailingCheck = isDemoMode,
                    onClick = onTryDemo,
                )
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = AtvColors.TextSecondary,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.7.sp,
        modifier = Modifier.padding(start = 4.dp),
    )
}

@Composable
private fun PairedDeviceRow(
    device: PairedAppleTv,
    isActive: Boolean,
    isConnected: Boolean,
    onClick: () -> Unit,
    onForget: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (isConnected) AtvColors.Green.copy(alpha = 0.18f)
                    else AtvColors.ButtonFill
                ),
        ) {
            Icon(
                imageVector = Icons.Rounded.Tv,
                contentDescription = null,
                tint = if (isConnected) AtvColors.Green else AtvColors.TextPrimary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.name,
                color = AtvColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${AppleTvModelNames.friendlyName(device.model)} · ${device.host}",
                color = AtvColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isActive) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Active",
                tint = if (isConnected) AtvColors.Green else AtvColors.Blue,
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(20.dp),
            )
        }
        IconButton(onClick = onForget) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "Forget ${device.name}",
                tint = AtvColors.TextSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun DiscoveredDeviceRow(
    device: DiscoveredAppleTv,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(AtvColors.Blue.copy(alpha = 0.16f)),
        ) {
            Icon(
                imageVector = Icons.Rounded.Tv,
                contentDescription = null,
                tint = AtvColors.Blue,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.name,
                color = AtvColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${AppleTvModelNames.friendlyName(device.model)} · ${device.host}:${device.port}",
                color = AtvColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = "Pair",
            color = AtvColors.Blue,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.width(2.dp))
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = AtvColors.TextTertiary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    trailingCheck: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(iconTint.copy(alpha = 0.16f)),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = AtvColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = subtitle,
                color = AtvColors.TextSecondary,
                fontSize = 12.sp,
            )
        }
        if (trailingCheck) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Active",
                tint = AtvColors.Cyan,
                modifier = Modifier.size(20.dp),
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = AtvColors.TextTertiary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
