#!/bin/bash
# 在 PRoot 容器里启动 Xfce 桌面 + TigerVNC，只监听 127.0.0.1。
# 本文件会被复制 /sdcard/PocketVM/config/start-desktop.sh，可直接在手机上改。
#
# App 不绑定任何 VNC 客户端，只提供地址：
#   裸 RFB     127.0.0.1:5901   （任意支持 RFB 3.8 / 无密码的客户端）
#   浏览器页   http://127.0.0.1:6080/   （需要 config/vnc-viewer/ 下的页面，见下）
#
# 如果 /sdcard/PocketVM/config/vnc-viewer/index.html 存在，会顺带起一个
# websockify 桥（RFB ↔ WebSocket），让浏览器里的 JS Viewer 也能连同一个桌面。
# 不放页面就完全不装 websockify、不起桥，行为跟以前一样。
set -e
export DEBIAN_FRONTEND=noninteractive
export LANG=C.UTF-8
export DISPLAY=:1

DESKTOP="${DESKTOP:-xfce}"      # xfce | minimal
GEOM="${GEOM:-1280x720}"
PORT="${PORT:-1}"               # :1 -> 5901
RFB_PORT="590${PORT}"
WS_PORT="${WS_PORT:-6080}"
WS_ENABLE="${WS_ENABLE:-auto}"  # auto | 1 | 0
HOST=127.0.0.1

CFG_DIR="$(cd "$(dirname "$0")" && pwd)"
VIEWER_DIR="${VIEWER_DIR:-${CFG_DIR}/vnc-viewer}"
WS_PID_FILE="/tmp/pocketvm-websockify.pid"

port_busy() { (exec 3<>"/dev/tcp/${HOST}/$1") 2>/dev/null; }

# 要不要起 WebSocket 桥：auto = 页面存在就起
WANT_WS=0
if [ "${WS_ENABLE}" = "1" ] || \
   { [ "${WS_ENABLE}" = "auto" ] && [ -f "${VIEWER_DIR}/index.html" ]; }; then
  WANT_WS=1
fi

need_install=0
command -v Xvnc      >/dev/null 2>&1 || need_install=1
command -v vncpasswd >/dev/null 2>&1 || need_install=1
if [ "$DESKTOP" = "xfce" ]; then
  command -v startxfce4 >/dev/null 2>&1 || need_install=1
else
  command -v openbox >/dev/null 2>&1 || need_install=1
fi
if [ "$WANT_WS" = "1" ] && ! command -v websockify >/dev/null 2>&1; then
  need_install=1
fi

if [ "$need_install" = "1" ]; then
  echo "[桌面] 首次安装，apt update && apt install（约 300 MB，请耐心）…"
  apt-get update
  PKGS="tigervnc-standalone-server tigervnc-common dbus-x11 xauth x11-utils \
        fonts-noto-cjk fonts-dejavu-core xterm"
  if [ "$DESKTOP" = "xfce" ]; then
    PKGS="$PKGS xfce4 xfce4-terminal mousepad thunar"
  else
    PKGS="$PKGS openbox tint2 pcmanfm"
  fi
  # websockify 在 jammy universe，sources.list 已开 universe
  [ "$WANT_WS" = "1" ] && PKGS="$PKGS websockify"
  apt-get install -y --no-install-recommends $PKGS
fi

mkdir -p /root/.vnc
cat > /root/.vnc/xstartup <<EOF
#!/bin/bash
unset SESSION_MANAGER
unset DBUS_SESSION_BUS_ADDRESS
export LANG=C.UTF-8
if [ "$DESKTOP" = "xfce" ]; then
  exec dbus-launch --exit-with-session startxfce4
else
  tint2 &
  exec dbus-launch --exit-with-session openbox-session
fi
EOF
chmod +x /root/.vnc/xstartup

# 清掉上一次的残留（会话重启后常见）
vncserver -kill ":$PORT" >/dev/null 2>&1 || true
rm -f "/tmp/.X${PORT}-lock" "/tmp/.X11-unix/X${PORT}" 2>/dev/null || true

# 只监听 127.0.0.1：同一台设备上的客户端可连，局域网扫不到，
# 所以关掉密码认证也不会暴露。若要局域网访问，把 -localhost 改成 no 并设密码。
vncserver ":$PORT" \
  -geometry "$GEOM" -depth 24 \
  -localhost yes -SecurityTypes None \
  -xstartup /root/.vnc/xstartup

# ---- 可选：给浏览器里自写的 JS Viewer 补一条 WebSocket 通道 ----------------
# 同一个 Xvnc 桌面，裸 RFB 和 WebSocket 两条路同时可用，不冲突。
WS_STATE="未启用（没放 vnc-viewer/ 页面）"
if [ "$WANT_WS" = "1" ]; then
  if port_busy "${WS_PORT}"; then
    WS_STATE="127.0.0.1:${WS_PORT} 已在监听（复用现有桥）"
  elif ! command -v websockify >/dev/null 2>&1; then
    WS_STATE="跳过：websockify 没装成功"
  else
    # --web 同时托管静态页；WebSocket 升级路径固定为 /websockify
    # nohup：bootstrap.sh 是交互 bash 的子 shell，脚本结束时不能让桥跟着收 SIGHUP
    nohup websockify --web="${VIEWER_DIR}" "${HOST}:${WS_PORT}" "${HOST}:${RFB_PORT}" \
      >/tmp/pocketvm-websockify.log 2>&1 &
    echo $! > "${WS_PID_FILE}"
    sleep 1
    if port_busy "${WS_PORT}"; then
      WS_STATE="已启动 http://${HOST}:${WS_PORT}/ → ${HOST}:${RFB_PORT}"
    else
      WS_STATE="启动失败，看 /tmp/pocketvm-websockify.log"
    fi
  fi
fi

echo
echo "=================================================="
echo " 桌面已启动"
echo "   裸 RFB 地址：${HOST}:${RFB_PORT}   （无密码，仅本机回环）"
echo "   vnc://      vnc://${HOST}:${RFB_PORT}"
echo "   WebSocket ：${WS_STATE}"
echo "   分辨率：${GEOM}   （改 GEOM 环境变量可换）"
echo "   桌面：${DESKTOP}   （DESKTOP=minimal 用 openbox，更轻）"
echo "   停止：vncserver -kill :${PORT}"
echo "         [ -f ${WS_PID_FILE} ] && kill \$(cat ${WS_PID_FILE})"
echo "=================================================="
