package com.yourname.pocketvm

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 多功能键盘（对应 ZeroCoreManage 引擎里的 keybord/ExtraKeysView）。
 *
 * 手机软键盘没有 ESC / TAB / Ctrl / Alt / 方向键，vim、htop、readline 基本没法用。
 * 这里做成终端底部一条横向滚动的键条：
 *   - CTRL / ALT 是「粘滞键」，点一下高亮，下一次按键自动组合，用完自动复位
 *   - 方向键 / HOME / END / PGUP / PGDN / F1-F6 发标准 ANSI 序列
 *   - 其余符号键直接发字符
 *
 * 不引第三方库，只往宿主 LinearLayout 里塞 TextView。
 */
class ExtraKeyBar(
    private val activity: Activity,
    private val host: LinearLayout,
    private val send: (String) -> Unit,
) {
    private var ctrlSticky = false
    private var altSticky = false
    private var ctrlView: TextView? = null
    private var altView: TextView? = null

    private data class Key(val label: String, val insert: String)

    private val keys = listOf(
        Key("ESC", "\u001B"),
        Key("TAB", "\t"),
        Key("←", "\u001B[D"), Key("↑", "\u001B[A"),
        Key("↓", "\u001B[B"), Key("→", "\u001B[C"),
        Key("HOME", "\u001B[H"), Key("END", "\u001B[F"),
        Key("PGUP", "\u001B[5~"), Key("PGDN", "\u001B[6~"),
        Key("⏎", "\r"),
        Key("/", "/"), Key("-", "-"), Key("|", "|"), Key("~", "~"),
        Key("`", "`"), Key(":", ":"), Key(";", ";"), Key("$", "$"),
        Key("#", "#"), Key("&", "&"), Key("(", "("), Key(")", ")"),
        Key("{", "{"), Key("}", "}"), Key("'", "'"), Key("\"", "\""),
        Key("\\", "\\"),
        Key("F1", "\u001BOP"), Key("F2", "\u001BOQ"), Key("F3", "\u001BOR"),
        Key("F4", "\u001BOS"), Key("F5", "\u001B[15~"), Key("F6", "\u001B[17~"),
    )

    fun build() {
        host.removeAllViews()
        ctrlView = addKey("CTRL", sticky = true) { toggleCtrl() }
        altView = addKey("ALT", sticky = true) { toggleAlt() }
        keys.forEach { k -> addKey(k.label) { emit(k.insert) } }
        paintSticky()
    }

    private fun addKey(label: String, sticky: Boolean = false, onClick: () -> Unit): TextView {
        val tv = TextView(activity).apply {
            text = label
            textSize = 12f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            minWidth = if (sticky) 62 else 46
            setPadding(12, 9, 12, 9)
            background = activity.getDrawable(
                if (sticky) R.drawable.bg_chip else R.drawable.bg_input)
            setTextColor(Color.parseColor("#C8E6C9"))
            setOnClickListener { onClick() }
        }
        host.addView(tv, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(3, 0, 3, 0) })
        return tv
    }

    private fun toggleCtrl() {
        ctrlSticky = !ctrlSticky
        if (ctrlSticky) altSticky = false
        paintSticky()
    }

    private fun toggleAlt() {
        altSticky = !altSticky
        if (altSticky) ctrlSticky = false
        paintSticky()
    }

    private fun paintSticky() {
        val on = Color.parseColor("#7BD8C0")
        val off = Color.parseColor("#C8E6C9")
        ctrlView?.setTextColor(if (ctrlSticky) on else off)
        altView?.setTextColor(if (altSticky) on else off)
        ctrlView?.text = if (ctrlSticky) "CTRL●" else "CTRL"
        altView?.text = if (altSticky) "ALT●" else "ALT"
    }

    /** 组合一个字符：Ctrl 优先（控制码），Alt 走 ESC 前缀；粘滞用完即清 */
    fun emit(insert: String) {
        val out: String = when {
            ctrlSticky && insert.length == 1 -> ctrlChar(insert[0])
            altSticky -> "\u001B" + insert
            else -> insert
        }
        ctrlSticky = false
        altSticky = false
        paintSticky()
        send(out)
    }

    private fun ctrlChar(c: Char): String {
        val code = when (c.uppercaseChar()) {
            in 'A'..'Z' -> c.uppercaseChar() - 'A' + 1
            '[' -> 27; '\\' -> 28; ']' -> 29; '^' -> 30; '_' -> 31
            ' ' -> 0
            else -> return c.toString()
        }
        return code.toChar().toString()
    }

    /** 供侧栏显示/隐藏时复位 */
    fun reset() {
        ctrlSticky = false; altSticky = false; paintSticky()
    }
}
