package com.yourname.pocketvm

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/**
 * RVNC = RealVNC Viewer（Android 客户端）。
 * 装了就直接拉起并给出连接参数；没装就跳到下载页，不再静默退回别的客户端。
 */
object VncClientHelper {

    const val RVNC_PKG = "com.realvnc.viewer.android"
    const val BVNC_PKG = "com.iiordanov.bVNC"

    /** 多个下载入口，按「最可能打开」排序，前面打不开就退下一个 */
    val DOWNLOAD_URLS = listOf(
        "market://details?id=$RVNC_PKG" to "应用商店",
        "https://play.google.com/store/apps/details?id=$RVNC_PKG" to "Google Play 网页",
        "https://www.realvnc.com/en/connect/download/viewer/" to "RealVNC 官网",
    )

    const val CONNECTION_INFO =
        "地址：127.0.0.1:5901\n" +
        "密码：无（只监听 127.0.0.1，局域网不可达）\n" +
        "分辨率：1280x720 · 桌面：Xfce\n\n" +
        "脚本：/sdcard/PocketVM/config/start-desktop.sh\n" +
        "（容器里对应 /mnt/host/config/start-desktop.sh）"

    fun isInstalled(ctx: Context, pkg: String = RVNC_PKG): Boolean = try {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: Exception) { false }

    /** 入口：有 RVNC 就打开，没有就弹「去下载」 */
    fun openOrPrompt(activity: Activity, onLaunched: (() -> Unit)? = null) {
        if (isInstalled(activity)) {
            val i = activity.packageManager.getLaunchIntentForPackage(RVNC_PKG)
            if (i != null) {
                try {
                    activity.startActivity(i)
                    onLaunched?.invoke()
                    return
                } catch (_: Exception) { }
            }
        }
        promptDownload(activity)
    }

    private fun promptDownload(activity: Activity) {
        val entries = arrayOf(
            "去下载 RealVNC Viewer（应用商店 / Play）",
            "试试备用客户端 bVNC",
            "复制下载地址",
            "查看连接参数",
        )
        AlertDialog.Builder(activity)
            .setTitle("未检测到 RVNC")
            .setMessage("这台设备上没有 RealVNC Viewer（com.realvnc.viewer.android）。\n" +
                "VNC 服务已经在容器里跑起来了，装个客户端就能看到桌面。")
            .setItems(entries) { _, which ->
                when (which) {
                    0 -> openFirstAvailable(activity)
                    1 -> openAltClient(activity)
                    2 -> copyLinks(activity)
                    3 -> AlertDialog.Builder(activity)
                        .setTitle("VNC 连接参数")
                        .setMessage(CONNECTION_INFO)
                        .setPositiveButton("知道了", null)
                        .show()
                }
            }
            .setNegativeButton("稍后再说", null)
            .show()
    }

    private fun openFirstAvailable(activity: Activity) {
        for ((url, _) in DOWNLOAD_URLS) {
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Toast.makeText(activity, "已打开下载页：$url", Toast.LENGTH_SHORT).show()
                return
            } catch (_: Exception) { }
        }
        // 全都打不开：至少把地址复制到剪贴板
        copyLinks(activity)
    }

    private fun openAltClient(activity: Activity) {
        if (isInstalled(activity, BVNC_PKG)) {
            activity.packageManager.getLaunchIntentForPackage(BVNC_PKG)?.let {
                try { activity.startActivity(it); return } catch (_: Exception) { }
            }
        }
        openFirstAvailable(activity)
    }

    private fun copyLinks(activity: Activity) {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("RVNC 下载地址",
            DOWNLOAD_URLS.joinToString("\n") { it.first }))
        Toast.makeText(activity, "下载地址已复制，粘贴到浏览器即可", Toast.LENGTH_LONG).show()
    }
}
