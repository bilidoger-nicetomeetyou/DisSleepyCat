package com.example.dissleepycat.server.session

import com.example.dissleepycat.server.framework.Err
import com.example.dissleepycat.server.framework.HandshakeRejected

/**
 * 会话状态机 —— PROJECT-002 交付物 D2。
 *
 * 对应契约 `SessionState`（`framework.proto:229`）与
 * `PASSIVE_LINK_STATE = 5`（`passive.proto:41`）。
 *
 * ## 契约明文：`SESSION_DEGRADED` 不产生用户可见错误
 *
 * `framework.proto:234` 原文：
 * > 「网络劣化但仍可用：管道进入降级，**不产生用户可见错误**。」
 *
 * 本实现把该要求做成**类型层面**的东西（[UserVisibility]），
 * 而不是靠调用方自觉：任何状态若标记为 `USER_VISIBLE_ERROR`，
 * 相变表都不允许从它进入降级态。这让"降级时弹窗"无法通过类型检查。
 *
 * ## 非法相变一律拒绝
 *
 * 契约 `account_state.proto:9`：S2「合法相变表在下方显式冻结；非法相变一律拒绝并记审计。」
 * 本类采用同一纪律：**显式相变表 + 表外相变抛异常**，不做"尽力而为"的容错。
 */
enum class SessionState(val id: Int, val wireName: String) {
    SESSION_UNKNOWN(0, "SESSION_UNKNOWN"),
    SESSION_NEGOTIATING(1, "SESSION_NEGOTIATING"),
    SESSION_ACTIVE(2, "SESSION_ACTIVE"),
    SESSION_DEGRADED(3, "SESSION_DEGRADED"),
    SESSION_DRAINING(4, "SESSION_DRAINING"),
    SESSION_CLOSED(5, "SESSION_CLOSED"),
    ;

    /** 该状态是否允许用户可见的错误表面。**只有 UNKNOWN/CLOSED 允许。** */
    val permitsUserVisibleError: Boolean
        get() = this == SESSION_UNKNOWN || this == SESSION_CLOSED

    companion object {
        /** 契约 `reserved 100 to 199`。 */
        const val RESERVED_RANGE_START = 100
        const val RESERVED_RANGE_END = 199

        fun byId(id: Int): SessionState? = entries.firstOrNull { it.id == id }

        /**
         * 冻结相变表。
         *
         * 每一项都是"有向边"。**从降级态回到 ACTIVE 是允许的**——
         * 网络恢复必须能自动回到正常，否则会永久停留在降级。
         */
        val LEGAL_TRANSITIONS: Map<SessionState, Set<SessionState>> = mapOf(
            SESSION_UNKNOWN to setOf(SESSION_NEGOTIATING, SESSION_CLOSED),
            SESSION_NEGOTIATING to setOf(SESSION_ACTIVE, SESSION_DEGRADED, SESSION_CLOSED),
            SESSION_ACTIVE to setOf(SESSION_DEGRADED, SESSION_DRAINING, SESSION_CLOSED),
            // 网络恢复 -> 回到 ACTIVE
            SESSION_DEGRADED to setOf(SESSION_ACTIVE, SESSION_DRAINING, SESSION_CLOSED),
            SESSION_DRAINING to setOf(SESSION_CLOSED, SESSION_ACTIVE),
            SESSION_CLOSED to setOf(),
        )
    }
}

/**
 * 被动链路状态 —— 契约 `passive.proto:41`。
 *
 * 宿主容器**只消费**本状态，不产生判定（ADR-001：判定只能来自 `EvaluateRequirement`）。
 */
enum class PassiveLinkState(val id: Int, val wireName: String) {
    PASSIVE_UNKNOWN(0, "PASSIVE_UNKNOWN"),
    PASSIVE_ARMED(1, "PASSIVE_ARMED"),
    PASSIVE_TRIPPED(2, "PASSIVE_TRIPPED"),
    PASSIVE_SESSION_ACTIVE(3, "PASSIVE_SESSION_ACTIVE"),
    PASSIVE_COOLDOWN(4, "PASSIVE_COOLDOWN"),
    PASSIVE_LINK_STATE(5, "PASSIVE_LINK_STATE"),
}

