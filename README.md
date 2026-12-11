# PocketVM 第一版骨架

目标：**自己写的 Android App**，先跑通 Linux 程序（写代码用），后续再接 Windows Profile。
不 fork ZeroTermux / Winlator / Termux，只借鉴它们的架构思路。

## ⚡ 这个 zip 能不能「直接丢给打包软件」？

**不能一步到位，分三层看：**

| 你想做的事 | 能不能 | 怎么做 |
|---|---|---|
| 把 **zip 文件本身**拖进 Android Studio / 打包器 | ❌ | 必须先**解压成目录**，IDE 认的是 `settings.gradle.kts`，不认 zip |
| 解压后用 **Android Studio → Build → 生成 debug APK** | ✅ | 工程已补齐 gradle wrapper、`gradle.properties`、CMake；Sync 后可直接出 APK |
| 装上 APK → 全部装完能直接写代码 / 看桌面 | ✅ | **一键全自动**：授权 + 联网后只弹一次「选下载源」，其余全部自动跑完（见「一次性自动装完」） |
| 换签名 / 卸载重装后，系统和我写的代码还在 | ✅ | 数据全在 **`/sdcard/PocketVM/`**，卸载不删；且工程已配**固定签名**，以后覆盖安装不用卸载 |
| 终端显示 ANSI 颜色、vim 全屏 | ✅ | 本地 `xterm.js`（离线 assets，不联网加载 CDN）；另有「文本模式」降级 |
| 看图形桌面 | ✅ | 自动起 Xfce + TigerVNC + websockify；App **只给地址**：`127.0.0.1:5901`（裸 RFB）与 `http://127.0.0.1:6080/`（浏览器 Viewer，页面已内置） |
| proot 国内连不上镜像 | ✅ | 179 KB 整包**内置在 APK 里**，一键安装优先从 assets 装，完全不走网络；另有 7 条直链做候选 |
| 想知道装到哪一步 / 下了多少 | ✅ | 通知栏 + **应用内进度弹窗**：几/6、文件名、总计 / 已下 / 百分比 / 速度、断点续传提示 |
| 下到一半闪退 | ✅ | `.part` 存公共目录，重开自动 Range 断点续传，不重复下载 |
| 想看运行记录 | ✅ | 一启动就写 TXT：`/sdcard/Download/PocketVM-运行日志.txt`，侧栏「运行日志」一键定位 |

⚠️ **手机上的 APK 编辑器 / MT 管理器 / 在线打包器不适用**：这是 Gradle 源码工程（Kotlin + C/JNI），不是拿来反编译改现有 APK 的素材。

**装上 APK 之后你只需要做三件事**：① 连上网 → ② 给「所有文件访问权限」→ ③ 在弹出的选源窗口里挑一次镜像。**除此之外全部自动**：proot、Ubuntu 系统、自写 Viewer 页面、编译工具链、Xfce 桌面、VNC 服务、WebSocket 桥，一条龙装完并起好，浏览器打开 `http://127.0.0.1:6080/` 就能用。

点「开始自动安装」后，通知栏和**应用内弹窗**同时显示 `几/6`、当前阶段、文件名、总计 / 已下 / 百分比 / 速度。弹窗可点「后台运行」收起，服务继续装；退到后台再回 App 会自动把弹窗重新打开。

> 🔴 唯一没法替你点的是**系统权限页的开关**（Android 强制）。App 会自动弹引导、跳设置，你开完返回就自动接着装，不用再点任何按钮。
>
> 📄 从启动第一行就写日志：`/sdcard/Download/PocketVM-运行日志.txt`（也有一份在 `PocketVM/logs/`），TXT 纯文本、带时间戳、超 2 MiB 自动滚动。侧栏「工具 → 运行日志」可直接定位。
> 💥 崩溃时另写 `/sdcard/Download/PocketVM-崩溃日志.txt`（完整堆栈 + 崩溃前 40 行），侧栏「工具 → 崩溃日志」可直接打开。

> 🔴 **第一次装这版必须卸载旧版再装**：因为旧版是 debug.keystore 签的，新版换了固定签名，Android 不允许不同签名覆盖。装之前先把 `/sdcard/PocketVM/` 备份一下（如果之前已经生成过）；**从这版往后就再也不用卸载了**。

## 🎨 v0.2.3：换成现成开源图标 + 侧栏按 ZeroTermux 截图重排

### 图标：不再自己画

之前宫格图标是 `GlyphIcon.kt` 里纯 Canvas 手绘的 path（SWITCH / BOX / PENGUIN …），被嫌难看。现在全部换成**现成开源图标库的官方 SVG**：

| 来源 | 许可证 | 说明 |
|---|---|---|
| **Ant Design Icons**（阿里 / 蚂蚁集团开源） | MIT | 主体，48 个 |
| **Lucide** | ISC | 补 AntD 没有的 keyboard / snowflake / sparkles 等，6 个 |

原始 SVG 从各自官方仓库直链下载，渲染成 96px 白色透明 PNG 放 `res/drawable-nodpi/ic_*.png`，**离线可用、共 86 KB**。`ICONS.md` 逐条列了资源名、图标名、许可证。`GlyphIconView` 只负责画彩色圆底（容器样式）并把 PNG 居中贴上去，**一行自绘图形都没有了**。列表项的 emoji 也一并换成同套小圆底图标。

**关于「阿里巴巴 ICO 公用图库」**：ZeroTermux README 里那句被圈出来的是「图标使用为阿里巴巴ICO公用图库…并非商用，如有侵权立即删除」——iconfont 是平台，上面的图标由第三方上传、每个授权不一，所以原作者才会加「侵权即删」。PocketVM 同样是学习交流、不商用，但用**授权明确的官方开源图标集**更稳，观感一样是「现成图库」。没有去抠 ZT 的图标文件，也没有把它的 GPL 代码搬过来（只有布局与交互思路对齐）。

### 侧栏：按三张截图的结构摆

新增 / 重排的分组：

- **头部**：版本卡、IP 卡、**引擎卡**（`引擎：QEMU 静态 9.2 · 已装/未装`，对齐 ZT 的 `引擎：0.1.20221116`）、当前菜单、状态 chip
- **Menu 菜单**：程序菜单 / 默认菜单 / 更新 / 备份 / ＋添加菜单
- **常用功能**：3 列 7 宫格（切换源、容器切换、备份/恢复、一键装好、发行版本、QEMU、PocketVM设置），彩色圆底 + 白色图标
- **开发环境**：C / JAVA / PYTHON / PHP / NPM / 打开项目，点了直接往终端发对应命令或跳 `home/`
- **X11功能**（咱们叫 VNC，本质同一层）：X11设置→打开 `config/`、显示终端、隐藏终端、X11环境→启动 Linux、修环境→重置流水线、安装X11→起 Xfce+TigerVNC、显示键盘、隐藏键盘、VNC→只给地址。**9 项里 9 项都能点，不是空壳**
- **美化 / UI**：悬浮窗口、美化设置、字体设置、全屏模式、雪花(关)、视频背景、粒子动画、清空美化 —— 按「没有的就空着」做成占位条目，点了弹说明；**全屏模式是真实现**
- **插件 / 引擎**：AxManager 插件说明、QEMU 引擎安装、更多插件（占位）
- 原有分组（会话 / 环境与下载 / 桌面·VNC / QEMU 虚拟机 / 高级 / 视图 / 工具）保留，另外留 4 个纯空位：创建项目、ROOT/ADB、线上功能、配置终端

**折叠规则**：收起时 `removeView(body)`，卡片只剩标题行；默认展开 Menu菜单 / X11功能 / 美化·UI / 会话，其余折叠。以后加功能还是往 `groups` / `quicks` 里加一行，界面、折叠、图标自动接管。

**视觉**：配色改中性深灰（更接近 ZT 的 `#1E1F23` 抽屉 + `#2A2B31` 卡片），圆角 12dp，抽屉宽度 292→300dp，宫格圆底色调整亮饱和度。

## 🐛 v0.2.2：修掉「第 4 步解包卡半小时、不报错也不动」

### 现象

一键安装停在 `4 / 7 · 解包 Ubuntu 迷你版`，前台服务一直挂着，进度条不动、日志不滚、也不报错。26 MiB 的包不可能要半小时。

### 根因（是 v0.1.9 我自己改漏了一行）

v0.1.9 修 `bin/awk: The source file doesn't exist.` 时，把 `RootfsManager.rootfsDir` 和 staging 都改到了 **App 私有 `files/`**，并在注释里写「同分区 renameTo 必定成功」。但 `unpack()` 里的局部变量：

```kotlin
val target = File(storage, "rootfs/ubuntu")   // ❌ 仍是 /sdcard/PocketVM/rootfs/ubuntu
```

**没跟着改**。于是：

1. staging 在 `files/`（ext4/f2fs），target 在 `/sdcard`（FUSE）→ **跨分区 `renameTo` 必失败**
2. 退化到 `moveTreeNoFollow()`：把 **6994 个 tar 条目**（3497 pax 头 + 2615 文件 + 673 目录 + 207 软链接 + 2 硬链接）逐个 NIO 搬过去，每个都要 `createDirectories` + `copy(COPY_ATTRIBUTES)` + `createSymbolicLink`
3. 之前失败留下的旧树还要先 `deleteRecursively()`，同样是 FUSE 上几千次 syscall
4. `createSymbolicLink` 失败被 `runCatching` 吞掉 → **不报错**；全程没有进度回调、没有日志、没有超时 → 看起来就是死住

更糟的是：就算搬完，系统落在 `/sdcard`，而 `ProotLinuxBackend` 去私有目录找 → `isInstalled()` 永远 false → 下次又重解一遍，**死循环**。

### 实测佐证

