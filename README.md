# PocketVM 第一版骨架

目标：**自己写的 Android App**，先跑通 Linux 程序（写代码用），后续再接 Windows Profile。
不 fork ZeroTermux / Winlator / Termux，只借鉴它们的架构思路。

## ⚡ 这个 zip 能不能「直接丢给打包软件」？

**不能一步到位，分三层看：**

| 你想做的事 | 能不能 | 怎么做 |
|---|---|---|
| 把 **zip 文件本身**拖进 Android Studio / 打包器 | ❌ | 必须先**解压成目录**，IDE 认的是 `settings.gradle.kts`，不认 zip |
| 解压后用 **Android Studio → Build → 生成 debug APK** | ✅ | 工程已补齐 gradle wrapper、`gradle.properties`、CMake；Sync 后可直接出 APK |
| 装上 APK → 下载 rootfs → 跑 gcc | ✅ | 点「启动 Linux」自动拉 Ubuntu ARM64 rootfs（HTTPS 直链、断点续传、SHA-256 校验、解包） |
| 完全离线（不联网）也能装环境 | ✅ 可选 | 跑 `bash tools/fetch-rootfs.sh` 把 rootfs 塞进 `assets/`，重新打包 APK（约 +27 MiB） |
| 导入已下载好的 proot | ✅ | 手机端点 **「导入 proot」→ 选文件**，自动复制到私有目录并加可执行位，**不需要电脑 / adb / root** |

⚠️ **手机上的 APK 编辑器 / MT 管理器 / 在线打包器不适用**：这是 Gradle 源码工程（Kotlin + C/JNI），不是拿来反编译改现有 APK 的素材。

**装完 APK 只差两步**：① 点「启动 Linux」下 rootfs（你截图里已显示「环境已就绪」，说明这步完成了）→ ② 点「导入 proot」选你下载好的二进制。

### 从解压到出 APK（第一次约 10~20 分钟，需联网）

1. 解压 `PocketVM-第一版骨架.zip`，得到目录 `PocketVM/`
2. **Android Studio（Ladybug 或更新）→ File → Open → 选 `PocketVM/` 目录**（不是选 zip）
3. 装好 **JDK 17、NDK r28+、CMake 3.22.1**（SDK Manager 里勾）；首次 Sync 会自动下载 Gradle 8.7 + AGP 8.5.2 + Kotlin 2.0.0
4. 菜单 **Build → Build App Bundle(s) / APK(s) → Build APK(s)**，产物在 `app/build/outputs/apk/debug/`
5. `adb install` 到平板 → 点「启动 Linux」下 rootfs → 点「导入 proot」选文件 → 跑 **2. 验收标准**

也可以命令行：`./gradlew :app:assembleDebug`（Windows 用 `gradlew.bat`）。

> ⚠️ **已装的旧版 APK 要重新构建一次**：旧版 `targetSdk 35` 在 Android 10+ 会被 SELinux 禁止执行私有目录里的 proot（W^X 限制），文件放进去也跑不起来。新版已把 `targetSdk` 锁到 28（Termux / ZeroTermux 同样做法），并新增「导入 proot」按钮。签名不变、`versionCode` 不变，可直接覆盖安装。

## 0. 先说清楚一个事实

你这台机器（Redmi Note 9 Pro / SM7225 / Android 12 / 内核 4.19.113）**没有可用的硬件虚拟化**：

- AVF / pKVM 要求 arm64 内核以 EL2 启动且编译进 KVM，AOSP 里当时只有 Pixel 6/6 Pro 这类设备，还要 Android 13 + 解锁 BL 手动开启；
- 高通平台的 EL2 普遍被锁，8 Gen 3 之后才走 AVF；
- 普通 App 拿不到 `/dev/kvm`。

所以**第一版不做「真虚拟机」**，做 **PRoot 用户态容器**：ptrace 拦截系统调用，把一份 ARM64 Ubuntu rootfs 的路径「翻译」成 `/`。同架构、零指令翻译，只有 I/O 损耗，8GB 内存 + 59.8GB 可用存储跑 `gcc / git / vim / python` 完全够。

