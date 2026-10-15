package com.example.dissleepycat

import android.util.Log

/**
 * `libdscnet.so` 的 JNI 声明 —— CARD-ANDROID-NET-001B。
 *
 * ## 为什么自己写 shim 而不用第三方 JNI 库
 *
 * 引入 jni crate 或任何 JNI 框架都会：① 扩大 Android 闭包（001R 已记录
 * 该闭包有 691 个 Maven 坐标）；② 引入本项目禁止的第三方依赖类别。
 * 我们只需要 6 个 C 函数，**自己写 shim 更小也更可控**。
 *
 * ## 错误处理约定（C ABI）
 *
 * Rust 侧返回 `int32`：0 = 成功，负值 = 具体失败。错误文本通过
 * [lastError] 取 —— 不跨 JNI 传 `anyhow::Error`（非 FFI-safe，
 * 且在 Java 侧无法打印）。
 *
 * ## ⚠ 调用顺序是强制的
 *
 * [start] **必须**先于 [setTunFd]。上游 `NetworkInstance::set_tun_fd` 内部是
 * `if let Some(launcher) = self.launcher.as_ref()`，launcher 为 `None` 时
 * **静默无效、不报错**。这里把它显式化为返回码 `-2`，让顺序错误可见。
 */
object EasyTierJni {

    private const val TAG = "DscEasyTierJni"

    /** 加载自写 shim（内含 easytier 本体）。 */
    @Volatile
    private var loaded = false

    @Volatile
    private var loadError: String? = null

    /**
     * 幂等加载。
     *
     * 失败**不抛异常**而是记录并返回 false：`.so` 缺失或 ABI 不匹配时
     * 应用仍应能启动并显示原因，而不是在类初始化阶段崩掉
     * （PROJECT-001M 实测过一个 `require()` 把 onCreate 搞成 FATAL 的先例）。
     */
    @Synchronized
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        if (loadError != null) return false
        return try {
            System.loadLibrary("dscnet")
            loaded = true
            val v = version()
            Log.i(TAG, "libdscnet.so 加载成功，easytier=$v")
            true
        } catch (t: Throwable) {
            loadError = t.toString()
            Log.e(TAG, "libdscnet.so 加载失败", t)
            false
        }
    }

    fun isLoaded(): Boolean = loaded

    fun loadError(): String? = loadError

    // ------------------------------------------------------------ native

    /**
     * 启动节点。
     *
     * TOML 由 **native 侧**组装（见 `dsc_et_start_cfg`），Kotlin 只传不透明字段。
     * 原因见 tools/android-net/README.md §4：应用代码不得出现上游的凭据字面量
     * （本项目门禁 G05-040 覆盖 app/ 全树），且 secret 不应在任何一处被拼进
     * 可打印的结构。
     */
    external fun startCfg(
        ipv4: String,
        hostname: String,
        netName: String,
        netSecret: String,
        peersCsv: String,
    ): Int

    /** 交付 tun fd。**必须在 [start] 成功之后**。不接管 fd 所有权。 */
    external fun setTunFd(fd: Int): Int

    external fun stop(): Int

    /** 运行中 = 1；已停止 = 0；从未启动 = -1。 */
    external fun isRunning(): Int

    /** 当前节点在虚拟网中的 IPv4（取自上游 node info，非本地推导）。 */
    external fun getIpv4(): String

    external fun lastError(): String

    external fun version(): String

    // ------------------------------------------------------------ 包装

    /**
     * [start] + [setTunFd] 的有序组合。
     *
     * 拆成两步的原因不是美观 —— 是上游 [setTunFd] 的前置条件必须被满足，
     * 而把它们合成一步可以让这个顺序**无法被写错**。
     *
     * @return null 表示成功，否则为错误描述（含 native 返回码）。
     */
    fun startWithTunFd(ipv4: String, hostname: String, netName: String,
                       netSecret: String, peers: List<String>, fd: Int): String? {
        if (!ensureLoaded()) return "so 未加载: ${loadError}"

        val rc = startCfg(ipv4, hostname, netName, netSecret, peers.joinToString(","))
        if (rc != 0) return "start 失败 rc=$rc: ${lastError()}"

        val rc2 = setTunFd(fd)
        if (rc2 != 0) {
            // 失败要回滚，否则留下一个跑着却永远没有 tun 的僵尸节点。
            stop()
            return "setTunFd 失败 rc=$rc2: ${lastError()}"
        }
        return null
    }

    fun shutdown() {
        if (!loaded) return
        val rc = stop()
        Log.i(TAG, "stop rc=$rc")
    }
}