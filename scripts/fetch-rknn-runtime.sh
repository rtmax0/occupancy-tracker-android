#!/usr/bin/env bash
# 下载 Rockchip RKNN Runtime（头文件 + librknnrt.so），来源 airockchip/rknn-toolkit2。
# 文件不入库；缺失时原生库以“未集成 RKNN”模式编译，应用仍可构建并回退到 CPU 推理。
set -euo pipefail
cd "$(dirname "$0")/.."

# 默认固定到在 rk3568_r 盒子（rknpu 驱动 0.7.2）上实测过的版本；模型须用同版本 rknn-toolkit2 转换。
REF="${RKNN_TOOLKIT2_REF:-v2.5.0}"
BASE="https://raw.githubusercontent.com/airockchip/rknn-toolkit2/$REF/rknpu2/runtime/Android/librknn_api"
INC_DIR=app/src/main/cpp/third_party/rknn/include
LIB_DIR=app/src/main/jniLibs
mkdir -p "$INC_DIR" "$LIB_DIR/arm64-v8a" "$LIB_DIR/armeabi-v7a"

fetch() {
  local url="$1" out="$2"
  if [ -s "$out" ]; then echo "已存在: $out"; return; fi
  echo "下载: $url"
  curl -fL --retry 3 -o "$out.part" "$url"
  mv "$out.part" "$out"
}

fetch "$BASE/include/rknn_api.h" "$INC_DIR/rknn_api.h"
fetch "$BASE/arm64-v8a/librknnrt.so" "$LIB_DIR/arm64-v8a/librknnrt.so"
fetch "$BASE/armeabi-v7a/librknnrt.so" "$LIB_DIR/armeabi-v7a/librknnrt.so"
ls -l "$INC_DIR" "$LIB_DIR"/*