把真实 `ubuntu-base-22.04-base-arm64.tar.gz`（27,660,560 B）拉下来，用复刻的 ustar 算法**只解析不落盘**：**6994 个条目、0.49 秒**跑完，最大单文件 4.04 MB。说明解析算法没问题，瓶颈 100% 在落盘位置。沙盒自身 IO 也慢到连 `tarfile.extractall` 都超时，所以这里不给真机秒数——但修复后是**同分区一次原子 rename**，不再逐文件搬。

### 改了什么

| 改动 | 作用 |
|---|---|
| `unpack()` 的 `target` 改成 `rootfsDir`（私有目录） | 与 staging 同分区，`renameTo` 毫秒级完成，usrmerge 软链接和权限位完整保留 |
| 不再删 FUSE 上的旧 `/sdcard/.../rootfs` | 只写一行日志；侧栏「高级 / 下载工具 → 清理旧版残留」后台慢慢删，绝不占安装流水线 |
| `untar` 加进度回调 + **3 分钟看门狗** | 每 256 个成员上报「已处理 N 个成员 · 文件名」，超时直接抛错，不再无限等 |
| `readFully / copyExactly / skipFully` 防 `read()==0` 忙循环 | 某些 ROM 的 `InflaterInputStream` 会返回 0，旧实现 off 不变 → CPU 空转无报错；连续 1000 次直接报清楚 |
| 流加 `BufferedInputStream(128 KiB)`、条目 size 上限 512 MiB | 防止 header 读歪后申请巨大 `ByteArray` |
| `InstallState.detail` + 进度弹窗 | 解包阶段转圈 + 显示实时明细；顺手修掉把步数写死成 `6` 的两处（第 7 步 QEMU 引擎原本永远显示 6/7） |

超时异常会冒泡到一键安装的 `catch` → 弹窗明确显示失败原因并干净退出前台态，**不会再挂 45 分钟**。

**升级后**：签名不变，直接覆盖安装，旧进程会被系统杀掉；`home/` 里写的代码、`downloads/` 缓存都不丢。装完建议点一次「清理旧版残留」把 `/sdcard/PocketVM/rootfs` 删掉（可能几分钟，后台执行）。

## 🖥 v0.2.0：接入 QEMU 整机引擎，PRoot + QEMU 双引擎

之前「选择系统」页里的完整 Ubuntu ISO 与 Windows 教学镜像只能归档、标着「等待对应引擎」，现在**引擎真的接上了**。

### 引擎从哪来、怎么装

用 **tomxi1997/qemu-static** 的「Android / arm64 全静态 QEMU 9.2」（`prefer_static`，vnc / qcow2 / sdl 全开）。选它是因为**静态链接、不依赖 Termux 的 `libtalloc` / `libandroid-shmem` / `$PREFIX`**——这正是 proot 动态版踩过的坑。

| 包 | 体积 | 覆盖 |
|---|---|---|
| `qemu_All-202502132142.tar.xz` | 84 MB | 全架构（推荐，一次装齐） |
| `qemu_x64-202502131801.tar.xz` | 30 MB | x86_64 / i386（只跑 Windows） |
| `qemu_Arm-202502140155.tar.xz` | 37 MB | aarch64（只跑 arm64 Ubuntu） |
| v2 `qemu_x64-202502120316.tar.xz` | 30 MB | 旧版备用 |

**解包路径是关键**：包是 `.tar.xz`，App 侧只有 `java.util.zip` 解不了（没引 xz 库）。做法是下载到公共 `downloads/` 后，用**一次性 PRoot 进程**跑 `config/qemu-setup.sh`，借容器里的 GNU tar + `xz-utils` 解包，再把静态 ELF 拷回 App 私有 `files/qemu/bin/` 并 `chmod +x`。`targetSdk` 锁 28，私有目录允许 exec —— 和 proot 同一条已验证路径。

刻意**不注入交互式终端**：`bootstrap.sh` 可能正在装 300 MB 依赖，命令会排队、轮询必然超时。一次性进程互不干扰。脚本还会把散落的固件（`bios-256k.bin` / `QEMU_EFI.fd` / `edk2-aarch64-code.fd` …）软链到 `qemu/firmware/` 供 `-L` / `-bios` 使用。

### 四个整机预设

| 预设 | 架构 / 机器 | 关键参数 |
|---|---|---|
| Windows 7 / 10 | x86_64 · q35 | `-cpu max` · 1536 MB · e1000 · `-boot order=dc` |
| Windows XP | i386 · pc | pentium3 · 512 MB · cirrus + rtl8139 |
| 完整 Ubuntu arm64 ISO | aarch64 · virt | `QEMU_EFI.fd` · virtio-blk · 同架构不翻译指令 |
| 通用 x86_64 ISO / 磁盘 | x86_64 · q35 | virtio-net · 自动按扩展名选 qcow2/vpc/raw |

一律 `-accel tcg,thread=multi`，**不写 `--enable-kvm`**——这台机没有 `/dev/kvm`。ISO 自动识别为光驱，qcow2/vhd/vmdk/img 自动挂 virtio-blk；arm64 virt 没有 IDE，光盘也走 virtio。

### 与 PRoot 桌面并行、互不抢占

| | PRoot 容器桌面 | QEMU 整机桌面 |
|---|---|---|
| VNC | `127.0.0.1:5901` | `127.0.0.1:5902` |
| 浏览器桥 | `6080` | `6081`（容器在线时自动起 websockify） |

侧栏新增「QEMU 虚拟机」分组：打开面板（选镜像 / 预设 / 内存）、安装引擎、复制地址、停止整机。宫格「QEMU 整机」直达面板。「VNC 连接地址」弹窗同时给两套地址。

**一键安装的联动**：勾了完整 Ubuntu / Windows 时，流水线自动追加第 7 步「准备 QEMU 引擎」；如果只勾整机镜像而没勾迷你版，会**自动补装一份 Ubuntu 迷你版**——因为解包 `.tar.xz` 需要容器。引擎装失败只警告，不把已经可用的容器桌面判成失败。

### 如实边界

- **TCG 软件模拟、无 KVM**：x86 Windows 是指令级逐条翻译，开机很慢，体验级；arm64 Ubuntu 虽同架构不翻译指令，但仍要模拟整机设备，也快不起来。
- 沙盒网关对 GitHub release / 国内镜像 / 下载站统一 403，**这些直链我没能实测通断**。App 里「安装引擎」弹窗会逐条测速并如实显示 `✗ 连不上 / 返回网页`，开代理的用户选官方直链即可。别把「列出来了」当成「验证过能下」。
- 教学镜像是 `.tar.gz` 包，需先在容器里 `tar -xzf` 解出里面的 vhd / qcow2 才会出现在镜像列表里；教学包注明仅供学习研究，版权风险自担。
- 没有 Android SDK/NDK，这版仍是**静态校验 + 逐字节回读**，没跑真编译和真机启动。

## 🔧 v0.1.9：修解包报错 + 下载前先选系统 + 侧栏收起/图标整理

### 1. 修掉截图里 `4/6 解包系统` 的 `bin/awk: The source file doesn't exist.`

**根因链**（不是下载坏了，校验是通过的）：
- `rootfs` 放在 `/sdcard/PocketVM/rootfs/`，而 staging 在 `/data/user/0/.../files/rootfs/.staging` → **跨分区 `renameTo` 必然失败**
- 退化到 `staging.copyRecursively(target)`；Kotlin 的 `copyRecursively` **会跟随符号链接**
- ubuntu-base 是 usrmerge（`bin → usr/bin`），解包时源还没排到的硬链接被退化成软链接，暂时悬空 → 复制时抛 `NoSuchFileException: …/bin/awk: The source file doesn't exist.`

**三处一起改**：
| 改动 | 作用 |
|---|---|
| rootfs 落到 App 私有 `files/rootfs/ubuntu` | 同分区改名必定成功，符号链接 / 权限位 / exec 位完整保留；顺带修掉 FUSE 上 Gradle 缓存与文件锁的怪错 |
| `untar` 硬链接**延迟到整包解完第二遍处理** | 源文件那时一定存在，直接复制成实体文件，不再产生悬空链接 |
| 兜底搬移换成 `moveTreeNoFollow`（NIO 不跟随链接） | 极少数 ROM 拒绝改名时也不会再炸 |

下载缓存仍在公共 `downloads/`，重装 APK 只是重新解包，**不用重下 26 MiB**。

### 2. 下载之前新加一页：先选装哪些系统

三套**可任意组合**（只选一个 / 选两个 / 三个全选），每套都列「官方主站 + 国内镜像」并并发测速：

| 系统 | 体积 | 引擎 | 行为 |
|---|---|---|---|
| Ubuntu 迷你版 | 26 MiB | PRoot · **当前可用** | 解包 → 装工具链与桌面 → 直接能跑 |
| 完整 Ubuntu | ~1.9 GiB | 完整系统引擎 · 第二版 | 下载归档到 `downloads/`，**不引导 ISO** |
| Windows 映像 | 教学镜像 | QEMU 引擎 · 第二版 | 下载归档到 `downloads/`，**不模拟 x86** |

**如实边界**：PocketVM 是用户态 PRoot 容器，不是整机虚拟机。后两类现在只负责「下载 + 校验 + 归档」，选择页和进度弹窗里都写明「等待对应引擎」，不会假装能启动。只勾了它们时安装会正常收尾，并提示「本次没有可启动的容器」。

- 完整 Ubuntu 官方源 `cdimage.ubuntu.com/releases/22.04/release/ubuntu-22.04.5-live-server-arm64.iso`（官方目录已确认 1.9 G），国内列清华 / 阿里云 / 中科大 / 网易
- Windows 列 ZeroTermux 下载站的 Win7 / WinXP 教学包，另留「自定义直链」输入框；教学镜像注明仅供学习研究、版权风险自担
- ISO 不是 gzip，测速器按 `MirrorItem.gzip` 跳过 `1f8b` 魔数检查
- 两类大文件都走断点续传，有 `SHA256SUMS` 就严格校验，没有就做大小 + 非 HTML 检查

