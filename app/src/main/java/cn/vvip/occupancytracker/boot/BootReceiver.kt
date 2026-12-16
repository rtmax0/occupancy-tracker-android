package cn.vvip.occupancytracker.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import cn.vvip.occupancytracker.app.OccupancyApp
import cn.vvip.occupancytracker.diagnostics.AppLog
import cn.vvip.occupancytracker.service.TrackingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 开机 / 应用升级后恢复采集。仅当持久化的运行意愿为 true 时启动服务；
 * 配置是否完整由采集引擎自行判断（未完成配置时进入等待配置状态）。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED_ACTIONS) return
        val app = context.applicationContext as? OccupancyApp ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                if (app.container.settings.current().runIntent) {
                    AppLog.i("收到 ${intent.action}，恢复采集服务")
                    TrackingService.start(app)
                }
            } catch (e: Exception) {
                AppLog.w("开机恢复失败", e)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
        )
    }
}
