package com.voicecoach.app.ui.benchmark

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.voicecoach.app.ui.theme.LocalReducedMotion
import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.pitch.PitchFrameResult
import kotlin.math.abs

/**
 * Live Compose [Canvas] Pitch Ribbon showing the target note centerline, `±toleranceCents`
 * on-pitch band, and scrolling voiced pitch trace strictly clamped to viewport bounds.
 * Respects [LocalReducedMotion] by suppressing animated glow/pulse effects when reduced motion is active.
 */
@Composable
fun PitchRibbonCanvas(
    targetMidi: Int?,
    pitchTrace: List<PitchFrameResult>,
    toleranceCents: Double = 25.0,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalReducedMotion.current
    val surfaceColor = MaterialTheme.colorScheme.surfaceVariant
    val borderColor = MaterialTheme.colorScheme.outline
    val targetLineColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    val bandColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    val onPitchColor = MaterialTheme.colorScheme.primary
    val offPitchColor = MaterialTheme.colorScheme.error
    val tracePath = remember { Path() }

    val safeTargetMidi = targetMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
    val targetHz = safeTargetMidi?.let { NoteMath.midiToHz(it) }
    val targetLabel = safeTargetMidi?.let { NoteMath.formatMidiNote(it) } ?: "Free"
    val safeTolerance = toleranceCents.takeIf { it.isFinite() && it > 0.0 }?.coerceIn(5.0, 100.0) ?: 25.0
    val shape = RoundedCornerShape(12.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(140.dp)
            .clip(shape)
            .background(surfaceColor)
            .border(1.dp, borderColor, shape)
            .clipToBounds()
            .testTag("pitch_ribbon_canvas")
            .semantics {
                contentDescription = "Live pitch ribbon targeting $targetLabel"
                stateDescription = if (reducedMotion) "reduced_motion" else "standard_motion"
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val width = size.width
            val height = size.height
            if (width <= 0f || height <= 0f) return@Canvas

            val padY = 12.dp.toPx().coerceAtMost(height * 0.2f)
            val usableHeight = (height - padY * 2f).coerceAtLeast(1f)
            val centerY = padY + usableHeight * 0.5f

            val bandHalfHeight = ((safeTolerance / MAX_DISPLAY_CENTS) * (usableHeight * 0.5f))
                .toFloat()
                .coerceIn(2f, usableHeight * 0.45f)

            // Shaded ±toleranceCents target band
            drawRect(
                color = bandColor,
                topLeft = Offset(0f, (centerY - bandHalfHeight).coerceIn(0f, height)),
                size = Size(width, (bandHalfHeight * 2f).coerceAtMost(height)),
            )

            // Center target pitch line
            drawLine(
                color = targetLineColor,
                start = Offset(0f, centerY),
                end = Offset(width, centerY),
                strokeWidth = 2f,
            )

            if (pitchTrace.isEmpty()) return@Canvas

            val padX = 12.dp.toPx().coerceAtMost(width * 0.1f)
            val usableWidth = (width - padX * 2f).coerceAtLeast(1f)
            val count = pitchTrace.size
            val denom = (count - 1).coerceAtLeast(1)

            tracePath.reset()
            var pathStarted = false
            var lastX = padX
            var lastY = centerY
            var lastInTune = false
            var hasVoicedPoint = false

            for (i in 0 until count) {
                val frame = pitchTrace[i]
                if (!frame.isVoiced || !frame.frequencyHz.isFinite() || frame.frequencyHz <= 0.0) {
                    pathStarted = false
                    continue
                }

                val cents = if (targetHz != null && targetHz > 0.0) {
                    NoteMath.centsBetween(actualHz = frame.frequencyHz, referenceHz = targetHz)
                        ?: frame.centsError
                } else {
                    frame.centsError
                }
                if (!cents.isFinite()) {
                    pathStarted = false
                    continue
                }

                val normalized = (cents / MAX_DISPLAY_CENTS).coerceIn(-1.0, 1.0).toFloat()
                if (!normalized.isFinite()) {
                    pathStarted = false
                    continue
                }
                val x = (padX + (i.toFloat() / denom.toFloat()) * usableWidth).coerceIn(0f, width)
                val y = (centerY - normalized * (usableHeight * 0.5f)).coerceIn(padY, height - padY)

                if (!pathStarted) {
                    tracePath.moveTo(x, y)
                    pathStarted = true
                } else {
                    tracePath.lineTo(x, y)
                }

                lastX = x
                lastY = y
                lastInTune = abs(cents) <= safeTolerance
                hasVoicedPoint = true
            }

            if (hasVoicedPoint) {
                drawPath(
                    path = tracePath,
                    color = onPitchColor,
                    style = Stroke(
                        width = 4.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )

                val headColor = if (lastInTune) onPitchColor else offPitchColor
                if (!reducedMotion) {
                    drawCircle(
                        color = headColor.copy(alpha = 0.25f),
                        radius = 11.dp.toPx(),
                        center = Offset(lastX, lastY),
                    )
                }
                drawCircle(
                    color = headColor,
                    radius = 5.5.dp.toPx(),
                    center = Offset(lastX, lastY),
                )
            }
        }

        Text(
            text = "Target: $targetLabel (±${safeTolerance.toInt()}c)",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

private const val MAX_DISPLAY_CENTS: Double = 100.0
