#!/usr/bin/env bash
# 下载 CPU 推理所需的 YOLOv8n ONNX 模型（来自 airockchip/rknn_model_zoo 提供的导出版本）
# 以及单元测试使用的示例图片。文件不入库，见 .gitignore。
# 注意：YOLOv8 权重源自 Ultralytics，许可证为 AGPL-3.0，商用前需确认授权。
set -euo pipefail
cd "$(dirname "$0")/.."

MODEL_DIR=app/src/main/assets/models
SAMPLE_DIR=app/src/test/resources/samples
mkdir -p "$MODEL_DIR" "$SAMPLE_DIR"

fetch() {
  local url="$1" out="$2"
  if [ -s "$out" ]; then echo "已存在: $out"; return; fi
  echo "下载: $url"
  curl -fL --retry 3 -o "$out.part" "$url"
  mv "$out.part" "$out"
}

fetch "https://ftrg.zbox.filez.com/v2/delivery/data/95f00b0fc900458ba134f8b180b3f7a1/examples/yolov8/yolov8n.onnx" "$MODEL_DIR/yolov8n.onnx"
fetch "https://raw.githubusercontent.com/airockchip/rknn_model_zoo/main/examples/yolov8/model/bus.jpg" "$SAMPLE_DIR/bus.jpg"
ls -l "$MODEL_DIR" "$SAMPLE_DIR"
