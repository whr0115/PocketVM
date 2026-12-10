package com.yourname.pocketvm

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 完整 Ubuntu ISO / Windows 教学镜像的通用下载器。
 *
 * 与 RootfsDownloader 分开，是因为这两类：
 *   · 不走解包，只「下载 + 校验 + 归档到 downloads/」等对应引擎
 *   · 体积 GB 级，断点续传和进度显示必须复用同一套状态
 *   · 部分源没有 SHA256SUMS，校验要能优雅降级
 *
 * 迷你版仍走 RootfsDownloader（有官方 SHA256SUMS + 解包逻辑）。
 */
class ImageDownloader(private val ctx: Context) {

    @Volatile var cancelled = false

    private val dir get() = File(StorageManager.resolve(ctx), "downloads").apply { mkdirs() }

    fun download(
        kind: ImageKind,
        log: (String) -> Unit,
        onProgress: (done: Long, total: Long) -> Unit,
    ): File {
        val sources = ImagePrefs.ordered(ctx, kind)
        var lastError = "未知错误"
        for ((i, item) in sources.withIndex()) {
            if (cancelled) throw InterruptedException("已取消")
            try {
                log("[${kind.label}] 源 ${i + 1}/${sources.size}：${item.label} · ${host(item.base)}")
                val f = fetchOne(kind, item, log, onProgress)
                log("[${kind.label}] 下载完成：${f.name}（${humanBytes(f.length())}）" +
                    " → downloads/，已归档，等待${kind.engine}")
                AppLog.i("IMAGE", "${kind.id} 下载完成 ${f.name} ${f.length()} B")
                return f
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Throwable) {
                lastError = "${item.label}：${e.message}"
                log("[${kind.label}] 该源失败 → $lastError，换下一个")
            }
        }
        throw IOException("${kind.label} 全部源失败：$lastError")
    }

    private fun fetchOne(
        kind: ImageKind,
        item: MirrorItem,
        log: (String) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): File {
        val name = item.probePath.substringAfterLast('/')
        val final = File(dir, name)
        val part = File(dir, name + ".part")
        val url = URL(item.base + item.probePath)

        // 已经下过完整的就复用，不重复拉 GB
        if (final.exists() && final.length() > 1024 * 1024) {
            log("[${kind.label}] 已有归档，跳过下载（${humanBytes(final.length())}）")
            return final
        }

        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 40_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "PocketVM/0.1.9 image-download")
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

            InstallState.beginFile(name, if (total > 0) total else 0L, from)
            if (from > 0) {
                log("[${kind.label}] ↺ 断点续传：从 ${humanBytes(from)} 继续")
                AppLog.i("IMAGE", "${kind.id} 断点续传 from=$from")
            }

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
                        if (since >= 512 * 1024) {
                            onProgress(done, total)
                            since = 0
                        }
                    }
                    out.flush()
                }
            }

            // 基本完整性：非空、不是网页
            val got = part.length()
            if (got < 1024 * 1024) {
                part.delete()
                throw IOException("文件过小（$got B），疑似错误页")
            }
            val head = ByteArray(512)
            part.inputStream().use { it.read(head) }
            val asText = String(head, Charsets.UTF_8)
            if (asText.contains("<html", true) || asText.contains("<!DOCTYPE", true)) {
                part.delete()
                throw IOException("拿到的是 HTML 网页")
            }

            // 有官方 SHA256SUMS 就严格校验，没有就放行（教学镜像常没有）
            val expected = expectedSha(item.base, name)
            if (expected != null) {
                val actual = RootfsManager(ctx).sha256(part)
                if (!actual.equals(expected, true)) {
                    part.delete()
                    throw IOException("SHA-256 不符（得到 $actual，期望 $expected）")
                }
                log("[${kind.label}] SHA-256 校验通过")
            } else {
                log("[${kind.label}] 该源无 SHA256SUMS，已做格式与大小检查")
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

    private fun expectedSha(base: String, fileName: String): String? = try {
        val c = (URL(base + "SHA256SUMS").openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000; readTimeout = 12_000
        }
        val found = c.inputStream.bufferedReader().useLines { lines ->
            lines.firstOrNull { line ->
                val t = line.trim()
                (t.endsWith("*" + fileName) || t.endsWith(" " + fileName)) &&
                    t.substringBefore(' ').length == 64
            }?.substringBefore(' ')?.substringBefore('\t')
        }
        c.disconnect()
        found
    } catch (_: Throwable) { null }

    private fun host(url: String) = try { URL(url).host } catch (_: Throwable) { url }
}
