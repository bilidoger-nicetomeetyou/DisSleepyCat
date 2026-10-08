package com.example.dissleepycat.server.passive

/**
 * 后台识别预算 —— PROJECT-013 / D1。
 *
 * 契约：`proto/passive/v1/passive.proto`（`PassivePolicy` / `BackgroundIdentification`）。
 *
 * ## 这个类解决什么问题
 *
 * 无感识别要求"全流程无感"，但无感 + 无限采样 = 隐私灾难 + 电量灾难 + 弱网雪崩。
 * 因此后台识别必须有一个**服务端设定、客户端不可突破**的预算。
 *
 * 契约注释写得很直接：
 * ```
 * message PassivePolicy {
 *   uint32 max_sample_interval_ms = 2;
 *   uint32 max_samples_per_minute = 3;   // 服务端上限。客户端 MUST NOT 超出 (S2)。
 *   uint32 coarsening_quantum = 4;       // 设备侧传输前粗化步长 (S3)
 * }
 * ```
 *
 * **客户端只能收紧，不能放宽。** 本类把这个方向性做成类型层面：
 * [Budget] 的收缩只能通过 [narrowerThan]，放宽**没有对应方法**。
 */

/** 模块分级 —— 契约 `account.proto` `AccountReq`（PROJECT-000 `02-module-grading.md` §1）。 */
enum class ModalityTier(val id: Int, val wireName: String) {
    L0(0, "REQ_NONE"),
    L1(1, "REQ_DEGRADED_ALLOWED"),
    L2(2, "REQ_ACCOUNT_READY"),
    L2PLUS(3, "REQ_REALTIME_VERIFICATION"),
    ;

    companion object {
        fun byId(id: Int): ModalityTier? = entries.firstOrNull { it.id == id }
    }
}

/**
 * 账户可用性 —— 契约 `AccountState` 的**可用性投影**。
 *
 * 注意命名：本类**不是** `AccountState` 本身，也不复制其枚举。
 * 前端与服务端各有自己的账户状态视图；本类只回答
 * "账户对**分级可用性判定**而言处于何种状态"。
 *
 * 这也满足约束：账户状态判定来自服务端 `EvaluateRequirement`，
 * 本类只是那个判定的**纯函数实现**，不含任何账户写。
 */
enum class AccountAvailability {
    /** 从未关联（契约 `ACCOUNT_ABSENT`）。 */
    ABSENT,

    /** 候选模板形成中（契约 `ACCOUNT_PROVISIONAL`）。 */
    PROVISIONAL,

    /** 规范状态（契约 `ACCOUNT_READY`）。 */
    READY,

    /** 低于完整使用门槛（契约 `ACCOUNT_DEGRADED`）。 */
    DEGRADED,

    /** 去标识化（契约 `ACCOUNT_DEIDENTIFIED`，ADR-014）。
     *
     * **8b 未实现**（R-07 阻塞），因此本枚举**不含**该取值。
     * 与 PROJECT-008-8a 同理：缺席即"不可构造"。 */
    ;

    /** 是否可承担账户归属类结论。 */
    val canOwnAccountScopedResult: Boolean
        get() = this == READY
}

/**
 * 需求评估结论 —— 契约 `account_state.proto:81` `RequirementOutcome` 的**可用子集**。
 *
 * **本枚举不含 `OUTCOME_BLOCKED`**，也不含任何"阻断"取值。
 * 契约 `:90-92` 已把该区间 `reserved 100 to 199`：
 * ```
 * // 永久保留: OUTCOME_BLOCKED / OUTCOME_DENIED / OUTCOME_FORBIDDEN
 * // 只要该枚举存在, 就存在"把用户挡住"的路径。类型层面禁止 (S4)。
 * ```
 *
 * 因此"把用户挡住"在本类型层面**无法表达**。
 */
enum class Outcome(val id: Int, val wireName: String) {
    ALLOWED(1, "OUTCOME_ALLOWED"),
    DEGRADED(2, "OUTCOME_DEGRADED"),
    PENDING_ACCOUNT(3, "OUTCOME_PENDING_ACCOUNT"),
    PENDING_VERIFICATION(4, "OUTCOME_PENDING_VERIFICATION"),
    PREREQUISITE_MISSING(5, "OUTCOME_PREREQUISITE_MISSING"),
    ;

