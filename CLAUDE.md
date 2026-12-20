# CLAUDE.md

本文件给在本仓库工作的 AI 助手和新成员看，只写从代码里不容易看出来的约束。

## 项目是什么

Android 边缘终端：单台 RTSP 摄像头 → 本地人体检测 → 每秒一个在场人数 → 每自然分钟上报 60 个数值。单 Activity、单 module、Kotlin + Compose。结构见 `docs/architecture.md`。

## 常用命令

```bash
scripts/fetch-models.sh                # 首次：下载 ONNX 模型和测试图片（不入库）
./gradlew :app:testDebugUnitTest       # 单元测试 + Robolectric UI 测试
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
python3 tools/mock-upstream/mock_upstream.py   # 本地 mock 上游
./dev.sh help                          # 上述命令的统一入口，另有 deploy（构建并安装到 adb 设备）
```

## 不可破坏的语义

- 人数语义：`0` = 确认无人，正整数 = 人数，`null` = 该秒没有有效识别。识别失败、断流、AI 不可用时必须是 `null`，界面显示 `--`，**不能显示或上报 0**。
- 不用上一秒的值填充缺失的秒；不把人数快照累加成“进店人次”。
- 每条分钟记录的 `occupancy_seconds` 恰好 60 个元素。
- 模拟检测器（`FakePersonDetector`）只在 debug 且显式开启时可用，其分钟记录标记为 synthetic 并进入 `EXCLUDED` 状态，任何情况下不得上报。
- 界面状态只来自 `TrackingEngine.state` 这一个 StateFlow，不要为了“好看”伪造摄像头、AI 或服务器的成功状态。

## 安全约束

- 摄像头密码、完整 RTSP 地址、连接 Secret 只能通过 `SecretCipher`（Android Keystore AES-GCM）加密后落盘。
- 日志、异常信息、界面、诊断页不得出现密码、Secret 或带认证信息的 RTSP URL。打印 URL 前用 `redactCredentials`，日志走 `AppLog`。
- 仓库中不得出现真实服务器地址、连接 ID、Secret、设备密码。示例值必须明显是示例（如 `example.invalid`、`dev-secret-not-for-production`）。
- release 构建只允许 HTTPS 上游。
- 不新增权限、不上传或保存图片/视频，除非需求明确要求。

## 上游协议是临时的

`reporting/ProvisionalHttpUpstreamClient` 实现的是本项目自行设计的 `occupancy.provisional.v1`，**不是已存在的生产接口**。文档和注释里不要把它描述成生产接口。换成正式协议时只需要新增一个 `UpstreamClient` 实现，见 `docs/upstream-api.md`。

## 代码约定

- 标识符用英文；注释、文档、测试名用中文。
- 第一版只支持一台摄像头，不要提前做多路抽象。
- NPU 模型输入尺寸（当前 960×544）从 `.rknn` 文件读取；换尺寸时同步修改 `TrackingTuning.streamWidth / streamHeight`，摄像头码流会自动适配。
- ONNX 模型、`librknnrt.so`、测试样例图片都由脚本下载并被 `.gitignore` 忽略，不要提交。例外：`yolov8n_rk3568.rknn` 是一次性转换产物，已入库；重新转换后需与 `librknnrt.so` 版本保持一致。
- UI 以 1920×1080 为设计画布（`TvCanvas`），所有可操作控件必须能用遥控器方向键到达并有清晰焦点样式；改 UI 后跑 `ui/` 下的测试。
- Robolectric 测试里涉及 IO 线程切回主线程的等待，参考 `ConfigScreensTest.awaitCondition`。

## 未验证的部分

RKNN NPU 推理只用独立基准程序在 RK3568 盒子上验证过运行库与模型，应用内端到端没有验证；RK3568 硬解、海康真机码流、厂商系统上的开机自启与保活只做过短时实测，没有长稳验证。修改这些路径时不要假设它们已经工作。清单见 `docs/acceptance-criteria.md`。
