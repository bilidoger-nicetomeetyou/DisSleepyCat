package com.example.dissleepycat.server.passive

import com.example.dissleepycat.server.session.PassiveLinkState
import com.example.dissleepycat.server.framework.VirtualIpDeriver

/**
 * 被动感知与后台识别编排 —— PROJECT-013 / D1+D2。
 *
 * 契约：`proto/passive/v1/passive.proto`（`ArmPassiveTrigger` / `TripPassiveSignal` /
 * `BackgroundIdentification` / `PresenceEstimate`）。
 *
 * ## 三层结构
 *
 * ```
 * PassivePresence      在场检测（W1/W2 满足，离线可用）
 *       |
 * PassiveScheduler     预算与背压（R-18）
 *       |
 * BackgroundRecognition  后台识别（账户非门槛：L0 永不受影响）
 * ```
 *
 * 分层理由：在场检测不需要预算（它只回答"有无人"），
 * 而后台识别需要。把两者混在一起会让"预算耗尽"表现为
 * "系统认为没人在场"——那是**错误的因果**。
 */

/** 被动模态 —— 契约 `PassiveModality`。 */
enum class PassiveModality(val id: Int) {
    UNKNOWN(0),
    AUDIO_COARSE(1),
    MOTION_COARSE(2),
    PRESENCE(3),
}

/**
 * 在场状态 —— 契约 `PresenceState`。
 *
 * 注意 `PRESENCE_UNCERTAIN` 的语义：它是**结论**，不是错误。
 * 隐私关键系统的正确默认是"不确定"而非"无人"（否则会漏判）。
 */
enum class PresenceState(val id: Int) {
    UNKNOWN(0),
    ABSENT(1),
    PRESENT(2),
    UNCERTAIN(3),
}

/** 在场估计 —— 契约 `PresenceEstimate`。 */
data class PresenceEstimate(
    val state: PresenceState,
    /** 契约注释：`true` => 视作可能的呈现攻击，要求活体。**不影响身份判断。** */
    val possiblePresentationAttack: Boolean,
    val confidence: Float,
) {
    /**
     * 是否需要活体。
     *
     * 契约明文：呈现攻击标记**不影响身份判断**——
     * 它只是要求追加活体因子。因此本方法**不改变**身份结论，
     * 只返回"应追加因子"。
     */
    fun requiresLivenessFactor(): Boolean = possiblePresentationAttack
}

/**
 * 被动感知 —— PROJECT-013 / D1。
 *
 * ## 关键约束：粗化且有界
 *
 * 契约 `PassivePolicy.coarsening_quantum`（S3）：设备侧**传输前**必须粗化。
 * 契约 `PassiveSample`：
 * ```
 * // 仅枚举化粗粒度 token。无自由字符串、无原始音频、无图像。
 * repeated string coarse_tokens = 4;
 * ```
 *
 * 因此本类**不接收原始音频/图像**，只接受已粗化的 token 列表。
 * 这不是"建议"，是类型层面：没有接收原始数据的入口。
 */
class PassivePresence(private val coarseningQuantum: Int) {

    init {
        require(coarseningQuantum > 0) { "粗化步长必须为正: $coarseningQuantum" }
    }

    private val tokens = LinkedHashSet<String>()

    val tokenCount: Int get() = tokens.size

    /** 契约：粗化 token 是**枚举化**的。自由字符串不得进入。 */
    fun ingest(token: String) {
        require(token.isNotEmpty()) { "粗化 token 不得为空" }
        require(token.length <= MAX_TOKEN_LENGTH) {
            "粗化 token 过长（>$MAX_TOKEN_LENGTH 字符）：疑似原始数据混入"
        }
        require(FREE_TEXT_PATTERN.matches(token)) {
            "粗化 token 必须是枚举化的 [a-z0-9_-]{1,24}；" +
                "自由字符串、原始音频/图像一律不得进入（契约 PassiveSample 注释）"
        }
        // 粗化：同一 quantum 内只保留有限种 token
        if (tokens.size >= MAX_TOKENS) tokens.iterator().remove()
        tokens += token
    }

    /**
     * 评估在场状态。
     *
     * 只有**粗化 token 种类数**参与判定，绝不参与相似度计算（ADR-001 薄前端）。
     */
    fun estimate(): PresenceEstimate = when {
        tokens.isEmpty() -> PresenceEstimate(PresenceState.UNKNOWN, false, 0f)
        tokens.size >= PRESENT_THRESHOLD -> PresenceEstimate(PresenceState.PRESENT, false, 0.8f)
        tokens.size >= ABSENT_THRESHOLD -> PresenceEstimate(PresenceState.UNCERTAIN, false, 0.4f)
        else -> PresenceEstimate(PresenceState.UNCERTAIN, false, 0.2f)
    }

    /** 契约 `reserved 100 to 199` 的在场态。 */
    fun isValidState(s: PresenceState): Boolean =
        s.id !in com.example.dissleepycat.server.session.SessionState.RESERVED_RANGE_START..
            com.example.dissleepycat.server.session.SessionState.RESERVED_RANGE_END

    companion object {
        const val MAX_TOKEN_LENGTH = 24
        const val MAX_TOKENS = 64
        const val PRESENT_THRESHOLD = 3
        const val ABSENT_THRESHOLD = 1
        private val FREE_TEXT_PATTERN = Regex("^[a-z0-9_-]{1,24}$")
    }
}

