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

/**
 * 前台服务 + WakeLock。下载、解压、会话都放在这里，切到后台也不会被
 * Android 12+ 的 Phantom Process Killer 立刻回收。
 */
class SessionService : Service() {

    companion object {
        const val ACTION_INIT = "com.yourname.pocketvm.INIT"   // 确保 rootfs → 启动会话
        const val ACTION_START = "com.yourname.pocketvm.START"  // 直接启动（已安装时）
        const val ACTION_STOP = "com.yourname.pocketvm.STOP"
        const val EXTRA_FORCE = "force_reinstall"
        private const val CHANNEL = "pocketvm_session"
        private const val NOTIF_ID = 1001

        @Volatile var session: PtySession? = null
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
                stopAll()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_INIT -> initAndStart(intent.getBooleanExtra(EXTRA_FORCE, false))
            else -> startSession()
        }
        return START_STICKY
    }

    /** 全闭环：缺 proot 就补、缺 rootfs 就装 → 起会话。公共目录已有系统则直接复用 */
    private fun initAndStart(force: Boolean) {
        if (session != null) return
        startForeground(NOTIF_ID, buildNotification("准备 Linux 环境…"))
        holdWakeLock()

        Thread {
            fun say(s: String) {
                val line = s + "\r\n"
                main.post {
                    outputSink?.invoke(line)                       // 文本降级缓冲
                    rawOutputSink?.invoke(line.toByteArray(Charsets.UTF_8))  // xterm 主渲染
                }
            }
            fun emit(st: RootfsDownloader.Status) { main.post { progressSink?.invoke(st) } }

            try {
                val mgr = RootfsManager(this)
                val storage = StorageManager.resolve(this)
                say("[存储] ${StorageManager.statusText(this)}")
                StorageManager.ensureLayout(this)

                // ① proot 在私有目录，换签名重装会丢 → 自动补，不用用户再点一次
                if (!ProotInstaller.isInstalled(this)) {
                    say("[proot] 未安装，自动下载整包…")
                    val tar = ProotInstaller.download(this) { say("[proot] $it") }.getOrThrow()
                    say(ProotInstaller.installFromTarGz(this, tar).getOrThrow())
                } else {
                    say("[proot] 已就绪")
                }

                // ② rootfs 在公共目录，重装后 stamp 还在 → 不重下、不丢 home
                if (mgr.isInstalled() && !force) {
                    say("[rootfs] 复用已有系统：${mgr.rootfsDir.absolutePath}")
                    say("[home] 用户目录：${File(storage, "home").absolutePath}（写的东西都在这）")
                } else if (hasBundledRootfs()) {
                    say("[内置模式] 从 APK assets 解包 rootfs…")
                    mgr.installFromAssets()
                    say("[内置模式] 完成")
                } else {
                    say("[下载模式] ${RootfsSource.DISTRO_LABEL}")
                    say("已选源：${DownloadPrefs.currentLabel(this@SessionService, MirrorKind.ROOTFS)}")
                    say("镜像直链：${DownloadPrefs.orderedBases(this@SessionService, MirrorKind.ROOTFS).first() + RootfsSource.FILE}")
                    val dl = RootfsDownloader(this).also { downloader = it }
                    val tarGz = dl.download(force) { emit(it) }
                    say("[下载完成] 校验通过，开始解包…")
                    updateNotification("正在解包 rootfs…")
                    mgr.installFromTarball(tarGz)
                    say("[解包完成] ${mgr.installStamp().lines().firstOrNull()}")
                    say("[已写入] 国内 apt 源 / DNS / CA 证书，可直接 apt update")
                }

                say("装工具链： apt update && apt install -y build-essential git vim python3 cmake tmux")
                say("开桌面：   bash /mnt/host/config/start-desktop.sh")
                main.post { startSession() }
            } catch (e: InterruptedException) {
                say("[已取消]")
            } catch (e: Exception) {
                say("[初始化失败] ${e.message}")
                exitSink?.invoke(-1)
            } finally {
                downloader = null
                if (session == null) {
                    main.post {
                        stopAll()          // 失败时也要释放 WakeLock，别空耗电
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
            .apply { acquire(30 * 60 * 1000L) }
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

        main.post {
            startedSink?.invoke()   // 让 xterm fit 一次，PTY 行列数与屏幕对齐
        }
        updateNotification("${ProotLinuxBackend(this).displayName} · 运行中")
    }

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