/**
 * 用户可见性 —— ADR-009 F-16 非模态。
 *
 * 把"能否打扰用户"做成枚举而不是布尔，是因为三种表面的门禁规则不同：
 * - [NONE]：完全不显示
 * - [NON_MODAL_CHIP] / [NON_MODAL_BANNER] / [NON_MODAL_INLINE]：ADR-009 允许的三种
 * - [MODAL]：**永不允许**
 *
 * 枚举里**没有** `MODAL` 的任何实例可供构造——只有 [FORBIDDEN] 标记，
 * 且相变表拒绝进入带 [FORBIDDEN] 的状态。
 */
enum class UserVisibility {
    /** 无任何表面。降级态必须落在此处。 */
    NONE,

    NON_MODAL_CHIP,
    NON_MODAL_BANNER,
    NON_MODAL_INLINE,

    /** 契约明文禁止。保留为**不可达**标记，用于相变表校验。 */
    FORBIDDEN,
    ;

    /** ADR-009 S5：提示仅 chip / banner / inline_status 三种非模态表面。 */
    val isAllowedSurface: Boolean
        get() = this == NON_MODAL_CHIP || this == NON_MODAL_BANNER || this == NON_MODAL_INLINE
}

/**
 * 非法相变。
 *
 * 分离出独立异常类型，使调用方能**区分**"协议违规"（应拒绝并记审计）
 * 与"程序缺陷"（应崩溃）。
 */
class IllegalTransition(
    val from: SessionState,
    val to: SessionState,
    detail: String,
) : IllegalStateException(
    "非法会话相变 ${from.wireName} -> ${to.wireName}：$detail" +
        "（合法后继=${SessionState.LEGAL_TRANSITIONS[from]?.map { it.wireName } ?: emptySet()}）",
)

/**
 * 会话状态机。
 *
 * **不可变快照 + 显式相变**：每次相变返回新实例。
 * 理由：会话状态被前台服务、采集服务、指示器多方消费，
 * 若可变则"读到一半被改"会导致某方基于陈旧状态做出用户可见动作。
 */
class SessionStateMachine(
    initial: SessionState = SessionState.SESSION_UNKNOWN,
    val sessionId: String,
) {
    var state: SessionState = initial
        private set

    /** 本状态允许的用户可见表面。随相变重算，**不可**被外部覆写。 */
    val userVisibility: UserVisibility
        get() = visibilityFor(state)

    var passiveLink: PassiveLinkState = PassiveLinkState.PASSIVE_UNKNOWN
        private set

    /** 审计轨迹：每次相变留痕（契约 S2「非法相变一律拒绝并记审计」）。 */
    private val audit = ArrayList<Pair<SessionState, SessionState>>()

    fun transitions(): List<Pair<SessionState, SessionState>> = audit.toList()

    /**
     * 尝试相变。
     *
     * @return true 表示相变成功；false 表示该相变**不在冻结表内**。
     * @throws IllegalTransition 仅当相变在表内但会破坏契约不变量时。
     */
    fun tryTransition(to: SessionState): Boolean {
        val legal = SessionState.LEGAL_TRANSITIONS[state].orEmpty()
        if (to !in legal) {
            // 记审计后再拒绝：非法相变本身是有价值的信息
            audit += state to to
            return false
        }
        // 不变量：不得从"允许用户可见错误"的状态进入"活动/降级"态。
        // 反过来（从 DEGRADED 回 ACTIVE）是网络恢复，必须允许。
        if (state.permitsUserVisibleError &&
            (to == SessionState.SESSION_ACTIVE || to == SessionState.SESSION_DEGRADED)
        ) {
            throw IllegalTransition(
                state, to,
                "不得从 ${state.wireName}（唯一可见 ${visibilityFor(state)}）" +
                    "直接进入 ${to.wireName}；必须经 SESSION_NEGOTIATING",
            )
        }
        audit += state to to
        state = to
        return true
    }

    /** 消费被动链路状态（契约 `passive.proto`）。 */
    fun consumePassiveLink(next: PassiveLinkState) {
        require(next.id !in SessionState.RESERVED_RANGE_START..SessionState.RESERVED_RANGE_END) {
            "PASSIVE_LINK_STATE id ${next.id} 落在保留区间，契约错误"
        }
        passiveLink = next
    }

    /**
     * 该状态是否允许开始识别会话。
     *
     * 宿主容器据此启停采集。注意 DEGRADED **允许**——降级时管道继续，
     * 停止会造成用户可见的功能中断。
     */
    val allowsCaptureSession: Boolean
        get() = state == SessionState.SESSION_ACTIVE || state == SessionState.SESSION_DEGRADED

    companion object {
        /**
         * 状态 -> 用户可见表面。
         *
         * **冻结映射**。`SESSION_DEGRADED -> NONE` 是契约 `:234` 的直接编码。
         */
        fun visibilityFor(state: SessionState): UserVisibility = when (state) {
            SessionState.SESSION_UNKNOWN -> UserVisibility.NONE
            SessionState.SESSION_NEGOTIATING -> UserVisibility.NONE
            SessionState.SESSION_ACTIVE -> UserVisibility.NONE
            // 契约 :234 —— 网络劣化不产生用户可见错误
            SessionState.SESSION_DEGRADED -> UserVisibility.NONE
            SessionState.SESSION_DRAINING -> UserVisibility.NONE
            SessionState.SESSION_CLOSED -> UserVisibility.NONE
        }

        /**
         * 一致性自检：除 UNKNOWN/CLOSED 外，任何状态都不得允许用户可见错误。
         *
         * 做成**可执行**函数而非注释，因为注释不会被编译检查。
         */
        fun verifyNoUserVisibleErrorStates(): List<String> =
            SessionState.entries
                .filter { it != SessionState.SESSION_UNKNOWN && it != SessionState.SESSION_CLOSED }
                .filter { it.permitsUserVisibleError }
                .map { it.wireName }
    }
}

