package com.example.dissleepycat.server.registration

import com.example.dissleepycat.server.account.AccountState

/**
 * 账户注册状态机 —— PROJECT-007。
 *
 * 契约：`proto/account_state/v1/account_state.proto:27`（`AccountState`）、
 * `:46-57`（**冻结相变表**）、`:59`（`StateTransitionCause`）。
 *
 * ## 契约的冻结相变表（逐条落地）
 *
 * ```
 * ABSENT        -> PROVISIONAL
 * PROVISIONAL   -> READY | DEGRADED | ABSENT          (质量回退，正常)
 * READY         -> DEGRADED | RECONCILING
 * DEGRADED      -> READY | RECONCILING | PROVISIONAL
 * RECONCILING   -> READY | DEGRADED | ABSENT
 * 禁止: READY   -> ABSENT                            (F-05 账户不可撤销)
 * ```
 *
 * ## 8b 缺席（本类**不含**）
 *
 * 契约 `:56` 有「任意 -> DEIDENTIFIED（ADR-014 唯一终态出口）」，
 * 且 `READY/DEGRADED` 均可到 `DEIDENTIFIED`。
 *
 * **本类不实现这些边，也不含 `ACCOUNT_DEIDENTIFIED` 状态、
 * 也不含 `CAUSE_DEIDENTIFICATION` 原因。**
 * 这是 R-07（`legal_input_received == false`）的强制边界。
 *
 * `AccountStateTransitionsTest.testNoSegment8bContentPresent` 对此做四层断言。
 *
 * ## 状态投影到分级可用性
 *
 * 状态机本身**不判定**分级可用性（那是 PROJECT-013 的职责）。
 * 本类提供 [projectToAvailability] 把 6 态投影为 4 类可用性，
 * 保证两者**语义一致且可核对**。
 */
enum class RegistrationState(val id: Int, val wireName: String) {
    UNKNOWN(0, "ACCOUNT_UNKNOWN"),
    ABSENT(1, "ACCOUNT_ABSENT"),
    PROVISIONAL(2, "ACCOUNT_PROVISIONAL"),
    READY(3, "ACCOUNT_READY"),
    DEGRADED(4, "ACCOUNT_DEGRADED"),
    RECONCILING(5, "ACCOUNT_RECONCILING"),

    /**
     * 去标识化（契约 `account_state.proto:41`）。
     *
     * **8b 未实现，本枚举不含该取值。**
     * 契约 `ACCOUNT_DEIDENTIFIED = 6` 的 id 因此在本类型层面**不可构造**。
     */
    ;

    companion object {
        fun byId(id: Int): RegistrationState? = entries.firstOrNull { it.id == id }

        /**
         * 冻结相变表 —— 与契约 `:47-56` 逐条一致。
         *
         * **不含任何到 DEIDENTIFIED 的边**（8b）。
         */
        val LEGAL_TRANSITIONS: Map<RegistrationState, Set<RegistrationState>> = mapOf(
            UNKNOWN to setOf(ABSENT, PROVISIONAL),

            ABSENT to setOf(PROVISIONAL),

            PROVISIONAL to setOf(READY, DEGRADED, ABSENT),

            READY to setOf(DEGRADED, RECONCILING),
            // 禁止 READY -> ABSENT（F-05 账户不可撤销）

            DEGRADED to setOf(READY, RECONCILING, PROVISIONAL),

            RECONCILING to setOf(READY, DEGRADED, ABSENT),
        )

        /**
         * 契约明文禁止的相变（`:57`）。
         *
         * 显式列出而非仅靠表外拒绝，是为了让"为什么 READY 不能回到 ABSENT"
         * 成为**可执行**的不变量检查，而不是"表里恰好没这条边"。
         */
        val FORBIDDEN_TRANSITIONS: Set<Pair<RegistrationState, RegistrationState>> = setOf(
            READY to ABSENT,          // F-05：账户不可撤销
        )

        /** 状态数断言：8a 覆盖 6 态（含 UNKNOWN 与 RECONCILING），不含 8b 终态。 */
        fun verifyStateCount(): List<String> =
            if (entries.size == 6) emptyList()
            else listOf("注册状态机应覆盖 6 态（8a 子集），实测 ${entries.size}")
    }
}

/**
 * 相变原因 —— 契约 `StateTransitionCause`（`:59`）的 **8a 子集**。
 *
 * **不含 `CAUSE_DEIDENTIFICATION = 7`**（8b / ADR-014）。
 */
