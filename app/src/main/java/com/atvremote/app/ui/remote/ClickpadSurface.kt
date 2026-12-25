package com.atvremote.app.ui.remote

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.core.protocol.companion.HidCommand
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Sculpted Siri Remote (2nd/3rd gen) circular graphite clickpad with
 * directional D-pad wedge feedback and elevated center Select button.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ClickpadSurface(
    enabled: Boolean,
    onDirection: (HidCommand) -> Unit,
    onSelect: () -> Unit,
    onSelectLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnDirection by rememberUpdatedState(onDirection)

    var pressedDirection by remember { mutableStateOf<HidCommand?>(null) }
    val centerInteraction = remember { MutableInteractionSource() }
    val centerPressed by centerInteraction.collectIsPressedAsState()

    val ringScale by animateFloatAsState(
        targetValue = if (pressedDirection != null && enabled) 0.985f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessHigh, dampingRatio = 0.72f),
        label = "clickpadRingScale",
    )

    val centerScale by animateFloatAsState(
        targetValue = if (centerPressed && enabled) 0.93f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessHigh, dampingRatio = 0.62f),
        label = "clickpadCenterScale",
    )

    val centerColor by animateColorAsState(
        targetValue = if (centerPressed && enabled) Color(0xFF3A3A3E) else AtvColors.ClickpadInner,
        animationSpec = tween(durationMillis = 100),
        label = "clickpadCenterColor",
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .aspectRatio(1f)
            .alpha(if (enabled) 1f else 0.45f),
    ) {
        // Outer sculpted graphite clickpad ring
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = ringScale
                    scaleY = ringScale
                }
                .clip(CircleShape)
                .semantics { contentDescription = "Apple TV Clickpad Ring" }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = { offset ->
                            if (!currentEnabled) return@detectTapGestures
                            val radius = minOf(size.width, size.height) / 2f
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val dx = offset.x - center.x
                            val dy = offset.y - center.y
                            val dist = hypot(dx, dy)
                            if (dist < radius * 0.42f || dist > radius) {
                                return@detectTapGestures
                            }
                            val cmd = angleToDirection(dx, dy)
                            pressedDirection = cmd
                            try {
                                tryAwaitRelease()
                            } finally {
                                pressedDirection = null
                            }
                        },
                        onTap = { offset ->
                            if (!currentEnabled) return@detectTapGestures
                            val radius = minOf(size.width, size.height) / 2f
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val dx = offset.x - center.x
                            val dy = offset.y - center.y
                            val dist = hypot(dx, dy)
                            if (dist >= radius * 0.42f && dist <= radius) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnDirection(angleToDirection(dx, dy))
                            }
                        },
                    )
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = size.minDimension / 2f
                val center = Offset(size.width / 2f, size.height / 2f)

                // Graphite ring base
                drawCircle(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF323236),
                            AtvColors.ClickpadOuterStart,
                            AtvColors.ClickpadOuterEnd,
                        ),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height),
                    ),
                    radius = r,
                    center = center,
                )

                // Highlight pressed quadrant wedge
                val startAngle = when (pressedDirection) {
                    HidCommand.Up -> 225f
                    HidCommand.Right -> -45f
                    HidCommand.Down -> 45f
                    HidCommand.Left -> 135f
                    else -> null
                }
                if (startAngle != null) {
                    drawArc(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.06f),
                                Color.White.copy(alpha = 0.18f),
                                Color.White.copy(alpha = 0.05f),
                            ),
                            center = center,
                            radius = r,
                        ),
                        startAngle = startAngle,
                        sweepAngle = 90f,
                        useCenter = true,
                    )
                }

                // Subtle outer chamfer bevel
                drawCircle(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.22f),
                            Color.White.copy(alpha = 0.05f),
                            Color.Black.copy(alpha = 0.4f),
                        ),
                    ),
                    radius = r - 1.dp.toPx(),
                    center = center,
                    style = Stroke(width = 1.5.dp.toPx()),
                )

                // Recessed seam separating ring from center Select button
                drawCircle(
                    color = Color.Black.copy(alpha = 0.65f),
                    radius = r * 0.46f,
                    center = center,
                    style = Stroke(width = 2.dp.toPx()),
                )
            }

            // Crisp N / S / E / W directional chevrons
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowUp,
                contentDescription = "Up",
                tint = if (pressedDirection == HidCommand.Up) Color.White else AtvColors.TextSecondary.copy(alpha = 0.72f),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .size(34.dp)
                    .graphicsLayer { translationY = 18.dp.toPx() },
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = "Down",
                tint = if (pressedDirection == HidCommand.Down) Color.White else AtvColors.TextSecondary.copy(alpha = 0.72f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .size(34.dp)
                    .graphicsLayer { translationY = -18.dp.toPx() },
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowLeft,
                contentDescription = "Left",
                tint = if (pressedDirection == HidCommand.Left) Color.White else AtvColors.TextSecondary.copy(alpha = 0.72f),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .size(34.dp)
                    .graphicsLayer { translationX = 18.dp.toPx() },
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowRight,
                contentDescription = "Right",
                tint = if (pressedDirection == HidCommand.Right) Color.White else AtvColors.TextSecondary.copy(alpha = 0.72f),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(34.dp)
                    .graphicsLayer { translationX = -18.dp.toPx() },
            )
        }

        // Elevated center Select circle
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize(0.43f)
                .graphicsLayer {
                    scaleX = centerScale
                    scaleY = centerScale
                }
                .semantics { contentDescription = "Select" }
                .clip(CircleShape)
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            centerColor.copy(alpha = 1f),
                            Color(0xFF1A1A1D),
                        ),
                    ),
                    shape = CircleShape,
                )
                .border(
                    width = 1.dp,
                    color = if (centerPressed && enabled) {
                        Color.White.copy(alpha = 0.28f)
                    } else {
                        Color.White.copy(alpha = 0.12f)
                    },
                    shape = CircleShape,
                )
                .combinedClickable(
                    enabled = enabled,
                    role = Role.Button,
                    interactionSource = centerInteraction,
                    indication = null,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect()
                    },
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSelectLongPress()
                    },
                ),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(
                        if (centerPressed && enabled) Color.White.copy(alpha = 0.65f)
                        else Color.White.copy(alpha = 0.16f)
                    ),
            )
        }
    }
}

private fun angleToDirection(dx: Float, dy: Float): HidCommand {
    val deg = atan2(dy.toDouble(), dx.toDouble()) * (180.0 / PI)
    return when {
        deg in -45.0..45.0 -> HidCommand.Right
        deg in 45.0..135.0 -> HidCommand.Down
        deg in -135.0..-45.0 -> HidCommand.Up
        else -> HidCommand.Left
    }
}
