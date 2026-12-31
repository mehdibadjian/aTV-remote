package com.atvremote.app.ui.airplay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Airplay
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.core.discovery.model.AppleTvModelNames
import com.atvremote.core.discovery.model.PairedAppleTv
import com.atvremote.core.discovery.nsd.DiscoveredAirPlayDevice
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AirPlayReceiverPickerSheet(
    pairedDevices: List<PairedAppleTv>,
    pairedDeviceId: String?,
    receivers: List<DiscoveredAirPlayDevice>,
    selectedTargetId: String?,
    isConnected: Boolean,
    isDemoMode: Boolean,
    isScanning: Boolean,
    discoveryError: String?,
    onSelectPairedDevice: (PairedAppleTv) -> Unit,
    onSelectReceiver: (DiscoveredAirPlayDevice) -> Unit,
    onManualConnect: (host: String, port: Int, name: String?) -> Unit,
    onRefreshDiscovery: () -> Unit,
    onTryDemo: () -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showManualSection by remember { mutableStateOf(false) }

    val nearbyOtherReceivers = remember(receivers, pairedDevices) {
        if (pairedDevices.isEmpty()) {
            receivers
        } else {
            receivers.filterNot { candidate ->
                pairedDevices.any { paired -> matchesPairedDevice(candidate, paired) }
            }
        }
    }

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
                    text = "AirPlay Receivers",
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
                            contentDescription = "Rescan AirPlay receivers",
                            tint = AtvColors.Blue,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            if (pairedDevices.isNotEmpty()) {
                SectionLabel("PAIRED APPLE TVS")
                Spacer(Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(AtvColors.SurfaceElevated)
                        .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp)),
                ) {
                    pairedDevices.forEachIndexed { index, paired ->
                        val matchedDiscovered = receivers.firstOrNull { matchesPairedDevice(it, paired) }
                        val isSelected = !isDemoMode && (
                            pairedDeviceId == paired.id ||
                                selectedTargetId == paired.id ||
                                (matchedDiscovered != null && selectedTargetId == matchedDiscovered.id)
                            )
                        val isRowConnected = isSelected && isConnected
                        PairedAirPlayRow(
                            device = paired,
                            matchedDiscovered = matchedDiscovered,
                            isSelected = isSelected,
                            isConnected = isRowConnected,
                            onClick = { onSelectPairedDevice(paired) },
                        )
                        if (index < pairedDevices.lastIndex) {
                            HorizontalDivider(
                                color = AtvColors.Hairline.copy(alpha = 0.65f),
                                modifier = Modifier.padding(start = 62.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SectionLabel("NEARBY AIRPLAY RECEIVERS")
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
                    discoveryError != null && nearbyOtherReceivers.isEmpty() -> {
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

                    nearbyOtherReceivers.isEmpty() -> {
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
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = when {
                                        pairedDevices.isNotEmpty() && isScanning ->
                                            "Searching for other receivers…"
                                        pairedDevices.isNotEmpty() ->
                                            "No other AirPlay receivers found"
                                        isScanning ->
                                            "Searching your Wi-Fi network…"
                                        else ->
                                            "No AirPlay receivers found"
                                    },
                                    color = AtvColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = if (pairedDevices.isNotEmpty()) {
                                        "Your paired Apple TV is ready to select above."
                                    } else {
                                        "Make sure your Apple TV is awake and on the same Wi-Fi network."
                                    },
                                    color = AtvColors.TextSecondary,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }

                    else -> {
                        if (discoveryError != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Wifi,
                                    contentDescription = null,
                                    tint = AtvColors.Amber,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = discoveryError,
                                    color = AtvColors.Amber,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            HorizontalDivider(
                                color = AtvColors.Hairline.copy(alpha = 0.65f),
                            )
                        }

                        nearbyOtherReceivers.forEachIndexed { index, device ->
                            val isSelected = !isDemoMode && selectedTargetId == device.id
                            val isRowConnected = isSelected && isConnected
                            AirPlayReceiverRow(
                                device = device,
                                isSelected = isSelected,
                                isConnected = isRowConnected,
                                onClick = { onSelectReceiver(device) },
                            )
                            if (index < nearbyOtherReceivers.lastIndex) {
                                HorizontalDivider(
                                    color = AtvColors.Hairline.copy(alpha = 0.65f),
                                    modifier = Modifier.padding(start = 62.dp),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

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
                    title = "Connect Manually",
                    subtitle = "Enter AirPlay IP address and port",
                    trailingIcon = if (showManualSection) {
                        Icons.Rounded.ExpandLess
                    } else {
                        Icons.Rounded.ExpandMore
                    },
                    onClick = { showManualSection = !showManualSection },
                )

                AnimatedVisibility(visible = showManualSection) {
                    ManualAirPlayConnectForm(
                        onConnect = onManualConnect,
                    )
                }

                HorizontalDivider(
                    color = AtvColors.Hairline.copy(alpha = 0.65f),
                    modifier = Modifier.padding(start = 62.dp),
                )

                ActionRow(
                    icon = Icons.Rounded.PlayCircleOutline,
                    iconTint = AtvColors.Cyan,
                    title = if (isDemoMode) "Demo AirPlay Active" else "Try Demo AirPlay",
                    subtitle = "Simulate video, audio, and photo casting",
                    titleColor = AtvColors.Cyan,
                    trailingCheck = isDemoMode,
                    onClick = onTryDemo,
                )

                if (isConnected) {
                    HorizontalDivider(
                        color = AtvColors.Hairline.copy(alpha = 0.65f),
                        modifier = Modifier.padding(start = 62.dp),
                    )

                    ActionRow(
                        icon = Icons.Rounded.LinkOff,
                        iconTint = AtvColors.Red,
                        title = "Disconnect",
                        subtitle = "End the active AirPlay session",
                        titleColor = AtvColors.Red,
                        onClick = onDisconnect,
                    )
                }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AirPlayReceiverRow(
    device: DiscoveredAirPlayDevice,
    isSelected: Boolean,
    isConnected: Boolean,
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
                .background(
                    when {
                        isConnected -> AtvColors.Green.copy(alpha = 0.18f)
                        isSelected -> AtvColors.Blue.copy(alpha = 0.18f)
                        else -> AtvColors.ButtonFill
                    },
                ),
        ) {
            Icon(
                imageVector = Icons.Rounded.Airplay,
                contentDescription = null,
                tint = when {
                    isConnected -> AtvColors.Green
                    isSelected -> AtvColors.Blue
                    else -> AtvColors.TextPrimary
                },
                modifier = Modifier.size(19.dp),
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
            if (device.supportsVideo || device.supportsPhoto || device.pinRequired) {
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (device.supportsVideo) {
                        CapabilityBadge(label = "Video", accent = AtvColors.Blue)
                    }
                    if (device.supportsPhoto) {
                        CapabilityBadge(label = "Photo", accent = AtvColors.Cyan)
                    }
                    if (device.pinRequired) {
                        CapabilityBadge(
                            label = "PIN",
                            accent = AtvColors.Amber,
                            leadingIcon = Icons.Rounded.Lock,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.width(8.dp))

        if (isSelected) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = if (isConnected) "Connected" else "Selected",
                tint = if (isConnected) AtvColors.Green else AtvColors.Blue,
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

@Composable
private fun CapabilityBadge(
    label: String,
    accent: Color,
    leadingIcon: ImageVector? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(accent.copy(alpha = 0.14f))
            .border(0.5.dp, accent.copy(alpha = 0.32f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(10.dp),
            )
        }
        Text(
            text = label,
            color = accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun ManualAirPlayConnectForm(
    onConnect: (host: String, port: Int, name: String?) -> Unit,
) {
    var host by remember { mutableStateOf("") }
    var portText by remember { mutableStateOf("7000") }
    var name by remember { mutableStateOf("") }
    var hostError by remember { mutableStateOf<String?>(null) }
    var portError by remember { mutableStateOf<String?>(null) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = AtvColors.Blue,
        unfocusedBorderColor = AtvColors.Hairline,
        errorBorderColor = AtvColors.Red,
        focusedTextColor = AtvColors.TextPrimary,
        unfocusedTextColor = AtvColors.TextPrimary,
        focusedLabelColor = AtvColors.Blue,
        unfocusedLabelColor = AtvColors.TextSecondary,
        cursorColor = AtvColors.Blue,
        focusedContainerColor = AtvColors.Surface,
        unfocusedContainerColor = AtvColors.Surface,
    )

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
    ) {
        HorizontalDivider(
            color = AtvColors.Hairline.copy(alpha = 0.55f),
            modifier = Modifier.padding(bottom = 2.dp),
        )

        OutlinedTextField(
            value = host,
            onValueChange = {
                host = it
                hostError = null
            },
            label = { Text("IP Address or Host") },
            placeholder = { Text("192.168.1.50", color = AtvColors.TextTertiary) },
            singleLine = true,
            isError = hostError != null,
            supportingText = hostError?.let { msg -> { Text(msg, color = AtvColors.Red) } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            colors = fieldColors,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = portText,
            onValueChange = { value ->
                if (value.all { it.isDigit() } && value.length <= 5) {
                    portText = value
                    portError = null
                }
            },
            label = { Text("AirPlay Port") },
            placeholder = { Text("7000", color = AtvColors.TextTertiary) },
            singleLine = true,
            isError = portError != null,
            supportingText = portError?.let { msg -> { Text(msg, color = AtvColors.Red) } },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Next,
            ),
            colors = fieldColors,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Display Name (optional)") },
            placeholder = { Text("Living Room TV", color = AtvColors.TextTertiary) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            colors = fieldColors,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        Button(
            onClick = {
                val trimmedHost = host.trim()
                val port = portText.trim().toIntOrNull()
                var valid = true
                if (trimmedHost.isEmpty() || trimmedHost.any { it.isWhitespace() }) {
                    hostError = "Enter a valid IP address or hostname"
                    valid = false
                }
                if (port == null || port !in 1..65535) {
                    portError = "Enter a port between 1 and 65535"
                    valid = false
                }
                if (valid && port != null) {
                    onConnect(trimmedHost, port, name.trim().ifEmpty { null })
                }
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = AtvColors.Blue,
                contentColor = Color.White,
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
        ) {
            Text(
                text = "Connect",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    titleColor: Color = AtvColors.TextPrimary,
    trailingCheck: Boolean = false,
    trailingIcon: ImageVector = Icons.Rounded.ChevronRight,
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
                color = titleColor,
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
                imageVector = trailingIcon,
                contentDescription = null,
                tint = AtvColors.TextTertiary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PairedAirPlayRow(
    device: PairedAppleTv,
    matchedDiscovered: DiscoveredAirPlayDevice?,
    isSelected: Boolean,
    isConnected: Boolean,
    onClick: () -> Unit,
) {
    val displayPort = matchedDiscovered?.port ?: device.airplayPort ?: 7000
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
                .background(
                    when {
                        isConnected -> AtvColors.Green.copy(alpha = 0.18f)
                        isSelected -> AtvColors.Blue.copy(alpha = 0.18f)
                        else -> AtvColors.ButtonFill
                    },
                ),
        ) {
            Icon(
                imageVector = Icons.Rounded.Tv,
                contentDescription = null,
                tint = when {
                    isConnected -> AtvColors.Green
                    isSelected -> AtvColors.Blue
                    else -> AtvColors.TextPrimary
                },
                modifier = Modifier.size(19.dp),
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
                text = "${AppleTvModelNames.friendlyName(device.model)} · ${device.host}:$displayPort",
                color = AtvColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                CapabilityBadge(
                    label = if (device.airplayCredentials != null) "AirPlay Paired" else "Paired TV",
                    accent = if (device.airplayCredentials != null) AtvColors.Green else AtvColors.Blue,
                )
                if (matchedDiscovered?.supportsVideo == true) {
                    CapabilityBadge(label = "Video", accent = AtvColors.Blue)
                }
                if (matchedDiscovered?.supportsPhoto == true) {
                    CapabilityBadge(label = "Photo", accent = AtvColors.Cyan)
                }
            }
        }

        Spacer(Modifier.width(8.dp))

        if (isSelected) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = if (isConnected) "Connected" else "Selected",
                tint = if (isConnected) AtvColors.Green else AtvColors.Blue,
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

private fun matchesPairedDevice(
    receiver: DiscoveredAirPlayDevice,
    paired: PairedAppleTv,
): Boolean {
    val receiverId = normalizePickerId(receiver.deviceId) ?: normalizePickerId(receiver.id)
    val pairedId = normalizePickerId(paired.id)
    val pairedAtvId = normalizePickerId(paired.credentials.atvId)
    if (receiverId != null && (receiverId == pairedId || receiverId == pairedAtvId)) {
        return true
    }
    return receiver.host.equals(paired.host, ignoreCase = true)
}

private fun normalizePickerId(raw: String?): String? {
    val cleaned = raw?.lowercase(Locale.ROOT)?.filter { it.isLetterOrDigit() }.orEmpty()
    return cleaned.takeIf { it.length >= 6 }
}