这不是降级，是这台设备唯一能把 Linux 开发跑到能用的路线。QEMU TCG（软件逐条模拟）留作以后跑完整 Windows 系统的兜底后端，不作为第一版目标。

## 0.1 换成荣耀平板 9（Android 15）之后

**结论：第一版架构一行不用改，但要先做 3 项自检。**

荣耀平板 9 原配置（官网/设备库核对）：第一代骁龙 6 移动平台 **SM6450**，4×A78 2.2GHz + 4×A55 1.8GHz，**Adreno 710**，12.1" 2560×1600 120Hz LCD，8/12GB RAM，128/256/512GB，8300mAh，Wi-Fi 5，出厂 MagicOS 7.2(Android 13)，设备库记录内核 `5.10.198-android12-9`、API 34 。

### ① Android 15 这个前提要现场核实

荣耀官方社区 2026-03 的答复是「荣耀平板 9 目前暂无大版本系统升级计划」，公告里它仍停在 MagicOS 8.0.0.180 安全补丁版本；MagicOS 9.0 确实基于 Android 15，但主要在手机与 newer 平板上推送 。所以如果你手上这台显示 Android 15，可能是第三方 ROM / 工程固件 / 看错了版本号。**开机先跑**：

```bash
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.sdk
adb shell uname -r
adb shell getconf PAGE_SIZE
```

`tools/device-probe.sh` 把这些一次性打全。**注意：Android 15 用户空间 ≠ 内核带 pKVM**，这台机内核基线与 pvmfw 分区都不满足 AVF 要求。

### ② 硬件虚拟化依然不可用（决定性）

- AVF 官方要求 arm64 内核以 EL2 启动且编译进 KVM/pKVM，另有 `pvmfw` 分区做签名验引导 ；
- Android 15 QPR1/QPR2 的「Linux 开发环境 / Terminal」官方列出的是 Pixel 7/7a/8/8a/8 Pro/9 系列，没有荣耀平板 9 ；
- 高通阵营走 Gunyah，社区工具要求骁龙 **8 Gen 3 或更新** 且 root、存在 `/dev/gunyah`；骁龙 6 Gen 1 不在列 ；2026 年 11 月才有首款骁龙（8 Elite Gen 6）机型跑通 Linux Terminal ；
- 就算设备真支持 AVF，`VirtualMachineManager` 是 `@SystemApi`，需要 `MANAGE_VIRTUAL_MACHINE` 权限：Android 14 仅特权应用，Android 15 仅预装应用，第三方 App 只能靠 `adb shell pm grant` 开发期授予 —— **你自己写的独立 App 无法在正式分发里直接调 AVF** 。

所以「真虚拟机」在这台平板上仍然只能走 QEMU TCG。有量化对照：同一 `npm install express`，QEMU 25.7 秒 vs AVF 1.9 秒；TCG 对 CPU 密集任务是原生的 5~20 倍慢，骁龙 778G 旧机实测不到原机十分之一 。**写代码用 PRoot 远好于 TCG 真 VM**——第一版路线不变。

### ③ Android 15 带来的新麻烦（必须处理）

- **16KB 页**：`getconf PAGE_SIZE` 返回 `16384` 时，所有自带 `.so` 必须 NDK r28+ / AGP 8.5.1+ 重编并按 16KB 对齐，否则装不上或闪退 。骨架保留 `compileSdk 35`，但把 **`targetSdk` 锁在 28**（绕开 W^X，见 4.2）；`CMakeLists.txt` 显式加了 `-z,max-page-size=16384`。注意 Play 的 16KB 强制要求只针对 targetSdk 35+ 的上架应用，自用侧载不受此限，但内核真是 16KB 页时旧二进制仍可能加载失败。**更关键的是 `proot`**：别塞旧 prebuilt，必须用同一套 NDK 重新交叉编译；rootfs 里若出现 `Exec format error` / 加载失败，也是 ELF 对齐问题，要换已适配 16KB 的 rootfs 或回到 4KB 页设备。返回 `4096` 则无事。
- **后台更严**：Phantom Process Killer 仍在，前台服务 + WakeLock 之外，荣耀同样要手动关电池优化、开自启动、最近任务加锁（见 4.6，路径换成 MagicOS 的设置项）。
- **权限**：`POST_NOTIFICATIONS` 运行时申请、`FOREGROUND_SERVICE_DATA_SYNC` 已在 Manifest 声明；Android 15 对前台服务时长有约束，长任务仍建议 `tmux` 兜底。

