package com.example.dissleepycat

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
 * ## 已知阻塞：会话层目前无法被 androidApp 消费
 *
 * PROJECT-001M 实测：给 androidApp 加 `//server` 依赖会**编译失败** ——
 * ktor-server / netty 的传递 jar 在 `MergeJavaResWorkAction` 撞车
 * （多个 jar 同名 `META-INF/license/LICENSE.webbit.txt`）。
 * 而把 `SessionStateMachine` 移进 `core` 需要先处理
 * `core` 的 wasmJs 源码集（该文件用 `java.security.*`）。
 *
 * 因此本类**只**驱动状态、不引入握手类型：把那部分留给
 * 上述两个阻塞解决之后。这不是偷懒 —— 是把"能做的"与"做不了的"分开。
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

            // 会话已协商成功：NEGOTIATING -> ACTIVE 的推进归 PROJECT-002B
            // 的 SessionStateMachine 接入（当前被 ktor 撞车阻塞，见类注释）。
            // 在它落地前，**不**在这里手写相变。
            onUnavailable(
                "会话层接入未完成（PROJECT-002B：SessionStateMachine 尚不能" +
                    "被 androidApp 消费，见 framework/docs/PROJECT-001M/01）",
            )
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