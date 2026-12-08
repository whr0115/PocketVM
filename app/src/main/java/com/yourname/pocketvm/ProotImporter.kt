package com.yourname.pocketvm

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

/**
 * 把用户下载好的 proot 二进制从「下载」目录导入到 App 私有目录。
 * 用系统文件选择器（SAF），不需要电脑、不需要 adb、不需要 root。
 */
object ProotImporter {

    const val REQUEST_CODE = 1002

    fun target(ctx: Context): File = File(ctx.filesDir, "bin/proot")

    fun isPresent(ctx: Context): Boolean = target(ctx).canExecute()

    /** 导入；成功返回文件大小与校验说明，失败返回错误文案 */
    fun importFrom(ctx: Context, uri: Uri): Result<String> = runCatching {
        val dest = target(ctx)
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, "proot.importing")

        ctx.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tmp).use { out -> input.copyTo(out, 64 * 1024) }
        } ?: throw IllegalStateException("打不开所选文件（可能是下载记录已失效）")

        // 必须是 aarch64 的 ELF，别把压缩包 / 脚本 / x86 二进制选进来
        val head = ByteArray(20)
        tmp.inputStream().use { it.read(head) }
        if (head.size < 20 || head[0] != 0x7f.toByte() || head[1] != 'E'.toByte() ||
            head[2] != 'L'.toByte() || head[3] != 'F'.toByte()
        ) {
            tmp.delete()
            throw IllegalStateException("这不是 ELF 可执行文件：请选 proot 二进制本体，不要选 .zip/.tar.gz/.deb")
        }
        if (head[4] != 2.toByte()) {
            tmp.delete()
            throw IllegalStateException("这是 32 位 ELF；请下载 aarch64 (arm64) 版本")
        }
        val machine = ((head[19].toInt() and 0xff) shl 8) or (head[18].toInt() and 0xff)
        if (machine != 0xB7) {
            tmp.delete()
            throw IllegalStateException("CPU 架构不匹配（machine=0x${machine.toString(16)}），需要 AArch64 版 proot")
        }

        // Termux 的动态版会 DT_NEEDED libtalloc.so，脱离 Termux 的 $PREFIX 就加载失败
        val needsTalloc = tmp.readBytes().let { bytes ->
            val needle = "libtalloc.so".toByteArray()
            var hit = false
            var i = 0
            while (i <= bytes.size - needle.size) {
                var j = 0
                while (j < needle.size && bytes[i + j] == needle[j]) j++
                if (j == needle.size) { hit = true; break }
                i++
            }
            hit
        }

        dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        // 关键：必须给可执行位（Android 私有目录默认不可执行）
        dest.setExecutable(true, false)
        dest.setReadable(true, false)

        val mib = "%.2f".format(dest.length() / 1048576.0)
        val warn = if (needsTalloc)
            "\n⚠ 检测到 libtalloc.so 依赖：这是 Termux 动态版，脱离 Termux 可能因缺库启动失败。若报 CANNOT LINK EXECUTABLE，请改用静态版 proot。"
        else ""
        "已导入 proot（$mib MiB，aarch64 ELF）$warn"
    }
}
