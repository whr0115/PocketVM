#!/usr/bin/env bash
# PocketVM 一键构建 + 发布 Debug APK
#
# 功能：
#   1. 环境自愈：JDK 17 / Android SDK / NDK r28 / CMake / Gradle 8.7 缺失时自动安装
#   2. 自动把 versionCode +1、versionName 的 patch +1
#   3. 执行 :app:assembleDebug，产出 app/build/outputs/apk/debug/app-debug.apk
#   4. 提交版本号变更并推送，然后创建 GitHub Release 并上传 APK
#
# 用法：
#   ./build.sh                          # 构建 + 提交 + 发布 Release
#   ./build.sh --no-release             # 只构建并推送，不发 Release
#   ./build.sh --no-push --no-release   # 只本地构建
#
# GITHUB_TOKEN 可选来源（按顺序）：
#   1. 环境变量 GITHUB_TOKEN
#   2. 仓库根目录的 .github_token 文件（已在 .gitignore 中）
#
# 可用环境变量覆盖：
#   GITHUB_REPO=whr0115/PocketVM   ANDROID_SDK_ROOT=/path/to/sdk
#   GRADLE_BIN=/path/to/gradle     NDK_VERSION=28.0.13004108
#
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

# ---------- 配置 ----------
GITHUB_REPO="${GITHUB_REPO:-whr0115/PocketVM}"
GITHUB_TOKEN="${GITHUB_TOKEN:-}"
if [ -z "$GITHUB_TOKEN" ] && [ -f "$ROOT/.github_token" ]; then
  GITHUB_TOKEN="$(tr -d '\r\n' < "$ROOT/.github_token")"
fi
ANDROID_API="${ANDROID_API:-35}"
BUILD_TOOLS_VERSION="${BUILD_TOOLS_VERSION:-35.0.0}"
NDK_VERSION="${NDK_VERSION:-28.0.13004108}"
CMAKE_VERSION="${CMAKE_VERSION:-3.22.1}"
GRADLE_VERSION="${GRADLE_VERSION:-8.7}"
JAVA_MAJOR="${JAVA_MAJOR:-17}"

# 固定签名密钥存放在私有仓库，不随 PocketVM 仓库分发
KEY_REPO="${KEY_REPO:-whr0115/signature-key}"
KEY_REMOTE_PATH="${KEY_REMOTE_PATH:-pocketVM.jks}"
KEY_LOCAL="$ROOT/keystore/pocketvm-release.jks"

# 自动复用当前沙箱里已有的 SDK / Gradle 缓存；换环境时回退到 $HOME 并自动安装
if [ -z "${ANDROID_SDK_ROOT:-}" ] && [ -z "${ANDROID_HOME:-}" ] && [ -d /workspace/android-sdk ]; then
  ANDROID_SDK_ROOT=/workspace/android-sdk
fi
ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/android-sdk}}"
export ANDROID_SDK_ROOT
export ANDROID_HOME="$ANDROID_SDK_ROOT"

TOOLING_ROOT="${POCKETVM_TOOLING:-$HOME/.pocketvm-tooling}"
if [ -z "${GRADLE_BIN:-}" ] && [ -x /workspace/gradle/gradle-8.7/bin/gradle ]; then
  GRADLE_BIN=/workspace/gradle/gradle-8.7/bin/gradle
fi
if [ -z "${GRADLE_USER_HOME:-}" ] && [ -d /workspace/gradle-home ]; then
  GRADLE_USER_HOME=/workspace/gradle-home
fi
GRADLE_USER_HOME="${GRADLE_USER_HOME:-$TOOLING_ROOT/gradle-user-home}"
export GRADLE_USER_HOME

GRADLE_DIST_URL="${GRADLE_DIST_URL:-https://mirrors.cloud.tencent.com/gradle/gradle-${GRADLE_VERSION}-bin.zip}"
GRADLE_DIST_FALLBACK="https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip"
CMDLINE_TOOLS_URL="${CMDLINE_TOOLS_URL:-https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip}"
JDK_DIST_URL="https://api.adoptium.net/v3/binary/latest/${JAVA_MAJOR}/ga/linux/x64/jdk/hotspot/normal/eclipse?project=jdk"

