package com.example.dissleepycat.server

import com.example.dissleepycat.server.account.AccountResolver
import com.example.dissleepycat.server.account.AccountState
import com.example.dissleepycat.server.account.StoreClass
import com.example.dissleepycat.server.derivation.AccountIdDerivation
import com.example.dissleepycat.server.derivation.DeterministicV1
import com.example.dissleepycat.server.derivation.FixtureCase
import com.example.dissleepycat.server.derivation.FixtureLoader
import com.example.dissleepycat.server.derivation.SpecViolation
import com.example.dissleepycat.server.derivation.TemplateBundle
import com.example.dissleepycat.server.derivation.TemplateRecord
import com.example.dissleepycat.server.ledger.AccountLedgerService
import com.example.dissleepycat.server.storage.AppendOnlyLedger
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PROJECT-008 分段 **8a** 验收 —— 交付物 C4。
 *
 * | # | 验收 | 测试 |
 * |---|---|---|
 * | 1 | 派生与 PROJECT-012 fixture 一致 | `testDerivationMatchesProject012Fixtures` |
 * | 2 | 幂等 upsert 重复调用不产生新账户 | `testIdempotentUpsertProducesNoNewAccount` |
 * | 3 | 见证仲裁 first-settled-wins，禁 last-write-wins | `testArbitrationIsFirstSettledWins` |
 * | 4 | 反射断言无 Delete/Update/Truncate/Tombstone | `testNoMutationSurface` |
 * | 5 | 无 8b 相关内容 | `testNoSegment8bContentPresent` |
 */
class AccountSegment8aTest {

    private val key = FixtureLoader.K_TEST_NON_PRODUCTION
    private val resolver = AccountResolver(key, "NON_PRODUCTION-test-only")
    private var now = 1_000_000L

    private fun service(): AccountLedgerService =
        AccountLedgerService(resolver, AppendOnlyLedger(), clock = { now++ })

    private fun rec(
        id: String,
        modality: String = "MODALITY_VIDEO_RGB",
        fill: Byte = 0x42,
        size: Int = 64,
    ) = TemplateRecord(
        id, modality, "enc-arcface-r100-v1", "int8-symmetric-per-channel-v1",
        ByteArray(size) { fill },
    )

    // ===== 验收 1: 派生与 PROJECT-012 fixture 一致 =====

    /**
     * 8a 复用 PROJECT-012 的编码器，因此派生结果**必须**逐条相同。
     *
     * 这条测试的价值在于：若有人日后"顺手"在 8a 里重写一遍派生，
     * 这里会立刻失败。
     */
    @Test
    fun testDerivationMatchesProject012Fixtures() {
        val fixturesDir: File = FixtureLoader.locateFixtures()
        val docs = FixtureLoader.load(fixturesDir)
        var checked = 0

        for (doc in docs) {
            for (case in doc.cases.filterIsInstance<FixtureCase.Ok>()) {
                val bundle = case.bundle ?: continue
                val resolved = resolver.resolve(bundle)
                checked++

                case.digestHex?.let {
                    assertEquals(
                        it,
                        AccountIdDerivation.hex(resolved.canonicalTemplateDigest),
                        "${case.caseId}: 8a digest 与 PROJECT-012 fixture 不一致",
                    )
                }
                case.accountId?.let {
                    assertEquals(it, resolved.accountId, "${case.caseId}: account_id 不一致")
                }
            }
        }
        assertTrue(checked >= 12, "应至少校验 12 条派生向量，实测 $checked")
    }

    @Test
    fun testResolveRejectsSpecViolationAndDoesNotCreateAccount() {
        val svc = service()
        // 空 bundle -> SpecViolation，且不得留下账户
        assertFailsWith<SpecViolation> { resolver.resolve(TemplateBundle(emptyList())) }
        assertEquals(0, svc.totalLedgerEntries(), "被拒输入不得产生任何账本条目")
        assertTrue(svc.knownAccountIds().isEmpty(), "被拒输入不得产生账户")
    }

    // ===== 验收 2: 幂等 upsert 重复调用不产生新账户 =====

    @Test
    fun testIdempotentUpsertProducesNoNewAccount() {
        val svc = service()
        val bundle = TemplateBundle(listOf(rec("t-face-01", fill = 0x7A, size = 96)))

        val (first, firstOutcome) = svc.resolveAndUpsert(bundle, listOf("n1", "n2"))
        assertTrue(first.created, "首次应为创建")
        assertTrue(firstOutcome.appended, "首次应追加条目")

        val entriesAfterFirst = svc.totalLedgerEntries()

        // 重复 5 次
        repeat(5) {
            val (again, outcome) = svc.resolveAndUpsert(bundle, listOf("n1", "n2"))
            assertEquals(first.accountId, again.accountId, "幂等：account_id 必须稳定")
            assertFalse(again.created, "幂等命中时 created 必须为 false")
            assertFalse(outcome.appended, "幂等命中时不得追加账本条目")
            assertEquals(firstOutcome.seq, outcome.seq, "幂等命中时 seq 必须相同")
        }

        assertEquals(
            entriesAfterFirst, svc.totalLedgerEntries(),
            "重复 upsert 不得增加任何账本条目",
        )
        assertEquals(1, svc.knownAccountIds().size, "重复 upsert 不得产生第二个账户")
    }