enum class TransitionCause(val id: Int, val wireName: String) {
    UNKNOWN(0, "CAUSE_UNKNOWN"),
    TEMPLATE_LINKED(1, "CAUSE_TEMPLATE_LINKED"),
    QUALITY_FALLEN(2, "CAUSE_QUALITY_FALLEN"),
    RECOVERY_RECOVERED(3, "CAUSE_RECOVERY_RECOVERED"),
    WITNESS_CONFLICT(4, "CAUSE_WITNESS_CONFLICT"),
    REPLICA_CAUGHT_UP(5, "CAUSE_REPLICA_CAUGHT_UP"),
    AUGMENT_IMPROVED(6, "CAUSE_AUGMENT_IMPROVED"),
    // CAUSE_DEIDENTIFICATION = 7 —— 8b 未实现，故不声明
    ;

    companion object {
        fun byId(id: Int): TransitionCause? = entries.firstOrNull { it.id == id }
    }
}

/** 一次相变的记录。契约 `StateTransition`（`:72`）。 */
data class TransitionRecord(
    val from: RegistrationState,
    val to: RegistrationState,
    val cause: TransitionCause,
    val atUnixMs: Long,
    val stateVersion: Long,
    /** false = 非法相变被拒绝（已记审计）。 */
    val accepted: Boolean,
)

/**
 * 非法相变 —— 与"未定义的行为"严格区分。
 *
 * 契约 S2：「合法相变表在下方显式冻结；非法相变一律**拒绝并记审计**。」
 * 注意契约用的是"拒绝"而非"抛异常"，因此默认行为是返回 false；
 * 仅当调用方**显式要求**时才抛（本类提供 [requireTransition]）。
 */
class IllegalAccountTransition(
    val from: RegistrationState,
    val to: RegistrationState,
    detail: String,
) : IllegalStateException(
    "非法账户相变 ${from.wireName} -> ${to.wireName}: $detail" +
        "（合法后继=${RegistrationState.LEGAL_TRANSITIONS[from]?.map { it.wireName } ?: emptySet()}）",
)

/**
 * 账户注册状态机 —— PROJECT-007 主体。
 *
 * ## 三个设计要点
 *
 * 1. **非法相变拒绝并记审计**（契约 S2）。返回值而非抛异常——
 *    因为相变事件来自外部输入（网络消息、反熵对账），抛异常会让
 *    一个恶意或错误的消息打崩处理循环。
 * 2. **`state_version` 单调递增**：契约 S6「状态推送为合并增量，
 *    带 state_version 供客户端丢弃陈旧更新」。因此版本只在**被接受**的
 *    相变时递增；被拒绝的相变不消耗版本号（否则会凭空产生空洞）。
 * 3. **F-05 不可撤销**：READY -> ABSENT 被显式列为禁止并断言。
 */
