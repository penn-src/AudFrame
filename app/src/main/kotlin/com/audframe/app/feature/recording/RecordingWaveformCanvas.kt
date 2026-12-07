package com.audframe.app.feature.recording

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Lightweight live waveform canvas.
 *
 * - MONO: centred, vertically mirrored bars driven by `max(left, right)`.
 * - STEREO_ENERGY_DIARIZATION: two mirrored tracks — left (teacher) on top, right (student) below.
 *
 * Performance guard: pure `Canvas` + `drawWithCache`; colours/brushes are built once per
 * (size, colour, sample-count) change, bars are drawn from the current list snapshot and NO
 * `hazeEffect` is ever applied to this node. No Path/Brush allocation happens per frame.
 */
@Composable
fun RecordingWaveformCanvas(
    samples: List<WaveformSample>,
    isStereo: Boolean,
    modifier: Modifier = Modifier,
) {
    val barColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.secondary
    val dimColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(96.dp)
            .drawWithCache {
                // Cache the divider; everything else is stateless draw work.
                val dividerY = size.height / 2f
                onDrawBehind {
                    drawLine(
                        color = dimColor,
                        start = Offset(0f, dividerY),
                        end = Offset(size.width, dividerY),
                        strokeWidth = 1f,
                    )
                }
            },
    ) {
        val count = samples.size
        if (count == 0) return@Canvas
        val slot = size.width / RecordingDebugReducer.WAVEFORM_HISTORY_SIZE
        val barWidth = (slot * 0.55f).coerceIn(1f, slot)
        val gap = (slot - barWidth) / 2f
        val originX = size.width - slot * count

        if (isStereo) {
            val trackH = size.height / 4f
            val topCenter = size.height * 0.25f
            val bottomCenter = size.height * 0.75f
            samples.forEachIndexed { i, s ->
                val x = originX + i * slot + gap
                val lh = (s.left.coerceIn(0f, 1f)) * trackH
                val rh = (s.right.coerceIn(0f, 1f)) * trackH
                if (lh > 0f) drawRoundRect(trackColor, Offset(x, topCenter - lh), Size(barWidth, lh * 2f), CornerRadius(barWidth / 2f))
                if (rh > 0f) drawRoundRect(barColor, Offset(x, bottomCenter - rh), Size(barWidth, rh * 2f), CornerRadius(barWidth / 2f))
            }
        } else {
            val maxH = size.height / 2f
            val cy = size.height / 2f
            samples.forEachIndexed { i, s ->
                val x = originX + i * slot + gap
                val h = maxOf(s.left, s.right).coerceIn(0f, 1f) * maxH
                if (h > 0f) drawRoundRect(barColor, Offset(x, cy - h), Size(barWidth, h * 2f), CornerRadius(barWidth / 2f))
            }
        }
    }
}
