package com.example.dissleepycat.server.ledger

import com.example.dissleepycat.server.account.AccountState
import com.example.dissleepycat.server.account.AccountResolver
import com.example.dissleepycat.server.account.ResolvedAccount
import com.example.dissleepycat.server.account.StoreClass
import com.example.dissleepycat.server.account.UpsertOutcome
import com.example.dissleepycat.server.derivation.TemplateBundle
import com.example.dissleepycat.server.storage.AppendOnlyLedger

/**
 * 幂等 upsert + 见证仲裁 —— PROJECT-008 分段 **8a**。
 *
 * 契约：`proto/account/v1/account.proto`（`idempotent_upsert_by_account_id`）、
 * `proto/storage/v1/storage.proto`。
 *
 * ## 幂等的精确定义
 *
 * 契约写的是 `idempotent_upsert_by_account_id`。因此幂等的键是
 * **`(store_class, ledger_key, account_id)`**，不是 `account_id` 单独：
 * 同一账户的模板与账户账本是两条不同的 store class，必须分别去重。
 *
 * 重复调用 upsert 的效果：
 * - **不**新增账户（`accountId` 相同）；
 * - **不**新增账本条目（返回既有 seq，`appended = false`）；
 * - 返回的 `ResolvedAccount` 除 `created` 标志外**逐字节相同**。
 *
 * ## 为什么不能用"内容哈希"做去重键
 *
 * 用 payload 哈希去重会在 augment 后失效（内容变了 -> 哈希变了 ->
 * 再次写入），从而**允许**对同一账户重复写模板。F-19 要求 append-only，
 * 去重键必须是**身份**（account_id）而不是**内容**。
 */
