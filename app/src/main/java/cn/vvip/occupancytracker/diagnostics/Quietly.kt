package cn.vvip.occupancytracker.diagnostics

/** 执行可以安全忽略失败的清理类操作（关闭连接、释放资源等）。 */
inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (e: Exception) {
        // 有意忽略：清理失败不影响后续流程
    }
}