⚠️ 沙盒网关对这些域名统一返回 403，**我没能在这里实测通断**；App 里的测速弹窗会如实显示「✗ 连不上 / 返回网页」，开代理的用户选官方主站即可。别把「列出来了」当成「我验证过能下」。

### 3. 侧栏这轮整理

- **收起就是收起**：之前 `GONE` 在嵌套 weight 的 LinearLayout 上仍留整块空白（截图 2、3）。现在折叠直接 `removeView(body)`，展开再 `addView`，卡片收起后只剩标题行、高度归零
- **图标重画**：去掉 emoji + 纯色圆，换成纯 Canvas 自绘的线性描边图标（切换 / 立方体 / 备份 / 闪电 / 企鹅 / 显示器 / 齿轮 / 终端 / 文件夹 / 层叠），配色和描边统一，学 ZeroTermux 那种克制风格，不引任何图片资源
- **「切换源」和「下载」彻底分开**：宫格「切换源」只写偏好、**不启动任何下载**；新增宫格「选择系统」打开新向导；原先塞在「环境与下载」里的一堆下载按钮收进默认折叠的「高级 / 下载工具」组
- proot 已内置进 APK，首启不再单独问一次源

## 🗂 v0.1.8：侧栏改成 ZeroTermux 那种「收纳式」

对齐截图里的结构，但功能按 PocketVM 自己的来：

**头部三张卡**
- `PV 0.1.8 · 0.1.8 ›` → 点一下看「关于」
- `IP` → 自动枚举本机 IPv4，最多显示两行（子线程读，不卡主线程）
- `当前菜单: 程序菜单 ∨` → 点一下切四种视图：`程序菜单` / `全部展开` / `全部收起` / `仅常用功能`，选择会记住

**常用功能**：3 列圆形图标宫格，可折叠。7 个位置——切换源、容器切换、备份/恢复、一键装好、发行版本、引擎 / Windows（预留）、PocketVM 设置。
备份/恢复是**真功能**：把 `/sdcard/PocketVM/home` 打成标准 ZIP 存到 `downloads/`，恢复时列出来选一个解压回去，带 zip-slip 防护，纯 Java 实现不依赖 `tar`。

**可折叠分组**：会话、环境与下载、桌面 / VNC、视图、工具，外加 6 个**收纳位**：
`创建项目` / `美化 / UI` / `插件 / 引擎` / `ROOT / ADB` / `线上功能` / `配置终端`。
空分组会显示「暂无功能 · 这是收纳位」，不假装能用；`插件 / 引擎` 里放了一条 AxManager 插件的说明。

### ★ 以后加功能只要一行

全部由 `MainActivity.buildDrawer()` 里的数据驱动，界面、折叠、菜单切换自动接管：

```kotlin
Group("美化 / UI", listOf(
    Entry("🎨", "主题色", "换强调色") { /* 你的实现 */ },
)),
```

宫格同理，往 `quicks` 里加一个 `Quick("🔧", "新功能", "#颜色") { ... }` 就自动排进网格。
不用改布局 XML、不用改渲染代码、不用动折叠逻辑。

## 🔴 v0.1.7：修复「打开直接闪退」

用户实测日志（Android 12 / SDK 31）显示：**每 5~6 秒重复一次「PocketVM 启动 → onCreate → onResume」，且日志里完全没有崩溃堆栈**。定位结果：

**根因**：`AppLog` 里所有线程共用同一个 `SimpleDateFormat`，且 `format()` 在同步锁之外。选源向导一弹出就并发跑 12 条测速线程，全部调 `AppLog.i("SPEED", …)`；`SimpleDateFormat` 内部 Calendar 被多线程踩坏，抛异常时还没来得及写文件 → TXT 里看不到任何错误、进程直接死。而「一打开就自动从断点续跑」又立刻触发同一条路径，于是形成 **打开 → 崩 → 再打开 → 又崩** 的循环，正好对上日志里规律的重启。

**这轮改了什么**

| 问题 | 修复 |
|---|---|
| 日志组件自己把 App 弄崩 | `SimpleDateFormat` 的格式化收进独立锁（原来裸调且无同步）；`write()` 整体 `try/catch(Throwable)`，写盘放同步块内 —— **日志永不抛异常** |
| 崩溃原因查不到 | 装全局 `UncaughtExceptionHandler`：堆栈 / 线程 / Android 版本 / 崩溃前 40 行日志写进 `/sdcard/Download/PocketVM-崩溃日志.txt`，再交回系统默认处理 |
| 崩了还自动装，循环闪退 | 写 `last_crash` 标记；10 分钟内崩过就**暂停自动安装**，弹窗告诉你路径，可选「仍要继续 / 看完整堆栈 / 先不装」。侧栏「工具 → 崩溃日志」也能随时看 |
| 选源向导弹两回 | 之前 `onCreate(900ms)` + `onResume(400ms)` 各触发一次自动启动，两个向导各起 12 条测速线程。现在只在 `onResume` 触发一次 |
| 异步回调打在已销毁的 Activity 上 | 测速回调 / Toast / 弹窗 `show()` 全部加 `isFinishing / isDestroyed` 检查与 `try/catch(Throwable)`；`MirrorBench` 线程池任务体整体兜异常 |
| Android 12 前台服务启动异常 | `startForegroundService` / `startForeground` / 通知刷新 / 服务回调全部兜异常，不再让未捕获异常冒到主线程 |

> 如果装上 v0.1.7 之后还闪退，**这次一定能拿到证据**：打开 `/sdcard/Download/PocketVM-崩溃日志.txt` 发我即可。之前的版本没有崩溃捕获，所以只能靠日志规律反推。

## 🆕 v0.1.6 这轮加的五件事

| # | 你要的 | 落地 |
|---|---|---|
| 1 | 弹通知的同时，App 里也弹窗显示几/6、文件多大、下了多少 | `InstallProgressDialog` + `InstallState`：点「开始自动安装」立刻弹窗，显示阶段大字、6 步清单、文件名、**总计 / 已下 / 百分比 / 速度**、断点续传提示、最近 7 行日志。退后台再回来会自动把弹窗重新打开；「后台运行」只关窗不停服务 |
| 2 | proot 国内全连不上，再找一个 | **把 179 KB 整包直接内置进 APK assets**（`assets/proot/`），一键安装优先从内置装，**零网络依赖**，这是决定性修复。另外新增 4 条直链（你的公开仓库 + jsDelivr 三个 CDN 域名），连同原 3 条共 7 条一起测速，谁通选谁 |
| 3 | 手机版窗口文字显示不全 | 顶栏 chip 只显示短状态、完整状态移到可换行的底部栏；抽屉宽度按屏宽动态算（最多 292dp、右侧至少留 40dp）；菜单行/文件行/测速行全部加省略；长文本弹窗统一包 ScrollView；文件管理快捷栏改横向滑动 |
| 4 | 一运行就写 TXT 日志，放普通用户找得到的地方 | `AppLog`：从 `MainActivity.onCreate` 第一行就开始写，追加、带时间戳、超 2 MiB 滚动。两个落点：`/sdcard/PocketVM/logs/PocketVM-运行日志.txt` 和 **`/sdcard/Download/PocketVM-运行日志.txt`**（打开文件管理器就能看到）。侧栏「运行日志」一键定位 |
| 5 | 下到一半闪退要能断点续下 | proot 下载器补齐 HTTP Range 续传（原来只有 rootfs 有）；`.part` 存公共 `downloads/`，闪退不丢；重开 App 自动从断点继续，弹窗明确显示「↺ 从 X MiB 继续」。服务被 `START_STICKY` 拉起时不再盲目起会话，交给 Activity 触发续跑 |

> 关于 ② 的实话：沙盒出口把大多数 GitHub 加速站统一 403，没法替你验证国内手机到底哪个通。所以**没有把希望押在新链上**——内置整包才是 100% 能装上的那条；新链只是给测速弹窗多几个候选，通不通你手机自己一眼能看到。

## 🆕 这版解决的四个问题

| 现象 | 根因 | 修法 |
|---|---|---|
| 终端全是 `[?2004l`、`[33m`、方块 | 第一版用 `TextView` 直接回显 PTY 字节，ANSI 转义没渲染；且 UTF-8 按 8KB 分块解码会切断中文 | 换成本地 `xterm.js`，原始字节进 JS 的 `TextDecoder(stream)`；保留 `AnsiFilter` 文本降级 |
| 每次构建签名不同 → 只能卸载重装 → 写的东西全丢 | debug 构建各自生成 keystore，Android 拒绝不同签名覆盖安装 | 统一到私有 `signature-key` 仓库的 `pocketVM.jks`（构建时下载到 `keystore/pocketvm-release.jks`），`build.gradle.kts` 让 **debug 与 release 共用**同一签名；同时把数据迁出私有目录 |
| 想要用户目录下的共享目录 | 原来用 `getExternalFilesDir()`，**卸载时一样被删** | 迁到公共 `/sdcard/PocketVM/`，`home/` 绑定成容器 `/root`，整个根绑定成 `/mnt/host` |
| 想看图形桌面 | 容器里没有 X server / VNC | `config/start-desktop.sh` 装 Xfce + TigerVNC，只监听 `127.0.0.1:5901`；App 只展示/复制地址，不绑定任何客户端 |

