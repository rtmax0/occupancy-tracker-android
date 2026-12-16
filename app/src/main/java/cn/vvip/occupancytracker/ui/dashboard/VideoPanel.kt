package cn.vvip.occupancytracker.ui.dashboard

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.vvip.occupancytracker.domain.Detection
import cn.vvip.occupancytracker.inference.FitRect
import cn.vvip.occupancytracker.ui.components.ButtonKind
import cn.vvip.occupancytracker.ui.components.Format
import cn.vvip.occupancytracker.ui.components.StatusChip
import cn.vvip.occupancytracker.ui.components.TvButton
import cn.vvip.occupancytracker.ui.theme.AppColors
import cn.vvip.occupancytracker.ui.theme.Level

/** 预览画面来源：最新一帧位图与帧序号（序号变化触发重绘）。 */
class PreviewFrames(val frameSeq: Long = 0, val current: () -> Bitmap? = { null })

/**
 * 实时视频区域：保持原始宽高比居中显示（上下或左右留黑边），
 * 检测框与画面使用同一个目标矩形换算坐标，因此缩放与黑边下都能对齐。
 */
@Composable
fun VideoPanel(
    ui: DashboardUiState,
    frames: PreviewFrames,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onConfigureCamera: (() -> Unit)? = null,
    showBorder: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(if (showBorder) 14.dp else 0.dp)
    val camera = ui.tracker.camera
    val streaming = ui.tracker.running && camera.isStreaming
    val (statusText, statusLevel) = ui.cameraStatus
    val detections = if (streaming) ui.tracker.occupancy.detections else emptyList()

    Box(
        modifier = modifier
            .clip(shape)
            .background(Color.Black)
            .then(
                if (showBorder) Modifier.border(if (focused) 4.dp else 1.dp, if (focused) AppColors.Focus else AppColors.Border, shape)
                else Modifier,
            )
            .then(
                if (onClick != null && streaming) {
                    Modifier.clickable(interactionSource = interaction, indication = null, onClickLabel = "全屏预览", onClick = onClick)
                } else {
                    Modifier
                },
            )
            .testTag("video-panel"),
        contentAlignment = Alignment.Center,
    ) {
        if (streaming) {
            Canvas(Modifier.fillMaxSize()) {
                // 读取帧序号以在新帧到达时重绘。
                frames.frameSeq
                val bitmap = frames.current()
                val srcW = camera.width.takeIf { it > 0 } ?: bitmap?.width ?: 0
                val srcH = camera.height.takeIf { it > 0 } ?: bitmap?.height ?: 0
                val rect = FitRect.fit(srcW, srcH, size.width, size.height)
                if (bitmap != null && !bitmap.isRecycled && rect.width > 0f) {
                    drawImage(
                        image = bitmap.asImageBitmap(),
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(bitmap.width, bitmap.height),
                        dstOffset = IntOffset(rect.left.toInt(), rect.top.toInt()),
                        dstSize = IntSize(rect.width.toInt(), rect.height.toInt()),
                        filterQuality = FilterQuality.Low,
                    )
                }
                drawDetections(detections, rect, 3.dp.toPx())
            }
            Row(
                modifier = Modifier.align(Alignment.TopStart).padding(16.dp)
                    .clip(RoundedCornerShape(8.dp)).background(Color(0xB3000000)).padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                OverlayText("${camera.width}×${camera.height}")
                OverlayText("视频 ${Format.fps(camera.fps)} fps")
                OverlayText("AI ${Format.fps(ui.tracker.detector.inferenceFps)} fps")
            }
            val (detectorText, detectorLevel) = ui.detectorStatus
            if (detectorLevel == Level.ERROR || detectorLevel == Level.WARN) {
                StatusChip(detectorText, detectorLevel, Modifier.align(Alignment.TopEnd).padding(16.dp))
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(40.dp)) {
                StatusChip(statusText, statusLevel, fontSize = 30)
                val detail = when {
                    ui.settings.camera == null && !ui.tracker.trialActive -> "绑定一台局域网摄像头后开始采集"
                    !ui.tracker.running -> "采集服务未运行"
                    camera.errorText != null -> camera.errorText
                    else -> null
                }
                if (detail != null) {
                    Spacer(Modifier.height(18.dp))
                    Text(
                        detail, color = AppColors.TextSecondary, fontSize = 26.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 900.dp),
                    )
                }
                if (ui.settings.camera == null && onConfigureCamera != null) {
                    Spacer(Modifier.height(30.dp))
                    TvButton("配置摄像头", onConfigureCamera, kind = ButtonKind.PRIMARY, height = 76.dp, modifier = Modifier.testTag("video-configure-camera"))
                }
            }
        }
    }
}

@Composable
private fun OverlayText(text: String) {
    Text(text, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Medium)
}

/** 在画面目标矩形内绘制绿色检测框。 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDetections(
    detections: List<Detection>,
    rect: FitRect,
    strokeWidth: Float,
) {
    if (rect.width <= 0f) return
    for (d in detections) {
        drawRect(
            color = AppColors.Ok,
            topLeft = Offset(rect.left + d.left * rect.width, rect.top + d.top * rect.height),
            size = Size((d.right - d.left) * rect.width, (d.bottom - d.top) * rect.height),
            style = Stroke(width = strokeWidth),
        )
    }
}
