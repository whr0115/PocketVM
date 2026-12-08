package com.yourname.pocketvm

import android.content.Context
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * rootfs 生命周期：校验 SHA-256 → 解 tar.gz → 落到 files/rootfs/ubuntu。
 * 不引第三方库，自带一个够用的 ustar 解包器（普通文件 / 目录 / 软链接 / 硬链接 / GNU 长名 / 权限位）。
 *
 * 两种来源：
 *  - 默认：RootfsDownloader 从镜像站直链下载（推荐，APK 小、可升级、支持断点续传）
 *  - 可选：把同一个 tar.gz 放进 assets/ 后调用 installFromAssets()，完全离线内置
 */
class RootfsManager(private val ctx: Context) {

    val rootfsDir = File(ctx.filesDir, "rootfs/ubuntu")
    val binDir = File(ctx.filesDir, "bin")
    private val stamp get() = File(ctx.filesDir, "rootfs/STAMP")

    // ubuntu-base 用 usrmerge：bin 是到 usr/bin 的软链接，两种写法都要认
    fun isInstalled(): Boolean =
        stamp.exists() &&
        (File(rootfsDir, "bin/bash").exists() || File(rootfsDir, "usr/bin/bash").exists()) &&
        File(rootfsDir, "usr/bin").exists()

    fun installStamp(): String = if (stamp.exists()) stamp.readText().trim() else "未安装"

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 通用 tar.gz 解包（供 proot 包等其它资产复用，复用同一套 ustar + 权限位逻辑） */
    fun extractTarGz(tarGz: File, dest: File) {
        require(tarGz.exists()) { "找不到压缩包：${tarGz.absolutePath}" }
        dest.mkdirs()
        GZIPInputStream(tarGz.inputStream()).use { gz -> untar(gz, dest) }
    }

    /** 从任意 tar.gz 安装（下载器 / adb push 都走这里） */
    fun installFromTarball(tarGz: File, expectedSha256: String? = null) {
        require(tarGz.exists()) { "找不到 rootfs 包：${tarGz.absolutePath}" }
        val digest = sha256(tarGz)
        if (expectedSha256 != null) {
            require(digest.equals(expectedSha256, ignoreCase = true)) {
                "rootfs 校验失败（$digest），请重新下载"
            }
        }
        unpack(tarGz, digest, "tarball")
    }

    /**
     * 「塞进 APK」模式：把 ubuntu-base tar.gz 放到 app/src/main/assets/rootfs.tar.gz
     * 后调用本方法，首启完全离线、不需要联网。APK 会增大约 27 MiB。
     */
    fun installFromAssets(expectedSha256: String? = RootfsSource.KNOWN_SHA256) {
        val tmp = File(ctx.cacheDir, "rootfs-assets.tar.gz")
        ctx.assets.open(RootfsSource.ASSET_NAME).use { input ->
            FileOutputStream(tmp).use { out -> input.copyTo(out, 64 * 1024) }
        }
        val digest = sha256(tmp)
        if (expectedSha256 != null) {
            require(digest.equals(expectedSha256, ignoreCase = true)) {
                "assets 内 rootfs 校验失败（$digest）"
            }
        }
        unpack(tmp, digest, "assets")
        tmp.delete()
    }

    private fun unpack(tarGz: File, digest: String, origin: String) {
        // 解到临时目录，成功后再替换，避免中途失败把现有环境搞坏
        val staging = File(ctx.filesDir, "rootfs/.staging")
        if (staging.exists()) staging.deleteRecursively()
        staging.mkdirs()
        binDir.mkdirs()

        GZIPInputStream(tarGz.inputStream()).use { gz -> untar(gz, staging) }

        // proot 需要这些挂载点存在；ubuntu-base 的 /dev 为空目录，补齐
        listOf("dev", "proc", "sys", "tmp", "mnt/shared").forEach {
            File(staging, it).mkdirs()
        }
        File(staging, "tmp").setWritable(true, false)

        if (rootfsDir.exists()) rootfsDir.deleteRecursively()
        if (!staging.renameTo(rootfsDir)) {
            staging.copyRecursively(rootfsDir, overwrite = true)
            staging.deleteRecursively()
        }

        // App 私有目录里的 native 二进制需要可执行位
        binDir.listFiles()?.forEach { it.setExecutable(true, false) }

        stamp.writeText("${RootfsSource.DISTRO_LABEL}\nsha256=$digest\norigin=$origin\nts=${System.currentTimeMillis()}")
    }

    /* ---------------- 极简 ustar ---------------- */

