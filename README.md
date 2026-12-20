# Occupancy Tracker（在场人数实时监测与上报）

运行于 RK3568 等 Android 盒子的无人值守边缘终端程序：拉取一台局域网网络摄像头的 RTSP 视频流，在设备本地做人体检测，每秒产生一个在场人数，每个自然分钟把 60 个秒级数值批量上报到上游服务器，断网时本地缓存并自动补报。

- Application ID：`cn.vvip.occupancytracker`
- 第一版范围：单台摄像头、单个上游连接、电视横屏界面（遥控器可操作）
- 视频只在本机处理，不上传、不保存图片和视频

## 当前状态

| 能力 | 状态 |
| --- | --- |
| RTSP 拉流（H.264 / H.265，Digest / Basic 认证，自动重连） | 已实现，已在模拟器 + 本地 RTSP 服务器上验证 |
| 人体检测 CPU 路径（YOLOv8n + ONNX Runtime） | 已实现，已验证 |
| 人体检测 NPU 路径（RKNN） | 运行库与模型已在 RK3568 盒子上用独立基准程序验证（单帧约 48.5 ms）；**应用内端到端未验证**。`.rknn` 模型已入库（由 `scripts/convert-rknn-model.sh` 转换） |
| 秒级采样、分钟聚合、本地缓存、断网补报 | 已实现，已验证 |
| 上游接口 | **临时（provisional）协议**，生产接口尚未确定，见 `docs/upstream-api.md` |
| 开机自启动、前台服务保活 | 已实现，已在模拟器验证；厂商定制系统需额外设置，见 `docs/device-deployment.md` |
| 海康 DS-2DE2Q150MW-T/GL2/L 真机联调 | **未验证**（没有实机） |

## 快速开始

环境：JDK 21、Android SDK（compileSdk 37.2、NDK 28.2.13676358、CMake 3.22.1，Gradle 会按需自动下载缺失组件）。

```bash
# 1. 下载模型和 RKNN 运行库（不入库，许可证见下文）
scripts/fetch-models.sh          # yolov8n.onnx + 测试图片
scripts/fetch-rknn-runtime.sh    # rknn_api.h + librknnrt.so（可选，缺失时自动回退到 CPU）

scripts/convert-rknn-model.sh    # 重新转换 yolov8n_rk3568.rknn（可选，需要 Docker；仓库已带一份转换好的）

# 2. 构建与测试
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:assembleDebug     # 产物：app/build/outputs/apk/debug/app-debug.apk

# 3. 安装
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

以上命令也可以通过 `./dev.sh` 执行（`setup`、`test`、`lint`、`build`、`check`、`deploy` 等，`./dev.sh help` 查看全部）。`./dev.sh deploy` 构建并安装到已连接的 adb 设备，连接多台时用 `-s <序列号>` 指定。

`./dev.sh` 的 Gradle 构建优先通过华为云 Maven 镜像解析插件和依赖，官方仓库用于补齐镜像缺失的模块。可以用 `OCCUPANCY_MAVEN_REPOS=official ./dev.sh build` 切回官方仓库。首次解析仍需联网，之后可用 `./dev.sh deploy --offline` 仅依赖本地缓存构建，或用 `./dev.sh deploy --skip-build` 安装已生成的 APK。Gradle Wrapper 和 Android SDK 组件由各自的工具下载。

没有运行 `fetch-models.sh` 时应用仍可构建和启动，但会如实显示“AI 模型加载失败”，人数显示 `--`，不会上报数据；依赖模型的那个单元测试会被跳过。

### 构建参数

| Gradle 属性 | 含义 | 默认 |
| --- | --- | --- |
| `occupancy.defaultServerUrl` | 出厂预置的上游服务器地址 | 空（等待用户配置） |
| `occupancy.allowFakeDetector` | 仅 debug：没有模型时启用模拟检测器，数据标记为 synthetic，**永不上报** | `false` |

示例：`./gradlew :app:assembleRelease -Poccupancy.defaultServerUrl=https://example.invalid`

仓库内没有任何生产服务器地址、连接 ID 或 Secret。release 构建只接受 `https://` 上游地址；debug 构建允许 `http://`，仅用于本地 mock 联调。release 签名尚未配置。

### 本地联调上游

```bash
python3 tools/mock-upstream/mock_upstream.py            # 监听 8787
python3 tools/mock-upstream/mock_upstream.py --fail     # 一律返回 503，验证缓存与补报
```

mock 的默认连接参数是明确标记的开发示例：连接 ID `dev-connection`，Secret `dev-secret-not-for-production`。模拟器里服务器地址填 `http://10.0.2.2:8787`。

## 文档

- `docs/architecture.md`：模块划分、数据流、关键设计决策
- `docs/upstream-api.md`：临时上报协议、mock 用法、需要上游配合的事项
- `docs/camera-setup.md`：海康摄像头设置与 RTSP 配置
- `docs/rknn-integration.md`：RKNN 模型转换、放置与实机验证步骤
- `docs/device-deployment.md`：RK3568 部署、开机自启、保活
- `docs/acceptance-criteria.md`：验收条目与当前验证情况
- `docs/screenshots/`：模拟器上的运行截图

## 许可证与第三方

- YOLOv8 权重源自 Ultralytics，许可证为 **AGPL-3.0**。商用前必须确认授权方式（购买企业授权或更换模型），这是未决风险。
- `librknnrt.so` / `rknn_api.h` 来自 airockchip/rknn-toolkit2，由脚本下载，不入库。
- ONNX Runtime（MIT）、OkHttp、Room、Jetpack Compose 等为 Apache-2.0。
