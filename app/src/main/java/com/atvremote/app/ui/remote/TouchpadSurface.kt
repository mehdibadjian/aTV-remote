package com.atvremote.app.ui.remote

import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.core.protocol.companion.TouchPhase
import kotlin.math.abs
import kotlin.math.hypot

private enum class DragDirection { None, Up, Down, Left, Right }

@Composable
fun TouchpadSurface(
    enabled: Boolean,
    onTouch: (x: Float, y: Float, phase: TouchPhase) -> Unit,
    onSwipe: (startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) -> Unit,
    onSelect: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val viewConfig = LocalViewConfiguration.current
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnTouch by rememberUpdatedState(onTouch)
    val currentOnSwipe by rememberUpdatedState(onSwipe)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentOnLongPress by rememberUpdatedState(onLongPress)

    var pointerPos by remember { mutableStateOf(Offset.Zero) }
    var isTouching by remember { mutableStateOf(false) }
    var activeDirection by remember { mutableStateOf(DragDirection.None) }

    val haloAlpha by animateFloatAsState(
        targetValue = if (isTouching && enabled) 1f else 0f,
        animationSpec = if (isTouching) {
            tween(durationMillis = 80)
        } else {
            tween(durationMillis = 260)
        },
        label = "touchHaloAlpha",
    )

    val padShape = RoundedCornerShape(28.dp)

    Box(
        modifier = modifier
            .clip(padShape)
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF222225),
                        AtvColors.Surface,
                        Color(0xFF171719),
                    ),
                ),
                shape = padShape,
            )
            .border(
                width = 1.dp,
                color = if (isTouching && enabled) {
                    Color.White.copy(alpha = 0.16f)
                } else {
                    AtvColors.TouchpadBorder
                },
                shape = padShape,
            )
            .semantics { contentDescription = "Apple TV Touchpad" }
            .pointerInput(Unit) {
                val touchSlop = viewConfig.touchSlop
                val longPressTimeoutMs = viewConfig.longPressTimeoutMillis.coerceAtLeast(450L)

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) return@awaitEachGesture

                    val padWidth = size.width.toFloat().coerceAtLeast(1f)
                    val padHeight = size.height.toFloat().coerceAtLeast(1f)

                    fun normX(px: Float): Float = ((px / padWidth) * 1000f).coerceIn(0f, 1000f)
                    fun normY(py: Float): Float = ((py / padHeight) * 1000f).coerceIn(0f, 1000f)

                    val downPos = down.position
                    val downTime = SystemClock.uptimeMillis()
                    var lastPos = downPos
                    var lastMoveSentTime = downTime
                    var movedEventCount = 0
                    var dragged = false
                    var longPressed = false
                    var cancelled = false

                    pointerPos = downPos
                    isTouching = true
                    activeDirection = DragDirection.None

                    currentOnTouch(normX(downPos.x), normY(downPos.y), TouchPhase.Began)

                    while (true) {
                        val elapsed = SystemClock.uptimeMillis() - downTime
                        val remainingForLongPress = longPressTimeoutMs - elapsed

                        val event = if (!dragged && !longPressed && remainingForLongPress > 0L) {
                            withTimeoutOrNull(remainingForLongPress) {
                                awaitPointerEvent(PointerEventPass.Main)
                            }
                        } else {
                            awaitPointerEvent(PointerEventPass.Main)
                        }

                        if (event == null) {
                            // Long press timeout elapsed while stationary within touch slop.
                            longPressed = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            currentOnTouch(normX(lastPos.x), normY(lastPos.y), TouchPhase.Cancelled)
                            currentOnLongPress()
                            continue
                        }

                        val change = event.changes.firstOrNull { it.id == down.id }
                            ?: event.changes.firstOrNull()
                        if (change == null) {
                            cancelled = true
                            break
                        }

                        val pos = change.position
                        lastPos = pos
                        pointerPos = pos

                        if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                            change.consume()
                            break
                        }

                        val dx = pos.x - downPos.x
                        val dy = pos.y - downPos.y
                        val dist = hypot(dx, dy)

                        if (!dragged && !longPressed && dist > touchSlop) {
                            dragged = true
                        }

                        if (dragged) {
                            change.consume()
                            activeDirection = if (abs(dx) > abs(dy)) {
                                if (dx > 0f) DragDirection.Right else DragDirection.Left
                            } else {
                                if (dy > 0f) DragDirection.Down else DragDirection.Up
                            }

                            val now = SystemClock.uptimeMillis()
                            if (now - lastMoveSentTime >= TOUCH_THROTTLE_MS) {
                                lastMoveSentTime = now
                                movedEventCount++
                                currentOnTouch(normX(pos.x), normY(pos.y), TouchPhase.Moved)
                            }
                        }
                    }

                    val totalElapsed = (SystemClock.uptimeMillis() - downTime).coerceAtLeast(1L)
                    isTouching = false
                    activeDirection = DragDirection.None

                    if (longPressed) {
                        return@awaitEachGesture
                    }

                    if (cancelled) {
                        currentOnTouch(normX(lastPos.x), normY(lastPos.y), TouchPhase.Cancelled)
                        return@awaitEachGesture
                    }

                    if (!dragged) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentOnTouch(normX(lastPos.x), normY(lastPos.y), TouchPhase.Ended)
                        currentOnSelect()
                    } else {
                        val dx = lastPos.x - downPos.x
                        val dy = lastPos.y - downPos.y
                        val distance = hypot(dx, dy)
                        val velocityPxPerMs = distance / totalElapsed.toFloat()

                        if (movedEventCount == 0 && distance > touchSlop * 2f && velocityPxPerMs >= FAST_FLICK_VELOCITY_PX_PER_MS) {
                            // Ultra-fast single-frame flick fallback: cancel raw touch and dispatch swipe.
                            currentOnTouch(normX(lastPos.x), normY(lastPos.y), TouchPhase.Cancelled)
                            currentOnSwipe(
                                normX(downPos.x),
                                normY(downPos.y),
                                normX(lastPos.x),
                                normY(lastPos.y),
                                totalElapsed.coerceIn(120L, 260L),
                            )
                        } else {
                            currentOnTouch(normX(lastPos.x), normY(lastPos.y), TouchPhase.Ended)
                        }
                    }
                }
            },
    ) {
        // Subtle radial glow halo tracking the pointer
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (haloAlpha > 0.01f) {
                val center = pointerPos
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.22f * haloAlpha),
                            AtvColors.Blue.copy(alpha = 0.09f * haloAlpha),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = 120.dp.toPx(),
                    ),
                    radius = 120.dp.toPx(),
                    center = center,
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.26f * haloAlpha),
                    radius = 22.dp.toPx(),
                    center = center,
                    style = Stroke(width = 1.25.dp.toPx()),
                )
            }

            // Ultra-subtle tactile surface corner specular line
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = if (enabled) 0.07f else 0.03f),
                        Color.Transparent,
                    ),
                    startY = 0f,
                    endY = size.height * 0.25f,
                ),
            )
        }

        // Faint directional chevrons that subtly brighten in the swipe direction
        DirectionalHint(
            direction = DragDirection.Up,
            active = activeDirection == DragDirection.Up,
            enabled = enabled,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp),
        )
        DirectionalHint(
            direction = DragDirection.Down,
            active = activeDirection == DragDirection.Down,
            enabled = enabled,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp),
        )
        DirectionalHint(
            direction = DragDirection.Left,
            active = activeDirection == DragDirection.Left,
            enabled = enabled,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 12.dp),
        )
        DirectionalHint(
            direction = DragDirection.Right,
            active = activeDirection == DragDirection.Right,
            enabled = enabled,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp),
        )

        if (!enabled) {
            Text(
                text = "Swipe & tap once connected",
                color = AtvColors.TextTertiary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

@Composable
private fun DirectionalHint(
    direction: DragDirection,
    active: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val alpha by animateFloatAsState(
        targetValue = when {
            !enabled -> 0.14f
            active -> 0.85f
            else -> 0.26f
        },
        animationSpec = tween(durationMillis = 120),
        label = "chevronAlpha",
    )
    val icon = when (direction) {
        DragDirection.Up -> Icons.Rounded.KeyboardArrowUp
        DragDirection.Down -> Icons.Rounded.KeyboardArrowDown
        DragDirection.Left -> Icons.Rounded.KeyboardArrowLeft
        DragDirection.Right -> Icons.Rounded.KeyboardArrowRight
        DragDirection.None -> Icons.Rounded.KeyboardArrowUp
    }
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (active) Color.White.copy(alpha = alpha) else AtvColors.TextSecondary.copy(alpha = alpha),
        modifier = modifier.size(20.dp),
    )
}

private const val TOUCH_THROTTLE_MS = 16L
private const val FAST_FLICK_VELOCITY_PX_PER_MS = 0.65f
