package com.example.dissleepycat.frontend

/**
 * 身份保证等级 —— PROJECT-003B / ADR-005 §5.1.4 / ADR-004 F-01·F-07。
 *
 * ## 为什么要分级而不是一个布尔值
 *
 * 「能不能签账户级」和「是不是降级」在**当前**设备上恰好同真假，
 * 但它们的**依据不同**：前者问「私钥能否被提取」，后者问
 * 「有没有可核验的硬件根」。合成一个布尔值，会让将来出现
 * 「有 TEE 但无法核验」这类中间态时**无处表达** ——
 * 而那正是今天 OnePlus 5T（API 29）所处的状态。
 *
 * 三个等级，按证据强度递增：
 *
 * | 等级 | 含义 | 私钥在哪 |
 * |---|---|---|
 * | [SOFTWARE_FALLBACK] | Keystore 完全不可用，退回进程内软件密钥 | 进程堆内，**不持久** |
 * | [KEYSTORE_UNVERIFIED] | 私钥在 Android Keystore，但**无法核验**其安全级别 | Keystore（可能 TEE 备份） |
 * | [STRONGBOX] | 私钥在 StrongBox，安全级别**已核验** | StrongBox 独立安全域 |
 *
 * ## 为什么 [KEYSTORE_UNVERIFIED] 存在而不是直接算 SOFTWARE
 *
 * Android Keystore 在绝大多数真机上确实是硬件保护的，
 * 但**能证明**这一点需要 `KeyInfo.getSecurityLevel()`
 * （`KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT` /
 * `STRONGBOX`），那是 **API 31+**。API 29 上拿不到。
 *
 * 于是唯一诚实的说法是「**我们不知道**」。把它记成
 * [KEYSTORE_UNVERIFIED] 而不是 [STRONGBOX]，是因为把
 * 「没核验」写成「已核验」会让 ADR-005 §5.1.4 的账户级签名禁令
 * 被一个我们**没有验证过**的前提解除。
 *
 * fail-closed 的代价是：API 29 设备永远拿不到账户级签名资格。
 * 这是对的 —— 那条禁令的存在理由正是「不能冒这个风险」。
 *
 * ## 升级路径（不是本阶段承诺）
 *
 * API ≥34 + StrongBox 设备上，用
 * `KeyInfo.getSecurityLevel() == SECURITY_LEVEL_STRONGBOX`
 * 判定后才可给出 [STRONGBOX]。采购到位后补，**不在本阶段**。
 */
enum class IdentityAssurance {
    SOFTWARE_FALLBACK,
    KEYSTORE_UNVERIFIED,
    STRONGBOX,
}

/**
 * 身份决策的**结果**。
 *
 * @property degraded 是否必须对协议层标记降级
 *   （契约 `node_capability.proto` `NodeCapability.degraded`）。
 * @property maySignAccountLevel 是否可担任**账户级**签名者。
 * @property rationale 给日志与 capability 声明用的一句话依据。
 *   刻意做成**数据**而不是异常：降级是**正常状态**，
 *   不是错误路径 —— 抛异常会让调用方只想「修掉它」，
 *   而正确的处置是「照常运行并声明降级」。
 */
data class IdentityDecision(
    val assurance: IdentityAssurance,
    val degraded: Boolean,
    val maySignAccountLevel: Boolean,
    val rationale: String,
)

/**
 * 身份降级决策 —— 纯 JVM，无 Android 依赖，因此可在
 * `app/frontend-core/test/` 里直接单测（无需真机、无需 SDK）。
 *
 * ## 冻结语义
 *
 * > 「该节点**不得担任账户级签名者**（ADR-005 §5.1.4）；
 * > capability 必须带 `degraded` 标记。」
 * > —— `core-session` `DeviceIdentity` KDoc（PROJECT-003 Android 侧注释）
 *
 * 本类是那句话的**可执行**形式。两端（Android 侧
 * `AndroidIdentityProvider` 与服务端 `DeviceIdentity`）必须给出**一致**答案；
 * 由 `IdentityPolicyTest` 锁定本端，由 server 的 193 个测试锁定服务端。
 */
object IdentityPolicy {

    /** 唯一定义点。所有「能不能」的问题都从这里出。 */
    fun decide(assurance: IdentityAssurance): IdentityDecision = when (assurance) {
        IdentityAssurance.SOFTWARE_FALLBACK -> IdentityDecision(
            assurance = assurance,
            degraded = true,
            maySignAccountLevel = false,
            rationale = "Keystore 不可用，退回进程内软件密钥；" +
                "私钥可被提取，不得担任账户级签名者（ADR-005 §5.1.4）",
        )
        IdentityAssurance.KEYSTORE_UNVERIFIED -> IdentityDecision(
            assurance = assurance,
            // degraded = !hasStrongBox
            degraded = true,
            maySignAccountLevel = false,
            rationale = "私钥在 Android Keystore，但 API 29 无法核验其安全级别" +
                "（KeyInfo.getSecurityLevel 需 API 31+）；按未核验处理，不得担任账户级签名者",
        )
        IdentityAssurance.STRONGBOX -> IdentityDecision(
            assurance = assurance,
            degraded = false,
            maySignAccountLevel = true,
            rationale = "私钥在 StrongBox 独立安全域且安全级别已核验",
        )
    }

    /** 便捷判定：是否必须标记降级。语义 = `!hasStrongBox`。 */
    fun isDegraded(assurance: IdentityAssurance): Boolean = decide(assurance).degraded

    /** 便捷判定：是否可担任账户级签名者。 */
    fun maySignAccountLevel(assurance: IdentityAssurance): Boolean =
        decide(assurance).maySignAccountLevel

    /**
     * 供 `node_capability` 声明使用的 `degraded` 字面量。
     *
     * 单一出口，避免调用方各写各的 `if (hasStrongBox) "true" else "false"`
     * —— 那种写法在加第三种等级时必然漏改一处。
     */
    fun capabilityDegraded(assurance: IdentityAssurance): Boolean = isDegraded(assurance)

    // -----------------------------------------------------------------------
    // 刻意**不**提供的判定
    // -----------------------------------------------------------------------
    //
    // 「能否建立会话」看起来该有个 `mayEstablishSession(assurance)`，
    // 但它对三个等级**一律为 true**，因此写成一个忽略参数的函数是
    // 假装有判定、实则没有 —— 那比不写更糟（读者会以为它随等级变化）。
    //
    // 真正的语义记在这里，由 `IdentityPolicyTest` 逐条锁定：
    //
    //   **降级节点照样是对等节点。** 会话建立不需要账户级签名资格
    //  （那是账户写入路径的事），只需要「有一个可寻址的 node_id」。
    //   把会话建立也卡在 StrongBox 上，等于让「有身份」变成使用前提，
    //   与约束 12（L0/L1/L2 分级、账户不是使用前提）冲突。
    //
    // 因此本对象的**全部**判定就是上面那三条：degraded /
    // maySignAccountLevel / capabilityDegraded。
}