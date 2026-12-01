package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import com.example.ui.theme.MonoMetricsStyle

@Composable
fun StereoVuMeter(
    peakLeftDb: Float,
    peakRightDb: Float,
    limiterActive: Boolean,
    modifier: Modifier = Modifier
) {
    val normLTarget = ((peakLeftDb + 60f) / 60f).coerceIn(0f, 1f)
    val normRTarget = ((peakRightDb + 60f) / 60f).coerceIn(0f, 1f)

    val normL by animateFloatAsState(
        targetValue = normLTarget,
        animationSpec = tween(durationMillis = 70),
        label = "vu_left"
    )
    val normR by animateFloatAsState(
        targetValue = normRTarget,
        animationSpec = tween(durationMillis = 70),
        label = "vu_right"
    )

    val secondaryColor = MaterialTheme.colorScheme.secondary
    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val trackBg = MaterialTheme.colorScheme.surfaceContainerHighest

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "OUTPUT SIGNAL METER",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (limiterActive) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.tertiaryContainer)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "SOFT LIMITER ACTIVE",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
                Text(
                    text = "L ${"%.0f".format(peakLeftDb)} · R ${"%.0f".format(peakRightDb)} dBFS",
                    style = MonoMetricsStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        val meterBrush = Brush.horizontalGradient(
            colors = listOf(secondaryColor, primaryColor, tertiaryColor)
        )

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(16.dp)
        ) {
            val barHeight = (size.height - 4.dp.toPx()) / 2f
            val corner = CornerRadius(barHeight / 2f, barHeight / 2f)

            // Left channel track & active fill
            drawRoundRect(
                color = trackBg,
                topLeft = Offset.Zero,
                size = Size(size.width, barHeight),
                cornerRadius = corner
            )
            if (normL > 0.01f) {
                drawRoundRect(
                    brush = meterBrush,
                    topLeft = Offset.Zero,
                    size = Size(size.width * normL, barHeight),
                    cornerRadius = corner
                )
            }

            // Right channel track & active fill
            val topR = barHeight + 4.dp.toPx()
            drawRoundRect(
                color = trackBg,
                topLeft = Offset(0f, topR),
                size = Size(size.width, barHeight),
                cornerRadius = corner
            )
            if (normR > 0.01f) {
                drawRoundRect(
                    brush = meterBrush,
                    topLeft = Offset(0f, topR),
                    size = Size(size.width * normR, barHeight),
                    cornerRadius = corner
                )
            }
        }
    }
}
