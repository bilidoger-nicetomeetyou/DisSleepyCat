package com.example.dissleepycat

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import com.example.dissleepycat.core.framework.VirtualIpDeriver

/**
 * 虚拟网接入的启动编排 —— CARD-ANDROID-NET-001B。
 *
 * ## 为什么单独成文件而不是塞进 [DscVpnService]
 *
 * [DscVpnService] 只负责「拿到 tun fd 并交给 native」，
 * 而「要不要授权 / 授权前要准备什么 / node_id 从哪来」属于**编排**，
 * 职责不同。更实际的原因是：服务类不能自己调 `VpnService.prepare()`
 * （那必须由 Activity/前台 Context 发起）。
 *
 * ## 授权流程
 *
 * `VpnService.prepare()` 返回 null 表示**已授权**；返回 Intent 时必须
 * 由用户确认。这不是模态弹窗路径 —— 它是 Android 对 VPN 授权的**唯一**
 * 正式机制，且为一次性（本卡范围内）。
 *
 * ## 不提供任何调试后门
 *
 * 无 exported 组件、无隐藏 extra、无仅 debug 生效的开关。
 * [start] 的三个入参全部来自带外物料（0600），APK 内不含任何 secret。
 */
object VpnNetCoordinator {

    private const val TAG = "DscVpnNet"

    /** 虚拟网段（冻结契约）。 */
    const val VIRTUAL_PREFIX = "10.144.144.0"
    const val VIRTUAL_PREFIX_BITS = 24

    /**
     * 启动虚拟网接入。
     *
     * @param context 前台 Context（需 Activity 或 Application）
     * @param nodeId  设备身份派生的 node_id（`dsn:` 前缀）
     * @param netName / netSecret 带外物料；**不得**有默认值
     * @param peers   要连接的 EasyTier 对端（`tcp://host:port` 列表）
     * @return null 表示成功；否则为人类可读的原因
     */
    fun start(
        context: Context,
        nodeId: String,
        netName: String,
        netSecret: String,
        peers: List<String>,
    ): String? {
        if (nodeId.isBlank() || !nodeId.startsWith("dsn:")) {
            return "node_id 非法：$nodeId"
        }
        if (netName.isBlank()) return "网络名为空（不提供默认值）"
        if (netSecret.isBlank()) return "凭据为空（不提供默认值）"

        val derivedIp = VirtualIpDeriver.derive(nodeId)
        Log.i(TAG, "准备启动：node_id=$nodeId 派生虚拟 IP=$derivedIp  对端=$peers")

        // 已授权？prepare() 返回 null 即为已授权
        val consent = VpnService.prepare(context)
        if (consent != null) {
            Log.i(TAG, "尚未授权 VPN，需用户确认")
            return "NEEDS_CONSENT"
        }

        val intent = Intent(context, DscVpnService::class.java).apply {
            putExtra("node_id", nodeId)
            putExtra("dsc_net_name", netName)
            putExtra("dsc_net_secret", netSecret)
            putExtra("peers", peers.toTypedArray())
        }
        // ★ 必须用 startService()，**不能**用 startForegroundService()。
        //
        // 001B 写的是 `if (SDK_INT >= O) startForegroundService(intent)`，
        // 而 DscVpnService 是普通 VpnService，从不调用 startForeground()。
        // 于是 Android 在数秒后按 ForegroundServiceDidNotStartInTime 杀掉它，
        // 表现为「日志里 EasyTier 已启动、tun0 也建好了，但几秒后连接就没了」——
        // 001C 实测：
        //   E ActivityManager: Reason: Context.startForegroundService()
        //     did not then call Service.startForeground()
        //
        // 改用 startService()：调用点在**前台 Activity**（用户点了按钮），
        // 符合 Android 对后台服务启动的限制；且 VpnService 由框架赋予
        // 特权 adj，不会被 oom 回收 —— 不需要前台通知，也不需要声明
        // foregroundServiceType。
        try {
            context.startService(intent)
        } catch (e: IllegalStateException) {
            // Android 8+ 在后台启动普通服务会抛此异常。
            // 正常流程下调用点在前台 Activity，不会走到；走到说明调用点不对。
            Log.e(TAG, "startService 失败（是否在后台？）: ${e.message}")
            return "无法启动服务：${e.message}"
        }
        Log.i(TAG, "已请求启动 DscVpnService")
        return null
    }

    /**
     * 生成授权 Intent（供 Activity 的 `startActivityForResult` 使用）。
     *
     * 与 [start] 分开是因为**授权**必须由 Activity 发起结果回调，
     * 而 [start] 只能启动服务。
     */
    fun consentIntent(context: Context): Intent? = VpnService.prepare(context)

    fun stop(context: Context) {
        context.startService(
            Intent(context, DscVpnService::class.java)
                .setAction("com.example.dissleepycat.STOP_VPN")
        )
        Log.i(TAG, "已请求停止")
    }
}