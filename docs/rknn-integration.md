# RKNN（NPU）集成

## 现状

- JNI 层（`app/src/main/cpp/rknn_jni.cpp`）和 `RknnPersonDetector` 已实现，arm64-v8a / armeabi-v7a 可以链接 `librknnrt.so` 编译通过。
- 2026-12-20 在 `rk3568_r` 盒子（Android 11，rknpu 驱动 0.7.2）上用独立基准程序实测：rknn-toolkit2 / `librknnrt.so` **v2.5.0** 可正常初始化并推理，9 个输出的结构与应用后处理一致；640×640 单帧约 **48.5 ms**（含取回 float 输出，与应用内 CPU 推理并行运行时测得）；样例图片 `bus.jpg` 在默认阈值 0.35 下检出 3 人，框位置正常。
- 同一盒子上在应用以 7.5 fps 占用 NPU 的同时测得：640×640 约 67 ms，960×544 约 85 ms，1280×736 约 150 ms。960×544 模型在样例图片上同样检出 3 人。
- 应用内已确认后端为 `RKNN NPU`，768×432 子码流、640×640 模型下推理 7.5 fps（采样上限 8 次/秒）。960×544 模型的应用内表现尚未验证。
- **长时间稳定性、多人场景的准确率尚未验证**，下文“实机验证清单”仍需逐项确认。
- 盒子系统自带的 `/vendor/lib64/librknnrt.so` 是 1.3.0，不能加载 v2.5.0 转换的模型；应用使用 APK 内打包的运行库。
- 没有 NPU 或模型时，应用自动回退到 ONNX Runtime CPU，并在诊断页的“NPU 状态”里写明原因（例如“缺少模型文件 yolov8n_rk3568.rknn”）。不会显示虚假的 NPU 运行状态。

后端选择顺序（`DetectorFactory`）：RKNN NPU → ONNX Runtime CPU → 不可用。模拟检测器只在 debug 且构建时显式开启才参与，且其数据不上报。

## 1. 获取运行库

```bash
scripts/fetch-rknn-runtime.sh
# 默认 v2.5.0；可用 RKNN_TOOLKIT2_REF=<tag> 改版本
```

脚本把 `rknn_api.h` 放到 `app/src/main/cpp/third_party/rknn/include/`，把 `librknnrt.so` 放到 `app/src/main/jniLibs/<abi>/`。两者缺失时原生库按桩实现编译，应用照常构建。运行库是否存在由 Gradle 传给 CMake，后补运行库后直接重新构建即可。

注意：`librknnrt.so` 的版本要与设备固件里的 NPU 驱动（rknpu）版本匹配，也要与转换模型所用的 rknn-toolkit2 版本匹配。版本不匹配是最常见的初始化失败原因。

## 2. 转换模型

```bash
scripts/convert-rknn-model.sh                      # 用 rknn_model_zoo 的 COCO 子集校准
scripts/convert-rknn-model.sh /path/to/calib-jpgs  # 用自备图片校准
```

脚本在 Docker 的 `linux/amd64` 容器里安装 rknn-toolkit2 并转换 `scripts/fetch-models.sh` 下载的同一个 ONNX，输出到 `app/src/main/assets/models/yolov8n_rk3568.rknn`（即下文的放置方式 A）。仓库已带一份用 v2.5.0 和 COCO 子集校准转换好的 960×544 模型，只有更换校准集或版本时才需要重新转换。Apple Silicon 上同样可用（走仿真，约数分钟）。aarch64 版 wheel 只能在 Rockchip 开发板上构建模型，不能用于转换。

要求：

- 目标平台 `rk3568`，INT8 量化。量化校准图片建议替换为实际安装场景的画面。
- 转换工具与运行库版本一致（`RKNN_TOOLKIT2_REF`，两个脚本默认相同）。
- 必须使用 rknn_model_zoo 的导出方式（3 个分支 × box[64] / cls[80] / score_sum[1]，共 9 个输出，输入 640×640 RGB）。应用的后处理按这个结构解码；Ultralytics 原生导出的单输出模型不兼容。
- 输出文件名必须是 `yolov8n_rk3568.rknn`。
- 输入尺寸由 `RKNN_INPUT_SIZE` 指定，默认 `960x544`（宽、高都是 32 的倍数）。应用从模型读取输入尺寸，换尺寸不需要改代码；同时应把 `TrackingTuning.streamWidth / streamHeight` 改成一致的值，让摄像头码流自动适配到同一分辨率。CPU 回退路径固定使用 640×640。

## 3. 放置模型

二选一：

```bash
# A. 打包进 APK
cp yolov8n_rk3568.rknn app/src/main/assets/models/

# B. 推送到设备（优先级高于 APK 内置，便于换模型）
adb push yolov8n_rk3568.rknn /sdcard/Android/data/cn.vvip.occupancytracker/files/models/
```

推送后在诊断页“停止采集”再“启动采集”，或重启应用。

## 4. 实机验证清单

| 检查项 | 期望 |
| --- | --- |
| 诊断页“推理后端” | `RKNN NPU` |
| 诊断页“NPU 状态” | 已启用 |
| 推理帧率 | 与码流帧率一致（采样率 4 次/秒，每秒 3~5 次即满足统计需要） |
| 识别耗时 | 记录实际值（独立基准程序为 48.5 ms，应用内待实测） |
| 检测框 | 与画面中的人对齐，无整体偏移或镜像 |
| 同一画面对比 CPU 路径 | 人数基本一致（INT8 量化可能有个别差异） |
| 连续运行 24 小时 | 无崩溃、无内存增长、帧率稳定 |

排查：

- “RKNN 模型初始化失败（错误码 …）”：核对驱动/运行库/模型三者版本与目标平台。`adb logcat | grep -i rknn` 可看到运行库打印的版本信息。
- 框位置错乱：确认模型为 rknn_model_zoo 导出；JNI 层会查询输出的 NHWC/NCHW 布局并转换，如仍异常请记录 `nativeDescribe` 的输出维度。
- 置信度普遍偏低：检查量化校准集；默认阈值为 0.35（`TrackingTuning`）。

## 尚需实机确认的假设

- 输入以 RGB888 uint8、按模型输入尺寸 letterbox 传入，由运行库完成归一化与量化（独立基准程序已确认，应用内待确认）。
- 输出以 float 取回（`want_float`），反量化由运行库完成（同上）。
- RK3568 的 NPU 只有一个核心，未设置核心掩码。
