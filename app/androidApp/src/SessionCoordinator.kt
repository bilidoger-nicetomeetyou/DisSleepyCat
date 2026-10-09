package com.example.dissleepycat

import com.example.dissleepycat.core.session.SessionState
import com.example.dissleepycat.core.session.SessionStateMachine
import com.example.dissleepycat.frontend.HostSessionState
import com.example.dissleepycat.frontend.PassiveLinkState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 会话建立触发与状态驱动 —— PROJECT-001M / PROJECT-002B。
 *
 * ## 它补上的缺口
 *
 * PROJECT-001L 发现：`hostSessionState` 自.application 接线后仍恒为
 * `UNKNOWN`，因为**没有任何合法调用方能产生非 `UNKNOWN` 的会话状态**。
 * 本类就是那个调用方 —— 但请注意它**只触发**，不伪造：
 *
 *   进程启动（真实事件：用户打开了 app）
 *     -> attemptSession()
 *        -> HostDependencies.channelFactory.open(...)   // 真实 mTLS 通道
 *           -> 今天抛 NotImplementedError（归 PROJECT-003，需 TEE/KeyChain）
 *        -> 捕获 -> 记录真实原因 -> **状态保持 UNKNOWN**
 *
 * ## 为什么触发点是"进程启动"
 *
 * 契约把本节点定义为**对等服务端节点**（ADR-003），一个节点启动后
 * 尝试与对等方建立会话是它的本职行为。这不是"为了测试而设的钩子"，
 * 而是产品本身的正常路径 —— 因此满足约束 27（触发来自真实事件）。
 *
 * ## 为什么失败时状态保持 UNKNOWN（而不是 NEGOTIATING）
 *
 * `SessionStateMachine` 的相变表是**冻结**的：握手失败"不产生任何状态"
 * （PROJECT-002 `SessionCoordinator.establish` 的契约注释）。
 * 若在通道还没建立时就把状态推到 `NEGOTIATING`，等于**伪造状态** ——
 * 那会让 `requiresForegroundService(NEGOTIATING)` 为 true，
 * 前台服务在一个不存在的会话上常驻。违反约束 26。
 *
 * ## 不实现的东西（约束 26 / 28）
 *
 * | 不做 | 归属 |
 * |---|---|
 * | 握手协议（HandshakeEngine / HandshakeRequest） | PROJECT-002 + `server` 模块 |
 * | mTLS 通道建立 | PROJECT-003（需 TEE / KeyChain / StrongBox） |
 * | attestation 链 | PROJECT-003（无 TEE 样本，源码注释已登记） |
 * | 会话相变规则 | PROJECT-002 的 `SessionStateMachine`（**不复制**） |
 *
 * ## PROJECT-001N 的变化：上述阻塞**已解除**
 *
 * PROJECT-001M 记录了两条阻塞；001N（PROJECT-002C）都解决了：
 *
 *   ① `//server` 依赖令 ktor jar 撞车 → 会话核心下沉到 **`core-session`**
 *      模块（`kmp/lib`，platforms `[jvm, android]`，不含 wasmJs），
 *      androidApp 依赖它即可，**不再拉 ktor**。
 *   ② 移进 `core` 会破坏 wasmJs → 改为**独立模块**而非 core 的源码集：
 *      amper 0.13.0 把 `src` 目录下全树对每个平台编译，没有源码集逃生口；
 *      `core-session` 不声明 wasmJs，那些文件就根本不会被 wasmJs 编译。
 *
 * 于是本类现在**真的调用冻结的 6 态相变表**（`SessionStateMachine`），
 * 而不是自己在 frontend-core 里另写一份 —— 后者会是第二个 oracle（约束 26）。
 *
 * @param channelFactory 已装配的 mTLS 通道工厂。今天的实现是
 *   [HostDependencies.PendingChannelFactory]，`open()` 显式抛异常。
 * @param onEstablished 状态已推进时的回调（喂给 HostSessionBridge）。
 * @param onUnavailable 会话无法建立时的回调，携带真实原因。
 */
