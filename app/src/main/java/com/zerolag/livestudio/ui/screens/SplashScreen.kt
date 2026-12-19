package com.zerolag.livestudio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.ui.components.HomeDashboardSkeleton
import com.zerolag.livestudio.ui.components.KuBrandMark
import com.zerolag.livestudio.ui.components.SkeletonBox
import com.zerolag.livestudio.ui.components.kuBottomBarInsets
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets
import kotlinx.coroutines.delay

@Composable
fun SplashScreen(
    onSplashFinished: () -> Unit
) {
    val colors = KuTheme.colors
    LaunchedEffect(Unit) {
        delay(650L)
        onSplashFinished()
    }

    if (KuTheme.isTrendy) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .drawBehind {
                    drawCircle(
                        color = colors.trendyGreen,
                        radius = 150.dp.toPx(),
                        center = Offset(size.width * 0.88f, size.height * 0.14f)
                    )
                    drawCircle(
                        color = colors.trendyLilac,
                        radius = 100.dp.toPx(),
                        center = Offset(size.width * 0.12f, size.height * 0.86f)
                    )
                }
                .windowInsetsPadding(kuSafeScreenInsets())
                .testTag("splash_screen"),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.testTag("splash_skeleton")
            ) {
                Box(
                    modifier = Modifier
                        .size(92.dp)
                        .clip(RoundedCornerShape(28.dp))
                        .background(colors.trendyPillBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "KU LIVE Logo",
                        tint = colors.trendyPillContent,
                        modifier = Modifier.size(52.dp)
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "KU LIVE",
                        color = colors.textPrimary,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 28.sp,
                        letterSpacing = 0.6.sp
                    )
                    Text(
                        text = "Broadcast Studio",
                        color = colors.textMuted,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
        return
    }

    if (KuTheme.isFresh) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.freshHeaderPurple)
                .drawBehind {
                    drawCircle(
                        color = colors.freshYellow.copy(alpha = 0.92f),
                        radius = 120.dp.toPx(),
                        center = Offset(size.width * 0.90f, size.height * 0.14f)
                    )
                    drawCircle(
                        color = colors.freshPurpleSoft.copy(alpha = 0.65f),
                        radius = 75.dp.toPx(),
                        center = Offset(size.width * 0.12f, size.height * 0.84f)
                    )
                }
                .windowInsetsPadding(kuSafeScreenInsets())
                .testTag("splash_screen"),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.testTag("splash_skeleton")
            ) {
                Box(
                    modifier = Modifier
                        .size(92.dp)
                        .shadow(16.dp, RoundedCornerShape(26.dp), clip = false)
                        .clip(RoundedCornerShape(26.dp))
                        .background(Color.White),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "KU LIVE Logo",
                        tint = colors.freshPurple,
                        modifier = Modifier.size(54.dp)
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "KU LIVE",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 28.sp,
                        letterSpacing = 1.sp
                    )
                    Text(
                        text = "Broadcast Studio",
                        color = Color.White.copy(alpha = 0.82f),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
        return
    }

    Scaffold(
        topBar = {
            Column(modifier = Modifier.fillMaxWidth().background(colors.background)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.background)
                        .windowInsetsPadding(kuTopBarInsets())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        KuBrandMark(size = 36.dp)
                        Column {
                            Text(
                                text = "KU LIVE",
                                color = colors.textPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 16.sp,
                                letterSpacing = 0.6.sp
                            )
                            SkeletonBox(modifier = Modifier.width(88.dp).height(10.dp))
                        }
                    }
                    SkeletonBox(modifier = Modifier.width(68.dp).height(26.dp), shape = RoundedCornerShape(13.dp))
                }
                if (KuTheme.isColorful) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        KuAccent.PINK_ROSE.start,
                                        KuAccent.PURPLE_MAGENTA.end,
                                        KuAccent.CYAN_BLUE.start
                                    )
                                )
                            )
                    )
                }
            }
        },
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface)
                    .windowInsetsPadding(kuBottomBarInsets())
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(4) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SkeletonBox(modifier = Modifier.size(24.dp), shape = CircleShape)
                        SkeletonBox(modifier = Modifier.width(42.dp).height(10.dp))
                    }
                }
            }
        },
        containerColor = colors.background,
        contentWindowInsets = kuSafeScreenInsets(),
        modifier = Modifier
            .fillMaxSize()
            .testTag("splash_screen")
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("splash_skeleton")
        ) {
            HomeDashboardSkeleton(paddingValues = paddingValues)
        }
    }
}
