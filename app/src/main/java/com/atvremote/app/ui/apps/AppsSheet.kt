package com.atvremote.app.ui.apps

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.core.protocol.companion.LaunchableApp
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsSheet(
    apps: List<LaunchableApp>,
    isLoading: Boolean,
    errorMessage: String?,
    onLaunchApp: (LaunchableApp) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }

    val filtered = remember(apps, query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) apps
        else apps.filter {
            it.name.contains(trimmed, ignoreCase = true) ||
                it.bundleId.contains(trimmed, ignoreCase = true)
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
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Apps",
                    color = AtvColors.TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh apps",
                        tint = AtvColors.Blue,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close apps",
                        tint = AtvColors.TextSecondary,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search apps", color = AtvColors.TextSecondary) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = AtvColors.TextSecondary,
                    )
                },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear search",
                                tint = AtvColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else null,
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AtvColors.Blue.copy(alpha = 0.7f),
                    unfocusedBorderColor = Color.White.copy(alpha = 0.08f),
                    focusedTextColor = AtvColors.TextPrimary,
                    unfocusedTextColor = AtvColors.TextPrimary,
                    focusedContainerColor = AtvColors.SurfaceElevated,
                    unfocusedContainerColor = AtvColors.SurfaceElevated,
                    cursorColor = AtvColors.Blue,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(14.dp))

            when {
                isLoading -> {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                    ) {
                        CircularProgressIndicator(color = AtvColors.Blue, strokeWidth = 2.5.dp)
                    }
                }
                errorMessage != null -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp),
                    ) {
                        Text(
                            text = errorMessage,
                            color = AtvColors.TextSecondary,
                            fontSize = 14.sp,
                        )
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = onRefresh) {
                            Text("Retry", color = AtvColors.Blue, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                filtered.isEmpty() -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Apps,
                            contentDescription = null,
                            tint = AtvColors.TextTertiary,
                            modifier = Modifier.size(34.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = if (query.isBlank()) "No launchable apps reported" else "No matching apps",
                            color = AtvColors.TextSecondary,
                            fontSize = 14.sp,
                        )
                    }
                }
                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp),
                    ) {
                        items(filtered, key = { it.bundleId }) { app ->
                            AppTile(app = app, onClick = { onLaunchApp(app) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppTile(
    app: LaunchableApp,
    onClick: () -> Unit,
) {
    val badgeColors = remember(app.bundleId) { badgePaletteFor(app.name, app.bundleId) }
    val monogram = remember(app.name) {
        val parts = app.name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            app.name.length >= 2 -> app.name.take(2).uppercase()
            else -> app.name.ifEmpty { "?" }.uppercase()
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(AtvColors.SurfaceElevated)
            .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(Brush.linearGradient(badgeColors)),
        ) {
            Text(
                text = monogram,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = app.name,
            color = AtvColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun badgePaletteFor(name: String, bundleId: String): List<Color> {
    val lower = "$name $bundleId".lowercase()
    return when {
        "netflix" in lower -> listOf(Color(0xFFE50914), Color(0xFF99060D))
        "youtube" in lower -> listOf(Color(0xFFFF3B30), Color(0xFFB31217))
        "disney" in lower -> listOf(Color(0xFF1A56DB), Color(0xFF0A2E7A))
        "spotify" in lower -> listOf(Color(0xFF1DB954), Color(0xFF0F7A35))
        "plex" in lower -> listOf(Color(0xFFE5A00D), Color(0xFF996700))
        "photos" in lower -> listOf(Color(0xFF64D2FF), Color(0xFF0A84FF))
        "settings" in lower -> listOf(Color(0xFF636366), Color(0xFF3A3A3C))
        "apple.tv" in lower || name.equals("TV", ignoreCase = true) -> {
            listOf(Color(0xFF2C2C2E), Color(0xFF0F0F11))
        }
        else -> {
            val palettes = listOf(
                listOf(Color(0xFF0A84FF), Color(0xFF0055B3)),
                listOf(Color(0xFF5E5CE6), Color(0xFF3634A3)),
                listOf(Color(0xFF30D158), Color(0xFF1A8234)),
                listOf(Color(0xFFFF9F0A), Color(0xFFB36800)),
                listOf(Color(0xFFBF5AF2), Color(0xFF7B2EA6)),
                listOf(Color(0xFF64D2FF), Color(0xFF1B7FA3)),
            )
            palettes[abs(bundleId.hashCode()) % palettes.size]
        }
    }
}