DO_RELEASE=1
DO_PUSH=1

for arg in "$@"; do
  case "$arg" in
    --no-release) DO_RELEASE=0 ;;
    --no-push) DO_PUSH=0 ;;
    -h|--help) sed -n '2,25p' "$0"; exit 0 ;;
    *) echo "未知参数: $arg" >&2; exit 2 ;;
  esac
done

log()  { printf '\033[1;34m[build]\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[warn ]\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[1;31m[error]\033[0m %s\n' "$*" >&2; exit 1; }

mkdir -p "$TOOLING_ROOT"

# ---------- JDK 17 ----------
jdk_is_17() {
  [ -n "${1:-}" ] && [ -x "$1/bin/java" ] || return 1
  "$1/bin/java" -version 2>&1 | head -n1 | grep -Eq "version \"${JAVA_MAJOR}(\.|\")"
}

find_jdk17() {
  local c
  for c in \
    "${JAVA_HOME:-}" \
    "$(command -v java >/dev/null 2>&1 && readlink -f "$(command -v java)" | sed 's#/bin/java$##')" \
    "$HOME"/.local/share/mise/installs/java/${JAVA_MAJOR}* \
    /usr/lib/jvm/*${JAVA_MAJOR}* \
    "$TOOLING_ROOT"/jdk-${JAVA_MAJOR}*; do
    [ -d "${c:-}" ] && jdk_is_17 "$c" && { printf '%s\n' "$c"; return 0; }
  done
  return 1
}

ensure_jdk() {
  if JDK_HOME="$(find_jdk17)"; then
    log "使用 JDK: $JDK_HOME"
    return
  fi
  log "未找到 JDK $JAVA_MAJOR，下载 Temurin $JAVA_MAJOR ..."
  curl -fL --retry 3 -o "$TOOLING_ROOT/jdk.tar.gz" "$JDK_DIST_URL"
  rm -rf "$TOOLING_ROOT"/jdk-${JAVA_MAJOR}*
  tar -xzf "$TOOLING_ROOT/jdk.tar.gz" -C "$TOOLING_ROOT"
  rm -f "$TOOLING_ROOT/jdk.tar.gz"
  JDK_HOME="$(find_jdk17)" || die "JDK 安装失败"
  log "JDK 已安装: $JDK_HOME"
}
export JAVA_HOME="${JAVA_HOME:-}"

# ---------- 代理 ----------
setup_gradle_proxy() {
  local proxy="${HTTPS_PROXY:-${https_proxy:-${HTTP_PROXY:-${http_proxy:-}}}}"
  [ -n "$proxy" ] || return 0
  local hp="${proxy#*://}"
  hp="${hp%%/*}"
  local host="${hp%%:*}" port="${hp##*:}"
  [ "$host" = "$hp" ] && port=80
  mkdir -p "$GRADLE_USER_HOME"
  local props="$GRADLE_USER_HOME/gradle.properties"
  touch "$props"
  if ! grep -q '^systemProp.https.proxyHost=' "$props"; then
    {
      echo "systemProp.http.proxyHost=$host"
      echo "systemProp.http.proxyPort=$port"
      echo "systemProp.https.proxyHost=$host"
      echo "systemProp.https.proxyPort=$port"
      echo 'systemProp.http.nonProxyHosts=localhost|127.0.0.1'
      echo 'systemProp.https.nonProxyHosts=localhost|127.0.0.1'
    } >> "$props"
    log "已为 Gradle 配置代理 $host:$port"
  fi
}

# ---------- Gradle 8.7 ----------
find_gradle() {
  local c
  if [ -n "${GRADLE_BIN:-}" ] && [ -x "${GRADLE_BIN:-}" ]; then
    printf '%s\n' "$GRADLE_BIN"; return 0
  fi
  for c in \
    "$TOOLING_ROOT/gradle-$GRADLE_VERSION/bin/gradle" \
    "$HOME"/.gradle/wrapper/dists/gradle-$GRADLE_VERSION-bin/*/gradle-$GRADLE_VERSION/bin/gradle; do
    [ -x "$c" ] && { printf '%s\n' "$c"; return 0; }
  done
  return 1
}

