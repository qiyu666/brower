package com.qiyu.browser.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

/**
 * 把 proot shell 跑在真·伪终端（PTY）上（用 Termux 终端库的 native openpty）。
 * 这样容器里的命令有真 tty：apt 能正常问 [Y/n]、nano 能全屏、可交互。
 */
class PtyTerminal(private val ctx: Context, instanceKey: String) {
    private val engine = ContainerEngine(ctx)
    private val main = Handler(Looper.getMainLooper())

    // 命令结束（shell 退出）时回调，让界面能复位
    @Volatile var onShellFinished: (() -> Unit)? = null
    // 在终端里单击时回调（用来弹软键盘）
    @Volatile var onTap: (() -> Unit)? = null
    // 是否已有终端输出（首条提示符出现）——UI 据此显示/隐藏“正在启动”提示
    @Volatile var hasOutput: Boolean = false
    @Volatile private var currentView: TerminalView? = null

    private val sessionClient = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            // 有输出→让终端 View 下一帧重绘；并标记“已启动”（首条提示符出来）
            hasOutput = true
            currentView?.postInvalidateOnAnimation()
        }
        override fun onTitleChanged(changedSession: TerminalSession) {}
        override fun onSessionFinished(finishedSession: TerminalSession) {
            main.post { onShellFinished?.invoke() }
        }
        override fun onCopyTextToClipboard(session: TerminalSession, text: String) {}
        override fun onPasteTextFromClipboard(session: TerminalSession) {}
        override fun onBell(session: TerminalSession) {}
        override fun onColorsChanged(session: TerminalSession) {}
        override fun onTerminalCursorStateChange(state: Boolean) {}
        override fun getTerminalCursorStyle(): Int = 0
        override fun logError(tag: String, message: String) {}
        override fun logWarn(tag: String, message: String) {}
        override fun logInfo(tag: String, message: String) {}
        override fun logDebug(tag: String, message: String) {}
        override fun logVerbose(tag: String, message: String) {}
        override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {}
        override fun logStackTrace(tag: String, e: Exception) {}
    }

    private val viewClient = object : TerminalViewClient {
        override fun onScale(scale: Float) = 1f
        override fun onSingleTapUp(e: MotionEvent) { onTap?.invoke() }   // 单击/长按都唤起软键盘（Termux 终端 View 自己消费触摸，Compose 的 clickable 收不到）
        override fun onLongPress(event: MotionEvent): Boolean {
            onTap?.invoke()
            return true
        }
        override fun shouldBackButtonBeMappedToEscape() = true
        override fun shouldEnforceCharBasedInput() = false
        override fun shouldUseCtrlSpaceWorkaround() = false
        override fun isTerminalViewSelected() = true
        override fun copyModeChanged(copyMode: Boolean) {}
        override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
        override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
        override fun readControlKey() = false
        override fun readAltKey() = false
        override fun readShiftKey() = false
        override fun readFnKey() = false
        override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false
        override fun onEmulatorSet() {}
        override fun logError(tag: String, message: String) {}
        override fun logWarn(tag: String, message: String) {}
        override fun logInfo(tag: String, message: String) {}
        override fun logDebug(tag: String, message: String) {}
        override fun logVerbose(tag: String, message: String) {}
        override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {}
        override fun logStackTrace(tag: String, e: Exception) {}
    }

    private val pc = engine.ptyCommand(instanceKey)

    val session: TerminalSession = TerminalSession(pc.first, "/", pc.second, pc.third, 100, sessionClient)

    /** 生成终端 View（挂到 Compose 里）。View 被布局定尺寸时会自动起 PTY 子进程。 */
    fun view(context: Context): TerminalView {
        val v = TerminalView(context, null)
        // 关键：mRenderer 是懒初始化的，必须在布局前 setTextSize 建好渲染器，
        // 否则 onSizeChanged→updateSize 读 mRenderer.mFontWidth 会 NPE。
        v.setTextSize((13 * context.resources.displayMetrics.density).toInt())
        v.setTerminalViewClient(viewClient)
        v.attachSession(session)
        currentView = v
        return v
    }

    /** 把文本喂进终端（命令 / 交互回答，比如 apt 的 [Y/n] 打 y）。 */
    fun send(text: String) {
        val b = text.toByteArray(Charsets.UTF_8)
        session.write(b, 0, b.size)
    }

    fun isRunning(): Boolean = session.isRunning()

    fun finish() = session.finishIfRunning()
}
