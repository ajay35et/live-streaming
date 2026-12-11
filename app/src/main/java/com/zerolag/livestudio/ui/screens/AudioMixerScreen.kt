package com.zerolag.livestudio.ui.screens

import android.os.Build
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.ui.components.AudioLevelMeter
import com.zerolag.livestudio.ui.components.KuSectionLabel
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets
import com.zerolag.livestudio.ui.viewmodel.StreamViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioMixerScreen(
    onBack: () -> Unit,
    viewModel: StreamViewModel = viewModel()
) {
    val colors = KuTheme.colors
    val micVolume by viewModel.micVolume.collectAsStateWithLifecycle()
    val isMicMuted by viewModel.isMicMuted.collectAsStateWithLifecycle()
    val internalVolume by viewModel.internalVolume.collectAsStateWithLifecycle()
    val isInternalMuted by viewModel.isInternalMuted.collectAsStateWithLifecycle()

    val micLevel by viewModel.micLevel.collectAsStateWithLifecycle()
    val internalAudioLevel by viewModel.internalAudioLevel.collectAsStateWithLifecycle()

    val isInternalAudioSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Audio Mixer", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                windowInsets = kuTopBarInsets()
            )
        },
        containerColor = colors.background,
        contentWindowInsets = kuSafeScreenInsets(),
        modifier = Modifier.testTag("audio_mixer_screen")
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            KuSectionLabel(title = "BROADCAST AUDIO INPUTS")

            Card(
                modifier = Modifier.border(1.dp, colors.border, RoundedCornerShape(16.dp)),
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                contentDescription = "Mic",
                                tint = if (isMicMuted) colors.warningOrange else colors.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Microphone Audio", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (isMicMuted) "0%" else "${(micVolume.coerceIn(0f, 3f) * 100f).roundToInt()}%",
                                color = colors.primary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                modifier = Modifier.testTag("audio_mixer_mic_percent")
                            )
                        }

                        IconButton(
                            onClick = { viewModel.setMicMuted(!isMicMuted) },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                imageVector = if (isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                contentDescription = "Mute Mic",
                                tint = if (isMicMuted) colors.warningOrange else colors.textMuted
                            )
                        }
                    }

                    Slider(
                        value = if (isMicMuted) 0f else micVolume.coerceIn(0f, 3f),
                        onValueChange = { viewModel.setMicVolume(it) },
                        valueRange = 0f..3f,
                        colors = SliderDefaults.colors(
                            thumbColor = colors.primary,
                            activeTrackColor = colors.primary
                        ),
                        modifier = Modifier.testTag("audio_mixer_mic_slider")
                    )

                    AudioLevelMeter(level = if (isMicMuted) 0f else micLevel, label = "Mic Input Level")
                }
            }

            Card(
                modifier = Modifier.border(1.dp, colors.border, RoundedCornerShape(16.dp)),
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (isInternalMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                                contentDescription = "Internal",
                                tint = if (isInternalMuted) colors.warningOrange else colors.secondary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text("Game & App Audio", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                if (!isInternalAudioSupported) {
                                    Text("Requires Android 10+ (API 29)", color = colors.warningOrange, fontSize = 11.sp)
                                }
                            }
                        }

                        IconButton(
                            enabled = isInternalAudioSupported,
                            onClick = { viewModel.setInternalMuted(!isInternalMuted) },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                imageVector = if (isInternalMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                                contentDescription = "Mute Internal",
                                tint = if (isInternalMuted) colors.warningOrange else colors.textMuted
                            )
                        }
                    }

                    Slider(
                        enabled = isInternalAudioSupported,
                        value = internalVolume,
                        onValueChange = { viewModel.setInternalVolume(it) },
                        colors = SliderDefaults.colors(
                            thumbColor = colors.secondary,
                            activeTrackColor = colors.secondary
                        )
                    )

                    AudioLevelMeter(
                        level = if (!isInternalAudioSupported || isInternalMuted) 0f else internalAudioLevel,
                        label = "Internal Audio Level"
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            Button(
                onClick = onBack,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("save_audio_mixer_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text("Apply Audio Settings", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}
