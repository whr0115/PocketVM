package com.yourname.pocketvm

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * 选完下载源、通知栏开始走进度之后，应用内同步弹一个窗口：
 *   · 安装 几/TOTAL_STEPS、当前到哪一步
 *   · 正在下的文件名、总大小、已下多少、百分比、速度
 *   · 断点续传提示；非下载阶段（解包）显示实时明细并转圈，不再像死住
 *   · 全步骤清单 + 最近日志
 *
 * Activity 重建 / 退后台再回来也能重新打开，因为数据都在 InstallState 里。
 */
object InstallProgressDialog {

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var showing = false

    fun show(activity: Activity) {
        if (showing) return
        if (activity.isFinishing) return
        if (android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed) return
        showing = true

        val pad = (18 * activity.resources.displayMetrics.density).toInt()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }

        val title = TextView(activity).apply {
            textSize = 18f
            setTextColor(Color.parseColor("#EAF2FA"))
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(title)

        val stepLine = TextView(activity).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#7BD8C0"))
            setPadding(0, 8, 0, 4)
        }
        root.addView(stepLine)

        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = false
        }
        root.addView(bar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            (8 * activity.resources.displayMetrics.density).toInt()))

        val fileLine = TextView(activity).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#EAF2FA"))
            setPadding(0, 10, 0, 2)
            maxLines = 2
        }
        root.addView(fileLine)

        val sizeLine = TextView(activity).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#8FA3B8"))
        }
        root.addView(sizeLine)

        val resumeLine = TextView(activity).apply {
            textSize = 11f
            setTextColor(Color.parseColor("#F0C674"))
            setPadding(0, 4, 0, 8)
        }
        root.addView(resumeLine)

        root.addView(TextView(activity).apply {
            text = "安装步骤"
            textSize = 11f
            setTextColor(Color.parseColor("#6E8296"))
            setPadding(0, 6, 0, 4)
        })

        val steps = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val stepViews = InstallState.STEP_NAMES.map { name ->
            TextView(activity).apply {
                text = "  · $name"
                textSize = 12f
                setTextColor(Color.parseColor("#728699"))
                setPadding(0, 3, 0, 3)
                steps.addView(this)
            }
        }
        root.addView(steps)

        val logBox = TextView(activity).apply {
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#6E8296"))
            setPadding(0, 10, 0, 0)
            maxLines = 7
        }
        root.addView(logBox)

        val scroll = ScrollView(activity).apply { addView(root) }

        val dlg = AlertDialog.Builder(activity)
            .setTitle("PocketVM · 一键安装")
            .setView(scroll)
            .setCancelable(false)
            .setPositiveButton("后台运行", null)
            .setNeutralButton("查看日志", null)
            .create()

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                dlg.dismiss()   // 只关弹窗，前台服务继续装
            }
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                openLog(activity)
            }
        }
        // ticker 自己会在 showing=false 后停下，不需要在这里持有前向引用
        dlg.setOnDismissListener { showing = false }

        fun render() {
            val s = InstallState
            title.text = when {
                s.failed -> "✗ 安装未完成"
                s.finished -> "✓ 全部装好了"
                s.running -> "正在安装…"
                else -> "准备中…"
            }
            // ★ v0.2.2：之前把上限写死成 6，第 7 步（QEMU 引擎）永远显示 6/7
            stepLine.text = if (s.finished && !s.failed)
                "%d / %d · 完成".format(InstallState.TOTAL_STEPS, InstallState.TOTAL_STEPS)
                else "%d / %d · %s".format(
                    s.step.coerceIn(0, InstallState.TOTAL_STEPS),
                    InstallState.TOTAL_STEPS, s.stepText)

            val p = s.percent()
            // 解包 / 解引擎包没有字节进度，但也要转圈 + 显示明细，不能像死住一样
            val busy = s.running && (s.fileName.isNotEmpty() || s.detail.isNotEmpty())
            bar.isIndeterminate = p < 0 && busy
            if (p >= 0) { bar.isIndeterminate = false; bar.progress = p }

            if (s.fileName.isNotEmpty()) {
                fileLine.text = s.fileName
                val pct = if (s.totalBytes > 0) " · ${"%.1f".format(s.doneBytes * 100.0 / s.totalBytes)}%" else ""
                val speed = if (s.speedKBps > 0) " · ${"%.2f".format(s.speedKBps / 1024.0)} MB/s" else ""
                sizeLine.text = "总计 ${humanBytes(s.totalBytes)} · 已下 ${humanBytes(s.doneBytes)}$pct$speed"
                resumeLine.text = if (s.resumeFrom > 0)
                    "↺ 断点续传：从 ${humanBytes(s.resumeFrom)} 继续（上次没下完）" else ""
            } else {
                fileLine.text = s.phase
                sizeLine.text = when {
                    s.failed -> s.errorMsg
                    s.detail.isNotEmpty() -> s.detail
                    else -> "非下载阶段，稍候…"
                }
                resumeLine.text = ""
            }

            stepViews.forEachIndexed { i, tv ->
                val n = i + 1
                tv.text = when {
                    s.finished && !s.failed -> "  ✓ ${InstallState.STEP_NAMES[i]}"
                    n < s.step -> "  ✓ ${InstallState.STEP_NAMES[i]}"
                    n == s.step && s.running -> "  ▶ ${InstallState.STEP_NAMES[i]}"
                    else -> "  · ${InstallState.STEP_NAMES[i]}"
                }
                tv.setTextColor(Color.parseColor(
                    if (n < s.step || (s.finished && !s.failed)) "#7BD88F"
                    else if (n == s.step && s.running) "#7BD8C0"
                    else "#728699"))
            }

            logBox.text = AppLog.tail(7)
            if (s.finished || s.failed) {
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).text = "关闭"
            }
        }

        // 局部函数必须先声明，ticker 放在 render() 之后
        val ticker = object : Runnable {
            override fun run() {
                if (!showing) return
                try { render() } catch (e: Throwable) {
                    AppLog.e("UI", "进度刷新异常：${e.message}")
                }
                main.postDelayed(this, 400)
            }
        }

        try {
            dlg.show()
            render()
            main.postDelayed(ticker, 400)
        } catch (e: Throwable) {
            showing = false
            try { dlg.dismiss() } catch (_: Throwable) { }
            AppLog.e("UI", "进度弹窗显示失败：${e.message}")
        }
    }

    private fun openLog(activity: Activity) {
        val f = AppLog.primary()
        if (f == null || !f.exists()) {
            Toast.makeText(activity, "日志文件还没生成", Toast.LENGTH_SHORT).show()
            return
        }
        // 直接切到应用内文件管理的 logs/，避免 Android 7+ 的 file:// 暴露限制
        val ma = activity as? MainActivity
        if (ma != null) ma.showLogs()
        else Toast.makeText(activity, "日志：${f.absolutePath}", Toast.LENGTH_LONG).show()
    }
}
