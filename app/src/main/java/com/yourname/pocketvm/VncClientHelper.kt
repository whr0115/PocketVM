package com.yourname.pocketvm

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast

/**
 * VNC 只负责一件事：把连接地址给出来。
 *
 * 不检测任何客户端、不判断装没装、不跳应用商店或下载页。
 * 用户自己写 Viewer，包名现在还没定，所以代码里不写死任何客户端包名。
 *
 * 桌面起在容器里（TigerVNC :1），同时提供两条通道，都只绑 127.0.0.1：
 *   ① 裸 TCP RFB   127.0.0.1:5901        任意 RFB 3.8 / 无密码客户端
 *   ② WebSocket     127.0.0.1:6080        浏览器里自写的 JS Viewer（websockify 桥）
 *
 * ② 只在 /sdcard/PocketVM/config/vnc-viewer/index.html 存在时由桌面脚本自动起，
 * 没有页面就完全不影响 ①。这里只展示/复制地址，不负责托管页面。
 */
object VncClientHelper {

    const val HOST = "127.0.0.1"
    const val PORT = 5901          // TigerVNC :1
    const val ADDRESS = "$HOST:$PORT"
    const val VNC_URL = "vnc://$ADDRESS"

    const val WEB_PORT = 6080      // websockify（可选）
    const val VIEWER_URL = "http://$HOST:$WEB_PORT/"
    const val WS_URL = "ws://$HOST:$WEB_PORT/websockify"

    const val CONNECTION_INFO =
        "裸 RFB ：$ADDRESS\n" +
        "vnc:// ：$VNC_URL\n" +
        "浏览器 ：$VIEWER_URL\n" +
        "WS     ：$WS_URL\n" +
        "密码：无（只监听 127.0.0.1，局域网不可达）\n" +
        "分辨率：1280x720 · 桌面：Xfce · RFB 3.8 / None 鉴权\n\n" +
        "① 任意支持无密码 RFB 的客户端填 $ADDRESS 即可\n" +
        "② 浏览器 Viewer 放 /sdcard/PocketVM/config/vnc-viewer/，\n" +
        "   桌面脚本会自动起 websockify 桥，打开 $VIEWER_URL\n\n" +
        "起服务：侧栏「启动 VNC 桌面」\n" +
        "容器内：bash /mnt/host/config/start-desktop.sh\n" +
        "停服务：vncserver -kill :1\n\n" +
        "──────── QEMU 整机（另一套引擎）────────\n" +
        "裸 RFB ：${QemuEngine.VNC_ADDRESS}\n" +
        "浏览器 ：${QemuEngine.VIEWER_URL}（容器在线时自动起桥）\n" +
        "侧栏「QEMU 虚拟机」里选镜像启动，两边端口不冲突。"

    private const val PREF = "pocketvm_vnc"
    private const val KEY_CUSTOM_PKG = "custom_pkg"
    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun customPackage(ctx: Context): String = sp(ctx).getString(KEY_CUSTOM_PKG, "") ?: ""
    fun setCustomPackage(ctx: Context, pkg: String) =
        sp(ctx).edit().putString(KEY_CUSTOM_PKG, pkg.trim()).apply()

    fun isInstalled(ctx: Context, pkg: String): Boolean = try {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: Exception) { false }

    /** 唯一入口：只显示地址，并提供复制两种地址 */
    fun showInfo(activity: Activity) {
        val pkg = customPackage(activity)
        val canOpen = pkg.isNotEmpty() && isInstalled(activity, pkg)
        val items = arrayOf(
            "复制 PRoot 桌面 RFB · $ADDRESS",
            "复制浏览器 Viewer 网址 · $VIEWER_URL",
            "复制 QEMU 整机 RFB · ${QemuEngine.VNC_ADDRESS}",
            if (canOpen) "打开我的客户端（$pkg）" else "设置客户端包名（可选，可留空）",
            "关闭",
        )
        AlertDialog.Builder(activity)
            .setTitle("VNC 连接地址")
            .setMessage(CONNECTION_INFO)
            .setItems(items) { d, which ->
                when (which) {
                    0 -> copy(activity, "VNC 地址", ADDRESS)
                    1 -> copy(activity, "Viewer 网址", VIEWER_URL)
                    2 -> copy(activity, "QEMU VNC", QemuEngine.VNC_ADDRESS)
                    3 -> if (canOpen) openCustom(activity, pkg) else promptCustomPackage(activity)
                }
                d.dismiss()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun copy(activity: Activity, label: String, text: String) {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(activity, "已复制 $text", Toast.LENGTH_SHORT).show()
    }

    /** 只填包名，不预设、不推荐、不校验是不是 VNC 客户端 */
    private fun promptCustomPackage(activity: Activity) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(customPackage(activity))
            hint = "例如 com.example.myvnc（可留空）"
            setSingleLine(true)
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 8)
            addView(input)
        }
        AlertDialog.Builder(activity)
            .setTitle("自定义 VNC 客户端包名")
            .setMessage("填你自己写的客户端包名；留空就只显示地址，不做任何跳转。\n" +
                "这里不会替你安装或推荐任何 App。")
            .setView(box)
            .setPositiveButton("保存") { _, _ -> setCustomPackage(activity, input.text.toString()) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openCustom(activity: Activity, pkg: String) {
        val i = activity.packageManager.getLaunchIntentForPackage(pkg)
        if (i == null) {
            Toast.makeText(activity, "找不到这个包：$pkg", Toast.LENGTH_SHORT).show()
        } else {
            try { activity.startActivity(i) }
            catch (e: Exception) { Toast.makeText(activity, "打不开：${e.message}", Toast.LENGTH_SHORT).show() }
        }
    }
}