class AccountStateMachine(
    initial: RegistrationState = RegistrationState.UNKNOWN,
    initialStateVersion: Long = 0L,
) {
    var state: RegistrationState = initial
        private set

    var stateVersion: Long = initialStateVersion
        private set

    private val audit = ArrayList<TransitionRecord>()

    /** 全部审计记录（含被拒绝的非法相变）。 */
    fun transitions(): List<TransitionRecord> = audit.toList()

    /** 被拒绝的非法相变数。持续增长说明有对端在发非法状态。 */
    fun rejectedCount(): Int = audit.count { !it.accepted }

    /**
     * 尝试相变。
     *
     * @return true 表示相变被接受；false 表示被拒绝（**已记审计**）
     */
    fun tryTransition(
        to: RegistrationState,
        cause: TransitionCause,
        nowUnixMs: Long,
    ): Boolean {
        val from = state
        val forbidden = RegistrationState.FORBIDDEN_TRANSITIONS.contains(from to to)
        val legal = RegistrationState.LEGAL_TRANSITIONS[from].orEmpty().contains(to)

        if (forbidden || !legal) {
            // 契约 S2：拒绝**并记审计**
            audit += TransitionRecord(from, to, cause, nowUnixMs, stateVersion, accepted = false)
            return false
        }

        // F-05 二次守卫：即使表被误改，READY -> ABSENT 也必须失败
        if (forbidden) {
            audit += TransitionRecord(from, to, cause, nowUnixMs, stateVersion, accepted = false)
            return false
        }

        state = to
        stateVersion++
        audit += TransitionRecord(from, to, cause, nowUnixMs, stateVersion, accepted = true)
        return true
    }

    /** 需要相变必须成功时的变体。失败即抛——用于服务端内部编排。 */
    fun requireTransition(to: RegistrationState, cause: TransitionCause, nowUnixMs: Long) {
        if (!tryTransition(to, cause, nowUnixMs)) {
            throw IllegalAccountTransition(
                state, to,
                "requireTransition：调用方假定该相变必然合法",
            )
        }
    }

    /**
     * 应用服务端推送的状态（`WatchAccountState` 的合并增量）。
     *
     * 契约 S6：带 `state_version` 供客户端**丢弃陈旧更新**。
     * 因此版本号不大于本地的一律丢弃。
     */
    fun applyRemoteSnapshot(
        remote: RegistrationState,
        remoteVersion: Long,
        nowUnixMs: Long,
    ): ApplyOutcome {
        // 1. 陈旧更新：契约 S6 要求客户端丢弃版本不大于本地的推送
        if (remoteVersion <= stateVersion) return ApplyOutcome.STALE_DISCARDED

        // 2. 版本更新但状态未变：只推进版本号，不消耗一次相变
        if (remote == state) {
            stateVersion = remoteVersion
            return ApplyOutcome.VERSION_ADVANCED
        }

        // 3. 正常应用（若相变非法则 tryTransition 返回 false）
        return if (tryTransition(remote, TransitionCause.UNKNOWN, nowUnixMs)) {
            ApplyOutcome.APPLIED
        } else {
            ApplyOutcome.REJECTED
        }
    }

    /** 应用结果。 */
    enum class ApplyOutcome {
        APPLIED,
        STALE_DISCARDED,
        VERSION_ADVANCED,
        REJECTED,
    }

    companion object {
        /**
         * 状态 -> 分级可用性投影（与 PROJECT-013 的 `AccountAvailability` 对齐）。
         *
         * | 状态 | 可用性 |
         * |---|---|
         * | UNKNOWN | ABSENT |
         * | ABSENT | ABSENT |
         * | PROVISIONAL | PROVISIONAL |
         * | READY | READY |
         * | DEGRADED | DEGRADED |
         * | RECONCILING | **DEGRADED** |
         *
         * `RECONCILING -> DEGRADED` 的理由：契约 `:38-39` 明写
         * 「本节点副本与见证方不一致，对账中。**明确不是面向用户的错误状态**」。
         * 因此它在可用性上等价于 DEGRADED，而非 PENDING。
         */
        fun projectToAvailability(state: RegistrationState): com.example.dissleepycat.server.passive.AccountAvailability =
            when (state) {
                RegistrationState.UNKNOWN -> com.example.dissleepycat.server.passive.AccountAvailability.ABSENT
                RegistrationState.ABSENT -> com.example.dissleepycat.server.passive.AccountAvailability.ABSENT
                RegistrationState.PROVISIONAL -> com.example.dissleepycat.server.passive.AccountAvailability.PROVISIONAL
                RegistrationState.READY -> com.example.dissleepycat.server.passive.AccountAvailability.READY
                RegistrationState.DEGRADED -> com.example.dissleepycat.server.passive.AccountAvailability.DEGRADED
                RegistrationState.RECONCILING -> com.example.dissleepycat.server.passive.AccountAvailability.DEGRADED
            }

        /** 与 PROJECT-008a 的 `AccountState` 枚举对齐（后者刻意不含 RECONCILING 与 8b 终态）。 */
        fun toAccountState(state: RegistrationState): AccountState? = when (state) {
            RegistrationState.UNKNOWN -> AccountState.ACCOUNT_UNKNOWN
            RegistrationState.ABSENT -> AccountState.ACCOUNT_ABSENT
            RegistrationState.PROVISIONAL -> AccountState.ACCOUNT_PROVISIONAL
            RegistrationState.READY -> AccountState.ACCOUNT_READY
            RegistrationState.DEGRADED -> AccountState.ACCOUNT_DEGRADED
            // PROJECT-008a 的枚举不含 RECONCILING —— 8a 视图下它并入 DEGRADED
            RegistrationState.RECONCILING -> AccountState.ACCOUNT_DEGRADED
        }
    }
}