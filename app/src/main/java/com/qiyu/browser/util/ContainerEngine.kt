package com.qiyu.browser.util

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import android.system.Os
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.security.MessageDigest

/** 容器(pRoot) 引擎：下载发行版 rootfs、解压、起 proot shell。 */
class ContainerEngine(context: Context) {

    private val app = context.applicationContext

    /** 每实例的自定义显示名（key -> 名；空/未存 → 回退“容器 #N”）。 */
    private val namePrefs = app.getSharedPreferences("container_names", Context.MODE_PRIVATE)
    fun containerName(key: String): String = namePrefs.getString("name_$key", "") ?: ""
    fun setContainerName(key: String, name: String) {
        val t = name.trim()
        if (t.isEmpty()) namePrefs.edit().remove("name_$key").apply()   // 清空 → 回退默认“容器 #N”
        else namePrefs.edit().putString("name_$key", t).apply()
    }

    /** rootfs 托管仓库（需【公开】）；下载依次试多个 gh 代理 + 直连兜底，哪个通用哪个。 */
    private val rawBase = "https://raw.githubusercontent.com/qiyu666/rootfs/main/"
    private val proxyPrefixes = listOf(
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
        "https://ghfast.top/",
        "https://mirror.ghproxy.com/",
        ""  // 直连
    )

    data class DistroInfo(
        val id: String,
        val labelKey: String,
        val file: String,
        val sizeKey: String,
        val importOnly: Boolean = false
    )

    val distros = listOf(
        DistroInfo("alpine", "container_alpine", "alpine-arm64.tar.gz", "container_size_a"),
        DistroInfo("debian", "container_debian", "debian-arm64.tar.gz", "container_size_d"),
        DistroInfo("ubuntu", "container_ubuntu", "ubuntu-arm64.tar.gz", "container_size_u"),
        // “自定义/导入”区：存导入的容器档案（不依赖已下载的 base rootfs）；importOnly=不发下载/新建按钮。
        DistroInfo("custom", "container_custom", "", "container_size_c", importOnly = true)
    )

    private fun rootfsDir(id: String) = File(app.noBackupFilesDir, "container/$id")

    /** 公开：某容器实例的 rootfs 目录（容器内 “/”），供内置文件浏览器浏览。 */
    fun containerDir(key: String): File = rootfsDir(key)

    /** 保留某发行版 rootfs 的 tar.gz（创建多容器时用“重新解包”重建，最可靠）。 */
    fun rootfsTar(id: String) = File(app.noBackupFilesDir, "container/rootfs-$id.tar.gz")
    /** 手动递归删（不用 stdlib deleteRecursively/walkBottomUp，它在含软链/异常目录时会抛 AssertionError）。
     *  返回是否真正删净；手删失败时再用 stdlib 自底向上兜一次。 */
    private fun File.deleteDir(): Boolean {
        if (!exists()) return true
        try {
            // 软链（含指向目录的）：直接删链接本身，绝不递归进目标（否则会误删 host 文件 / 删不干净）
            if (java.nio.file.Files.isSymbolicLink(toPath())) { runCatching { delete() }; return !exists() }
            if (isDirectory) listFiles()?.forEach { it.deleteDir() }
        } catch (t: Throwable) { }
        runCatching { delete() }
        if (exists()) runCatching { deleteRecursively() }   // 兜底：手删不净(软链环/残留) 再用 stdlib
        return !exists()
    }

    /** 容器实例键（container/ 下的目录名）对应的发行版类型：基础="debian"，副本="debian-2" → 都是 "debian"。 */
    private fun distroTypeOf(key: String): String = key.replace(Regex("-\\d+$"), "").ifEmpty { key }
    private fun isDebType(key: String): Boolean = distroTypeOf(key) in setOf("debian", "ubuntu")

    /** rootfs 已就绪（解出 /bin）即视为可用。 */
    fun isReady(id: String): Boolean = File(rootfsDir(id), "bin").exists()
    fun deleteContainer(id: String) { rootfsDir(id).deleteDir() }

    // ---------- 单 rootfs 多容器（同一基础镜像可复制出多个独立实例）----------

    /** 某发行版已有的容器实例键（基础 "debian" + 副本 "debian-2"…），基础在前。 */
    fun instancesOf(d: DistroInfo): List<String> {
        val dir = File(app.noBackupFilesDir, "container")
        val out = ArrayList<String>()
        dir.listFiles()?.forEach { f ->
            if (!f.isDirectory) return@forEach
            val n = f.name
            when {
                n == d.id -> out.add(n)
                n.startsWith(d.id + "-") -> out.add(n)
            }
        }
        return out.sortedWith(compareBy({ if (it == d.id) 0 else 1 }, { k -> k.removePrefix(d.id + "-").toIntOrNull() ?: 999 }))
    }

    /** 下一个可用实例键：无副本→基础，否则 → "<id>-<n+1>"。 */
    fun nextInstanceKey(d: DistroInfo): String {
        val n = instancesOf(d).size
        return if (n == 0) d.id else "${d.id}-${n + 1}"
    }

