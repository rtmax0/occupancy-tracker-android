# RKNN（NPU）集成

## 现状

- JNI 层（`app/src/main/cpp/rknn_jni.cpp`）和 `RknnPersonDetector` 已实现，arm64-v8a / armeabi-v7a 可以链接 `librknnrt.so` 编译通过。
- **没有在 RK3568 实机上运行过**，也没有可用的 `.rknn` 模型文件（转换需要 rknn-toolkit2 和 x86 Linux 环境）。因此 NPU 路径目前是“已编码、未验证”。
- 没有 NPU 或模型时，应用自动回退到 ONNX Runtime CPU，并在诊断页的“NPU 状态”里写明原因（例如“缺少模型文件 yolov8n_rk3568.rknn”）。不会显示虚假的 NPU 运行状态。

后端选择顺序（`DetectorFactory`）：RKNN NPU → ONNX Runtime CPU → 不可用。模拟检测器只在 debug 且构建时显式开启才参与，且其数据不上报。

## 1. 获取运行库

```bash
scripts/fetch-rknn-runtime.sh
# 可用 RKNN_TOOLKIT2_REF=<tag> 固定版本
```

脚本把 `rknn_api.h` 放到 `app/src/main/cpp/third_party/rknn/include/`，把 `librknnrt.so` 放到 `app/src/main/jniLibs/<abi>/`。两者缺失时原生库按桩实现编译，应用照常构建。

注意：`librknnrt.so` 的版本要与设备固件里的 NPU 驱动（rknpu）版本匹配，也要与转换模型所用的 rknn-toolkit2 版本匹配。版本不匹配是最常见的初始化失败原因。

## 2. 转换模型

在 x86_64 Linux 上使用 rknn-toolkit2 和 rknn_model_zoo 的 YOLOv8 示例：

```bash
# 使用 scripts/fetch-models.sh 下载的同一个 ONNX（rknn_model_zoo 导出格式，9 个输出）
cd rknn_model_zoo/examples/yolov8/python
python convert.py /path/to/yolov8n.onnx rk3568 i8 yolov8n_rk3568.rknn
```

要求：

- 目标平台 `rk3568`，INT8 量化（`i8`）。量化校准图片建议替换为实际安装场景的画面。
- 必须使用 rknn_model_zoo 的导出方式（3 个分支 × box[64] / cls[80] / score_sum[1]，共 9 个输出，输入 640×640 RGB）。应用的后处理按这个结构解码；Ultralytics 原生导出的单输出模型不兼容。
- 输出文件名必须是 `yolov8n_rk3568.rknn`。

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
| 推理帧率 | ≥ 5 fps（目标采样率） |
| 识别耗时 | 记录实际值（预期几十毫秒量级，待实测） |
| 检测框 | 与画面中的人对齐，无整体偏移或镜像 |
| 同一画面对比 CPU 路径 | 人数基本一致（INT8 量化可能有个别差异） |
| 连续运行 24 小时 | 无崩溃、无内存增长、帧率稳定 |

排查：

- “RKNN 模型初始化失败（错误码 …）”：核对驱动/运行库/模型三者版本与目标平台。`adb logcat | grep -i rknn` 可看到运行库打印的版本信息。
- 框位置错乱：确认模型为 rknn_model_zoo 导出；JNI 层会查询输出的 NHWC/NCHW 布局并转换，如仍异常请记录 `nativeDescribe` 的输出维度。
- 置信度普遍偏低：检查量化校准集；默认阈值为 0.35（`TrackingTuning`）。

## 尚需实机确认的假设

- 输入以 RGB888 uint8、640×640 letterbox 传入，由运行库完成归一化与量化。
- 输出以 float 取回（`want_float`），反量化由运行库完成。
- RK3568 的 NPU 只有一个核心，未设置核心掩码。
