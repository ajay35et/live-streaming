package com.zerolag.livestudio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Brush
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
