package com.yourname.pocketvm

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * 一键安装里唯一需要用户动手的一步：挑下载源。
 *
 * 系统镜像和 proot 引擎两组一次性列全、并发测速，各自自动预选最快；
 * 用户可改，点「开始自动安装」后剩下的全部由前台服务跑完。
 */
object BootstrapWizard {
    private val main = Handler(Looper.getMainLooper())

    @Volatile var showing = false
        private set

    fun show(activity: Activity, onGo: () -> Unit, onCancel: () -> Unit = {}) {
        if (showing) return
        if (activity.isFinishing) return
        if (android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed) return
        showing = true
        var committed = false

        // Activity 还活着才刷新 UI。测速是异步的，用户可能已经退出，
        // 对已销毁 Activity 的 View 操作会抛异常并杀进程。
        fun alive(): Boolean = !activity.isFinishing &&
            !(android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed)
        val rootfs = MirrorCatalog.list(MirrorKind.ROOTFS)
        val proot = MirrorCatalog.list(MirrorKind.PROOT)
        val all = rootfs + proot
        val cut = rootfs.size

        val results = MutableList(all.size) { BenchResult(all[it]) }
        val resViews = mutableListOf<TextView>()
        val radios = mutableListOf<RadioButton>()
        val checked = intArrayOf(-1, -1)   // 0 = 系统镜像，1 = proot 引擎

        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 8, 20, 8)
        }

        panel.addView(TextView(activity).apply {
            text = "只这一步需要你选：系统和 proot 各挑一个下载源。\n" +
                "点「开始」后全自动装完：proot → 系统 → Viewer 页面 → 工具链与桌面 → VNC 与 WebSocket 桥。\n" +
                "已自动测速并预选最快，你可以改；开了代理就选标「主站」的那条。"
            setTextColor(Color.parseColor("#8FA3B8"))
            textSize = 12f
            setPadding(8, 4, 8, 14)
        })

        fun heading(t: String) = TextView(activity).apply {
            text = t
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#7BD8C0"))
            setPadding(4, 12, 4, 6)
        }

        fun select(i: Int) {
            val g = if (i < cut) 0 else 1
            val from = if (g == 0) 0 else cut
            val to = if (g == 0) cut else all.size
            for (j in from until to) radios[j].isChecked = (j == i)
            checked[g] = i
        }

        panel.addView(heading("系统镜像 · Ubuntu 22.04 base · 26 MiB"))
        all.forEachIndexed { i, item ->
            if (i == cut) panel.addView(heading("proot 引擎 · 175 KB"))
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(8, 11, 8, 11)
                background = activity.getDrawable(R.drawable.bg_item)
                setOnClickListener { select(i) }
            }
            val rb = RadioButton(activity).apply { isClickable = false; isFocusable = false }
            radios.add(rb)
            row.addView(rb, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT))

            val texts = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(4, 0, 8, 0)
            }
            texts.addView(TextView(activity).apply {
                text = item.label + if (item.official) "  ★主站" else ""
                setTextColor(Color.parseColor("#EAF2FA"))
                textSize = 14f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT))
            texts.addView(TextView(activity).apply {
                text = item.region + " · " + item.base.removePrefix("https://").take(46)
                setTextColor(Color.parseColor("#6E8296"))
                textSize = 10f
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(texts, LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val res = TextView(activity).apply {
                text = "测速中…"
                setTextColor(Color.parseColor("#F0C674"))
                textSize = 11f
                gravity = Gravity.END
                maxWidth = (108 * activity.resources.displayMetrics.density).toInt()
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            resViews.add(res)
            row.addView(res, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT))
            panel.addView(row)
        }

        val scroll = ScrollView(activity).apply { addView(panel) }
        val dlg = AlertDialog.Builder(activity)
            .setTitle("一键安装 · 选下载源")
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setNeutralButton("重新测速", null)
            .setPositiveButton("开始自动安装", null)
            .create()

        fun bench() {
            checked[0] = -1; checked[1] = -1
            radios.forEach { it.isChecked = false }
            resViews.forEach {
                it.text = "测速中…"
                it.setTextColor(Color.parseColor("#F0C674"))
            }
            MirrorBench.run(all,
                onOne = { i, r ->
                    AppLog.i("SPEED", "${all[i].label}: ${MirrorBench.format(r)}")
                    main.post {
                        if (!alive()) return@post
                        results[i] = r
                        resViews[i].text = MirrorBench.format(r)
                        resViews[i].setTextColor(
                            Color.parseColor(if (r.ok) "#7BD88F" else "#E06C75"))
                    }
                },
                onDone = { list ->
                    main.post {
                        if (!alive()) return@post
                        // 每组里挑测速通过且吞吐最高的，用户仍可改
                        listOf(0 until cut, cut until all.size).forEachIndexed { g, range ->
                            val best = range.filter { list[it].ok }
                                .maxByOrNull { list[it].kbps ?: 0.0 }
                            if (best != null) select(best)
                        }
                        try {
                            if (checked[0] < 0 && checked[1] < 0) {
                                Toast.makeText(activity,
                                    "全部源不可用，检查网络或代理后点「重新测速」", Toast.LENGTH_LONG).show()
                            } else {
                                Toast.makeText(activity,
                                    "已为两组各选最快，确认后点「开始自动安装」", Toast.LENGTH_SHORT).show()
                            }
                        } catch (_: Throwable) { }
                    }
                })
        }

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (checked[0] < 0 || checked[1] < 0) {
                    Toast.makeText(activity, "两组各选一个源", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val bad = checked.firstOrNull { it < 0 || !results[it].ok }
                if (bad != null) {
                    Toast.makeText(activity,
                        "选中的源测速没通过，换一个或重新测速", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                DownloadPrefs.setBase(activity, MirrorKind.ROOTFS, all[checked[0]].base)
                DownloadPrefs.setBase(activity, MirrorKind.PROOT, all[checked[1]].base)
                committed = true
                dlg.dismiss()
                onGo()
            }
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { bench() }
        }
        dlg.setOnDismissListener {
            showing = false
            if (!committed) {
                try { onCancel() } catch (_: Throwable) { }
            }
        }
        try {
            dlg.show()
            bench()
        } catch (e: Throwable) {
            // Activity 刚好被销毁 / 窗口 token 失效时，不要把异常抛回主线程
            showing = false
            try { dlg.dismiss() } catch (_: Throwable) { }
            AppLog.e("BOOT", "选源弹窗显示失败：${e.message}")
        }
    }
}
