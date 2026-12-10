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
        const val EXTRA_FORCE = "force_reinstall"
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
                bootstrapRunning = false
                stopAll()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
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
                val selected = ImagePrefs.selected(this)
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
                        BootstrapManager.markDone(this)
                        InstallState.done()
                        updateNotification("已就绪 · 5901 / 6080")
                        say("\n[✓] 全部装完：裸 RFB 127.0.0.1:5901 · 浏览器 http://127.0.0.1:6080/\n")
                        AppLog.i("BOOT", "===== 一键安装完成 =====")
                    } else {
                        InstallState.fail("容器初始化未完成，重开 App 会从断点续跑")
                        updateNotification("一键安装未完成，看终端日志")
                        say("\n[!] 容器初始化超时或会话退出，重开 App 会自动从断点续跑\n")
                        AppLog.w("BOOT", "===== 一键安装未完成，等待续跑 =====")
                    }
                } else {
                    // 用户只勾了完整 Ubuntu / Windows：没有可启动的容器，如实收尾
                    ok = true
                    BootstrapManager.markDone(this)
                    InstallState.done()
                    updateNotification("镜像已归档 · 等待对应引擎")
                    say("\n[✓] 所选镜像已下载归档到 /sdcard/PocketVM/downloads/\n" +
                        "[!] 本次没勾「Ubuntu 迷你版」，所以没有可启动的容器。\n" +
                        "    完整 Ubuntu 需要「完整系统引擎」、Windows 需要第二版 QEMU 引擎；\n" +
                        "    随时可在侧栏「选择系统」重新勾选迷你版。\n")
                    AppLog.i("BOOT", "===== 镜像归档完成（无可运行容器）=====")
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
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() { stopAll(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
