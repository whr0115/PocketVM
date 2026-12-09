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
 * 不检测任何客户端、不判断 RVNC / bVNC 装没装、不跳应用商店或下载页。
 * 用户可能自己写 VNC 客户端，包名现在还没定，所以这里不写死任何包名。
 *
 * 唯一的可选项是「自定义客户端包名」：默认空，用户哪天想好了自己填，
 * 填了且手机上确实装了，弹窗才多出一个「打开」按钮；不填就完全不出现。
 * 即使不填，也不影响拿地址去连。
 */
object VncClientHelper {

    /** 服务只在容器里监听回环地址，局域网/外网都连不到 */
    const val HOST = "127.0.0.1"
    const val PORT = 5901
    const val ADDRESS = "$HOST:$PORT"
    const val VNC_URL = "vnc://$ADDRESS"

    const val CONNECTION_INFO =
        "地址：$ADDRESS\n" +
        "URL ：$VNC_URL\n" +
        "密码：无（只监听 127.0.0.1，局域网不可达）\n" +
        "分辨率：1280x720 · 桌面：Xfce · RFB 3.8\n\n" +
        "起服务：侧栏「启动 VNC 桌面」，或容器内执行\n" +
        "  bash /mnt/host/config/start-desktop.sh\n" +
        "脚本：/sdcard/PocketVM/config/start-desktop.sh\n" +
        "停服务：vncserver -kill :1"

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

    /** 唯一入口：弹一个只有地址（和可选复制）的框 */
    fun showInfo(activity: Activity) {
        val pkg = customPackage(activity)
        val canOpen = pkg.isNotEmpty() && isInstalled(activity, pkg)

        val builder = AlertDialog.Builder(activity)
            .setTitle("VNC 连接地址")
            .setMessage(CONNECTION_INFO)
            .setPositiveButton("关闭", null)
            .setNeutralButton("复制地址", null)

        if (canOpen) {
            builder.setNegativeButton("打开我的客户端", null)
        } else {
            // 不填包名时也给一个入口，但绝不引导下载任何具体 App
            builder.setNegativeButton("设置客户端包名", null)
        }

        val dlg = builder.create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { copyAddress(activity) }
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                if (canOpen) openCustom(activity, pkg) else promptCustomPackage(activity)
                dlg.dismiss()
            }
        }
        dlg.show()
    }

    private fun copyAddress(activity: Activity) {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("VNC 地址", ADDRESS))
        Toast.makeText(activity, "已复制 $ADDRESS", Toast.LENGTH_SHORT).show()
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
