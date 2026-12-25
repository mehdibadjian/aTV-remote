package com.atvremote.app.ui.findremote

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.core.findremote.ble.DetectedBleCandidate
import com.atvremote.core.findremote.ble.RemoteConfidence

/**
 * Dark OLED modal bottom sheet displaying ranked Apple BLE candidates so the user can inspect
 * signal strength and pin/unpin their specific Siri Remote.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BleCandidatePickerSheet(
    candidates: List<DetectedBleCandidate>,
    pinnedAddress: String?,
    pinnedName: String?,
    useDemoMode: Boolean,
    hasActiveAppleTv: Boolean,
    onPinCandidate: (DetectedBleCandidate) -> Unit,
    onUnpin: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val pinnedCandidateInList = !pinnedAddress.isNullOrBlank() &&
        candidates.any { it.isPinned || it.address.equals(pinnedAddress, ignoreCase = true) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AtvColors.SurfaceElevated,
        contentColor = AtvColors.TextPrimary,
        scrimColor = Color.Black.copy(alpha = 0.68f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 5.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.24f)),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Nearby Apple Devices",
                        color = AtvColors.TextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.3).sp,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (hasActiveAppleTv) {
                            "Pinning saves to your active Apple TV."
                        } else {
                            "Pin a signal to lock radar for this session."
                        },
                        color = AtvColors.TextSecondary,
                        fontSize = 13.sp,
                    )
                }

                if (useDemoMode) {
                    Surface(
                        color = AtvColors.Cyan.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(0.5.dp, AtvColors.Cyan.copy(alpha = 0.4f)),
                    ) {
                        Text(
                            text = "DEMO",
                            color = AtvColors.Cyan,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (!pinnedAddress.isNullOrBlank() && !pinnedCandidateInList) {
                PinnedOfflineRow(
                    address = pinnedAddress,
                    name = pinnedName,
                    onUnpin = onUnpin,
                )
                Spacer(modifier = Modifier.height(10.dp))
            }

            if (candidates.isEmpty()) {
                EmptyCandidatesState()
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                ) {
                    items(
                        items = candidates,
                        key = { it.address.lowercase() },
                    ) { candidate ->
                        CandidateRow(
                            candidate = candidate,
                            isPinned = candidate.isPinned ||
                                (!pinnedAddress.isNullOrBlank() &&
                                    candidate.address.equals(pinnedAddress, ignoreCase = true)),
                            onPin = { onPinCandidate(candidate) },
                            onUnpin = onUnpin,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(thickness = 0.5.dp, color = AtvColors.Hairline)
            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = "Android locates Siri Remote via Bluetooth LE signal strength. Apple's proprietary UWB Find My precision direction is unavailable on Android.",
                color = AtvColors.TextSecondary.copy(alpha = 0.78f),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
            )
        }
    }
}

@Composable
private fun PinnedOfflineRow(
    address: String,
    name: String?,
    onUnpin: () -> Unit,
) {
    Surface(
        color = AtvColors.Green.copy(alpha = 0.10f),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(0.75.dp, AtvColors.Green.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(AtvColors.Green.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PushPin,
                    contentDescription = null,
                    tint = AtvColors.Green,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name?.takeIf { it.isNotBlank() } ?: "Pinned Siri Remote",
                    color = AtvColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Out of range · $address",
                    color = AtvColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onUnpin) {
                Text(
                    text = "Unpin",
                    color = AtvColors.Red,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun CandidateRow(
    candidate: DetectedBleCandidate,
    isPinned: Boolean,
    onPin: () -> Unit,
    onUnpin: () -> Unit,
) {
    val badgeColor = when {
        isPinned -> AtvColors.Green
        candidate.confidence == RemoteConfidence.High -> AtvColors.Cyan
        candidate.confidence == RemoteConfidence.Medium -> AtvColors.Blue
        else -> AtvColors.TextSecondary
    }
    val badgeLabel = when {
        isPinned -> "Pinned"
        candidate.confidence == RemoteConfidence.High -> "High"
        candidate.confidence == RemoteConfidence.Medium -> "Medium"
        else -> "Low"
    }

    Surface(
        color = AtvColors.Surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(
            width = if (isPinned) 1.dp else 0.5.dp,
            color = if (isPinned) AtvColors.Green.copy(alpha = 0.50f) else AtvColors.Hairline,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(badgeColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SettingsRemote,
                        contentDescription = null,
                        tint = badgeColor,
                        modifier = Modifier.size(20.dp),
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = candidate.displayName,
                            color = AtvColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Surface(
                            color = badgeColor.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(50),
                        ) {
                            Text(
                                text = badgeLabel,
                                color = badgeColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(3.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = candidate.address,
                            color = AtvColors.TextSecondary,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                        )
                        if (!candidate.applePayloadType.isNullOrBlank()) {
                            Text(
                                text = "• ${candidate.applePayloadType}",
                                color = AtvColors.TextSecondary.copy(alpha = 0.85f),
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SignalBars(rssi = candidate.rssi, activeColor = badgeColor)
                    Text(
                        text = "${candidate.rssi} dBm",
                        color = AtvColors.TextSecondary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }

                if (isPinned) {
                    Surface(
                        onClick = onUnpin,
                        color = AtvColors.Red.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(0.5.dp, AtvColors.Red.copy(alpha = 0.35f)),
                    ) {
                        Text(
                            text = "Unpin",
                            color = AtvColors.Red,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                } else {
                    Surface(
                        onClick = onPin,
                        color = AtvColors.ButtonFill,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.14f)),
                    ) {
                        Text(
                            text = "Pin as My Remote",
                            color = AtvColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SignalBars(
    rssi: Int,
    activeColor: Color,
) {
    val activeBars = when {
        rssi >= -50 -> 4
        rssi >= -65 -> 3
        rssi >= -78 -> 2
        rssi >= -92 -> 1
        else -> 0
    }
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (bar in 1..4) {
            Box(
                modifier = Modifier
                    .width(3.5.dp)
                    .height((4 + bar * 2.5f).dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(
                        if (bar <= activeBars) activeColor else Color.White.copy(alpha = 0.16f),
                    ),
            )
        }
    }
}

@Composable
private fun EmptyCandidatesState() {
    Surface(
        color = AtvColors.Surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(0.5.dp, AtvColors.Hairline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.BluetoothSearching,
                contentDescription = null,
                tint = AtvColors.TextSecondary,
                modifier = Modifier.size(30.dp),
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Listening for Apple BLE signals…",
                color = AtvColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Press a button on your Siri Remote to wake its Bluetooth beacon, or try Demo Radar.",
                color = AtvColors.TextSecondary,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
            )
        }
    }
}
