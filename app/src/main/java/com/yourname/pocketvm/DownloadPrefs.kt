package com.yourname.pocketvm

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class MirrorKind { ROOTFS, PROOT }

/**
 * 一个可下载源。base + probePath 必须能取到文件（下载器也是这样拼 URL 的），
 * 所以只列真正能用于下载的直链，不列只用来「看着好看」的地址。
 */
data class MirrorItem(
    val id: String,
    val label: String,
    val region: String,
    val base: String,
    val probePath: String,
    val official: Boolean = false,
    /** ISO / img 不是 gzip，测速时不校验 1f8b 魔数 */
    val gzip: Boolean = true,
)

object MirrorCatalog {
    fun list(kind: MirrorKind): List<MirrorItem> = when (kind) {
        MirrorKind.ROOTFS -> listOf(
            // 2026-12-09 实测：完整 27,660,560 字节、SHA-256 与官方一致、SHA256SUMS 可读
            MirrorItem("tencent", "腾讯云镜像", "国内 · CDN（推荐）",
                "https://mirrors.cloud.tencent.com/ubuntu-cdimage/ubuntu-base/releases/22.04/release/",
                RootfsSource.FILE),
            MirrorItem("sjtu", "上海交大 SJTU", "国内 · 教育网",
                "https://mirror.sjtu.edu.cn/ubuntu-cdimage/ubuntu-base/releases/22.04/release/",
                RootfsSource.FILE),
            // 这两个的 ubuntu-base 路径实测常返 403，留着让测速弹窗如实显示「不可用」
            MirrorItem("tuna", "清华 TUNA", "国内 · 教育网（常见 403）",
                "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntu-base/releases/22.04/release/",
                RootfsSource.FILE),
            MirrorItem("ustc", "中科大 USTC", "国内 · 教育网（常见 403）",
                "https://mirrors.ustc.edu.cn/ubuntu-cdimage/ubuntu-base/releases/22.04/release/",
                RootfsSource.FILE),
            MirrorItem("official", "Ubuntu 官方主站", "官方 · 建议开代理",
                "https://cdimage.ubuntu.com/ubuntu-base/releases/22.04/release/",
                RootfsSource.FILE, official = true),
        )
        MirrorKind.PROOT -> listOf(
            // 用户自己的公开仓库 + jsDelivr 代理：换域名后国内不少运营商能通
            MirrorItem("jsd-self", "jsDelivr · 自建源（新）", "国内 · 推荐先试",
                "https://cdn.jsdelivr.net/gh/whr0115/pocketvm-vnc-viewer@main/assets/",
                ProotSource.FILE),
            MirrorItem("jsd-fastly", "jsDelivr Fastly（新）", "国内 · 备用 CDN 节点",
                "https://fastly.jsdelivr.net/gh/whr0115/pocketvm-vnc-viewer@main/assets/",
                ProotSource.FILE),
            MirrorItem("jsd-gcore", "jsDelivr Gcore（新）", "国内 · 备用 CDN 节点",
                "https://gcore.jsdelivr.net/gh/whr0115/pocketvm-vnc-viewer@main/assets/",
                ProotSource.FILE),
            MirrorItem("raw-self", "GitHub raw · 自建源（新）", "官方 · 建议开代理",
                "https://raw.githubusercontent.com/whr0115/pocketvm-vnc-viewer/main/assets/",
                ProotSource.FILE, official = true),
            MirrorItem("jsdelivr", "jsDelivr CDN", "原上游 · CDN",
                "https://cdn.jsdelivr.net/gh/green-green-avk/build-proot-android@master/packages/",
                ProotSource.FILE),
            MirrorItem("raw", "raw.githubusercontent", "原上游 · GitHub 直链",
                "https://raw.githubusercontent.com/green-green-avk/build-proot-android/master/packages/",
                ProotSource.FILE),
            MirrorItem("github", "GitHub 仓库主站", "官方 · 建议开代理",
                "https://github.com/green-green-avk/build-proot-android/raw/master/packages/",
                ProotSource.FILE, official = true),
        )
    }

    fun labelOf(kind: MirrorKind) = if (kind == MirrorKind.ROOTFS) "系统 rootfs" else "proot 引擎"
}

/** 用户选过的源持久化；不选时退回内置顺序 */
object DownloadPrefs {
    private const val PREF = "pocketvm_network"
    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    private fun key(kind: MirrorKind) = "base_" + kind.name

    fun setBase(ctx: Context, kind: MirrorKind, base: String) =
        sp(ctx).edit().putString(key(kind), base).apply()

    fun getBase(ctx: Context, kind: MirrorKind): String? = sp(ctx).getString(key(kind), null)

    fun clear(ctx: Context, kind: MirrorKind) = sp(ctx).edit().remove(key(kind)).apply()

    /** 选中的排第一，其余仍作为 fallback 保留 */
    fun orderedBases(ctx: Context, kind: MirrorKind): List<String> {
        val all = MirrorCatalog.list(kind).map { it.base }
        val picked = getBase(ctx, kind) ?: return all
        return listOf(picked) + all.filter { it != picked }
    }

    fun currentLabel(ctx: Context, kind: MirrorKind): String {
        val b = getBase(ctx, kind) ?: return "自动（按速度）"
        return MirrorCatalog.list(kind).firstOrNull { it.base == b }?.label ?: "自定义源"
    }
}