    /** /bin/sh 或 /usr/bin/sh 是否存在。用 NOFOLLOW：软链本身在即可——绝对软链指向容器内的 busybox，
     *  宿主上跟随会误判失效，但 proot 运行时把 / 重映射到容器，能解析。与 isUsable 一致。 */
    private fun shellPresent(dir: File): Boolean {
        fun nf(f: File) = runCatching { java.nio.file.Files.exists(f.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false)
        return nf(File(dir, "bin/sh")) || nf(File(dir, "usr/bin/sh"))
    }

    /** 创建新实例：优先重新解包保留的 rootfs tar.gz（与基础容器完全一致，最可靠）；无则回退到保留软链/可执行位的递归复制。IO 线程。 */    suspend fun createInstance(d: DistroInfo, onProgress: (Int, Long) -> Unit = { _, _ -> }): String =
        withContext(Dispatchers.IO) {
            val src = rootfsDir(d.id)
            if (!File(src, "bin").exists()) throw IllegalStateException("基础容器未就绪")
            val key = nextInstanceKey(d)
            val dest = rootfsDir(key)
            val need = instanceSize(d.id)
            if (freeSpace() < need) throw IllegalStateException("磁盘空间不足（需约 " + humanSize(need) + "，剩余 " + humanSize(freeSpace()) + "），请先清理空间")
            val tar = rootfsTar(d.id)
            try {
                dest.deleteDir()
                // 优先从“可用的基础 rootfs”复制(秒级、反映当前状态、不受本地 tar 坏/截断影响)；
                // 基础没 shell 才回退到解本地 tar。
                copyInto(src, dest)
                if (!shellPresent(dest) && tar.exists()) {
                    dest.deleteDir()
                    extractTarGz(tar, dest)
                    installNoaudit(dest); installCaBundle(key); provisionSystemEtc(key); provisionBusyboxApplets(key); installRootShim(key)
                }
                if (!shellPresent(dest)) {
                    android.util.Log.w("QContainer", "create $key 仍缺 shell: src=${shellPresent(src)} dest bin 数=${File(dest,"bin").listFiles()?.size}")
                    throw IllegalStateException("本地 rootfs 不完整（缺 shell）。请删掉该发行版基础容器后重新下载，再新建")
                }
                onProgress(100, 0L)
                key
            } catch (e: Throwable) {
                android.util.Log.w("QContainer", "create $key 异常: " + (e.message ?: e.javaClass.name))
                runCatching { dest.deleteDir() }
                throw e
            }
        }

    /** 重建某实例。返回原因（""=成功；非空=失败原因）。顺序：先本地保留软链复制（快/离线）→ 本地 tar 重解 → 重新下载 tar 重解。 */
    suspend fun recreateInstance(key: String, onProgress: (Int, Long) -> Unit = { _, _ -> }): String =
        withContext(Dispatchers.IO) {
            val dkey = instanceKeyOf(key)
            val info = distros.firstOrNull { it.id == dkey } ?: return@withContext "未知发行版: $dkey"
            val base = rootfsDir(dkey)
            if (!File(base, "bin").exists()) return@withContext "基础容器 $dkey 未就绪（bin 缺失）"
            val dest = rootfsDir(key)
            val tar = rootfsTar(dkey)
            val isBase = key == dkey   // 基础容器损坏 → 不自我拷贝（base 拷到已删的自己会坏），直接（重新）下载；这也会删掉坏 base 释放空间
            try {
                if (isBase) runCatching { tar.delete() }   // 基础“重新下载”=强制从源重下：删本地旧/坏 tar，避免拿旧的
                // 1) 副本：先本地保留软链/可执行位复制（快、离线）；基础容器跳过
                if (!isBase) {
                    dest.deleteDir()
                    copyInto(base, dest)
                    if (isUsable(key)) { onProgress(100, 0L); return@withContext "" }
                }
                // 2) （基础坏 / 副本复制失败）→ 本地 tar 重解
                if (tar.exists()) {
                    dest.deleteDir()
                    try {
                        extractTarGz(tar, dest); installNoaudit(dest); installCaBundle(dkey); provisionSystemEtc(dkey); provisionBusyboxApplets(dkey)
                        if (isUsable(key)) { onProgress(100, 0L); return@withContext "" }
                    } catch (e: Exception) { runCatching { dest.deleteDir() } }
                    runCatching { tar.delete() }
                }
                // 3) 再重新下载 tar → 重解（联网兜底，最可靠）
                if (fetchRootfsTar(info, onProgress)) {
                    dest.deleteDir()
                    try {
                        extractTarGz(tar, dest); installNoaudit(dest); installCaBundle(dkey); provisionSystemEtc(dkey); provisionBusyboxApplets(dkey)
                        if (isUsable(key)) { onProgress(100, 0L); return@withContext "" }
                    } catch (e: Exception) { runCatching { dest.deleteDir() } }
                }
                "三种方式都未能生成可用 shell（bin/sh、usr/bin/sh 均缺）；可试删除后重新下载基础容器"
            } catch (t: Throwable) {
                runCatching { dest.deleteDir() }
                "异常: " + (t.message ?: t.javaClass.simpleName)
            }
        }

    /** 实例是否可用（/bin/sh 能解析到）。 */
    /** 实例是否可用（shell 能解析到：/bin/sh 或 /usr/bin/sh；损坏的显示“重新复制”不让进）。 */
    /** 实例是否可用：必须有真正的 shell（/bin/sh 或 /usr/bin/sh，NOFOLLOW 不跟随软链到宿主机）。残缺 rootfs（缺 /bin/sh）→ 不可用、不让人进。 */
    fun isUsable(key: String): Boolean {
        val d = rootfsDir(key)
        fun nf(p: String) = runCatching { java.nio.file.Files.exists(d.toPath().resolve(p), java.nio.file.LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false)
        return nf("bin/sh") || nf("usr/bin/sh")
    }

    /** 容器所在分区剩余可用字节（供创建前磁盘空间检查）。 */
    fun freeSpace(): Long = runCatching {
        android.os.StatFs(app.filesDir.absolutePath).availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    /** 实例键对应的发行版类型："debian-2" → "debian"。 */
    fun instanceKeyOf(key: String): String = key.replace(Regex("-\\d+$"), "")

    /** 递归复制并保留符号链接/可执行位（rootfs 里 /bin/sh 等大量软链，普通 copyRecursively 会丢链导致 proot 起不来）。 */
    private fun copyInto(src: File, dest: File) {
        val s = src.toPath()
        val d = dest.toPath()
        if (java.nio.file.Files.isSymbolicLink(s)) {
            runCatching {
                val t = java.nio.file.Files.readSymbolicLink(s)
                java.nio.file.Files.deleteIfExists(d)
                java.nio.file.Files.createSymbolicLink(d, t)
            }
            return
        }
        if (src.isDirectory) {
            runCatching { d.toFile().mkdirs() }
            src.listFiles()?.forEach { runCatching { copyInto(it, File(dest, it.name)) } }   // 单个文件/软链失败不中断整体
        } else {
            runCatching {
                java.nio.file.Files.copy(s, d, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
                if (src.canExecute()) d.toFile().setExecutable(true, false)
            }
        }
    }

    /** 实例占用字节数（递归）。 */
    fun instanceSize(key: String): Long {
        val dir = rootfsDir(key)
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { if (it.isFile) total += it.length() }
        return total
    }

    fun humanSize(bytes: Long): String {
        if (bytes <= 0) return "0 MB"
        val units = arrayOf("B", "KB", "MB", "GB")
        var v = bytes.toDouble(); var u = 0
        while (v >= 1024 && u < units.size - 1) { v /= 1024; u++ }
        return "${if (u == 0) v.toLong() else String.format("%.1f", v)} ${units[u]}"
    }

    fun deleteInstance(key: String): Boolean { return rootfsDir(key).deleteDir() }

    /**
     * proot 运行时：targetSdk 已降到 28，允许从应用数据目录 execve，
     * 故把 Termux 的 proot + loader + 运行库从 assets 解压到 filesDir 后直接执行。
     * （Termux fork 带 seccomp SIGSYS 处理器，不会被 Android seccomp 杀掉）
     */
    private val prootFiles = arrayOf("proot", "loader", "loader32")

    private fun prootDir(): File = File(app.filesDir, "container/proot")

    /** proot 运行时三件套（可执行 + 64/32 loader）。 */
    private data class ProotRuntime(val exe: File, val loader: File, val loader32: File)

    /** 返回可用的 proot 运行时：优先 nativeLibraryDir（App 内唯一可 execve 的位置，be-root 的 uid 伪装依赖 loader 在此正常 exec），否则回退 filesDir。 */
    private fun prootRuntime(): ProotRuntime? {
        val nl = app.applicationInfo.nativeLibraryDir
        val e = File(nl, "libproot.so")
        val l = File(nl, "libproot-loader.so")
        val l32 = File(nl, "libproot-loader32.so")
        if (e.exists() && l.exists() && l32.exists()) return ProotRuntime(e, l, l32)
        val dir = ensureProotLegacy()
        if (dir.isEmpty()) return null
        return ProotRuntime(File(dir, "proot"), File(dir, "loader"), File(dir, "loader32"))
    }

    @Synchronized
    private fun ensureProotLegacy(): String {
        val dir = prootDir()
        val proot = File(dir, "proot")
        // 每次都覆盖：确保换新 proot 后老用户也能用到（之前旧 proot 残留会导致 uid 伪装失败）
        try {
            dir.mkdirs()
            for (name in prootFiles) {
                app.assets.open("proot/$name").use { ins -> File(dir, name).outputStream().use { ins.copyTo(it) } }
            }
        } catch (e: Exception) {
            if (!proot.exists()) return ""
        }
        File(dir, "proot").setExecutable(true, false)
        File(dir, "loader").setExecutable(true, false)
        File(dir, "loader32").setExecutable(true, false)
        return proot.absolutePath
    }

    /**
     * 用 stubbed 的 libaudit.so.1 覆盖 rootfs 里的同名库：shadow 的 groupadd/useradd 链接 libaudit，
     * proot 无 audit 接口 → audit_open()<0 → “Cannot open audit interface - aborting”。桩的 audit_open 返回有效 fd、
     * audit_log_* 返回成功，groupadd/useradd 就不再 abort。仅 deb/ubuntu（有 /etc/apt）；alpine 不用。每次进终端重跑可自愈（apt 升级了 libaudit1 也会被重新盖回去）。
     */
    private fun installNoaudit(rootfs: File): Boolean {
        if (!File(rootfs, "etc/apt").exists()) return false
        var ok = false
        val candidates = listOf(
            "usr/lib/aarch64-linux-gnu/libaudit.so.1",
            "lib/aarch64-linux-gnu/libaudit.so.1"
        )
        for (rel in candidates) {
            val target = File(rootfs, rel)
            if (target.isDirectory) continue
            if (!target.exists() && target.parentFile?.exists() != true) continue
            try {
                if (target.exists()) target.delete()
                app.assets.open("noaudit/libaudit.so.1").use { ins -> target.outputStream().use { ins.copyTo(it) } }
                ok = true
            } catch (e: Exception) { }
        }
        return ok
    }

    /** 下载 + 解压某发行版 rootfs。onProgress 0..100（IO 线程回调，调用方需切主线程更新 UI）。返回是否成功。 */
    /** 下载（代理回退 + 校验）某发行版 rootfs tar.gz 到可持久化的 rootfsTar(id)。先写 .part，完整+校验通过才原子改名成正式 tar（半截下载不会被误当正式文件）。成功返回 true。 */
    private suspend fun fetchRootfsTar(info: DistroInfo, onProgress: (Int, Long) -> Unit): Boolean {
        val tgz = rootfsTar(info.id)
        tgz.parentFile?.mkdirs()
        val part = File(tgz.parentFile, tgz.name + ".part")
        for (prefix in proxyPrefixes) {
            try {
                val conn = URL(prefix + rawBase + info.file).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 60000
                conn.setRequestProperty("Accept-Encoding", "identity")
                conn.connect()
                if (conn.responseCode != 200) continue
                val total = conn.contentLengthLong
                conn.inputStream.use { ins ->
                    part.outputStream().use { os ->
                        val buf = ByteArray(65536)
                        var done = 0L
                        var lastReportT = System.currentTimeMillis()
                        var lastReportDone = 0L
                        var speed = 0L
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastReportT >= 250) {
                                val dt = now - lastReportT
                                if (dt > 0) speed = (done - lastReportDone) * 1000L / dt
                                lastReportT = now; lastReportDone = done
                            }
                            val p = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                            onProgress(p, speed)
                        }
                    }
                }
                val expected = fetchSha256(prefix, info.file)
                if (expected != null && sha256Hex(part) != expected) {
                    runCatching { part.delete() }
                    continue
                }
                // 完整 + 校验通过 → 原子改名成正式 tar
                runCatching { tgz.delete() }
                if (!part.renameTo(tgz)) {
                    part.copyTo(tgz, overwrite = true)
                    runCatching { part.delete() }
                }
                return true
            } catch (e: Exception) {
                runCatching { part.delete() }
            }
        }
        return false
    }

    suspend fun downloadAndExtract(info: DistroInfo, onProgress: (Int, Long) -> Unit): Boolean =
        withContext(Dispatchers.IO) {
            val tgz = rootfsTar(info.id)
            var ok = false
            // 最多两次：已有坏 tar（解包失败）会被删掉、下一轮重新下载，一次点就能自愈
            for (attempt in 1..2) {
                if (!tgz.exists()) ok = fetchRootfsTar(info, onProgress) else ok = true
                if (!ok) break
                val dest = rootfsDir(info.id)
                try {
                    dest.deleteDir()
                    extractTarGz(tgz, dest)
                    installNoaudit(dest)
                    installCaBundle(info.id)
                    ensureFakeroot(info.id)
                    provisionSystemEtc(info.id)
                    provisionBusyboxApplets(info.id)
                    ok = File(dest, "bin").exists()
                    if (ok) break
                } catch (e: Exception) {
                    // tar 损坏/不完整 → 删掉（下一轮重下）；不崩
                    runCatching { dest.deleteDir() }
                    runCatching { tgz.delete() }
                    ok = false
                }
            }
            ok
        }

    /** 下载某 rootfs 文件的 SHA256（rootfs 仓库需发布 <file>.sha256；取首个 64 位十六进制）。不可用返回 null。 */
    private fun fetchSha256(prefix: String, file: String): String? {
        return try {
            val conn = URL(prefix + rawBase + file + ".sha256").openConnection() as HttpURLConnection
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.connect()
            if (conn.responseCode != 200) return null
            conn.inputStream.bufferedReader().readText().trim().split(Regex("\\s+")).firstOrNull()?.take(64)?.lowercase()
        } catch (e: Exception) { null }
    }

    /** 计算文件 SHA256（十六进制小写）。 */
    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(65536)
            while (true) { val n = ins.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 起一个 proot shell。返回 Process 或失败原因（以 "!" 开头）供界面提示。 */
    fun launchShell(info: DistroInfo): Any {
        val rt = prootRuntime() ?: return "!proot 运行时缺失（nativeLibraryDir 无 libproot.so）"
        val proot = rt.exe.absolutePath
        val rootfs = rootfsDir(info.id)
        if (!File(rootfs, "bin").exists()) return "!rootfs 未就绪，请先重新下载"
        installCaBundle(info.id)
        val tmpDir = File(app.filesDir, "container/proot-tmp").apply { mkdirs() }
        return try {
            ProcessBuilder(
                proot, "-0", "--kill-on-exit", "-r", rootfs.absolutePath,
                "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/system",
                "-w", "/", "--link2symlink", "/bin/sh"
            ).apply {
                val env = environment()
                env["LD_LIBRARY_PATH"] = "/system/lib64:/system/lib"
                env["PROOT_LOADER"] = rt.loader.absolutePath
                env["PROOT_LOADER_32"] = rt.loader32.absolutePath
                env["PROOT_TMP_DIR"] = tmpDir.absolutePath
                env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
                env["HOME"] = "/root"
            }.start()
        } catch (e: Exception) {
            "!启动失败: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * 起容器内 sshd（root 管道 proot）：装 openssh-server + 配 authorized_keys/hostkey + exec sshd。
     * 返回持久 Process（调用方持有；断开时 kill）。失败返回字符串。
     */
    fun launchSshd(id: String, pubkey: String, port: Int): Any {
        val rt = prootRuntime() ?: return "!proot 运行时缺失（nativeLibraryDir 无 libproot.so）"
        val proot = rt.exe.absolutePath
        val rootfs = rootfsDir(id)
        if (!File(rootfs, "bin").exists()) return "!rootfs 未就绪，请先重新下载"
        installCaBundle(id)
        val tmpDir = File(app.filesDir, "container/proot-tmp").apply { mkdirs() }
        val pub = pubkey.replace("\n", "").replace("\r", "").replace("\t", "").trim().replace("\"", "")
        val isDeb = isDebType(id)
        val install = if (isDeb) {
            "apt-get update -y >/dev/null 2>&1; DEBIAN_FRONTEND=noninteractive apt-get install -y -o Acquire::http::Pipeline-Depth=0 -o Acquire::PDiffs=false openssh-server >/dev/null 2>&1"
        } else {
            "apk add --no-cache openssh-server >/dev/null 2>&1 || apk add --no-cache openssh >/dev/null 2>&1"
        }
        // 若引导里设置过 SSH 登录密码（drop-in 文件存在）则启用密码登录，否则仅公钥
        val pwEnabled = File(rootfs, "etc/ssh/sshd_config.d/qiyu_password.conf").exists()
        val authOpts = if (pwEnabled) "-o \"PermitRootLogin yes\" -o \"PasswordAuthentication yes\""
            else "-o \"PermitRootLogin prohibit-password\" -o \"PasswordAuthentication no\""
        val script = """
            if ! command -v /usr/sbin/sshd >/dev/null 2>&1; then $install; fi
            mkdir -p /root/.ssh /var/empty /run/sshd /etc/ssh
            grep -q "^sshd:" /etc/passwd || echo "sshd:x:101:101:sshd:/run/sshd:/usr/sbin/nologin" >> /etc/passwd
            grep -q "^sshd:" /etc/group  || echo "sshd:x:101:" >> /etc/group
            echo "$pub" >> /root/.ssh/authorized_keys
            chmod 700 /root/.ssh; chmod 600 /root/.ssh/authorized_keys
            # 主配置缺失（新版 Debian sshd_config 可能是符号链接/分离，rootfs 里可能没有）就写一份
            [ -f /etc/ssh/sshd_config ] || cat > /etc/ssh/sshd_config <<'SSHCFG'
Include /etc/ssh/sshd_config.d/*.conf
Port $port
ListenAddress 0.0.0.0
PermitRootLogin prohibit-password
PubkeyAuthentication yes
PasswordAuthentication no
UsePAM no
SSHCFG
            ssh-keygen -A 2>/dev/null
            echo "SETUP_OK 启动 sshd（-D -e 前台 + 日志转 stderr）"
            exec /usr/sbin/sshd -D -e -p $port -o "ListenAddress 0.0.0.0" $authOpts -o "PubkeyAuthentication yes" -o "UsePAM no" -o "HostKey /etc/ssh/ssh_host_ed25519_key" -o "HostKey /etc/ssh/ssh_host_rsa_key" -o "HostKey /etc/ssh/ssh_host_ecdsa_key"
        """.trimIndent()
        return try {
            ProcessBuilder(
                proot, "-0", "--kill-on-exit", "-r", rootfs.absolutePath,
                "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/system",
                "-w", "/", "--link2symlink",
                "/bin/sh", "-c", script
            ).apply {
                val env = environment()
                env["LD_LIBRARY_PATH"] = "/system/lib64:/system/lib"
                env["PROOT_LOADER"] = rt.loader.absolutePath
                env["PROOT_LOADER_32"] = rt.loader32.absolutePath
                env["PROOT_TMP_DIR"] = tmpDir.absolutePath
                env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
                env["HOME"] = "/root"
                redirectErrorStream(true)
            }.start()
        } catch (e: Exception) {
            "!启动 sshd 失败: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * 设置容器 root 的 SSH 登录密码：chpasswd 写 /etc/shadow + 写 drop-in 启用密码登录。
     * 在 IO 线程调用（阻塞等待）。rootfs 未就绪返回 false。
     */
    fun applySshPassword(id: String, password: String): Boolean {
        val rt = prootRuntime() ?: return false
        val proot = rt.exe.absolutePath
        val rootfs = rootfsDir(id)
        if (!File(rootfs, "bin").exists()) return false
        val tmpDir = File(app.filesDir, "container/proot-tmp").apply { mkdirs() }
        val script = """
            echo "root:${'$'}ROOTPW" | chpasswd 2>/dev/null
            mkdir -p /etc/ssh/sshd_config.d
            { echo "PasswordAuthentication yes"; echo "PermitRootLogin yes"; } > /etc/ssh/sshd_config.d/qiyu_password.conf
            chmod 644 /etc/ssh/sshd_config.d/qiyu_password.conf 2>/dev/null
        """.trimIndent()
        return try {
            val p = ProcessBuilder(
                proot, "-0", "--kill-on-exit", "-r", rootfs.absolutePath,
                "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/system",
                "-w", "/", "--link2symlink",
                "/bin/sh", "-c", script
            ).apply {
                val env = environment()
                env["LD_LIBRARY_PATH"] = "/system/lib64:/system/lib"
                env["PROOT_LOADER"] = rt.loader.absolutePath
                env["PROOT_LOADER_32"] = rt.loader32.absolutePath
                env["PROOT_TMP_DIR"] = tmpDir.absolutePath
                env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
                env["HOME"] = "/root"
                env["ROOTPW"] = password
                redirectErrorStream(true)
            }.start()
            p.waitFor() == 0
        } catch (e: Exception) {
            false
        }
    }

    /** 容器包管理器源→国内镜像基础 URL（https；CA 证书由 installCaBundle 放进 rootfs 才能验证）；key 为 onboarding 里的 mirror。 */
    fun mirrorBase(key: String): String = when (key) {
        "aliyun" -> "https://mirrors.aliyun.com"
        "tsinghua" -> "https://mirrors.tuna.tsinghua.edu.cn"
        "ustc" -> "https://mirrors.ustc.edu.cn"
        else -> ""
    }

    /**
     * 把已解出的 rootfs 的包源（/etc/apk 的 repositories、/etc/apt 的 sources.list 及 .list.d）改写到所选国内镜像。
     * 直接改磁盘上的文件（不解 proot）；保留原 codename/路径，只替换官方 host。official 不改动。
     */
    fun applyMirror(id: String, mirrorKey: String) {
        var base = mirrorBase(mirrorKey)
        if (base.isEmpty()) return
        // alpine 的 aarch64 国内镜像覆盖不全（tsinghua 常 404/抖动、ustc 403）→ 固定用 aliyun aarch64，不随用户选的镜像走
        // 用 http://（非 https）：proot 容器里 apk 做 HTTPS/TLS 常报 "temporary error"，http 直接拉最稳（aliyun/dl-cdn http 都 200）
        if (!isDebType(id)) base = "http://mirrors.aliyun.com"
        val dir = rootfsDir(id)
        val official = listOf(
            "http://dl-cdn.alpinelinux.org", "https://dl-cdn.alpinelinux.org",
            "http://deb.debian.org", "https://deb.debian.org",
            "http://security.debian.org", "https://security.debian.org",
            "http://archive.ubuntu.com", "https://archive.ubuntu.com",
            "http://security.ubuntu.com", "https://security.ubuntu.com",
            "http://mirrors.aliyun.com", "https://mirrors.aliyun.com",
            "http://mirrors.tuna.tsinghua.edu.cn", "https://mirrors.tuna.tsinghua.edu.cn",
            "http://mirrors.ustc.edu.cn", "https://mirrors.ustc.edu.cn"
        )
        fun rw(content: String): String {
            var c = content
            for (h in official) c = c.replace(h, base)
            return c
        }
        try {
            val apk = File(dir, "etc/apk/repositories")
            if (apk.exists()) apk.writeText(rw(apk.readText()))
            val apt = File(dir, "etc/apt/sources.list")
            if (apt.exists()) apt.writeText(rw(apt.readText()))
            File(dir, "etc/apt/sources.list.d").listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".list")) f.writeText(rw(f.readText()))
            }
        } catch (e: Exception) {
        }
    }

    /**
     * 把内置 CA 证书包（assets/ca/ca-bundle.crt）写进 rootfs 的 openssl 默认位置，
     * 让容器内 apt-https / apk 能验证 HTTPS。host 侧直接写文件，不解 proot。已存在且非空则跳过。
     */
    fun installCaBundle(id: String) {
        val rootfs = rootfsDir(id)
        if (!rootfs.exists()) return
        try {
            val ca = app.assets.open("ca/ca-bundle.crt").use { it.readBytes() }
            if (ca.size < 1000) return
            val cdir = File(rootfs, "etc/ssl/certs").apply { mkdirs() }
            File(rootfs, "etc/ssl").mkdirs()
            // Debian/Ubuntu openssl 默认 CAfile
            File(cdir, "ca-certificates.crt").writeBytes(ca)
            // Alpine / 通用 openssl 默认
            File(cdir, "ca-bundle.crt").writeBytes(ca)
            File(rootfs, "etc/ssl/cert.pem").writeBytes(ca)
        } catch (e: Exception) {
        }
    }

    /**
     * 给 alpine（非 deb）注入 uid=0 伪装：把 aarch64 musl 的 qiyu-rootshim.so 写进 rootfs/usr/lib/，
     * 并把 /usr/local/bin/fakeroot 改成“LD_PRELOAD shim”的 wrapper。proot 拿不到真 root，
     * 用符号替换把 getuid/euid/gid/pwnam 伪装成 root，让 id/whoami/apk 以为自己是 root（同 debian 的 fakeroot-tcp 效果，但不需要守护进程/SYSV）。
     */
    fun installRootShim(id: String) {
        if (isDebType(id)) return
        val rootfs = rootfsDir(id)
        if (!rootfs.exists()) return
        runCatching {
            val so = File(rootfs, "usr/lib"); so.mkdirs()
            val soFile = File(so, "qiyu-rootshim.so")
            app.assets.open("rootshim/qiyu-rootshim.so").use { ins -> soFile.outputStream().use { ins.copyTo(it) } }
            runCatching { soFile.setExecutable(true, false) }
            File(rootfs, "usr/local/bin").mkdirs()
            val fr = File(rootfs, "usr/local/bin/fakeroot")
            fr.writeText("#!/bin/sh\nexport LD_PRELOAD=/usr/lib/qiyu-rootshim.so\nexec \"\$@\"\n")
            runCatching { fr.setExecutable(true, false) }
        }
    }

    /**
     * 给 deb(Ubuntu/Debian) 容器建 /etc/ld.so.cache：rootfs 构建时没跑 ldconfig，多架构库在 /usr/lib/aarch64-linux-gnu
     * （loader 默认只搜 /lib、/usr/lib）→ id/apt 等报“cannot open shared object file”。有缓存则跳过（幂等/快）。
     */
    fun provisionLdconfig(id: String) {
        if (!isDebType(id)) return
        val rootfs = rootfsDir(id)
        if (File(rootfs, "etc/ld.so.cache").exists()) return
        val rt = prootRuntime() ?: return
        val tmpDir = File(app.filesDir, "container/proot-tmp").apply { mkdirs() }
        runCatching {
            val p = ProcessBuilder(
                rt.exe.absolutePath, "-0", "--kill-on-exit", "-r", rootfs.absolutePath,
                "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/system", "-w", "/", "--link2symlink",
                "/sbin/ldconfig"
            ).apply {
                val env = environment()
                env["LD_LIBRARY_PATH"] = "/system/lib64:/system/lib:/usr/local/lib/aarch64-linux-gnu:/usr/lib/aarch64-linux-gnu:/lib/aarch64-linux-gnu:/usr/local/lib:/usr/lib:/lib"
                env["PROOT_LOADER"] = rt.loader.absolutePath
                env["PROOT_LOADER_32"] = rt.loader32.absolutePath
                env["PROOT_TMP_DIR"] = tmpDir.absolutePath
                env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
                redirectErrorStream(true)
            }.start()
            if (!p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) runCatching { p.destroyForcibly() }
        }
    }

    /** 容器内更新包索引：deb=apt-get update，apk=apk update。best-effort（离线/超时返回 false）。 */
    fun quickUpdate(id: String): Boolean {
        val rt = prootRuntime() ?: return false
        val proot = rt.exe.absolutePath
        val rootfs = rootfsDir(id)
        if (!File(rootfs, "bin").exists()) return false
        val tmpDir = File(app.filesDir, "container/proot-tmp").apply { mkdirs() }
        // 只刷新包索引（依赖你在终端里手动 apt-get install）；best-effort
        val cmd = if (isDebType(id)) "apt-get update -y" else "apk update"
        return try {
            val p = ProcessBuilder(
                proot, "-0", "--kill-on-exit", "-r", rootfs.absolutePath,
                "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/system",
                "-w", "/", "--link2symlink",
                "/bin/sh", "-c", cmd
            ).apply {
                val env = environment()
                env["LD_LIBRARY_PATH"] = "/system/lib64:/system/lib"
                env["PROOT_LOADER"] = rt.loader.absolutePath
                env["PROOT_LOADER_32"] = rt.loader32.absolutePath
                env["PROOT_TMP_DIR"] = tmpDir.absolutePath
                env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
                env["HOME"] = "/root"
                env["SSL_CERT_FILE"] = "/etc/ssl/certs/ca-bundle.crt"
                redirectErrorStream(true)
            }.start()
            p.waitFor() == 0
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 把 fakeroot + libfakeroot 解进 rootfs，并给 apt/apt-get 套上 fakeroot-tcp（proot 非 root 也能装包）。
     * proot -0 在这类设备上不真给 uid=0，dpkg 的 geteuid() 仍非 0 → apt 报"requires superuser"；
     * fakeroot-tcp 用 LD_PRELOAD 把 geteuid/setuid 骗成 0，绕开该限制。idempotent（marker）；best-effort（需联网）。
     * 仅 deb（debian/ubuntu）；alpine 走 apk，另行处理。
     */
    fun ensureFakeroot(id: String): Boolean {
        if (!isDebType(id)) return true
        val rt = prootRuntime() ?: return false
        val proot = rt.exe.absolutePath
        val rootfs = rootfsDir(id)
        if (!File(rootfs, "bin").exists()) return false
        if (File(rootfs, ".qiyu-fakeroot3-ok").exists()) return true
        installCaBundle(id)
        val tmpDir = File(app.filesDir, "container/proot-tmp").apply { mkdirs() }
        val script = """
            set -e
            cd /
            if [ ! -x /usr/local/bin/fakeroot ]; then
                apt-get update -y >/dev/null 2>&1 || true
                apt-get download fakeroot libfakeroot
                dpkg -x /fakeroot_*.deb /
                dpkg -x /libfakeroot_*.deb /
                rm -f /fakeroot_*.deb /libfakeroot_*.deb
            fi
            mkdir -p /usr/local/bin
            cat > /usr/local/bin/fakeroot <<'QF'
            #!/bin/sh
            exec /usr/bin/fakeroot-tcp "$@"
            QF
            # 整条 shell 已由 app 套 fakeroot(FAKEROOTKEY 已设)；再包一层 apt/apt-get/dpkg 会 fakeroot 套 fakeroot →
            # "nested operation not yet supported" 报错。删掉这些旧包装(已有容器也清)，命令直接走 /usr/bin 即可。
            rm -f /usr/local/bin/apt /usr/local/bin/apt-get /usr/local/bin/dpkg
            chmod +x /usr/local/bin/fakeroot
            touch /.qiyu-fakeroot3-ok
        """.trimIndent()
        return try {
            val p = ProcessBuilder(
                proot, "-0", "--kill-on-exit", "-r", rootfs.absolutePath,
                "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/system",
                "-w", "/", "--link2symlink",
                "/bin/sh", "-c", script
            ).apply {
                val env = environment()
                env["LD_LIBRARY_PATH"] = "/system/lib64:/system/lib"
                env["PROOT_LOADER"] = rt.loader.absolutePath
                env["PROOT_LOADER_32"] = rt.loader32.absolutePath
                env["PROOT_TMP_DIR"] = tmpDir.absolutePath
                env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
                env["HOME"] = "/root"
                env["SSL_CERT_FILE"] = "/etc/ssl/certs/ca-bundle.crt"
                redirectErrorStream(true)
            }.start()
            val done = p.waitFor(150, java.util.concurrent.TimeUnit.SECONDS)
            if (!done) p.destroyForcibly()
            File(rootfs, ".qiyu-fakeroot3-ok").exists()
        } catch (e: Exception) {
            false
        }
    }

    /** 非阻塞入口（UI 侧调用）：切到 IO 线程跑 ensureFakeroot，避免主线程 ANR。 */
    suspend fun ensureFakerootAsync(id: String): Boolean = withContext(Dispatchers.IO) { ensureFakeroot(id) }
    suspend fun provisionLdconfigAsync(id: String) = withContext(Dispatchers.IO) { provisionLdconfig(id) }

    /**
     * 补全 /etc 系统组（幂等）：旧 rootfs 只有 root 且无 gshadow/shadow，passwd 包 postinst 会 groupadd shadow
     * （proot 无 audit 接口 → abort → GID 42 冲突 → dpkg error）。这里确保 shadow:x:42 在 /etc/group、
     * 并补齐 gshadow/shadow/nobody，让 apt upgrade 跑通。marker 幂等；对已有容器（未重下 rootfs）也能自愈。
     */
    fun provisionSystemEtc(id: String): Boolean {
        val rt = prootRuntime() ?: return false
        val proot = rt.exe.absolutePath
        val rootfs = rootfsDir(id)
        if (!File(rootfs, "bin").exists()) return false
        installNoaudit(rootfs)
        if (File(rootfs, ".qiyu-etc-ok").exists()) return true
        val tmpDir = File(app.filesDir, "container/proot-tmp").apply { mkdirs() }
        val script = """
            set -e
            grep -qE '^shadow:.*:42:' /etc/group || echo 'shadow:x:42:' >> /etc/group
            [ -f /etc/gshadow ] || awk -F: '{print $1":*::"}' /etc/group > /etc/gshadow
            [ -f /etc/shadow ]  || awk -F: '{print $1":!:0:0:99999:7:::"}' /etc/passwd > /etc/shadow
            grep -qE '^nobody:' /etc/passwd || echo 'nobody:x:65534:65534:nobody:/nonexistent:/usr/sbin/nologin' >> /etc/passwd
            touch /.qiyu-etc-ok
        """.trimIndent()
        return try {
            val p = ProcessBuilder(
                proot, "-0", "--kill-on-exit", "-r", rootfs.absolutePath,
                "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/system",
                "-w", "/", "--link2symlink",
                "/bin/sh", "-c", script
            ).apply {
                val env = environment()
                env["LD_LIBRARY_PATH"] = "/system/lib64:/system/lib"
                env["PROOT_LOADER"] = rt.loader.absolutePath
                env["PROOT_LOADER_32"] = rt.loader32.absolutePath
                env["PROOT_TMP_DIR"] = tmpDir.absolutePath
                env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
                env["HOME"] = "/root"
                env["SSL_CERT_FILE"] = "/etc/ssl/certs/ca-bundle.crt"
                redirectErrorStream(true)
            }.start()
            val done = p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)
            if (!done) p.destroyForcibly()
            File(rootfs, ".qiyu-etc-ok").exists()
        } catch (e: Exception) {
            false
        }
    }

    suspend fun provisionSystemEtcAsync(id: String): Boolean = withContext(Dispatchers.IO) { provisionSystemEtc(id) }

    /** alpine(busybox) 缺 /bin/sh 时，跑一次 busybox --install -s 生成 applet 软链（含 /bin/sh）。幂等（已有 /bin/sh 直接跳过）。 */
    fun provisionBusyboxApplets(id: String): Boolean {
        val rootfs = rootfsDir(id)
        val bb = File(rootfs, "bin/busybox")
        if (!bb.exists()) return false          // 非 busybox
        // 1) qiyu tar 里 /bin/busybox 常是 0600（无 +x）→ proot 无法 exec → 先补可执行位（纯文件操作）
        runCatching { bb.setExecutable(true, false) }
        // 2) 直接建 /bin/sh → busybox 软链（不依赖 proot），保证 shell 能起
        val shPath = rootfs.toPath().resolve("bin/sh")
        runCatching {
            if (!java.nio.file.Files.exists(shPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                java.nio.file.Files.createSymbolicLink(shPath, java.nio.file.Paths.get("busybox"))
            }
        }
        fun shellOk() = runCatching { java.nio.file.Files.exists(shPath, java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
            java.nio.file.Files.exists(rootfs.toPath().resolve("usr/bin/sh"), java.nio.file.LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false)
        // 3) shell 已可用且已装过全部 applet → 幂等退出
        if (File(rootfs, ".qiyu-bb-ok").exists() || (!runCatching { !File(rootfs, "bin/ls").exists() && !File(rootfs, "usr/bin/ls").exists() }.getOrDefault(true))) {
            return shellOk()
        }
        // 4) proot 跑 busybox --install 生成全部 applet 软链（ls/cat/apk…）
        val rt = prootRuntime() ?: return shellOk()
        val tmpDir = File(app.filesDir, "container/proot-tmp").apply { mkdirs() }
        val installCmd = "/bin/busybox --install -s /bin; /bin/busybox --install -s /usr/bin; /bin/busybox --install -s /sbin; /bin/busybox --install -s /usr/sbin"
        return try {
            val p = ProcessBuilder(
                rt.exe.absolutePath, "-0", "--kill-on-exit", "-r", rootfs.absolutePath,
                "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/system",
                "-w", "/", "--link2symlink",
                "/bin/busybox", "sh", "-c", installCmd
            ).apply {
                val env = environment()
                env["LD_LIBRARY_PATH"] = "/system/lib64:/system/lib"
                env["PROOT_LOADER"] = rt.loader.absolutePath
                env["PROOT_LOADER_32"] = rt.loader32.absolutePath
                env["PROOT_TMP_DIR"] = tmpDir.absolutePath
                env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
                env["HOME"] = "/root"
                redirectErrorStream(true)
            }.start()
            val done = p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)
            if (!done) p.destroyForcibly()
            val ok = shellOk()
            if (ok) runCatching { File(rootfs, ".qiyu-bb-ok").createNewFile() }
            ok
        } catch (e: Exception) {
            shellOk()
        }
    }

    /**
     * 给 alpine（非 deb）写动态提示符（不写死）：root→#、非 root→$。
     *  alpine 的 busybox 不支持 shell 提示符转义(反斜杠-u/@/h/w 序列)，会显示字面，所以用 shell 变量 $USER/$(hostname)。
     *  写到独立的 /etc/profile.d/qiyu-prompt.sh（被 alpine /etc/profile 的 profile.d 循环自动 source，不破坏原 profile 的 PATH/locale）。
     *  由 app 写，已有容器进一次即自愈，幂等。
     */
    fun provisionShellPrompt(id: String) {
        if (isDebType(id)) return
        val p = File(rootfsDir(id), "etc/profile")
        runCatching {
            p.parentFile?.mkdirs()
            val d = '$'   // 字面美元
            val q = '"'   // shell 双引号
            val bs = "\\"  // 单反斜杠（非 root 分支的 \$ 字面美元）
            val prompt =
                "if [ " + q + d + "(id -u 2>/dev/null)" + q + " = " + q + "0" + q + " ]; then " +
                "export PS1=" + q + d + "USER@$(hostname)# " + q + "; else " +
                "export PS1=" + q + d + "USER@$(hostname)" + bs + d + " " + q + "; fi"
            val content = StringBuilder()
                .append("# /etc/profile — Qiyu: 基础环境 + profile.d + 动态提示符(root→#)\n")
                .append("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n")
                .append("export PATH\n")
                .append("if [ -d /etc/profile.d ]; then\n")
                .append("  for i in /etc/profile.d/*.sh; do [ -r ").append(q).append(d).append("i").append(q).append(" ] && . ").append(q).append(d).append("i").append(q).append("; done\n")
                .append("fi\n")
                .append(prompt)
                .append("\n")
                .toString()
            if (p.exists() && p.readText() == content) return
            p.writeText(content)
        }
    }

    /** 写可靠 DNS 到容器 /etc/resolv.conf（兜底；proot 已 bind 宿主 /etc/resolv.conf，宿主缺失/空时用这个），否则 apk/apt 解不了镜像域名。幂等。 */    fun provisionDns(id: String) {
        runCatching {
            val etc = File(rootfsDir(id), "etc")
            if (!etc.exists()) return
            val rc = File(etc, "resolv.conf")
            val cur = if (rc.exists()) rc.readText().trim() else ""
            if (cur.contains("nameserver")) return   // 已有 DNS 就不动
            rc.writeText("nameserver 223.5.5.5\nnameserver 119.29.29.29\nnameserver 8.8.8.8\n")
        }
    }

    /** 供真 PTY 终端（com.termux TerminalSession）调用：proot 可执行路径 + 参数 + 环境。 */
    /** 确保容器 /etc/passwd、/etc/group 有 uid-0 的 root 记录（否则提示符用户名显示 "I have no name!"）。纯文件操作、幂等。 */
    private fun ensureRootPasswd(id: String) {
        runCatching {
            val etc = File(rootfsDir(id), "etc")
            if (!etc.exists()) return
            val pw = File(etc, "passwd")
            if (pw.exists()) {
                val txt = pw.readText()
                if (txt.lines().none { it.startsWith("root:") }) {
                    pw.appendText((if (txt.isEmpty() || txt.endsWith("\n")) "" else "\n") + "root:x:0:0:root:/root:/bin/sh\n")
                }
            }
            val gr = File(etc, "group")
            if (gr.exists()) {
                val txt = gr.readText()
                if (txt.lines().none { it.startsWith("root:") }) {
                    gr.appendText((if (txt.isEmpty() || txt.endsWith("\n")) "" else "\n") + "root:x:0:\n")
                }
            }
        }
    }

    fun ptyCommand(id: String): Triple<String, Array<String>, Array<String>> {
        val rt = prootRuntime() ?: return Triple("", arrayOf(), arrayOf())
        val proot = rt.exe.absolutePath
        installCaBundle(id)
        installNoaudit(rootfsDir(id))
        ensureRootPasswd(id)
        provisionDns(id)   // 写容器 /etc/resolv.conf 兜底 DNS，apk/apt 才能解镜像域名
        installRootShim(id)   // alpine: 写 qiyu-rootshim.so + /usr/local/bin/fakeroot(LD_PRELOAD shim) → id 显示 root
        provisionShellPrompt(id)   // alpine: 写动态提示符（uid=0 → #），覆盖 tar 里写死的 $
        val rootfs = rootfsDir(id).absolutePath
        val tmpDir = File(app.filesDir, "container/proot-tmp").apply { mkdirs() }
        // 优先用 bash：其 \w 会把 $HOME 缩写成 ~（提示符 root@host:~/dir#，对齐 Termux）；无 bash 再退 sh
        val shellPath = when {
            File(rootfs, "usr/bin/bash").exists() -> "/usr/bin/bash"
            File(rootfs, "bin/bash").exists() -> "/bin/bash"
            else -> "/bin/sh"
        }
        // 让整条 shell 跑在 uid=0 伪装下：/usr/local/bin/fakeroot 存在就套。
        //  - Debian/Ubuntu：fakeroot-tcp（真实可用）
        //  - Alpine：installRootShim 写成的 LD_PRELOAD shim wrapper（符号替换 getuid→0，无守护进程/SYSV，proot 下稳）
        val frDeb = File(rootfs, "usr/local/bin/fakeroot")
        val cmd: Array<String> = if (frDeb.exists()) arrayOf("/usr/local/bin/fakeroot", shellPath, "-l") else arrayOf(shellPath, "-l")
        val args = arrayOf(
            "-0", "-r", rootfs,
            "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/system",
            "-w", "/", "--link2symlink",
            *cmd,
        )
        val env = arrayOf(
            "LD_LIBRARY_PATH=/system/lib64:/system/lib:/usr/local/lib/aarch64-linux-gnu:/usr/lib/aarch64-linux-gnu:/lib/aarch64-linux-gnu:/usr/local/lib:/usr/lib:/lib",
            "PROOT_LOADER=" + rt.loader.absolutePath,
            "PROOT_LOADER_32=" + rt.loader32.absolutePath,
            "PROOT_TMP_DIR=$tmpDir",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "HOME=/root",
            "USER=root",
            "LOGNAME=root",
            "PS1=root@\\h:\\w\\$ ",
            "TERM=xterm-256color",
            "SSL_CERT_FILE=/etc/ssl/certs/ca-bundle.crt",
        )
        // proot 伪装 root（-0）下，apt 默认会降权到 _apt 用户再跑 dpkg → dpkg 报"需要 superuser"；
        // 写 apt 配置：root 沙箱（proot 里不降权到 _apt，避免 dpkg“requires superuser”）+ 关管道/pdiffs（proot 下会卡）。
        // 写 .d 文件 + 追到主 apt.conf 末尾（last-wins），保证 apt 与 apt-get 都吃到。
        if (isDebType(id)) {
            val cdir = File(rootfsDir(id), "etc/apt/apt.conf.d").apply { mkdirs() }
            File(cdir, "99proot").writeText(
                "APT::Sandbox::User \"root\";\n" +
                    "Acquire::http::Pipeline-Depth \"0\";\n" +
                    "Acquire::PDiffs \"false\";\n"
            )
            val main = File(rootfsDir(id), "etc/apt/apt.conf")
            if (main.exists()) {
                val t = main.readText()
                if (!t.contains("APT::Sandbox::User")) main.appendText("APT::Sandbox::User \"root\";\n")
            }
        }
        return Triple(proot, args, env)
    }

    /** 实例键 → 所属发行版（基础/副本都归到基础类型；custom 归到 importOnly 项）。 */
    fun distroInfoOf(key: String): DistroInfo? = distros.firstOrNull { it.id == instanceKeyOf(key) }

    /** 列出所有容器实例：(键, 显示名)。供 AI 选择目标容器。 */
    fun listContainers(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        for (d in distros)
            for (k in instancesOf(d))
                out.add(k to containerName(k).ifEmpty { k })
        return out
    }

    /** AI 工作目录（容器内路径）：AI 交付/创建的文件默认落这里。 */
    fun workDir(): String = "/workspace"

    /** 确保容器工作目录存在（宿主上就是 rootfsDir/key/workspace）。 */
    fun ensureWorkDir(key: String) { File(rootfsDir(key), "workspace").mkdirs() }

    /**
     * 在容器内非交互执行一条 shell 命令并捕获输出（供 AI 等调用）。同 ptyCommand 的 provisioning（ca/DNS/apt/root 伪装）。
     * 返回带 [exit N] 的输出（超 6000 字符只保留尾部）；proot/容器不可用时返回 "!..." 提示。
     */
    fun runCommandInContainer(key: String, command: String, timeoutSec: Int = 90): String {
        val rt = prootRuntime() ?: return "!proot 运行时缺失"
        val rootfs = rootfsDir(key)
        if (!File(rootfs, "bin").exists()) return "!容器 rootfs 未就绪"
        installCaBundle(key); installNoaudit(rootfs); ensureRootPasswd(key); provisionDns(key); installRootShim(key)
        val tmpDir = File(app.filesDir, "container/proot-tmp").apply { mkdirs() }
        val shellPath = when {
            File(rootfs, "usr/bin/bash").exists() -> "/usr/bin/bash"
            File(rootfs, "bin/bash").exists() -> "/bin/bash"
            else -> "/bin/sh"
        }
        val frDeb = File(rootfs, "usr/local/bin/fakeroot")
        val cmd: Array<String> = if (frDeb.exists()) arrayOf("/usr/local/bin/fakeroot", shellPath, "-c", command)
        else arrayOf(shellPath, "-c", command)
        val args = arrayOf("-0", "--kill-on-exit", "-r", rootfs.absolutePath,
            "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/system", "-w", "/", "--link2symlink", *cmd)
        val pb = ProcessBuilder(rt.exe.absolutePath, *args)
        val env = pb.environment()
        env["LD_LIBRARY_PATH"] = "/system/lib64:/system/lib:/usr/local/lib/aarch64-linux-gnu:/usr/lib/aarch64-linux-gnu:/lib/aarch64-linux-gnu:/usr/local/lib:/usr/lib:/lib"
        env["PROOT_LOADER"] = rt.loader.absolutePath
        env["PROOT_LOADER_32"] = rt.loader32.absolutePath
        env["PROOT_TMP_DIR"] = tmpDir.absolutePath
        env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        env["HOME"] = "/root"; env["USER"] = "root"; env["LOGNAME"] = "root"
        env["SSL_CERT_FILE"] = "/etc/ssl/certs/ca-bundle.crt"
        pb.redirectErrorStream(true)
        return try {
            val p = pb.start()
            val buf = StringBuilder()
            val lock = Any()
            val drain = Thread(Runnable {
                runCatching {
                    val br = p.inputStream.bufferedReader()
                    while (true) {
                        val l = br.readLine() ?: break
                        synchronized(lock) { if (buf.length < 60000) buf.append(l).append('\n') }
                    }
                }
            })
            drain.start()
            val timedOut = !p.waitFor(timeoutSec.toLong(), java.util.concurrent.TimeUnit.SECONDS)
            if (timedOut) p.destroyForcibly()
            drain.join(2000)
            synchronized(lock) {
                val out = buf.toString()
                val code = p.exitValue()
                val head = if (timedOut) "（命令超时 " + timeoutSec + "s，已中止）\n" else ""
                val tail = if (out.length > 6000) out.substring(out.length - 4000) else out
                head + "[exit " + code + "]\n" + (if (tail.isBlank()) "(无输出)" else tail)
            }
        } catch (e: Exception) { "!执行失败: " + (e.message ?: e.javaClass.simpleName) }
    }

    // ---------- 常驻服务：由 App 持有的持久 proot 进程（不像 runCommandInContainer 那样跑完即销毁）----------
    private val svcSeq = java.util.concurrent.atomic.AtomicInteger(0)

    /** 在容器里启动一个【常驻】命令（服务）：App 持有其 proot 进程，一直跑到 stopService 或 App 关闭。返回服务 id；失败返回 "!..."。 */
    fun startService(key: String, command: String, tag: String = ""): String {
        val rt = prootRuntime() ?: return "!proot 运行时缺失"
        val rootfs = rootfsDir(key)
        if (!File(rootfs, "bin").exists()) return "!容器 rootfs 未就绪"
        installCaBundle(key); installNoaudit(rootfs); ensureRootPasswd(key); provisionDns(key); installRootShim(key)
        val tmpDir = File(app.filesDir, "container/proot-tmp").apply { mkdirs() }
        val shellPath = when {
            File(rootfs, "usr/bin/bash").exists() -> "/usr/bin/bash"
            File(rootfs, "bin/bash").exists() -> "/bin/bash"
            else -> "/bin/sh"
        }
        val frDeb = File(rootfs, "usr/local/bin/fakeroot")
        val cmd: Array<String> = if (frDeb.exists()) arrayOf("/usr/local/bin/fakeroot", shellPath, "-c", command)
        else arrayOf(shellPath, "-c", command)
        // 常驻：不加 --kill-on-exit（进程被 App 持有，服务持续运行）
        val args = arrayOf("-0", "-r", rootfs.absolutePath,
            "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/system", "-w", "/", "--link2symlink", *cmd)
        val pb = ProcessBuilder(rt.exe.absolutePath, *args)
        val env = pb.environment()
        env["LD_LIBRARY_PATH"] = "/system/lib64:/system/lib:/usr/local/lib/aarch64-linux-gnu:/usr/lib/aarch64-linux-gnu:/lib/aarch64-linux-gnu:/usr/local/lib:/usr/lib:/lib"
        env["PROOT_LOADER"] = rt.loader.absolutePath
        env["PROOT_LOADER_32"] = rt.loader32.absolutePath
        env["PROOT_TMP_DIR"] = tmpDir.absolutePath
        env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        env["HOME"] = "/root"; env["USER"] = "root"; env["LOGNAME"] = "root"
        env["SSL_CERT_FILE"] = "/etc/ssl/certs/ca-bundle.crt"
        pb.redirectErrorStream(true)
        val p = try { pb.start() } catch (e: Exception) { return "!启动失败: " + (e.message ?: e.javaClass.simpleName) }
        val id = "svc" + svcSeq.incrementAndGet()
        val sb = StringBuilder()
        Thread(Runnable {
            runCatching {
                val br = p.inputStream.bufferedReader()
                while (true) { val l = br.readLine() ?: break; synchronized(sb) { if (sb.length < 50000) sb.append(l).append('\n') } }
            }
        }).start()
        ContainerServiceRegistry.add(ContainerServiceRegistry.Running(id, key, tag, command, System.currentTimeMillis(), p, sb))
        return id
    }

    fun stopService(id: String): Boolean = ContainerServiceRegistry.stop(id)
    fun stopServicesInContainer(key: String): Int = ContainerServiceRegistry.stopInContainer(key)

    /** 按“服务 id 或命令里包含的关键词/端口”停服务：match 为空或 all=停本容器全部；否则停 id==match 或 command 包含 match 的。 */
    fun stopServicesBy(key: String, match: String): Int {
        val m = match.trim().ifEmpty { "" }
        if (m.isEmpty() || m.equals("all", ignoreCase = true)) return ContainerServiceRegistry.stopInContainer(key)
        val targets = ContainerServiceRegistry.list().filter { s ->
            s.containerKey == key && (s.id == m || s.command.contains(m) || s.tag.contains(m))
        }
        targets.forEach { ContainerServiceRegistry.stop(it.id) }
        return targets.size
    }
    fun serviceLog(id: String): String = ContainerServiceRegistry.logTail(id)
    /** 某容器当前运行的常驻服务描述列表（供 AI/界面）。 */
    fun runningServices(key: String? = null): List<String> {
        val items = ContainerServiceRegistry.list().filter { key == null || it.containerKey == key }
        return items.map { "[${it.containerKey}] " + (if (it.tag.isNotEmpty()) it.tag else it.command) + "（" + it.id + "）" }
    }

    // ---------- 容器文件操作（rootfs 在宿主上就是个目录，直接对宿主文件操作；带越界防护）----------

    /** 把容器内路径解析到宿主文件；越界/非法（.. 穿越、符号链接指向容器外）返回 null。 */
    private fun containerFile(key: String, userPath: String): File? {
        val root = rootfsDir(key)
        var rel = userPath.trim()
        if (rel.isEmpty() || rel == "/") return root
        if (!rel.startsWith("/")) rel = "/" + rel
        val f = File(root, rel.trimStart('/'))
        val rootCanon = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
        val fCanon = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
        if (fCanon != rootCanon && !fCanon.startsWith(rootCanon + File.separator)) return null
        return f
    }

    /** 读容器内文件内容（超限截断）。 */
    fun readContainerFile(key: String, path: String, cap: Int = 40000): String {
        val f = containerFile(key, path) ?: return "!路径非法或越出容器: " + path
        if (!f.exists()) return "!文件不存在: " + path
        if (f.isDirectory) return "!这是目录，不是文件: " + path
        val t = runCatching { f.readText() }.getOrNull() ?: return "!读取失败: " + path
        return if (t.length > cap) "（文件较长，仅显示前 " + cap + " 字符，共 " + t.length + "）\n" + t.substring(0, cap) else t
    }

    /** 写/改容器内文件（自动建父目录）。 */
    fun writeContainerFile(key: String, path: String, content: String): String {
        val f = containerFile(key, path) ?: return "!路径非法或越出容器: " + path
        return try {
            f.parentFile?.mkdirs()
            f.writeText(content)
            "已写入 " + path + "（" + content.length + " 字符）"
        } catch (e: Exception) { "!写入失败: " + (e.message ?: e.javaClass.simpleName) }
    }

    /** 删除容器内文件/目录。 */
    fun deleteContainerFile(key: String, path: String): String {
        val f = containerFile(key, path) ?: return "!路径非法或越出容器: " + path
        if (!f.exists()) return "!不存在: " + path
        return if (runCatching { f.deleteDir() }.getOrDefault(false)) "已删除 " + path else "!删除失败: " + path
    }

    /** 列容器内目录。 */
    fun listContainerDir(key: String, path: String = "/"): String {
        val f = containerFile(key, path) ?: return "!路径非法或越出容器: " + path
        if (!f.exists()) return "!不存在: " + path
        if (!f.isDirectory) return "（这是文件，不是目录）" + path
        val entries = f.listFiles()
        if (entries.isNullOrEmpty()) return "（空目录）"
        return entries.sortedBy { it.name }.joinToString("\n") { (if (it.isDirectory) "📁 " else "📄 ") + it.name + (if (it.isDirectory) "/" else "  " + humanSize(it.length())) }
    }

    /** 导出某容器实例为 tar.gz 档案（ustar，保留软链/可执行位），供分享/备份/再导入。IO 线程。取消/缺 bin 返 false。 */
    suspend fun exportInstance(key: String, out: OutputStream, onProgress: (Int, Long) -> Unit = { _, _ -> }, shouldCancel: () -> Boolean = { false }): Boolean =
        withContext(Dispatchers.IO) {
            val srcDir = rootfsDir(key)
            if (!File(srcDir, "bin").exists()) return@withContext false
            // BFS 收集条目（不递归进软链目录；软链当普通条目写）
            val entries = ArrayList<File>()
            val q = ArrayDeque<File>()
            q.add(srcDir)
            while (q.isNotEmpty()) {
                val f = q.removeFirst()
                entries.add(f)
                if (f.isDirectory && !java.nio.file.Files.isSymbolicLink(f.toPath())) {
                    f.listFiles()?.sortedBy { it.name }?.forEach { q.add(it) }
                }
            }
            val total = entries.size
            GZIPOutputStream(out.buffered()).buffered().use { tar ->
                var done = 0
                for (f in entries) {
                    if (shouldCancel()) return@withContext false
                    val rel = f.relativeTo(srcDir).path
                    if (rel.isNotEmpty()) writeTarEntry(tar, f, rel)
                    done++
                    if (done % 50 == 0 || done == total) onProgress(done * 100 / total, 0L)
                }
                tar.write(ByteArray(1024))   // 两个全 0 块结尾
            }
            true
        }

    /** 导入容器档案（tar.gz）为新实例，挂到「自定义」区，不依赖已下载的 base rootfs。IO 线程。返回新实例键。 */
    /** 识别容器 rootfs 的发行版：逐行读 /etc/os-release 的 `ID=`（排除 ID_LIKE）作为权威；其次 /etc/alpine-release、/etc/debian_version 兜底。返回 "alpine"/"debian"/"ubuntu" 或 null。
     *  注意：Ubuntu 也有 /etc/debian_version，所以必须让 `ID=` 优先命中，否则会误判成 debian。 */
    fun detectDistroType(dir: File): String? {
        val osr = File(dir, "etc/os-release")
        if (osr.exists()) {
            val lines = runCatching { osr.readLines() }.getOrDefault(emptyList())
            for (raw in lines) {
                val line = raw.trim()
                val m = Regex("^ID[=\\s]+\"?([a-z0-9]+)\"?\\s*$", RegexOption.IGNORE_CASE).find(line)
                if (m == null) continue
                when (m.groupValues.getOrNull(1)?.lowercase()) {
                    "ubuntu" -> return "ubuntu"
                    "debian" -> return "debian"
                    "alpine" -> return "alpine"
                }
            }
        }
        if (File(dir, "etc/alpine-release").exists()) return "alpine"
        if (File(dir, "etc/debian_version").exists()) return "debian"
        return null
    }

    /** 导入容器档案（tar.gz）为新实例。IO 线程。解到临时目录 → 识别发行版（能识别就挂到对应发行版，识别不出才 custom）→ 返回新实例键。不依赖已下载的 base rootfs。 */
    suspend fun importInstance(archive: InputStream, onProgress: (Int, Long) -> Unit = { _, _ -> }, shouldCancel: () -> Boolean = { false }): String =
        withContext(Dispatchers.IO) {
            val custom = distros.first { it.importOnly }
            val tmp = File(app.noBackupFilesDir, "container/.import-tmp")
            onProgress(5, 0L)
            tmp.deleteDir(); tmp.mkdirs()
            var ok = false
            try {
                extractTarGzStream(archive, tmp, shouldCancel)
                ok = !shouldCancel() && shellPresent(tmp)
            } catch (e: Throwable) {
                android.util.Log.w("QContainer", "import 异常: " + (e.message ?: e.javaClass.name))
                ok = false
            }
            if (!ok) {
                tmp.deleteDir()
                if (shouldCancel()) return@withContext custom.id   // 取消：已清理，返回键由 UI 处理
                throw IllegalStateException("导入失败：档案无效或解压后缺 /bin/sh")
            }
            // 识别发行版：能识别 → 挂到对应发行版卡；识别不出 → 自定义/导入区
            val det = detectDistroType(tmp)
            val target = distros.firstOrNull { it.id == det } ?: custom
            val key = nextInstanceKey(target)
            val dest = rootfsDir(key)
            dest.deleteDir(); dest.mkdirs()
            copyInto(tmp, dest)
            tmp.deleteDir()
            // 开箱即用（noaudit/ca/etc/shim/passwd），与 createInstance 的 tar 分支一致
            installNoaudit(dest); installCaBundle(key); provisionSystemEtc(key); provisionBusyboxApplets(key); installRootShim(key); ensureRootPasswd(key)
            onProgress(100, 0L)
            android.util.Log.i("QContainer", "imported archive -> $key (det=${det ?: "custom"})")
            key
        }

    // ---------- tar(.gz) 写（ustar 最小实现，与 extractTarGzStream 对应：普通文件 / 目录 / 符号链接） ----------

    private fun writeTarEntry(tar: OutputStream, f: File, rel: String) {
        val isLink = java.nio.file.Files.isSymbolicLink(f.toPath())
        val isDir = f.isDirectory && !isLink
        val link = if (isLink) runCatching { java.nio.file.Files.readSymbolicLink(f.toPath()).toString() }.getOrDefault("") else ""
        val size = if (isLink || isDir) 0L else f.length()
        val mode = when { isDir -> 0x1EDL; isLink -> 0x1FFL; f.canExecute() -> 0x1EDL; else -> 0x1A4L }
        val typeflag = when { isDir -> '5'; isLink -> '2'; else -> '0' }
        val (namePart, prePart) = tarSplitName(rel)
        val h = ByteArray(512)
        putTarStr(h, 0, 100, namePart)
        putTarStr(h, 345, 155, prePart)
        putTarOctal(h, 100, 8, mode)
        putTarOctal(h, 108, 8, 0)
        putTarOctal(h, 116, 8, 0)
        putTarOctal(h, 124, 12, size)
        putTarOctal(h, 136, 12, 0)
        for (i in 148 until 156) h[i] = ' '.code.toByte()
        h[156] = typeflag.code.toByte()
        putTarStr(h, 157, 100, link)
        val magic = "ustar\u0000"
        for (i in magic.indices) h[257 + i] = magic[i].code.toByte()
        h[263] = '0'.code.toByte(); h[264] = '0'.code.toByte()
        var sum = 0L
        for (i in 0 until 512) sum += (h[i].toInt() and 0xFF)
        putTarOctal(h, 148, 8, sum)
        tar.write(h)
        if (!isDir && !isLink) {
            f.inputStream().use { ins ->
                val buf = ByteArray(8192)
                var written = 0L
                while (written < size) {
                    val n = ins.read(buf, 0, minOf(buf.size, (size - written).toInt()))
                    if (n <= 0) break
                    tar.write(buf, 0, n); written += n
                }
                val pad = (512 - (size % 512)) % 512
                if (pad > 0) tar.write(ByteArray(pad.toInt()))
            }
        }
    }

    private fun putTarStr(h: ByteArray, start: Int, len: Int, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        for (i in 0 until minOf(b.size, len)) h[start + i] = b[i]
    }

    private fun putTarOctal(h: ByteArray, start: Int, len: Int, v: Long) {
        val s = if (v == 0L) "0" else v.toString(8)
        for (i in 0 until len) h[start + i] = if (i < s.length) s[i].code.toByte() else ' '.code.toByte()
    }

    /** ustar：路径 >100 字节时按 '/' 拆成 prefix+name；容器路径一般较短，放不下则退化（可能截断）。 */
    private fun tarSplitName(name: String): Pair<String, String> {
        if (name.length <= 100) return name to ""
        var cut = name.lastIndexOf('/')
        while (cut in 1..name.length && name.length - cut - 1 > 100) cut = name.lastIndexOf('/', cut - 1)
        if (cut <= 0 || name.substring(0, cut).length > 155) return name to ""
        return name.substring(cut + 1) to name.substring(0, cut)
    }

    // ---------- tar(.gz) 解压（ustar 最小实现：普通文件 / 目录 / 符号链接） ----------

    private fun extractTarGz(tgz: File, dest: File, shouldCancel: () -> Boolean = { false }) {
        tgz.inputStream().use { ins -> extractTarGzStream(ins, dest, shouldCancel) }
    }

    /** 从流解 tar.gz（ustar）。[shouldCancel] 返 true 时中断。 */
    private fun extractTarGzStream(ins: InputStream, dest: File, shouldCancel: () -> Boolean = { false }) {
        GZIPInputStream(ins.buffered()).buffered().use { tar ->
            val block = ByteArray(512)
                var zeroBlocks = 0
                var longName: String? = null
                var longLink: String? = null
                var paxPath: String? = null
                var paxLink: String? = null
                while (readFull(tar, block)) {
                    if (shouldCancel()) return@use
                    if (isZeroBlock(block)) {
                        zeroBlocks++
                        if (zeroBlocks >= 2) break
                        continue
                    }
                    zeroBlocks = 0
                    val type = block[156].toInt().toChar()
                    val size = octalAt(block, 124, 12)
                    val mode = octalAt(block, 100, 8)
                    if (type == 'L') {
                        longName = readStringData(tar, size).trimEnd('\u0000', '\n')
                        skipN(tar, padFor(size)); continue
                    }
                    if (type == 'K') {
                        longLink = readStringData(tar, size).trimEnd('\u0000', '\n')
                        skipN(tar, padFor(size)); continue
                    }
                    if (type == 'x' || type == 'X') {
                        val d = readStringData(tar, size)
                        parsePax(d, "path")?.let { paxPath = it }
                        parsePax(d, "linkpath")?.let { paxLink = it }
                        skipN(tar, padFor(size)); continue
                    }
                    if (type == 'g') {
                        skipN(tar, size); skipN(tar, padFor(size)); continue
                    }

                    var name = strAt(block, 0, 100)
                    val prefix = strAt(block, 345, 155)
                    if (prefix.isNotEmpty()) name = "$prefix/$name"
                    var link = strAt(block, 157, 100)
                    longName?.let { name = it }
                    longLink?.let { link = it }
                    paxPath?.let { name = it }
                    paxLink?.let { link = it }
                    longName = null; longLink = null; paxPath = null; paxLink = null
                    if (name.isEmpty()) { skipN(tar, size); skipN(tar, padFor(size)); continue }

                    val target = File(dest, name)
                    target.parentFile?.mkdirs()
                    val regular = (type == '0' || type == '\u0000' || type == '7')
                    try {
                        when {
                            type == '5' -> target.mkdirs()
                            type == '2' -> {
                                if (target.exists()) target.delete()
                                // 用标准 Java NIO 建软链（可靠）；之前用 Termux 的 Os.symlink(JNI) 在部分设备上不生效→/bin/sh 等软链全丢
                                runCatching { java.nio.file.Files.createSymbolicLink(target.toPath(), java.nio.file.Paths.get(link)) }
                            }
                            type == '1' -> {
                                if (target.exists()) target.delete()
                                val src = File(dest, link)
                                try { Os.link(src.absolutePath, target.absolutePath) }
                                catch (e: Exception) { try { src.copyTo(target, overwrite = true) } catch (_: Exception) {} }
                            }
                            regular -> {
                                val data = ByteArray(size.toInt())
                                var off = 0
                                while (off < data.size) { val n = tar.read(data, off, data.size - off); if (n < 0) break; off += n }
                                target.writeBytes(data)
                                if ((mode and 0x49L) != 0L) target.setExecutable(true, false)
                            }
                        }
                    } catch (e: Exception) {}
                    if (!regular) skipN(tar, size)
                    skipN(tar, padFor(size))
                }
        }
    }

    private fun padFor(size: Long): Long = (512L - (size % 512L)) % 512L

    private fun readStringData(tar: InputStream, size: Long): String {
        if (size <= 0) return ""
        val data = ByteArray(size.toInt())
        var off = 0
        while (off < data.size) { val n = tar.read(data, off, data.size - off); if (n < 0) break; off += n }
        return String(data, 0, off, Charsets.UTF_8)
    }

    private fun parsePax(data: String, key: String): String? {
        if (data.isEmpty()) return null
        var i = 0
        val pfx = "$key="
        while (i < data.length) {
            var j = i
            while (j < data.length && data[j] != ' ') j++
            val len = data.substring(i, j).toIntOrNull() ?: return null
            if (len <= 0 || i + len > data.length) break
            val rec = data.substring(j + 1, i + len).trimEnd('\n')
            if (rec.startsWith(pfx)) return rec.substring(pfx.length)
            i += len
        }
        return null
    }

    private fun readFull(ins: InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = ins.read(buf, off, buf.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }

    private fun skipN(ins: InputStream, n: Long) {
        var left = n
        val buf = ByteArray(4096)
        while (left > 0) {
            val toRead = minOf(left, buf.size.toLong()).toInt()
            val r = ins.read(buf, 0, toRead)
            if (r < 0) break
            left -= r
        }
    }

    private fun isZeroBlock(b: ByteArray): Boolean {
        for (x in b) if (x != 0.toByte()) return false
        return true
    }

    private fun strAt(b: ByteArray, start: Int, len: Int): String {
        var end = start
        val lim = start + len
        while (end < lim && b[end] != 0.toByte()) end++
        return String(b, start, end - start, Charsets.UTF_8).trim()
    }

    private fun octalAt(b: ByteArray, start: Int, len: Int): Long {
        var s = ""
        for (i in start until start + len) {
            val c = b[i].toInt().toChar()
            if (c == ' ' || c == '\u0000') break
            s += c
        }
        return try {
            if (s.isEmpty()) 0L else s.toLong(8)
        } catch (e: Exception) {
            0L
        }
    }
}
