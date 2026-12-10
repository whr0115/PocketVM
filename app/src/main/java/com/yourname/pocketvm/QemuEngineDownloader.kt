package com.yourname.pocketvm

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * QEMU 引擎包下载。
 *
 * 用「为 Android / arm64 构建的全静态 QEMU」（tomxi1997/qemu-static，QEMU 9.2，
 * prefer_static，vnc/sdl/qcow2 全开）。选它是因为**静态链接、不依赖 Termux 的
 * libtalloc / libandroid-shmem / $PREFIX**，拷进 App 私有目录直接能 exec —— 这正是
 * 之前 proot 动态版踩过的坑。
 *
 * 包是 .tar.xz，App 侧只有 java.util.zip 解不了；下载后由 PRoot 容器里的
 * GNU tar + xz-utils 解包（见 assets/config/qemu-setup.sh），再把 ELF 拷回私有目录。
 *
 * ⚠️ 沙盒网关对 GitHub release 与国内镜像统一返回 403/404，我没能实测通断。
 *    App 内测速会如实显示「✗ 连不上 / 返回网页」，开代理的用户选官方直链即可。
 */
class QemuEngineDownloader(private val ctx: Context) {

    @Volatile var cancelled = false

    data class Source(
        val label: String,
        val region: String,
        val url: String,
        val fileName: String,
        val arch: String,        // 覆盖哪些 qemu-system-*
        val official: Boolean = false,
    )

    companion object {
        private const val GH = "https://github.com/tomxi1997/qemu-static/releases/download/"

        val SOURCES = listOf(
            Source("全架构静态包 qemu_All", "官方 · 84 MB · 一次装齐",
                GH + "v3/qemu_All-202502132142.tar.xz",
                "qemu_All-202502132142.tar.xz", "all", official = true),
            Source("x86_64 静态包 qemu_x64", "官方 · 30 MB · 只跑 Windows",
                GH + "v3/qemu_x64-202502131801.tar.xz",
                "qemu_x64-202502131801.tar.xz", "x86_64,i386", official = true),
            Source("ARM 静态包 qemu_Arm", "官方 · 37 MB · 只跑 arm64 Ubuntu",
                GH + "v3/qemu_Arm-202502140155.tar.xz",
                "qemu_Arm-202502140155.tar.xz", "aarch64", official = true),
            Source("v2 x86_64 静态包", "官方旧版 · 30 MB · 备用",
                GH + "v2/qemu_x64-202502120316.tar.xz",
                "qemu_x64-202502120316.tar.xz", "x86_64,i386"),
            // 第三方加速，自行判断可信度；不保证长期可用，失败会自动换下一个
            Source("全架构包 · ghfast 加速", "第三方代理 · 不保证可用",
                "https://ghfast.top/" + GH + "v3/qemu_All-202502132142.tar.xz",
                "qemu_All-202502132142.tar.xz", "all"),
            Source("x64 包 · ghfast 加速", "第三方代理 · 不保证可用",
                "https://ghfast.top/" + GH + "v3/qemu_x64-202502131801.tar.xz",
                "qemu_x64-202502131801.tar.xz", "x86_64,i386"),
        )

        private const val PREF = "pocketvm_qemu"
        private const val KEY_URL = "engine_url"
        private const val KEY_FILE = "engine_file"

        fun picked(ctx: Context): Source? {
            val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            val url = sp.getString(KEY_URL, null) ?: return null
            val name = sp.getString(KEY_FILE, null) ?: return null
            return SOURCES.firstOrNull { it.url == url && it.fileName == name }
        }

        fun setPicked(ctx: Context, s: Source) {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(KEY_URL, s.url)
                .putString(KEY_FILE, s.fileName)
                .apply()
        }

        fun ordered(ctx: Context): List<Source> {
            val p = picked(ctx) ?: return SOURCES
            return listOf(p) + SOURCES.filter { it.url != p.url }
        }
    }

    private val dir get() = File(StorageManager.resolve(ctx), "downloads").apply { mkdirs() }