**顺手修了一个更要命的**：官方 `ubuntu-base` 的 `/etc/resolv.conf` 是 **0 字节**、`sources.list` 指向国内基本不通的 `ports.ubuntu.com`、且**完全没有 CA 证书**。这就是你截图里 `apt` 反复 `Ign: ... ports.ubuntu.com` 的真正原因。现在安装时会自动写入国内 https 源、DNS、`ca-certificates.crt` 和 apt 超时配置，`apt update` 能真正跑通。

### 一次性自动装完（首启只弹一次选源）

```
App 启动
  ├─ 已完成（config/BOOTSTRAP_DONE）→ 什么都不弹，直接可用
  ├─ 没存储权限 → 弹一次引导 → 跳系统设置 → 返回 onResume 自动继续
  ├─ 没联网 → 只提示「联网后重开自动继续」，不弹选源（避免全红）
  └─ 权限✓ 网络✓ → 弹一次「一键安装 · 选下载源」
       左边系统镜像 5 条 + proot 引擎 3 条，并发测速，各自动预选最快
       你只点「开始自动安装」（可改源 / 重新测速），此后不再有任何弹窗

前台服务里的 6 步流水线（状态栏与通知栏实时显示 n/6）：
  1/6  建 /sdcard/PocketVM/ 骨架 + 释放 assets
       · config/start-desktop.sh、config/bootstrap.sh
       · config/vnc-viewer/{index.html,app.js,rfb.js}  ← 你自写 Viewer 的内置副本
  2/6  下载 proot 整包 175 KB → SHA-256 → 装到私有 bin/ + libexec/
  3/6  下载 ubuntu-base 26 MiB → SHA-256 → 解包（补 apt 源 / DNS / CA）
  4/6  起会话
  5/6  容器内自动跑 bootstrap.sh：apt 装 gcc/git/vim/python3/cmake/tmux
       + Xfce + TigerVNC + websockify（首次约 300 MB）
  6/6  bootstrap.sh 自动调 start-desktop.sh：起 :1 与 6080 桥 → 写完成标记

完成：裸 RFB 127.0.0.1:5901 · 浏览器 http://127.0.0.1:6080/
```

**断点续跑**：每一步先查「是否已装好」，装好就跳过。断网、被杀、切后台回来重开 App，会从断点接着走，**不会重复下载 26 MiB，也不会重复 apt 300 MB**。容器脚本用 `mkdir` 原子锁 + 双完成标记（`config/BOOTSTRAP_DONE` 与 `home/.pocketvm_bootstrap_done`）保证幂等；失败写 `BOOTSTRAP_FAILED`，App 立刻停止等待而不是干等 45 分钟。

**每次开会话都自动拉起桌面**：`startSession()` 会往 PTY 注入一次 `bash /mnt/host/config/bootstrap.sh`，已有依赖就秒过、只把 VNC 和桥重新起来；会话结束被 `--kill-on-exit` 回收也不影响下次。

**内置 Viewer 的边界**：APK 里预置的是 `whr0115/pocketvm-vnc-viewer` 在 `4834594` 的三个页面文件。`ensureViewerAssets()` 只在**文件不存在时**释放——你后来自己放了新版 / 改过的页面不会被覆盖，两边仍可各自独立维护。App 管理的两个脚本用 `.assets_version` 版本戳升级，保证旧版不会缺 websockify 桥。

### 从解压到出 APK（第一次约 10~20 分钟，需联网）

1. 解压 `PocketVM-第一版骨架.zip`，得到目录 `PocketVM/`
2. **Android Studio（Ladybug 或更新）→ File → Open → 选 `PocketVM/` 目录**（不是选 zip）
3. 装好 **JDK 17、NDK r28+、CMake 3.22.1**（SDK Manager 里勾）；首次 Sync 会自动下载 Gradle 8.7 + AGP 8.5.2 + Kotlin 2.0.0
4. 菜单 **Build → Build App Bundle(s) / APK(s) → Build APK(s)**，产物在 `app/build/outputs/apk/debug/`
5. 装到平板 → 连网 → 点「存储权限」→ 返回 App 自动弹选源窗 → 点「开始自动安装」→ 跑 **2. 验收标准**

也可以命令行：`./gradlew :app:assembleDebug`（Windows 用 `gradlew.bat`）。

> ⚠️ **从旧版升级要卸载一次**（签名换了，见 4.7）。旧版 `targetSdk 35` 在 Android 10+ 还会被 SELinux 禁止执行私有目录里的 proot（W^X 限制），新版已锁到 28。卸载不会删 `/sdcard/PocketVM/`，重装后系统会自动复用。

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

- **16KB 页**：`getconf PAGE_SIZE` 返回 `16384` 时，所有自带 `.so` 必须 NDK r28+ / AGP 8.5.1+ 重编并按 16KB 对齐，否则装不上或闪退 。骨架保留 `compileSdk 35`，但把 **`targetSdk` 锁在 28**（绕开 W^X，见 4.2）；`CMakeLists.txt` 显式加了 `-z,max-page-size=16384`。注意 Play 的 16KB 强制要求只针对 targetSdk 35+ 的上架应用，自用侧载不受此限，但内核真是 16KB 页时旧二进制仍可能加载失败。**`proot` 同理**：用 4.2 的直链整包（NDK 构建、静态链 talloc）；若报 `Exec format error` / `TLS segment underaligned`，说明该构建是旧 4KB 页的，需换 NDK r28+ 重编版本。rootfs 内二进制若出现同类加载失败，也是 ELF 对齐问题。返回 `4096` 则无事。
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
| `proot` + `loader` | 路径重写 / 免 root 容器 | 上游静态 aarch64 预编译整包，运行时从 4.2 的 HTTPS 直链下载，装到 `files/bin/` 与 `files/libexec/proot/` |
| Ubuntu ARM64 rootfs | 标准 glibc 用户空间 | Ubuntu 官方 ubuntu-base，国内镜像 HTTPS 直链下载（见 4.1），SHA-256 校验后解压 |
| bash / gcc / git / neovim | 你要跑的 Linux 程序 | 进 rootfs 后 `apt install` |
| xterm.js 5.3.0 + fit addon | 终端 ANSI 渲染 | MIT，min 文件放 `assets/term/`，**离线加载** |

App 本身（UI、会话调度、PTY、前台服务、Profile 管理、rootfs 生命周期）全部自己写。

⚠️ **许可证**：不要复制 ZeroTermux 的 Java 代码 —— 它声明 GPL 且写了「禁止商用」。本骨架只参考「PRoot + Profile + 前台会话」这个架构思路。各独立组件分发时自行核对许可证：proot 本体 GPL（构建仓库 `green-green-avk/build-proot-android` 标 MIT），rootfs 内为 Ubuntu 各包许可证，二者都**只作为独立二进制被调用、不链接进 App**。

## 2. 第一版验收标准

在这台真机上：

1. 装 APK → 连网 → 点「存储权限」开「所有文件访问权限」→ 返回 App **自动弹出唯一一次选源窗**，状态栏出现 `共享目录 ✓ /sdcard/PocketVM`
2. 选源窗里系统镜像 5 条 + proot 3 条都显示延迟 / MB/s，不可用标 ✗，各自动预选最快；开代理的人把两组都改成「主站」也能保存 → 点「开始自动安装」后**不再有任何弹窗**
3. 状态栏 / 通知栏依次出现 `一键安装 1/6 … 6/6`；终端能看到各步日志；期间切后台不被立刻杀
4. 全部跑完 → 状态栏变 `已装好`；`gcc --version` / `git --version` / `python3 --version` 都可用，**bash 提示符正常、没有方块乱码**
5. `apt update` 能真正跑完（不再反复 `Ign: ports.ubuntu.com`）
6. `vim` 能进全屏编辑、中文不碎（说明 xterm.js + PTY + `TIOCSWINSZ` 都通了）
7. 在 `/root` 里 `echo hi > a.txt` → 卸载 APK → 重装 → `cat /root/a.txt` 还在；且**不再重新下载 / 不重复 apt 300 MB**
8. 点「VNC 连接地址」看到 `127.0.0.1:5901` 与 `http://127.0.0.1:6080/` 并能分别复制 → 浏览器打开 6080 直接看到 Xfce 桌面（页面已内置，不用手动放文件）；全程不出现任何应用商店/下载页跳转
9. 中途断网 / 强杀 App → 重开自动从断点续跑，不重复下载；`config/BOOTSTRAP_FAILED` 出现时 App 立刻停止等待而不是干等
10. 侧栏「重选下载源」可随时重新测速改选；「重置一键安装」清标记重跑（不删系统与代码）
11. 切后台 10 分钟回来会话还在；点「停止」进程组被干净回收
12. ☰ 打开侧栏 → 点「文件管理」→ 能进 `home/`、能预览 `config/start-desktop.sh`
13. 进 `vim` 后点底栏 `ESC` 能退回普通模式；点 `CTRL` 再点 `C` 能发 `\u0003` 中断；`↑` 能翻历史；侧栏可把整条键盘隐藏

## 3. 目录结构

