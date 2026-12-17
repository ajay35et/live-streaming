package com.zerolag.livestudio.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.theme.KuTheme

fun Modifier.shimmer(enabled: Boolean = true): Modifier = composed {
    if (!enabled) return@composed this
    val colors = KuTheme.colors
    if (KuTheme.reducedMotion) {
        return@composed background(colors.shimmerBase)
    }
    val transition = rememberInfiniteTransition(label = "skeleton_shimmer")
    val translateAnim by transition.animateFloat(
        initialValue = -300f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "skeleton_shimmer_offset"
    )
    val shimmerMid = if (KuTheme.isColorful) {
        colors.accentSoft.copy(alpha = if (colors.isDark) 0.7f else 0.85f)
    } else {
        colors.shimmerHighlight
    }
    val brush = Brush.linearGradient(
        colors = listOf(
            colors.shimmerBase,
            shimmerMid,
            colors.shimmerBase
        ),
        start = Offset(translateAnim, translateAnim * 0.4f),
        end = Offset(translateAnim + 320f, translateAnim * 0.4f + 160f)
    )
    background(brush)
}

@Composable
fun SkeletonBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(10.dp)
) {
    Box(
        modifier = modifier
            .clip(shape)
            .shimmer()
    )
}

@Composable
fun HomeDashboardSkeleton(
    paddingValues: PaddingValues,
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(paddingValues)
            .padding(horizontal = 16.dp)
            .testTag("home_skeleton"),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Spacer(modifier = Modifier.height(6.dp))

        // Main Go Live hero card skeleton
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(colors.surface)
                .border(1.dp, colors.border, RoundedCornerShape(20.dp))
                .padding(20.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SkeletonBox(modifier = Modifier.width(120.dp).height(14.dp))
                    SkeletonBox(modifier = Modifier.width(90.dp).height(14.dp))
                }
                SkeletonBox(
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(14.dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SkeletonBox(modifier = Modifier.width(110.dp).height(14.dp))
                    SkeletonBox(modifier = Modifier.width(86.dp).height(14.dp))
                }
            }
        }

        // Quick shortcuts 2x2 grid skeleton
        SkeletonBox(modifier = Modifier.width(110.dp).height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HomeToolCardSkeleton(modifier = Modifier.weight(1f))
            HomeToolCardSkeleton(modifier = Modifier.weight(1f))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HomeToolCardSkeleton(modifier = Modifier.weight(1f))
            HomeToolCardSkeleton(modifier = Modifier.weight(1f))
        }
        HomeToolCardSkeleton(modifier = Modifier.fillMaxWidth())

        // Stream destination summary skeleton
        SkeletonBox(modifier = Modifier.width(150.dp).height(12.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surface)
                .border(1.dp, colors.border, RoundedCornerShape(14.dp))
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SkeletonBox(modifier = Modifier.size(34.dp), shape = CircleShape)
                Spacer(modifier = Modifier.width(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SkeletonBox(modifier = Modifier.width(130.dp).height(14.dp))
                    SkeletonBox(modifier = Modifier.width(180.dp).height(11.dp))
                }
            }
        }
    }
}

@Composable
private fun HomeToolCardSkeleton(modifier: Modifier = Modifier) {
    val colors = KuTheme.colors
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(16.dp))
            .padding(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SkeletonBox(modifier = Modifier.size(40.dp), shape = CircleShape)
            SkeletonBox(modifier = Modifier.width(88.dp).height(14.dp))
            SkeletonBox(modifier = Modifier.width(70.dp).height(11.dp))
        }
    }
}

@Composable
fun LiveStudioSkeleton(
    paddingValues: PaddingValues,
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(paddingValues)
            .padding(12.dp)
            .testTag("studio_skeleton"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 16:9 Canvas placeholder
        SkeletonBox(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f),
            shape = RoundedCornerShape(14.dp)
        )

        // Quick actions toolbar strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            repeat(4) {
                SkeletonBox(
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(12.dp)
                )
            }
        }

        // Scene selector strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SkeletonBox(modifier = Modifier.width(92.dp).height(34.dp), shape = RoundedCornerShape(18.dp))
            SkeletonBox(modifier = Modifier.width(104.dp).height(34.dp), shape = RoundedCornerShape(18.dp))
            SkeletonBox(modifier = Modifier.width(84.dp).height(34.dp), shape = RoundedCornerShape(18.dp))
        }

        // Active scene layers card skeleton
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surface)
                .border(1.dp, colors.border, RoundedCornerShape(14.dp))
                .padding(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SkeletonBox(modifier = Modifier.width(120.dp).height(14.dp))
                repeat(3) {
                    SkeletonBox(
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(10.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun GeneralSettingsSkeleton(
    paddingValues: PaddingValues,
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(paddingValues)
            .padding(horizontal = 16.dp)
            .testTag("settings_skeleton"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(modifier = Modifier.height(6.dp))
        SkeletonBox(modifier = Modifier.width(140.dp).height(12.dp))
        repeat(6) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surface)
                    .border(1.dp, colors.border, RoundedCornerShape(14.dp))
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SkeletonBox(modifier = Modifier.size(36.dp), shape = RoundedCornerShape(10.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SkeletonBox(modifier = Modifier.width(130.dp).height(14.dp))
                            SkeletonBox(modifier = Modifier.width(190.dp).height(11.dp))
                        }
                    }
                    SkeletonBox(modifier = Modifier.width(42.dp).height(24.dp), shape = RoundedCornerShape(12.dp))
                }
            }
        }
    }
}