### ④ 相比红米，实际变好在哪

| 维度 | 变化 |
|---|---|
| 写代码体验 | 12.1" 2.5K 120Hz + 8/12GB，分屏、外接键鼠、长会话明显舒服；平板散热面积大，持续编译更稳 |
| CPU | A78 2.2GHz / 4nm，能效优于 750G 的 A77/8nm，但同档单核，**编译速度不会质变** |
| 存储/电量 | 最高 512GB + 8300mAh，rootfs、镜像、工具链随便放 |
| 后续 Windows | Adreno 710 比 619 强，但 Winlator 官方矩阵把 **710 列为 Turnip 不支持型号，建议 VirGL**；社区 2026-12 有实验性 `Turnip-710-720-722 v4.8`（含 Winlator 补丁版），属未验证构建，别当默认 |

一句话：**换平板是把「开发体验」升级了，没有把「虚拟化能力」升级**。双系统 App 的骨架、Profile 抽象、PTY 核心全部照用。

## 1. 「不要别人的」边界

自研的是**承载层**，下面这些属于现成开源组件，作为独立二进制被 `exec` 调用，不链接进 App、不 copy 它们的 Java/Kotlin 代码：

| 组件 | 作用 | 来源方式 |
|---|---|---|
| `proot` | 路径重写 / 免 root 容器 | 自己用 NDK 交叉编译，产物放 `files/bin/` |
| Ubuntu ARM64 rootfs | 标准 glibc 用户空间 | Ubuntu 官方 ubuntu-base，国内镜像 HTTPS 直链下载（见 4.1），SHA-256 校验后解压 |
| bash / gcc / git / neovim | 你要跑的 Linux 程序 | 进 rootfs 后 `apt install` |
| xterm.js（可选，第二版） | 终端 ANSI 渲染 | 前端库，放进 assets |

App 本身（UI、会话调度、PTY、前台服务、Profile 管理、rootfs 生命周期）全部自己写。

⚠️ **许可证**：不要复制 ZeroTermux 的 Java 代码 —— 它声明 GPL 且写了「禁止商用」。本骨架只参考「PRoot + Profile + 前台会话」这个架构思路。各独立组件你分发时自行核对各自许可证（proot 是 GPL，rootfs 内是 Ubuntu 各包许可证）。

## 2. 第一版验收标准

在这台真机上：

1. 点「下载并启动」→ 进度条跑完 → 自动解包 → 点「导入 proot」选文件 → 状态变成 `proot ✓` → 出现 bash 提示符（断网重进能续传）
2. 敲 `gcc --version`、`git --version`、`python3 --version` 有输出
3. `vim` 能进全屏编辑（说明 PTY + `TIOCSWINSZ` + 信号都通了）
4. 切到后台 10 分钟回来，会话还在（说明保活生效）
5. 点「停止」→ 进程组被干净回收，不留孤儿进程

## 3. 目录结构

```
PocketVM/
├── gradlew / gradlew.bat             # Gradle wrapper 脚本（已含 jar）
├── gradle/wrapper/                   # gradle-wrapper.properties → Gradle 8.7
├── gradle.properties / settings.gradle.kts / build.gradle.kts
├── app/build.gradle.kts              # compileSdk 35 / targetSdk 28（W^X）、NDK/CMake
├── app/src/main/cpp/pty_bridge.c      # 自研核心：PTY + fork + exec（NDK）
├── app/src/main/java/.../
│   ├── PtyBridge.kt                   # JNI 封装，master fd 直接读写
│   ├── EngineBackend.kt               # 引擎抽象（Linux / Windows 双 Profile 预留）
│   ├── ProotLinuxBackend.kt           # 拼 proot 命令 + 环境变量注入
│   ├── RootfsSource.kt                # rootfs 直链 / 镜像列表 / SHA-256
│   ├── RootfsDownloader.kt            # 多镜像 fallback + Range 断点续传 + 校验
│   ├── RootfsManager.kt               # SHA-256 / tar 解包（含权限位）/ assets 内置
│   ├── ProotImporter.kt               # SAF 导入 proot + ELF/架构/依赖校验 + chmod
│   ├── SessionService.kt              # 前台服务：下载 → 解压 → 起会话
│   └── MainActivity.kt                # 终端 UI + 下载进度条
├── profiles/linux-dev.json            # Profile 环境变量清单（文档 + 后续配置源）
├── tools/device-probe.sh              # adb 换机自检（系统/内核/页大小/虚拟化能力）
└── tools/fetch-rootfs.sh              # 可选：把 rootfs 抓下来塞进 assets（离线内置）
```

