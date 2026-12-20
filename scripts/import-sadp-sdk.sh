#!/usr/bin/env bash
# 导入海康 Android SADP SDK。SDK 二进制文件不入库。
set -euo pipefail
archive=${1:?用法：scripts/import-sadp-sdk.sh /path/to/HCSadpSDK_Android.zip}
case "$archive" in
  /*) ;;
  *) archive="$(pwd)/$archive" ;;
esac
if [[ ! -f "$archive" ]]; then
  printf '找不到 SDK 压缩包：%s\n' "$archive" >&2
  exit 1
fi
cd "$(dirname "$0")/.."

target=app/sadp-sdk
stage=$(mktemp -d "${TMPDIR:-/tmp}/occupancy-sadp.XXXXXX")
trap 'find "$stage" -depth -delete' EXIT

extract() {
  local entry=$1 destination=$2
  mkdir -p "$(dirname "$stage/$destination")"
  unzip -p "$archive" "$entry" > "$stage/$destination"
  test -s "$stage/$destination"
}

extract '*/ASSadpDemo/app/libs/sadp.jar' sadp.jar
for abi in arm64-v8a armeabi-v7a; do
  for library in libsadp.so libcrypto.so libssl.so; do
    extract "*/ASSadpDemo/app/libs/$abi/$library" "jni/$abi/$library"
  done
done
extract '*/doc/HCSadpSDK_Licenses_android_ios_mac.txt' 'assets/licenses/hikvision-sadp.txt'
mkdir -p "$target"
cp -R "$stage"/. "$target/"
printf '已导入海康 Android SADP SDK 到 %s\n' "$target"
