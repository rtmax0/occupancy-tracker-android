#!/usr/bin/env bash
# 开发常用命令的统一入口。用法：./dev.sh <子命令> [参数]，不带参数时显示帮助。
set -euo pipefail
cd "$(dirname "$0")"

APP_ID=cn.vvip.occupancytracker
APK=app/build/outputs/apk/debug/app-debug.apk

usage() {
  cat <<'EOF'
用法：./dev.sh <子命令> [参数]

  setup                 下载 ONNX 模型、测试图片和 RKNN 运行库（首次执行）
  convert-model [目录]  用 Docker 转换 RKNN 模型，可选传入校准图片目录
  test                  单元测试 + Robolectric 界面测试
  lint                  Android Lint
  build                 构建 debug APK
  check                 test + lint + build
  clean                 清理构建产物（含原生构建缓存）
  devices               列出已连接的 adb 设备
  deploy [选项]         构建 debug APK，安装到 adb 设备并启动
      -s <序列号>         指定设备；连接多台时必须指定（也可用环境变量 ANDROID_SERIAL）
      --skip-build        不重新构建，直接安装现有 APK
      --reinstall         先卸载再安装。会清除设备上的摄像头绑定、加密凭据和本地缓存，
                          仅在签名不一致且确认可以丢弃数据时使用
  logcat [-s <序列号>]  查看应用日志（已脱敏）
  mock [参数]           启动本地 mock 上游，参数透传给 mock_upstream.py
EOF
}

die() { echo "错误：$*" >&2; exit 1; }

# 确定目标设备：显式指定 > 唯一在线设备；多台在线时要求指定。
pick_device() {
  local wanted="${1:-${ANDROID_SERIAL:-}}" online
  online="$(adb devices | awk 'NR > 1 && $2 == "device" { print $1 }')"
  if [ -n "$wanted" ]; then
    echo "$online" | grep -Fxq "$wanted" || die "设备 $wanted 不在线。在线设备：${online:-无}"
    echo "$wanted"
    return
  fi
  [ -n "$online" ] || die "没有在线的 adb 设备"
  [ "$(echo "$online" | wc -l)" -eq 1 ] || die "连接了多台设备，请用 -s 指定：
$online"
  echo "$online"
}

deploy() {
  local serial="" skip_build=false reinstall=false device output
  while [ $# -gt 0 ]; do
    case "$1" in
      -s) [ $# -ge 2 ] || die "-s 后需要设备序列号"; serial="$2"; shift 2 ;;
      --skip-build) skip_build=true; shift ;;
      --reinstall) reinstall=true; shift ;;
      *) die "未知参数：$1" ;;
    esac
  done
  device="$(pick_device "$serial")"
  echo "目标设备：$device"
  $skip_build || ./gradlew :app:assembleDebug
  [ -f "$APK" ] || die "找不到 $APK"
  if $reinstall; then
    echo "卸载现有应用（设备上的绑定、凭据和缓存将被清除）"
    adb -s "$device" uninstall "$APP_ID" || true
  fi
  if ! output="$(adb -s "$device" install -r "$APK" 2>&1)"; then
    echo "$output" >&2
    if echo "$output" | grep -q INSTALL_FAILED_UPDATE_INCOMPATIBLE; then
      die "设备上已安装的应用签名与本机不一致，无法覆盖安装。
改用原签名密钥构建；或确认可以丢弃设备上的绑定、凭据和缓存后执行 ./dev.sh deploy --reinstall"
    fi
    exit 1
  fi
  echo "$output"
  adb -s "$device" shell am start -n "$APP_ID/.app.MainActivity"
}

cmd="${1:-help}"
[ $# -gt 0 ] && shift
case "$cmd" in
  setup) scripts/fetch-models.sh; scripts/fetch-rknn-runtime.sh ;;
  convert-model) scripts/convert-rknn-model.sh "$@" ;;
  test) ./gradlew :app:testDebugUnitTest "$@" ;;
  lint) ./gradlew :app:lintDebug "$@" ;;
  build) ./gradlew :app:assembleDebug "$@" ;;
  check) ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug "$@" ;;
  clean) ./gradlew clean; rm -rf app/.cxx ;;
  devices) adb devices -l ;;
  deploy) deploy "$@" ;;
  logcat)
    serial=""
    if [ "${1:-}" = "-s" ]; then [ $# -ge 2 ] || die "-s 后需要设备序列号"; serial="$2"; fi
    adb -s "$(pick_device "$serial")" logcat -s OccupancyTracker
    ;;
  mock) python3 tools/mock-upstream/mock_upstream.py "$@" ;;
  help|-h|--help) usage ;;
  *) usage >&2; exit 1 ;;
esac
