package com.yourname.pocketvm

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * proot 的获取与安装（手机端全自动，不用电脑 / adb / root）。
 *
 * 关键：这个预编译包不是单文件，proot 运行时需要同包的 loader。
 * 只把 proot 抠出来导入会报 "loader was not found or doesn't work"。
 * 所以统一按整包处理，安装成：
 *   files/bin/proot
 *   files/libexec/proot/loader      ← 正好对应 proot 默认的 ../libexec/proot/loader
 *   files/libexec/proot/loader32
 * 并在启动 env 里再显式给一份 PROOT_LOADER 兜底。
 */
object ProotInstaller {

    const val REQUEST_CODE = 1002

    fun prootBin(ctx: Context) = File(ctx.filesDir, "bin/proot")
    fun loader(ctx: Context) = File(ctx.filesDir, "libexec/proot/loader")

    fun isInstalled(ctx: Context): Boolean =
        prootBin(ctx).canExecute() && loader(ctx).exists()

    fun statusText(ctx: Context): String = when {
        isInstalled(ctx) -> "proot ✓（含 loader）"
        prootBin(ctx).canExecute() -> "proot 已导入但缺 loader（请改用整包）"
        else -> "proot ✗ 待下载"
    }

    /** 多镜像直链下载 + SHA-256 校验；返回校验通过的 tar.gz */
    fun download(ctx: Context, emit: (String) -> Unit): Result<File> = runCatching {
        val mgr = RootfsManager(ctx)
        val dir = File(StorageManager.resolve(ctx), "downloads").apply { mkdirs() }
        val final = File(dir, ProotSource.FILE)
        val part = File(dir, ProotSource.FILE + ".part")

        if (final.exists() && mgr.sha256(final).equals(ProotSource.SHA256, true)) {
            emit("已有 proot 缓存，校验通过，跳过下载")
            return@runCatching final
        }

        var lastError = "未知错误"
        // 用户在测速弹窗里选的源排第一，其余仍作为 fallback
        val mirrors = DownloadPrefs.orderedBases(ctx, MirrorKind.PROOT)
        for ((i, base) in mirrors.withIndex()) {
            try {
                emit("镜像 ${i + 1}/${mirrors.size} · ${ProotSource.FILE}")
                val conn = (URL(base + ProotSource.FILE).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "PocketVM/0.1 (proot bootstrap)")
                    setRequestProperty("Accept-Encoding", "identity")
                }
                try {
                    if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
                    FileOutputStream(part).use { out ->
                        conn.inputStream.use { input -> input.copyTo(out, 64 * 1024) }
                    }
                } finally { conn.disconnect() }

                val digest = mgr.sha256(part)
                if (!digest.equals(ProotSource.SHA256, true)) {
                    part.delete()
                    throw IOException("SHA-256 不符（$digest）")
                }
                final.delete()
                if (!part.renameTo(final)) {
                    part.copyTo(final, overwrite = true)
                    part.delete()
                }
                emit("下载完成 · 校验通过 · ${final.length()} 字节")
                return@runCatching final
            } catch (e: Exception) {
                lastError = e.message ?: e.toString()
                emit("该镜像失败：$lastError，换下一个")
            }
        }
        throw IOException("全部镜像均失败：$lastError")
    }

    /** 解包并安装；verify=true 时强制校验 SHA-256（自动下载走 true，手动导入走 false） */
    fun installFromTarGz(ctx: Context, tarGz: File, verify: Boolean = true): Result<String> = runCatching {
        require(tarGz.exists()) { "找不到文件：${tarGz.absolutePath}" }
        if (verify) {
            val d = RootfsManager(ctx).sha256(tarGz)
            require(d.equals(ProotSource.SHA256, true)) { "SHA-256 不符（$d），请重新下载" }
        }

        val staging = File(ctx.filesDir, ".proot-staging")
        if (staging.exists()) staging.deleteRecursively()
        try {
            RootfsManager(ctx).extractTarGz(tarGz, staging)
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw IOException("解包失败（可能不是有效的 tar.gz）：${e.message}")
        }

        fun find(name: String) = staging.walkTopDown().firstOrNull { it.isFile && it.name == name }

        val p = find("proot") ?: throw IOException("包里没有 bin/proot，可能选错文件了")
        val l = find("loader") ?: throw IOException("包里没有 libexec/proot/loader，proot 无法启动")
        val l32 = find("loader32")

        val bin = prootBin(ctx).apply { parentFile?.mkdirs() }
        p.copyTo(bin, overwrite = true)
        bin.setExecutable(true, false)

        val ld = loader(ctx).apply { parentFile?.mkdirs() }
        l.copyTo(ld, overwrite = true)
        ld.setExecutable(true, false)
        l32?.let {
            val d = File(ld.parentFile, "loader32")
            it.copyTo(d, overwrite = true)
            d.setExecutable(true, false)
        }

        staging.deleteRecursively()

        val mib = "%.2f".format(bin.length() / 1048576.0)
        "已安装 proot（$mib MiB）+ loader，来源：${ProotSource.UPSTREAM}"
    }

    /** 文件选择器入口：tar.gz 整包优先，单文件 ELF 兜底（会提示缺 loader） */
    fun importUri(ctx: Context, uri: Uri): Result<String> = runCatching {
        val tmp = File(ctx.cacheDir, "proot-import.tmp")
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tmp).use { out -> input.copyTo(out, 64 * 1024) }
        } ?: throw IOException("打不开所选文件（下载记录可能已失效）")

        val head = ByteArray(4)
        tmp.inputStream().use { it.read(head) }
        val isGzip = head.size >= 2 &&
            head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte()

        val r = if (isGzip) {
            installFromTarGz(ctx, tmp, verify = false)
        } else {
            installSingleElf(ctx, tmp)
        }
        tmp.delete()
        r.getOrThrow()
    }

    /** 单文件导入：只放 proot，明确告知还需要 loader（老版本留下来的兼容路径） */
    private fun installSingleElf(ctx: Context, file: File): Result<String> = runCatching {
        val b = ByteArray(20)
        file.inputStream().use { it.read(b) }
        if (b.size < 20 || b[0] != 0x7f.toByte() || b[1] != 'E'.toByte() ||
            b[2] != 'L'.toByte() || b[3] != 'F'.toByte()
        ) throw IOException("这不是 ELF，也不是 tar.gz：请下整包 ${ProotSource.FILE}")
        if (b[4] != 2.toByte()) throw IOException("这是 32 位 ELF，需要 aarch64 版")
        val machine = ((b[19].toInt() and 0xff) shl 8) or (b[18].toInt() and 0xff)
        if (machine != 0xB7) throw IOException("CPU 架构不匹配（0x${machine.toString(16)}），需要 AArch64")

        val dest = prootBin(ctx).apply { parentFile?.mkdirs() }
        file.copyTo(dest, overwrite = true)
        dest.setExecutable(true, false)

        "已导入单个 proot 二进制。⚠ 仍缺 loader，启动可能报 'loader was not found'；" +
            "请改用「下载 proot」或选完整的 ${ProotSource.FILE} 整包。"
    }
}