ensure_gradle() {
  if GRADLE_BIN="$(find_gradle)"; then
    log "使用 Gradle: $GRADLE_BIN"
    return
  fi
  log "未找到 Gradle $GRADLE_VERSION，开始下载 ..."
  local zip="$TOOLING_ROOT/gradle-$GRADLE_VERSION-bin.zip"
  if ! curl -fL --retry 3 -o "$zip" "$GRADLE_DIST_URL"; then
    warn "镜像下载失败，改用官方源"
    curl -fL --retry 3 -o "$zip" "$GRADLE_DIST_FALLBACK"
  fi
  rm -rf "$TOOLING_ROOT/gradle-$GRADLE_VERSION"
  unzip -q -o "$zip" -d "$TOOLING_ROOT"
  rm -f "$zip"
  GRADLE_BIN="$(find_gradle)" || die "Gradle 安装失败"
  log "Gradle 已安装: $GRADLE_BIN"
}

# ---------- Android SDK ----------
ensure_android_sdk() {
  local sdkmanager="$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"
  if [ ! -x "$sdkmanager" ]; then
    log "安装 Android command-line tools ..."
    mkdir -p "$ANDROID_SDK_ROOT/cmdline-tools"
    local tmp="$TOOLING_ROOT/cmdline-tools.zip"
    curl -fL --retry 3 -o "$tmp" "$CMDLINE_TOOLS_URL"
    rm -rf "$ANDROID_SDK_ROOT/cmdline-tools/extract"
    unzip -q -o "$tmp" -d "$ANDROID_SDK_ROOT/cmdline-tools/extract"
    rm -rf "$ANDROID_SDK_ROOT/cmdline-tools/latest"
    mv "$ANDROID_SDK_ROOT/cmdline-tools/extract/cmdline-tools" "$ANDROID_SDK_ROOT/cmdline-tools/latest"
    rm -rf "$ANDROID_SDK_ROOT/cmdline-tools/extract" "$tmp"
  fi

  local pkgs=()
  [ -d "$ANDROID_SDK_ROOT/platform-tools" ] || pkgs+=("platform-tools")
  [ -d "$ANDROID_SDK_ROOT/platforms/android-$ANDROID_API" ] || pkgs+=("platforms;android-$ANDROID_API")
  [ -d "$ANDROID_SDK_ROOT/build-tools/$BUILD_TOOLS_VERSION" ] || pkgs+=("build-tools;$BUILD_TOOLS_VERSION")
  [ -d "$ANDROID_SDK_ROOT/ndk/$NDK_VERSION" ] || pkgs+=("ndk;$NDK_VERSION")
  [ -d "$ANDROID_SDK_ROOT/cmake/$CMAKE_VERSION" ] || pkgs+=("cmake;$CMAKE_VERSION")

  if [ "${#pkgs[@]}" -gt 0 ]; then
    log "安装 SDK 组件: ${pkgs[*]}"
    yes | "$sdkmanager" --sdk_root="$ANDROID_SDK_ROOT" --licenses >/dev/null 2>&1 || true
    yes | "$sdkmanager" --sdk_root="$ANDROID_SDK_ROOT" "${pkgs[@]}" >/dev/null 2>&1 || true
  fi

  for d in \
    "$ANDROID_SDK_ROOT/platforms/android-$ANDROID_API" \
    "$ANDROID_SDK_ROOT/build-tools/$BUILD_TOOLS_VERSION" \
    "$ANDROID_SDK_ROOT/ndk/$NDK_VERSION" \
    "$ANDROID_SDK_ROOT/cmake/$CMAKE_VERSION"; do
    [ -d "$d" ] || die "SDK 组件安装失败: $d"
  done
  log "Android SDK 就绪: $ANDROID_SDK_ROOT"
}

write_local_properties() {
  printf 'sdk.dir=%s\n' "$ANDROID_SDK_ROOT" > "$ROOT/local.properties"
}