class SessionCoordinator(
    private val channelFactory: HostDependencies.ChannelFactory,
    private val onEstablished: (HostSessionState, PassiveLinkState) -> Unit,
    private val onUnavailable: (String) -> Unit,
) {

    /** 当前会话状态。**只会因成功推进而改变**，不会因失败被伪造。 */
    @Volatile
    var state: HostSessionState = HostSessionState.UNKNOWN
        private set

    /** 是否已经尝试过。避免进程内重复触发（本类是幂等的）。 */
    @Volatile
    private var attempted = false

    /**
     * 尝试建立一次会话。
     *
     * 幂等：已尝试过则直接返回。重复触发会在真机上表现为
     * 反复抛同一异常并反复记日志。
     *
     * 之所以不是 `suspend`：调用方是 `Application.onCreate`（非挂起上下文），
     * 而 [HostDependencies.ChannelFactory.open] 是挂起函数
     * （真实 mTLS 握手必须异步，阻塞主线程会直接 ANR）。
     * 因此这里用 [scope] 起一个协程，把异步性收在coordinator 内部 ——
     * 调用方不需要知道会话建立是异步的。
     */
    fun attemptSession(peerNodeId: String) {
        if (attempted) return
        attempted = true

        // 没有身份就没有可寻址的对等方。node_id 由 TEE 派生的设备身份产生
        // （PROJECT-003 DeviceIdentity），今天**拿不到**。
        //
        // 这里提前返回而不是拿一个占位 IP 去撞 `open()`：
        // `PendingChannelFactory.open` 第一件事就是
        //   require(virtualIpv4.startsWith("10.144.144."))
        // 传空串会让那个**冻结的契约检查**报 IllegalArgumentException ——
        // 那会把"我们还没有身份"伪装成"网段配置错了"，方向完全错了。
        //（PROJECT-001M 真机上正是这样把 app 搞崩的。）
        if (peerNodeId.isEmpty()) {
            onUnavailable(
                "本节点身份尚未派生（node_id 归 PROJECT-003 TEE），" +
                    "暂无可寻址对等方",
            )
            return
        }

        scope.launch {
            // 通道是握手的前置：没有通道就没有 tls_exporter，
            // 而 HandshakeEngine 对空 tls_exporter 是明确拒绝
            // （ERR_INTERNAL_INVARIANT，"无通道绑定的会话不可建立"）。
            //
            // 这里**不捕获异常后置 NEGOTIATING**：那会让服务在一个
            // 不存在的会话上常驻（见类注释）。
            //
            // 之所以捕获 Exception 而不是逐个精确类型：本尝试是
            // **尽力而为的后台工作**，任何失败都不得让进程死掉。
            // PROJECT-001M 实测：只捕 NotImplementedError 时，
            // 一个 IllegalArgumentException 就足以 FATAL crash。
            // 但 CancellationException 必须原样抛出，否则协程取消失效。
            val channel = try {
                channelFactory.open(peerNodeId, VIRTUAL_IP_PLACEHOLDER)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onUnavailable(
                    "mTLS 通道不可用（${e::class.simpleName}）: ${e.message}",
                )
                return@launch
            }

            // 到这里说明通道真的建立了。**当前代码路径走不到这里** ——
            // 下面的推进逻辑是给 PROJECT-003 落地后准备的，但它不是
            // "预先写好的假实现"：它只在 `channel.tlsExporter` 非空时推进。
            if (channel.tlsExporter.isEmpty()) {
                onUnavailable("通道缺少 tls_exporter（ADR-005 通道绑定不可用）")
                return@launch
            }

            // 到这里说明通道真的建立了。推进**冻结的** 6 态相变表 ——
            // UNKNOWN -> NEGOTIATING -> ACTIVE，逐条走
            // SessionStateMachine.LEGAL_TRANSITIONS，不在这里另写规则。
            //
            // ⚠ 相变表是唯一 oracle（PROJECT-002）。本类只**驱动**它，
            //   不解释它：任何"某相变应该合法"的判断都在
            //   core-session 的 SessionStateMachine 里，由 server 的
            //   193 个测试锁定。
            val machine = SessionStateMachine(sessionId = peerNodeId)
            if (!machine.tryTransition(SessionState.SESSION_NEGOTIATING)) {
                onUnavailable("UNKNOWN -> NEGOTIATING 被冻结相变表拒绝（不应发生）")
                return@launch
            }
            if (!machine.tryTransition(SessionState.SESSION_ACTIVE)) {
                onUnavailable("NEGOTIATING -> ACTIVE 被冻结相变表拒绝（不应发生）")
                return@launch
            }
            state = machine.state.toHostSessionState()
            onEstablished(state, PassiveLinkState.LINK_STATE)
        }
    }

    /** 进程级作用域：一次会话尝试的寿命不超过进程本身。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    companion object {
        /**
         * 虚拟 IP 占位。
         *
         * 真实值由 `VirtualIpDeriver.derive(nodeId)` 从 node_id 确定性推导
         * （ADR-004 F-10，必须落在 10.144.144.0/24）。这里之所以是占位，
         * 是因为**本节点自己的 node_id 也来自 TEE 派生**（PROJECT-003），
         * 拿不到 node_id 就无法推导。写死一个 IP 会违反确定性推导要求。
         */
        const val VIRTUAL_IP_PLACEHOLDER = ""
    }
}

/**
 * 冻结的 `SessionState` -> frontend-core 的 `HostSessionState`。
 *
 * 两份枚举**按 id 一一对应**（两边都有 6 态，id 0..5）。
 * 这是**翻译**，不是第二个 oracle：
 *   - 状态**语义**仍由 `core-session` 的相变表唯一决定；
 *   - frontend-core 只负责"这个态要不要常驻前台"之类的宿主策略。
 *
 * 用 `when` 穷尽而非 `entries.firstOrNull { it.id == ... }`：
 * 日后新增态时这里会**编译失败**，而不是静默映射到 UNKNOWN ——
 * 后者会让"新状态被当成未知状态"这种退化无声发生。
 */
private fun SessionState.toHostSessionState(): HostSessionState = when (this) {
    SessionState.SESSION_UNKNOWN -> HostSessionState.UNKNOWN
    SessionState.SESSION_NEGOTIATING -> HostSessionState.NEGOTIATING
    SessionState.SESSION_ACTIVE -> HostSessionState.ACTIVE
    SessionState.SESSION_DEGRADED -> HostSessionState.DEGRADED
    SessionState.SESSION_DRAINING -> HostSessionState.DRAINING
    SessionState.SESSION_CLOSED -> HostSessionState.CLOSED
}
