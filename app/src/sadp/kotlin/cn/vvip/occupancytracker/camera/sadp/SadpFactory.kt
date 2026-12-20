package cn.vvip.occupancytracker.camera.sadp

import android.os.Build
import com.hikvision.sadp.DeviceFindCallBack_V40
import com.hikvision.sadp.Sadp
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

fun createSadpClient(): SadpClient? =
    if (Build.SUPPORTED_ABIS.firstOrNull() in listOf("arm64-v8a", "armeabi-v7a")) AndroidSadpClient() else null

private class AndroidSadpClient : SadpClient {
    private val mutex = Mutex()

    override suspend fun discover(): List<SadpCamera> = withSdk { sdk, cameras ->
        sdk.inquire()
        delay(3_000)
        cameras.values.sortedBy { it.serial }
    }

    override suspend fun activate(camera: SadpCamera, password: String): SadpCamera = withSdk { sdk, cameras ->
        sdk.inquire()
        val selected = withTimeoutOrNull(5_000) {
            while (cameras[camera.serial] == null) delay(100)
            cameras.getValue(camera.serial)
        } ?: throw SadpException("找不到所选摄像头，请检查网线后重试")
        if (!selected.activated && sdk.SADP_ActivateDevice(selected.serial, password) != 1) {
            val code = sdk.SADP_GetLastError()
            if (code != Sadp.SADP_HAS_ACTIVATED) throw SadpException("海康摄像头激活失败（SADP $code）")
        }
        withTimeoutOrNull(12_000) {
            var activated = cameras[camera.serial]?.takeIf { it.activated }
            while (activated == null) {
                sdk.inquire()
                delay(1_200)
                activated = cameras[camera.serial]?.takeIf { it.activated }
            }
            activated
        } ?: throw SadpException("未能确认激活状态，请重新搜索后继续绑定")
    }

    private suspend fun <T> withSdk(
        action: suspend (Sadp, ConcurrentHashMap<String, SadpCamera>) -> T,
    ): T = mutex.withLock {
        withContext(Dispatchers.IO) {
            val sdk = try {
                Sadp.getInstance()
            } catch (_: LinkageError) {
                throw SadpException("此盒子无法加载海康 SADP SDK")
            }
            val cameras = ConcurrentHashMap<String, SadpCamera>()
            val callback = DeviceFindCallBack_V40 { value ->
                val info = value?.struSadpDeviceInfo ?: return@DeviceFindCallBack_V40
                val serial = info.szSerialNO.sdkString()
                val host = info.szIPv4Address.sdkString()
                val model = info.szDevDesc.sdkString()
                if (serial.isNotEmpty() && host.isNotEmpty() && CAMERA_PREFIXES.any(model::startsWith)) {
                    when (info.iResult) {
                        Sadp.SADP_ADD, Sadp.SADP_UPDATE -> {
                            // SDK 用 0 表示已激活，和 SADP 报文中的布尔值方向相反。
                            cameras[serial] = SadpCamera(serial, model, host, info.byActivated.toInt() == 0)
                        }
                        Sadp.SADP_DEC -> cameras.remove(serial)
                    }
                }
            }
            if (!sdk.SADP_Start_V40(callback)) {
                throw SadpException("无法启动海康设备发现（SADP ${sdk.SADP_GetLastError()}）")
            }
            try {
                action(sdk, cameras)
            } finally {
                sdk.SADP_Stop()
            }
        }
    }

    private fun Sadp.inquire() {
        if (SADP_SendInquiry() != 1) throw SadpException("无法搜索海康摄像头（SADP ${SADP_GetLastError()}）")
    }

    private fun ByteArray.sdkString(): String = decodeToString(endIndex = indexOf(0).let { if (it < 0) size else it }).trim()

    private companion object {
        val CAMERA_PREFIXES = listOf("DS-2DE", "DS-2CD", "DS-2DC", "DS-2PT", "DS-IPC")
    }
}