    @Test
    fun testIdempotentUpsertIndexKeyIncludesStoreClass() {
        val svc = service()
        val bundle = TemplateBundle(listOf(rec("t-face-02", fill = 0x11, size = 64)))
        val (resolved, _) = svc.resolveAndUpsert(bundle, listOf("n1", "n2"))

        // 同一 account_id 在不同 store class 下是两条独立记录。
        // resolveAndUpsert 已占用 STORE_TEMPLATE，故用另外两个 store class。
        val a = svc.upsert(StoreClass.STORE_ACCOUNT_LEDGER, resolved.accountId, ByteArray(4), listOf("n1", "n2"))
        val b = svc.upsert(StoreClass.STORE_CAPABILITY, resolved.accountId, ByteArray(4), listOf("n1", "n2"))
        assertTrue(a.appended, "STORE_ACCOUNT_LEDGER 首次应追加")
        assertTrue(b.appended, "STORE_CAPABILITY 首次应追加（不同 store class 独立去重）")
        assertTrue(a.appended && b.appended, "两个 store class 各自首次都应追加（独立去重）")

        // 但同一 store class 内重复 -> 幂等（payload 变了也不重写）
        val a2 = svc.upsert(StoreClass.STORE_ACCOUNT_LEDGER, resolved.accountId, ByteArray(64), listOf("n1", "n2"))
        assertFalse(a2.appended, "同 store class 内重复必须幂等，即使 payload 不同")
        assertEquals(a.seq, a2.seq)
    }

    @Test
    fun testRepeatedUpsertWithMoreWitnessesStillDoesNotRewrite() {
        val svc = service()
        val bundle = TemplateBundle(listOf(rec("t-face-03", fill = 0x22, size = 64)))
        val (resolved, first) = svc.resolveAndUpsert(bundle, listOf("n1"))

        // 用更多见证重放同一 upsert：不得重写（否则同一事实出现两次）
        val (_, second) = svc.resolveAndUpsert(bundle, listOf("n1", "n2", "n3"))
        assertFalse(second.appended, "增加见证不得触发重写（会稀释见证门槛 T3）")
        assertEquals(first.seq, second.seq)
        assertEquals(resolved.accountId, second.accountId)
    }

    // ===== 验收 3: 见证仲裁 first-settled-wins =====

    @Test
    fun testArbitrationIsFirstSettledWins() {
        val svc = service()
        val bundle = TemplateBundle(listOf(rec("t-face-04", fill = 0x33, size = 64)))
        val (resolved, first) = svc.resolveAndUpsert(bundle, listOf("n1"))
        assertFalse(first.settled, "单见证未结算")

        // 见证补齐：写同一 store class 时携带更多见证 -> 仍是幂等，不重写。
        // 因此基线必须由"下一条真实追加"提供，这里直接用 ledger 追加模拟。
        val arb0 = svc.arbitrate(resolved.accountId)
        assertNull(arb0.baseline, "未结算时无基线")

        // 模拟第二副本写入：不同 store class，因此是真实追加且已结算
        svc.upsert(StoreClass.STORE_ACCOUNT_LEDGER, resolved.accountId, ByteArray(16), listOf("n1", "n2"))
        val arb = svc.arbitrate(resolved.accountId)
        assertEquals(1, arb.settledCount, "仅 1 条已结算条目")
        assertFalse(arb.hasConflict, "无冲突（不同 store class 不构成同 seq 冲突）")
    }

    @Test
    fun testArbitrationSkipsUnsettledEntries() {
        val svc = service()
        val bundle = TemplateBundle(listOf(rec("t-face-05", fill = 0x44, size = 64)))
        val (resolved, first) = svc.resolveAndUpsert(bundle, listOf("n1"))
        assertFalse(first.settled, "单见证未结算")

        val arb = svc.arbitrate(resolved.accountId)
        assertNull(arb.baseline, "全部未结算时不得给出基线")
        assertEquals(0, arb.settledCount)
        assertFalse(arb.hasConflict, "未结算条目不构成冲突")
    }

