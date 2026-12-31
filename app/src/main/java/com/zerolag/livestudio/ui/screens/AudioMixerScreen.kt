package com.zerolag.livestudio.ui.screens

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.models.AudioMixMode
import com.zerolag.livestudio.data.models.DspStrength
import com.zerolag.livestudio.ui.components.AudioLevelMeter
import com.zerolag.livestudio.ui.components.FreshScreenHeader
import com.zerolag.livestudio.ui.components.KuGradientIconTile
import com.zerolag.livestudio.ui.components.KuSectionLabel
import com.zerolag.livestudio.ui.components.KuStyledSlider
import com.zerolag.livestudio.ui.components.KuSwitch
import com.zerolag.livestudio.ui.components.TrendyScreenHeader
import com.zerolag.livestudio.ui.components.freshPrimaryButton
import com.zerolag.livestudio.ui.components.kuAccentCard
import com.zerolag.livestudio.ui.components.kuPrimaryCtaBrush
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets
import com.zerolag.livestudio.ui.viewmodel.StreamViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    val finalMixLevel by viewModel.finalMixLevel.collectAsStateWithLifecycle()
    val internalUnexpectedSilenceWarning by viewModel.internalUnexpectedSilenceWarning.collectAsStateWithLifecycle()

    val audioMixMode by viewModel.audioMixMode.collectAsStateWithLifecycle()
    val micAgcEnabled by viewModel.micAgcEnabled.collectAsStateWithLifecycle()
    val micAgcStrength by viewModel.micAgcStrength.collectAsStateWithLifecycle()
    val micGateEnabled by viewModel.micGateEnabled.collectAsStateWithLifecycle()
    val micGateStrength by viewModel.micGateStrength.collectAsStateWithLifecycle()

    val isInternalAudioSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy

    Scaffold(
        topBar = {
            when {
                isTrendy -> TrendyScreenHeader(title = "Audio Mixer", onBack = onBack)
                isFresh -> FreshScreenHeader(title = "Audio Mixer", onBack = onBack)
                else -> TopAppBar(
                    title = { Text("Audio Mixer", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                    windowInsets = kuTopBarInsets()
                )
            }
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
            if (internalUnexpectedSilenceWarning) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.warningOrange.copy(alpha = 0.14f))
                        .border(1.dp, colors.warningOrange.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                        .padding(12.dp)
                        .testTag("internal_silence_warning_card"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = "Game audio capture warning",
                        tint = colors.warningOrange,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Game audio may be routed to a path Android cannot capture (in-game voice chat). Use speaker mode or check game audio settings.",
                        color = colors.warningOrange,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            val isColorful = KuTheme.isColorful
            KuSectionLabel(title = "AUDIO MODE", accent = KuAccent.PURPLE_MAGENTA)

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .kuAccentCard(KuAccent.PURPLE_MAGENTA, cornerRadius = 16.dp)
                    .testTag("audio_mix_mode_card"),
                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isColorful || isFresh || isTrendy) {
                            KuGradientIconTile(
                                icon = Icons.Rounded.GraphicEq,
                                contentDescription = "Audio Mix Mode",
                                accent = KuAccent.PURPLE_MAGENTA,
                                fallbackColor = colors.primary,
                                size = 32.dp,
                                iconSize = 18.dp,
                                cornerRadius = 10.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = "Audio Mix Mode",
                                tint = colors.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Broadcast Output Mix",
                            color = colors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AudioMixMode.entries.forEach { mode ->
                            key(mode.id) {
                                val selected = audioMixMode == mode
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.setAudioMixMode(mode) },
                                    label = {
                                        Text(
                                            text = mode.label,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    },
                                    border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(enabled = true, selected = selected),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = when {
                                            isTrendy -> colors.trendyPillBg
                                            isFresh -> colors.freshPurple
                                            else -> colors.primary
                                        },
                                        selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White,
                                        containerColor = if (isFresh || isTrendy) colors.surfaceElevated else Color.Unspecified,
                                        labelColor = if (isFresh || isTrendy) colors.textPrimary else Color.Unspecified
                                    ),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("audio_mix_mode_${mode.id.lowercase()}")
                                )
                            }
                        }
                    }
                }
            }

            KuSectionLabel(title = "BROADCAST AUDIO INPUTS", accent = KuAccent.PINK_ROSE)

            Card(
                modifier = Modifier.kuAccentCard(KuAccent.PINK_ROSE, cornerRadius = 16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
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
                                tint = when {
                                    isMicMuted -> colors.warningOrange
                                    isTrendy -> colors.trendyAccentPink
                                    isFresh -> colors.freshPink
                                    isColorful -> KuAccent.PINK_ROSE.start
                                    else -> colors.primary
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Microphone Audio", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Spacer(modifier = Modifier.width(8.dp))
                            val micPercent = if (isMicMuted) 0 else (micVolume.coerceIn(0f, com.zerolag.livestudio.data.models.MicVolumeConstants.MAX_MIC_VOLUME) * 100f).roundToInt()
                            val isHighBoost = !isMicMuted && micPercent > com.zerolag.livestudio.data.models.MicVolumeConstants.MIC_HIGH_BOOST_THRESHOLD_PERCENT
                            Text(
                                text = if (isHighBoost) "$micPercent% (High Boost)" else "$micPercent%",
                                color = when {
                                    isHighBoost -> colors.warningOrange
                                    isTrendy -> colors.trendyAccentPink
                                    isFresh -> colors.freshPink
                                    else -> colors.primary
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                modifier = Modifier.testTag("audio_mixer_mic_percent")
                            )
                        }

                        IconButton(
                            onClick = { viewModel.setMicMuted(!isMicMuted) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("audio_mixer_mic_mute_button")
                        ) {
                            Icon(
                                imageVector = if (isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                contentDescription = "Mute Mic",
                                tint = if (isMicMuted) colors.warningOrange else colors.textMuted
                            )
                        }
                    }

                    KuStyledSlider(
                        value = if (isMicMuted) 0f else micVolume.coerceIn(0f, com.zerolag.livestudio.data.models.MicVolumeConstants.MAX_MIC_VOLUME),
                        onValueChange = { viewModel.setMicVolume(it) },
                        valueRange = 0f..com.zerolag.livestudio.data.models.MicVolumeConstants.MAX_MIC_VOLUME,
                        accentColor = if (isTrendy) colors.trendyAccentPink else colors.freshPink,
                        defaultThumbColor = if (isColorful) KuAccent.PINK_ROSE.start else colors.primary,
                        defaultActiveTrackColor = if (isColorful) KuAccent.PINK_ROSE.start else colors.primary,
                        modifier = Modifier.testTag("audio_mixer_mic_slider")
                    )

                    AudioLevelMeter(
                        level = if (isMicMuted || !audioMixMode.includesMic) 0f else micLevel,
                        label = "Mic Input Level"
                    )
                }
            }

            Card(
                modifier = Modifier.kuAccentCard(KuAccent.CYAN_BLUE, cornerRadius = 16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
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
                                tint = when {
                                    isInternalMuted -> colors.warningOrange
                                    isTrendy -> colors.trendyAccentBlue
                                    isFresh -> colors.freshBlue
                                    isColorful -> KuAccent.CYAN_BLUE.start
                                    else -> colors.secondary
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Game & App Audio", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (isInternalMuted || !isInternalAudioSupported) "0%" else "${(internalVolume.coerceIn(0f, 1f) * 100f).roundToInt()}%",
                                        color = when {
                                            isTrendy -> colors.trendyAccentBlue
                                            isFresh -> colors.freshBlue
                                            else -> colors.secondary
                                        },
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        modifier = Modifier.testTag("audio_mixer_internal_percent")
                                    )
                                }
                                if (!isInternalAudioSupported) {
                                    Text("Requires Android 10+ (API 29)", color = colors.warningOrange, fontSize = 11.sp)
                                }
                            }
                        }

                        IconButton(
                            enabled = isInternalAudioSupported,
                            onClick = { viewModel.setInternalMuted(!isInternalMuted) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("audio_mixer_internal_mute_button")
                        ) {
                            Icon(
                                imageVector = if (isInternalMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                                contentDescription = "Mute Internal",
                                tint = if (isInternalMuted) colors.warningOrange else colors.textMuted
                            )
                        }
                    }

                    KuStyledSlider(
                        enabled = isInternalAudioSupported,
                        value = if (isInternalMuted) 0f else internalVolume.coerceIn(0f, 1f),
                        onValueChange = { viewModel.setInternalVolume(it) },
                        valueRange = 0f..1f,
                        accentColor = if (isTrendy) colors.trendyAccentBlue else colors.freshBlue,
                        defaultThumbColor = if (isColorful) KuAccent.CYAN_BLUE.start else colors.secondary,
                        defaultActiveTrackColor = if (isColorful) KuAccent.CYAN_BLUE.start else colors.secondary,
                        modifier = Modifier.testTag("audio_mixer_internal_slider")
                    )

                    AudioLevelMeter(
                        level = if (!isInternalAudioSupported || isInternalMuted || !audioMixMode.includesGame) 0f else internalAudioLevel,
                        label = "Game audio"
                    )
                }
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .kuAccentCard(KuAccent.EMERALD_TEAL, cornerRadius = 16.dp)
                    .testTag("final_mix_meter_card"),
                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    AudioLevelMeter(
                        level = finalMixLevel,
                        label = "Final mix"
                    )
                }
            }

            KuSectionLabel(title = "VOICE CLARITY (DSP)", accent = KuAccent.AMBER_GOLD)

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .kuAccentCard(KuAccent.AMBER_GOLD, cornerRadius = 16.dp)
                    .testTag("mic_dsp_card"),
                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = "Noise Gate",
                                tint = colors.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text("Noise Gate", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text(
                                    text = "Reduces room fan and background hum between words.",
                                    color = colors.textMuted,
                                    fontSize = 11.sp
                                )
                            }
                        }
                        KuSwitch(
                            checked = micGateEnabled,
                            onCheckedChange = { viewModel.setMicGateEnabled(it) },
                            modifier = Modifier.testTag("mic_gate_switch")
                        )
                    }

                    if (micGateEnabled) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DspStrength.entries.forEach { strength ->
                                key("gate_${strength.id}") {
                                    val selected = micGateStrength == strength
                                    FilterChip(
                                        selected = selected,
                                        onClick = { viewModel.setMicGateStrength(strength) },
                                        label = { Text(strength.label, fontSize = 12.sp, maxLines = 1) },
                                        border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(enabled = true, selected = selected),
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = when {
                                                isTrendy -> colors.trendyPillBg
                                                isFresh -> colors.freshPurple
                                                else -> colors.primary
                                            },
                                            selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White,
                                            containerColor = if (isFresh || isTrendy) colors.surfaceElevated else Color.Unspecified,
                                            labelColor = if (isFresh || isTrendy) colors.textPrimary else Color.Unspecified
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("mic_gate_strength_${strength.id.lowercase()}")
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = colors.border)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Mic,
                                contentDescription = "Voice Normalizer AGC",
                                tint = colors.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text("Voice Normalizer (AGC)", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text(
                                    text = "Keeps speech volume steady without sudden spikes.",
                                    color = colors.textMuted,
                                    fontSize = 11.sp
                                )
                            }
                        }
                        KuSwitch(
                            checked = micAgcEnabled,
                            onCheckedChange = { viewModel.setMicAgcEnabled(it) },
                            modifier = Modifier.testTag("mic_agc_switch")
                        )
                    }

                    if (micAgcEnabled) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DspStrength.entries.forEach { strength ->
                                key("agc_${strength.id}") {
                                    val selected = micAgcStrength == strength
                                    FilterChip(
                                        selected = selected,
                                        onClick = { viewModel.setMicAgcStrength(strength) },
                                        label = { Text(strength.label, fontSize = 12.sp, maxLines = 1) },
                                        border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(enabled = true, selected = selected),
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = when {
                                                isTrendy -> colors.trendyPillBg
                                                isFresh -> colors.freshPurple
                                                else -> colors.primary
                                            },
                                            selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White,
                                            containerColor = if (isFresh || isTrendy) colors.surfaceElevated else Color.Unspecified,
                                            labelColor = if (isFresh || isTrendy) colors.textPrimary else Color.Unspecified
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("mic_agc_strength_${strength.id.lowercase()}")
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
                    .testTag("audio_earphones_hint"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = colors.textMuted,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Use earphones for the cleanest voice.",
                    color = colors.textMuted,
                    fontSize = 12.sp
                )
            }

            Button(
                onClick = onBack,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTrendy) 58.dp else 52.dp)
                    .then(
                        when {
                            isFresh -> Modifier.freshPrimaryButton(colors.freshPurple, cornerRadius = 16.dp)
                            isColorful -> Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(kuPrimaryCtaBrush())
                            else -> Modifier
                        }
                    )
                    .testTag("save_audio_mixer_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = when {
                        isTrendy -> colors.trendyPillBg
                        isFresh || isColorful -> Color.Transparent
                        else -> colors.primary
                    },
                    contentColor = if (isTrendy) colors.trendyPillContent else Color.White
                ),
                shape = RoundedCornerShape(
                    when {
                        isTrendy -> 999.dp
                        isFresh -> 16.dp
                        else -> 14.dp
                    }
                )
            ) {
                Text("Apply Audio Settings", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}
