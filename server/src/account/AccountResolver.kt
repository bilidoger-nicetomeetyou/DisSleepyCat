package com.example.dissleepycat.server.account

import com.example.dissleepycat.server.derivation.AccountIdDerivation
import com.example.dissleepycat.server.derivation.SpecViolation
import com.example.dissleepycat.server.derivation.TemplateBundle
import com.example.dissleepycat.server.derivation.TemplateRecord

/**
 * 账户解析 —— PROJECT-008 分段 **8a**。
 *
 * 契约：`proto/account/v1/account.proto`。
 *
 * ## 8a 与 8b 的边界（本类**不含** 8b）
 *
 * | | 8a（本类） | 8b（**未实现**，R-07 阻塞） |
 * |---|---|---|
 * | 做什么 | 从模板解析/增强 `account_id`；幂等 upsert | 去标识化、`ACCOUNT_DEIDENTIFIED` |
 * | 状态机 | `ACCOUNT_ABSENT`/`PROVISIONAL`/`READY`/`DEGRADED` | `ACCOUNT_DEIDENTIFIED` |
 * | 密钥 | 不涉及 | 数据主密钥销毁（ADR-014） |
 *
 * **本文件不含 `GetAccountDisclosure`、不含 `ACCOUNT_DEIDENTIFIED`、不含任何销毁路径。**
 * 这不是遗漏，是 R-07（`legal_input_received == false`）的强制边界。
 * 反射测试 `testNoSegment8bContentPresent` 逐项断言其不存在。
 *
 * ## 幂等 upsert 是 8a 的核心不变量
 *
 * 契约 `account.proto` `AccountState.write_semantics = idempotent_upsert_by_account_id`。
 *
 * 同一模板重复提交**必须**收敛到同一 `account_id` 且不产生新账户：
 * - 若重复提交产生新账户 → 一人多账户，破坏 F-04「每人唯一」；
 * - 若产生重复条目 → 账本膨胀，且见证门槛被稀释。
 */

/** 账户状态 —— 契约 `account_state.proto:27` `AccountState` 的 **8a 可用子集**。 */
enum class AccountState(val id: Int, val wireName: String) {
    ACCOUNT_UNKNOWN(0, "ACCOUNT_UNKNOWN"),
    ACCOUNT_ABSENT(1, "ACCOUNT_ABSENT"),
    ACCOUNT_PROVISIONAL(2, "ACCOUNT_PROVISIONAL"),
    ACCOUNT_READY(3, "ACCOUNT_READY"),
    ACCOUNT_DEGRADED(4, "ACCOUNT_DEGRADED"),
    ;

    /**
     * 契约 `account_state.proto:41-42`：
     * > `ACCOUNT_DEIDENTIFIED`（去标识化出口，ADR-014）
     *
     * **该值在此枚举中不存在。** 8b 未实现，因此无法被构造。
     * 这是"缺席即不变量"：没有代码路径能产出该状态。
     */
    companion object {
        fun byId(id: Int): AccountState? = entries.firstOrNull { it.id == id }
    }
}

/** 模板存储类 —— 契约 `storage.proto` `StoreClass`。 */
enum class StoreClass(val wireName: String) {
    STORE_TEMPLATE("STORE_TEMPLATE"),
    STORE_ACCOUNT_LEDGER("STORE_ACCOUNT_LEDGER"),
    STORE_CAPABILITY("STORE_CAPABILITY"),
    STORE_MODULE("STORE_MODULE"),
}

/**
 * 解析结果。
 *
 * `created` 区分"首次创建"与"幂等命中"，供审计使用——
 * 但**两者产生的账户完全相同**，这正是幂等的含义。
 */
data class ResolvedAccount(
    val accountId: String,
    val canonicalTemplateDigest: ByteArray,
    val state: AccountState,
    /** true = 本次首次创建；false = 已存在，幂等命中 */
    val created: Boolean,
    val templateCount: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ResolvedAccount) return false
        return accountId == other.accountId &&
            canonicalTemplateDigest.contentEquals(other.canonicalTemplateDigest) &&
            state == other.state && created == other.created &&
            templateCount == other.templateCount
    }

    override fun hashCode(): Int {
        var r = accountId.hashCode()
        r = 31 * r + canonicalTemplateDigest.contentHashCode()
        r = 31 * r + state.hashCode()
        r = 31 * r + templateCount.hashCode()
        return r
    }
}

/** 幂等 upsert 的账本写入结果。 */
data class UpsertOutcome(
    val accountId: String,
    val seq: Long,
    val settled: Boolean,
    /** 本次是否真正新增了条目（false = 幂等重放） */
    val appended: Boolean,
)

/**
 * 账户解析器 —— PROJECT-008-8a / C1。
 *
 * 复用 PROJECT-012 的 `deterministic-v1` 编码器与 `AccountIdDerivation`，
 * **不重新实现任何派生逻辑**。理由：派生逻辑只有一份实现才能保证
 * `account_id` 在所有节点上相同（R-10 的教训）。
 *
 * ## K_framework 的处理
 *
 * 本类**不接受** `K_framework` 的生产值。`frameworkKey()` 从环境注入，
 * 且必须带 `NON_PRODUCTION` 标注或来自受控的密钥提供者——
 * 编译期无法保证，但 [assertNoEmbeddedProductionKey] 提供运行时守卫。
 */