class AccountLedgerService(
    private val resolver: AccountResolver,
    private val ledger: AppendOnlyLedger = AppendOnlyLedger(),
    private val clock: () -> Long,
) {

    /**
     * `(store_class, account_id)` -> 索引项。
     *
     * ## 为什么必须把 entrySeq 记在索引里，而不是每次从账本重算
     *
     * 幂等 upsert 命中时必须返回**同一个** seq。早先的实现用
     * `ledger.read(accountId).maxOf { it.seq }` 重算，而 `AppendOnlyLedger`
     * 的 seq 是**按 ledger_key** 递增的，不区分 store class。于是：
     *
     * ```
     * STORE_TEMPLATE        -> seq 0
     * STORE_ACCOUNT_LEDGER  -> seq 1     <- 幂等键命中，返回 1
     * STORE_CAPABILITY      -> seq 2
     * STORE_ACCOUNT_LEDGER  -> 再 upsert，重算得 max = 2   <- 同一个 upsert 报了不同的 seq
     * ```
     *
     * 这直接违反幂等语义：调用方无法判断"这次是不是同一笔"。
     * 现在 seq 在写入时记录，命中时原样返回。
     */
    private data class Indexed(
        val account: ResolvedAccount,
        val entrySeq: Long,
        val settled: Boolean,
    )

    /** `account_id` -> `store_class`。用于幂等命中判定。 */
    private val accountIndex = HashMap<Pair<StoreClass, String>, Indexed>()

    /** `account_id` -> 模板数。用于 augment 计数。 */
    private val templateCounts = HashMap<String, Int>()

    /** `account_id` -> identity anchor。augment 必须基于它。 */
    private val anchors = HashMap<String, TemplateBundle>()

    /**
     * 幂等 upsert。
     *
     * @param witnesses 见证节点 ID 列表。settled 需要 >= 2 个**不同**节点。
     * @throws IllegalStateException 若账本出现非法状态（不变量被破坏）。
     */
    fun upsert(
        storeClass: StoreClass,
        accountId: String,
        payload: ByteArray,
        witnesses: List<String>,
    ): UpsertOutcome {
        val indexKey = storeClass to accountId
        val existing = accountIndex[indexKey]

        if (existing != null) {
            // 幂等命中：返回索引记录的 seq，不新增。
            // 关键：即使 witnesses 更多，也不重写——重写会让同一事实在
            // 账本里出现两次，稀释见证门槛（T3）。
            return UpsertOutcome(
                accountId = accountId,
                seq = existing.entrySeq,
                settled = existing.settled,
                appended = false,
            )
        }

        val entry = ledger.append(
            storeClass = storeClass.wireName,
            ledgerKey = accountId,
            payload = payload,
            witnessNodeIds = witnesses,
            writtenAtUnixMs = clock(),
        )
        accountIndex[indexKey] = Indexed(
            account = ResolvedAccount(
                accountId = accountId,
                canonicalTemplateDigest = ByteArray(0),
                state = AccountState.ACCOUNT_PROVISIONAL,
                created = true,
                templateCount = templateCounts.getOrPut(accountId) { 0 },
            ),
            entrySeq = entry.seq,
            settled = entry.settled,
        )
        return UpsertOutcome(
            accountId = accountId,
            seq = entry.seq,
            settled = entry.settled,
            appended = true,
        )
    }

    /** 从模板解析并幂等 upsert。重复调用同一 bundle **不产生**新账户。 */
    fun resolveAndUpsert(
        bundle: TemplateBundle,
        witnesses: List<String>,
    ): Pair<ResolvedAccount, UpsertOutcome> {
        val resolved = resolver.resolve(bundle)
        val indexKey = StoreClass.STORE_TEMPLATE to resolved.accountId

        val prior = accountIndex[indexKey]
        val outcome = if (prior != null) {
            // 幂等命中：seq 取自索引，与首次写入完全相同
            UpsertOutcome(
                accountId = resolved.accountId,
                seq = prior.entrySeq,
                settled = prior.settled,
                appended = false,
            )
        } else {
            val entry = ledger.append(
                storeClass = StoreClass.STORE_TEMPLATE.wireName,
                ledgerKey = resolved.accountId,
                // payload 必须是 digest 而非模板本体：模板本体进 SealedBlob，
                // 账本只存不可逆摘要（F-05：账本不是模板存储）
                payload = resolved.canonicalTemplateDigest,
                witnessNodeIds = witnesses,
                writtenAtUnixMs = clock(),
            )
            UpsertOutcome(
                accountId = resolved.accountId,
                seq = entry.seq,
                settled = entry.settled,
                appended = true,
            )
        }

        val finalAccount = if (prior != null) {
            // 幂等命中：除 created 标志外与首次**逐字段相同**
            prior.account.copy(created = false)
        } else {
            resolved.copy(created = outcome.appended)
        }

        accountIndex[indexKey] = Indexed(
            account = finalAccount,
            entrySeq = outcome.seq,
            settled = outcome.settled,
        )
        templateCounts.merge(resolved.accountId, bundle.records.size, Int::plus)
        if (!anchors.containsKey(resolved.accountId)) {
            anchors[resolved.accountId] = bundle
        }
        return finalAccount to outcome
    }

    /** augment：以 identity anchor 派生 id，追加模板计数。**不改变** `account_id`。 */
    fun augment(
        accountId: String,
        newRecords: List<com.example.dissleepycat.server.derivation.TemplateRecord>,
        witnesses: List<String>,
    ): AugmentedResult {
        val anchor = anchors[accountId]
            ?: throw IllegalStateException("account $accountId 无 identity anchor：账户必须先 resolve")

        val existingIds = HashSet(anchors[accountId]!!.records.map { it.templateId })
        val augmented = resolver.augment(anchor, existingIds, newRecords)

        require(augmented.accountId == accountId) {
            "augment 不得改变 account_id：anchor=${accountId} augment=${augmented.accountId}"
        }

        templateCounts[accountId] = augmented.templateCount
        val entry = ledger.append(
            storeClass = StoreClass.STORE_TEMPLATE.wireName,
            ledgerKey = accountId,
            payload = augmented.identityAnchorDigest,
            witnessNodeIds = witnesses,
            writtenAtUnixMs = clock(),
        )
        return AugmentedResult(
            accountId = accountId,
            templateCount = augmented.templateCount,
            addedTemplateIds = augmented.addedTemplateIds,
            entrySeq = entry.seq,
            settled = entry.settled,
        )
    }

    /** 见证仲裁 —— first-settled-wins。**禁止** last-write-wins。 */
    fun arbitrate(accountId: String): ArbitrationResult {
        val entries = ledger.read(accountId, settledOnly = false)
        if (entries.isEmpty()) return ArbitrationResult(accountId, null, emptyList(), 0)

        val settled = entries.filter { it.settled }.sortedBy { it.seq }
        val baseline = settled.firstOrNull()

        // 检测冲突：同一 seq 有不同 payloadDigest 的多个 settled 条目
        val conflicts = entries
            .filter { it.settled }
            .groupBy { it.seq }
            .filterValues { it.map { e -> e.payloadDigest.toHex() }.distinct().size > 1 }
            .keys
            .sorted()

        return ArbitrationResult(
            accountId = accountId,
            baseline = baseline,
            competingSeqs = conflicts,
            settledCount = settled.size,
        )
    }

    fun knownAccountIds(): Set<String> = accountIndex.keys.map { it.second }.toSet()

    fun totalLedgerEntries(): Int = ledger.totalEntries()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

/** augment 结果。 */
data class AugmentedResult(
    val accountId: String,
    val templateCount: Int,
    val addedTemplateIds: List<String>,
    val entrySeq: Long,
    val settled: Boolean,
)

/**
 * 仲裁结果。
 *
 * `competingSeqs` 非空表示**存在真实冲突**（同一 seq 不同内容）。
 * 这不是错误，而是必须上报的事实——静默选一个就是 last-write-wins。
 */
data class ArbitrationResult(
    val accountId: String,
    val baseline: AppendOnlyLedger.Entry?,
    val competingSeqs: List<Long>,
    val settledCount: Int,
) {
    /** 是否检测到冲突（调用方应记审计并进入对账，而非静默继续）。 */
    val hasConflict: Boolean get() = competingSeqs.isNotEmpty()
}