```
PocketVM/
├── keystore/pocketvm-release.jks      # ★ 固定签名（构建时从私有 signature-key 仓库下载，不进本仓库）
├── gradlew / gradlew.bat             # Gradle wrapper 脚本（已含 jar）
├── gradle/wrapper/                   # gradle-wrapper.properties → Gradle 8.7
├── gradle.properties / settings.gradle.kts / build.gradle.kts
├── app/build.gradle.kts              # compileSdk 35 / targetSdk 28、NDK r28、固定签名
├── app/src/main/cpp/pty_bridge.c      # 自研核心：PTY + fork + exec（NDK）
├── app/src/main/assets/
│   ├── term/                         # xterm.min.js / css / fit addon / index.html（离线）
│   ├── config/                       # sources.list、cacert.pem、
│   │   ├── start-desktop.sh          #   TigerVNC :1 + 可选 websockify 桥
│   │   └── bootstrap.sh              #   容器内幂等初始化：工具链 + 桌面 + 起服务
│   ├── proot/                        # ★ 内置 proot 整包（179 KB），国内连不上网也能装
│   │   └── proot-android-aarch64.tar.gz
│   └── vnc-viewer/                   # 自写 Viewer 内置副本（4834594）：
│       ├── index.html / app.js / rfb.js   #   只在目标文件不存在时释放，不覆盖用户新版
├── app/src/main/java/.../
│   ├── PtyBridge.kt                   # JNI 封装 + 原始字节通道
│   ├── TerminalRenderer.kt            # WebView + xterm.js 渲染 / AnsiFilter 文本降级
│   ├── StorageManager.kt              # /sdcard/PocketVM 权限与目录骨架
│   ├── DownloadPrefs.kt               # MirrorCatalog / MirrorBench / 用户选源持久化
│   ├── MirrorPicker.kt                # 单个镜像测速弹窗（侧栏手动入口）
│   ├── BootstrapWizard.kt             # ★ 一次弹窗同时选系统源 + proot 源，并发测速
│   ├── BootstrapManager.kt            # ★ 首启引导：权限 / 网络 / 完成标记 / 断点续跑
│   ├── AppLog.kt                      # ★ 线程安全 TXT 日志 + 全局崩溃捕获 + 崩溃标记
│   ├── ImageCatalog.kt                # 三套系统镜像目录（迷你 / 完整 Ubuntu / Windows）+ 选择偏好
│   ├── ImageDownloader.kt             # GB 级 ISO / 教学镜像通用下载（断点续传 + 可选校验）
│   ├── SystemChoiceWizard.kt          # 下载前的「选系统 + 选源 + 测速」页，可多选
│   ├── GlyphIcon.kt                   # 纯 Canvas 自绘宫格图标，替代 emoji
│   ├── QemuEngine.kt                  # ★ 整机预设 / 命令拼装 / 静态 ELF 安装 / 镜像扫描
│   ├── QemuEngineDownloader.kt        # QEMU 静态包直链 + 断点续传 + 多源测速
│   ├── QemuWizard.kt                  # QEMU 面板 + 引擎安装选源弹窗
│   ├── config/qemu-setup.sh           # 容器内 tar -xJf 解包 + 固件软链（assets/）
│   ├── RootfsManager.kt               # ★ 硬链接两遍解包 + 不跟随链接搬移（修 awk 报错）
│   ├── InstallState.kt                # ★ 安装实时状态（几/6、文件名、总/已下、速度、断点）
│   ├── InstallProgressDialog.kt       # ★ 应用内进度弹窗（与通知栏同步）
│   ├── FileBrowser.kt                 # 右侧文件管理（横滑快捷栏 / logs 定位 / 文本预览）
│   ├── VncClientHelper.kt             # 裸 RFB / 浏览器双地址展示与复制 + 可选自定义客户端包名（默认空）
│   ├── ExtraKeyBar.kt                 # 多功能键盘（ESC/TAB/Ctrl/Alt/方向键/F1-F6）
│   ├── EngineBackend.kt               # 引擎抽象（Linux / Windows 双 Profile 预留）
│   ├── ProotLinuxBackend.kt           # 拼 proot 命令 + 挂载 home/shared/host
│   ├── RootfsSource.kt / RootfsDownloader.kt
│   ├── RootfsManager.kt               # SHA-256 / tar 解包 / apt 源·DNS·CA / assets 释放
│   ├── ProotSource.kt / ProotInstaller.kt / ProotImporter.kt
│   ├── SessionService.kt              # ★ 前台服务：6 步一键流水线 + 会话自动起桌面
│   └── MainActivity.kt                # 终端 UI / 首启引导 / 侧栏 / 桌面·VNC 菜单
├── profiles/linux-dev.json            # Profile 环境变量清单
├── scripts/build-release.sh           # 一键构建发布
├── tools/device-probe.sh              # adb 换机自检
└── tools/fetch-rootfs.sh              # 可选：把 rootfs 塞进 assets（离线内置）
```

## 4. 跑起来

### 4.1 Ubuntu 镜像从哪找（不用网盘，全是 HTTPS 直链）

用的是 **Ubuntu 官方 `ubuntu-base`**：给容器 / chroot 准备的最小 rootfs，ARM64，**tar.gz**（所以复用自研解包器，不用额外引 xz 库），压缩后 **27,660,560 字节（26.4 MiB）**，解包后约 **72 MiB**。

**主直链（腾讯云，2026-12-09 实测最优）：**
```
https://mirrors.cloud.tencent.com/ubuntu-cdimage/ubuntu-base/releases/22.04/release/ubuntu-base-22.04-base-arm64.tar.gz
```
完整 27,660,560 字节、gzip 魔数正常、SHA-256 与官方 `SHA256SUMS` 完全一致，`SHA256SUMS` 本身也能读到。

**其它候选（App 内「镜像测速」会逐个列出并真实测速）：**

| 源 | 地址 | 实测状态 |
|---|---|---|
| 上海交大 SJTU | `https://mirror.sjtu.edu.cn/ubuntu-cdimage/ubuntu-base/releases/22.04/release/` | 可用过，偶发返回 200 的 HTML 反爬页 |
| 清华 TUNA | `https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntu-base/releases/22.04/release/` | 该路径常 403 |
| 中科大 USTC | `https://mirrors.ustc.edu.cn/ubuntu-cdimage/ubuntu-base/releases/22.04/release/` | 该路径常 403 |
| **Ubuntu 官方主站** | `https://cdimage.ubuntu.com/ubuntu-base/releases/22.04/release/` | 国内常 403，**开代理时可选** |

> 所有源都不是网盘，是 HTTPS 直链、支持 Range 断点续传。测速弹窗会同时校验 HTTP 状态、`Content-Type` 和 gzip 魔数 —— 返回网页冒充镜像的会被标成「不可用」，不会骗你。

校验值（27,660,560 字节）：
```
6dd67ec02fdc64b5bba4125066462d01e66a2ae14c4c9e571541fba617d7e721 *ubuntu-base-22.04-base-arm64.tar.gz
```

想锁死版本、校验值永不变，用固定 point release（同目录）：
`ubuntu-base-22.04.5-base-arm64.tar.gz` → `075d4abd2817a5023ab0a82f5cb314c5ec0aa64a9c0b40fd3154ca3bfdae979f`

`RootfsSource.kt` 存文件名与兜底校验值；**实际用哪个源由 `DownloadPrefs` / `MirrorCatalog` 决定**（见 4.12，下载前先测速让用户挑）。`RootfsDownloader.kt` 会：
1. 先 GET `SHA256SUMS` 拿当前校验值（拿不到才用内置值）
2. 从「选中源」开始，其余按序 fallback
3. 带 `Range` 断点续传（`.part` 落盘，中断后重进接着下）
4. 下完算 SHA-256，不符就删残片换镜像
5. 交给 `RootfsManager` 解包到 **`/sdcard/PocketVM/rootfs/ubuntu`**（见 4.8，卸载不删），保留 tar 里的 **可执行权限位**（否则 `/bin/bash` 跑不起来），并自动补齐 apt 源 / DNS / CA（见 4.11）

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

### 4.2 proot 的下载地址，以及怎么装

#### 直链（非网盘，实测 2026-12-08 全部 200、字节一致）

```
https://cdn.jsdelivr.net/gh/green-green-avk/build-proot-android@master/packages/proot-android-aarch64.tar.gz
https://raw.githubusercontent.com/green-green-avk/build-proot-android/master/packages/proot-android-aarch64.tar.gz
https://github.com/green-green-avk/build-proot-android/raw/master/packages/proot-android-aarch64.tar.gz
```

上游仓库：https://github.com/green-green-avk/build-proot-android/tree/master/packages （MIT）

- 文件名：`proot-android-aarch64.tar.gz`
- 大小：**179,448 字节（175 KB）**
- SHA-256：`9629eb30cdf86e95c6ba681f8ab89c6fdaa9eca093d5577163513c99af5ca281`

包内 4 个文件（已解包实测）：

| 路径 | 大小 | 说明 |
|---|---|---|
| `root/bin/proot` | 209 KB | PIE aarch64，`DT_NEEDED` **只有** `libdl.so` / `libc.so`（都是 Android 系统库） |
| `root/bin/proot-userland` | 212 KB | USERLAND 变体，本工程不用 |
| `root/libexec/proot/loader` | 5.5 KB | 静态 ELF，PRoot 注入 guest 进程用，**必须有** |
| `root/libexec/proot/loader32` | 5.8 KB | 32 位 guest 用 |

#### 为什么是它，不是 Termux 的 proot

把 USTC 镜像上的官方 `proot_5.1.107.104_aarch64.deb` 解包实测过：它是动态 PIE，`DT_NEEDED = libtalloc.so.2 + libandroid-shmem.so`，`RUNPATH` 还硬编码 `/data/data/com.termux/files/usr/lib`。脱离 Termux 直接抠出来必报 `CANNOT LINK EXECUTABLE`。上面这个包把 talloc **静态链进去**了，上游描述就是 "statically linked with libtalloc, with unbundled loader and freely relocatable"，只依赖 Bionic 系统库，放哪都能跑。

#### 装法 A：内置整包（v0.1.6 起默认，国内网络全失败也能装）

包只有 **179 KB**，直接放进 `app/src/main/assets/proot/proot-android-aarch64.tar.gz`。一键安装第 2 步会先用 `ProotInstaller.installBundled()` 从 assets 装，**完全不走网络**；SHA-256 校验通过后解包成 `files/bin/proot` + `files/libexec/proot/loader(,loader32)`。