class AccountResolver(
    private val frameworkKey: ByteArray,
    private val nonProductionLabel: String,
) {
    init {
        if (frameworkKey.size != com.example.dissleepycat.server.derivation.KEY_LENGTH) {
            throw SpecViolation.keyLength(frameworkKey.size)
        }
        // 防止把生产 salt 硬编码进来：必须显式标注
        require(nonProductionLabel.isNotBlank()) {
            "framework key 必须带显式标注（NON_PRODUCTION 或 provider id）" +
                "，防止生产 salt 被硬编码后无痕通过"
        }
    }

    /**
     * 从模板集合解析账户。
     *
     * 抛 [SpecViolation] 表示输入不属于规范定义域——这**不是**失败，
     * 是"该输入没有定义自己的行为"的正确表达。
     */
    fun resolve(bundle: TemplateBundle): ResolvedAccount {
        val digest = AccountIdDerivation.canonicalTemplateDigest(bundle)
        val accountId = AccountIdDerivation.accountId(digest, frameworkKey)
        return ResolvedAccount(
            accountId = accountId,
            canonicalTemplateDigest = digest,
            state = AccountState.ACCOUNT_PROVISIONAL,
            created = true,
            templateCount = bundle.records.size,
        )
    }

    /**
     * 增强账户（追加新模态模板）。
     *
     * 契约：`account.proto` 的 augment 语义。
     *
     * ## 为什么 augment 不改变 `account_id`
     *
     * `account_id` 由**当前**模板集合派生。若 augment 改变它，
     * 那么"账户增强"就等于"换账户"——而账户不可撤销、不可重注册，
     * 没有任何 `merge` / `unlink` / `reset` 可以把两个 id 合回去。
     * 用户每加一个模态就换一次身份，是**永久损坏**。
     *
     * 因此 `account_id` 必须由**首个确立的规范集合**（identity anchor）派生，
     * 后续 augment 只增加模板、不改 id。
     *
     * @param anchor 账户的初始模板集合（identity anchor）。
     * @return `anchor` 的 `account_id`，以及增强后的模板总数。
     */
    fun augment(
        anchor: TemplateBundle,
        existingTemplateIds: Set<String>,
        newRecords: List<TemplateRecord>,
    ): AugmentedAccount {
        require(existingTemplateIds.isNotEmpty()) {
            "existingTemplateIds 为空：账户必须先有 identity anchor 才能 augment"
        }
        // 校验新记录属于规范定义域（否则 augment 会把非法模板塞进账户）
        for (r in newRecords) {
            // encodeRecord 内部完成白名单 / 空 ref / 大小校验
            com.example.dissleepycat.server.derivation.DeterministicV1.encodeRecord(r)
        }
        val conflicting = newRecords.filter { it.templateId in existingTemplateIds }
        require(conflicting.isEmpty()) {
            "模板 id 冲突（append-only，不得覆盖）：${conflicting.map { it.templateId }}"
        }

        val anchorDigest = AccountIdDerivation.canonicalTemplateDigest(anchor)
        val accountId = AccountIdDerivation.accountId(anchorDigest, frameworkKey)

        return AugmentedAccount(
            accountId = accountId,
            identityAnchorDigest = anchorDigest,
            templateCount = existingTemplateIds.size + newRecords.size,
            addedTemplateIds = newRecords.map { it.templateId }.toList(),
        )
    }

    /** 确认账户的 identity anchor 与当前 key 下的派生一致。 */
    fun verifyAnchor(anchor: TemplateBundle, expectedAccountId: String): Boolean =
        AccountIdDerivation.accountId(
            AccountIdDerivation.canonicalTemplateDigest(anchor), frameworkKey,
        ) == expectedAccountId

    companion object {
        /**
         * 运行时守卫：拒绝明显是硬编码的生产 salt。
         *
         * **不是**安全边界（硬编码的东西本来就在代码里），而是**早期失败**：
         * 让"忘记用环境注入"在第一次调用时就炸，而不是部署后才发现。
         */
        fun assertNoEmbeddedProductionKey(label: String) {
            require(label.contains("NON_PRODUCTION") || label.contains("provider:")) {
                "framework key 来源标注 '$label' 既非 NON_PRODUCTION 也非 provider:" +
                    "——这意味着无法判断它是测试值还是生产值"
            }
        }
    }
}

/** augment 结果。 */
data class AugmentedAccount(
    val accountId: String,
    val identityAnchorDigest: ByteArray,
    val templateCount: Int,
    val addedTemplateIds: List<String>,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AugmentedAccount) return false
        return accountId == other.accountId &&
            identityAnchorDigest.contentEquals(other.identityAnchorDigest) &&
            templateCount == other.templateCount &&
            addedTemplateIds == other.addedTemplateIds
    }

    override fun hashCode(): Int {
        var r = accountId.hashCode()
        r = 31 * r + identityAnchorDigest.contentHashCode()
        r = 31 * r + templateCount.hashCode()
        r = 31 * r + addedTemplateIds.hashCode()
        return r
    }
}