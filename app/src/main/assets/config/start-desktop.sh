#!/bin/bash
# 在 PRoot 容器里启动 Xfce 桌面 + TigerVNC，供 RVNC / bVNC / RealVNC 连接。
# 本文件会被复制 /sdcard/PocketVM/config/start-desktop.sh，可直接在手机上改。
set -e
export DEBIAN_FRONTEND=noninteractive
export LANG=C.UTF-8
export DISPLAY=:1

DESKTOP="${DESKTOP:-xfce}"      # xfce | minimal
GEOM="${GEOM:-1280x720}"
PORT="${PORT:-1}"               # :1 -> 5901

need_install=0
command -v Xvnc      >/dev/null 2>&1 || need_install=1
command -v vncpasswd >/dev/null 2>&1 || need_install=1
if [ "$DESKTOP" = "xfce" ]; then
  command -v startxfce4 >/dev/null 2>&1 || need_install=1
else
  command -v openbox >/dev/null 2>&1 || need_install=1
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

# 只监听 127.0.0.1：同一台设备上的 VNC 客户端可连，局域网扫不到，
# 所以关掉密码认证也不会暴露。若要局域网访问，把 -localhost 改成 no 并设密码。
vncserver ":$PORT" \
  -geometry "$GEOM" -depth 24 \
  -localhost yes -SecurityTypes None \
  -xstartup /root/.vnc/xstartup

echo
echo "=================================================="
echo " 桌面已启动"
echo "   VNC 地址：127.0.0.1:590${PORT}"
echo "   在 RVNC / RealVNC / bVNC 里新建连接填上面的地址"
echo "   无密码（-SecurityTypes None，仅本机回环）"
echo "   分辨率：${GEOM}   （改 GEOM 环境变量可换）"
echo "   桌面：${DESKTOP}   （DESKTOP=minimal 用 openbox，更轻）"
echo "   停止：vncserver -kill :${PORT}"
echo "=================================================="
