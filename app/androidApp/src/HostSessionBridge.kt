package com.example.dissleepycat

import android.content.Context
import android.content.Intent
import com.example.dissleepycat.frontend.HostPolicy
import com.example.dissleepycat.frontend.HostSessionState
import com.example.dissleepycat.frontend.PassiveLinkState
import com.example.dissleepycat.frontend.ServiceCommand

/**
 * 会话状态 → 前台服务启停 的桥接 —— PROJECT-001L。
 *
 * ## 它补上的是什么缺口
 *
 * PROJECT-001K 在真机上发现：`ForegroundHostService` **没有任何调用方**。
 * `DisSleepyCatApplication.hostSessionState` 恒为 `UNKNOWN`，
 * 而 `HostPolicy.requiresForegroundService(UNKNOWN)` 恒 false
 * → 服务即使被启动也会立即 `stopForegroundAndSelf()`。
 *
 * 后果是 R-36 / R-38 里「前台服务在权限齐备时**真的启动**」这一项
 * **在任何环境下都无法验证** —— 不是缺设备，是缺这条接线。
 *
 * ## 它刻意不做什么（约束 28）
 *
 * | 不做 | 归属 |
 * ---|---|
 * | 建立 / 协商 mTLS 通道 | PROJECT-002 |
 * | 产生或推断会话状态 | PROJECT-002（`EvaluateRequirement` 在服务端） |
 * | 判断是否降级、是否继续采集 | `HostDecision.decide`（frontend-core） |
 * | 决定表面该显示什么 | `HostPolicy.surfaceFor`（frontend-core） |
 *
 * 本类只做一件事：**把已有状态翻译成"启动/停止服务"并执行**。
 * 判定一律委托给 [HostPolicy.serviceCommand]，
 * 因此这里**不存在**第二条启停规则 —— 也就不可能绕过
 * `requiresForegroundService`（那由 frontend-core 的测试逐态锁定）。
 *
 * ## 为什么 `sync` 而不是两个方法
 *
 * 会话状态会被高频变更。若提供 `startService()` / `stopService()` 两个入口，
 * 调用方就要自己记住"现在是否已在运行"，那正是幂等性丢失的地方。
 * `sync` 只接收**目标状态**，幂等由 [HostPolicy.serviceCommand] 保证
 * （已在 JVM 上逐态测试），重复调用同一状态不产生额外动作。
 *
 * @param context Application context（不能用 Activity，否则泄漏）
 */
class HostSessionBridge(private val context: Context) {

    /**
     * 前台服务当前是否在运行。
     *
     * 由本类维护，而不是每次去问系统：`dumpsys` 级别的查询在桥接路径上
     * 不可用（需要系统权限），而且会把一个纯粹的进程内决策变成异步查询。
     *
     * 初始值为 `false`：进程刚起来时服务必然还没启动。
     */
    @Volatile
    var serviceRunning: Boolean = false
        private set

    /** 最近一次同步的会话状态，供排障与测试读取（不参与判定）。 */
    @Volatile
    var lastState: HostSessionState = HostSessionState.UNKNOWN
        private set

    /**
     * 按当前会话状态同步前台服务。
     *
     * @param state 会话状态。**本类不解释它从哪来**（PROJECT-002 的领域）。
     * @param passive 被动链路状态。仅用于日志记录 —— 前台服务启停
     *   **不看**它：那会让 `HostDecision.decide` 与桥接出现两个 oracle。
     */
    fun sync(state: HostSessionState, passive: PassiveLinkState) {
        lastState = state
        val command = HostPolicy.serviceCommand(state, serviceRunning)
        // 每次同步都留一行可观测记录。理由：这是本项目唯一能把
        // 「会话状态变了但服务没动」与「会话状态没变」区分开的证据。
        // PROJECT-001K 曾因为前台服务既无调用方也无日志，
        // 导致「服务为什么没启动」在真机上完全不可诊断。
        //
        // 只记录状态名与命令，**不记录**任何账户/模板/密钥相关信息。
        android.util.Log.d(
            TAG,
            "sync state=$state passive=$passive running=$serviceRunning -> $command",
        )
        when (command) {
            ServiceCommand.START -> start()
            ServiceCommand.STOP -> stop()
            ServiceCommand.NONE -> Unit
        }
    }

    private fun start() {
        // minSdk 29 >= 26，startForegroundService 一定可用。
        //
        // 若平台因权限不足（API 34+ 缺 FOREGROUND_SERVICE_*）拒绝启动，
        // Service 内部的 preflightApi34 会捕获并降级 —— 降级路径唯一，
        // 不在这里复制一份判定（001I 的教训：两个 oracle 必然分叉）。
        //
        // 注意此处**不捕获异常**：启动失败属于应当让人看见的故障，
        // 静默吞掉会让"服务没起来"表现为"状态没变"。
        val intent = Intent(context, ForegroundHostService::class.java)
        context.startForegroundService(intent)
        serviceRunning = true
        android.util.Log.i(TAG, "前台服务已按会话状态启动（state=$lastState）")
    }

    private fun stop() {
        val intent = Intent(context, ForegroundHostService::class.java)
        context.stopService(intent)
        serviceRunning = false
        android.util.Log.i(TAG, "前台服务已按会话状态停止（state=$lastState）")
    }

    companion object {
        private const val TAG = "HostSessionBridge"
    }
}