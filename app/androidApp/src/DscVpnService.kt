package com.example.dissleepycat

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import com.example.dissleepycat.core.framework.VirtualIpDeriver

/**
 * EasyTier 虚拟网的 Android 接入 —— CARD-ANDROID-NET-001B。
 *
 * ## 这是**应用层权限**，不是 root
 *
 * `VpnService` 是 Android 面向普通应用的正式机制：用户在系统设置里
 * 对某个 app 授权一次，此后该 app 可建立虚拟网络接口。设备**无需 root**。
 * 本卡实测设备（OnePlus 5T / API 29）**无 root**，全部能力即建立在
 * 这个机制上。
 *
 * ## tun fd 的生命周期与所有权（关键设计）
 *
 * ```
 * establish() ──> ParcelFileDescriptor  [Java 侧持有，VpnService 生命周期管理]
 *                      │
 *                   detachFd()  ──> 裸 fd A
 *                                   │
 *                                 dup() ──> 裸 fd B ──> JNI ──> native
 * ```
 *
 * * **Java 侧保留 PFD**，并由 [onRevoke] / 服务销毁统一关闭 —— 这是系统
 *   约定的生命周期，不能交给 native。
 * * **交给 native 的是 dup 出来的副本**，理由：JNI 之后两侧各自持有
 *   独立 fd，谁先关闭都不影响对方。若直接交出 fd A，任一侧提前关闭
 *   会让另一侧拿到已失效的描述符，且这种故障表现为偶发的读写 EBADF，
 *   极难定位。
 * * 上游已设 `close_fd_on_drop(false)`，即 **native 侧也不关闭该 fd** ——
 *   三方都不抢，所有权仍在系统/Java 侧。
 *
 * ## 虚拟 IP 的单一真源
 *
 * [VirtualIpDeriver.derive] 来自 `core-session`，**本文件不重写派生逻辑**。
 * 同一个值同时喂给两处：
 *  1. [Builder.addAddress] —— 系统给虚拟接口配的地址；
 *  2. easytier TOML 的 `ipv4` —— 上游期望的地址。
 *
 * 两者若不一致，`Builder` 配的地址与 easytier 期望的地址会打架，
 * 表现为「接口有地址但流量不通」。**这是本文件最不能出错的地方。**
 */
class DscVpnService : VpnService() {