## 4. 跑起来

### 4.1 Ubuntu 镜像从哪找（不用网盘，全是 HTTPS 直链）

用的是 **Ubuntu 官方 `ubuntu-base`**：给容器 / chroot 准备的最小 rootfs，ARM64，**tar.gz**（所以复用自研解包器，不用额外引 xz 库），压缩后 **27,660,560 字节（26.4 MiB）**，解包后约 **72 MiB**。

**主直链（上海交大镜像，实测 200）：**
```
https://mirror.sjtu.edu.cn/ubuntu-cdimage/ubuntu-base/releases/22.04/release/ubuntu-base-22.04-base-arm64.tar.gz
```

**备用直链（清华 TUNA）：**
```
https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntu-base/releases/22.04/release/ubuntu-base-22.04-base-arm64.tar.gz
```

**校验文件**（两个镜像内容一致）：
```
https://mirror.sjtu.edu.cn/ubuntu-cdimage/ubuntu-base/releases/22.04/release/SHA256SUMS
```

实测值（2026-12-08，27,660,560 字节）：
```
6dd67ec02fdc64b5bba4125066462d01e66a2ae14c4c9e571541fba617d7e721 *ubuntu-base-22.04-base-arm64.tar.gz
```

想锁死版本、校验值永不变，用固定 point release（同目录）：
`ubuntu-base-22.04.5-base-arm64.tar.gz` → `075d4abd2817a5023ab0a82f5cb314c5ec0aa64a9c0b40fd3154ca3bfdae979f`

> 官方源 `cdimage.ubuntu.com/ubuntu-base/releases/22.04/release/` 在部分网络下会 403，代码里放在 fallback 最后一位。国内优先走 SJTU / TUNA，都是教育网直链，**不是网盘、不限速、支持 Range 断点续传**。

`RootfsSource.kt` 里集中配了镜像列表、文件名与兜底校验值；`RootfsDownloader.kt` 会：
1. 先 GET `SHA256SUMS` 拿当前校验值（拿不到才用内置值）
2. 依次试 SJTU → TUNA → 官方，任一可用即可
3. 带 `Range` 断点续传（`.part` 落盘，中断后重进接着下）
4. 下完算 SHA-256，不符就删残片换镜像
5. 交给 `RootfsManager` 解包，保留 tar 里的 **可执行权限位**（否则 `/bin/bash` 跑不起来）

**已拿真实镜像实测过解包器**（2026-12-08）：该 tar 共 **3497 个成员**，其中 3497 个 pax 扩展头、207 个软链接、673 个目录、2615 个普通文件、2 个硬链接、0 个 GNU 长名。自研解包器跳过 pax 头后读到的成员集合与标准 `tarfile` **完全一致**；镜像用了 usrmerge（`bin -> usr/bin`），`usr/bin/bash` 权限 `0755` 被正确保留，`usr/bin/perl5.34.0` 等硬链接的 tar 内路径也能正确复制。所以 `apt`、`dpkg`、`bash` 解出来就是可执行的。

**两种交付形态，任选：**

