package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.audio.AudioDspProcessor
import com.example.audio.PlaybackTelemetry
import com.example.audio.StereoPeakingBiquad
import com.example.data.local.AudioPreferences
import com.example.data.local.EqProfileEntity
import com.example.ui.components.AudioFormatters
import com.example.ui.components.StereoVuMeter
import com.example.ui.theme.MonoMetricsStyle
import com.example.ui.theme.ThemeMode
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
fun EqualizerDspScreen(
    preferences: AudioPreferences,
    telemetry: PlaybackTelemetry,
    profiles: List<EqProfileEntity>,
    onGainBoostChange: (Float) -> Unit,
    onSoftLimiterChange: (Boolean) -> Unit,
    onEqEnabledChange: (Boolean) -> Unit,
    onBandGainChange: (Int, Float) -> Unit,
    onResetFlat: () -> Unit,
    onApplyProfile: (EqProfileEntity) -> Unit,
    onSaveProfile: (String) -> Unit,
    onDeleteProfile: (EqProfileEntity) -> Unit,
    onCrossfadeChange: (Int) -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    modifier: Modifier = Modifier
) {
    var showSaveProfileDialog by remember { mutableStateOf(false) }
    var newProfileName by remember { mutableStateOf("") }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 110.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .align(Alignment.TopCenter)
                .testTag("equalizer_dsp_screen")
        ) {
            item {
                Column {
                    Text(
                        text = "AudioTrack DSP",
                        style = MaterialTheme.typography.displaySmall
                    )
                    Text(
                        text = "32-bit Float PCM preamp gain beyond system volume",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 1. Overdrive Gain Boost Card
            item {
                val gainMultiplier = 10.0.pow(preferences.gainBoostDb / 20.0)
                val isHighBoost = preferences.gainBoostDb >= 10f

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.primaryContainer),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Bolt,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Column {
                                    Text("Overdrive Gain Boost", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = "${"%.2f".format(gainMultiplier)}x linear PCM gain",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Text(
                                text = AudioFormatters.formatDb(preferences.gainBoostDb),
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontFamily = MonoMetricsStyle.fontFamily
                                ),
                                color = if (isHighBoost) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                            )
                        }

                        Slider(
                            value = preferences.gainBoostDb,
                            onValueChange = { onGainBoostChange((it * 2f).roundToInt() / 2f) },
                            valueRange = 0f..AudioDspProcessor.MAX_GAIN_BOOST_DB,
                            colors = SliderDefaults.colors(
                                thumbColor = if (isHighBoost) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                                activeTrackColor = if (isHighBoost) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("gain_boost_slider")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Soft-Knee Peak Limiter", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Prevents harsh digital clipping above 80% ceiling",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = preferences.softLimiterEnabled,
                                onCheckedChange = onSoftLimiterChange,
                                modifier = Modifier.testTag("soft_limiter_switch")
                            )
                        }

                        StereoVuMeter(
                            peakLeftDb = telemetry.peakLeftDb,
                            peakRightDb = telemetry.peakRightDb,
                            limiterActive = telemetry.limiterActive
                        )
                    }
                }
            }

            // 2. Gapless & Crossfade Card
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.GraphicEq,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary
                                )
                                Column {
                                    Text("Gapless & Crossfade", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = if (preferences.crossfadeSeconds == 0) {
                                            "True zero-gap album playback"
                                        } else {
                                            "Equal-power cosine fade between tracks"
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Text(
                                text = if (preferences.crossfadeSeconds == 0) "Gapless" else "${preferences.crossfadeSeconds}s",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = MonoMetricsStyle.fontFamily
                                ),
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }

                        Slider(
                            value = preferences.crossfadeSeconds.toFloat(),
                            onValueChange = { onCrossfadeChange(it.roundToInt()) },
                            valueRange = 0f..12f,
                            steps = 11,
                            colors = SliderDefaults.colors(
                                thumbColor = MaterialTheme.colorScheme.secondary,
                                activeTrackColor = MaterialTheme.colorScheme.secondary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("crossfade_slider")
                        )
                    }
                }
            }

            // 3. Custom 10-Band Equalizer & Sound Profiles
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Tune,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text("10-Band Equalizer", style = MaterialTheme.typography.titleMedium)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = onResetFlat,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("eq_reset_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.RestartAlt,
                                        contentDescription = "Reset EQ to flat"
                                    )
                                }
                                Switch(
                                    checked = preferences.eqEnabled,
                                    onCheckedChange = onEqEnabledChange,
                                    modifier = Modifier.testTag("eq_enable_switch")
                                )
                            }
                        }

                        // Sound Profiles Strip
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            profiles.forEach { profile ->
                                val selected = profile.id == preferences.activeEqProfileId
                                FilterChip(
                                    selected = selected,
                                    onClick = { onApplyProfile(profile) },
                                    label = { Text(profile.name) },
                                    trailingIcon = if (!profile.isBuiltIn) {
                                        {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Delete profile",
                                                modifier = Modifier
                                                    .size(16.dp)
                                                    .clickable { onDeleteProfile(profile) }
                                            )
                                        }
                                    } else null,
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                )
                            }
                            FilterChip(
                                selected = false,
                                onClick = {
                                    newProfileName = ""
                                    showSaveProfileDialog = true
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text("Save Profile") },
                                modifier = Modifier.testTag("save_eq_profile_chip")
                            )
                        }

                        // Live Mathematical Biquad Frequency Curve
                        EqFrequencyCurveCanvas(
                            bandGainsDb = if (preferences.eqEnabled) preferences.bandGainsDb else List(10) { 0f },
                            enabled = preferences.eqEnabled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(110.dp)
                        )

                        // 10-Band Frequency Sliders (2 clean rows of 5 or compact horizontal sliders)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            StereoPeakingBiquad.BAND_LABELS.forEachIndexed { index, label ->
                                val gain = preferences.bandGainsDb.getOrElse(index) { 0f }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${label}Hz",
                                        style = MonoMetricsStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.width(52.dp)
                                    )
                                    Slider(
                                        value = gain,
                                        onValueChange = { onBandGainChange(index, (it * 2f).roundToInt() / 2f) },
                                        valueRange = -12f..12f,
                                        enabled = preferences.eqEnabled,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("eq_band_$index")
                                    )
                                    Text(
                                        text = AudioFormatters.formatDb(gain),
                                        style = MonoMetricsStyle,
                                        color = if (gain > 0.1f) MaterialTheme.colorScheme.primary
                                        else if (gain < -0.1f) MaterialTheme.colorScheme.secondary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.width(64.dp),
                                        textAlign = androidx.compose.ui.text.style.TextAlign.End
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. Night / Dark Mode Comfort Card
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("Night Comfort & Theme", style = MaterialTheme.typography.titleMedium)
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            ThemeMode.entries.forEachIndexed { idx, mode ->
                                SegmentedButton(
                                    selected = preferences.themeMode == mode,
                                    onClick = { onThemeModeChange(mode) },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = idx,
                                        count = ThemeMode.entries.size
                                    ),
                                    modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}")
                                ) {
                                    Text(mode.label)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSaveProfileDialog) {
        AlertDialog(
            onDismissRequest = { showSaveProfileDialog = false },
            title = { Text("Save Sound Profile") },
            text = {
                OutlinedTextField(
                    value = newProfileName,
                    onValueChange = { newProfileName = it },
                    label = { Text("Profile Name") },
                    placeholder = { Text("e.g. Late Night Bass") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newProfileName.isNotBlank()) {
                            onSaveProfile(newProfileName)
                            showSaveProfileDialog = false
                        }
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveProfileDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun EqFrequencyCurveCanvas(
    bandGainsDb: List<Float>,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    val curveColor = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    val fillTop = curveColor.copy(alpha = 0.30f)
    val fillBottom = curveColor.copy(alpha = 0.02f)
    val gridColor = MaterialTheme.colorScheme.outlineVariant

    val curvePoints = remember(bandGainsDb) {
        val sampleFreqs = List(48) { i ->
            val t = i / 47.0
            20.0 * Math.E.pow(ln(20000.0 / 20.0) * t)
        }
        StereoPeakingBiquad.computeCombinedCurveDb(bandGainsDb, sampleFreqs)
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 8.dp, vertical = 10.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val midY = size.height / 2f

            // Reference 0dB and +/-6dB lines
            drawLine(
                color = gridColor,
                start = Offset(0f, midY),
                end = Offset(size.width, midY),
                strokeWidth = 1.5f
            )
            drawLine(
                color = gridColor.copy(alpha = 0.45f),
                start = Offset(0f, size.height * 0.25f),
                end = Offset(size.width, size.height * 0.25f),
                strokeWidth = 1f
            )
            drawLine(
                color = gridColor.copy(alpha = 0.45f),
                start = Offset(0f, size.height * 0.75f),
                end = Offset(size.width, size.height * 0.75f),
                strokeWidth = 1f
            )

            if (curvePoints.isEmpty()) return@Canvas
            val strokePath = Path()
            val fillPath = Path()

            curvePoints.forEachIndexed { idx, db ->
                val x = (idx / (curvePoints.size - 1).toFloat()) * size.width
                val normalized = (db / 16f).coerceIn(-1f, 1f)
                val y = midY - normalized * (size.height * 0.44f)
                if (idx == 0) {
                    strokePath.moveTo(x, y)
                    fillPath.moveTo(x, size.height)
                    fillPath.lineTo(x, y)
                } else {
                    strokePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
            }
            fillPath.lineTo(size.width, size.height)
            fillPath.close()

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(listOf(fillTop, fillBottom))
            )
            drawPath(
                path = strokePath,
                color = curveColor,
                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
            )
        }
    }
}