/**
 * 后台识别预算调度 —— PROJECT-013 / D1。
 *
 * ## R-18（弱网背压）的处理
 *
 * R-18 的失效形态：弱网时帧/样本堆积，最终耗尽内存或雪崩重传。
 * 本类的处理：
 *
 * 1. [Budget] 硬上限 3 次/分钟（构造即校验，超限直接拒绝）
 * 2. [SamplingGrant] 单次识别**有界**，达到上限返回 false 而非无限累积
 * 3. 链路降级时预算**自动收窄**而非放宽
 * 4. 恢复后 `discardAll()` —— **丢弃优于缓存**（ADR-002）
 */
class PassiveScheduler(
    private val serverBudget: Budget = Budget.SERVER_DEFAULT,
) {
    /** 本节点实际生效的预算（只可能严于服务端下发值）。 */
    var effective: Budget = serverBudget
        private set

    private var consumedThisMinute = 0
    private var currentMinute = 0L

    fun onMinuteTick(nowMinute: Long) {
        if (nowMinute != currentMinute) {
            currentMinute = nowMinute
            consumedThisMinute = 0
        }
    }

    /**
     * 申请采样许可。
     *
     * @return null 表示许可；非 null 表示被拒的**原因**（供审计，非用户可见）
     */
    fun tryAcquire(nowMinute: Long): Denial? {
        onMinuteTick(nowMinute)
        if (consumedThisMinute >= effective.maxSamplesPerMinute) {
            return Denial.BUDGET_EXHAUSTED
        }
        consumedThisMinute++
        return null
    }

    /** 链路降级：**收窄**预算（更少采样、更长间隔、更粗量化）。 */
    fun onLinkDegraded() {
        effective = effective.narrowerThan(DEGRADED_BUDGET)
    }

    /** 链路恢复：回到服务端下发值（不放宽到超出服务端上限）。 */
    fun onLinkRecovered() {
        effective = serverBudget
    }

    /** 恢复后丢弃优先（ADR-002）。 */
    fun discardBacklog() {
        consumedThisMinute = 0
    }

    /** 断言本节点预算未突破服务端上限。 */
    fun assertWithinServerCeiling() {
        require(effective.isStricterOrEqual(serverBudget)) {
            "客户端预算 $effective 突破了服务端下发值 $serverBudget（契约 PassivePolicy S2）"
        }
    }

    val consumedInMinute: Int get() = consumedThisMinute

    /** 拒绝原因（审计用；**不得**呈现给用户 —— 契约 ADR-015 §4.4）。 */
    enum class Denial {
        BUDGET_EXHAUSTED,
        LINK_DEGRADED_BUDGET,
        PRESENCE_UNCERTAIN,
    }

    companion object {
        /** 降级时的收窄预算：间隔翻倍、采样减半、量化加倍。 */
        val DEGRADED_BUDGET = Budget(
            minSampleIntervalMs = 40_000L,
            maxSamplesPerMinute = 1,
            coarseningQuantum = 2,
        )
    }
}

/**
 * 后台识别 —— PROJECT-013 / D2。
 *
 * 依赖：PROJECT-017 宿主容器已就绪（`HostDecision.decide` 决定是否启动采集）。
 * 本类不感知 Android，只处理"给定宿主决策 + 账户可用性 + 预算"的编排。
 */
class BackgroundRecognition(
    private val scheduler: PassiveScheduler = PassiveScheduler(),
) {

    /** 一次后台识别的结果。 */
    data class BackgroundOutcome(
        /** 决策层的分级可用性结论。 */
        val availability: Outcome,
        /** 是否实际执行了识别。 */
        val executed: Boolean,
        /** 被拒原因（审计用，不呈现给用户）。 */
        val denial: PassiveScheduler.Denial?,
        /** 该分级在当前状态下**完整**可用（不受账户缺失影响）。 */
        val fullyAvailable: Boolean,
    )

    /**
     * 执行一次后台识别。
     *
     * @param hostActive 宿主是否认为可识别（来自 PROJECT-017 `HostDecision`）
     * @param linkState 被动链路状态（契约 `PASSIVE_LINK_STATE`）
     */
    fun run(
        hostActive: Boolean,
        linkState: PassiveLinkState,
        tier: ModalityTier,
        availability: AccountAvailability,
        nowMinute: Long,
    ): BackgroundOutcome {
        val verdict = TierAvailability.evaluate(tier, availability)
        val fully = TierAvailability.isFullyAvailable(tier, availability)

        if (!hostActive) {
            return BackgroundOutcome(verdict, executed = false, denial = null, fullyAvailable = fully)
        }
        if (linkState == PassiveLinkState.PASSIVE_COOLDOWN) {
            return BackgroundOutcome(
                verdict, executed = false,
                denial = PassiveScheduler.Denial.PRESENCE_UNCERTAIN, fullyAvailable = fully,
            )
        }

        when (linkState) {
            PassiveLinkState.PASSIVE_LINK_STATE -> scheduler.onLinkDegraded()
            else -> scheduler.onLinkRecovered()
        }

        val denial = scheduler.tryAcquire(nowMinute)
        return BackgroundOutcome(
            verdict,
            executed = denial == null,
            denial = denial,
            fullyAvailable = fully,
        )
    }

    /** 该分级在当前账户状态下是否**完全不受账户影响**（L0 专属）。 */
    fun isAccountIndependent(tier: ModalityTier): Boolean =
        tier == ModalityTier.L0 && TierAvailability.isFullyAvailable(
            tier, AccountAvailability.ABSENT,
        )

    fun budgetSnapshot(): Budget = scheduler.effective
}

/** 虚拟 IP 便捷引用（ADR-004 F-10）：宿主容器用它确认目标节点在冻结网段。 */
object PassiveRouting {
    fun isInFrozenSubnet(virtualIpv4: String): Boolean =
        virtualIpv4.startsWith("10.144.144.")

    fun deriveFor(nodeId: String): String = VirtualIpDeriver.derive(nodeId)
}