这是「国内所有路径都连不上」的决定性修复：APK 装上就有，不需要任何镜像站。手动点「启动 Linux」时也优先用内置包。

#### 装法 A2：走直链（内置包不可用 / 想换版本时）

选源弹窗里 proot 一组现在共 **7 条**，并发测速后自动选最快：

| 源 | 地址前缀 | 说明 |
|---|---|---|
| jsDelivr · 自建源（新） | `cdn.jsdelivr.net/gh/whr0115/pocketvm-vnc-viewer@main/assets/` | 把同一整包传到你自己的公开仓库，换域名避开原上游 |
| jsDelivr Fastly / Gcore（新） | `fastly.jsdelivr.net` / `gcore.jsdelivr.net` | 备用 CDN 节点，部分运营商能通 |
| GitHub raw · 自建源（新） | `raw.githubusercontent.com/whr0115/pocketvm-vnc-viewer/main/assets/` | 建议开代理 |
| 原上游 3 条 | `cdn.jsdelivr.net` / `raw.githubusercontent.com` / `github.com` 的 `green-green-avk` 仓库 | 保留作 fallback |

下载器带 **HTTP Range 断点续传**，`.part` 存 `/sdcard/PocketVM/downloads/`，闪退重开接着下。测速会校验 gzip 魔数，返回 HTML 反爬页的会标 ✗ 且不会写进 `.part`。

> 沙盒出口把大部分 GitHub 加速站统一 403，没法替你验证国内手机哪个通 —— 所以内置包才是主方案，上面这些只是候选。谁通谁不通，你手机上的测速弹窗一眼能看到。

点 **「下载 proot」**：自动按选中源 + fallback 顺序下载，校验 SHA-256 后解包成：

```
files/bin/proot
files/libexec/proot/loader      ← 正好是 proot 默认的 ../libexec/proot/loader
files/libexec/proot/loader32
```

全部 `chmod +x`，状态栏变成 `proot ✓（含 loader）`。启动时 env 还会显式给一份 `PROOT_LOADER` 兜底。

#### 装法 B：手动下载后导入

浏览器/下载器打开上面任一链接 → 点 **「导入 proot」** 选这个 `.tar.gz` → App 同样自动解包安装。导入器会嗅 gzip 魔数判断整包；选成 ELF 单文件也能放进去，但会明确警告缺 loader。

> ⚠️ **别只导入单个 `proot` 文件**：它运行时要找 loader，只抠主程序会报 `loader was not found or doesn't work`。一定用整包。

界面第二行三个按钮：`下载 proot` / `导入 proot` / `重装 rootfs`（后者只清 rootfs 重新下，不动 proot）。

#### 为什么必须走这一步

`proot` 是独立二进制（约 200 KB + 两个 loader），按「不要别人的」边界作为被 `exec` 调用的组件：**整包 `.tar.gz` 内置在 APK assets 里，运行时再解到 App 私有目录执行**（不是把 ELF 直接打进 APK）。而 Android 10(API 29) 起对 **targetSdk ≥ 29** 的 App 加了 W^X 限制：不允许 `exec()` 自己私有数据目录里的文件。所以本工程把 **targetSdk 锁在 28**（Termux、ZeroTermux 也是这么跑 proot 的），`files/bin/proot` 才可执行。

> 如果你以后要上架 Play（要求 targetSdk 34+），就得改用 `jniLibs/arm64-v8a/libproot.so` + `useLegacyPackaging=true`，从 `applicationInfo.nativeLibraryDir` 启动，不能再用 `files/bin/`。自用/侧载不用管。

#### 备选：有电脑时用 adb（效果一样，注意要带 loader）

```bash
# 先在开发机解包
tar -xzf proot-android-aarch64.tar.gz
adb push root/bin/proot            /data/local/tmp/proot
adb push root/libexec/proot/loader /data/local/tmp/loader
adb shell "run-as com.yourname.pocketvm sh -c '\
  mkdir -p files/bin files/libexec/proot && \
  cp /data/local/tmp/proot  files/bin/proot && \
  cp /data/local/tmp/loader files/libexec/proot/loader && \
  chmod 755 files/bin/proot files/libexec/proot/loader'"
```
（`run-as` 要求 APK 是 debug 包；release 包未 debuggable 时只能用 App 内按钮。）

#### 兼容性：别的 proot 能不能用

| 类型 | 结论 |
|---|---|
| 上面的 `proot-android-aarch64.tar.gz` **整包** | ✅ 推荐，只依赖系统 libc/libdl |
| 只把整包里的 `proot` 单文件抠出来 | ⚠️ 缺 loader，启动会失败 |
| Termux `pkg install proot` 装的动态版 | ❌ 缺 `libtalloc.so.2` / `libandroid-shmem.so`，且 RUNPATH 指向 Termux 私有目录 |
| `proot-static` 的 32 位 armhf | ❌ 导入器按 ELF class 拦下 |
| x86_64 / `.deb` / 别的压缩包 | ❌ 导入器拦下或提示解包后找不到 proot |

若报 `Exec format error` / `TLS segment underaligned`，说明二进制按旧 4KB 页编、与 16KB 页内核不兼容，换用 NDK r28+ 重编的版本。

> 代码里已设 `PROOT_TMP_DIR`（Android 没有 `/tmp`）、`PROOT_LOADER`、`PROOT_LOADER_32`，这三个是 proot 在 Android 上跑的必要条件。

### 4.3 进入环境后装工具链（已全自动，不用手敲）

一键安装第 5/6 步会在容器里跑 `config/bootstrap.sh`，自动执行：

```bash
apt update && apt install -y build-essential git vim python3 cmake tmux \
  xfce4 xfce4-terminal mousepad thunar tigervnc-standalone-server \
  dbus-x11 xauth x11-utils fonts-noto-cjk websockify
```

脚本幂等：`home/.pocketvm_bootstrap_done` 或 `config/BOOTSTRAP_DONE` 存在就跳过安装，只把桌面与桥重新拉起来。想加包直接改 `/sdcard/PocketVM/config/bootstrap.sh`，改完删掉 `config/BOOTSTRAP_DONE` 再点「重置一键安装」即可。

`profiles/linux-dev.json` 里的 `first_run_apt` 保留作 Profile 层文档，不再由用户手动执行。

### 4.4 构建

- Android Studio（Ladybug 或更新）、JDK 17、**NDK 28.0.13004108**（`build.gradle.kts` 已锁死）/ AGP 8.5.1+、CMake
- 一键构建发布脚本：`bash scripts/build-release.sh`
- `compileSdk 35 / minSdk 26 / targetSdk 28`（**不要改成 35**，否则 proot 无法从私有目录 exec，见 4.2），纯 Kotlin + 少量 C，无第三方 UI 库
- 首次 Sync 会编 `pty_bridge.c`；产物含 `.so`，上架 Android 15+ 必须过 16KB 对齐检查
- `proot` 不参与 Gradle 构建，是运行时从 4.2 的直链下载/导入的独立二进制，APK 里没有它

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

### 4.7 固定签名（以后再也不用卸载重装）

以前每次让不同工具构建，都用了各自的 `debug.keystore`。Android 拒绝**不同签名**覆盖安装，于是只能卸载 → `/data/data/com.yourname.pocketvm/` 整个被删 → rootfs 和写的代码全没。

现在工程里**只有一套**签名（自 v0.1.3 起统一，密钥存放在私有 `whr0115/signature-key` 仓库）：

| 文件 | 作用 |
|---|---|
| `whr0115/signature-key` 的 `pocketVM.jks` | 自签名证书，有效期到 2054 年；**私有仓库保存，不随 PocketVM 分发** |
| `keystore/pocketvm-release.jks` | 构建时自动下载到本地的副本，已被 `.gitignore` 排除 |
| `app/build.gradle.kts` | `signingConfigs.create("pocketvm")`，debug 与 release **都指向它** |
| `.gitignore` | `keystore/` 整目录忽略，密钥不会误提交 |

所以：

- 有 `signature-key` 仓库权限的机器，`scripts/build-release.sh` 会自动取密钥，**签名完全一致**
- `adb install -r` / 直接点 APK 覆盖安装即可，**数据不丢**
- SHA-256 证书指纹：`74:86:56:D2:5F:81:E3:87:FF:B0:C7:A5:CD:38:9C:41:27:C0:56:9F:D6:87:3F:C4:8E:57:0A:5D:55:36:3D:7C`

🔴 密钥和口令只保存在**私有** `whr0115/signature-key` 仓库，`PocketVM` 可以公开。新机器要么设置 `GITHUB_TOKEN` 后跑构建脚本，要么手动把 `pocketVM.jks` 放到 `keystore/pocketvm-release.jks`。

> 收尾时把另一套本地临时密钥（`release.jks` + `keystore.properties`）删掉了，避免两套并存反而造成签名不一致。

> 从旧版（debug 签名）升到这版**必须卸载一次**，因为签名换了。之后就不用了。
>
> 旧版的数据在私有目录 `files/rootfs/ubuntu/root`，卸载会删。如果里面已经有写好的东西，趁旧版还是 debug 包（可 `run-as`）先备份：
> ```bash
> adb shell "run-as com.yourname.pocketvm tar -czf /sdcard/pocketvm-old-home.tar.gz -C files/rootfs/ubuntu/root ."
> ```
> 装好新版后，把包里的内容解压到 `/sdcard/PocketVM/home/` 即可（新版把它绑定成 `/root`）。以后就不用再做这一步了。

### 4.8 用户目录下的共享目录（卸载不丢）

⚠️ 注意 `getExternalFilesDir()` 属于「应用外部私有目录」，**卸载时一样会被删**，不能用。要用公共目录。

首次点「**存储权限**」→ 打开「所有文件访问权限」（Android 11+ 的 `MANAGE_EXTERNAL_STORAGE`）。不授权也能跑，但会退回私有目录，卸载就丢。