data class BenchResult(
    val item: MirrorItem,
    val latencyMs: Long? = null,
    val kbps: Double? = null,   // KB/s
    val ok: Boolean = false,
    val error: String? = null,
)

/**
 * 真测：先发一个 Range: 0-0 量握手+首字节延迟，再拉前 256 KiB 量吞吐。
 * 并发跑，谁先出结果谁先刷新，不等最慢的那个。
 * 注意服务端可能忽略 Range 直接吐整个文件 —— 读到 256 KiB 就断开，不真下 26 MiB。
 */
object MirrorBench {
    private const val PROBE_BYTES = 256 * 1024

    fun run(
        items: List<MirrorItem>,
        onOne: (Int, BenchResult) -> Unit,
        onDone: (List<BenchResult>) -> Unit,
    ) {
        val results = MutableList(items.size) { BenchResult(items[it]) }
        val pool = Executors.newFixedThreadPool(minOf(4, items.size.coerceAtLeast(1)))
        items.forEachIndexed { i, item ->
            pool.execute {
                // 整个任务体包 try/catch(Throwable)：线程池里任何未捕获异常
                // 都会走默认 UncaughtExceptionHandler → 直接杀进程。
                try {
                    val r = try { measure(item) } catch (e: Throwable) {
                        BenchResult(item, error = e.message ?: "测速异常", ok = false)
                    }
                    synchronized(results) { results[i] = r }
                    try { onOne(i, r) } catch (_: Throwable) { }
                } catch (_: Throwable) { }
            }
        }
        pool.shutdown()
        Thread {
            try { pool.awaitTermination(40, TimeUnit.SECONDS) } catch (_: Throwable) { }
            try { onDone(results.toList()) } catch (_: Throwable) { }
        }.apply { name = "pocketvm-bench-wait"; isDaemon = true; start() }
    }

    private fun measure(item: MirrorItem): BenchResult {
        val url = URL(item.base + item.probePath)

        // ① 延迟（含 DNS + TLS 握手 + 首字节）
        var latency: Long
        try {
            val c = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 6_000
                instanceFollowRedirects = true
                setRequestProperty("Range", "bytes=0-0")
                setRequestProperty("User-Agent", "PocketVM/0.2 mirror-bench")
                setRequestProperty("Accept-Encoding", "identity")
            }
            val t0 = System.nanoTime()
            val code = c.responseCode
            latency = (System.nanoTime() - t0) / 1_000_000
            if (code != 200 && code != 206) {
                c.disconnect()
                return BenchResult(item, latencyMs = latency, error = "HTTP $code")
            }
            // 不少镜像站对脚本请求回一个 200 的 HTML 反爬页，不能算「可用」
            if ((c.contentType ?: "").contains("text/html", true)) {
                c.disconnect()
                return BenchResult(item, latencyMs = latency, error = "返回网页（反爬/路径不存在）")
            }
            try { c.inputStream.close() } catch (_: Exception) { }
            c.disconnect()
        } catch (e: Throwable) {
            return BenchResult(item, error = "连不上：${shortErr(e)}")
        }

        // ② 吞吐
        return try {
            val c = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("Range", "bytes=0-${PROBE_BYTES - 1}")
                setRequestProperty("User-Agent", "PocketVM/0.2 mirror-bench")
                setRequestProperty("Accept-Encoding", "identity")
            }
            val code = c.responseCode
            if (code != 200 && code != 206) {
                c.disconnect()
                return BenchResult(item, latencyMs = latency, error = "HTTP $code")
            }
            if ((c.contentType ?: "").contains("text/html", true)) {
                c.disconnect()
                return BenchResult(item, latencyMs = latency, error = "返回网页（反爬）")
            }
            val buf = ByteArray(8192)
            var read = 0
            var head = ByteArray(0)
            val t0 = System.nanoTime()
            c.inputStream.use { input ->
                while (read < PROBE_BYTES) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (head.isEmpty() && n >= 2) head = buf.copyOf(2)
                    read += n
                }
            }
            val sec = (System.nanoTime() - t0) / 1_000_000_000.0
            c.disconnect()
            // .tar.gz 头两字节必须是 1f 8b；ISO / img 不做这个检查
            if (item.gzip && head.size >= 2 &&
                !(head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte())) {
                return BenchResult(item, latencyMs = latency, error = "不是 tar.gz（拿到网页）")
            }
            val kbps = if (sec > 0.001) read / 1024.0 / sec else 0.0
            if (read <= 0) BenchResult(item, latencyMs = latency, error = "无数据")
            else BenchResult(item, latencyMs = latency, kbps = kbps, ok = true)
        } catch (e: Throwable) {
            BenchResult(item, latencyMs = latency, error = "测速失败：${shortErr(e)}")
        }
    }

    private fun shortErr(e: Throwable): String {
        val m = e.message ?: e.javaClass.simpleName
        return if (m.length > 42) m.take(42) + "…" else m
    }

    fun format(r: BenchResult): String = when {
        !r.ok -> "✗ ${r.error ?: "不可用"}"
        else -> {
            val mb = (r.kbps ?: 0.0) / 1024.0
            "✓ ${r.latencyMs ?: "?"} ms · ${"%.2f".format(mb)} MB/s"
        }
    }
}