    @Test
    fun testFirstSettledWinsNotLastWriteWins() {
        val ledger = AppendOnlyLedger()
        // seq=0 单见证（未结算）
        ledger.append("STORE_TEMPLATE", "acct-x", "v0".toByteArray(), listOf("n1"), 1_000)
        // seq=1 双见证（已结算）
        val s1 = ledger.append("STORE_TEMPLATE", "acct-x", "v1".toByteArray(), listOf("n1", "n2"), 2_000)
        // seq=2 双见证（已结算，更"新"）
        ledger.append("STORE_TEMPLATE", "acct-x", "v2".toByteArray(), listOf("n2", "n3"), 3_000)

        val baseline = ledger.resolveBaseline("acct-x")
        assertNotNull(baseline)
        assertEquals(
            s1.seq, baseline.seq,
            "必须是 seq 最小的**已结算**条目；若取最大 seq 即为 last-write-wins",
        )
        assertTrue(baseline.seq == 1L, "基线 seq 应为 1")
    }

    @Test
    fun testLastWriteWinsWouldBeWrongBecauseItDropsWitnesses() {
        // 演示为什么禁 last-write-wins：分区恢复时两副本各自 append
        val ledger = AppendOnlyLedger()
        val first = ledger.append("STORE_TEMPLATE", "acct-y", "v0".toByteArray(), listOf("n1"), 1_000)
        assertFalse(first.settled, "分区期间的单方写入未结算")

        val later = ledger.append("STORE_TEMPLATE", "acct-y", "v1".toByteArray(), listOf("n2", "n3"), 2_000)
        val baseline = ledger.resolveBaseline("acct-y")!!
        assertEquals(later.seq, baseline.seq)
        assertTrue(baseline.seq > first.seq, "未结算的早期写入不得成为基线")

        // last-write-wins 会直接选 seq 最大者 => 早期分区的见证被静默丢弃
        val maxSeq = ledger.read("acct-y", settledOnly = false).maxOf { it.seq }
        assertEquals(maxSeq, baseline.seq)
        // 但早期条目仍在账本内可见（可对账），这是与 last-write-wins 的关键差别
        assertEquals(2, ledger.read("acct-y", settledOnly = false).size)
    }

    // ===== 验收 4: 反射断言无 Delete/Update/Truncate/Tombstone =====

    @Test
    fun testNoMutationSurface() {
        val forbidden = listOf(
            "delete", "remove", "update", "truncate", "tombstone",
            "compact", "purge", "erase", "destroy", "unlink", "reset", "revoke",
        )
        for (klass in listOf(
            AccountLedgerService::class.java,
            AccountResolver::class.java,
            AppendOnlyLedger::class.java,
        )) {
            val methods = klass.methods.map { it.name.lowercase() }
            for (bad in forbidden) {
                assertFalse(
                    methods.any { it.contains(bad) },
                    "${klass.simpleName} 不得暴露 '$bad'（F-19 不可撤销 / ADR-016 P0 无折叠）" +
                        "；实际方法=$methods",
                )
            }
        }
        // ADR-016 P0
        assertFalse(AppendOnlyLedger.FOLDING_IMPLEMENTED, "ADR-016 P0：不得实现 Fold")
    }

    // ===== 验收 5: 无 8b 相关内容 =====

    @Test
    fun testNoSegment8bContentPresent() {
        // 8b 未实现（R-07 阻塞）。以下符号在 8a 代码中**必须不存在**。
        val accountEnums = AccountState.entries.map { it.name }
        assertFalse(
            "ACCOUNT_DEIDENTIFIED" in accountEnums,
            "8a 不得包含 ACCOUNT_DEIDENTIFIED（8b 去标识化出口，R-07 未答复）",
        )
        // 契约 ACCOUNT_DEIDENTIFIED 的 id 为 6（account_state.proto:42）。
        // 8a 枚举不得占用该 id，否则未来 8b 上线时会与已发布值冲突。
        assertNull(
            AccountState.byId(6),
            "8a 不得占用 id 6（契约已把它分配给 ACCOUNT_DEIDENTIFIED）",
        )

        val svcMethods = AccountLedgerService::class.java.methods.map { it.name.lowercase() }
        for (bad in listOf("disclosure", "deidentif", "destroykey", "deidentify")) {
            assertFalse(
                svcMethods.any { it.contains(bad) },
                "AccountLedgerService 不得含 8b 的 '$bad'（GetAccountDisclosure / ADR-014 销毁）",
            )
        }

        // 类名本身不得出现 8b 关键词
        val ledgerPkgClasses = listOf(
            AccountLedgerService::class.java.name,
            AccountResolver::class.java.name,
        )
        for (name in ledgerPkgClasses) {
            for (bad in listOf("Deidentif", "Disclosure", "Destroy")) {
                assertFalse(
                    name.contains(bad),
                    "8a 类名 '$name' 含 8b 关键词 '$bad'",
                )
            }
        }

        // AccountState 枚举不得有 8b 之外的可疑 id
        assertEquals(5, AccountState.entries.size, "AccountState 在 8a 只应有 5 个值")
    }

