package com.zerolag.livestudio.ui.components

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.models.PngTuberLayerConfig
import com.zerolag.livestudio.data.models.PngTuberMovementStyle
import com.zerolag.livestudio.data.models.PngTuberProfile
import java.io.File
import kotlin.math.roundToInt

@Composable
fun PngTuberSlotPreview(
    uriOrPath: String,
    isTalking: Boolean = false,
    isBlinking: Boolean = false,
    contentDescription: String = "PNGTuber Avatar",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val canLoadImage = remember(uriOrPath, context) {
        val trimmed = uriOrPath.trim()
        if (trimmed.isEmpty()) {
            false
        } else if (trimmed.startsWith("android.resource://")) {
            val parsed = Uri.parse(trimmed)
            val pkg = parsed.authority?.takeIf { it.isNotBlank() } ?: context.packageName
            val segs = parsed.pathSegments
            val resType = if (segs.size >= 2) segs[0] else "drawable"
            val resName = segs.lastOrNull().orEmpty()
            resName.isNotEmpty() && context.resources.getIdentifier(resName, resType, pkg) != 0
        } else {
            val parsed = Uri.parse(trimmed)
            val scheme = parsed.scheme
            if (scheme.isNullOrEmpty() || scheme == "file") {
                val f = File(parsed.path ?: trimmed)
                f.exists() && f.canRead() && f.length() > 0L
            } else {
                true
            }
        }
    }

    if (canLoadImage) {
        val model = remember(uriOrPath, context) {
            val trimmed = uriOrPath.trim()
            val data: Any = if (trimmed.startsWith("/")) File(trimmed) else trimmed
            ImageRequest.Builder(context)
                .data(data)
                .size(256)
                .crossfade(false)
                .build()
        }
        AsyncImage(
            model = model,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = modifier
        )
    } else {
        VectorPngTuberPreviewCanvas(
            isTalking = isTalking,
            isBlinking = isBlinking,
            modifier = modifier
        )
    }
}

