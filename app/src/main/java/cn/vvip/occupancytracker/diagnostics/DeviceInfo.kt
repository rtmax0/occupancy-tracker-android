package cn.vvip.occupancytracker.diagnostics

import android.os.Build
import android.os.StatFs
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

/** 设备基础诊断信息。 */
object DeviceInfo {
    val androidVersion: String get() = "Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）"
    val model: String get() = "${Build.MANUFACTURER} ${Build.MODEL}"
    val abis: String get() = Build.SUPPORTED_ABIS.joinToString(", ")

    /** 当前局域网 IPv4 地址；优先有线网卡。无网络时返回 null。 */
    fun lanIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .sortedBy { if (it.name.startsWith("eth")) 0 else 1 }
            .flatMap { nif -> nif.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.hostAddress
    } catch (e: Exception) {
        null
    }

    fun freeBytes(dir: File): Long = try {
        StatFs(dir.path).availableBytes
    } catch (e: Exception) {
        -1
    }
}
