package com.yourname.pocketvm

import android.content.Context
import android.system.Os
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * rootfs 生命周期：校验 SHA-256 → 解 tar.gz → 落到 /sdcard/PocketVM/rootfs/ubuntu。
 * 不引第三方库，自带一个够用的 ustar 解包器（普通文件 / 目录 / 软链接 / 硬链接 / GNU 长名 / 权限位）。
 *
 * ★ v0.2.2 落盘约定：
 *   - 系统本体 rootfs/ → App 私有 files/rootfs/ubuntu（真 ext4/f2fs，符号链接 / chmod / exec 才完整）
 *   - 用户代码 home/、共享 shared/、配置 config/、安装包缓存 downloads/ → 公共 /sdcard/PocketVM/
 *     卸载 / 换签名重装都不丢；重装 APK 只重新解包，不重下 26 MiB
 *   - proot / loader、QEMU ELF → App 私有 files/（/sdcard 通常 noexec）
 *   曾经把 rootfs 放 /sdcard，跨分区 renameTo 失败退化成逐文件复制 FUSE，解包会卡几十分钟。
 *
 * 两种来源：
 *  - 默认：RootfsDownloader 从镜像站直链下载（推荐，APK 小、可升级、支持断点续传）
 *  - 可选：把同一个 tar.gz 放进 assets/ 后调用 installFromAssets()，完全离线内置
 */
class RootfsManager(private val ctx: Context) {

    // ★ v0.1.9：rootfs 放 App 私有目录（真 ext4/f2fs，支持符号链接 / chmod / exec）。
    //   之前放 /sdcard/PocketVM/rootfs：FUSE 挂载 + 跨分区 renameTo 必失败，
    //   退化成 copyRecursively 后撞上 usrmerge 悬空软链接 →
    //   "…/bin/awk: The source file doesn't exist."（截图里 4/6 解包失败的真因）。
    //   下载缓存仍在公共 downloads/，重装 APK 只是重新解包，不用重下 26 MiB。
    val rootfsDir: File get() = File(ctx.filesDir, "rootfs/ubuntu")
    val binDir = File(ctx.filesDir, "bin")
    private val stamp get() = File(StorageManager.resolve(ctx), "config/ROOTFS_STAMP")

    // ubuntu-base 用 usrmerge：bin 是到 usr/bin 的软链接，两种写法都要认
    fun isInstalled(): Boolean =
        stamp.exists() &&
        (File(rootfsDir, "bin/bash").exists() || File(rootfsDir, "usr/bin/bash").exists()) &&
        File(rootfsDir, "usr/bin").exists()

    fun installStamp(): String = if (stamp.exists()) stamp.readText().trim() else "未安装"

    /**
     * 一键安装用：把 APK assets 里的 Viewer 页面与脚本同步到公共 config/。
     *
     *  - 用户自己放过 / 改过 Viewer 页面时**不覆盖**，保持两边各自独立维护
     *  - App 管理的 start-desktop.sh / bootstrap.sh 用版本戳升级，旧版自动覆盖，
     *    避免旧脚本缺 websockify 桥
     */
    fun ensureViewerAssets() {
        val config = File(StorageManager.resolve(ctx), "config").apply { mkdirs() }
        val viewer = File(config, "vnc-viewer").apply { mkdirs() }

        listOf("index.html", "app.js", "rfb.js").forEach { name ->
            val dst = File(viewer, name)
            if (!dst.exists()) copyAsset("vnc-viewer/$name", dst)
        }

        val version = File(config, ".assets_version")
        val current = "4"   // v0.2.0：新增 qemu-setup.sh
        if (!version.exists() || version.readText().trim() != current) {
            listOf("start-desktop.sh", "bootstrap.sh", "qemu-setup.sh").forEach { name ->
                copyAsset("config/$name", File(config, name))
            }
            version.writeText(current)
        }
        File(viewer, "PUT_VIEWER_HERE.txt").delete()
    }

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
        GZIPInputStream(BufferedInputStream(tarGz.inputStream(), 128 * 1024))
            .use { gz -> untar(gz, dest) }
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
        val storage = StorageManager.ensureLayout(ctx)