    companion object {
        /** 契约 `reserved 100 to 199`（阻断类永久保留）。 */
        const val RESERVED_RANGE_START = 100
        const val RESERVED_RANGE_END = 199
    }
}

/**
 * 预算 —— 契约 `PassivePolicy` 的子集。
 *
 * ## 为什么是数据类且不可变
 *
 * 预算是**服务端设定**的安全参数。若可变，"服务端上限"就退化为
 * "当前值是多少就用多少"。不可变 + 只能收窄，使方向性成为类型保证。
 */
data class Budget(
    /** 服务端下发的采样间隔下限（毫秒）。越大越省电。 */
    val minSampleIntervalMs: Long,
    /** 每分钟最大采样数。契约默认 3。 */
    val maxSamplesPerMinute: Int,
    /** 传输前粗化步长（契约 `coarsening_quantum`）。 */
    val coarseningQuantum: Int,
) {
    init {
        require(minSampleIntervalMs > 0) { "采样间隔必须为正: $minSampleIntervalMs" }
        require(maxSamplesPerMinute > 0) { "每分钟采样数必须为正: $maxSamplesPerMinute" }
        require(coarseningQuantum > 0) { "粗化步长必须为正: $coarseningQuantum" }
        // 契约 ADR-015 §4.5 / 白名单 sampling_bounds：上限不得超过 3
        require(maxSamplesPerMinute <= HARD_CEILING_SAMPLES_PER_MINUTE) {
            "每分钟采样数 $maxSamplesPerMinute 超过硬上限 " +
                "$HARD_CEILING_SAMPLES_PER_MINUTE（ADR-015 §4.5：禁止无限期缓冲）"
        }
    }

    /**
     * 收窄预算（客户端只能更保守）。
     *
     * @return 新预算，两侧均不比调用方更宽松
     */
    fun narrowerThan(other: Budget): Budget = Budget(
        minSampleIntervalMs = maxOf(minSampleIntervalMs, other.minSampleIntervalMs),
        maxSamplesPerMinute = minOf(maxSamplesPerMinute, other.maxSamplesPerMinute),
        coarseningQuantum = maxOf(coarseningQuantum, other.coarseningQuantum),
    )

    /** 该预算是否严于 [other]。用于断言"客户端未突破服务端上限"。 */
    fun isStricterOrEqual(other: Budget): Boolean =
        minSampleIntervalMs >= other.minSampleIntervalMs &&
            maxSamplesPerMinute <= other.maxSamplesPerMinute &&
            coarseningQuantum >= other.coarseningQuantum

    /** 1 分钟内按该预算可容纳的样本数。用于背压计算。 */
    fun capacityInOneMinute(): Int = maxSamplesPerMinute

    /** 距该预算的采样间隔（毫秒）。 */
    fun minIntervalMs(): Long = minSampleIntervalMs

    companion object {
        /**
         * 硬上限（契约 `passive.proto` 默认值 = ADR-015 白名单 `sampling_bounds`）。
         *
         * 放宽需要服务端签名的新 `policy_version`（契约 `PassivePolicy.policy_signature`）。
         */
        const val HARD_CEILING_SAMPLES_PER_MINUTE = 3

        /** 契约默认值。 */
        val SERVER_DEFAULT = Budget(
            minSampleIntervalMs = 20_000L,
            maxSamplesPerMinute = HARD_CEILING_SAMPLES_PER_MINUTE,
            coarseningQuantum = 1,
        )
    }
}

/**
 * 采样许可 —— 契约 `BackgroundIdentification budget = 2`。
 *
 * 弱网背压（R-18）的核心：**缓冲有界**。
 * 一次识别最多允许 [maxSamples] 个样本；达到即停止，
 * **不无限累积**（ADR-015 §4.5：禁止无限期缓冲采集数据）。
 */
class SamplingGrant(private val maxSamples: Int) {
    init {
        require(maxSamples > 0) { "单次识别样本上限必须为正: $maxSamples" }
    }

