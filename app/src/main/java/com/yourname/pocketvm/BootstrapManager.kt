package com.yourname.pocketvm

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import java.io.File

/**
 * 装上 APK 之后的「一次性自动装完」编排器。
 *
 * 用户只需要做三件事：连上网、给存储权限、在唯一一次弹窗里选下载源。
 * 其余全部由 SessionService.ACTION_BOOTSTRAP 在前台服务里串完：
 *
 *   ① 建目录 / 释放 assets（Viewer 页面 + bootstrap.sh）
 *   ② 下载并校验 proot 整包
 *   ③ 下载并校验 Ubuntu rootfs → 解包（含 apt 源 / DNS / CA）
 *   ④ 起会话 → 容器里跑 bootstrap.sh：工具链 + Xfce + TigerVNC + websockify
 *   ⑤ 起桌面 :1 与 6080 桥 → 写完成标记
 *
 * 断点续跑：每一步都先查「是否已装好」，已装好就跳过。中途断网 / 被杀，
 * 重新打开 App 会从断点接着走，不会重复下载 26 MiB 或重复 apt 300 MB。
 */
object BootstrapManager {

    private const val PREF = "pocketvm_bootstrap"
    private const val KEY_DECLINED = "declined"
    private const val KEY_DONE = "done"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    @Volatile private var permissionPromptShowing = false
    @Volatile private var lastLaunchAt = 0L

    /** 完成标记放公共目录，卸载 APK 也不丢；换签名覆盖安装后直接复用 */
    fun doneFile(ctx: Context): File =
        File(StorageManager.resolve(ctx), "config/BOOTSTRAP_DONE")

    fun isDone(ctx: Context): Boolean =
        sp(ctx).getBoolean(KEY_DONE, false) || doneFile(ctx).exists()

    fun markDone(ctx: Context) {
        sp(ctx).edit().putBoolean(KEY_DONE, true).apply()
        runCatching { doneFile(ctx).writeText("ok ${System.currentTimeMillis()}") }
        AppLog.clearCrashFlag(ctx)
        AppLog.i("BOOT", "写入完成标记 BOOTSTRAP_DONE")
    }

    fun reset(ctx: Context) {
        sp(ctx).edit().clear().apply()
        AppLog.clearCrashFlag(ctx)
        val root = StorageManager.resolve(ctx)
        runCatching {
            File(root, "config/BOOTSTRAP_DONE").delete()
            File(root, "config/BOOTSTRAP_FAILED").delete()
            File(root, "home/.pocketvm_bootstrap_done").delete()
        }
    }

    fun declined(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_DECLINED, false)
    fun setDeclined(ctx: Context, v: Boolean) =
        sp(ctx).edit().putBoolean(KEY_DECLINED, v).apply()