    private fun untar(input: InputStream, dest: File) {
        val header = ByteArray(512)
        var longName: String? = null

        while (true) {
            if (readFully(input, header) < 512) break
            if (header.all { it.toInt() == 0 }) break   // 两个零块 = 结束

            val base = cstr(header, 0, 100)
            val prefix = cstr(header, 345, 155)
            val name = longName ?: (if (prefix.isEmpty()) base else "$prefix/$base")
            longName = null

            val size = readOctal(header, 124, 12)
            val mode = readOctal(header, 100, 8).toInt() and 0x0FFF
            val type = header[156].toChar()
            val link = cstr(header, 157, 100)
            val blocks = ((size + 511) / 512).toInt()

            when (type) {
                'L' -> {                       // GNU long name
                    val data = ByteArray(size.toInt())
                    readFully(input, data)
                    skipFully(input, blocks * 512 - size.toInt())
                    longName = cstr(data, 0, data.size).trimEnd('\u0000', '\n')
                    continue
                }
                'x', 'g' -> {                  // pax / GNU 扩展头，首版跳过
                    skipFully(input, blocks * 512)
                    continue
                }
            }

            val target = File(dest, name)
            val safe = target.canonicalPath.startsWith(dest.canonicalPath + File.separator) ||
                       target.canonicalPath == dest.canonicalPath

            if (safe) {
                when (type) {
                    '5' -> {
                        target.mkdirs()
                        chmod(target, mode)
                    }
                    '2' -> {                        // 软链接：link 字段本身就是文件系统语义
                        target.parentFile?.mkdirs()
                        if (!target.exists()) {
                            try { Os.symlink(link, target.absolutePath) } catch (_: Exception) { }
                        }
                        skipFully(input, blocks * 512)
                    }
                    '1' -> {                        // 硬链接：tar 内路径，直接复制已解出的源文件
                        target.parentFile?.mkdirs()
                        val srcRel = link.removePrefix("./")
                        val source = File(dest, srcRel)
                        val linked = if (source.exists() && source.isFile) {
                            runCatching { source.copyTo(target, overwrite = true) }.isSuccess
                        } else false
                        if (!linked && !target.exists()) {
                            // 源还没解出来时退化成相对软链接（不能直接用 tar 内路径，会解析错）
                            val rel = relativeSymlinkTarget(name.removePrefix("./"), srcRel)
                            try { Os.symlink(rel, target.absolutePath) } catch (_: Exception) { }
                        }
                        skipFully(input, blocks * 512)
                    }
                    '0', '\u0000', '7' -> {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out -> copyExactly(input, out, size) }
                        chmod(target, mode)         // ★ 保住 /bin/bash、/usr/bin/gcc 的 x 位
                        skipFully(input, blocks * 512 - size.toInt())
                    }
                    else -> skipFully(input, blocks * 512)   // 设备节点等跳过
                }
            } else {
                skipFully(input, blocks * 512)   // 防目录穿越
            }
        }
    }

    /** 把 tar 内的绝对路径（相对 rootfs 根）换算成相对该链接所在目录的路径 */
    private fun relativeSymlinkTarget(name: String, src: String): String {
        val s = src.split('/').filter { it.isNotEmpty() && it != "." }
        val t = name.split('/').filter { it.isNotEmpty() && it != "." }.dropLast(1)
        var i = 0
        while (i < s.size - 1 && i < t.size && s[i] == t[i]) i++
        return (List(t.size - i) { ".." } + s.drop(i)).joinToString("/")
    }

    private fun chmod(file: File, mode: Int) {
        if (mode == 0) return   // 有些 pax 条目 mode 为空，交给默认
        try { Os.chmod(file.absolutePath, mode) } catch (_: Exception) {
            // 退化为只补可执行位，保证 bash/gcc 至少能跑
            if (mode and 0b001_001_001 != 0) file.setExecutable(true, false)
        }
    }

    private fun readOctal(b: ByteArray, off: Int, len: Int): Long {
        var v = 0L
        for (i in off until off + len) {
            val c = b[i].toInt()
            if (c in 48..55) v = v * 8 + (c - 48) else break
        }
        return v
    }

    private fun cstr(b: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && b[end].toInt() != 0) end++
        return String(b, off, end - off, Charsets.UTF_8)
    }

    private fun readFully(input: InputStream, b: ByteArray): Int {
        var off = 0
        while (off < b.size) {
            val n = input.read(b, off, b.size - off)
            if (n < 0) return off
            off += n
        }
        return off
    }

    private fun copyExactly(input: InputStream, out: FileOutputStream, size: Long) {
        var left = size
        val buf = ByteArray(64 * 1024)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            left -= n
        }
    }

    private fun skipFully(input: InputStream, bytes: Int) {
        var left = bytes
        val buf = ByteArray(8192)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size, left))
            if (n < 0) break
            left -= n
        }
    }
}
