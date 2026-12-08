#!/usr/bin/env bash
# 可选模式：把 Ubuntu ARM64 rootfs 直接塞进 APK，首启完全离线。
# 跑完本脚本 → 重新 Build APK，App 会自动走 installFromAssets()（SessionService 已检测）。
#
# 用法：
#   bash tools/fetch-rootfs.sh              # 用滚动别名（推荐）
#   bash tools/fetch-rootfs.sh pinned       # 用固定 22.04.5，校验值永久不变
#   bash tools/fetch-rootfs.sh <URL>        # 自定义直链
set -euo pipefail

cd "$(dirname "$0")/.."
ASSET_DIR="app/src/main/assets"
ASSET="$ASSET_DIR/rootfs.tar.gz"
mkdir -p "$ASSET_DIR"

BASE="https://mirror.sjtu.edu.cn/ubuntu-cdimage/ubuntu-base/releases/22.04/release/"
FILE="ubuntu-base-22.04-base-arm64.tar.gz"
KNOWN_SHA="6dd67ec02fdc64b5bba4125066462d01e66a2ae14c4c9e571541fba617d7e721"

case "${1:-}" in
  pinned)
    FILE="ubuntu-base-22.04.5-base-arm64.tar.gz"
    KNOWN_SHA="075d4abd2817a5023ab0a82f5cb314c5ec0aa64a9c0b40fd3154ca3bfdae979f"
    URL="$BASE$FILE"
    ;;
  http*)
    URL="$1"
    FILE="${URL##*/}"
    ;;
  *)
    URL="$BASE$FILE"
    ;;
esac

echo "下载：$URL"
curl -fL --retry 3 --connect-timeout 15 -o "$ASSET.tmp" "$URL"

# 优先用镜像站的 SHA256SUMS，拿不到用内置值
EXPECT="$KNOWN_SHA"
if [[ "$URL" == "$BASE"* ]]; then
  SUMS="$(curl -fsL --connect-timeout 10 "$BASE/SHA256SUMS" 2>/dev/null || true)"
  if [[ -n "$SUMS" ]]; then
    HIT="$(printf '%s\n' "$SUMS" | grep -m1 -E "[* ]${FILE}$" | awk '{print $1}' || true)"
    [[ ${#HIT} -eq 64 ]] && EXPECT="$HIT"
  fi
fi

ACTUAL="$(sha256sum "$ASSET.tmp" | awk '{print $1}')"
echo "期望 SHA-256：$EXPECT"
echo "实际 SHA-256：$ACTUAL"
if [[ "$ACTUAL" != "$EXPECT" ]]; then
  echo "校验失败，已删除临时文件" >&2
  rm -f "$ASSET.tmp"
  exit 1
fi

mv "$ASSET.tmp" "$ASSET"
echo
echo "✓ 已放入 $ASSET （$(du -h "$ASSET" | cut -f1)）"
echo "  现在重新 Build APK 即可：首启不联网，直接解包。"
echo "  注意 APK 会增大约 27 MiB；想回到下载模式就删掉这个文件。"
