package com.example.dissleepycat.server.registration

import com.example.dissleepycat.server.account.AccountResolver
import com.example.dissleepycat.server.account.StoreClass
import com.example.dissleepycat.server.derivation.TemplateBundle
import com.example.dissleepycat.server.ledger.AccountLedgerService
import com.example.dissleepycat.server.ledger.ArbitrationResult
import com.example.dissleepycat.server.passive.AccountAvailability
import com.example.dissleepycat.server.passive.ModalityTier
import com.example.dissleepycat.server.passive.TierAvailability

/**
 * 账户注册编排 —— PROJECT-007 / B2（依赖 PROJECT-008a）。
 *
 * 把 [AccountStateMachine] 与 [AccountLedgerService] 接起来：
 * 派生成功 → 状态推进；派生失败 → 状态不动（**不得**留下半建立状态）。
 *
 * ## 关键纪律
 *
 * | # | 纪律 | 依据 |
 * |---|---|---|
 * | 1 | 派生失败**不改状态**，也不写账本 | 半建立状态会让 `EvaluateRequirement` 给出错误结论 |
 * | 2 | 状态推进**必须**伴随账本写入成功 | 状态与账本不一致 = 幽灵账户 |
 * | 3 | 幂等 upsert 命中时**不推进**状态 | 重复注册不应改变账户语义 |
 * | 4 | 账本出现同 seq 冲突 → 状态进 `RECONCILING` | 契约 `:38`：副本与见证方不一致，对账中 |
 */
