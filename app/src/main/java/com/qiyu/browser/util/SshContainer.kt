package com.qiyu.browser.util

import android.content.Context
import com.jcraft.jsch.Channel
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

    private companion object {
        const val PORT = 2222
    }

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
            val proot = engine.launchSshd(distro, pubText)
            if (proot is String) { onResult?.invoke("!$proot"); return@Thread }
            sshdProc = proot as Process
            var last = ""
            for (i in 1..120) {
                try {
                    val jsch = JSch()
                    jsch.addIdentity(privPath)
                    val s = jsch.getSession("root", "127.0.0.1", PORT)
                    s.setConfig("StrictHostKeyChecking", "no")
                    s.setConfig("PreferredAuthentications", "publickey")
                    s.connect(8000)
                    session = s
                    val c = s.openChannel("pty-shell")
                    c.connect(5000)
                    channel = c
                    val qin = QueueInput()
                    ptyIn = qin
                    c.setInputStream(qin)
                    val inStream = c.getInputStream()
                    readerThread = Thread {
                        val buf = ByteArray(4096)
                        while (true) {
                            val n = try { inStream.read(buf) } catch (e: Exception) { -1 }
                            if (n < 0) break
                            if (n > 0) onOutput?.invoke(String(buf, 0, n, Charsets.UTF_8))
                        }
                        onOutput?.invoke("\n[会话结束]\n")
                        onResult?.invoke("closed")
                    }.also { it.isDaemon = true; it.start() }
                    onResult?.invoke("connected")
                    return@Thread
                } catch (e: Exception) {
                    last = e.message ?: e.javaClass.simpleName
                    try { session?.disconnect() } catch (_: Exception) {}
                    Thread.sleep(1000)
                }
            }
            // 诊断：把 sshd 进程（setup + sshd）的输出 dump 出来，定位 sshd 为何没起来
            try {
                val so = sshdProc?.inputStream?.bufferedReader()
                if (so != null) {
                    var line = so.readLine()
                    var n = 0
                    while (line != null && n < 80) {
                        onOutput?.invoke("[sshd] $line\n")
                        line = so.readLine(); n++
                    }
                }
            } catch (_: Exception) {}
            onResult?.invoke("!SSH 连接失败: $last")
        }.start()
    }

    /** 把用户输入写进 pty 会话。 */
    fun send(text: String) {
        ptyIn?.push(text)
    }

    /** 断开：关会话 + 杀 sshd。 */
    fun close() {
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
        fun push(s: String) { q.add(s.toByteArray(Charsets.UTF_8)) }
        override fun available(): Int = if (q.isEmpty()) 0 else 1
        override fun read(): Int {
            val b = q.poll(200, TimeUnit.MILLISECONDS) ?: return 0
            return b[0].toInt() and 0xFF
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val data = q.poll(200, TimeUnit.MILLISECONDS) ?: return 0
            val n = minOf(data.size, len)
            System.arraycopy(data, 0, b, off, n)
            return n
        }
    }
}