    private var used = 0

    val consumed: Int get() = used
    val exhausted: Boolean get() = used >= maxSamples
    val remaining: Int get() = (maxSamples - used).coerceAtLeast(0)

    /** 申请一次采样许可。有界：超限返回 false 而非抛异常。 */
    fun tryAcquire(): Boolean {
        if (exhausted) return false
        used++
        return true
    }

    /** 恢复后丢弃优先（ADR-002：丢弃优于缓存）。 */
    fun discardAll() {
        used = 0
    }
}

/**
 * 分级可用性判定 —— PROJECT-013 / D3 核心。
 *
 * 对应契约 `account_state.proto` 与 PROJECT-000 `02-module-grading.md` §1 分级刻度。
 *
 * ## 契约明文：账户非门槛（F-17）
 *
 * 决策表：
 *
 * | tier | ABSENT | PROVISIONAL | READY | DEGRADED |
 * |---|---|---|---|---|
 * | **L0** | ALLOWED | ALLOWED | ALLOWED | ALLOWED |
 * | **L1** | **DEGRADED** | DEGRADED | ALLOWED | ALLOWED |
 * | **L2** | PENDING_ACCOUNT | PENDING_ACCOUNT | ALLOWED | PENDING_ACCOUNT |
 * | **L2+** | PENDING_VERIFICATION | PENDING_VERIFICATION | PENDING_VERIFICATION | PENDING_VERIFICATION |
 *
 * ## 三条不可让步的性质
 *
 * 1. **L0 永远 ALLOWED。** 账户不是使用前提（F-17）——
 *    若 L0 会因账户缺失而 pending，断网就等于系统不可用。
 * 2. **本函数永不返回阻断。** [Outcome] 枚举里没有阻断取值（契约 S4）。
 * 3. **L2+ 即使账户 READY 也是 PENDING_VERIFICATION。**
 *    依据必须来自**本次**实时验证，"已注册"不构成依据（分级刻度 L2+ 定义）。
 */
object TierAvailability {

    fun evaluate(tier: ModalityTier, availability: AccountAvailability): Outcome = when (tier) {
        // L0 永远完整可用（不依赖账户）
        ModalityTier.L0 -> Outcome.ALLOWED

        // L1 缺账户时降级为全局默认（ADR-015 R15-C1：不是 pending）
        ModalityTier.L1 -> when (availability) {
            AccountAvailability.READY, AccountAvailability.DEGRADED -> Outcome.ALLOWED
            AccountAvailability.ABSENT, AccountAvailability.PROVISIONAL -> Outcome.DEGRADED
        }

        // L2 必须归属唯一账户
        ModalityTier.L2 -> when (availability) {
            AccountAvailability.READY -> Outcome.ALLOWED
            AccountAvailability.ABSENT, AccountAvailability.PROVISIONAL ->
                Outcome.PENDING_ACCOUNT
            AccountAvailability.DEGRADED -> Outcome.PENDING_ACCOUNT
        }

        // L2+ 必须来自本次实时验证
        ModalityTier.L2PLUS -> Outcome.PENDING_VERIFICATION
    }

    /** 该结论是否**阻断**。恒为 false —— [Outcome] 无阻断取值。 */
    fun isBlocking(outcome: Outcome): Boolean = false

    /** 该分级在当前账户状态下是否**完整**可用（非降级、非 pending）。 */
    fun isFullyAvailable(tier: ModalityTier, availability: AccountAvailability): Boolean =
        evaluate(tier, availability) == Outcome.ALLOWED

    /**
     * 降级必须**可声明**（PROJECT-000 `02-module-grading.md` §4.2）。
     *
     * L1 缺账户时返回 `degraded_behavior_id`，供宿主提示一次。
     * L0 永不降级，故返回 null。
     */
    fun degradedBehaviorId(tier: ModalityTier, availability: AccountAvailability): String? =
        if (tier == ModalityTier.L1 &&
            evaluate(tier, availability) == Outcome.DEGRADED
        ) {
            "l1.degrade_to_global_default"
        } else {
            null
        }
}