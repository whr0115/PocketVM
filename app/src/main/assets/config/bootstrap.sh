#!/bin/bash
# PocketVM 会话启动后自动执行的一次性初始化（幂等，可反复跑）。
# 由 App 注入到终端：bash /mnt/host/config/bootstrap.sh
#
#   · 首次：apt 装工具链 + Xfce + TigerVNC + websockify，写完成标记
#   · 之后：跳过安装，只把桌面 :1 与 WebSocket 桥重新拉起来
#   · 全程只监听 127.0.0.1，不对外开放
#
# 这个文件由 App 管理，每次启动都会同步覆盖；用户可改的是
# config/start-desktop.sh（端口 / 分辨率 / 桌面环境）。
set -u

CFG=/mnt/host/config
STAMP_CFG="$CFG/BOOTSTRAP_DONE"
STAMP_HOME=/root/.pocketvm_bootstrap_done
LOCK=/tmp/pocketvm-bootstrap.lock

# mkdir 原子锁：防重复注入时两个实例同时 apt。
# 若上次进程被强杀留下陈旧锁，超过 40 分钟就清掉，否则会永远跳过安装。
if ! mkdir "$LOCK" 2>/dev/null; then
  now=$(date +%s 2>/dev/null || echo 0)
  born=$(cat "$LOCK/ts" 2>/dev/null || echo 0)
  if [ $((now - born)) -gt 2400 ]; then
    echo "[bootstrap] 清理陈旧锁，重新执行"
    rm -rf "$LOCK"
    mkdir "$LOCK" 2>/dev/null || exit 0
  else
    echo "[bootstrap] 已有实例在运行，跳过本次"
    exit 0
  fi
fi
date +%s > "$LOCK/ts" 2>/dev/null || true
trap 'rm -rf "$LOCK" 2>/dev/null || true' EXIT

export DEBIAN_FRONTEND=noninteractive
export LANG=C.UTF-8

if [ ! -f "$STAMP_HOME" ] && [ ! -f "$STAMP_CFG" ]; then
  echo "=================================================="
  echo " [1/3] 首次初始化：apt update + 工具链 + 桌面依赖"
  echo "       约 300 MB，请保持联网、别切后台"
  echo "=================================================="
  if ! apt-get update; then
    echo "[bootstrap] ✗ apt update 失败，检查网络/源后重进会话会自动重试"
    rm -f "$STAMP_CFG" 2>/dev/null || true
    date > "$CFG/BOOTSTRAP_FAILED" 2>/dev/null || true
    exit 1
  fi
  if ! apt-get install -y --no-install-recommends \
      build-essential git vim python3 cmake tmux \
      xfce4 xfce4-terminal mousepad thunar \
      tigervnc-standalone-server tigervnc-common dbus-x11 xauth x11-utils \
      fonts-noto-cjk fonts-dejavu-core xterm websockify; then
    echo "[bootstrap] ✗ 依赖安装失败，重进会话会自动重试"
    rm -f "$STAMP_CFG" 2>/dev/null || true
    date > "$CFG/BOOTSTRAP_FAILED" 2>/dev/null || true
    exit 1
  fi
  echo "[2/3] 工具链与桌面依赖已装好（完成标记在最后统一写）"
  # home 标记只用于跳过 apt；CFG 的 DONE 必须等桌面也起来才能写
  date > "$STAMP_HOME" 2>/dev/null || true
else
  echo "[bootstrap] 依赖已装好，跳过安装（标记存在）"
fi

echo "[3/3] 启动桌面与 WebSocket 桥…"
if [ -f "$CFG/start-desktop.sh" ]; then
  if ! bash "$CFG/start-desktop.sh"; then
    echo "[bootstrap] ✗ 桌面脚本执行失败，看上面的报错"
    rm -f "$STAMP_CFG" 2>/dev/null || true
    date > "$CFG/BOOTSTRAP_FAILED" 2>/dev/null || true
    exit 1
  fi
else
  echo "[bootstrap] ⚠ 找不到 start-desktop.sh，桌面未启动"
  rm -f "$STAMP_CFG" 2>/dev/null || true
  date > "$CFG/BOOTSTRAP_FAILED" 2>/dev/null || true
  exit 1
fi

# 无论首次还是复用，都刷新一次标记：App 侧靠它判定流水线完成
rm -f "$CFG/BOOTSTRAP_FAILED" 2>/dev/null || true
date > "$STAMP_CFG" 2>/dev/null || true
date > "$STAMP_HOME" 2>/dev/null || true

echo
echo "=================================================="
echo " [bootstrap] 全部就绪"
echo "   裸 RFB ：127.0.0.1:5901"
echo "   浏览器 ：http://127.0.0.1:6080/"
echo "   脚本   ：$CFG/start-desktop.sh 可直接改"
echo "=================================================="