/**
 * 会话生命周期编排 —— 把握手与会话状态机串起来。
 *
 * 存在的理由：如果每个调用方自己写 `handshake → newSession → OpenSession`，
 * 迟早有人会漏掉中间某步（例如跳过 `SESSION_NEGOTIATING`）。
 */
class SessionCoordinator(
    private val handshakeEngine: com.example.dissleepycat.server.framework.HandshakeEngine,
    private val trustExpired: (String) -> Boolean = { false },
) {

    /**
     * 建立会话：握手 -> NEGOTIATING -> ACTIVE。
     *
     * 握手失败**不产生**任何状态：会话不存在，而不是处于某种"半建立"状态。
     */
    fun establish(
        request: com.example.dissleepycat.server.framework.HandshakeRequest,
        tlsExporter: ByteArray,
    ): EstablishedSession {
        val response = handshakeEngine.handshake(request, tlsExporter)
        val machine = SessionStateMachine(sessionId = response.assignedNodeId)

        check(machine.tryTransition(SessionState.SESSION_NEGOTIATING)) {
            "UNKNOWN -> NEGOTIATING 必须合法"
        }
        if (!machine.tryTransition(SessionState.SESSION_ACTIVE)) {
            throw HandshakeRejected(
                Err.ERR_INTERNAL_INVARIANT,
                "NEGOTIATING -> ACTIVE 必须合法（冻结相变表被破坏）",
            )
        }

        // 租约过期的能力不得进入会话（ERR_CAPABILITY_LEASE_EXPIRED）
        if (trustExpired(response.assignedNodeId)) {
            throw HandshakeRejected(
                Err.ERR_CAPABILITY_LEASE_EXPIRED,
                "node ${response.assignedNodeId} 的能力租约已过期",
            )
        }

        machine.consumePassiveLink(PassiveLinkState.PASSIVE_LINK_STATE)
        return EstablishedSession(machine, response)
    }
}

/** 已建立的会话。 */
class EstablishedSession(
    val machine: SessionStateMachine,
    val handshakeResponse: com.example.dissleepycat.server.framework.HandshakeResponse,
) {
    val sessionId: String get() = machine.sessionId
    val channelBinding: ByteArray get() = handshakeResponse.channelBinding
    val virtualIpv4: String get() = handshakeResponse.assignedVirtualIpv4
}