#!/usr/bin/env bash
# 在 Docker（linux/amd64）里用 rknn-toolkit2 把 YOLOv8n ONNX 转成 RK3568 的 INT8 RKNN 模型。
# 输出 app/src/main/assets/models/yolov8n_rk3568.rknn（该文件已入库，重新转换会覆盖它）。
# 用法：scripts/convert-rknn-model.sh [校准图片目录]
#   模型输入尺寸由 RKNN_INPUT_SIZE 指定（宽x高，均为 32 的倍数），默认 960x544。
#   不传目录时下载 rknn_model_zoo 的 COCO 子集（20 张）作校准；现场部署建议换成实际安装场景的画面。
# 注意：aarch64 版 wheel 只能在 Rockchip 开发板上构建模型，因此 Apple Silicon 上也必须走 amd64 仿真。
set -euo pipefail
cd "$(dirname "$0")/.."

REF="${RKNN_TOOLKIT2_REF:-v2.5.0}"
INPUT_SIZE="${RKNN_INPUT_SIZE:-960x544}"
VERSION="${REF#v}"
ONNX=app/src/main/assets/models/yolov8n.onnx
OUT=app/src/main/assets/models/yolov8n_rk3568.rknn
WORK=build/rknn-convert
PKG="https://raw.githubusercontent.com/airockchip/rknn-toolkit2/$REF/rknn-toolkit2/packages/x86_64"
WHEEL="rknn_toolkit2-$VERSION-cp310-cp310-manylinux_2_17_x86_64.manylinux2014_x86_64.whl"

[ -s "$ONNX" ] || { echo "缺少 $ONNX，请先运行 scripts/fetch-models.sh" >&2; exit 1; }
mkdir -p "$WORK/pkg" "$WORK/calib" "$WORK/out"
cp "$ONNX" "$WORK/yolov8n.onnx"

fetch() {
  local url="$1" out="$2"
  if [ -s "$out" ]; then return; fi
  echo "下载: $url"
  curl -fL --retry 3 -o "$out.part" "$url"
  mv "$out.part" "$out"
}

fetch "$PKG/$WHEEL" "$WORK/pkg/$WHEEL"
fetch "$PKG/requirements_cp310.txt" "$WORK/pkg/requirements.txt"

if [ $# -ge 1 ]; then
  cp "$1"/*.jpg "$WORK/calib/"
else
  ZOO="https://raw.githubusercontent.com/airockchip/rknn_model_zoo/main/datasets/COCO"
  fetch "$ZOO/coco_subset_20.txt" "$WORK/coco_subset_20.txt"
  while read -r line || [ -n "$line" ]; do
    name="$(basename "$line")"
    [ -n "$name" ] && fetch "$ZOO/subset/$name" "$WORK/calib/$name"
  done < "$WORK/coco_subset_20.txt"
fi

cat > "$WORK/convert.py" <<'EOF'
import glob
import os
import onnx
from rknn.api import RKNN

width, height = (int(v) for v in os.environ['RKNN_INPUT_SIZE'].lower().split('x'))
images = sorted(glob.glob('/work/calib/*.jpg'))
assert images, '没有校准图片'
with open('/work/dataset.txt', 'w') as f:
    f.write('\n'.join(images) + '\n')

# 下载的 ONNX 固定为 640×640。网络是全卷积的，改写输入尺寸并清掉写死的中间形状即可换输入分辨率。
model = onnx.load('/work/yolov8n.onnx')
dims = model.graph.input[0].type.tensor_type.shape.dim
dims[2].dim_value, dims[3].dim_value = height, width
del model.graph.value_info[:]
for output in model.graph.output:
    for dim in output.type.tensor_type.shape.dim[2:]:
        dim.ClearField('dim_value')
onnx.save(onnx.shape_inference.infer_shapes(model), '/work/resized.onnx')

rknn = RKNN(verbose=False)
# 与 rknn_model_zoo 的 YOLOv8 示例一致：输入 RGB888 uint8，归一化由运行库完成。
rknn.config(mean_values=[[0, 0, 0]], std_values=[[255, 255, 255]], target_platform='rk3568')
assert rknn.load_onnx(model='/work/resized.onnx') == 0
assert rknn.build(do_quantization=True, dataset='/work/dataset.txt') == 0
assert rknn.export_rknn('/work/out/yolov8n_rk3568.rknn') == 0
print('转换完成：输入', width, '×', height, '，校准图片', len(images), '张')
EOF

docker run --rm --platform linux/amd64 -e RKNN_INPUT_SIZE="$INPUT_SIZE" -v "$PWD/$WORK:/work" python:3.10-slim bash -c '
  set -e
  apt-get update -qq >/dev/null && apt-get install -y -qq libgl1 libglib2.0-0 >/dev/null
  pip install -q --no-cache-dir --extra-index-url https://download.pytorch.org/whl/cpu -r /work/pkg/requirements.txt /work/pkg/*.whl
  python /work/convert.py'

cp "$WORK/out/yolov8n_rk3568.rknn" "$OUT"
ls -l "$OUT"
