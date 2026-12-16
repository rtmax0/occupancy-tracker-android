package cn.vvip.occupancytracker.diagnostics

import android.os.SystemClock
import android.util.Log
import cn.vvip.occupancytracker.camera.rtsp.redactCredentials
import java.util.concurrent.ConcurrentHashMap

/**
 * 统一日志出口：自动去除 URL 中的凭据，并支持按 key 限频，
 * 避免长期运行时每帧、每秒重复输出。调用方不得把密码、Secret 拼入日志内容。
 */
object AppLog {
    private const val TAG = "OccupancyTracker"
    private val lastLogged = ConcurrentHashMap<String, Long>()

    fun i(message: String) {
        quietly { Log.i(TAG, redactCredentials(message)) }
    }

    fun w(message: String, error: Throwable? = null) {
        val text = redactCredentials(message + (error?.let { "：${it.javaClass.simpleName}" } ?: ""))
        quietly { Log.w(TAG, text) }
    }

    /** 同一 [key] 在 [minIntervalMs] 内最多输出一次。 */
    fun limited(key: String, minIntervalMs: Long = 60_000, message: () -> String) {
        val now = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(System.nanoTime() / 1_000_000)
        val last = lastLogged[key]
        if (last != null && now - last < minIntervalMs) return
        lastLogged[key] = now
        i(message())
    }
}
