package com.atvremote.app.ui.findremote

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.core.findremote.proximity.ProximityReading
import com.atvremote.core.findremote.proximity.ProximityZone
import kotlin.math.PI
import kotlin.math.sin

private val SlateRing = Color(0xFF48484A)
private val SlateCore = Color(0xFF8E8E93)
private val LuminousCyan = Color(0xFF64D2FF)
private val DeepCyanGlow = Color(0xFF0A84FF)
private val EmeraldGlow = Color(0xFF30D158)
private val MintCore = Color(0xFFD9FFEA)
private val DeepEmerald = Color(0xFF145C2E)

/**
 * Full-bleed iOS 17+ Find My Siri Remote inspired proximity radar rendered on a pure dark OLED
 * canvas with spring-animated luminous orb sizing, ambient glow, and continuous sonar rings.
 */
@Composable
fun ProximityRadarCanvas(
    reading: ProximityReading,
    modifier: Modifier = Modifier,
    isMuted: Boolean = false,
) {
    val zone = if (isMuted) ProximityZone.Searching else reading.zone
    val strength = if (isMuted) 0f else reading.normalizedStrength.coerceIn(0f, 1f)

    val targetPrimaryColor = when (zone) {
        ProximityZone.Searching -> SlateRing
        ProximityZone.Far -> AtvColors.Cyan
        ProximityZone.Near -> LuminousCyan
        ProximityZone.VeryClose -> EmeraldGlow
        ProximityZone.Here -> AtvColors.Green
    }
    val targetSecondaryColor = when (zone) {
        ProximityZone.Searching -> Color(0xFF2C2C2E)
        ProximityZone.Far -> DeepCyanGlow
        ProximityZone.Near -> AtvColors.Cyan
        ProximityZone.VeryClose -> DeepEmerald
        ProximityZone.Here -> EmeraldGlow
    }
    val targetCoreColor = when (zone) {
        ProximityZone.Searching -> SlateCore
        ProximityZone.Far -> Color(0xFFD8F3FF)
        ProximityZone.Near -> Color.White
        ProximityZone.VeryClose -> MintCore
        ProximityZone.Here -> Color.White
    }

    val targetOrbFraction = when (zone) {
        ProximityZone.Searching -> 0.14f
        ProximityZone.Far -> 0.20f + (strength * 0.12f)
        ProximityZone.Near -> 0.30f + (strength * 0.16f)
        ProximityZone.VeryClose -> 0.44f + (strength * 0.14f)
        ProximityZone.Here -> 0.56f + (strength * 0.12f)
    }
    val targetGlowIntensity = when (zone) {
        ProximityZone.Searching -> 0.20f
        ProximityZone.Far -> 0.44f
        ProximityZone.Near -> 0.68f
        ProximityZone.VeryClose -> 0.84f
        ProximityZone.Here -> 1.0f
    }
    val targetPulseSpeed = when (zone) {
        ProximityZone.Searching -> 0.26f
        ProximityZone.Far -> 0.38f
        ProximityZone.Near -> 0.56f
        ProximityZone.VeryClose -> 0.78f
        ProximityZone.Here -> 1.05f
    }

    val primaryColor by animateColorAsState(
        targetValue = targetPrimaryColor,
        animationSpec = tween(durationMillis = 480),
        label = "radar_primary_color",
    )
    val secondaryColor by animateColorAsState(
        targetValue = targetSecondaryColor,
        animationSpec = tween(durationMillis = 480),
        label = "radar_secondary_color",
    )
    val coreColor by animateColorAsState(
        targetValue = targetCoreColor,
        animationSpec = tween(durationMillis = 420),
        label = "radar_core_color",
    )
    val orbFraction by animateFloatAsState(
        targetValue = targetOrbFraction,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessLow,
        ),
        label = "radar_orb_fraction",
    )
    val glowIntensity by animateFloatAsState(
        targetValue = targetGlowIntensity,
        animationSpec = spring(
            dampingRatio = 0.8f,
            stiffness = Spring.StiffnessVeryLow,
        ),
        label = "radar_glow_intensity",
    )

    val latestPulseSpeed by rememberUpdatedState(targetPulseSpeed)
    var pulsePhase by remember { mutableFloatStateOf(0f) }

    // Continuous phase accumulator so pulse frequency speeds up smoothly without resetting rings.
    LaunchedEffect(Unit) {
        var lastFrameNanos = withFrameNanos { it }
        while (true) {
            val frameNanos = withFrameNanos { it }
            val dtSeconds = ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastFrameNanos = frameNanos
            pulsePhase = (pulsePhase + dtSeconds * latestPulseSpeed) % 1f
        }
    }

    val description = when (zone) {
        ProximityZone.Searching -> "Searching for Siri Remote"
        ProximityZone.Far -> "Siri Remote is far away"
        ProximityZone.Near -> "Siri Remote is near"
        ProximityZone.VeryClose -> "Siri Remote is very close"
        ProximityZone.Here -> "Siri Remote is right here"
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .semantics { contentDescription = description },
    ) {
        val center = Offset(x = size.width / 2f, y = size.height / 2f)
        val maxRadius = (size.minDimension / 2f).coerceAtLeast(1f)
        val breath = (sin(pulsePhase * 2f * PI.toFloat()) + 1f) * 0.5f

        // 1. Subtle static calibration guide circles for Find My instrument precision.
        val guideStroke = 1.dp.toPx()
        val guideAlpha = if (zone == ProximityZone.Here) 0.14f else 0.08f
        listOf(0.36f, 0.64f, 0.90f).forEach { fraction ->
            drawCircle(
                color = Color.White.copy(alpha = guideAlpha),
                radius = maxRadius * fraction,
                center = center,
                style = Stroke(width = guideStroke),
            )
        }

        // 2. Wide atmospheric OLED ambient bloom reacting to proximity zone.
        val ambientRadius = maxRadius * (0.85f + glowIntensity * 0.35f + breath * 0.04f)
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to primaryColor.copy(alpha = (0.36f * glowIntensity).coerceIn(0f, 0.55f)),
                    0.42f to secondaryColor.copy(alpha = (0.20f * glowIntensity).coerceIn(0f, 0.35f)),
                    0.78f to primaryColor.copy(alpha = (0.05f * glowIntensity).coerceIn(0f, 0.12f)),
                    1.0f to Color.Transparent,
                ),
                center = center,
                radius = ambientRadius,
            ),
            radius = ambientRadius,
            center = center,
        )

        // 3. Three staggered expanding sonar pulse rings.
        val ringCount = 3
        val minRingRadius = maxRadius * (orbFraction * 0.72f)
        val maxRingRadius = maxRadius * (if (zone == ProximityZone.Here) 1.10f else 0.96f)
        val ringBaseStroke = when (zone) {
            ProximityZone.Searching -> 1.4.dp.toPx()
            ProximityZone.Here -> 3.0.dp.toPx()
            else -> 2.0.dp.toPx()
        }

        for (i in 0 until ringCount) {
            val progress = (pulsePhase + i.toFloat() / ringCount) % 1f
            val easedProgress = 1f - (1f - progress) * (1f - progress)
            val ringRadius = minRingRadius + (maxRingRadius - minRingRadius) * easedProgress
            val fadeOut = (1f - progress) * (1f - progress)
            val ringAlpha = fadeOut * when (zone) {
                ProximityZone.Searching -> 0.34f
                ProximityZone.Far -> 0.42f
                ProximityZone.Near -> 0.52f
                ProximityZone.VeryClose -> 0.62f
                ProximityZone.Here -> 0.72f
            }

            drawCircle(
                color = primaryColor.copy(alpha = ringAlpha.coerceIn(0f, 1f)),
                radius = ringRadius,
                center = center,
                style = Stroke(width = ringBaseStroke * (1f - progress * 0.35f)),
            )
        }

        // 4. Centerpiece orb radius with gentle organic breathing.
        val breathScale = when (zone) {
            ProximityZone.Searching -> 0.92f + breath * 0.16f
            ProximityZone.Here -> 0.96f + breath * 0.08f
            else -> 0.95f + breath * 0.10f
        }
        val orbRadius = maxRadius * orbFraction * breathScale

        // Soft outer luminous halo hugging the orb.
        val haloRadius = orbRadius * (if (zone == ProximityZone.Here) 1.55f else 1.42f)
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to primaryColor.copy(alpha = 0.65f * glowIntensity),
                    0.5f to primaryColor.copy(alpha = 0.24f * glowIntensity),
                    1.0f to Color.Transparent,
                ),
                center = center,
                radius = haloRadius,
            ),
            radius = haloRadius,
            center = center,
        )

        if (zone == ProximityZone.Searching) {
            // Muted dark-slate breathing puck while searching for advertisements.
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to SlateCore.copy(alpha = 0.42f + breath * 0.14f),
                        0.55f to SlateRing.copy(alpha = 0.28f),
                        1.0f to Color.Transparent,
                    ),
                    center = center,
                    radius = orbRadius * 1.15f,
                ),
                radius = orbRadius * 1.15f,
                center = center,
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.22f + breath * 0.12f),
                radius = orbRadius * 0.56f,
                center = center,
                style = Stroke(width = 1.5.dp.toPx()),
            )
            drawCircle(
                color = SlateCore.copy(alpha = 0.70f + breath * 0.22f),
                radius = orbRadius * 0.18f,
                center = center,
            )
        } else {
            // Luminous main orb body with subtle upper-left specular shift.
            val specularCenter = Offset(
                x = center.x - orbRadius * 0.18f,
                y = center.y - orbRadius * 0.20f,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to coreColor.copy(alpha = 0.96f),
                        0.36f to primaryColor.copy(alpha = 0.92f),
                        0.78f to secondaryColor.copy(alpha = 0.80f),
                        1.0f to primaryColor.copy(alpha = 0.18f),
                    ),
                    center = specularCenter,
                    radius = orbRadius * 1.08f,
                ),
                radius = orbRadius,
                center = center,
            )

            // Crisp translucent inner rim ring echoing Apple Find My glass optics.
            drawCircle(
                color = Color.White.copy(alpha = if (zone == ProximityZone.Here) 0.55f else 0.34f),
                radius = orbRadius * 0.88f,
                center = center,
                style = Stroke(width = 1.2.dp.toPx()),
            )

            // Inner radiant core highlight.
            val innerCoreRadius = orbRadius * when (zone) {
                ProximityZone.Far -> 0.24f
                ProximityZone.Near -> 0.32f
                ProximityZone.VeryClose -> 0.38f
                ProximityZone.Here -> 0.44f
                ProximityZone.Searching -> 0.18f
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to Color.White.copy(alpha = 0.95f),
                        0.65f to coreColor.copy(alpha = 0.55f),
                        1.0f to Color.Transparent,
                    ),
                    center = center,
                    radius = innerCoreRadius,
                ),
                radius = innerCoreRadius,
                center = center,
            )
        }
    }
}
