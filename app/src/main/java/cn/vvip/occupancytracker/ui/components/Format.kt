package cn.vvip.occupancytracker.ui.components

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 界面文本格式化。 */
object Format {
    private val time = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val dateTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val monthDayTime = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

    fun time(epochMs: Long?, zone: ZoneId = ZoneId.systemDefault()): String =
        epochMs?.let { time.format(Instant.ofEpochMilli(it).atZone(zone)) } ?: "--"

    fun dateTime(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        dateTime.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    fun shortDateTime(epochMs: Long?, zone: ZoneId = ZoneId.systemDefault()): String =
        epochMs?.let { monthDayTime.format(Instant.ofEpochMilli(it).atZone(zone)) } ?: "尚未成功"

    /** 运行时长，如 “2天 03:12:45”。 */
    fun duration(ms: Long?): String {
        if (ms == null || ms < 0) return "--"
        val totalSeconds = ms / 1000
        val days = totalSeconds / 86_400
        val h = (totalSeconds % 86_400) / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        val clock = String.format(Locale.ROOT, "%02d:%02d:%02d", h, m, s)
        return if (days > 0) "${days}天 $clock" else clock
    }

    fun fps(value: Float): String = String.format(Locale.ROOT, "%.1f", value)

    /** 人数显示：有效值至少两位（08），无有效结果显示 “--”。 */
    fun occupancy(value: Int?): String = value?.let { String.format(Locale.ROOT, "%02d", it) } ?: "--"

    /** Secret 脱敏：固定长度圆点，不泄露真实长度与任何字符。 */
    fun maskedSecret(secret: String?): String = if (secret.isNullOrEmpty()) "未配置" else "••••••••"

    fun bytes(value: Long): String = when {
        value < 0 -> "--"
        value >= 1L shl 30 -> String.format(Locale.ROOT, "%.1f GB", value / (1L shl 30).toDouble())
        else -> String.format(Locale.ROOT, "%d MB", value / (1L shl 20))
    }
}
