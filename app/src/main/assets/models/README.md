# 模型文件目录

`yolov8n.onnx` 不提交到仓库（见 `.gitignore`）；`yolov8n_rk3568.rknn` 是一次性转换产物，已入库以简化打包。

| 文件 | 用途 | 获取方式 |
| --- | --- | --- |
| `yolov8n.onnx` | CPU 推理（ONNX Runtime） | 运行 `scripts/fetch-models.sh` |
| `yolov8n_rk3568.rknn` | RK3568 NPU 推理（INT8） | 已入库；重新转换运行 `scripts/convert-rknn-model.sh` |

实机调试时也可以把模型推送到应用外部文件目录，无需重新打包：

```
adb push yolov8n_rk3568.rknn /sdcard/Android/data/cn.vvip.occupancytracker/files/models/
```

YOLOv8 权重源自 Ultralytics，许可证为 AGPL-3.0，商用前需确认授权方式。
