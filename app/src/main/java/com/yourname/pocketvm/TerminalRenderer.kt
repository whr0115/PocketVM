package com.yourname.pocketvm

import android.content.Context
import android.util.Base64
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * 真·终端渲染：本地 assets 里的 xterm.js，完全离线。
 * 原始字节直接喂给 JS 的 TextDecoder(stream)，ANSI 颜色 / 光标 / vim 全屏都正常。
 *
 * 同时保留 AnsiFilter 作为「文本模式」降级：WebView 万一加载失败，
 * 切过去至少能看到干净的纯文本，不会是一屏方块。
 */
@Suppress("SetJavaScriptEnabled", "DEPRECATION")
class TerminalRenderer(
    private val ctx: Context,
    private val onInput: (String) -> Unit,
    private val onResize: (rows: Int, cols: Int) -> Unit,
) {
    val view: WebView
    var ready = false
        private set

    private val pending = ArrayDeque<ByteArray>()
    private var onReadyCb: (() -> Unit)? = null
    private var onErrorCb: ((String) -> Unit)? = null

    init {
        view = WebView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(0xFF000000.toInt())
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                allowContentAccess = false
                setAllowFileAccessFromFileURLs(true)
                setAllowUniversalAccessFromFileURLs(true)
                loadWithOverviewMode = false
                useWideViewPort = false
                builtInZoomControls = false
                defaultTextEncodingName = "utf-8"
            }
            isFocusable = true
            isFocusableInTouchMode = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(v: WebView?, url: String?) {
                    // onReady 由页面自己在 setTimeout 里回调，这里只做兜底
                }
            }
            addJavascriptInterface(Bridge(), "Android")
            loadUrl("file:///android_asset/term/index.html")
        }
    }

    fun setCallbacks(onReady: () -> Unit, onError: (String) -> Unit) {
        onReadyCb = onReady
        onErrorCb = onError
    }

    /** 原始 PTY 字节，未就绪时先缓存，避免丢首屏输出 */
    fun feed(bytes: ByteArray) {
        if (!ready) {
            synchronized(pending) {
                pending.addLast(bytes.copyOf())
                if (pending.size > 512) pending.removeFirst()
            }
            return
        }
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        view.post {
            view.evaluateJavascript("PVM.feed('$b64')", null)
        }
    }

    fun focus() = view.post {
        view.requestFocus()
        view.evaluateJavascript("PVM.focus()", null)
    }

    fun fit() = view.post { view.evaluateJavascript("PVM.fit()", null) }

    fun clear() = view.post { view.evaluateJavascript("PVM.clear()", null) }

    private fun flush() {
        synchronized(pending) {
            while (pending.isNotEmpty()) {
                val b = pending.removeFirst()
                val b64 = Base64.encodeToString(b, Base64.NO_WRAP)
                view.evaluateJavascript("PVM.feed('$b64')", null)
            }
        }
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onReady() {
            ready = true
            view.post {
                flush()
                view.evaluateJavascript("PVM.fit()", null)
                onReadyCb?.invoke()
            }
        }

        @JavascriptInterface
        fun onData(b64: String) {
            try {
                val bytes = Base64.decode(b64, Base64.NO_WRAP)
                onInput(String(bytes, Charsets.UTF_8))
            } catch (_: Exception) { }
        }

        @JavascriptInterface
        fun onResize(cols: Int, rows: Int) {
            if (cols in 2..300 && rows in 2..200) onResize(rows, cols)
        }

        @JavascriptInterface
        fun onError(msg: String) {
            onErrorCb?.invoke(msg)
        }
    }

}

/**
 * 纯文本降级：把 ANSI/CSI/OSC 与控制字符清掉，处理 \r 覆盖当前行
 * （apt 的进度条就是靠 \r 刷新的，不处理会刷一屏）。
 */
class AnsiFilter {
    private val text = StringBuilder()
    private var lineStart = 0
    private var state = 0   // 0 普通 / 1 ESC / 2 CSI / 3 OSC / 4 OSC_ESC

    fun feed(input: String): String {
        for (ch in input) {
            when (state) {
                0 -> when {
                    ch == '\u001B' -> state = 1
                    ch == '\r' -> { text.setLength(lineStart) }   // 回到行首，覆盖
                    ch == '\n' -> { text.append('\n'); lineStart = text.length }
                    ch == '\b' -> { if (text.length > lineStart) text.setLength(text.length - 1) }
                    ch == '\u0007' || ch.code < 32 && ch != '\t' -> { /* 丢掉 */ }
                    else -> text.append(ch)
                }
                1 -> state = when (ch) {
                    '[' -> 2
                    ']' -> 3
                    else -> 0     // ESC 后跟单字符（如 ESC 7/8），丢掉
                }
                2 -> {  // CSI：参数字节 0x30-0x3F，中间字节 0x20-0x2F，最终 0x40-0x7E
                    if (ch.code in 0x40..0x7E) state = 0
                }
                3 -> state = when (ch) {
                    '\u0007' -> 0                // BEL 结束 OSC
                    '\u001B' -> 4                // ESC \ 结束
                    else -> 3
                }
                4 -> state = 0                   // 吃掉 '\'
            }
        }
        // 控制住内存，别让 apt/vim 把 TextView 撑爆
        if (text.length > 120_000) {
            val keep = text.substring(text.length - 60_000)
            text.clear(); text.append(keep)
            lineStart = text.length
        }
        return text.toString()
    }

    fun clear() { text.clear(); lineStart = 0; state = 0 }
    fun snapshot() = text.toString()
}