```
/storage/emulated/0/PocketVM/
├── rootfs/ubuntu/     系统本体（重装直接复用，不用重下 26 MiB）
├── home/              ★ 绑定成容器里的 /root —— 你写的代码、.bashrc、git 仓库都在这
├── shared/            ★ 手机 ↔ 容器互传，绑定 /mnt/shared
├── config/
│   ├── sources.list        apt 源，手机上直接改，点「重装 rootfs」生效
│   ├── start-desktop.sh    VNC 桌面脚本，可直接改
│   ├── README.txt          目录说明
│   └── ROOTFS_STAMP        当前系统版本记录（重装后靠它认出「已装过」）
└── downloads/         rootfs / proot 安装包缓存（重装不用重下）
```

容器内对应挂载：

| 容器路径 | 实际位置 |
|---|---|
| `/root` | `home/` |
| `/mnt/shared` | `shared/` |
| `/mnt/host` | **整个 PocketVM 根目录**（能直接访问 config、downloads） |
| `/dev/shm`、`/run/user/0` | App 私有 tmp（X11 / Xfce 需要可写） |

**唯一例外**：`proot` 与 `loader` 仍在 App 私有 `files/bin`、`files/libexec/`。因为 `/sdcard` 通常是 `noexec` 挂载，放过去 `exec` 会 `Permission denied`。它们一共才 200 KB，重装后「启动 Linux」会自动重新下载补上。

「**重装 rootfs**」只替换系统本体，**不会动 `home/`**。确认框里也写明了。

### 4.9 终端渲染（乱码 → xterm.js）

截图里的 `[?2004l`（bracketed paste）、`[33m`（黄色）、`[0m`（重置）、方块（ESC 0x1B 显示成豆腐）都是 **ANSI 转义序列**没被渲染；另外 UTF-8 按 8KB 分块解码会切断中文。

现在：

- `PTY` 读线程同时投递**原始字节**通道，不再提前转 String
- `app/src/main/assets/term/` 放了本地 `xterm.min.js` / CSS / fit addon（**离线，不依赖 CDN**）
- JS 侧用 `TextDecoder('utf-8', {stream:true})` 流式解码，中文不碎
- 颜色、光标、`vim` 全屏、`htop`、`apt` 进度条都正常
- 会话启动后自动 `fit()` 一次，让 PTY 行列数与屏幕对齐（横竖屏切换也会重算）
- 输入直接点终端用软键盘（`term.onData` → 写回 PTY）；底部还留了备用输入行
- 「**文本模式**」按钮可切到纯文本降级（`AnsiFilter` 过滤 ANSI、处理 `\r` 覆盖），万一 WebView 异常也不会一屏方块

### 4.10 VNC 桌面（只给地址，不绑定客户端）

> 正常情况下**不需要点下面任何一项**：一键安装第 5/6 步已经把工具链、桌面、TigerVNC、websockify 和 Viewer 页面全部装好并起好服务。这三项是手动补跑 / 调参用的。

侧栏「桌面 / VNC」只有三项：

1. **启动 VNC 桌面** — 在会话里执行 `bash /mnt/host/config/start-desktop.sh`
   - 首次自动 `apt update` + 装 `xfce4 tigervnc-standalone-server dbus-x11 fonts-noto-cjk …`（约 300 MB，耐心等）
   - 若 `config/vnc-viewer/index.html` 存在，额外装 `websockify` 并起一条 WebSocket 桥
   - 之后秒起，会打印两条地址
2. **VNC 连接地址** — 弹窗显示两种地址，各可一键复制
3. **停止桌面 :1** — `vncserver -kill :1`，顺带停掉 WebSocket 桥

连接信息（全部只绑 `127.0.0.1`）：

```
裸 RFB ：127.0.0.1:5901          vnc://127.0.0.1:5901
浏览器 ：http://127.0.0.1:6080/   ws://127.0.0.1:6080/websockify
密码：无（-SecurityTypes None，仅本机回环）
桌面：Xfce，默认 1280x720，RFB 3.8 / None 鉴权
```

**两条通道是同一个 Xvnc 桌面**：TigerVNC 照旧监听 5901 裸 TCP；`websockify --web=config/vnc-viewer 127.0.0.1:6080 127.0.0.1:5901` 只做 RFB↔WebSocket 字节转发并托管静态页。页面已内置，所以一键安装后桥一定在；若你手动把 `vnc-viewer/index.html` 删了，脚本才会退回「只裸 RFB、不装 websockify、不起桥」。

**为什么不做客户端检测**：用户自己写 VNC 客户端，包名还没定。所以 App **不检测任何客户端、不跳应用商店或官网、不推荐任何具体 App**，代码里没有写死任何 VNC 客户端包名。地址弹窗只有「复制裸 RFB 地址」「复制浏览器 Viewer 网址」「设置客户端包名（可选）」「关闭」。

弹窗里那个**完全可选**的「设置客户端包名」默认空，不填就什么都不做；哪天包名定了填进去、且手机上装了，才多出「打开我的客户端」。不填也不影响拿地址去连。

### 4.10.1 适配 `whr0115/pocketvm-vnc-viewer`（实测）

这个 Viewer 是**纯网页**（`index.html` + `app.js` + `rfb.js`），走 noVNC 的 WebSocket 路线，不是 Android APK；没有 `build.gradle` / `AndroidManifest` / 包名。它连的是 `ws://<host>/websockify`，而浏览器没有裸 TCP socket，所以**不能直接填 `127.0.0.1:5901`**，必须经 websockify。

**协议层完全适配**（沙盒里起真实服务实测过，不是纸面推断）：

| 检查项 | 结果 |
|---|---|
| `websockify --web` 接受 `/websockify` 升级路径 | ✅ 日志 `Path: '/websockify'`，静态页 `GET / → 200` |
| TigerVNC `Xvnc :1 -SecurityTypes None` + 你的 `rfb.js` | ✅ `ready 640x480`，无错误 |
| 画面持续变化时的增量帧 | ✅ 连收 9 帧，stage 保持 `messages`，没触发「未声明的编码」 |
| x11vnc `-nopw` + 你的 `rfb.js` | ✅ `ready 640x480` |
| RFB 3.8 / SecurityType None / SetPixelFormat(bpp32) / Raw / CopyRect / DesktopSize | ✅ 全部对得上 |

TigerVNC 会严格遵守客户端声明的编码集合，不会塞 Tight / Cursor 等带载荷的伪编码；你的 `handleFBUpdate` 预扫描逻辑工作正常。`sources.list` 已开 `jammy universe`，`websockify` 能直接 `apt install`。

**但有 3 处不对齐，已经在本工程侧抹平：**

1. **缺桥**：原 App 只有 5901 裸 TCP → 现在 `start-desktop.sh` 检测到 `vnc-viewer/index.html` 会自动起 6080 桥到 5901，不用再手动跑第二份脚本
2. **端口错位**：你仓库的 `start-desktop.sh` 默认 `VNC_PORT=5900` / `Xvfb :99` / `x11vnc`，而 App 起的是 5901 的 Xvnc。它 `port_busy 5900` 检测不到 5901，会**再起一套 X**，两套桌面并存。若仍想用你那份脚本，要显式 `VNC_PORT=5901 WS_PORT=6081 bash ...`
3. **容器路径**：你 README 里 `bash /sdcard/PocketVM/config/start-desktop.sh` 在 PRoot 容器里**路径不存在** —— 工程只把公共目录绑成 `/mnt/host`，没绑 `/sdcard`。容器内正确写法是 `bash /mnt/host/config/start-desktop.sh`（`/sdcard/...` 是手机侧文件管理器看的角度）

**推荐用法（现在全自动）**：APK 已内置这三个页面的 `4834594` 副本，一键安装时自动释放到 `/sdcard/PocketVM/config/vnc-viewer/` 并起好 6080 桥，浏览器直接打开 `http://127.0.0.1:6080/` 点「连接」即可。桌面只用一份 Xvnc，两个入口都通。

你自己仓库以后更新了 Viewer，把新版三个文件覆盖到 `config/vnc-viewer/` 就行——`ensureViewerAssets()` 只在文件不存在时释放，**不会覆盖你放的版本**，两边仍可各自独立维护。

> 它 README 里「App 里『连接 RVNC』会先查 `com.realvnc.viewer.android`」是旧版行为，现在已经删掉了，见 4.12。

轻量模式：改 `start-desktop.sh` 里的 `DESKTOP=minimal`（openbox + tint2，省内存）；分辨率改 `GEOM`。脚本就在 `/sdcard/PocketVM/config/` 里，**用手机文件管理器就能改，改完直接执行，不用重新打包 APK**。

> 为什么能连：PRoot 不隔离网络命名空间，容器里 VNC 监听的 `127.0.0.1` 就是本机的 `127.0.0.1`，同一台设备上的 VNC 客户端可直接连。

### 4.11 apt 能通的三块补丁（重要）

官方 `ubuntu-base-22.04` 镜像实测：

| 项 | 原始状态 | 后果 |
|---|---|---|
| `/etc/apt/sources.list` | 指向 `http://ports.ubuntu.com/ubuntu-ports` | 国内反复 `Ign:` 重试 |
| `/etc/resolv.conf` | **0 字节** | PRoot 不继承 Android DNS，域名全解析不了 |
| `/etc/ssl/certs/` | **不存在**（没有 ca-certificates 包） | 换 https 源会全部证书校验失败 |

安装 rootfs 时自动写入：

- 清华 TUNA `ubuntu-ports` https 源（备用 USTC，注释在 `config/sources.list` 里）
- `nameserver 223.5.5.5 / 119.29.29.29 / 8.8.8.8`
- 118 张根的 `ca-certificates.crt`（放进 assets，离线自带）
- `99pocketvm`：`Acquire::Retries=2`、超时 25s、不校验 Valid-Until