class RegistrationCoordinator(
    private val resolver: AccountResolver,
    private val ledger: AccountLedgerService,
) {
    private val machine = AccountStateMachine()

    /**
     * 本协调器当前持有的账户标识。
     *
     * ## 为什么必须暴露它（PROJECT-001H C）
     *
     * 此前调用方要触发见证冲突只能自己重新解析一遍模板包才能拿到 `account_id`：
     *
     * ```kotlin
     * onWitnessConflict(c, accountId)   // accountId 从哪来？只能重新 resolve 一次
     * ```
     *
     * 那不只是啰嗦，而是**正确性风险**：重新解析依赖当下的 fixture / 派生器状态，
     * 若期间状态漂移，传进去的就是**另一个**账户 id，而方法不会报错
     * —— 账户仲裁在错误的账户上进行。
     *
     * `null` 表示尚未注册（还没有任何账户归属），此时状态只能是
     * `UNKNOWN` / `ABSENT`。返回可空而不是抛异常，是为了让调用方能
     * 把「还没注册」当正常业务分支处理，而不是当异常。
     */
    var accountId: String? = null
        private set

    val state: RegistrationState get() = machine.state
    val stateVersion: Long get() = machine.stateVersion
    fun transitions(): List<TransitionRecord> = machine.transitions()

    /** 账户标识；未注册时抛（用于内部编排等「必须已注册」的路径）。 */
    fun requireAccountId(): String = accountId
        ?: throw IllegalStateException("尚未注册：accountId 为 null（状态=${machine.state.wireName}）")

    /** 首次解析并建立账户：`ABSENT -> PROVISIONAL`。 */
    fun register(
        bundle: TemplateBundle,
        witnesses: List<String>,
        nowUnixMs: Long,
    ): RegistrationOutcome {
        val (account, outcome) = ledger.resolveAndUpsert(bundle, witnesses)
        machine.requireTransition(
            RegistrationState.PROVISIONAL,
            TransitionCause.TEMPLATE_LINKED,
            nowUnixMs,
        )
        accountId = account.accountId
        return RegistrationOutcome(
            accountId = account.accountId,
            state = machine.state,
            settled = outcome.settled,
            created = outcome.appended,
        )
    }

    /**
     * 幂等重复注册。
     *
     * 若 `account_id` 已存在（`outcome.appended == false`），
     * **不推进状态**——重复提交不应改变账户语义。
     */
    fun reRegister(
        bundle: TemplateBundle,
        witnesses: List<String>,
        nowUnixMs: Long,
    ): RegistrationOutcome {
        val (account, outcome) = ledger.resolveAndUpsert(bundle, witnesses)
        if (outcome.appended) {
            // 真的新增了模板绑定：推进到 PROVISIONAL（若尚未到）
            if (machine.state == RegistrationState.ABSENT ||
                machine.state == RegistrationState.UNKNOWN
            ) {
                machine.requireTransition(
                    RegistrationState.PROVISIONAL,
                    TransitionCause.TEMPLATE_LINKED,
                    nowUnixMs,
                )
            }
        }
        // 幂等命中：状态不变。accountId 仍刷新为本次解析结果——
        // 幂等意味着同一输入得到同一 id，因此这里是幂等的（不是"覆盖"）。
        accountId = account.accountId
        return RegistrationOutcome(
            accountId = account.accountId,
            state = machine.state,
            settled = outcome.settled,
            created = false,
        )
    }

    /** 质量达标并链接完成：`PROVISIONAL -> READY`。 */
    fun markReady(nowUnixMs: Long): Boolean =
        machine.tryTransition(RegistrationState.READY, TransitionCause.TEMPLATE_LINKED, nowUnixMs)

    /** 质量回退：`PROVISIONAL/READY -> DEGRADED`。 */
    fun markQualityFallen(nowUnixMs: Long): Boolean =
        machine.tryTransition(
            RegistrationState.DEGRADED, TransitionCause.QUALITY_FALLEN, nowUnixMs,
        )

    /** 恢复：`DEGRADED/RECONCILING -> READY`。 */
    fun markRecovered(nowUnixMs: Long): Boolean =
        machine.tryTransition(
            RegistrationState.READY, TransitionCause.RECOVERY_RECOVERED, nowUnixMs,
        )

    /** 增强质量改善：`DEGRADED -> PROVISIONAL`（契约允许）。 */
    fun markAugmentImproved(nowUnixMs: Long): Boolean =
        machine.tryTransition(
            RegistrationState.PROVISIONAL, TransitionCause.AUGMENT_IMPROVED, nowUnixMs,
        )

    /**
     * 见证冲突 -> `RECONCILING`。
     *
     * 契约 `:38-39`：「本节点副本与见证方不一致，对账中。
     * **明确不是面向用户的错误状态**。」
     */
    /**
     * 无参重载：用本协调器持有的 `accountId`。
     *
     * 这是 C 的主要目的——调用方不再需要为了触发仲裁而重新解析。
     */
    fun onWitnessConflict(nowUnixMs: Long): Boolean =
        onWitnessConflict(requireAccountId(), nowUnixMs)

    /** 显式指定账户 id 的重载（多账户场景 / 对账工具）。 */
    fun onWitnessConflict(accountId: String, nowUnixMs: Long): Boolean {
        val arb: ArbitrationResult = ledger.arbitrate(accountId)
        if (!arb.hasConflict) return false
        return machine.tryTransition(
            RegistrationState.RECONCILING, TransitionCause.WITNESS_CONFLICT, nowUnixMs,
        )
    }

    /** 副本追平：`RECONCILING -> READY`。 */
    fun onReplicaCaughtUp(nowUnixMs: Long): Boolean =
        machine.tryTransition(
            RegistrationState.READY, TransitionCause.REPLICA_CAUGHT_UP, nowUnixMs,
        )

    /** 应用远端快照（`WatchAccountState` 合并增量）。 */
    fun applyRemote(
        remote: RegistrationState,
        remoteVersion: Long,
        nowUnixMs: Long,
    ): AccountStateMachine.ApplyOutcome =
        machine.applyRemoteSnapshot(remote, remoteVersion, nowUnixMs)

    /**
     * 分级可用性评估 —— **只读**，不改状态。
     *
     * 委托给 PROJECT-013 的 `TierAvailability`，本类不重复实现决策表
     * （两处实现必然漂移）。
     */
    fun evaluate(tier: ModalityTier): com.example.dissleepycat.server.passive.Outcome =
        TierAvailability.evaluate(tier, AccountStateMachine.projectToAvailability(machine.state))

    /** 当前状态的可用性投影。 */
    val availability: AccountAvailability
        get() = AccountStateMachine.projectToAvailability(machine.state)

    companion object {
        /** 与 PROJECT-008a 共用同一 store class，使幂等键跨卡一致。 */
        val TEMPLATE_STORE = StoreClass.STORE_TEMPLATE
    }
}

/** 注册结果。 */
data class RegistrationOutcome(
    val accountId: String,
    val state: RegistrationState,
    val settled: Boolean,
    val created: Boolean,
)