    fun isOnline(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT >= 29) {
            val n = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(n)
            caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        } else {
            @Suppress("DEPRECATION")
            cm.activeNetworkInfo?.isConnected == true
        }
    } catch (_: Exception) { false }

    /**
     * App 启动 / 从设置页返回时调用。
     * 已完成 → 什么都不做；缺权限 → 弹一次引导；没网 → 只提示不弹选源。
     */
    fun maybeAutoStart(activity: Activity, refresh: () -> Unit) {
        if (activity.isFinishing) return
        if (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed) return
        if (isDone(activity)) return

        // ★ 崩溃循环断路器：上次是崩掉的，就别再自动拉服务了。
        //   否则「打开 → 自动装 → 崩 → 再打开 → 又自动装」会无限重演，
        //   用户连看日志的机会都没有。停在这里弹窗，把堆栈交到用户手上。
        val crashAt = AppLog.lastCrashAt(activity)
        if (crashAt > 0 && System.currentTimeMillis() - crashAt < 10 * 60 * 1000L) {
            AppLog.w("BOOT", "检测到 10 分钟内发生过崩溃，暂停自动安装，避免反复闪退")
            showCrashDialog(activity, refresh)
            return
        }

        if (SessionService.bootstrapRunning) {
            // 装到一半退到后台再回来：把进度弹窗重新打开，接着看
            InstallProgressDialog.show(activity)
            return
        }
        if (!StorageManager.hasPermission(activity)) {
            AppLog.w("BOOT", "缺少公共存储权限，弹引导")
            promptPermission(activity)
            return
        }
        if (!isOnline(activity)) {
            AppLog.w("BOOT", "未联网，等待用户联网后自动继续")
            android.widget.Toast.makeText(activity,
                "未联网：连上 WiFi / 数据后重新打开 App 即可自动继续",
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val needPick = DownloadPrefs.getBase(activity, MirrorKind.ROOTFS) == null ||
            DownloadPrefs.getBase(activity, MirrorKind.PROOT) == null
        if (needPick) {
            // 用户主动取消过选源窗就不再自动打扰；侧栏「一键装好」随时可重来
            if (!declined(activity)) {
                AppLog.i("BOOT", "首次启动，弹出选源向导")
                startWizard(activity, refresh)
            }
        } else {
            AppLog.i("BOOT", "检测到未完成安装，自动从断点续跑")
            launch(activity, refresh)
        }
    }

    /** 崩溃后停下来，把堆栈摆给用户，而不是接着自动装、接着崩 */
    private fun showCrashDialog(activity: Activity, refresh: () -> Unit) {
        try {
            val f = AppLog.crashFile(activity)
            val snippet = try {
                f.readLines().takeLast(14).joinToString("\n")
            } catch (_: Exception) { "（崩溃日志还没写出来）" }
            AlertDialog.Builder(activity)
                .setTitle("已暂停自动安装")
                .setMessage(
                    "上次启动崩溃了，已自动停止一键安装，避免反复闪退。\n\n" +
                    "崩溃原因已存到：\n/sdcard/Download/PocketVM-崩溃日志.txt\n" +
                    "把这个 TXT 发我就能定位。\n\n" +
                    "最近几行：\n" + snippet.take(700))
                .setPositiveButton("仍要继续") { _, _ ->
                    AppLog.clearCrashFlag(activity)
                    launch(activity, refresh)
                }
                .setNeutralButton("看完整堆栈") { _, _ ->
                    (activity as? MainActivity)?.showCrashLog()
                }
                .setNegativeButton("先不装", null)
                .setCancelable(true)
                .show()
        } catch (e: Exception) {
            AppLog.e("BOOT", "崩溃提示弹窗失败：${e.message}", e)
        }
    }

    private fun promptPermission(activity: Activity) {
        if (permissionPromptShowing) return
        permissionPromptShowing = true
        AlertDialog.Builder(activity)
            .setTitle("第一步：给存储权限")
            .setMessage(
                "PocketVM 把系统、代码和共享目录放在 /sdcard/PocketVM/，\n" +
                "卸载 App 或覆盖安装都不会丢。\n\n" +
                "请点「去授权」打开系统设置，开启「所有文件访问权限」后返回，\n" +
                "剩下的会自动接着装完。")
            .setPositiveButton("去授权") { _, _ ->
                StorageManager.openPermissionSettings(activity)
            }
            .setNegativeButton("稍后", null)
            .setOnDismissListener { permissionPromptShowing = false }
            .show()
    }

    /** 唯一一次需要用户动手的弹窗：一次同时选系统源与 proot 源 */
    fun startWizard(activity: Activity, refresh: () -> Unit) {
        // 取消也记一次，避免每次 onResume 都弹窗骚扰；侧栏「一键装好」随时可重来
        BootstrapWizard.show(
            activity,
            onGo = {
                AppLog.i("BOOT", "已选源：系统=${DownloadPrefs.currentLabel(activity, MirrorKind.ROOTFS)} " +
                    "· proot=${DownloadPrefs.currentLabel(activity, MirrorKind.PROOT)}")
                setDeclined(activity, false)
                launch(activity, refresh)
            },
            onCancel = {
                AppLog.i("BOOT", "用户取消了选源窗，改为手动触发")
                setDeclined(activity, true)
            },
        )
    }

    /** 手动入口：侧栏「一键装好 / 重选源」 */
    fun manual(activity: Activity, refresh: () -> Unit, chooseMirror: Boolean) {
        if (!StorageManager.hasPermission(activity)) { promptPermission(activity); return }
        if (!isOnline(activity)) {
            android.widget.Toast.makeText(activity, "先连上网再点一键装好",
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        if (chooseMirror || DownloadPrefs.getBase(activity, MirrorKind.ROOTFS) == null ||
            DownloadPrefs.getBase(activity, MirrorKind.PROOT) == null) {
            startWizard(activity, refresh)
        } else {
            launch(activity, refresh)
        }
    }

    private fun launch(activity: Activity, refresh: () -> Unit) {
        if (activity.isFinishing) return
        if (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed) return
        val now = System.currentTimeMillis()
        if (now - lastLaunchAt < 8_000 || SessionService.bootstrapRunning) {
            InstallProgressDialog.show(activity)
            return
        }
        lastLaunchAt = now
        AppLog.i("BOOT", "启动 ACTION_BOOTSTRAP 前台服务")
        val i = Intent(activity, SessionService::class.java)
            .setAction(SessionService.ACTION_BOOTSTRAP)
        // Android 12+ 从后台起前台服务会抛 ForegroundServiceStartNotAllowedException，
        // 之前没接住 → 主线程未捕获异常 → 闪退。这里全部兜住并给可操作提示。
        try {
            if (Build.VERSION.SDK_INT >= 26) activity.startForegroundService(i)
            else activity.startService(i)
        } catch (e: Exception) {
            AppLog.e("BOOT", "启动前台服务失败：${e.message}", e)
            android.widget.Toast.makeText(activity,
                "系统限制了后台自动启动，请点侧栏「一键装好 / 继续」手动开始",
                android.widget.Toast.LENGTH_LONG).show()
            refresh()
            return
        }
        try { InstallProgressDialog.show(activity) }
        catch (e: Exception) { AppLog.e("BOOT", "进度弹窗失败：${e.message}", e) }
        refresh()
    }
}
