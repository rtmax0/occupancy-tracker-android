# RK3568 设备部署

本文记录部署步骤。开机恢复和看板显示在 RK3568 Android 盒子上验收，其他厂商固件仍需确认。

## 前置条件

- Android 8.0（API 26）及以上，arm64-v8a 或 armeabi-v7a。
- 已开启 adb（USB 或网络）。
- 盒子与摄像头局域网互通；盒子能访问上游服务器（HTTPS）。
- 系统时间正确（建议开启网络对时）。时间错误会导致分钟归属错误和签名校验失败。

## 部署步骤

1. 构建（建议量产时只保留需要的 ABI 并配置 release 签名，当前仓库未配置签名）：
   ```bash
   scripts/fetch-models.sh && scripts/fetch-rknn-runtime.sh
   ./gradlew :app:assembleDebug
   ```
2. 安装：`adb install -r app/build/outputs/apk/debug/app-debug.apk`
3. 如使用 NPU，放置 `.rknn` 模型，见 `docs/rknn-integration.md`。
4. 首次启动应用（必须手动启动一次，否则系统不会向它投递开机广播）：
   `adb shell am start -n cn.vvip.occupancytracker/.app.MainActivity`
5. Android 13+ 会请求通知权限，请允许（前台服务通知）。
6. 用遥控器进入“配置服务器”，填写地址、连接 ID、Secret → 测试连接 → 保存并应用。
7. 进入“配置摄像头”，填写参数 → 测试连接 → 保存并应用。
8. 确认主界面为“正常运行”，等待一个自然分钟，确认“最近成功上报”更新。
9. 现场盒子需要开机显示看板时，按下节设置默认主屏幕。断电重启后确认看板与采集自动恢复（诊断页运行时长重新计时、上游持续收到数据）。

## 开机显示看板

在每台现场盒子上执行一次以下命令。连接多台设备时，在每条 `adb` 命令中用 `-s` 指定目标盒子。

```bash
adb shell cmd package set-home-activity --user 0 cn.vvip.occupancytracker/.app.OccupancyHome
adb shell cmd package resolve-activity --brief --user 0 -a android.intent.action.MAIN -c android.intent.category.HOME
```

最后一条命令应返回本应用的 `.app.OccupancyHome`。Android 会在开机时打开看板，并将本应用作为主屏幕。使用系统设置中的「默认应用 → 主屏幕应用」可切回原桌面。

## 自启动与保活

应用自身已做的：

- 前台服务（类型 specialUse）+ 常驻通知，`START_STICKY`。
- 监听 `BOOT_COMPLETED`、`QUICKBOOT_POWERON`、`MY_PACKAGE_REPLACED`，按上次的运行意图恢复服务（用户在诊断页手动停止后，重启不会自动拉起）。
- 持有 partial wake lock，避免 CPU 休眠。
- 摄像头断流、上游断连均自动重试，不需要人工干预。

普通 APK **无法保证**、需要设备侧配合的：

| 事项 | 处理方式 |
| --- | --- |
| 厂商的自启动管理 / 后台清理白名单 | 在系统设置中把本应用加入白名单；不同固件入口不同 |
| 电池优化 | 设置中对本应用关闭电池优化，或 `adb shell dumpsys deviceidle whitelist +cn.vvip.occupancytracker` |
| 开机后自动显示主界面 | 在现场盒子上将本应用设为默认主屏幕 |
| 进程崩溃或被强杀后的拉起 | `START_STICKY` 通常会重启服务，但被“强行停止”后系统不会再拉起，直到手动启动 |
| 息屏 / HDMI 断开时的行为 | 取决于固件，需实测 |
| 系统级看门狗、定时重启 | 需要系统签名或固件支持，不在本应用范围 |
| 精确的 NPU 驱动版本 | 由固件决定，见 RKNN 文档 |

## 运维

- 诊断页可查看：版本、设备、IP、存储、解码器、推理后端与帧率、上游状态、待上报分钟数、最近错误。
- 日志：`adb logcat -s OccupancyTracker`。日志已脱敏，不含密码、Secret 和带认证信息的 RTSP 地址。
- 本地缓存：已完结记录保留 30 天，待上报记录最长 60 天。长时间无法上报时注意存储空间（诊断页“可用存储”）。
- 升级：`adb install -r` 覆盖安装后服务会自动恢复，配置与缓存保留。卸载会清除配置、密钥和缓存。
- 更换上游服务器或连接 ID 后，旧连接下未上报的数据不会发往新连接。

## 需要实机确认的项目

见 `docs/acceptance-criteria.md` 的“未验证”部分。
