package com.qiyu.browser.util

import android.content.Context
import android.util.Log
import com.jcraft.jsch.Channel
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.KeyPairGenerator
import com.jcraft.jsch.PushableInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 内置 SSH 客户端：连容器内的 sshd（root+pty）。
 * 思路：proot 走管道（ProcessBuilder）能伪装 root → 容器里跑 sshd → App 用 JSch 连 127.0.0.1 → 得到 root 的 pty 会话（可 apt 装软件、可交互）。
 */
class SshContainer(private val ctx: Context, private val engine: ContainerEngine) {

    private companion object {
        const val PORT = 2222
        const val TAG = "SshContainer"
    }

    // 生成/缓存的 SSH 密钥（root 的 authorized_keys 认这把公钥）
    private val sshDir = File(ctx.filesDir, "container/ssh")
    private fun keypair(): KeyPair {
        val pub = File(sshDir, "id_rsa.pub")
        val pri = File(sshDir, "id_rsa")
        if (pub.exists() && pri.exists()) return KeyPair(pub.readText(), pri.readText())
        val gen = KeyPairGenerator.getInstance("RSA")
        val kp = gen.generate(2048)
        sshDir.mkdirs()
        pri.writeText(kp.private.toString())
        pub.writeText(kp.public.toString())
        return kp
    }

    private var sshdProc: Process? = null
    private var session: com.jcraft.jsch.Session? = null
    private var channel: Channel? = null
    private var ptyIn: PtyInput? = null
    private var readerThread: Thread? = null

    /** 输出回调（把 ssh 会话输出喂给 UI）。 */
    var onOutput: ((String) -> Unit)? = null

    /** 结果回调。 */
    var onResult: ((String) -> Unit)? = null

    /** 启动容器内 sshd（root 管道 proot 跑 setup + exec sshd），并 JSch 连上。异步（后台线程）。 */
    fun connect(distro: String) {
        Thread {
            val kp = keypair()
            val pubText = kp.public.toString()
            // 1. 起 sshd（持久进程：装 openssh-server + 配 authorized_keys/hostkey + exec sshd）
            val proot = engine.launchSshd(distro, pubText)
            if (proot is String) { onResult("!$proot"); return@Thread }
            sshdProc = proot as Process
            // 2. JSch 连（sshd 起来要一会儿，重试）
            var last = ""
            for (i in 1..30) {
                try {
                    val jsch = JSch()
                    jsch.addIdentity("qiyu", kp.private.toString().toByteArray(), null, null)
                    val s = jsch.getSession("root", "127.0.0.1", PORT)
                    s.setConfig("StrictHostKeyChecking", "no")
                    s.setConfig("PreferredAuthentications", "publickey")
                    s.connect(8000)
                    session = s
                    val c = s.openChannel("pty-shell")
                    c.connect(5000)
                    channel = c
                    val pin = PtyInput()
                    ptyIn = pin
                    c.setInputStream(pin)
                    val inStream = c.getInputStream()
                    // 读输出
                    readerThread = Thread {
                        val buf = ByteArray(4096)
                        while (true) {
                            val n = try { inStream.read(buf) } catch (e: Exception) { -1 }
                            if (n < 0) break
                            if (n > 0) onOutput?.invoke(String(buf, 0, n, Charsets.UTF_8))
                        }
                        onOutput?.invoke("\n[session 结束]\n")
                        onResult("closed")
                    }.also { it.isDaemon = true; it.start() }
                    onResult("connected")
                    return@Thread
                } catch (e: Exception) {
                    last = e.message ?: e.javaClass.simpleName
                    try { session?.disconnect() } catch (_: Exception) {}
                    Thread.sleep(600)
                }
            }
            onResult("!SSH 连接失败: $last")
        }.start()
    }

    /** 把用户输入（命令）写进 pty 会话。 */
    fun send(text: String) {
        ptyIn?.push(text)
    }

    /** 断开：关会话 + 杀 sshd 进程。 */
    fun close() {
        try { readerThread?.interrupt() } catch (_: Exception) {}
        try { channel?.disconnect() } catch (_: Exception) {}
        try { session?.disconnect() } catch (_: Exception) {}
        readerThread = null
        channel = null
        session = null
        try { sshdProc?.destroy() } catch (_: Exception) {}
        sshdProc = null
        ptyIn = null
    }

    /** JSch 的 pty-shell 用 PushableInputStream；可主动 push 用户输入。 */
    class PtyInput : PushableInputStream() {
        private val q = LinkedBlockingQueue<String>()
        fun push(s: String) { q.add(s) }
        override fun available(): Int = if (q.isEmpty()) 0 else 1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val s = q.poll(200, TimeUnit.MILLISECONDS) ?: return 0
            val bytes = s.toByteArray(Charsets.UTF_8)
            val n = minOf(bytes.size, len)
            System.arraycopy(bytes, 0, b, off, n)
            return n
        }
    }
}