        // ★★ v0.2.2 真正卡住半小时的根因 ★★
        // v0.1.9 把 rootfsDir 改成了私有目录，但这里的 target 漏改，仍是
        // /sdcard/PocketVM/rootfs/ubuntu。staging 在 files/（ext4/f2fs），target 在
        // /sdcard（FUSE）→ 跨分区 renameTo 必失败 → 退化成 moveTreeNoFollow，
        // 把 3497 个成员逐个 NIO 复制到 FUSE，每个都 createDirectories + copy +
        // COPY_ATTRIBUTES + createSymbolicLink；再加上旧残留的 deleteRecursively
        // 也在 FUSE 上删几千文件 —— 半小时都未必完，且全程零进度、零日志、零超时。
        // 更糟的是：解完落在 /sdcard，而 ProotLinuxBackend 去私有目录找 →
        // isInstalled() 永远 false，下次又重解一遍，等于死循环。
        // 现在 target 与 staging 同在 files/ 下，renameTo 一次原子完成（毫秒级）。
        val target = rootfsDir

        val staging = File(ctx.filesDir, "rootfs/.staging")
        if (staging.exists()) staging.deleteRecursively()
        staging.mkdirs()
        binDir.mkdirs()

        val started = System.currentTimeMillis()
        val deadline = started + 3 * 60 * 1000L   // 看门狗：26 MiB 正常 < 30 秒
        var members = 0
        GZIPInputStream(BufferedInputStream(tarGz.inputStream(), 128 * 1024)).use { gz ->
            untar(gz, staging, deadline) { n, lastName ->
                members = n
                InstallState.detail = "解包中 · 已处理 $n 个成员 · $lastName"
                if (n % 512 == 0) AppLog.i("ROOTFS", "解包进度 $n · $lastName")
            }
        }
        AppLog.i("ROOTFS", "解包完成：$members 个成员，用时 ${System.currentTimeMillis() - started} ms")
        InstallState.detail = "解包完成（$members 个成员），正在写入配置…"

        // proot 的挂载点；ubuntu-base 的 /dev 为空目录，必须补齐
        listOf("dev", "proc", "sys", "tmp", "mnt/shared", "mnt/host", "root").forEach {
            File(staging, it).mkdirs()
        }
        File(staging, "tmp").setWritable(true, false)

        // ★ 官方 ubuntu-base 三样都没有：apt 源指向国内不通的 ports.ubuntu.com、
        //   /etc/resolv.conf 是空文件、/etc/ssl/certs 不存在（https 源会全挂）。
        //   装完就补齐，并且放到公共 config/ 让用户能直接在手机上改。
        prepareRuntimeConfig(staging, storage)

        // 旧版把系统落在 /sdcard 了：那是一棵几千文件的 FUSE 树，在主流程里
        // deleteRecursively 会再卡几十分钟。不再动它，只记日志让用户自己清。
        val legacy = File(storage, "rootfs/ubuntu")
        if (legacy.absolutePath != target.absolutePath && legacy.exists()) {
            AppLog.i("ROOTFS",
                "检测到旧版 /sdcard rootfs 残留（已不再使用，可手动删除）：${legacy.absolutePath}")
        }

        if (target.exists()) target.deleteRecursively()   // 现在是私有目录，几千文件秒删
        target.parentFile?.mkdirs()
        if (!staging.renameTo(target)) {
            // 极少数 ROM 会拒绝改名：用 nio 不跟随链接逐项复制，绝不碰 copyRecursively
            AppLog.w("ROOTFS", "renameTo 失败，走不跟随链接的兜底搬移")
            moveTreeNoFollow(staging.toPath(), target.toPath(), deadline)
            staging.deleteRecursively()
        }

