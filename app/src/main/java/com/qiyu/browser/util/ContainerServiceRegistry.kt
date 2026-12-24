package com.qiyu.browser.util

/**
 * 常驻服务注册表：App 持有的「持久 proot 进程」（服务一直跑到 stop 或 App 关闭）。
 * 与 [ContainerEngine.startService] 配合：每条服务是一个被 App 持有的 proot 进程 + 输出日志。
 * 全局单例，AI 快路径与容器界面共用。
 */
object ContainerServiceRegistry {

    class Running(
        val id: String,
        val containerKey: String,
        val tag: String,
        val command: String,
        val startedAt: Long,
        val process: Process,
        val log: StringBuilder
    )

    private val all = LinkedHashMap<String, Running>()

    fun add(r: Running) { synchronized(all) { all[r.id] = r } }

    fun get(id: String): Running? = synchronized(all) { all[id] }

    /** 停止某服务（销毁其 proot 进程）。返回是否找到并停止。 */
    fun stop(id: String): Boolean {
        val r = synchronized(all) { all.remove(id) } ?: return false
        runCatching { r.process.destroyForcibly() }
        return true
    }

    /** 停止某容器里所有常驻服务。返回停止数量。 */
    fun stopInContainer(key: String): Int {
        val toStop = synchronized(all) { all.values.filter { it.containerKey == key }.map { it.id } }
        toStop.forEach { stop(it) }
        return toStop.size
    }

    fun list(): List<Running> = synchronized(all) { all.values.toList() }

    /** 某服务日志的尾部（最多 [n] 字符）。 */
    fun logTail(id: String, n: Int = 4000): String {
        val r = get(id) ?: return ""
        synchronized(r.log) {
            val s = r.log.toString()
            return if (s.length > n) s.substring(s.length - n) else s
        }
    }
}