所以现在 `apt update` 是能真正跑完的。装工具链：

```bash
apt update && apt install -y build-essential git vim neovim python3 cmake tmux
```

### 4.12 ZeroTermux 式界面：左侧功能 / 右侧文件，下载前测速选源

#### 布局

按 ZeroTermux 的路子重做了：

- **顶栏**：☰ 汉堡 + 标题 + 状态 chip（`系统✓ · proot✓ · 源:腾讯云镜像`）
- **左侧抽屉**（292dp，滑动 + 半透明遮罩）：分「会话 / 环境与下载 / 视图 / 桌面 VNC / 工具」五组，每项带图标、标题、副说明，圆角按压效果。原来的九宫格按钮全搬进去了
- **右侧主区**：`终端` 与 `文件管理` 二选一
  - 终端 = 本地 xterm.js（黑底、颜色、vim 全屏），**底部一条多功能键盘**：ESC / TAB / ⏎ / ←↑↓→ / HOME / END / PGUP / PGDN / F1-F6 / 常用符号，CTRL 与 ALT 是粘滞键（点一下高亮，再按字符自动发控制码或 ESC 前缀，用完复位）。侧栏「视图 → 多功能键盘」可显示/隐藏
  - 文件管理 = 浏览 `/sdcard/PocketVM`，顶部快捷跳 `home / shared / config / downloads`，目录可层层进，文本文件（`.txt/.list/.sh/.json/.md`）直接弹窗预览
- **配色**：深色 `#0E1116 / #161C25 / #1B2430`，青绿强调色 `#7BD8C0`，圆角卡片与 chip。纯原生 View + drawable XML，**没有引入 Material / 任何第三方 UI 库**

#### 下载前：只弹一次窗，两类源一起挑

一键安装的首启向导（`BootstrapWizard`）把**系统镜像 5 条 + proot 引擎 3 条**放在同一个弹窗里，分两组：

1. 列出全部候选（含**官方主站**，给开代理的人）
2. 并发测每个源：
   - `Range: bytes=0-0` 量 DNS+TLS+首字节延迟
   - 再拉前 256 KiB 量吞吐（只读这么多就断开，不会真下 26 MiB）
   - 校验 `Content-Type` 与 gzip 魔数 —— **返回 HTML 反爬页的会标「不可用」**，不会误判
3. 每行显示 `✓ 38 ms · 2.40 MB/s` 或 `✗ 返回网页（反爬）`
4. 测完**两组各自动勾一个最快可用源**；也可自己改、点「重新测速」
5. 点「开始自动安装」→ 两类源一起存进 `SharedPreferences` → 此后全自动，不再有任何弹窗

侧栏另留「系统镜像测速 / proot 镜像测速」两个独立入口（只改单个源、不自动下载），以及「重选下载源」重新走一次合并向导。

> 2026-12-09 实测：腾讯云镜像完整可用（SHA-256 一致）；SJTU 偶发返回 HTML；TUNA / USTC / 官方 cdimage 的这条路径对脚本 403。所以默认推荐腾讯云，有代理的用户可以选官方主站。

#### VNC：只给地址（双通道）

侧栏「VNC 连接地址」弹窗显示两组地址，分别可复制：裸 RFB `127.0.0.1:5901`，浏览器 Viewer `http://127.0.0.1:6080/`（附 `ws://…/websockify`）。不检测 `com.realvnc.viewer.android`、不找 bVNC、不跳 `market://` / Play / 官网，代码里没有任何写死的 VNC 客户端包名 —— 客户端由用户自己决定，包名现在还没定。

6080 那条是给自写的网页 Viewer 用的：`start-desktop.sh` 发现 `config/vnc-viewer/index.html` 就自动起 websockify 桥到同一个 5901 桌面；不放页面就不启用。浏览器没有裸 TCP socket，所以网页 Viewer 必须走这条，直接填 5901 连不上。

菜单里另有完全可选的「设置客户端包名」，默认留空：填了且该包装了才出现「打开我的客户端」，不填完全不影响使用。详见 4.10 / 4.10.1。

### 4.13 ZeroTermux 的「引擎包」到底是什么（源码实证）

**它就是 `hanxinhao000/ZeroCoreManage`**，仓库 README 标题直接写 `# ZeroTermuxEngine`：

> ZeroTermux 集成的核心功能，一般与主 APK 集成在一起需要分开安装，
> 目的：从代码方便上后期管理
> 目前主要功能为 [2022/11/7] 1.集成 Vshell 2.集成 多功能键盘

实锤对应关系：

| 证据 | 内容 |
|---|---|
| Releases | tag `0.1.20221116`，name `ZeroTermux-Engine-0.1.20221116`，资产 `ZeroTermux-Engine-0.1.20221116.apk` **95,523,353 字节** —— 与下载站里那两个 Engine APK 同名同版本 |
| 包名 | `com.xinhao.zerocoremanage`（`app/build.gradle` 的 namespace），签名用 `phone.jks / phone1 / 654321 / 123456`，与主 APK 同一把 |
| native | `native-packages/jniLibs/{arm64-v8a,armeabi-v7a,x86,x86_64}/libvshell-engine.so`，每个 12~16 MB |
| 固件/镜像 | `assets/` 里 `bios-256k.bin`、`efi-virtio.rom`、`kvmvapic.bin`、`operating-system.iso`、`userdata.qcow2` |
| 构建体系 | `native-packages/README.md`：「compiling native executables **like QEMU and dependencies**」，`./build-package.sh -a all qemu-system`；`packages/` 下有 qemu-system 的 17 个 Android 补丁（含 `0016-app-jni-shared-library.patch`）、glib / pixman / zlib / libffi |
| Java 层 | `vshell/VShellManage.java`、`keybord/ExtraKeysView.java` + `KeyBordManage.java`、`filebrowser/`、`zeroeg/ZeroEngineManage.java` |
| assets 工具 | `filebrowser/linux-{386,amd64,arm64,armv7}.tz`，四个架构的文件管理器 |

所以它是**一整个「ZeroCore 运行时引擎」独立 APK**，不是单一功能：

1. **QEMU 整机模拟**：QEMU 被 NDK 编成 JNI 共享库 `libvshell-engine.so` 随 APK 分发，配 BIOS/virtio 固件和预置 ISO/qcow2 —— 这是 91 MiB 体积的主要来源
2. **Vshell**：`android-vshell`（ZeroTermux 主仓库 README 的依赖表里列为 `BryleHelll/android-vshell`），负责给出 shell 的 `getEnvironment()` / `getProcessArgs()` / `getDataDirectory()`
3. **多功能键盘**：`ExtraKeysView`，主 APK 用 `getKeyView()` 反射拿这个 View 直接嵌进终端界面
4. **文件管理**：四个架构的 `linux-*.tz` + `installFileBrowser()` 释放安装

**主 APK 怎么用它**（`app/src/main/java/com/termux/zerocore/zero/engine/ZeroCoreManage.java`，已在工作区源码里核对）：

```java
mContext = UUtils.getContext().createPackageContext("com.xinhao.zerocoremanage",
        Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
ZERO_ENGINE_CLASS = Class.forName("com.xinhao.zerocoremanage.zeroeg.ZeroEngineManage",
        true, mContext.getClassLoader());
// 之后全部反射：install / getEnvironment / getProcessArgs /
// getDataDirectory / getKeyView / initKeyView / installFileBrowser
```

`CONTEXT_INCLUDE_CODE` 能加载另一个 APK 的 dex，前提是**两包同签名**——这比上一版推断的「同 UID 互访私有目录」更精确。菜单里 `X86AlpineDataClickConfig.kt` 先 `getVersionName()` 判断引擎装没装，没装就跳 releases 页；装了走 `ZeroCoreManage.install(handler)`，回调 `INSTALL_COMPLETE` 后 `vShell(getEnvironment(), getProcessArgs())` 拉起。

⚠️ **顺带纠正上一版的两处不准**：
- 我原先猜「X11 显示后端也在引擎里」——不对，`termux-x11.aar` 在**主 APK 的 `app/libs/`**
- QEMU 其实有**两条**来源：主 APK 的 `utqemu.sh` / `RunWindowActivity` 走 `pkg install qemu-system-*` 装进 Termux `$PREFIX`；引擎 APK 走自带 `libvshell-engine.so` + BIOS。两条互不冲突，菜单按 `FileIOUtils.isProotQemu()` 分流

对 PocketVM 的意义：**不照搬这个 APK 形态**，但把它最实用的两点落地了——
- 「多功能键盘」已按同样思路做进终端底栏（见 4.12，`ExtraKeyBar.kt`：ESC/TAB/方向键/HOME/END/PGUP/PGDN/F1-F6，CTRL/ALT 粘滞组合），只是自研、不反射别人的 View
- 「引擎与壳分离」的思路保留在 `EngineBackend`：以后真接完整 Windows，QEMU 应像 4.2 的 proot 一样做成「直链下载 + SHA-256 校验 + 装到私有目录」的独立引擎包，而不是塞进主 APK，也不做成第二个要用户手动装的 APK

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

- 多会话句柄表（现在单会话）
- 首次进入自动执行 `apt install`（现在要手敲一次）
- 镜像失效时的自动探测与用户自定义 URL 输入
- VNC 的密码认证 / 局域网访问（现在刻意只监听 127.0.0.1 + 免密）
- 上架 Play 时改用 `jniLibs/libproot.so` + `nativeLibraryDir`，把 targetSdk 提回 34+
- Profile 的 JSON 解析与卡片式切换 UI（Windows 侧接入时）
- AVF 后端能力探测（换到新旗舰时才用得上）