| | 默认：首启下载 | 可选：塞进 APK |
|---|---|---|
| 操作 | 什么都不用做，点「启动 Linux」 | `bash tools/fetch-rootfs.sh` → 重新 Build APK |
| 联网 | 首次需要（约 26 MiB） | 完全离线 |
| APK 体积 | 小 | +27 MiB |
| 升级 rootfs | 点「重装」重下 | 要重新打包 APK |
| 代码 | `RootfsDownloader` | `RootfsManager.installFromAssets()`（服务自动检测 assets） |

`tools/fetch-rootfs.sh` 会自己下、自己校验、放到 `app/src/main/assets/rootfs.tar.gz`；该文件已加进 `.gitignore`，只用于本地打包不进版本库。

### 4.2 把下载好的 proot 放进去（手机端两步，不用电脑）

**① 点「导入 proot」→ 在文件选择器里选你下载的那个文件**（一般在 `下载 / Download` 目录）。App 会自动：

- 复制到 `/data/user/0/com.yourname.pocketvm/files/bin/proot`
- `chmod +x`（Android 私有目录默认不可执行，这步最关键）
- 校验 **ELF / 64 位 / AArch64**，选错文件（zip、脚本、x86、armhf）会直接提示而不是静默失败
- 顺带检测是否依赖 `libtalloc.so`，是的话提前警告（见下方「兼容性」）

**② 点「启动 Linux」**，状态栏会变成 `proot ✓`。

界面第二行两个按钮：`导入 proot` / `重装 rootfs`（后者只清 rootfs 重新下，不动 proot）。

#### 为什么必须走这一步

`proot` 是独立二进制（几 MB），按「不要别人的」边界作为被 `exec` 调用的组件，不塞进 APK。而 Android 10(API 29) 起对 **targetSdk ≥ 29** 的 App 加了 W^X 限制：不允许 `exec()` 自己私有数据目录里的文件。所以本工程把 **targetSdk 锁在 28**（Termux、ZeroTermux 也是这么跑 proot 的），`files/bin/proot` 才可执行。

> 如果你以后要上架 Play（要求 targetSdk 34+），就得改用 `jniLibs/arm64-v8a/libproot.so` + `useLegacyPackaging=true`，从 `applicationInfo.nativeLibraryDir` 启动，不能再用 `files/bin/`。自用/侧载不用管。

#### 备选：有电脑时用 adb（效果一样）

```bash
adb push proot /data/local/tmp/proot
adb shell "run-as com.yourname.pocketvm mkdir -p files/bin && \
           cp /data/local/tmp/proot files/bin/proot && \
           chmod 755 files/bin/proot"
```
（`run-as` 要求 APK 是 debug 包；release 包未 debuggable 时只能用上面的导入按钮。）

#### 兼容性：你下的 proot 是哪一种？

| 类型 | 能不能用 | 怎么判断 |
|---|---|---|
| **静态 aarch64** 单文件 | ✅ 最稳 | 导入时不会弹 libtalloc 警告；`file` 显示 `statically linked` |
| Termux 的 `proot` 包（动态版） | ⚠️ 多半不行 | 导入会警告「检测到 libtalloc.so 依赖」。脱离 Termux 的 `$PREFIX` 会报 `CANNOT LINK EXECUTABLE: library "libtalloc.so" not found`，还得把 `libtalloc.so`、`libandroid-shmem.so` 一起打包并 patchelf 改 DT_NEEDED |
| `proot-static` 的 32 位 armhf | ❌ | 导入会拦下「这是 32 位 ELF」 |
| x86_64 / 压缩包 / `.deb` | ❌ | 导入会拦下 |

推荐来源：**静态编译的 Android arm64 版**，例如 `build-proot-android` / `proot-portable-android-binaries` 这类项目的 aarch64 产物，或者自己用 NDK 从 `termux/proot` 源码交叉编译（静态链入 libtalloc）。直接把 Termux 里 `pkg install proot` 装出来的那个文件抠出来，通常会踩上面的动态库坑。

导入后若报 `Exec format error` / `TLS segment underaligned`，说明二进制是按旧 4KB 页编的、和 16KB 页内核不兼容，换用 NDK r28+ 重编的版本。

> 代码里已设 `PROOT_TMP_DIR`（Android 没有 `/tmp`），这是 proot 在 Android 上跑的必要条件。

