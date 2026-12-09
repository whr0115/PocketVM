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
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Linux 会话", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                downloader?.cancelled = true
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
        startForeground(NOTIF_ID, buildNotification("一键安装 · 准备中…"))
        holdWakeLock()

        Thread {
            var ok = false
            try {
                val mgr = RootfsManager(this)
                val storage = StorageManager.resolve(this)

                stage(1, 6, "准备共享目录")
                StorageManager.ensureLayout(this)
                say("[存储] ${StorageManager.statusText(this)}")
                mgr.ensureViewerAssets()
                say("[assets] Viewer 页面 / bootstrap.sh / start-desktop.sh 已就位")

                // ① proot（私有目录，重装 APK 会丢 → 自动补）
                stage(2, 6, "下载 proot 引擎")
                if (!ProotInstaller.isInstalled(this) || force) {
                    val src = DownloadPrefs.currentLabel(this, MirrorKind.PROOT)
                    say("[proot] 源：$src")
                    val tar = ProotInstaller.download(this) { say("[proot] $it") }.getOrThrow()
                    say("[proot] " + ProotInstaller.installFromTarGz(this, tar).getOrThrow())
                } else say("[proot] 已就绪，跳过")

                // ② rootfs（公共目录，已有则复用）
                stage(3, 6, "下载 Ubuntu 系统")
                if (mgr.isInstalled() && !force) {
                    say("[rootfs] 复用已有系统：${mgr.rootfsDir.absolutePath}")
                } else if (hasBundledRootfs()) {
                    say("[rootfs] 从 APK assets 解包…")
                    mgr.installFromAssets()
                } else {
                    say("[rootfs] ${RootfsSource.DISTRO_LABEL} · 源：" +
                        DownloadPrefs.currentLabel(this, MirrorKind.ROOTFS))
                    val dl = RootfsDownloader(this).also { downloader = it }
                    val tarGz = dl.download(force) { emit(it) }
                    stage(4, 6, "解包系统（写入 apt 源 / DNS / CA）")
                    mgr.installFromTarball(tarGz)
                }
                // 重装 rootfs 后 config 可能被重写，再同步一次 assets
                mgr.ensureViewerAssets()

                // ③ 起会话；容器里的 bootstrap.sh 由注入命令触发
                stage(5, 6, "启动会话并安装工具链 / 桌面")
                ensureDesktopBootstrapScript(storage)
                if (session == null) startSession()
                else injectBootstrapScript()   // 已有会话时 startSession 会直接 return

                // ④ 等容器内 bootstrap.sh 写出完成标记
                stage(6, 6, "等待容器初始化完成（首次约 300 MB）")
                ok = waitForBootstrapDone(storage)
                if (ok) {
                    BootstrapManager.markDone(this)
                    updateNotification("已就绪 · 5901 / 6080")
                    say("\n[✓] 全部装完：裸 RFB 127.0.0.1:5901 · 浏览器 http://127.0.0.1:6080/\n")
                } else {
                    updateNotification("一键安装未完成，看终端日志")
                    say("\n[!] 容器初始化超时或会话退出，重开 App 会自动从断点续跑\n")
                }
            } catch (e: InterruptedException) {
                say("[已取消]")
            } catch (e: Exception) {
                say("[一键安装失败] ${e.message}")
                updateNotification("安装失败：${e.message?.take(40)}")
                exitSink?.invoke(-1)
            } finally {
                downloader = null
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
                return false
            }
            if (mark.exists()) return true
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
        updateNotification(line)
        emit(RootfsDownloader.Status.Message(line))
    }

    // ==================== 手动启动 / 会话 ====================

    /** 全闭环：缺 proot 就补、缺 rootfs 就装 → 起会话。公共目录已有系统则直接复用 */
    private fun initAndStart(force: Boolean) {
        if (session != null) return
        startForeground(NOTIF_ID, buildNotification("准备 Linux 环境…"))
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
                    say("[proot] 未安装，自动下载整包…")
                    val tar = ProotInstaller.download(this) { say("[proot] $it") }.getOrThrow()
                    say(ProotInstaller.installFromTarGz(this, tar).getOrThrow())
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
            } catch (e: Exception) {
                say("[初始化失败] ${e.message}")
                exitSink?.invoke(-1)
            } finally {
                downloader = null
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
        startForeground(NOTIF_ID, buildNotification("正在启动…"))
        holdWakeLock()

        val spec = try {
            ProotLinuxBackend(this).buildLaunch()
        } catch (e: Exception) {
            exitSink?.invoke(-1)
            outputSink?.invoke("[启动失败] ${e.message}\n")
            stopAll()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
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
                exitSink?.invoke(code)
                ProotLinuxBackend(this).onSessionEnded(code)
                stopAll()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            },
        ).also { it.start() }

        main.post { startedSink?.invoke() }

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
        val line = s + "\r\n"
        main.post {
            outputSink?.invoke(line)
            rawOutputSink?.invoke(line.toByteArray(Charsets.UTF_8))
        }
    }

    private fun emit(st: RootfsDownloader.Status) { main.post { progressSink?.invoke(st) } }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("PocketVM")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun stopAll() {
        session?.stop()
        session = null
        downloader?.cancelled = true
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() { stopAll(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
