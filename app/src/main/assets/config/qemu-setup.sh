#!/bin/bash
# PocketVM · QEMU 引擎解包（在 PRoot 容器里执行）
#
# App 侧只有 java.util.zip，解不了 .tar.xz；容器里有完整 GNU tar + apt，
# 所以引擎包的解包交给容器，解完把静态 ELF 由 App 拷回私有目录执行。
#
# 用法： bash /mnt/host/config/qemu-setup.sh <引擎包文件名>
# 完成标记： /mnt/host/qemu/ENGINE_UNPACKED
set -u

HOST=/mnt/host
DL="$HOST/downloads"
OUT="$HOST/qemu"
PKG="${1:-}"

if [ -z "$PKG" ] || [ ! -f "$DL/$PKG" ]; then
  echo "[qemu] ✗ 找不到引擎包：$DL/$PKG"
  exit 1
fi

mkdir -p "$OUT"
rm -f "$OUT/ENGINE_UNPACKED" "$OUT/ENGINE_FAILED"

# tar -J 需要 xz；ubuntu-base 不带，装一次即可（幂等）
if ! tar -Jtf "$DL/$PKG" >/dev/null 2>&1; then
  echo "[qemu] 安装 xz-utils…"
  DEBIAN_FRONTEND=noninteractive apt-get update -qq || true
  DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends xz-utils || {
    echo "[qemu] ✗ 装 xz-utils 失败"
    date > "$OUT/ENGINE_FAILED"
    exit 1
  }
fi

echo "[qemu] 解包 $PKG → $OUT"
if ! tar -xJf "$DL/$PKG" -C "$OUT" --no-same-owner 2>/dev/null; then
  echo "[qemu] ✗ 解包失败（包损坏或格式不对）"
  date > "$OUT/ENGINE_FAILED"
  exit 1
fi

# 固件散在 share/qemu/ 下，统一软链到 qemu/firmware/ 方便 App 找
FW="$OUT/firmware"
mkdir -p "$FW"
find "$OUT" -maxdepth 6 -type f \( \
  -name 'bios-256k.bin' -o -name 'bios.bin' -o -name 'vgabios-cirrus.bin' \
  -o -name 'efi-virtio.rom' -o -name 'kvmvapic.bin' -o -name 'QEMU_EFI.fd' \
  -o -name 'edk2-x86_64-code.fd' \) 2>/dev/null | while read -r f; do
  ln -sf "$f" "$FW/$(basename "$f")" 2>/dev/null || cp -f "$f" "$FW/" 2>/dev/null || true
done

# arm64 virt 预设找 QEMU_EFI.fd；包里常叫 edk2-aarch64-code.fd，补个别名
for n in edk2-aarch64-code.fd edk2-x86_64-code.fd AAVMF_CODE.fd; do
  src=$(find "$OUT" -maxdepth 6 -type f -name "$n" 2>/dev/null | head -1)
  if [ -n "$src" ] && [ ! -e "$FW/QEMU_EFI.fd" ]; then
    ln -sf "$src" "$FW/QEMU_EFI.fd" 2>/dev/null || cp -f "$src" "$FW/QEMU_EFI.fd" 2>/dev/null || true
  fi
done

COUNT=$(find "$OUT" -maxdepth 7 -type f -name 'qemu-system-*' ! -name '*.*' 2>/dev/null | wc -l)
echo "[qemu] 找到 $COUNT 个 qemu-system-* 二进制"

if [ "$COUNT" -lt 1 ]; then
  echo "[qemu] ✗ 包里没有 qemu-system-*，可能下错包了"
  date > "$OUT/ENGINE_FAILED"
  exit 1
fi

# 解出来的二进制要能被 App 复制；统一加可读位
find "$OUT" -maxdepth 7 -type f -name 'qemu-system-*' ! -name '*.*' \
  -exec chmod 755 {} + 2>/dev/null || true

date > "$OUT/ENGINE_UNPACKED"
echo "[qemu] ✓ 解包完成，App 会把二进制安装到私有目录"