        // App 私有目录里的 native 二进制需要可执行位
        binDir.listFiles()?.forEach { it.setExecutable(true, false) }

        stamp.parentFile?.mkdirs()
        stamp.writeText(
            "${RootfsSource.DISTRO_LABEL}\nsha256=$digest\norigin=$origin\n" +
            "storage=${storage.absolutePath}\nts=${System.currentTimeMillis()}"
        )
    }

    /** 补齐容器运行所需的配置，并把可改的部分暴露到 /sdcard/PocketVM/config/ */
    private fun prepareRuntimeConfig(staging: File, storage: File) {
        val config = File(storage, "config").apply { mkdirs() }

        // ① apt 源：用户改过的优先，没改过就写默认国内源
        val userSources = File(config, "sources.list")
        if (!userSources.exists()) copyAsset("config/sources.list", userSources)
        File(staging, "etc/apt").mkdirs()
        File(staging, "etc/apt/sources.list").writeText(userSources.readText())

        // apt 在网络抖动时少卡一点
        File(staging, "etc/apt/apt.conf.d").mkdirs()
        File(staging, "etc/apt/apt.conf.d/99pocketvm").writeText(
            "Acquire::Retries \"2\";\n" +
            "Acquire::http::Timeout \"25\";\n" +
            "Acquire::https::Timeout \"25\";\n" +
            "Acquire::Check-Valid-Until \"false\";\n"
        )

        // ② DNS：proot 不继承 Android 的 DNS，空 resolv.conf 会让 apt 一直 Ign
        File(staging, "etc/resolv.conf").writeText(
            "nameserver 223.5.5.5\nnameserver 119.29.29.29\nnameserver 8.8.8.8\n"
        )

        // ③ CA 证书：ubuntu-base 不带 ca-certificates，https 源必须补
        val certs = File(staging, "etc/ssl/certs").apply { mkdirs() }
        val ca = File(certs, "ca-certificates.crt")
        if (!ca.exists()) copyAsset("config/cacert.pem", ca)

        // ④ 用户家目录：把 rootfs 自带的 /root 配置迁到公共 home，之后绑定成 /root
        //    重装 rootfs 时 home 不动，写的代码、.bashrc、git 仓库全部保留
        val home = File(storage, "home").apply { mkdirs() }
        val rootInRootfs = File(staging, "root")
        if (home.listFiles().isNullOrEmpty() && rootInRootfs.isDirectory) {
            runCatching { rootInRootfs.copyRecursively(home, overwrite = true) }
        }
        rootInRootfs.mkdirs()   // 留作挂载点

        // ⑤ 桌面启动脚本（不绑定任何 VNC 客户端），用户可在手机上直接编辑
        val desktop = File(config, "start-desktop.sh")
        if (!desktop.exists()) copyAsset("config/start-desktop.sh", desktop)

        // ⑥ 自写浏览器 Viewer 的落点：放不放都行，不放就只有裸 RFB 通道
        val viewerDir = File(config, "vnc-viewer")
        viewerDir.mkdirs()
        if (File(viewerDir, "index.html").exists().not()) {
            File(viewerDir, "PUT_VIEWER_HERE.txt").writeText(
                "把你自己写的 VNC Viewer 页面放这个目录（至少要有 index.html）。\n" +
                "例如 whr0115/pocketvm-vnc-viewer 里的 vnc-viewer/ 三个文件：\n" +
                "  index.html / app.js / rfb.js\n\n" +
                "放好后，侧栏「启动 VNC 桌面」会：\n" +
                "  1. 起 TigerVNC 127.0.0.1:5901（裸 RFB，无密码）\n" +
                "  2. 自动装 websockify 并起 127.0.0.1:6080 桥到 5901\n" +
                "  3. 浏览器打开 http://127.0.0.1:6080/ 即可看到桌面\n\n" +
                "不放这个文件就完全不装 websockify、不起桥，行为跟以前一样。\n" +
                "App 不预置也不绑定任何客户端，只提供地址。\n"
            )
        }

        File(config, "README.txt").writeText(
            "PocketVM 用户配置目录（卸载 App 不会删）\n" +
            "------------------------------------------\n" +
            "sources.list      apt 源，改完点「重装 rootfs」生效\n" +
            "start-desktop.sh  VNC 桌面启动脚本，改完直接执行即可\n" +
            "vnc-viewer/       可选：放自写的浏览器 Viewer 页面（有 index.html 才启用 WS 桥）\n" +
            "ROOTFS_STAMP      当前系统版本记录\n" +
            "\nVNC 地址（都只绑 127.0.0.1，无密码）：\n" +
            "  裸 RFB    127.0.0.1:5901\n" +
            "  浏览器    http://127.0.0.1:6080/   ← 需 vnc-viewer/ 页面\n" +
            "  WebSocket ws://127.0.0.1:6080/websockify\n" +
            "\n同级目录：\n" +
            "home/      容器里的 /root，写的代码放这里，重装不丢\n" +
            "shared/    手机 ↔ 容器互传\n" +
            "downloads/ 安装包缓存\n" +
            "rootfs/    系统本体\n"
        )
    }

    private fun copyAsset(name: String, dest: File) {
        dest.parentFile?.mkdirs()
        ctx.assets.open(name).use { input ->
            FileOutputStream(dest).use { out -> input.copyTo(out, 64 * 1024) }
        }
    }

    /**
     * 兜底搬移：按「不跟随符号链接」遍历，链接原样重建，普通文件才复制内容。
     * Kotlin 的 copyRecursively 会跟随链接，遇到暂时悬空的 usrmerge 链接就抛
     * NoSuchFileException("…/bin/awk: The source file doesn't exist.")。
     */
    private fun moveTreeNoFollow(src: Path, dst: Path, deadline: Long = Long.MAX_VALUE) {
        Files.walkFileTree(src, object : SimpleFileVisitor<Path>() {
            private fun mapped(p: Path): Path = dst.resolve(src.relativize(p).toString())
            private var touched = 0

            private fun guard() {
                if (++touched % 256 == 0 && System.currentTimeMillis() > deadline)
                    throw IOException("兜底搬移超时（>3 分钟），已中止，避免前台无限等待")
            }

            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                guard()
                Files.createDirectories(mapped(dir))
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                guard()
                val out = mapped(file)
                out.parent?.let { Files.createDirectories(it) }
                if (attrs.isSymbolicLink) {
                    val link = Files.readSymbolicLink(file)
                    if (!Files.exists(out, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        runCatching { Files.createSymbolicLink(out, link) }
                    }
                } else {
                    Files.copy(file, out, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.COPY_ATTRIBUTES)
                }
                return FileVisitResult.CONTINUE
            }
        })
    }

    /* ---------------- 极简 ustar ---------------- */

    /**
     * ★ v0.1.9：硬链接延迟到整包解完再处理。
     * ubuntu-base 里 usr/bin/awk 这类硬链接的「源文件」在 tar 中可能排在后面，
     * 当场解会找不到源 → 退化成软链接 → 如果源文件又是 usrmerge 链接就悬空，
     * 后续改名/复制直接炸。两遍处理后源文件必然存在，直接复制成实体文件。
     */
    private fun untar(
        input: InputStream,
        dest: File,
        deadline: Long = Long.MAX_VALUE,
        onProgress: ((Int, String) -> Unit)? = null,
    ) {
        val header = ByteArray(512)
        var longName: String? = null
        // (目标, 源相对路径, 条目名) —— 全部条目解完再补
        val pendingHardLinks = mutableListOf<Triple<File, String, String>>()
        var processed = 0

        // ★ 看门狗：每 256 个成员检查一次，绝不允许前台无限等待
        fun tick(label: String) {
            processed++
            if (processed % 256 == 0) {
                if (System.currentTimeMillis() > deadline)
                    throw IOException("解包超时（>3 分钟）：已处理 $processed 个成员，最后 $label")
                onProgress?.invoke(processed, label)
            }
        }

        while (true) {
            if (readFully(input, header) < 512) break
            if (header.all { it.toInt() == 0 }) break   // 两个零块 = 结束

            val base = cstr(header, 0, 100)
            val prefix = cstr(header, 345, 155)
            val name = longName ?: (if (prefix.isEmpty()) base else "$prefix/$base")
            longName = null

            val size = readOctal(header, 124, 12)
            // header 万一被读歪，别让 ByteArray(size.toInt()) 去申请几个 GB
            if (size < 0 || size > 512L * 1024 * 1024)
                throw IOException("tar 条目大小异常（$size）：$name")
            val mode = readOctal(header, 100, 8).toInt() and 0x0FFF
            val type = header[156].toChar()
            val link = cstr(header, 157, 100)
            val blocks = ((size + 511) / 512).toInt()

            tick(name)   // pax / longname 分支的 continue 也要计数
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
                    '1' -> {                        // 硬链接：先记账，整包解完再补（源文件那时一定在）
                        target.parentFile?.mkdirs()
                        pendingHardLinks.add(
                            Triple(target, link.removePrefix("./"), name.removePrefix("./"))
                        )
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

        onProgress?.invoke(processed, "补齐硬链接")
        // 第二遍：所有普通文件 / 软链接都就位了，硬链接直接复制成实体文件
        for ((target, srcRel, entryName) in pendingHardLinks) {
            try {
                if (target.exists()) continue
                val source = File(dest, srcRel)
                if (source.exists() && source.isFile) {
                    runCatching { source.copyTo(target, overwrite = true) }
                        .onFailure { /* 复制失败也不留悬空链接 */ }
                    if (target.exists()) {
                        runCatching { Os.chmod(target.absolutePath, 0b111_101_101) }
                        continue
                    }
                }
                // 极端兜底：源文件真的不在包里，才退化成相对软链接
                val rel = relativeSymlinkTarget(entryName, srcRel)
                try { Os.symlink(rel, target.absolutePath) } catch (_: Exception) { }
            } catch (_: Throwable) { }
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

    /**
     * ★ 防死循环：某些 ROM 的 InflaterInputStream 在 gzip trailer / 边界上会返回 0，
     * 旧实现 off 不变 → while 空转，CPU 跑满、无报错、无进度，看起来就是「卡死」。
     * 连续返回 0 超过 1000 次直接抛，交给外层报清楚，而不是无限等。
     */
    private fun readFully(input: InputStream, b: ByteArray): Int {
        var off = 0
        var zeros = 0
        while (off < b.size) {
            val n = input.read(b, off, b.size - off)
            if (n < 0) return off
            if (n == 0) {
                if (++zeros > 1000) throw IOException("gzip 流读取停滞（连续返回 0）")
                Thread.yield()
                continue
            }
            zeros = 0
            off += n
        }
        return off
    }

    private fun copyExactly(input: InputStream, out: FileOutputStream, size: Long) {
        var left = size
        var zeros = 0
        val buf = ByteArray(64 * 1024)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            if (n == 0) {
                if (++zeros > 1000) throw IOException("gzip 流读取停滞（复制中连续返回 0）")
                Thread.yield()
                continue
            }
            zeros = 0
            out.write(buf, 0, n)
            left -= n
        }
        if (left > 0) throw IOException("tar 条目数据不完整，还差 $left 字节")
    }

    private fun skipFully(input: InputStream, bytes: Int) {
        var left = bytes
        var zeros = 0
        val buf = ByteArray(8192)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size, left))
            if (n < 0) break
            if (n == 0) {
                if (++zeros > 1000) throw IOException("gzip 流读取停滞（跳过时连续返回 0）")
                Thread.yield()
                continue
            }
            zeros = 0
            left -= n
        }
    }
}