    private var pfd: ParcelFileDescriptor? = null

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "onCreate: pid=${android.os.Process.myPid()}")
    }

    /**
     * 系统授权回调。[result] 非 `RESULT_OK` 表示用户未同意 —— 那不是错误，
     * 是「本节点不存在」，按 fail-closed 记录后退出，不做任何降级尝试。
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdownTunnel("收到 ACTION_STOP")
                stopSelf()
                return START_NOT_STICKY
            }
        }

        if (!EasyTierJni.ensureLoaded()) {
            Log.e(TAG, "libdscnet 未加载：${EasyTierJni.loadError()}")
            stopSelf()
            return START_NOT_STICKY
        }

        val nodeId = intent?.getStringExtra(EXTRA_NODE_ID)
        if (nodeId.isNullOrEmpty() || !nodeId.startsWith("dsn:")) {
            Log.e(TAG, "缺少或非法的 node_id：$nodeId")
            stopSelf()
            return START_NOT_STICKY
        }

        // ★ 单一真源：此处派生的值，下面两处都要用
        val virtualIp = VirtualIpDeriver.derive(nodeId)
        Log.i(TAG, "node_id=$nodeId  派生虚拟 IP=$virtualIp")

        // 网络名与凭据由带外物料（0600，仓库外）注入 Intent。
        // APK 内**不含**任何 secret，也不提供默认值（冻结参数明令）。
        val netName = intent.getStringExtra(EXTRA_NET_NAME)
        val netSecret = intent.getStringExtra(EXTRA_NET_SECRET)
        if (netName.isNullOrEmpty() || netSecret.isNullOrEmpty()) {
            Log.e(TAG, "缺少网络名或凭据 —— 不提供默认值（fail-closed）")
            stopSelf()
            return START_NOT_STICKY
        }
        val peers = intent.getStringArrayExtra(EXTRA_PEERS)?.toList() ?: emptyList()

        val builder = Builder()
            .setSession("DisSleepyCat EasyTier")
            .addRoute(VIRTUAL_PREFIX, VIRTUAL_PREFIX_BITS)
            // 不设 DNS：不引入 DNS 层变更（本卡范围外）
            .setMtu(1380)
        // ★ 同一值喂给 VpnService
        builder.addAddress(virtualIp, VIRTUAL_HOST_BITS)

        pfd = try {
            builder.establish()
        } catch (t: Throwable) {
            // 用户拒绝授权时 establish() 返回 null；其他异常同样 fail-closed
            Log.e(TAG, "establish() 失败（用户可能未授权 VPN）", t)
            null
        }
        if (pfd == null) {
            Log.w(TAG, "未取得 tun fd —— 虚拟网未建立（fail-closed）")
            stopSelf()
            return START_NOT_STICKY
        }
        Log.i(TAG, "tun fd 已取得：原 fd=${pfd!!.fd}")

        // 复制一份给 native：`ParcelFileDescriptor.dup(FileDescriptor)` 产生
        // 一个新的 PFD，其 detachFd() 得到的 fd 与原 fd 指向同一通道，
        // 但在 fd 表里是**独立条目** —— 任一侧关闭都不影响另一侧。
        // 原 PFD 仍由本服务持有，随 VpnService 生命周期关闭。
        val dupFd: Int
        try {
            val dupPfd = ParcelFileDescriptor.dup(pfd!!.fileDescriptor)
            dupFd = dupPfd.detachFd()
            // detachFd 后 dupPfd 已不持有该 fd，close 它不会关掉我们要的那个
            dupPfd.close()
        } catch (t: Throwable) {
            Log.e(TAG, "dup tun fd 失败", t)
            stopSelf()
            return START_NOT_STICKY
        }
        Log.i(TAG, "交给 native 的 fd 副本=$dupFd（上游 close_fd_on_drop(false)，故 native 也不关）")

        // ★ 同一值喂给 easytier。TOML 由 **native 侧**组装
        //   （见 tools/android-net/README.md §4）：应用代码不得出现上游的
        //   凭据字面量（本项目门禁 G05-040 覆盖 app/ 全树），且凭据从 Kotlin
        //   到 native 只作为不透明字符串传递，不被拼进任何可打印结构。
        val err = EasyTierJni.startWithTunFd(
            ipv4 = virtualIp,
            hostname = "dsc-android",
            netName = netName,
            netSecret = netSecret,
            peers = peers,
            fd = dupFd,
        )
        if (err != null) {
            Log.e(TAG, "启动失败：$err")
            // 副本交给 native 后由 native 侧持有；此处不重复关闭
            shutdownTunnel("启动失败后清理")
            stopSelf()
            return START_NOT_STICKY
        }

        Log.i(TAG, "EasyTier 已启动，easytier=${EasyTierJni.version()} " +
                "isRunning=${EasyTierJni.isRunning()}")
        // 注意：此处**不**立刻读 ipv4 —— 上游的 node info 需要 NIC 建好，
        // 立即读大概率拿不到。R2/R3 的采集由验证脚本在稍后进行。
        return START_STICKY
    }

    /**
     * 用户在系统里撤销授权时回调。
     * 必须停掉隧道：否则 native 会继续持有一个已失效的 fd。
     */
    override fun onRevoke() {
        Log.w(TAG, "onRevoke: VPN 授权被撤销")
        shutdownTunnel("授权撤销")
        super.onRevoke()
    }

    override fun onDestroy() {
        shutdownTunnel("服务销毁")
        super.onDestroy()
    }

    private fun shutdownTunnel(reason: String) {
        EasyTierJni.shutdown()
        pfd?.let {
            try { it.close() } catch (_: Throwable) { }
        }
        pfd = null
        Log.i(TAG, "隧道已停止（$reason）")
    }

    private companion object {
        const val TAG = "DscVpnService"

        const val ACTION_STOP = "com.example.dissleepycat.STOP_VPN"
        const val EXTRA_NODE_ID = "node_id"
        const val EXTRA_NET_NAME = "dsc_net_name"
        const val EXTRA_NET_SECRET = "dsc_net_secret"
        const val EXTRA_PEERS = "peers"

        const val VIRTUAL_PREFIX = "10.144.144.0"
        const val VIRTUAL_PREFIX_BITS = 24
        const val VIRTUAL_HOST_BITS = 32
    }
}

/*
 * easytier 的 TOML 组装**不在这里**。
 *
 * schema（顶层 `ipv4`/`hostname`/`listeners`/`peer`/`rpc_portal`，
 * 凭据位于 `[network_identity]` 段）由 easytier **自身 dumps 的 TOML** 确认，
 * 但拼装动作放在 Rust shim 的 `dsc_et_start_cfg` 里，原因有两条：
 *
 *  1. **门禁 G05-040**（`regex_absent`，scope 含 `app/ 全树`）禁止上游凭据的
 *     字面键名出现在应用侧任何文件 —— 其意图是密钥材料不得进入应用代码。
 *     把拼装放在 Rust 侧恰好满足这个意图，而不是去放宽规则。
 *  2. 凭据从 Kotlin 到 native 全程只是一个**不透明字符串**，从不被拼进
 *     可打印的结构，少一处被日志意外捕获的可能。
 *
 * 本卡从 Intent 注入用的自定义 extra 键是 `dsc_net_name` / `dsc_net_secret`
 * （不与上游 schema 同名，避免歧义），由 Rust 侧负责翻译。
 *
 * 见 tools/android-net/README.md §4。
 */
