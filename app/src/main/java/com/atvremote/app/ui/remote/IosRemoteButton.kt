package com.atvremote.app.ui.remote

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.atvremote.app.ui.theme.AtvColors

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun IosRemoteButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 60.dp,
    enabled: Boolean = true,
    containerColor: Color = AtvColors.ButtonFill,
    pressedColor: Color = AtvColors.ButtonPressed,
    borderColor: Color = Color.White.copy(alpha = 0.08f),
    glowColor: Color = Color.White,
    onDoubleClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.92f else 1f,
        animationSpec = spring(
            dampingRatio = 0.62f,
            stiffness = Spring.StiffnessHigh,
        ),
        label = "iosButtonScale",
    )

    val animatedBg by animateColorAsState(
        targetValue = if (isPressed && enabled) pressedColor else containerColor,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "iosButtonBg",
    )

    val glowAlpha by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.16f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "iosButtonGlow",
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .alpha(if (enabled) 1f else 0.42f)
            .semantics { this.contentDescription = contentDescription }
            .clip(CircleShape)
            .background(animatedBg, CircleShape)
            .drawBehind {
                if (glowAlpha > 0.005f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                glowColor.copy(alpha = glowAlpha),
                                Color.Transparent,
                            ),
                        ),
                    )
                }
            }
            .border(
                border = BorderStroke(
                    width = 0.75.dp,
                    color = if (isPressed && enabled) {
                        Color.White.copy(alpha = 0.22f)
                    } else {
                        borderColor
                    },
                ),
                shape = CircleShape,
            )
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
                onDoubleClick = onDoubleClick?.let { callback ->
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        callback()
                    }
                },
                onLongClick = onLongClick?.let { callback ->
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        callback()
                    }
                },
            ),
        content = content,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun IosRemotePillButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 36.dp,
    enabled: Boolean = true,
    containerColor: Color = AtvColors.SurfaceElevated,
    pressedColor: Color = AtvColors.ButtonPressed,
    borderColor: Color = Color.White.copy(alpha = 0.1f),
    shape: Shape = RoundedCornerShape(50),
    contentPaddingHorizontal: Dp = 14.dp,
    contentDescription: String? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.94f else 1f,
        animationSpec = spring(
            dampingRatio = 0.65f,
            stiffness = Spring.StiffnessHigh,
        ),
        label = "iosPillScale",
    )

    val animatedBg by animateColorAsState(
        targetValue = if (isPressed && enabled) pressedColor else containerColor,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "iosPillBg",
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .height(height)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .alpha(if (enabled) 1f else 0.45f)
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    Modifier
                }
            )
            .clip(shape)
            .background(animatedBg, shape)
            .border(
                width = 0.75.dp,
                color = if (isPressed && enabled) Color.White.copy(alpha = 0.2f) else borderColor,
                shape = shape,
            )
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
                onLongClick = onLongClick?.let { callback ->
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        callback()
                    }
                },
            )
            .padding(horizontal = contentPaddingHorizontal),
        content = content,
    )
}