# 从私有 signature-key 仓库下载固定签名密钥（本地已有则复用）
ensure_signing_key() {
  if [ -s "$KEY_LOCAL" ]; then
    log "签名密钥已存在: $KEY_LOCAL"
    return
  fi
  [ -n "$GITHUB_TOKEN" ] || die "缺少签名密钥 $KEY_LOCAL，且未设置 GITHUB_TOKEN（需从 $KEY_REPO 下载）"
  log "从 $KEY_REPO 获取签名密钥 ..."
  mkdir -p "$(dirname "$KEY_LOCAL")"
  local tmp="$KEY_LOCAL.tmp" code
  code="$(curl -sS -L -w '%{http_code}' -o "$tmp" \
    -H "Authorization: Bearer $GITHUB_TOKEN" \
    -H "Accept: application/vnd.github.raw" \
    "https://api.github.com/repos/$KEY_REPO/contents/$KEY_REMOTE_PATH?ref=main")"
  if [ "$code" != "200" ] || [ ! -s "$tmp" ]; then
    rm -f "$tmp"
    die "下载签名密钥失败（HTTP $code），请检查 $KEY_REPO 权限"
  fi
  mv "$tmp" "$KEY_LOCAL"
  log "签名密钥已就绪"
}

# 构建前先同步远端，避免基于过期代码构建（推送冲突时也更容易处理）
sync_remote() {
  [ -d "$ROOT/.git" ] || return 0
  [ "$DO_PUSH" -eq 1 ] || return 0
  [ -n "$GITHUB_TOKEN" ] || return 0
  local auth
  auth="$(printf 'x-access-token:%s' "$GITHUB_TOKEN" | base64 | tr -d '\n')"
  if ! git -c http.extraHeader="Authorization: Basic $auth" fetch origin main >/dev/null 2>&1; then
    warn "同步远端失败，继续使用本地代码"
    return 0
  fi
  if [ "$(git rev-parse HEAD)" != "$(git rev-parse origin/main)" ]; then
    log "拉取远端 main 最新提交 ..."
    git -c http.extraHeader="Authorization: Basic $auth" pull --rebase origin main
  fi
}

# ---------- 版本号 +1 ----------
bump_version() {
  local result
  result="$(python3 - "$ROOT/app/build.gradle.kts" <<'PY'
import re
import sys

path = sys.argv[1]
src = open(path, encoding="utf-8").read()

code_m = re.search(r"versionCode\s*=\s*(\d+)", src)
name_m = re.search(r'versionName\s*=\s*"(\d+)\.(\d+)\.(\d+)"', src)
if not code_m or not name_m:
    sys.exit("无法解析 versionCode / versionName（需要 x.y.z 三段式）")

new_code = int(code_m.group(1)) + 1
major, minor, patch = (int(x) for x in name_m.groups())
new_name = f"{major}.{minor}.{patch + 1}"

src = src[:code_m.start(1)] + str(new_code) + src[code_m.end(1):]
# 重新定位，避免前一次替换影响偏移
name_m = re.search(r'versionName\s*=\s*"(\d+)\.(\d+)\.(\d+)"', src)
src = src[:name_m.start(1)] + new_name + src[name_m.end(3):]
open(path, "w", encoding="utf-8").write(src)
print(f"{new_name} {new_code}")
PY
)" || die "版本号自增失败"
  NEW_VERSION="${result%% *}"
  NEW_VERSION_CODE="${result##* }"
  log "版本号提升为 v$NEW_VERSION (versionCode=$NEW_VERSION_CODE)"
}

# ---------- 构建 ----------
build_apk() {
  log "开始构建 :app:assembleDebug ..."
  ( cd "$ROOT" && PATH="$JDK_HOME/bin:$PATH" JAVA_HOME="$JDK_HOME" \
      "$GRADLE_BIN" :app:assembleDebug --no-daemon --stacktrace )
  APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
  [ -f "$APK" ] || die "未生成 APK: $APK"
  ASSET="PocketVM-v${NEW_VERSION}-debug.apk"
  mkdir -p "$ROOT/dist"
  cp -f "$APK" "$ROOT/dist/$ASSET"
  log "APK: $ROOT/dist/$ASSET ($(du -h "$ROOT/dist/$ASSET" | cut -f1))"
}