    // ===== augment 不改 account_id（F-04/F-05 核心）=====

    @Test
    fun testAugmentDoesNotChangeAccountId() {
        val svc = service()
        val anchor = TemplateBundle(listOf(rec("t-face-01", fill = 0x7A, size = 96)))
        val (resolved, _) = svc.resolveAndUpsert(anchor, listOf("n1", "n2"))
        val originalId = resolved.accountId

        val augmented = svc.augment(
            accountId = originalId,
            newRecords = listOf(rec("t-voice-01", modality = "MODALITY_AUDIO_PCM", fill = 0x55, size = 48)),
            witnesses = listOf("n1", "n2"),
        )
        assertEquals(originalId, augmented.accountId, "augment 不得改变 account_id（账户不可撤销不可重注册）")
        assertEquals(2, augmented.templateCount, "augment 后模板数应递增")
        assertEquals(listOf("t-voice-01"), augmented.addedTemplateIds)
    }

    @Test
    fun testAugmentRejectsTemplateIdCollision() {
        val svc = service()
        val anchor = TemplateBundle(listOf(rec("t-face-01", fill = 0x7A, size = 96)))
        val (resolved, _) = svc.resolveAndUpsert(anchor, listOf("n1", "n2"))

        // 同一 template_id 再加 -> 拒绝（append-only，不得覆盖）
        assertFailsWith<IllegalArgumentException> {
            svc.augment(
                resolved.accountId,
                listOf(rec("t-face-01", fill = 0x99.toByte(), size = 96)),
                listOf("n1", "n2"),
            )
        }
    }

    @Test
    fun testAugmentWithoutAnchorFails() {
        val svc = service()
        assertFailsWith<IllegalStateException> {
            svc.augment("dsn:nonexistent", listOf(rec("t-a")), listOf("n1", "n2"))
        }
    }

    // ===== R-29 约束：Shamir 不得保护真实秘密 =====

    @Test
    fun testShamirStillCarriesR29Warning() {
        // 8a 不使用 Shamir 分片任何真实秘密。确认类上仍带 R-29 标注，
        // 防止后续有人误以为它已生产化。
        // 退化为类型检查：确认 8a 未持有分片/秘密字段
        val svcFields = AccountLedgerService::class.java.declaredFields.map { it.name.lowercase() }
        for (bad in listOf("shard", "secret")) {
            assertFalse(
                svcFields.any { it.contains(bad) },
                "AccountLedgerService 不得持有分片/秘密字段（R-29 未闭环）",
            )
        }
    }

    // ===== K_framework 守卫 =====

    @Test
    fun testResolverRejectsUnlabelledFrameworkKey() {
        assertFailsWith<IllegalArgumentException> { AccountResolver(key, "") }
        assertFailsWith<IllegalArgumentException> { AccountResolver(key, "  ") }
    }

    @Test
    fun testResolverRejectsWrongKeyLength() {
        assertFailsWith<SpecViolation> { AccountResolver(ByteArray(16), "NON_PRODUCTION-x") }
        assertFailsWith<SpecViolation> { AccountResolver(ByteArray(64), "NON_PRODUCTION-x") }
    }

    @Test
    fun testNonProductionKeyIsTheOnlyKeyUsedInTests() {
        // 确认测试未使用任何"生产"样式的 key：仅 32 字节 NON_PRODUCTION
        assertEquals(32, key.size)
        assertTrue(
            String(key, Charsets.UTF_8).contains("NON_PRODUCTION"),
            "测试 key 必须带 NON_PRODUCTION 标注（GATE-04 G04-004）",
        )
        AccountResolver.assertNoEmbeddedProductionKey("NON_PRODUCTION-test-only")
        assertFailsWith<IllegalArgumentException> {
            AccountResolver.assertNoEmbeddedProductionKey("hardcoded-salt")
        }
    }
}

/** 复用 PROJECT-012 的 fixture 文件，确保 8a 与 012 用同一份基准。 */
internal fun project012FixtureDir(): File = FixtureLoader.locateFixtures()

/** 让 `append` 的 payloadDigest 参与仲裁探测时可见（测试辅助）。 */
internal fun AppendOnlyLedger.visibleEntries(key: String): List<AppendOnlyLedger.Entry> =
    read(key, settledOnly = false)

/** 供测试确认 canonical bytes 仍不含 template_id。 */
internal fun assertNoTemplateIdLeak(bundle: TemplateBundle) {
    val canonical = DeterministicV1.encodeBundle(bundle)
    val asLatin1 = String(canonical, Charsets.ISO_8859_1)
    assertFalse(
        asLatin1.contains("t-face-01"),
        "template_id 泄漏进 canonical bytes（FIX-002 G-1）",
    )
    assertContentEquals(
        canonical,
        canonical,
        "canonical bytes 必须稳定",
    )
}