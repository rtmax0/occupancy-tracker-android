# 架构说明

## 目标与边界

一台 Android 盒子绑定一台局域网摄像头和一个上游连接，无人值守运行。第一版不做多路摄像头、不做人员跟踪/去重/进出计数、不做云端视频。

## 数据流

```
摄像头 ──RTSP/TCP──> RtspClient ──NAL──> MediaCodecVideoDecoder ──YUV 帧──┐
                                                                         │
                                 ┌───────────────────────────────────────┤
                                 │                                       │
                          LatestFrameSlot（只保留最新一帧）           PreviewHub（预览位图，限帧率）
                                 │                                       │
                          PersonDetector（RKNN NPU / ONNX CPU）          └──> Compose 界面
                                 │ 每次推理一个人数
                          OccupancySampler（每秒取中位数，无样本为 null）
                                 │
                          MinuteAggregator（60 个槽位）
                                 │ 每秒落库
                          Room: minute_records（OPEN → PENDING → UPLOADED / REJECTED / EXCLUDED）
                                 │
                          ReportingService ──HTTPS──> 上游服务器
```

所有环节的状态汇总到 `TrackingEngine.state`（一个 `StateFlow<TrackerState>`），界面、前台通知、诊断页都只读这一个来源。

## 模块（包）

| 包 | 职责 |
| --- | --- |
| `app` | `OccupancyApp`、`AppContainer`（手工依赖组装）、`MainActivity`、`MainViewModel`（页面切换） |
| `service` | `TrackingService`（前台服务）、`TrackingEngine`（编排与唯一状态源）、`LatestFrameSlot`、`PreviewHub` |
| `camera` | `CameraSource` 接口、`RtspCameraSource`（会话 + 重连）、`VideoDecoder`；`camera/rtsp` 为协议实现 |
| `inference` | `PersonDetector` 接口及 RKNN / ONNX / Fake 实现、`YoloPostProcessor`、`FrameConverter`（JNI） |
| `occupancy` | 采样、分钟聚合、`OccupancyRecorder`、`OccupancyRepository` |
| `reporting` | `UpstreamClient` 接口、临时协议实现、`ReportingService`（重试与补报）、`RequestSigner` |
| `data` | Room（`data/local`）、DataStore 配置与加密（`data/settings`） |
| `boot` | `BootReceiver` |
| `diagnostics` | `AppLog`（脱敏 + 限频）、`DeviceInfo` |
| `ui` | `dashboard`、`camera`、`server`、`components`、`theme` |
| `cpp` | `occupancy_frames`（YUV 转换）、`occupancy_rknn`（RKNN JNI） |

## 人数语义

- 每次推理得到一帧的人数；一秒内的多个结果取**下中位数**作为该秒的值。
- 一秒内没有任何有效推理结果（断流、解码失败、AI 不可用、帧过期）→ 该秒为 `null`。
- 不用前一秒的值填充，不把 `null` 写成 0。界面在无有效值时显示 `--`。
- 推理结果超过 3 秒未更新即视为过期；超过 1.5 秒的旧帧不送去推理。
- 秒在结束后延迟约 1.2 秒才关闭，容纳推理耗时。
- 内部一律使用 UTC 纪元秒；上报时 `minute` 字段带设备时区偏移。系统时钟跳变时，受影响的秒保持 `null`，不回写。

## 本地缓存

表 `minute_records` 以 (`server_url`, `connection_id`, `camera_id`, 分钟) 归属每条记录：

- 更换服务器、连接或摄像头后，旧记录不会被发到新的目标。
- 没有服务器配置时采集的记录不会被上报。
- 已完结记录保留 30 天，待上报记录最长保留 60 天。
- 进程被杀或设备重启时，未完成的那一分钟在下次启动时按已有的秒结束并上报，其余秒为 `null`。

## 上报

- 每分钟结束后触发，一批最多 60 条，按时间顺序。
- `record_id` 稳定，重试是幂等的。
- 失败按 5 秒起指数退避，上限 5 分钟；网络恢复或用户点“测试连接”会立即触发。
- 整批被服务器拒绝（4xx）时切换为逐条提交，把坏记录隔离为 `REJECTED`，不阻塞后续数据。
- 401/403 视为认证失败，单独展示，不丢数据。

## 关键设计决策

| 决策 | 原因 | 代价 |
| --- | --- | --- |
| 自写纯 Kotlin RTSP 客户端 + MediaCodec，不引入 FFmpeg | 只需要 RTSP over TCP + H.264/H.265，避免 FFmpeg 的体积、编译链和 LGPL/GPL 合规负担；硬解由芯片厂商的 MediaCodec 提供 | 只支持 TCP 交织传输；非常规的 SDP/打包方式可能需要补充；未在海康真机上验证 |
| 取流前用 ISAPI 自动调整码流分辨率与帧率 | 让码流与模型输入一致，省去缩放并避免现场人工改摄像头配置 | 只支持海康标准路径；失败时按现有码流继续 |
| 处理落后于实时时只解码、跳过画面转换 | 画面与人数必须反映当前时刻；宁可少处理几帧，也不让延迟累积 | 落后期间预览与推理会缺帧，对应的秒可能为 `null` |
| CPU 路径使用 ONNX Runtime | RKNN 模型和实机暂不可得，需要一个真实可用的检测后端，而不是假数据 | APK 体积增大；A55 上预计达不到 5 次/秒 |
| RKNN 与 ONNX 共用 `YoloPostProcessor` | 两条路径输出同构（rknn_model_zoo 的 9 输出 YOLOv8），后处理只维护一份并可在 JVM 上测试 | 依赖模型按 rknn_model_zoo 方式导出 |
| 只保留最新一帧送推理 | 推理慢于视频帧率时不积压、不延迟 | 丢帧（对人数快照无影响） |
| 前台服务（specialUse）+ START_STICKY + 开机广播，不用 WorkManager | 需要持续运行而非周期任务 | 厂商系统可能仍会限制，见部署文档 |
| 手工依赖注入（`AppContainer`） | 单 module、对象很少 | 无 |
| 界面按 1920×1080 画布等比缩放（`TvCanvas`） | 720p / 4K 电视上布局一致 | 不适配竖屏和手机比例 |
| 测试摄像头时暂停正式采集，复用单路连接 | 很多摄像头限制并发 RTSP 会话 | 测试期间的秒为 `null` |

## 已知限制

- debug APK 约 149 MB（三个 ABI 的 ONNX Runtime 与 librknnrt）。量产可只保留 `arm64-v8a`，NPU 稳定后可去掉 ONNX Runtime。
- 解码输出走 ByteBuffer 而非 Surface，预览经 CPU 转换；1080p 主码流负载较高，建议使用子码流。
- 首次进入全屏沉浸模式时，部分系统会弹出一次性的系统提示并抢走焦点。
- wake lock 不设超时（无人值守场景的有意选择，Lint 有对应警告）。
