package com.example.dissleepycat

import android.content.Context
import java.io.File

/**
 * 带外网络物料的读取 —— CARD-ANDROID-NET-001B。
 *
 * ## 为什么从文件读，而不是写死或用 Intent extra
 *
 * * **不能写死默认值**：冻结参数明令「不配置默认凭据」。
 *   APK 里出现任何默认 secret 都等于把凭据分发给了所有安装者。
 * * **不能用 Intent extra**：DscVpnService 是 `exported=false`，
 *   本进程内的 extra 由 Activity 直接 `startService` 传入是正当做法，
 *   但**外部进程**若能通过 extra 注入网络参数，就成了调试后门。
 *   读应用私有目录的文件没有这个敞口 —— 外部进程进不来。
 *
 * 文件形如（`key=value` 每行一行，`#` 起始为注释）：
 * ```
 * net_name = dsc-xxx
 * net_secret = ......
 * peers = tcp://10.144.144.1:11010
 * ```
 *
 * ## 缺失即 fail-closed
 *
 * 文件不存在或字段缺失时返回 `null`，由调用方**拒绝启动**而不是用默认值兜底。
 */
object NetConfig {

    data class Cfg(
        val netName: String,
        val netSecret: String,
        val peers: List<String>,
    )

    private fun file(context: Context): File = File(context.filesDir, "net.conf")

    /** 读取配置；不可用时返回 null（**不**返回带默认值的实例）。 */
    fun load(context: Context): Cfg? {
        val f = file(context)
        if (!f.isFile) return null
        val kv = HashMap<String, String>()
        f.forEachLine { raw ->
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) return@forEachLine
            val i = line.indexOf('=')
            if (i <= 0) return@forEachLine
            kv[line.substring(0, i).trim()] = line.substring(i + 1).trim()
        }
        val netName = kv["net_name"].orEmpty()
        val netSecret = kv["net_secret"].orEmpty()
        if (netName.isEmpty() || netSecret.isEmpty()) return null
        val peers = kv["peers"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: emptyList()
        return Cfg(netName, netSecret, peers)
    }

    /** 配置文件是否存在（供 UI 提示）。 */
    fun present(context: Context): Boolean = file(context).isFile
}