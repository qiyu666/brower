package com.qiyu.browser.util

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import android.system.Os
import java.util.zip.GZIPInputStream

/** 容器(pRoot) 引擎：下载发行版 rootfs、解压、起 proot shell。 */
class ContainerEngine(context: Context) {

    private val app = context.applicationContext

    /** 占位：rootfs 托管仓库（新仓库建好、3 个 tarball 传上去后，把这里换成真实 base URL）。 */
    /** rootfs 托管仓库（需【公开】，否则 gh-proxy 与终端用户都下不到）；下载走 gh-proxy.com 加速。 */
    private val rootfsBase =
        "https://gh-proxy.com/" + "https://raw.githubusercontent.com/qiyu666/qiyu-container-rootfs/main/"

    data class DistroInfo(
        val id: String,
        val labelKey: String,
        val file: String,
        val sizeKey: String
    )

    val distros = listOf(
        DistroInfo("alpine", "container_alpine", "alpine-arm64.tar.gz", "container_size_a"),
        DistroInfo("debian", "container_debian", "debian-arm64.tar.gz", "container_size_d"),
        DistroInfo("ubuntu", "container_ubuntu", "ubuntu-arm64.tar.gz", "container_size_u")
    )

    private fun rootfsDir(id: String) = File(app.filesDir, "container/$id")

    /** rootfs 已就绪（解出 /bin）即视为可用。 */
    fun isReady(id: String): Boolean = File(rootfsDir(id), "bin").exists()

    /** 把 assets 里的 proot 二进制拷到 filesDir 并加执行权限，返回其绝对路径。缺 assets 时返回空串。 */
    @Synchronized
    fun ensureProot(): String {
        val target = File(app.filesDir, "bin/proot")
        if (!target.exists()) {
            try {
                target.parentFile?.mkdirs()
                app.assets.open("bin/proot").use { ins -> target.outputStream().use { ins.copyTo(it) } }
            } catch (e: Exception) {
                return ""
            }
        }
        target.setExecutable(true, false)
        return target.absolutePath
    }

    /** 下载 + 解压某发行版 rootfs。onProgress 0..100（IO 线程回调，调用方需切主线程更新 UI）。返回是否成功。 */
    suspend fun downloadAndExtract(info: DistroInfo, onProgress: (Int) -> Unit): Boolean =
        withContext(Dispatchers.IO) {
            val dlDir = File(app.filesDir, "container")
            dlDir.mkdirs()
            val tgz = File(dlDir, "dl-" + info.id + ".tar.gz")
            try {
                val conn = URL(rootfsBase + info.file).openConnection() as HttpURLConnection
                conn.setRequestProperty("Accept-Encoding", "identity")
                conn.connect()
                if (conn.responseCode != 200) return@withContext false
                val total = conn.contentLengthLong
                conn.inputStream.use { ins ->
                    tgz.outputStream().use { os ->
                        val buf = ByteArray(8192)
                        var done = 0L
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                            done += n
                            if (total > 0) onProgress((done * 100 / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
                val dest = rootfsDir(info.id)
                dest.deleteRecursively()
                extractTarGz(tgz, dest)
                tgz.delete()
                File(dest, "bin").exists()
            } catch (e: Exception) {
                false
            }
        }

    /** 起一个 proot shell（指定发行版）。调用方负责 stdin/stdout 与 destroy。proot 缺失时返回 null。 */
    fun launchShell(info: DistroInfo): Process? {
        val proot = ensureProot()
        if (proot.isEmpty()) return null
        val rootfs = rootfsDir(info.id)
        if (!File(rootfs, "bin").exists()) return null
        return try {
            ProcessBuilder(
                proot, "-0", "-r", rootfs.absolutePath,
                "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/tmp",
                "-w", "/", "/bin/sh"
            ).directory(rootfs).start()
        } catch (e: Exception) {
            null
        }
    }

    // ---------- tar(.gz) 解压（ustar 最小实现：普通文件 / 目录 / 符号链接） ----------

    private fun extractTarGz(tgz: File, dest: File) {
        tgz.inputStream().buffered().use { gz ->
            GZIPInputStream(gz).buffered().use { tar ->
                val block = ByteArray(512)
                var zeroBlocks = 0
                while (readFull(tar, block)) {
                    if (isZeroBlock(block)) {
                        zeroBlocks++
                        if (zeroBlocks >= 2) break
                        continue
                    }
                    zeroBlocks = 0
                    val name = strAt(block, 0, 100)
                    if (name.isEmpty()) continue
                    val type = block[156].toInt().toChar()
                    val size = octalAt(block, 124, 12)
                    val mode = octalAt(block, 100, 8)
                    val linkTarget = if (type == '1') strAt(block, 157, 100) else ""
                    val target = File(dest, name)
                    target.parentFile?.mkdirs()
                    when (type) {
                        '2' -> target.mkdirs()
                        '1' -> try {
                            if (target.exists()) target.delete()
                            Os.symlink(linkTarget, target.absolutePath)
                        } catch (e: Exception) {
                        }
                        else -> {
                            val data = ByteArray(size.toInt())
                            var off = 0
                            while (off < data.size) {
                                val n = tar.read(data, off, data.size - off)
                                if (n < 0) break
                                off += n
                            }
                            target.writeBytes(data)
                            if ((mode and 0x400) != 0L || (mode and 0x100) != 0L || (mode and 0x010) != 0L) {
                                target.setExecutable(true, false)
                            }
                        }
                    }
                    val pad = (512L - (size % 512L)) % 512L
                    skipN(tar, pad)
                }
            }
        }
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