### 4.3 进入环境后装工具链

```bash
apt update && apt install -y build-essential git vim neovim python3 cmake tmux
```

（第一次进 rootfs 里手动敲一次；以后可以做成 Profile 的 `first_run_apt` 自动跑。）

### 4.4 构建

- Android Studio（Ladybug 或更新）、JDK 17、**NDK r28+ / AGP 8.5.1+**、CMake
- `compileSdk 35 / minSdk 26 / targetSdk 28`（**不要改成 35**，否则 proot 无法从私有目录 exec，见 4.2），纯 Kotlin + 少量 C，无第三方 UI 库
- 首次 Sync 会编 `pty_bridge.c`；产物含 `.so`，上架 Android 15+ 必须过 16KB 对齐检查
- 别忘了 `proot` 也用同一套 NDK 重编（16KB 页设备的硬要求）

### 4.5 换机自检（买回来第一件事）

```bash
bash tools/device-probe.sh
```

会打印：Android 版本 / SDK / 内核 / `PAGE_SIZE` / 是否有 AVF 系统特性 / 是否存在 `/dev/kvm`、`/dev/gunyah`、`/dev/gzvm` / 是否能 `vm run-microdroid`。
**判据**：只要 `PAGE_SIZE=4096` 且没有 `/dev/kvm` 等节点，就安心用 PRoot，别在 AVF 上浪费时间。

### 4.6 MIUI 14 / MagicOS 保活（必做，否则必被杀）

Android 12 的 Phantom Process Killer 会 SIGKILL 后台子进程（`signal 9`），代码拦不住。逐项勾：

1. 设置 → 应用管理 → PocketVM → **省电策略：无限制**
2. **自启动** 打开
3. 最近任务卡片 **加锁**
4. App 内给前台服务 + `PARTIAL_WAKE_LOCK`（骨架已做）
5. 仍被杀，ADB 一次性关闭（风险自负）：
   ```
   adb shell "/system/bin/device_config put activity_manager max_phantom_processes 2147483647"
   adb shell "/system/bin/device_config set_sync_disabled_for_tests persistent"
   ```
6. 长任务建议进 rootfs 后用 `tmux`，App 被杀也能 `tmux attach` 回现场

## 5. 后续接 Windows 的预留点

`EngineBackend` 是抽象接口。第二版加 `WineBackend` 实现同一个接口即可，共用 rootfs、PTY、前台服务、UI，只换：

- `WINEPREFIX`（按 Profile 隔离）
- `BOX64_*` 环境变量
- Vulkan ICD / Mesa 驱动：
  - 红米 / Adreno 619 → VirGL（保守）或 Turnip 试验版
  - 荣耀平板 9 / **Adreno 710 → 默认 VirGL**；Winlator 官方矩阵把 710 归为「Turnip 不支持型号」，社区有实验性 `Turnip-710-720-722 v4.8` 带 Winlator 补丁版，属未验证构建，可手动试但别默认启用
- 启动 `wine <exe>` 而不是 `bash -l`

**注意**：两台机都不具备可用的硬件虚拟化，Windows 侧只能跑 exe（Wine + Box64 指令翻译），或 QEMU TCG 跑完整 XP/Win7（体验级）。不要承诺流畅 Win10；AVF 只能跑**同架构** ARM64 客户机，不能硬件加速 x86 Windows。

## 6. 刻意留白（由你补）

- 真正的 ANSI 终端渲染（第一版用 TextView 回显，能跑 vim 但体验粗糙）→ 换 WebView + xterm.js + 本地 WebSocket
- 多会话句柄表（现在单会话）
- 首次进入自动执行 `apt install`（现在要手敲一次，配置在 `profiles/linux-dev.json` 的 `first_run_apt`）
- `proot` 也做成首启自动下载（需要找到长期可用的静态 aarch64 直链）；目前用「导入 proot」按钮，已免 adb
- 上架 Play 时改用 `jniLibs/libproot.so` + `nativeLibraryDir`，把 targetSdk 提回 34+
- Profile 的 JSON 解析与卡片式切换 UI
- AVF 后端能力探测（换到新旗舰时才用得上）