# ---------- Git 提交 / 推送 ----------
commit_and_push() {
  [ -d "$ROOT/.git" ] || { warn "不是 Git 仓库，跳过提交/推送"; return 0; }
  git add app/build.gradle.kts
  if git diff --cached --quiet; then
    warn "版本号无变化，跳过提交"
  else
    git -c user.name="${GIT_AUTHOR_NAME:-PocketVM Builder}" \
        -c user.email="${GIT_AUTHOR_EMAIL:-whr0115@users.noreply.github.com}" \
        commit -m "chore(release): v$NEW_VERSION" >/dev/null
    log "已提交版本号变更"
  fi
  if [ "$DO_PUSH" -eq 0 ]; then
    warn "按参数跳过推送"
    return 0
  fi
  if [ -z "$GITHUB_TOKEN" ]; then
    warn "未设置 GITHUB_TOKEN，跳过推送"
    return 0
  fi
  local auth
  auth="$(printf 'x-access-token:%s' "$GITHUB_TOKEN" | base64 | tr -d '\n')"
  if ! git -c http.extraHeader="Authorization: Basic $auth" push origin "HEAD:main"; then
    warn "推送被拒绝（远端有新提交），rebase 后重试"
    git -c http.extraHeader="Authorization: Basic $auth" pull --rebase origin main
    git -c http.extraHeader="Authorization: Basic $auth" push origin "HEAD:main"
  fi
  log "已推送到 origin/main"
}

# ---------- GitHub Release ----------
api() {
  curl -sS -H "Authorization: Bearer $GITHUB_TOKEN" \
       -H "Accept: application/vnd.github+json" "$@"
}

publish_release() {
  [ "$DO_RELEASE" -eq 1 ] || { warn "按参数跳过 Release"; return 0; }
  [ -n "$GITHUB_TOKEN" ] || die "发布 Release 需要 GITHUB_TOKEN"
  [ -f "$ROOT/dist/$ASSET" ] || die "APK 不存在: $ROOT/dist/$ASSET"

  local payload resp release_id http_code
  payload="$(python3 - "$NEW_VERSION" "$NEW_VERSION_CODE" <<'PY'
import json
import sys

version, code = sys.argv[1], sys.argv[2]
body = f"""PocketVM Debug 构建（Android Debug 签名，可直接 `adb install`）

- 版本：v{version}
- versionCode：{code}
- 产物：PocketVM-v{version}-debug.apk
- 架构：arm64-v8a（含自研 PTY JNI）
- 16KB 页对齐：已启用（NDK r28）

运行说明：
1. proot 独立二进制需手动 `adb push`（见 README 4.2）
2. rootfs 首次启动联网下载；完全离线可先执行 `bash tools/fetch-rootfs.sh`
"""
print(json.dumps({
    "tag_name": f"v{version}",
    "target_commitish": "main",
    "name": f"PocketVM v{version}",
    "body": body,
    "draft": False,
    "prerelease": False,
}, ensure_ascii=False))
PY
)"

  log "创建 GitHub Release v$NEW_VERSION ..."
  resp="$(api -X POST "https://api.github.com/repos/$GITHUB_REPO/releases" \
            -H 'Content-Type: application/json' -d "$payload")"
  release_id="$(printf '%s' "$resp" | python3 -c 'import sys,json;print(json.load(sys.stdin).get("id",""))' 2>/dev/null || true)"

  if [ -z "$release_id" ]; then
    warn "Release 可能已存在，尝试复用 tag v$NEW_VERSION"
    resp="$(api "https://api.github.com/repos/$GITHUB_REPO/releases/tags/v$NEW_VERSION")"
    release_id="$(printf '%s' "$resp" | python3 -c 'import sys,json;print(json.load(sys.stdin).get("id",""))' 2>/dev/null || true)"
    [ -n "$release_id" ] || die "创建 Release 失败: $resp"
  fi

  # 同名资产存在则先删除，保证重跑可覆盖
  local asset_ids
  asset_ids="$(api "https://api.github.com/repos/$GITHUB_REPO/releases/$release_id/assets" | \
    python3 -c "import sys,json;print(' '.join(str(a['id']) for a in json.load(sys.stdin) if a.get('name')=='$ASSET'))" 2>/dev/null || true)"
  for aid in $asset_ids; do
    api -X DELETE "https://api.github.com/repos/$GITHUB_REPO/releases/assets/$aid" >/dev/null
  done

  log "上传 $ASSET ..."
  resp="$(curl -sS -X POST \
    -H "Authorization: Bearer $GITHUB_TOKEN" \
    -H "Accept: application/vnd.github+json" \
    -H "Content-Type: application/vnd.android.package-archive" \
    --data-binary "@$ROOT/dist/$ASSET" \
    "https://uploads.github.com/repos/$GITHUB_REPO/releases/$release_id/assets?name=$ASSET")"
  printf '%s' "$resp" | grep -q '"browser_download_url"' \
    || die "上传 APK 失败: $resp"
  log "Release 已发布: https://github.com/$GITHUB_REPO/releases/tag/v$NEW_VERSION"
}

