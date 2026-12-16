# 模型文件目录

本目录下的模型文件不提交到仓库（见 `.gitignore`）。

| 文件 | 用途 | 获取方式 |
| --- | --- | --- |
| `yolov8n.onnx` | CPU 推理（ONNX Runtime） | 运行 `scripts/fetch-models.sh` |
| `yolov8n_rk3568.rknn` | RK3568 NPU 推理（INT8） | 按 `docs/rknn-integration.md` 用 rknn-toolkit2 转换 |

实机调试时也可以把模型推送到应用外部文件目录，无需重新打包：

```
adb push yolov8n_rk3568.rknn /sdcard/Android/data/cn.vvip.occupancytracker/files/models/
```

YOLOv8 权重源自 Ultralytics，许可证为 AGPL-3.0，商用前需确认授权方式。
