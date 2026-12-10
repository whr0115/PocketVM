package com.yourname.pocketvm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.io.File
import java.io.IOException

/**
 * 前台服务 + WakeLock。下载、解压、一键安装、会话都放在这里，
 * 切到后台也不会被 Android 12+ 的 Phantom Process Killer 立刻回收。
 */
class SessionService : Service() {

    companion object {
        const val ACTION_INIT = "com.yourname.pocketvm.INIT"          // 手动「启动 Linux」
        const val ACTION_BOOTSTRAP = "com.yourname.pocketvm.BOOTSTRAP" // 一键全自动装完
        const val ACTION_START = "com.yourname.pocketvm.START"
        const val ACTION_STOP = "com.yourname.pocketvm.STOP"
        const val ACTION_QEMU_INSTALL = "com.yourname.pocketvm.QEMU_INSTALL"
        const val ACTION_QEMU_START = "com.yourname.pocketvm.QEMU_START"
        const val ACTION_QEMU_STOP = "com.yourname.pocketvm.QEMU_STOP"
        const val EXTRA_FORCE = "force_reinstall"
        const val EXTRA_QEMU_PRESET = "qemu_preset"
        const val EXTRA_QEMU_IMAGE = "qemu_image"
        const val EXTRA_QEMU_RAM = "qemu_ram"
        private const val CHANNEL = "pocketvm_session"
        private const val NOTIF_ID = 1001

        @Volatile var session: PtySession? = null
        @Volatile var bootstrapRunning = false
        @Volatile var outputSink: ((String) -> Unit)? = null
        @Volatile var rawOutputSink: ((ByteArray) -> Unit)? = null
        @Volatile var exitSink: ((Int) -> Unit)? = null
        @Volatile var progressSink: ((RootfsDownloader.Status) -> Unit)? = null
        @Volatile var startedSink: (() -> Unit)? = null
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var downloader: RootfsDownloader? = null
    private var imageDownloader: ImageDownloader? = null
    private var qemuDownloader: QemuEngineDownloader? = null
    private var qemuProcess: Process? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        // START_STICKY 可能让服务先于 Activity 被拉起，这里也要保证日志已开
        AppLog.init(this)
        AppLog.i("SVC", "SessionService.onCreate")
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                val nm = getSystemService(NotificationManager::class.java)
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Linux 会话", NotificationManager.IMPORTANCE_LOW)
                )
            }
        } catch (e: Throwable) {
            AppLog.e("SVC", "通知通道创建失败：${e.message}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return try { handleStart(intent) } catch (e: Throwable) {
            AppLog.e("SVC", "onStartCommand 异常：${e.message}")
            START_STICKY
        }
    }

    private fun handleStart(intent: Intent?): Int {
        val action = intent?.action
        AppLog.i("SVC", "onStartCommand action=$action")
        if (action == null) {
            // START_STICKY 把服务拉起来时 intent 为 null：不要盲目起会话，
            // 等 Activity 打开后由 BootstrapManager 从断点继续流水线。
            safeStartForeground(buildNotification("等待继续安装…"))
            AppLog.i("SVC", "服务被系统重启，等待 Activity 触发断点续跑")
            return START_STICKY
        }
        when (action) {
            ACTION_STOP -> {
                downloader?.cancelled = true
                imageDownloader?.cancelled = true
                qemuDownloader?.cancelled = true
                stopQemu()
                bootstrapRunning = false
                stopAll()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_QEMU_INSTALL -> installQemuEngine()
            ACTION_QEMU_START -> startQemu(
                intent.getStringExtra(EXTRA_QEMU_PRESET) ?: "win7",
                intent.getStringExtra(EXTRA_QEMU_IMAGE) ?: "",
                intent.getIntExtra(EXTRA_QEMU_RAM, 0),
            )
            ACTION_QEMU_STOP -> stopQemu()
            ACTION_BOOTSTRAP -> bootstrap(intent.getBooleanExtra(EXTRA_FORCE, false))
            ACTION_INIT -> initAndStart(intent.getBooleanExtra(EXTRA_FORCE, false))
            else -> startSession()
        }
        return START_STICKY
    }

    // ==================== 一键全自动 ====================

    /**
     * 装上 APK 之后的完整流水线。唯一的人工步骤是选源（在 MainActivity 里弹窗），
     * 这里把剩下的全部串完，并且每一步都先查「是否已装好」→ 断点续跑。
     */
    private fun bootstrap(force: Boolean) {
        if (bootstrapRunning) {
            say("[一键安装] 已在运行，无需重复点")
            return
        }
        bootstrapRunning = true
        InstallState.reset()
        AppLog.i("BOOT", "===== 一键安装开始 =====")
        safeStartForeground(buildNotification("一键安装 · 准备中…"))
        holdWakeLock()

        Thread {
            var ok = false
            try {
                val mgr = RootfsManager(this)
                val storage = StorageManager.resolve(this)

                stage(1, InstallState.TOTAL_STEPS, "准备共享目录与内置文件")
                StorageManager.ensureLayout(this)
                say("[存储] ${StorageManager.statusText(this)}")
                mgr.ensureViewerAssets()
                say("[assets] Viewer 页面 / bootstrap.sh / start-desktop.sh 已就位")
                AppLog.i("BOOT", "共享目录就绪，assets 已释放")

                // ② proot（私有目录，重装 APK 会丢 → 自动补）
                //    优先用 APK 内置整包：国内连不上任何 GitHub/CDN 也能装上
                stage(2, InstallState.TOTAL_STEPS, "安装 proot 引擎")
                if (!ProotInstaller.isInstalled(this) || force) {
                    if (ProotInstaller.hasBundled(this)) {
                        say("[proot] 使用 APK 内置整包（无需联网）")
                        say("[proot] " + ProotInstaller.installBundled(this) { say("[proot] $it") }.getOrThrow())
                    } else {
                        val src = DownloadPrefs.currentLabel(this, MirrorKind.PROOT)
                        say("[proot] 内置包不可用，改走网络 · 源：$src")
                        val tar = ProotInstaller.download(this) { say("[proot] $it") }.getOrThrow()
                        say("[proot] " + ProotInstaller.installFromTarGz(this, tar).getOrThrow())
                    }
                } else say("[proot] 已就绪，跳过")

                // ③ 按「选择系统」页里勾选的结果逐个下载（可 1 / 2 / 3 个）
                val chosen = ImagePrefs.selected(this)
                // QEMU 引擎包是 .tar.xz，要借容器里的 GNU tar 解包；只勾整机镜像时
                // 自动补一份迷你版，保证「只选 Windows」也能一键跑通。
                val selected = if (chosen.any { it.needsQemu } &&
                    !chosen.contains(ImageKind.UBUNTU_MINI)) {
                    say("[选择] 为了解包 QEMU 引擎，自动补装 Ubuntu 迷你版")
                    chosen + ImageKind.UBUNTU_MINI
                } else chosen
                say("[选择] 本次安装：" + selected.joinToString(" + ") { it.label })
                stage(3, InstallState.TOTAL_STEPS,
                    "下载所选系统（${selected.size} 个）")
                var miniReady = false

                for (kind in ImageKind.values().filter { selected.contains(it) }) {
                    when (kind) {
                        ImageKind.UBUNTU_MINI -> {
                            if (mgr.isInstalled() && !force) {
                                say("[迷你版] 复用已有系统：${mgr.rootfsDir.absolutePath}")
                                AppLog.i("BOOT", "复用已有 rootfs，跳过下载")
                            } else if (hasBundledRootfs()) {
                                say("[迷你版] 从 APK assets 解包…")
                                mgr.installFromAssets()
                            } else {
                                say("[迷你版] ${RootfsSource.DISTRO_LABEL} · 源：" +
                                    DownloadPrefs.currentLabel(this, MirrorKind.ROOTFS))
                                val dl = RootfsDownloader(this).also { downloader = it }
                                val tarGz = dl.download(force) { emit(it) }
                                stage(4, InstallState.TOTAL_STEPS,
                                    "解包 Ubuntu 迷你版（apt 源 / DNS / CA）")
                                say("[迷你版] 校验通过，开始解包…")
                                AppLog.i("BOOT", "开始解包 rootfs")
                                mgr.installFromTarball(tarGz)
                                AppLog.i("BOOT", "rootfs 解包完成")
                                downloader = null
                            }
                            miniReady = true
                        }
                        else -> {
                            // 完整 ISO / Windows 只下载归档，不解包、不启动
                            say("[${kind.label}] ${kind.engine} → 只下载归档到 downloads/")
                            val dl = ImageDownloader(this).also { imageDownloader = it }
                            dl.download(kind,
                                log = { s -> this@SessionService.say(s) },
                                onProgress = { d, t -> emit(RootfsDownloader.Status.Progress(d, t)) })
                            imageDownloader = null
                        }
                    }
                }
                // 重装 rootfs 后 config 可能被重写，再同步一次 assets
                mgr.ensureViewerAssets()

                if (miniReady) {
                    // ④ 起会话；容器里的 bootstrap.sh 由注入命令触发
                    stage(5, InstallState.TOTAL_STEPS, "启动会话并安装工具链 / 桌面")
                    ensureDesktopBootstrapScript(storage)
                    if (session == null) startSession()
                    else injectBootstrapScript()   // 已有会话时 startSession 会直接 return

                    // ⑤ 等容器内 bootstrap.sh 写出完成标记
                    stage(6, InstallState.TOTAL_STEPS, "启动 VNC 与 WebSocket 桥")
                    ok = waitForBootstrapDone(storage)
                    if (ok) {
                        // ⑦ 勾了整机镜像才做；失败只警告，不把已经能用的容器判成失败
                        if (selected.any { it.needsQemu }) {
                            stage(7, InstallState.TOTAL_STEPS, "准备 QEMU 整机引擎")
                            val qemuOk = prepareQemuEngine()
                            if (!qemuOk) say(
                                "\n[!] QEMU 引擎没装好（${QemuState.lastError}），\n" +
                                "    容器桌面不受影响；可在侧栏「QEMU 虚拟机 → 安装引擎」单独重试。\n")
                        }
                        BootstrapManager.markDone(this)
                        InstallState.done()
                        updateNotification("已就绪 · 5901 / 6080 / QEMU 5902")
                        say("\n[✓] 全部装完：PRoot 桌面 127.0.0.1:5901 · 浏览器 http://127.0.0.1:6080/\n" +
                            "    QEMU 整机 VNC 127.0.0.1:5902（侧栏「QEMU 虚拟机」启动）\n")
                        AppLog.i("BOOT", "===== 一键安装完成 =====")
                    } else {
                        InstallState.fail("容器初始化未完成，重开 App 会从断点续跑")
                        updateNotification("一键安装未完成，看终端日志")
                        say("\n[!] 容器初始化超时或会话退出，重开 App 会自动从断点续跑\n")
                        AppLog.w("BOOT", "===== 一键安装未完成，等待续跑 =====")
                    }
                } else {
                    // 理论上不会走到：勾了整机镜像会自动补迷你版。
                    // 真到这里说明迷你版解包失败，如实收尾，不假装成功。
                    ok = false
                    InstallState.fail("Ubuntu 迷你版未就绪，无法解包 QEMU 引擎")
                    say("\n[!] 迷你版容器没起来，QEMU 引擎包无法解包。重开 App 会从断点续跑。\n")
                    AppLog.w("BOOT", "===== 流水线未完成：容器缺失 =====")
                }
            } catch (e: InterruptedException) {
                say("[已取消]")
                InstallState.fail("已取消")
                AppLog.w("BOOT", "一键安装被取消")
            } catch (e: Throwable) {
                say("[一键安装失败] ${e.message}")
                InstallState.fail(e.message ?: "未知错误")
                updateNotification("安装失败：${e.message?.take(40)}")
                AppLog.e("BOOT", "一键安装失败：${e.message}", e)
                exitSink?.invoke(-1)
            } finally {
                downloader = null
                imageDownloader = null
                bootstrapRunning = false
                if (!ok && session == null) {
                    main.post {
                        stopAll()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }.apply { name = "pocketvm-bootstrap"; isDaemon = true; start() }
    }

    /** 会话起来后由 startSession 注入这条命令；这里保证脚本一定存在 */
    private fun ensureDesktopBootstrapScript(storage: File) {
        val f = File(storage, "config/bootstrap.sh")
        if (!f.exists()) {
            f.parentFile?.mkdirs()
            assets.open("config/bootstrap.sh").use { it.copyTo(f.outputStream(), 64 * 1024) }
        }
        // 清掉旧标记，让本次真正重跑一遍（脚本本身幂等，已有依赖会秒过）
        BootstrapManager.doneFile(this).delete()
        File(storage, "config/BOOTSTRAP_FAILED").delete()
    }

    /** 轮询完成标记；同时兼顾「会话没起来」与容器内 apt 失败的快速失败 */
    private fun waitForBootstrapDone(storage: File): Boolean {
        val mark = File(storage, "config/BOOTSTRAP_DONE")
        val failed = File(storage, "config/BOOTSTRAP_FAILED")
        val limit = System.currentTimeMillis() + 45 * 60 * 1000L
        var elapsedNoSession = 0L
        while (System.currentTimeMillis() < limit && bootstrapRunning) {
            // 失败优先：万一脚本中途留下 DONE，也不能误判成装好了
            if (failed.exists()) {
                say("[✗] 容器内安装 / 桌面启动失败，看终端日志；重开 App 会自动重试")
                AppLog.e("BOOT", "容器内 bootstrap.sh 失败（BOOTSTRAP_FAILED）")
                return false
            }
            if (mark.exists()) {
                AppLog.i("BOOT", "检测到 BOOTSTRAP_DONE，容器初始化完成")
                return true
            }
            if (session == null) {
                elapsedNoSession += 3000
                if (elapsedNoSession > 45_000) return false
            } else {
                elapsedNoSession = 0
            }
            try { Thread.sleep(3000) } catch (_: InterruptedException) { return false }
        }
        return mark.exists()
    }

    private fun stage(n: Int, total: Int, text: String) {
        val line = "一键安装 $n/$total · $text"
        InstallState.stage(n, text)
        updateNotification(line)
        AppLog.i("BOOT", "$n/$total · $text")
        emit(RootfsDownloader.Status.Message(line))
    }

    // ==================== 手动启动 / 会话 ====================

    /** 全闭环：缺 proot 就补、缺 rootfs 就装 → 起会话。公共目录已有系统则直接复用 */
    private fun initAndStart(force: Boolean) {
        if (session != null) return
        safeStartForeground(buildNotification("准备 Linux 环境…"))
        holdWakeLock()

        Thread {
            var launched = false
            try {
                val mgr = RootfsManager(this)
                val storage = StorageManager.resolve(this)
                say("[存储] ${StorageManager.statusText(this)}")
                StorageManager.ensureLayout(this)
                mgr.ensureViewerAssets()

                if (!ProotInstaller.isInstalled(this)) {
                    if (ProotInstaller.hasBundled(this)) {
                        say("[proot] 用 APK 内置整包安装（无需联网）")
                        say(ProotInstaller.installBundled(this) { say("[proot] $it") }.getOrThrow())
                    } else {
                        say("[proot] 未安装，自动下载整包…")
                        val tar = ProotInstaller.download(this) { say("[proot] $it") }.getOrThrow()
                        say(ProotInstaller.installFromTarGz(this, tar).getOrThrow())
                    }
                } else say("[proot] 已就绪")

                if (mgr.isInstalled() && !force) {
                    say("[rootfs] 复用已有系统：${mgr.rootfsDir.absolutePath}")
                    say("[home] 用户目录：${File(storage, "home").absolutePath}（写的东西都在这）")
                } else if (hasBundledRootfs()) {
                    say("[内置模式] 从 APK assets 解包 rootfs…")
                    mgr.installFromAssets()
                } else {
                    say("[下载模式] ${RootfsSource.DISTRO_LABEL}")
                    say("已选源：${DownloadPrefs.currentLabel(this, MirrorKind.ROOTFS)}")
                    val dl = RootfsDownloader(this).also { downloader = it }
                    val tarGz = dl.download(force) { emit(it) }
                    say("[下载完成] 校验通过，开始解包…")
                    updateNotification("正在解包 rootfs…")
                    mgr.installFromTarball(tarGz)
                    say("[解包完成] ${mgr.installStamp().lines().firstOrNull()}")
                }
                mgr.ensureViewerAssets()
                say("[桌面] 会话起来后会自动拉起 VNC 与 WebSocket 桥")
                startSession()
                launched = true
            } catch (e: InterruptedException) {
                say("[已取消]")
            } catch (e: Throwable) {
                say("[初始化失败] ${e.message}")
                exitSink?.invoke(-1)
            } finally {
                downloader = null
                imageDownloader = null
                if (!launched && session == null) {
                    main.post {
                        stopAll()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }.apply { name = "pocketvm-init"; isDaemon = true; start() }
    }

    private fun hasBundledRootfs(): Boolean = try {
        assets.open(RootfsSource.ASSET_NAME).close(); true
    } catch (_: Exception) { false }

    private fun holdWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketVM::Session")
            .apply { acquire(60 * 60 * 1000L) }
    }

    private fun startSession() {
        if (session != null) return
        safeStartForeground(buildNotification("正在启动…"))
        holdWakeLock()

        val spec = try {
            ProotLinuxBackend(this).buildLaunch()
        } catch (e: Throwable) {
            AppLog.e("SVC", "构建启动参数失败：${e.message}")
            try { exitSink?.invoke(-1) } catch (_: Throwable) { }
            try { outputSink?.invoke("[启动失败] ${e.message}\n") } catch (_: Throwable) { }
            stopAll()
            try { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() } catch (_: Throwable) { }
            return
        }

        session = PtySession(
            argv = spec.argv,
            env = spec.env,
            rows = spec.rows,
            cols = spec.cols,
            onOutput = { s -> outputSink?.invoke(s) },
            onRawOutput = { b -> rawOutputSink?.invoke(b) },
            onExit = { code ->
                try { exitSink?.invoke(code) } catch (_: Throwable) { }
                try { ProotLinuxBackend(this).onSessionEnded(code) } catch (_: Throwable) { }
                try { stopAll() } catch (_: Throwable) { }
                try { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() } catch (_: Throwable) { }
            },
        ).also { it.start() }

        main.post { try { startedSink?.invoke() } catch (_: Throwable) { } }

        // 容器起来后自动跑一次幂等 bootstrap.sh：
        // 首次装工具链 + 桌面，之后只把 VNC :1 与 6080 桥重新拉起来。
        injectBootstrapScript()
        updateNotification("${ProotLinuxBackend(this).displayName} · 运行中")
    }

    /**
     * 延迟是等 bash -l 读完 profile；脚本自身有 mkdir 锁，重复注入无害。
     * 已有会话时由 bootstrap() 直接调用本方法，避免 startSession 提前 return。
     */
    private fun injectBootstrapScript() {
        main.postDelayed({
            val f = File(StorageManager.resolve(this), "config/bootstrap.sh")
            if (f.exists() && session != null) {
                session?.write("bash /mnt/host/config/bootstrap.sh\n")
            }
        }, 2500)
    }

    // ==================== QEMU 整机引擎（v0.2.0） ====================

    private val qemuUnpacked get() = File(QemuEngine.publicDir(this), "ENGINE_UNPACKED")
    private val qemuFailed get() = File(QemuEngine.publicDir(this), "ENGINE_FAILED")

    /**
     * 下载静态 QEMU 整包 → 用「一次性 PRoot 进程」跑 qemu-setup.sh 解包
     * → 把静态 ELF 拷回私有目录 → 标记就绪。
     *
     * 刻意不复用交互式 PTY 会话：bootstrap.sh 可能正在装 300 MB 依赖，
     * 往终端注入命令会排队、轮询必然超时。一次性 proot 进程互不干扰。
     */
    private fun installQemuEngine() {
        if (bootstrapRunning) {
            say("[QEMU] 一键安装正在进行，等它结束后再单独装引擎")
            return
        }
        InstallState.reset()
        InstallState.stage(7, "准备 QEMU 引擎")
        updateNotification("下载 QEMU 引擎…")
        Thread {
            val ok = prepareQemuEngine()
            if (ok) {
                InstallState.done()
                updateNotification("QEMU 引擎已就绪")
            } else {
                InstallState.fail("QEMU 引擎安装失败：${QemuState.lastError}")
                updateNotification("QEMU 引擎安装失败")
                main.post {
                    try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) { }
                }
            }
        }.apply { name = "pocketvm-qemu-install"; isDaemon = true; start() }
    }

    /**
     * 阻塞式：下载静态 QEMU 整包 → 一次性 PRoot 进程解包 → ELF 装私有目录。
     * 一键安装流水线内联调用它当第 7 步，手动「安装 / 更新引擎」也走它。
     *
     * 刻意不复用交互式 PTY 会话：bootstrap.sh 可能正在装 300 MB 依赖，
     * 往终端注入命令会排队、轮询必然超时。一次性 proot 进程互不干扰。
     */
    private fun prepareQemuEngine(): Boolean {
        return try {
            safeStartForeground(buildNotification("准备 QEMU 引擎"))
            holdWakeLock()

            // 脚本每次都重新同步，避免旧版缺固件别名
            RootfsManager(this).ensureViewerAssets()

            val dl = QemuEngineDownloader(this).also { qemuDownloader = it }
            val pkg = dl.download(
                log = { s -> this@SessionService.say(s) },
                onProgress = { d, t -> emit(RootfsDownloader.Status.Progress(d, t)) }
            )
            qemuDownloader = null

            qemuUnpacked.delete(); qemuFailed.delete()
            say("[QEMU] 用一次性容器进程解包（不占用交互终端）…")

            val backend = ProotLinuxBackend(this)
            val spec = backend.buildLaunch()
            val argv = spec.argv.toMutableList()
            // 把尾部的交互 entry (/bin/bash -l) 换成一次性脚本调用
            val cut = argv.size - backend.profile.entry.size
            if (cut > 0 && cut < argv.size) argv.subList(cut, argv.size).clear()
            argv.addAll(listOf("/bin/bash", "-c",
                "bash /mnt/host/config/qemu-setup.sh ${pkg.name} " +
                "> /mnt/host/config/qemu-setup.log 2>&1"))

            val proc = try {
                Runtime.getRuntime().exec(argv.toTypedArray(), spec.env)
            } catch (e: Throwable) {
                throw IOException("起解包容器失败：${e.message}")
            }
            // 收干 stdout/stderr，避免管道填满把子进程阻塞住
            Thread {
                try { proc.inputStream.use { it.readBytes() } } catch (_: Throwable) { }
                try { proc.errorStream.use { it.readBytes() } } catch (_: Throwable) { }
            }.apply { name = "pocketvm-qemu-setup-io"; isDaemon = true; start() }

            val deadline = System.currentTimeMillis() + 8 * 60 * 1000L
            while (System.currentTimeMillis() < deadline &&
                !qemuUnpacked.exists() && !qemuFailed.exists()) {
                Thread.sleep(1500)
                val alive = try { proc.exitValue(); false } catch (_: Throwable) { true }
                if (!alive && !qemuUnpacked.exists() && !qemuFailed.exists()) {
                    Thread.sleep(5000)   // 再给标记文件一点落盘时间
                    break
                }
            }
            if (qemuFailed.exists() || !qemuUnpacked.exists()) {
                val tail = try {
                    File(StorageManager.resolve(this), "config/qemu-setup.log")
                        .readText().takeLast(500)
                } catch (_: Throwable) { "" }
                throw IOException("解包未完成：$tail")
            }

            val bins = QemuEngine.installBinaries(this)
            if (bins.isEmpty()) throw IOException("解包成功但没找到可执行 ELF")
            say("[QEMU] ✓ 引擎装好：${bins.joinToString(" / ")}")
            say("[QEMU] 现在可在「QEMU 虚拟机」里选镜像启动，VNC ${QemuEngine.VNC_ADDRESS}")
            AppLog.i("QEMU", "引擎安装完成 ${bins.joinToString(",")}")
            QemuState.lastError = ""
            true
        } catch (e: Throwable) {
            say("[QEMU] ✗ 安装失败：${e.message}")
            AppLog.e("QEMU", "引擎安装失败：${e.message}", e)
            QemuState.lastError = e.message ?: "未知错误"
            false
        } finally {
            qemuDownloader = null
        }
    }

    /** 起一台整机。VNC 输出 :2 → 5902，与 PRoot 桌面 :1 不冲突。 */
    private fun startQemu(presetId: String, imagePath: String, ramMB: Int) {
        if (QemuState.running) {
            say("[QEMU] 已有一台在跑，先点「停止」再起新的")
            return
        }
        try {
            val img = File(imagePath)
            val p = QemuEngine.preset(presetId)
            val ram = if (ramMB > 0) ramMB else p.ramMB
            val cmd = QemuEngine.buildCommand(this, presetId, img, ram)
            safeStartForeground(buildNotification("QEMU · ${p.label}"))
            holdWakeLock()

            val pb = ProcessBuilder(cmd.toList())
                .redirectErrorStream(true)
            val proc = pb.start()
            qemuProcess = proc
            QemuState.running = true
            QemuState.presetId = presetId
            QemuState.imageName = img.name
            QemuState.pid = try {
                proc.javaClass.getDeclaredMethod("pid").invoke(proc) as? Int ?: -1
            } catch (_: Throwable) { -1 }
            QemuState.lastError = ""

            say("[QEMU] ▶ 启动 ${p.label} · ${img.name} · ${ram}MB · -accel tcg,thread=multi")
            say("[QEMU] VNC ${QemuEngine.VNC_ADDRESS}（裸 RFB，无密码）")
            say("[QEMU] 命令：" + cmd.joinToString(" "))
            AppLog.i("QEMU", "启动 ${cmd.joinToString(" ")}")
            updateNotification("QEMU 运行中 · ${QemuEngine.VNC_ADDRESS}")

            // 容器在线就顺手把浏览器桥 6081 也拉起来；不在也不影响裸 RFB
            try {
                session?.write(
                    "pgrep -f 'websockify.*6081' >/dev/null || " +
                    "nohup websockify 127.0.0.1:6081 127.0.0.1:5902 " +
                    ">/dev/null 2>&1 &\n"
                )
            } catch (_: Throwable) { }

            Thread {
                try {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { l ->
                            AppLog.i("QEMU", l.take(300))
                            this@SessionService.say("[qemu] $l")
                        }
                    }
                    proc.waitFor()
                } catch (e: Throwable) {
                    AppLog.e("QEMU", "进程读取异常：${e.message}")
                } finally {
                    QemuState.running = false
                    qemuProcess = null
                    say("[QEMU] ■ 虚拟机已退出")
                    AppLog.i("QEMU", "虚拟机退出")
                    main.post {
                        try { updateNotification("QEMU 已停止 · 容器仍在") } catch (_: Throwable) { }
                    }
                }
            }.apply { name = "pocketvm-qemu-io"; isDaemon = true; start() }
        } catch (e: Throwable) {
            QemuState.running = false
            QemuState.lastError = e.message ?: ""
            say("[QEMU] ✗ 启动失败：${e.message}")
            AppLog.e("QEMU", "启动失败：${e.message}", e)
        }
    }

    private fun stopQemu() {
        val p = qemuProcess
        if (p == null) {
            QemuState.running = false
            return
        }
        try { p.destroy() } catch (_: Throwable) { }
        try { p.destroyForcibly() } catch (_: Throwable) { }
        qemuProcess = null
        QemuState.running = false
        say("[QEMU] ■ 已发送停止")
        AppLog.i("QEMU", "已停止")
    }

    // ==================== 输出 / 通知 ====================

    private fun say(s: String) {
        AppLog.i("TERM", s)
        val line = s + "\r\n"
        main.post {
            try { outputSink?.invoke(line) } catch (_: Throwable) { }
            try { rawOutputSink?.invoke(line.toByteArray(Charsets.UTF_8)) } catch (_: Throwable) { }
        }
    }

    private fun emit(st: RootfsDownloader.Status) {
        when (st) {
            is RootfsDownloader.Status.Message -> AppLog.i("NET", st.text)
            is RootfsDownloader.Status.Failed -> AppLog.e("NET", st.reason)
            is RootfsDownloader.Status.Done -> AppLog.i("NET", "下载阶段结束")
            is RootfsDownloader.Status.Progress -> { /* 太频繁，不逐条落盘 */ }
        }
        main.post { try { progressSink?.invoke(st) } catch (_: Throwable) { } }
    }

    /** 所有 startForeground 走这里：Android 12+ 的 FGS 限制 / 通知异常都不许冒泡到主线程 */
    private fun safeStartForeground(n: Notification) {
        try {
            startForeground(NOTIF_ID, n)
        } catch (e: Throwable) {
            AppLog.e("SVC", "startForeground 失败：${e.message}")
        }
    }

    private fun buildNotification(text: String): Notification {
        // API 23+ 才有 FLAG_IMMUTABLE；低版本退回 0，避免常量找不到
        val flags = if (android.os.Build.VERSION.SDK_INT >= 23)
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        else PendingIntent.FLAG_UPDATE_CURRENT
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val builder = if (android.os.Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, CHANNEL)
        else Notification.Builder(this)
        return builder
            .setContentTitle("PocketVM")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
        } catch (e: Throwable) {
            AppLog.e("SVC", "通知刷新失败：${e.message}")
        }
    }

    private fun stopAll() {
        session?.stop()
        session = null
        downloader?.cancelled = true
        imageDownloader?.cancelled = true
        qemuDownloader?.cancelled = true
        try { qemuProcess?.destroy() } catch (_: Throwable) { }
        try { qemuProcess?.destroyForcibly() } catch (_: Throwable) { }
        qemuProcess = null
        QemuState.running = false
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() { stopAll(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
