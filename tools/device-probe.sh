#!/usr/bin/env bash
# PocketVM 换机自检：判断该走 PRoot / QEMU TCG / AVF，以及 16KB 页是否要重编原生库。
# 用法：连上 adb 后执行  bash tools/device-probe.sh  [设备序列号]
set -u
S="${1:-}"
ADB="adb"
[ -n "$S" ] && ADB="adb -s $S"

sh() { $ADB shell "$@" 2>/dev/null | tr -d '\r'; }

echo "========== PocketVM 设备自检 =========="
printf "%-24s %s\n" "型号"        "$(sh getprop ro.product.model)"
printf "%-24s %s\n" "Android"     "$(sh getprop ro.build.version.release)"
printf "%-24s %s\n" "SDK"         "$(sh getprop ro.build.version.sdk)"
printf "%-24s %s\n" "MagicOS/ROM" "$(sh getprop ro.build.version.incremental)"
printf "%-24s %s\n" "内核"        "$(sh uname -r)"
printf "%-24s %s\n" "CPU"         "$(sh getprop ro.board.platform)"
printf "%-24s %s\n" "PAGE_SIZE"   "$(sh getconf PAGE_SIZE)"
echo

echo "--- 虚拟化能力 ---"
FEAT="$(sh 'pm list features | grep -i virtualization')"
printf "%-24s %s\n" "AVF system feature" "${FEAT:-（无）}"
for p in ro.hypervisor.vm.supported ro.hypervisor.protected_vm.supported; do
  printf "%-24s %s\n" "$p" "$(sh getprop $p)"
done
for d in /dev/kvm /dev/gunyah /dev/gzvm; do
  printf "%-24s %s\n" "$d" "$(sh "ls $d 2>/dev/null || echo 不存在")"
done
printf "%-24s %s\n" "vm 工具" "$($ADB shell '/apex/com.android.virt/bin/vm --help >/dev/null 2>&1 && echo 可用 || echo 不可用/无权限')"
echo

echo "--- 判读 ---"
PAGE="$(sh getconf PAGE_SIZE)"
[ "$PAGE" = "16384" ] && echo "[!] 16KB 页：pty_bridge.so、proot 及 rootfs 内二进制都必须用 NDK r28+ 重编/换 16KB 兼容版本" \
                       || echo "[ok] 4KB 页：原生二进制无额外对齐要求"
if [ -z "$FEAT" ]; then
  echo "[=>] 无 AVF：第一版走 PRoot，完整系统后端走 QEMU TCG。"
else
  echo "[=>] 声明了 AVF：再确认 MANAGE_VIRTUAL_MACHINE 权限（第三方 App 正式分发拿不到，需 adb pm grant 或预装）。"
fi
echo
echo "--- 顺带看一眼后台策略 ---"
printf "%-24s %s\n" "max_phantom_processes" "$(sh device_config get activity_manager max_phantom_processes)"
echo "======================================"
