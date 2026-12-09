package com.yourname.pocketvm

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import java.io.File

/**
 * 用户目录底下的共享目录：/storage/emulated/0/PocketVM/
 *
 * 为什么不放 getExternalFilesDir()：那个属于「应用外部私有目录」，卸载时一样被删。
 * 用公共目录 + 所有文件访问权限，卸载 / 换签名重装都保留：
 *
 *   PocketVM/
 *     rootfs/ubuntu/    系统（重装直接复用，不用重下 26 MiB）
 *     home/             用户代码，绑定成容器里的 /root（写的东西全在这）
 *     shared/           手机 ↔ 容器互传
 *     config/           sources.list、start-desktop.sh（可在手机上直接改）
 *     downloads/        rootfs / proot 安装包缓存
 *
 * 例外：proot 与 loader **必须留在 App 私有 files/** —— /sdcard 通常是 noexec 挂载，
 * 放过去 exec 会 Permission denied。它们只有 200 KB，重装后重下一次即可。
 */
object StorageManager {

    const val DIR_NAME = "PocketVM"

    fun publicRoot(): File = File(Environment.getExternalStorageDirectory(), DIR_NAME)

    /**
     * 有没有写公共目录的能力：以「实际写探针」为唯一判据。
     * 部分设备 targetSdk 28 + requestLegacyExternalStorage 即使没开
     * MANAGE_EXTERNAL_STORAGE 也能写，硬卡权限声明会白白退回私有目录。
     */
    fun hasPermission(ctx: Context): Boolean = probeWritable(publicRoot())

    private fun probeWritable(root: File): Boolean = try {
        root.mkdirs()
        val p = File(root, ".probe")
        p.writeText("ok")
        val ok = p.exists() && p.readText() == "ok"
        p.delete()
        ok
    } catch (_: Exception) { false }

    /** 可用就用公共目录，没授权时退回私有目录（功能不残废，只是不持久） */
    fun resolve(ctx: Context): File =
        if (hasPermission(ctx)) publicRoot() else File(ctx.filesDir, DIR_NAME)

    fun isPublic(ctx: Context) = resolve(ctx).absolutePath == publicRoot().absolutePath

    fun statusText(ctx: Context): String = if (isPublic(ctx))
        "共享目录 ✓ /sdcard/PocketVM（卸载不丢）"
    else
        "⚠ 未授权公共存储，数据仍在私有目录（卸载会丢）→ 点「存储权限」"

    /** 建立完整目录骨架，返回根目录 */
    fun ensureLayout(ctx: Context): File {
        val root = resolve(ctx)
        listOf("rootfs", "home", "shared", "config", "downloads").forEach {
            File(root, it).mkdirs()
        }
        return root
    }

    /** 跳到「所有文件访问权限」设置页；老系统走应用详情 */
    fun openPermissionSettings(ctx: Context) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                @Suppress("NewApi")
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                        .setData(Uri.parse("package:${ctx.packageName}"))
                )
            } else {
                ctx.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.parse("package:${ctx.packageName}"))
                )
            }
        } catch (_: Exception) {
            try {
                @Suppress("NewApi")
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: Exception) { }
        }
    }

    fun requestLegacyIfNeeded(activity: android.app.Activity) {
        if (Build.VERSION.SDK_INT in 26..28 &&
            activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            activity.requestPermissions(
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 2
            )
        }
    }
}