@Composable
fun VectorPngTuberPreviewCanvas(
    isTalking: Boolean,
    isBlinking: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    Canvas(modifier = modifier) {
        val s = minOf(size.width, size.height).coerceAtLeast(16f)
        val cx = size.width / 2f
        val cy = size.height / 2f
        val headR = s * 0.27f
        val headCy = cy - s * 0.04f

        // Talking aura ring
        if (isTalking) {
            drawCircle(
                color = colors.primary.copy(alpha = 0.75f),
                radius = headR * 1.45f,
                center = Offset(cx, headCy),
                style = Stroke(width = (s * 0.03f).coerceAtLeast(1.5f))
            )
        }

        // Hoodie shoulders
        drawRoundRect(
            color = Color(0xFF312E81),
            topLeft = Offset(cx - headR * 1.25f, headCy + headR * 0.6f),
            size = Size(headR * 2.5f, headR * 1.25f),
            cornerRadius = CornerRadius(headR * 0.55f, headR * 0.55f)
        )

        // Headset arch
        drawArc(
            color = Color(0xFF1E1B4B),
            startAngle = 185f,
            sweepAngle = 170f,
            useCenter = false,
            topLeft = Offset(cx - headR * 1.1f, headCy - headR * 1.12f),
            size = Size(headR * 2.2f, headR * 2.1f),
            style = Stroke(width = (headR * 0.22f).coerceAtLeast(2f), cap = StrokeCap.Round)
        )

        // Headset cups
        val cupW = headR * 0.34f
        val cupH = headR * 0.7f
        drawRoundRect(
            color = Color(0xFF22D3EE),
            topLeft = Offset(cx - headR * 1.24f, headCy - cupH * 0.45f),
            size = Size(cupW, cupH),
            cornerRadius = CornerRadius(cupW * 0.5f, cupW * 0.5f)
        )
        drawRoundRect(
            color = Color(0xFF22D3EE),
            topLeft = Offset(cx + headR * 1.24f - cupW, headCy - cupH * 0.45f),
            size = Size(cupW, cupH),
            cornerRadius = CornerRadius(cupW * 0.5f, cupW * 0.5f)
        )

        // Head
        drawCircle(
            color = Color(0xFFFDE68A),
            radius = headR,
            center = Offset(cx, headCy)
        )

        // Hair cap
        drawArc(
            color = Color(0xFF4C1D95),
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(cx - headR * 1.02f, headCy - headR * 1.04f),
            size = Size(headR * 2.04f, headR * 1.02f)
        )

        // Eyes
        val eyeOffsetX = headR * 0.36f
        val eyeY = headCy - headR * 0.04f
        val eyeR = (headR * 0.14f).coerceAtLeast(1.5f)
        val eyeColor = Color(0xFF0F172A)
        if (isBlinking) {
            val sw = (headR * 0.12f).coerceAtLeast(1.5f)
            drawLine(
                color = eyeColor,
                start = Offset(cx - eyeOffsetX - eyeR, eyeY),
                end = Offset(cx - eyeOffsetX + eyeR, eyeY),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
            drawLine(
                color = eyeColor,
                start = Offset(cx + eyeOffsetX - eyeR, eyeY),
                end = Offset(cx + eyeOffsetX + eyeR, eyeY),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
        } else {
            drawCircle(color = eyeColor, radius = eyeR, center = Offset(cx - eyeOffsetX, eyeY))
            drawCircle(color = eyeColor, radius = eyeR, center = Offset(cx + eyeOffsetX, eyeY))
            val glR = eyeR * 0.36f
            drawCircle(color = Color.White, radius = glR, center = Offset(cx - eyeOffsetX - glR * 0.4f, eyeY - glR * 0.4f))
            drawCircle(color = Color.White, radius = glR, center = Offset(cx + eyeOffsetX - glR * 0.4f, eyeY - glR * 0.4f))
        }

        // Mouth
        val mouthY = headCy + headR * 0.42f
        val mouthColor = Color(0xFFBE123C)
        if (isTalking) {
            val mw = headR * 0.3f
            val mh = headR * 0.24f
            drawOval(
                color = mouthColor,
                topLeft = Offset(cx - mw, mouthY - mh * 0.5f),
                size = Size(mw * 2f, mh * 1.5f)
            )
        } else {
            drawLine(
                color = mouthColor,
                start = Offset(cx - headR * 0.24f, mouthY),
                end = Offset(cx + headR * 0.24f, mouthY),
                strokeWidth = (headR * 0.11f).coerceAtLeast(1.5f),
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
fun PngTuberProfilePickerDialog(
    profiles: List<PngTuberProfile>,
    selectedProfileId: String? = null,
    title: String = "Choose PNGTuber Profile",
    onSelectProfile: (PngTuberProfile) -> Unit,
    onCreateNewClick: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KuTheme.colors
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .safeDrawingPadding()
                .then(
                    when {
                        isTrendy -> Modifier.trendyCard(cornerRadius = 26.dp)
                        isFresh -> Modifier.freshCard(cornerRadius = 24.dp)
                        else -> Modifier.kuColorfulBorder(KuAccent.AMBER_GOLD, cornerRadius = 22.dp)
                    }
                )
                .testTag("pngtuber_picker_dialog"),
            shape = RoundedCornerShape(if (isTrendy) 26.dp else if (isFresh) 24.dp else 22.dp),
            color = if (isFresh || isTrendy) Color.Transparent else colors.surface,
            border = if (KuTheme.isColorful || isFresh || isTrendy) null else androidx.compose.foundation.BorderStroke(1.dp, colors.border)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            color = colors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp
                        )
                        Text(
                            text = "Select a voice-reactive avatar for this layer",
                            color = colors.textMuted,
                            fontSize = 12.sp
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onCreateNewClick()
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("pngtuber_picker_create_new")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Create New", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(profiles, key = { it.id }) { profile ->
                        val isSelected = profile.id == selectedProfileId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .kuAccentCard(KuAccent.AMBER_GOLD, cornerRadius = 14.dp, selected = isSelected)
                                .clickable { onSelectProfile(profile) }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag("pngtuber_picker_item_${profile.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.background),
                                contentAlignment = Alignment.Center
                            ) {
                                PngTuberSlotPreview(
                                    uriOrPath = profile.eyesOpenMouthClosedUri,
                                    isTalking = false,
                                    isBlinking = false,
                                    contentDescription = profile.name,
                                    modifier = Modifier.fillMaxSize().padding(4.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = profile.name,
                                    color = colors.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (profile.isBuiltInDefault) "Built-in Default • Gamer Preset" else "Custom 4-State Profile",
                                    color = colors.textMuted,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "Selected",
                                    tint = colors.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Close", color = colors.textMuted)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PngTuberInspectorControls(
    config: PngTuberLayerConfig,
    liveMicLevel: Float,
    activeProfileName: String,
    onUpdateConfig: (PngTuberLayerConfig) -> Unit,
    onSwitchProfileClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    val isTriggered = liveMicLevel >= config.voiceThreshold

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Active Profile row + Switch button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .kuAccentCard(KuAccent.AMBER_GOLD, cornerRadius = 10.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Profile", color = colors.textMuted, fontSize = 10.sp)
                Text(
                    text = activeProfileName,
                    color = colors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = onSwitchProfileClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentSoft,
                    contentColor = colors.primary
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("pngtuber_switch_profile_button")
            ) {
                Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Switch", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Movement Direction selector chips
        Text(
            text = "Movement Direction",
            color = colors.textPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        val isFresh = KuTheme.isFresh
        val isTrendy = KuTheme.isTrendy
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            PngTuberMovementStyle.entries.forEach { style ->
                val selected = config.movementStyle == style
                FilterChip(
                    selected = selected,
                    onClick = { onUpdateConfig(config.copy(movementStyle = style)) },
                    label = { Text(style.label, fontSize = 11.sp) },
                    shape = if (isTrendy) RoundedCornerShape(999.dp) else FilterChipDefaults.shape,
                    border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(enabled = true, selected = selected),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = when {
                            isTrendy -> colors.trendyPillBg
                            isFresh -> colors.freshPurple
                            else -> colors.primary
                        },
                        selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White,
                        containerColor = colors.surfaceElevated,
                        labelColor = colors.textPrimary
                    ),
                    modifier = Modifier.testTag("pngtuber_move_${style.id.lowercase()}")
                )
            }
        }

        // Movement Intensity Slider
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Bounce ${(config.movementIntensity * 100).roundToInt()}%",
                color = colors.textPrimary,
                fontSize = 11.sp,
                modifier = Modifier.width(86.dp)
            )
            KuStyledSlider(
                value = config.movementIntensity,
                onValueChange = { value ->
                    onUpdateConfig(
                        config.copy(
                            movementIntensity = value.coerceIn(
                                PngTuberLayerConfig.MIN_MOVEMENT_INTENSITY,
                                PngTuberLayerConfig.MAX_MOVEMENT_INTENSITY
                            )
                        )
                    )
                },
                valueRange = PngTuberLayerConfig.MIN_MOVEMENT_INTENSITY..PngTuberLayerConfig.MAX_MOVEMENT_INTENSITY,
                accentColor = colors.freshPurple,
                defaultThumbColor = colors.primary,
                defaultActiveTrackColor = colors.primary,
                modifier = Modifier
                    .weight(1f)
                    .testTag("pngtuber_intensity_slider")
            )
        }

        // Voice Sensitivity Threshold Slider + Live Mic Meter with Threshold Marker
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Voice Gate ${(config.voiceThreshold * 100).roundToInt()}%",
                    color = colors.textPrimary,
                    fontSize = 11.sp,
                    modifier = Modifier.width(86.dp)
                )
                KuStyledSlider(
                    value = config.voiceThreshold,
                    onValueChange = { value ->
                        onUpdateConfig(
                            config.copy(
                                voiceThreshold = value.coerceIn(
                                    PngTuberLayerConfig.MIN_VOICE_THRESHOLD,
                                    PngTuberLayerConfig.MAX_VOICE_THRESHOLD
                                )
                            )
                        )
                    },
                    valueRange = PngTuberLayerConfig.MIN_VOICE_THRESHOLD..PngTuberLayerConfig.MAX_VOICE_THRESHOLD,
                    accentColor = colors.freshPink,
                    defaultThumbColor = colors.secondary,
                    defaultActiveTrackColor = colors.secondary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("pngtuber_threshold_slider")
                )
            }

            // Live mic bar scaled to 0..0.40 RMS so speech sensitivity reads clearly
            val meterMax = 0.40f
            val levelFrac = (liveMicLevel / meterMax).coerceIn(0f, 1f)
            val thresholdFrac = (config.voiceThreshold / meterMax).coerceIn(0f, 1f)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (isTriggered) "TALKING" else "IDLE",
                    color = if (isTriggered) colors.success else colors.textMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.width(52.dp)
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(10.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceElevated)
                        .border(1.dp, colors.border, CircleShape)
                        .testTag("pngtuber_mic_meter")
                ) {
                    val meterModifier = when {
                        isTrendy -> Modifier.background(if (isTriggered) colors.trendyAccentGreen else colors.trendyAccentPurple)
                        isFresh -> Modifier.background(if (isTriggered) colors.freshGreen else colors.freshPurple)
                        KuTheme.isColorful -> Modifier.background(
                            Brush.horizontalGradient(
                                listOf(
                                    KuAccent.EMERALD_TEAL.start,
                                    if (isTriggered) KuAccent.AMBER_GOLD.start else KuAccent.CYAN_BLUE.start
                                )
                            )
                        )
                        else -> Modifier.background(if (isTriggered) colors.success else colors.primary)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(levelFrac)
                            .then(meterModifier)
                    )
                    // Threshold marker
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(thresholdFrac)
                    ) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .width(2.dp)
                                .fillMaxHeight()
                                .offset { IntOffset(0, 0) }
                                .background(colors.warningOrange)
                        )
                    }
                }
            }
        }

        // Mirror Horizontal Toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Mirror Horizontal",
                color = colors.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            KuSwitch(
                checked = config.mirrorHorizontal,
                onCheckedChange = { checked ->
                    onUpdateConfig(config.copy(mirrorHorizontal = checked))
                },
                modifier = Modifier.testTag("pngtuber_mirror_switch")
            )
        }
    }
}