    /** @return 下好的 .tar.xz 文件 */
    fun download(
        log: (String) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): File {
        var lastError = "未知错误"
        val list = ordered(ctx)
        for ((i, s) in list.withIndex()) {
            if (cancelled) throw InterruptedException("已取消")
            try {
                log("[QEMU] 源 ${i + 1}/${list.size}：${s.label}")
                val f = fetchOne(s, log, onProgress)
                QemuEngine.stamp(ctx).delete()      // 换了包就作废旧引擎标记
                log("[QEMU] 引擎包下载完成：${f.name}（${humanBytes(f.length())}）")
                AppLog.i("QEMU", "引擎包下载完成 ${f.name} ${f.length()} B")
                return f
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Throwable) {
                lastError = "${s.label}：${e.message}"
                log("[QEMU] 该源失败 → $lastError，换下一个")
            }
        }
        throw IOException("QEMU 引擎包全部源失败：$lastError")
    }

    private fun fetchOne(
        s: Source,
        log: (String) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): File {
        val final = File(dir, s.fileName)
        val part = File(dir, s.fileName + ".part")
        if (final.exists() && final.length() > 8 * 1024 * 1024) {
            log("[QEMU] 已有引擎包缓存，跳过下载")
            return final
        }

        val conn = (URL(s.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 40_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "PocketVM/0.2.0 qemu-engine")
            setRequestProperty("Accept-Encoding", "identity")
        }
        val existing = if (part.exists()) part.length() else 0L
        if (existing > 0) conn.setRequestProperty("Range", "bytes=$existing-")

        try {
            val code = conn.responseCode
            if (code != 200 && code != 206) throw IOException("HTTP $code")
            if ((conn.contentType ?: "").contains("text/html", true))
                throw IOException("返回网页（反爬 / 路径不存在）")

            val append = code == 206
            val remaining = conn.getHeaderFieldLong("Content-Length", -1L)
            val total = if (append) existing + remaining else remaining
            if (!append) part.delete()
            val from = if (append) existing else 0L

            InstallState.beginFile(s.fileName, if (total > 0) total else 0L, from)
            if (from > 0) log("[QEMU] ↺ 断点续传：从 ${humanBytes(from)} 继续")

            FileOutputStream(part, append).use { out ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(128 * 1024)
                    var done = from
                    var since = 0L
                    while (true) {
                        if (cancelled) throw InterruptedException("已取消")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        since += n
                        InstallState.fileProgress(done, total)
                        if (since >= 512 * 1024) { onProgress(done, total); since = 0 }
                    }
                    out.flush()
                }
            }

            val got = part.length()
            if (got < 8 * 1024 * 1024) {
                part.delete()
                throw IOException("文件过小（$got B），疑似错误页")
            }
            // .tar.xz 魔数 fd 37 7a 58 5a 00
            val magic = ByteArray(6)
            part.inputStream().use { it.read(magic) }
            if (!(magic[0] == 0xfd.toByte() && magic[1] == 0x37.toByte() &&
                  magic[2] == 0x7a.toByte() && magic[3] == 0x58.toByte() &&
                  magic[4] == 0x5a.toByte())) {
                part.delete()
                throw IOException("不是 .tar.xz（拿到网页或压缩包格式不对）")
            }
            final.delete()
            if (!part.renameTo(final)) {
                part.copyTo(final, overwrite = true)
                part.delete()
            }
            InstallState.clearFile()
            return final
        } finally {
            conn.disconnect()
        }
    }

    /** 测速：拉前 256 KiB 量延迟与吞吐，供「安装引擎」弹窗列出来 */
    fun bench(s: Source): String = try {
        val t0 = System.currentTimeMillis()
        val c = (URL(s.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000; readTimeout = 12_000
            setRequestProperty("Range", "bytes=0-262143")
            setRequestProperty("User-Agent", "PocketVM/0.2.0 bench")
        }
        val code = c.responseCode
        val n = if (code == 200 || code == 206) {
            c.inputStream.use { i ->
                val b = ByteArray(64 * 1024); var sum = 0
                while (sum < 256 * 1024) { val r = i.read(b); if (r < 0) break; sum += r }
                sum
            }
        } else 0
        c.disconnect()
        val ms = System.currentTimeMillis() - t0
        if (n > 0 && !s.url.contains("ghfast")) "✓ ${ms}ms · %.2f MB/s".format(n / 1048576.0 / maxOf(1, ms) * 1000)
        else if (n > 0) "✓ ${ms}ms · ${n / 1024} KiB"
        else "✗ HTTP $code"
    } catch (e: Throwable) { "✗ ${e.message?.take(24)}" }
}