# ---------- 网页下载页（GitHub Pages） ----------
# 每次发版把最新 APK 的信息写进 gh-pages 的 index.html，页面地址固定：
#   https://<owner>.github.io/<repo>/
publish_download_page() {
  [ "$DO_RELEASE" -eq 1 ] && [ "$DO_PUSH" -eq 1 ] || return 0
  [ -n "$GITHUB_TOKEN" ] || return 0

  local auth page_dir apk_url apk_sha apk_size build_time owner page_url
  auth="$(printf 'x-access-token:%s' "$GITHUB_TOKEN" | base64 | tr -d '\n')"
  page_dir="$ROOT/.pages-work"
  owner="${GITHUB_REPO%%/*}"
  page_url="https://$owner.github.io/${GITHUB_REPO##*/}/"
  apk_url="https://github.com/$GITHUB_REPO/releases/download/v$NEW_VERSION/$ASSET"
  apk_sha="$(sha256sum "$ROOT/dist/$ASSET" | cut -d' ' -f1)"
  apk_size="$(du -h "$ROOT/dist/$ASSET" | cut -f1 | tr -d ' ')"
  build_time="$(date '+%Y-%m-%d %H:%M')"

  git worktree remove --force "$page_dir" >/dev/null 2>&1 || true
  rm -rf "$page_dir"
  git worktree prune >/dev/null 2>&1 || true

  if git -c http.extraHeader="Authorization: Basic $auth" ls-remote --exit-code --heads origin gh-pages >/dev/null 2>&1; then
    git -c http.extraHeader="Authorization: Basic $auth" fetch origin gh-pages >/dev/null 2>&1 || true
    git worktree add -f -B gh-pages "$page_dir" origin/gh-pages >/dev/null 2>&1 \
      || die "无法检出 gh-pages 分支"
  else
    git worktree add --detach "$page_dir" HEAD >/dev/null 2>&1 \
      || die "无法创建 gh-pages 工作区"
    git -C "$page_dir" checkout --orphan gh-pages >/dev/null 2>&1
    git -C "$page_dir" rm -rf . >/dev/null 2>&1 || true
  fi

  cat > "$page_dir/index.html" <<HTML
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>PocketVM v$NEW_VERSION 下载</title>
<style>
  :root { color-scheme: dark; --accent:#4f8cff; --bg:#0b1020; --card:#141b31; --muted:#9aa6c4; }
  * { box-sizing: border-box; }
  body { margin:0; min-height:100vh; display:flex; align-items:center; justify-content:center;
         padding:24px; background:radial-gradient(1200px 600px at 20% -10%,#1d2b5c 0%,var(--bg) 55%);
         color:#eef2ff; font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif; }
  .card { width:100%; max-width:520px; background:linear-gradient(180deg,#17203a,#101728);
          border:1px solid #243154; border-radius:20px; padding:32px 28px 24px;
          box-shadow:0 24px 60px rgba(0,0,0,.45); }
  .logo { width:56px; height:56px; border-radius:16px; display:grid; place-items:center;
          background:linear-gradient(135deg,var(--accent),#8a5cff); font-weight:800; font-size:20px; letter-spacing:1px; }
  h1 { margin:16px 0 4px; font-size:26px; }
  .sub { margin:0; color:var(--muted); font-size:14px; }
  .version { margin:22px 0 14px; font-size:15px; color:#cfe0ff; }
  .version span { color:var(--muted); font-size:13px; margin-left:8px; }
  .download { display:block; text-align:center; text-decoration:none; color:#fff; font-weight:700;
              padding:15px 18px; border-radius:12px; background:linear-gradient(135deg,var(--accent),#6a7dff);
              box-shadow:0 10px 24px rgba(79,140,255,.35); }
  .download:active { transform:translateY(1px); }
  .hint { color:var(--muted); font-size:12px; text-align:center; margin:12px 0 22px; }
  dl { margin:0; border-top:1px solid #243154; padding-top:16px; display:grid; gap:10px; }
  dl div { display:flex; justify-content:space-between; gap:16px; font-size:13px; }
  dt { color:var(--muted); white-space:nowrap; }
  dd { margin:0; text-align:right; word-break:break-all; }
  dd.sha { font-family:ui-monospace,Menlo,Consolas,monospace; font-size:11px; color:#b9c6e6; }
  footer { display:flex; justify-content:center; gap:20px; margin-top:22px; font-size:13px; }
  footer a { color:#9db8ff; text-decoration:none; }
</style>
</head>
<body>
<main class="card">
  <div class="logo">PV</div>
  <h1>PocketVM</h1>
  <p class="sub">Android 上的 Linux 虚拟机 · 最新构建</p>
  <div class="version">v$NEW_VERSION <span>versionCode $NEW_VERSION_CODE</span></div>
  <a class="download" href="$apk_url">下载 APK · $apk_size</a>
  <p class="hint">Android 8.0+ · arm64-v8a · 使用固定签名，可直接覆盖安装</p>
  <dl>
    <div><dt>构建时间</dt><dd>$build_time</dd></div>
    <div><dt>文件大小</dt><dd>$apk_size</dd></div>
    <div><dt>SHA-256</dt><dd class="sha">$apk_sha</dd></div>
  </dl>
  <footer>
    <a href="https://github.com/$GITHUB_REPO/releases">全部版本</a>
    <a href="https://github.com/$GITHUB_REPO">源码仓库</a>
  </footer>
</main>
</body>
</html>
HTML

  git -C "$page_dir" add index.html
  git -C "$page_dir" -c user.name="${GIT_AUTHOR_NAME:-PocketVM Builder}" \
      -c user.email="${GIT_AUTHOR_EMAIL:-whr0115@users.noreply.github.com}" \
      commit -m "site: v$NEW_VERSION" >/dev/null 2>&1 \
    || warn "下载页无变化"
  git -C "$page_dir" -c http.extraHeader="Authorization: Basic $auth" \
      push --force origin HEAD:gh-pages >/dev/null 2>&1 \
    || die "推送下载页失败"

  # 首次自动启用 GitHub Pages
  local code
  code="$(api -o /dev/null -w '%{http_code}' "https://api.github.com/repos/$GITHUB_REPO/pages")"
  if [ "$code" = "404" ]; then
    code="$(api -o /dev/null -w '%{http_code}' -X POST \
      "https://api.github.com/repos/$GITHUB_REPO/pages" \
      -H 'Content-Type: application/json' \
      -d '{"source":{"branch":"gh-pages","path":"/"}}')"
    if [ "$code" = "201" ]; then
      log "GitHub Pages 已启用"
    else
      warn "启用 Pages 失败（HTTP $code），请到仓库 Settings → Pages 手动选择 gh-pages"
    fi
  fi

  git worktree remove --force "$page_dir" >/dev/null 2>&1 || true
  log "下载页已更新: $page_url"
}

# ---------- 主流程 ----------
log "PocketVM 构建发布开始"
ensure_jdk
export JAVA_HOME="$JDK_HOME"
setup_gradle_proxy
ensure_gradle
ensure_android_sdk
write_local_properties
sync_remote
ensure_signing_key
bump_version
build_apk
commit_and_push
publish_release
publish_download_page
log "完成：v$NEW_VERSION"
