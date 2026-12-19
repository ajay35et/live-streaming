package com.zerolag.livestudio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuMonoMetricStyle
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.ui.components.FreshScreenHeader
import com.zerolag.livestudio.ui.components.KuSectionLabel
import com.zerolag.livestudio.ui.components.KuStyledSlider
import com.zerolag.livestudio.ui.components.TrendyScreenHeader
import com.zerolag.livestudio.ui.components.freshPrimaryButton
import com.zerolag.livestudio.ui.components.kuAccentCard
import com.zerolag.livestudio.ui.components.kuPrimaryCtaBrush
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets
import com.zerolag.livestudio.util.formatBitrate
import kotlin.math.roundToInt

private fun snapMbpsToHalf(rawMbps: Float): Float =
    ((rawMbps.coerceIn(1f, 20f) * 2f).roundToInt() / 2f).coerceIn(1f, 20f)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StreamQualityScreen(
    currentResolution: String = "1080p",
    currentOrientation: String = "LANDSCAPE",
    currentFps: Int = 30,
    currentBitrateKbps: Int = 4500,
    currentScaleMode: ScreenScaleMode = ScreenScaleMode.FIT,
    activeCanvasMode: CanvasMode = CanvasMode.LANDSCAPE,
    isLive: Boolean = false,
    onSelectScaleMode: (ScreenScaleMode) -> Unit = {},
    onSaveQuality: (res: String, orientation: String, fps: Int, bitrate: Int) -> Unit,
    onBack: () -> Unit
) {
    val colors = KuTheme.colors
    val isVertical = activeCanvasMode == CanvasMode.VERTICAL
    val scaleOptions = remember(activeCanvasMode) { ScreenScaleMode.optionsForMode(activeCanvasMode) }
    var selectedRes by remember { mutableStateOf(currentResolution) }
    var selectedFps by remember { mutableStateOf(currentFps) }
    var bitrateMbpsSlider by remember {
        mutableFloatStateOf(snapMbpsToHalf(currentBitrateKbps / 1000f))
    }
    var selectedScaleMode by remember(activeCanvasMode, currentScaleMode) {
        mutableStateOf(
            if (currentScaleMode in scaleOptions) currentScaleMode
            else ScreenScaleMode.defaultForMode(activeCanvasMode)
        )
    }

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy

    Scaffold(
        topBar = {
            when {
                isTrendy -> TrendyScreenHeader(title = "Video Quality", onBack = onBack)
                isFresh -> FreshScreenHeader(title = "Video Quality", onBack = onBack)
                else -> TopAppBar(
                    title = { Text("Video Quality", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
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
        modifier = Modifier.testTag("stream_quality_screen")
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (isLive) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.warningOrange.copy(alpha = 0.14f))
                        .border(1.dp, colors.warningOrange.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                        .padding(12.dp)
                        .testTag("quality_live_locked_note"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = "Canvas size locked while live",
                        tint = colors.warningOrange,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Canvas and encoder settings are locked while live.",
                        color = colors.warningOrange,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            KuSectionLabel(
                title = if (isVertical) "VERTICAL PRESET (9:16)" else "RESOLUTION PRESET",
                accent = KuAccent.PURPLE_MAGENTA
            )

            if (isVertical) {
                QualityOptionCard(
                    title = "720p Vertical HD (Recommended)",
                    description = "720x1280 crisp mobile vertical • Recommended 3–5 Mbps",
                    isSelected = selectedRes == "720p",
                    enabled = !isLive,
                    onClick = {
                        selectedRes = "720p"
                        bitrateMbpsSlider = 4.0f
                    }
                )

                QualityOptionCard(
                    title = "1080p Vertical Full HD",
                    description = "1080x1920 high-detail vertical • Recommended 5–8 Mbps",
                    isSelected = selectedRes == "1080p",
                    enabled = !isLive,
                    onClick = {
                        selectedRes = "1080p"
                        bitrateMbpsSlider = 6.5f
                    }
                )

                QualityOptionCard(
                    title = "480p Vertical SD (480x854)",
                    description = "480x854 vertical output for slower networks",
                    isSelected = selectedRes == "480p",
                    enabled = !isLive,
                    onClick = {
                        selectedRes = "480p"
                        bitrateMbpsSlider = 1.5f
                    }
                )
            } else {
                QualityOptionCard(
                    title = "1080p Full HD (Recommended)",
                    description = "1920x1080 crisp broadcast output",
                    isSelected = selectedRes == "1080p",
                    enabled = !isLive,
                    onClick = {
                        selectedRes = "1080p"
                        bitrateMbpsSlider = 4.5f
                    }
                )

                QualityOptionCard(
                    title = "720p HD Standard",
                    description = "1280x720 balanced for low latency",
                    isSelected = selectedRes == "720p",
                    enabled = !isLive,
                    onClick = {
                        selectedRes = "720p"
                        bitrateMbpsSlider = 3.0f
                    }
                )

                QualityOptionCard(
                    title = "480p SD (854x480)",
                    description = "854x480 output for slower networks",
                    isSelected = selectedRes == "480p",
                    enabled = !isLive,
                    onClick = {
                        selectedRes = "480p"
                        bitrateMbpsSlider = 1.5f
                    }
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            KuSectionLabel(title = "CANVAS ORIENTATION", accent = KuAccent.PINK_ROSE)

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = true,
                    onClick = {},
                    enabled = !isLive,
                    label = {
                        Text(if (isVertical) "SHORT VERTICAL (9:16)" else "LANDSCAPE (16:9)")
                    },
                    border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(enabled = !isLive, selected = true),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = when {
                            isTrendy -> colors.trendyPillBg
                            isFresh -> colors.freshPurple
                            else -> colors.primary
                        },
                        selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White
                    ),
                    modifier = Modifier.testTag(
                        if (isVertical) "orientation_vertical_chip" else "orientation_landscape_chip"
                    )
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            KuSectionLabel(title = "SCREEN SCALING", accent = KuAccent.CYAN_BLUE)

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                scaleOptions.forEach { mode ->
                    key(mode.name) {
                        val isSelected = selectedScaleMode == mode
                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedScaleMode = mode },
                            enabled = !(isLive && mode == ScreenScaleMode.MATCH_SOURCE),
                            label = { Text(mode.label, fontSize = 12.sp) },
                            border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(
                                enabled = !(isLive && mode == ScreenScaleMode.MATCH_SOURCE),
                                selected = isSelected
                            ),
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
                            modifier = Modifier.testTag("quality_scale_mode_${mode.id.lowercase()}")
                        )
                    }
                }
            }

            Text(
                text = selectedScaleMode.description,
                color = colors.textMuted,
                fontSize = 12.sp
            )

            if (selectedScaleMode == ScreenScaleMode.CROP) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.warningOrange.copy(alpha = 0.14f))
                        .border(1.dp, colors.warningOrange.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .padding(10.dp)
                        .testTag("quality_crop_warning"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = "Crop Warning",
                        tint = colors.warningOrange,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isVertical) {
                            "Left/right edges crop to fill 9:16. Pan horizontally in Studio."
                        } else {
                            "Edges may be cropped in Fill Screen mode."
                        },
                        color = colors.warningOrange,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            KuSectionLabel(title = "FRAME RATE (FPS)", accent = KuAccent.EMERALD_TEAL)

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilterChip(
                    selected = selectedFps == 30,
                    onClick = { selectedFps = 30 },
                    enabled = !isLive,
                    label = { Text("30 FPS") },
                    border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(enabled = !isLive, selected = selectedFps == 30),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = when {
                            isTrendy -> colors.trendyPillBg
                            isFresh -> colors.freshPurple
                            else -> colors.primary
                        },
                        selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White,
                        containerColor = if (isFresh || isTrendy) colors.surfaceElevated else Color.Unspecified,
                        labelColor = if (isFresh || isTrendy) colors.textPrimary else Color.Unspecified
                    )
                )
                FilterChip(
                    selected = selectedFps == 60,
                    onClick = { selectedFps = 60 },
                    enabled = !isLive,
                    label = { Text("60 FPS Smooth") },
                    border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(enabled = !isLive, selected = selectedFps == 60),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = when {
                            isTrendy -> colors.trendyPillBg
                            isFresh -> colors.freshPurple
                            else -> colors.primary
                        },
                        selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White,
                        containerColor = if (isFresh || isTrendy) colors.surfaceElevated else Color.Unspecified,
                        labelColor = if (isFresh || isTrendy) colors.textPrimary else Color.Unspecified
                    )
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            val isColorful = KuTheme.isColorful
            val snappedBitrateKbps = (snapMbpsToHalf(bitrateMbpsSlider) * 1000f).roundToInt()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                KuSectionLabel(title = "TARGET VIDEO BITRATE", accent = KuAccent.AMBER_GOLD)
                Text(
                    text = formatBitrate(snappedBitrateKbps),
                    color = when {
                        isTrendy -> colors.trendyAccentBlue
                        isFresh -> colors.freshBlue
                        isColorful -> KuAccent.CYAN_BLUE.start
                        else -> colors.primary
                    },
                    style = KuMonoMetricStyle.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold),
                    modifier = Modifier.testTag("quality_bitrate_label")
                )
            }

            KuStyledSlider(
                value = bitrateMbpsSlider,
                onValueChange = { bitrateMbpsSlider = snapMbpsToHalf(it) },
                enabled = !isLive,
                valueRange = 1f..20f,
                steps = 37,
                accentColor = colors.freshPurple,
                defaultThumbColor = if (isColorful) KuAccent.PURPLE_MAGENTA.start else colors.primary,
                defaultActiveTrackColor = if (isColorful) KuAccent.PURPLE_MAGENTA.start else colors.primary,
                modifier = Modifier.testTag("quality_bitrate_slider")
            )

            Text(
                text = "Keep bitrate under 70% of your upload speed.",
                color = colors.textMuted,
                fontSize = 12.sp,
                modifier = Modifier.testTag("quality_bitrate_tip")
            )

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = {
                    if (!isLive || selectedScaleMode != ScreenScaleMode.MATCH_SOURCE) {
                        onSelectScaleMode(selectedScaleMode)
                    }
                    if (!isLive) {
                        onSaveQuality(selectedRes, "LANDSCAPE", selectedFps, snappedBitrateKbps)
                    }
                    onBack()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTrendy) 58.dp else 52.dp)
                    .then(
                        when {
                            isFresh -> Modifier.freshPrimaryButton(colors.freshPurple, cornerRadius = 16.dp)
                            isColorful -> Modifier.clip(RoundedCornerShape(14.dp)).background(kuPrimaryCtaBrush())
                            else -> Modifier
                        }
                    )
                    .testTag("save_quality_button"),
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
                Text("Apply Quality Preset", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}

@Composable
fun QualityOptionCard(
    title: String,
    description: String,
    isSelected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val colors = KuTheme.colors
    val cardCorner = when {
        KuTheme.isTrendy -> 24.dp
        KuTheme.isFresh -> 20.dp
        else -> 16.dp
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (enabled) {
                    Modifier.kuAccentCard(KuAccent.PURPLE_MAGENTA, cornerRadius = cardCorner, selected = isSelected)
                } else {
                    Modifier
                        .clip(RoundedCornerShape(cardCorner))
                        .background(colors.surface.copy(alpha = 0.5f))
                        .border(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) colors.primary else colors.border,
                            shape = RoundedCornerShape(cardCorner)
                        )
                }
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (enabled) colors.textPrimary else colors.textMuted,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
            Text(text = description, color = colors.textMuted, fontSize = 11.sp)
        }
        if (isSelected) {
            Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = colors.primary)
        }
    }
}
