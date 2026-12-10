package com.qiyu.browser.util

import android.content.Context
import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.KeyPair
import java.io.InputStream
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 内置 SSH 客户端：连容器内 sshd（root+pty）。
 * proot 走管道（ProcessBuilder）能伪装 root → 容器里跑 sshd → App 用 JSch 连 127.0.0.1 → 得到 root 的 pty 会话（可 apt 装软件、可交互）。
 * 用 com.github.mwiede:jsch 2.x 的 API（KeyPair.genKeyPair / writeOpenSSHv1PrivateKey / addIdentity(path)）。
 */
class SshContainer(private val ctx: Context, private val engine: ContainerEngine) {

    private val sshDir = File(ctx.filesDir, "container/ssh")

    /** 生成/缓存密钥，返回（公钥文本, 私钥文件路径）。 */
    private fun keys(): Pair<String, String> {
        val priv = File(sshDir, "id_rsa")
        val pub = File(sshDir, "id_rsa.pub")
        if (!priv.exists() || !pub.exists()) {
            sshDir.mkdirs()
            val jsch = JSch()
            val kp = KeyPair.genKeyPair(jsch, KeyPair.RSA)
            kp.writeOpenSSHv1PrivateKey(priv.absolutePath)
            kp.writePublicKey(pub.absolutePath, "qiyu")
        }
        return Pair(pub.readText().trim(), priv.absolutePath)
    }

    private var sshdProc: Process? = null
    private var session: com.jcraft.jsch.Session? = null
    private var channel: Channel? = null
    private var ptyIn: QueueInput? = null
    private var readerThread: Thread? = null

    /** 输出回调（把 ssh 会话输出喂给 UI）。 */
    var onOutput: ((String) -> Unit)? = null
    /** 结果回调（connected / closed / 错误信息）。 */
    var onResult: ((String) -> Unit)? = null

    /** 起 sshd（root 管道 proot）+ JSch 连，异步后台线程。 */
    fun connect(distro: String) {
        Thread {
            val (pubText, privPath) = try {
                keys()
            } catch (e: Exception) {
                onResult?.invoke("!生成 SSH 密钥失败: " + (e.message ?: e.javaClass.simpleName))
                return@Thread
            }
            val port = 22000 + (0..4000).random()
            val proot = engine.launchSshd(distro, pubText, port)
            if (proot is String) { onResult?.invoke("!$proot"); return@Thread }
            sshdProc = proot as Process
            // 实时显示 sshd 进程（setup/装包/sshd）的输出，避免看起来"卡住"
            Thread {
                try {
                    val r = (sshdProc as Process).inputStream.bufferedReader()
                    var ln = r.readLine()
                    while (ln != null) {
                        onOutput?.invoke("[sshd] $ln\n")
                        ln = r.readLine()
                    }
                } catch (e: Exception) {
                    // 用户退出时 sshdProc 被 destroy，阻塞中的 readLine 抛 InterruptedIOException，忽略以免崩溃
                }
            }.apply { isDaemon = true; start() }
            var last = ""
            for (i in 1..20) {
                try {
                    val jsch = JSch()
                    jsch.addIdentity(privPath)
                    val s = jsch.getSession("root", "127.0.0.1", port)
                    s.setConfig("StrictHostKeyChecking", "no")
                    s.setConfig("PreferredAuthentications", "publickey")
                    s.connect(15000)
                    session = s
                    val c = s.openChannel("shell") as ChannelShell
                    c.setPty(true)
                    c.setPtyType("xterm-256color")
                    c.setPtySize(80, 24, 640, 1920)
                    val qin = QueueInput()
                    ptyIn = qin
                    c.setInputStream(qin)
                    c.connect(15000)
                    channel = c
                    val inStream = c.getInputStream()
                    readerThread = Thread {
                        val buf = ByteArray(4096)
                        while (true) {
                            val n = try { inStream.read(buf) } catch (e: Exception) { -1 }
                            if (n < 0) break
                            if (n > 0) onOutput?.invoke(android.util.Base64.encodeToString(buf, 0, n, android.util.Base64.NO_WRAP))
                        }
                        onOutput?.invoke("\n[会话结束]\n")
                        onResult?.invoke("closed")
                    }.also { it.isDaemon = true; it.start() }
                    onResult?.invoke("connected")
                    return@Thread
                } catch (e: Exception) {
                    last = e.message ?: e.javaClass.simpleName
                    try { session?.disconnect() } catch (_: Exception) {}
                    Thread.sleep(2000)
                }
            }
            onResult?.invoke("!SSH 连接失败: $last")
        }.start()
    }

    /** 把用户输入写进 pty 会话。 */
    fun send(text: String) {
        ptyIn?.push(text)
    }

    /** 终端行列改变时更新 pty 尺寸。 */
    fun resize(cols: Int, rows: Int) {
        if (cols <= 0 || rows <= 0) return
        try {
            (channel as? com.jcraft.jsch.ChannelShell)?.setPtySize(cols, rows, cols * 8, rows * 16)
        } catch (_: Exception) {}
    }

    /** 断开：关会话 + 杀 sshd。 */
    fun close() {
        try { ptyIn?.closeInput() } catch (_: Exception) {}
        try { readerThread?.interrupt() } catch (_: Exception) {}
        try { channel?.disconnect() } catch (_: Exception) {}
        try { session?.disconnect() } catch (_: Exception) {}
        readerThread = null
        channel = null
        session = null
        ptyIn = null
        try { sshdProc?.destroy() } catch (_: Exception) {}
        sshdProc = null
    }

    /** 普通 InputStream（可主动 push）：JSch 通道 stdin 用；用户输入 push 进来，read 阻塞等待。 */
    class QueueInput : InputStream() {
        private val q = LinkedBlockingQueue<ByteArray>()
        @Volatile private var closed = false
        fun push(s: String) { q.offer(s.toByteArray(Charsets.UTF_8)) }
        fun closeInput() { closed = true }
        override fun available(): Int = if (q.isEmpty()) 0 else 1
        override fun read(): Int {
            while (true) {
                val data = q.poll(100, TimeUnit.MILLISECONDS)
                if (data != null) {
                    if (data.size > 1) q.offer(data.copyOfRange(1, data.size))
                    return data[0].toInt() and 0xFF
                }
                if (closed) return -1
            }
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (true) {
                val data = q.poll(100, TimeUnit.MILLISECONDS)
                if (data != null) {
                    val n = minOf(data.size, len)
                    System.arraycopy(data, 0, b, off, n)
                    if (data.size > n) q.offer(data.copyOfRange(n, data.size))
                    return n
                }
                if (closed) return -1
            }
        }
    }
}
