package cn.vvip.occupancytracker.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/** 工业监测终端配色：深蓝灰背景，绿/橙/红表达运行状态。 */
object AppColors {
    val Background = Color(0xFF0E1419)
    val Panel = Color(0xFF161E26)
    val PanelRaised = Color(0xFF1E2832)
    val Border = Color(0xFF2A3743)
    val TextPrimary = Color(0xFFE8EEF2)
    val TextSecondary = Color(0xFF93A4B3)
    val Ok = Color(0xFF3DDC84)
    val Warn = Color(0xFFFFA726)
    val Error = Color(0xFFFF5252)
    val Neutral = Color(0xFF7A8B99)
    val Focus = Color(0xFFFFFFFF)
    val Accent = Color(0xFF4FC3F7)
}

/** 状态等级，对应绿 / 橙 / 红 / 灰。 */
enum class Level(val color: Color) {
    OK(AppColors.Ok),
    WARN(AppColors.Warn),
    ERROR(AppColors.Error),
    NEUTRAL(AppColors.Neutral),
}

/** 设计画布尺寸：所有界面按 1920×1080 设计。 */
const val DESIGN_WIDTH = 1920
const val DESIGN_HEIGHT = 1080

private val colorScheme = darkColorScheme(
    primary = AppColors.Ok,
    onPrimary = Color(0xFF06210F),
    secondary = AppColors.Accent,
    background = AppColors.Background,
    surface = AppColors.Panel,
    onBackground = AppColors.TextPrimary,
    onSurface = AppColors.TextPrimary,
    error = AppColors.Error,
    outline = AppColors.Border,
)

/**
 * 电视画布：把任意分辨率与像素密度的屏幕统一映射为 1920×1080 的设计画布（等比缩放、居中）。
 * 720p、1080p、4K 电视上的布局与字号比例因此完全一致，适合 2～4 米外观看。
 */
@Composable
fun TvCanvas(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colorScheme) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().background(AppColors.Background),
            contentAlignment = Alignment.Center,
        ) {
            val scale = minOf(
                constraints.maxWidth / DESIGN_WIDTH.toFloat(),
                constraints.maxHeight / DESIGN_HEIGHT.toFloat(),
            ).coerceAtLeast(0.1f)
            CompositionLocalProvider(LocalDensity provides Density(density = scale, fontScale = 1f)) {
                Box(modifier = Modifier.requiredSize(DESIGN_WIDTH.dp, DESIGN_HEIGHT.dp)) {
                    content()
                }
            }
        }
    }
}
