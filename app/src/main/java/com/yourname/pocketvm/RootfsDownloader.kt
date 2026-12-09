package com.yourname.pocketvm

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 首启下载器：纯 java.net，不引第三方库。
 *
 * - 多镜像 fallback（SJTU → TUNA → 官方），任一可用即可
 * - HTTP Range 断点续传，中断后重进 App 接着下
 * - 校验值优先从镜像站 SHA256SUMS 动态读取，拿不到用 RootfsSource.KNOWN_SHA256
 * - 下载完 SHA-256 校验通过才落盘为正式文件；失败自动换镜像重试
 */
class RootfsDownloader(private val ctx: Context) {

    @Volatile var cancelled = false

    // 放公共目录：卸载/换签名重装后不用重下 26 MiB
    private val dir: File = File(StorageManager.resolve(ctx), "downloads").apply { mkdirs() }
    private val part get() = File(dir, RootfsSource.FILE + ".part")
    private val final get() = File(dir, RootfsSource.FILE)

    sealed interface Status {
        data class Progress(val done: Long, val total: Long) : Status
        data class Message(val text: String) : Status
        data object Done : Status
        data class Failed(val reason: String) : Status
    }

    /**
     * @param force 为 true 时丢弃已有缓存重新下载（「重装环境」用）
     * @return 校验通过的 tar.gz 文件
     */
    fun download(force: Boolean = false, emit: (Status) -> Unit): File {
        val mgr = RootfsManager(ctx)

        if (!force && final.exists() && mgr.sha256(final).equals(expectedSha(null), true)) {
            emit(Status.Message("已有 rootfs 缓存，校验通过，跳过下载"))
            emit(Status.Done)
            return final
        }
        if (force) {
            final.delete()
            part.delete()
        }

        var lastError: String = "未知错误"
        // 用户在「镜像测速」弹窗里选的源排第一，其余仍作为 fallback 保留
        val mirrors = DownloadPrefs.orderedBases(ctx, MirrorKind.ROOTFS)
        for ((i, base) in mirrors.withIndex()) {
            if (cancelled) throw InterruptedException("已取消")
            try {
                emit(Status.Message("镜像 ${i + 1}/${mirrors.size}：${hostOf(base)}"))
                val expected = expectedSha(base)
                val file = fetchOne(base, expected, emit)
                val mib = "%.1f".format(file.length() / 1048576.0)
                emit(Status.Message("校验通过 · $mib MiB"))
                emit(Status.Done)
                return file
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Exception) {
                lastError = "${hostOf(base)}：${e.message}"
                emit(Status.Message("该镜像失败 → $lastError，换下一个"))
            }
        }
        throw IOException("全部镜像均失败：$lastError")
    }

    private fun fetchOne(base: String, expected: String, emit: (Status) -> Unit): File {
        val url = URL(base + RootfsSource.FILE)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "PocketVM/0.1 (rootfs bootstrap)")
            setRequestProperty("Accept-Encoding", "identity")
        }

        // 断点续传：已有 .part 就从尾部继续；服务器不支持 Range 会回 200，此时从头覆盖
        val existing = if (part.exists()) part.length() else 0L
        if (existing > 0) conn.setRequestProperty("Range", "bytes=$existing-")

        try {
            val code = conn.responseCode
            if (code != 200 && code != 206) throw IOException("HTTP $code")
            val append = code == 206
            val remaining = conn.getHeaderFieldLong("Content-Length", -1L)
            val total = if (append) existing + remaining else remaining

            if (!append) part.delete()   // 服务器忽略 Range，重新写
            if (part.exists() && append && existing == 0L) part.delete()

            FileOutputStream(part, append).use { out ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    var done = if (append) existing else 0L
                    var sinceEmit = 0L
                    while (true) {
                        if (cancelled) throw InterruptedException("已取消")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        sinceEmit += n
                        if (sinceEmit >= 512 * 1024 || done == total) {
                            emit(Status.Progress(done, if (total > 0) total else RootfsSource.KNOWN_SIZE))
                            sinceEmit = 0
                        }
                    }
                    out.flush()
                }
            }

            val actual = RootfsManager(ctx).sha256(part)
            if (!actual.equals(expected, true)) {
                part.delete()   // 校验不过不留残片，换镜像重下
                throw IOException("SHA-256 不符（得到 $actual，期望 $expected）")
            }

            final.delete()
            if (!part.renameTo(final)) {
                part.copyTo(final, overwrite = true)
                part.delete()
            }
            return final
        } finally {
            conn.disconnect()
        }
    }

    /** 先读镜像站的 SHA256SUMS；网络失败时用内置值 */
    private fun expectedSha(base: String?): String {
        if (base != null) {
            try {
                val conn = (URL(base + "SHA256SUMS").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 12_000
                }
                conn.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val t = line.trim()
                        if (t.endsWith("*" + RootfsSource.FILE) || t.endsWith(" " + RootfsSource.FILE)) {
                            val h = t.substringBefore(' ').substringBefore('\t')
                            if (h.length == 64 && h.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return h
                        }
                    }
                }
            } catch (_: Exception) { /* 读不到就用兜底 */ }
        }
        return RootfsSource.KNOWN_SHA256
    }

    private fun hostOf(url: String) = try { URL(url).host } catch (_: Exception) { url }
}
