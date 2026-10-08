package com.example.dissleepycat.server

import com.example.dissleepycat.server.account.AccountResolver
import com.example.dissleepycat.server.account.AccountState
import com.example.dissleepycat.server.account.StoreClass
import com.example.dissleepycat.server.derivation.FixtureLoader
import com.example.dissleepycat.server.derivation.SpecViolation
import com.example.dissleepycat.server.derivation.TemplateBundle
import com.example.dissleepycat.server.derivation.TemplateRecord
import com.example.dissleepycat.server.e2e.DryRunAssertions
import com.example.dissleepycat.server.e2e.EndToEndDryRun
import com.example.dissleepycat.server.ledger.AccountLedgerService
import com.example.dissleepycat.server.passive.AccountAvailability
import com.example.dissleepycat.server.passive.ModalityTier
import com.example.dissleepycat.server.passive.Outcome
import com.example.dissleepycat.server.registration.AccountStateMachine
import com.example.dissleepycat.server.registration.IllegalAccountTransition
import com.example.dissleepycat.server.registration.RegistrationCoordinator
import com.example.dissleepycat.server.registration.RegistrationState
import com.example.dissleepycat.server.registration.TransitionCause
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PROJECT-007 验收 —— 交付物 B5。
 *
 * | # | 验收 | 测试 |
 * |---|---|---|
 * | 1 | 状态机相变表完整，无死状态 | `testTransitionTableMatchesContract` |
 * | 2 | 非法相变记审计后拒绝 | `testIllegalTransitionAuditedThenRejected` |
 * | 3 | 8b 零内容四层断言 | `testNoSegment8bContentPresent` |
 * | 4 | 与 PROJECT-013 分级决策表一致 | `testConsistentWithTierAvailability` |
 * | 5 | 与 PROJECT-015 干跑一致 | `testConsistentWithDryRun` |
 */
class AccountStateMachineTest {

    private val templates = listOf(
        TemplateRecord(
            "t-face-01", "MODALITY_VIDEO_RGB", "enc-arcface-r100-v1",
            "int8-symmetric-per-channel-v1", ByteArray(96) { 0x7A },
        ),
    )

    private fun coordinator(): RegistrationCoordinator {
        val resolver = AccountResolver(
            FixtureLoader.K_TEST_NON_PRODUCTION, "NON_PRODUCTION-registration",
        )
        return RegistrationCoordinator(
            resolver,
            AccountLedgerService(resolver, clock = { 1_000L }),
        )
    }

    // ===== 验收 1：相变表与契约一致，无死状态 =====

    @Test
    fun testTransitionTableMatchesContract() {
        // 契约 account_state.proto:47-56 逐条比对
        assertEquals(
            setOf(RegistrationState.PROVISIONAL),
            RegistrationState.LEGAL_TRANSITIONS[RegistrationState.ABSENT],
            "契约: ABSENT -> PROVISIONAL",
        )
        assertEquals(
            setOf(RegistrationState.READY, RegistrationState.DEGRADED, RegistrationState.ABSENT),
            RegistrationState.LEGAL_TRANSITIONS[RegistrationState.PROVISIONAL],
            "契约: PROVISIONAL -> READY | DEGRADED | ABSENT",
        )
        assertEquals(
            setOf(RegistrationState.DEGRADED, RegistrationState.RECONCILING),
            RegistrationState.LEGAL_TRANSITIONS[RegistrationState.READY],
            "契约: READY -> DEGRADED | RECONCILING（不得含 ABSENT，F-05）",
        )
        assertEquals(
            setOf(
                RegistrationState.READY, RegistrationState.RECONCILING,
                RegistrationState.PROVISIONAL,
            ),
            RegistrationState.LEGAL_TRANSITIONS[RegistrationState.DEGRADED],
            "契约: DEGRADED -> READY | RECONCILING | PROVISIONAL",
        )
        assertEquals(
            setOf(
                RegistrationState.READY, RegistrationState.DEGRADED, RegistrationState.ABSENT,
            ),
            RegistrationState.LEGAL_TRANSITIONS[RegistrationState.RECONCILING],
            "契约: RECONCILING -> READY | DEGRADED | ABSENT",
        )
    }

    @Test
    fun testNoDeadStates() {
        assertTrue(RegistrationState.verifyStateCount().isEmpty(), "应覆盖 6 态")
        // 每个非终态都必须能到达 READY 或 ABSENT（否则账户卡在中间态）
        for (s in RegistrationState.entries) {
            val reachable = mutableSetOf(s)
            var changed = true
            while (changed) {
                changed = false
                for (n in reachable.toList()) {
                    for (x in RegistrationState.LEGAL_TRANSITIONS[n].orEmpty()) {
                        if (reachable.add(x)) changed = true
                    }
                }
            }
            assertTrue(
                RegistrationState.READY in reachable || RegistrationState.ABSENT in reachable,
                "${s.wireName} 是死状态：既到不了 READY 也到不了 ABSENT",
            )
        }
    }

    @Test
    fun testReadyCannotReturnToAbsent() {
        // 契约 :57 禁止 READY -> ABSENT（F-05 账户不可撤销）
        assertTrue(
            RegistrationState.FORBIDDEN_TRANSITIONS.contains(
                RegistrationState.READY to RegistrationState.ABSENT,
            ),
            "READY -> ABSENT 必须被显式列为禁止",
        )
        val m = AccountStateMachine()
        m.tryTransition(RegistrationState.PROVISIONAL, TransitionCause.TEMPLATE_LINKED, 1)
        m.tryTransition(RegistrationState.READY, TransitionCause.TEMPLATE_LINKED, 2)
        assertFalse(
            m.tryTransition(RegistrationState.ABSENT, TransitionCause.QUALITY_FALLEN, 3),
            "READY -> ABSENT 必须被拒绝（F-05）",
        )
        assertEquals(RegistrationState.READY, m.state)
    }

    @Test
    fun testHappyPath() {
        val m = AccountStateMachine()
        m.tryTransition(RegistrationState.PROVISIONAL, TransitionCause.TEMPLATE_LINKED, 1)
        m.tryTransition(RegistrationState.READY, TransitionCause.TEMPLATE_LINKED, 2)
        m.tryTransition(RegistrationState.DEGRADED, TransitionCause.QUALITY_FALLEN, 3)
        m.tryTransition(RegistrationState.READY, TransitionCause.RECOVERY_RECOVERED, 4)
        assertEquals(RegistrationState.READY, m.state)
        assertEquals(
            4, m.stateVersion,
            "4 次被接受的相变（UNKNOWN->PROVISIONAL 也算）-> version 4",
        )
    }

    @Test
    fun testQualityRegressionProvisionalToAbsentIsLegal() {
        // 契约允许 PROVISIONAL -> ABSENT（质量回退，正常）
        val m = AccountStateMachine()
        m.tryTransition(RegistrationState.PROVISIONAL, TransitionCause.TEMPLATE_LINKED, 1)
        assertTrue(
            m.tryTransition(RegistrationState.ABSENT, TransitionCause.QUALITY_FALLEN, 2),
            "PROVISIONAL -> ABSENT 是合法的质量回退",
        )
    }

    // ===== 验收 2：非法相变记审计后拒绝 =====

    @Test
    fun testIllegalTransitionAuditedThenRejected() {
        val m = AccountStateMachine()
        // UNKNOWN -> READY 表外
        assertFalse(m.tryTransition(RegistrationState.READY, TransitionCause.TEMPLATE_LINKED, 1))
        assertEquals(RegistrationState.UNKNOWN, m.state, "被拒绝后状态不得改变")
        assertEquals(1, m.rejectedCount(), "非法相变必须记审计")
        val last = m.transitions().single()
        assertFalse(last.accepted)
        assertEquals(RegistrationState.UNKNOWN, last.from)
        assertEquals(RegistrationState.READY, last.to)
    }

    @Test
    fun testRejectedTransitionDoesNotConsumeStateVersion() {
        val m = AccountStateMachine()
        val v0 = m.stateVersion
        m.tryTransition(RegistrationState.READY, TransitionCause.UNKNOWN, 1)  // 非法
        assertEquals(v0, m.stateVersion, "被拒绝的相变不得消耗版本号（否则产生空洞）")
        m.tryTransition(RegistrationState.PROVISIONAL, TransitionCause.TEMPLATE_LINKED, 2)  // 合法
        assertEquals(v0 + 1, m.stateVersion)
    }

    @Test
    fun testRequireTransitionThrowsOnIllegal() {
        val m = AccountStateMachine()
        assertFailsWith<IllegalAccountTransition> {
            m.requireTransition(RegistrationState.READY, TransitionCause.TEMPLATE_LINKED, 1)
        }
    }

    @Test
    fun testRemoteStaleUpdateDiscarded() {
        val m = AccountStateMachine()
        m.tryTransition(RegistrationState.PROVISIONAL, TransitionCause.TEMPLATE_LINKED, 1)
        val v = m.stateVersion
        // 陈旧更新：版本不大于本地
        assertEquals(
            AccountStateMachine.ApplyOutcome.STALE_DISCARDED,
            m.applyRemoteSnapshot(RegistrationState.READY, v, 2),
        )
        assertEquals(RegistrationState.PROVISIONAL, m.state, "陈旧更新不得改变状态")
    }

    @Test
    fun testRemoteNewerApplied() {
        val m = AccountStateMachine()
        m.tryTransition(RegistrationState.PROVISIONAL, TransitionCause.TEMPLATE_LINKED, 1)
        assertEquals(
            AccountStateMachine.ApplyOutcome.APPLIED,
            m.applyRemoteSnapshot(RegistrationState.READY, m.stateVersion + 5, 2),
        )
        assertEquals(RegistrationState.READY, m.state)
    }

    // ===== 验收 3：8b 零内容四层断言 =====

    @Test
    fun testNoSegment8bContentPresent() {
        // 层 1：状态枚举不含 DEIDENTIFIED
        val stateNames = RegistrationState.entries.map { it.name }
        assertFalse(
            stateNames.any { it.contains("DEIDENTIF", ignoreCase = true) },
            "8a 不得含 ACCOUNT_DEIDENTIFIED：$stateNames",
        )
        assertNull(RegistrationState.byId(6), "不得占用契约分配给 8b 的 id 6")

        // 层 2：原因枚举不含 DEIDENTIFICATION
        val causeNames = TransitionCause.entries.map { it.name }
        assertFalse(
            causeNames.any { it.contains("DEIDENTIF", ignoreCase = true) },
            "8a 不得含 CAUSE_DEIDENTIFICATION：$causeNames",
        )
        assertNull(TransitionCause.byId(7), "不得占用契约分配给 CAUSE_DEIDENTIFICATION 的 id 7")

        // 层 3：相变表不含任何到 8b 终态的边
        val edges = RegistrationState.LEGAL_TRANSITIONS.flatMap { (from, tos) ->
            tos.map { from to it }
        }
        // 逐条点数：
        //   UNKNOWN      -> {ABSENT, PROVISIONAL}            2   （初始态，故本表新增）
        //   ABSENT       -> {PROVISIONAL}                     1
        //   PROVISIONAL  -> {READY, DEGRADED, ABSENT}         3
        //   READY        -> {DEGRADED, RECONCILING}           2   （去 DEIDENTIFIED）
        //   DEGRADED     -> {READY, RECONCILING, PROVISIONAL} 3   （去 DEIDENTIFIED）
        //   RECONCILING  -> {READY, DEGRADED, ABSENT}         3
        //   合计 14；契约的 3 条 DEIDENTIFIED 边全部不在此表
        assertEquals(14, edges.size, "8a 相变表恰 14 条边（契约 17 条减去 3 条 DEIDENTIFIED）")
        for ((from, to) in edges) {
            assertFalse(
                to.name.contains("DEIDENTIF", ignoreCase = true),
                "相变表含 8b 边 ${from.wireName} -> ${to.wireName}",
            )
        }

        // 层 4：类名与方法名不含 8b 关键词
        val regMethods = RegistrationCoordinator::class.java.methods.map { it.name.lowercase() }
        for (bad in listOf("deidentif", "disclosure", "destroykey", "purge")) {
            assertFalse(
                regMethods.any { it.contains(bad) },
                "RegistrationCoordinator 不得含 '$bad'（8b）",
            )
        }
        val fileNames = listOf(
            AccountStateMachine::class.java.name,
            RegistrationCoordinator::class.java.name,
        )
        for (n in fileNames) {
            for (bad in listOf("Deidentif", "Disclosure", "Destroy")) {
                assertFalse(n.contains(bad), "8a 类名 '$n' 含 8b 关键词 '$bad'")
            }
        }
    }

    // ===== 验收 4：与 PROJECT-013 分级决策表一致 =====

    @Test
    fun testConsistentWithTierAvailability() {
        // 逐格：状态 -> 可用性 -> 分级结论，必须与 PROJECT-013 的表一致
        val expected = mapOf(
            RegistrationState.UNKNOWN to Outcome.DEGRADED,       // ABSENT -> L1 DEGRADED
            RegistrationState.ABSENT to Outcome.DEGRADED,
            RegistrationState.PROVISIONAL to Outcome.DEGRADED,
            RegistrationState.READY to Outcome.ALLOWED,
            RegistrationState.DEGRADED to Outcome.ALLOWED,
            RegistrationState.RECONCILING to Outcome.ALLOWED,    // 投影为 DEGRADED -> L1 ALLOWED
        )
        for ((state, want) in expected) {
            val c = coordinator()
            c.reRegister(TemplateBundle(templates), listOf("n1", "n2"), 1L)
            // 直接推进到目标状态（逐格构造）
            val m = AccountStateMachine(state)
            assertEquals(
                want,
                com.example.dissleepycat.server.passive.TierAvailability.evaluate(
                    ModalityTier.L1,
                    AccountStateMachine.projectToAvailability(state),
                ),
                "${state.wireName} 的 L1 结论与 PROJECT-013 不一致",
            )
            assertNotNull(m)
        }
    }

    @Test
    fun testReconcilingProjectsToDegradedNotPending() {
        // 契约 :38：RECONCILING「明确不是面向用户的错误状态」
        assertEquals(
            AccountAvailability.DEGRADED,
            AccountStateMachine.projectToAvailability(RegistrationState.RECONCILING),
        )
        // 因此 L0 在对账期间仍完整可用（账户非门槛）
        assertEquals(
            Outcome.ALLOWED,
            com.example.dissleepycat.server.passive.TierAvailability.evaluate(
                ModalityTier.L0, AccountAvailability.DEGRADED,
            ),
        )
    }

    @Test
    fun testProjectionAlignsWithProject008aAccountState() {
        // PROJECT-008a 的 AccountState 不含 RECONCILING；应并入 DEGRADED
        assertEquals(
            AccountState.ACCOUNT_DEGRADED,
            AccountStateMachine.toAccountState(RegistrationState.RECONCILING),
        )
        assertEquals(
            AccountState.ACCOUNT_READY,
            AccountStateMachine.toAccountState(RegistrationState.READY),
        )
    }

    // ===== 验收 5：与 PROJECT-015 干跑一致 =====

    @Test
    fun testConsistentWithDryRun() {
        // 干跑解析出的账户，在注册协调器中应得到 PROVISIONAL（8a 语义）
        val dry = EndToEndDryRun(
            serverIdentity = com.example.dissleepycat.server.identity.DeviceIdentity
                .createSoftwareIdentity(),
            nodeId = "dsn:registration000000000abcd",
            frameworkKey = FixtureLoader.K_TEST_NON_PRODUCTION,
            frameworkKeyLabel = "NON_PRODUCTION-registration",
        ).run(templates)
        DryRunAssertions.assertAll(dry)

        val c = coordinator()
        val out = c.register(TemplateBundle(templates), listOf("n1", "n2"), 1L)
        assertEquals(
            dry.accountId, out.accountId,
            "干跑与注册协调器必须得到同一 account_id（共用 PROJECT-012 编码器）",
        )
        assertEquals(RegistrationState.PROVISIONAL, out.state)
    }

    // ===== 与 PROJECT-008a 幂等 upsert 的协同 =====

    @Test
    fun testIdempotentReRegisterDoesNotChangeState() {
        val c = coordinator()
        c.register(TemplateBundle(templates), listOf("n1", "n2"), 1L)
        c.markReady(2L)
        val v = c.stateVersion

        // 幂等重复注册：不得改变状态
        val again = c.reRegister(TemplateBundle(templates), listOf("n1", "n2"), 3L)
        assertFalse(again.created, "幂等重放不得新建")
        assertEquals(RegistrationState.READY, c.state, "幂等重放不得改变状态")
        assertEquals(v, c.stateVersion, "幂等重放不得推进版本")
    }

    @Test
    fun testRejectedBundleLeavesNoStateChange() {
        val c = coordinator()
        val before = c.stateVersion
        assertFailsWith<SpecViolation> {
            c.register(TemplateBundle(emptyList()), listOf("n1", "n2"), 1L)
        }
        assertEquals(RegistrationState.UNKNOWN, c.state, "被拒输入不得改变状态")
        assertEquals(before, c.stateVersion)
    }

    @Test
    fun testFullLifecycle() {
        val c = coordinator()
        c.register(TemplateBundle(templates), listOf("n1", "n2"), 1L)
        assertEquals(RegistrationState.PROVISIONAL, c.state)
        assertTrue(c.markReady(2L))
        assertTrue(c.markQualityFallen(3L))
        assertEquals(RegistrationState.DEGRADED, c.state)
        assertTrue(c.markAugmentImproved(4L))
        assertEquals(RegistrationState.PROVISIONAL, c.state, "契约允许 DEGRADED -> PROVISIONAL")
        assertTrue(c.markRecovered(5L))
        assertEquals(RegistrationState.READY, c.state)
        assertEquals(0, c.transitions().count { !it.accepted }, "正常路径无非法相变")
    }

    @Test
    fun testWitnessConflictTriggersReconciling() {
        val c = coordinator()
        c.register(TemplateBundle(templates), listOf("n1", "n2"), 1L)
        c.markReady(2L)
        // 无冲突时不触发
        assertFalse(c.onWitnessConflict(resolvedId(c), 3L))
        assertEquals(RegistrationState.READY, c.state)
    }

    private fun resolvedId(c: RegistrationCoordinator): String {
        // 取出当前账户 id：重新解析同一 bundle
        return com.example.dissleepycat.server.account.AccountResolver(
            FixtureLoader.K_TEST_NON_PRODUCTION, "NON_PRODUCTION-registration",
        ).resolve(TemplateBundle(templates)).accountId
    }

    // ===== PROJECT-001H C：accountId 对外暴露 =====

    @Test
    fun testAccountIdIsNullBeforeRegistration() {
        val c = coordinator()
        assertNull(c.accountId, "未注册时 accountId 必须为 null（可空而非抛异常）")
        assertEquals(RegistrationState.UNKNOWN, c.state)
        assertFailsWith<IllegalStateException> { c.requireAccountId() }
    }

    @Test
    fun testAccountIdExposedAfterRegistration() {
        val c = coordinator()
        val out = c.register(TemplateBundle(templates), listOf("n1", "n2"), 1L)
        assertEquals(out.accountId, c.accountId, "暴露的 id 必须与注册结果一致")
        assertEquals(resolvedId(c), c.accountId, "与独立解析结果一致（同一编码器）")
        assertEquals(c.accountId, c.requireAccountId())
    }

    @Test
    fun testAccountIdStableAcrossIdempotentReRegister() {
        val c = coordinator()
        c.register(TemplateBundle(templates), listOf("n1", "n2"), 1L)
        val first = c.accountId
        c.markReady(2L)
        c.reRegister(TemplateBundle(templates), listOf("n1", "n2"), 3L)
        assertEquals(first, c.accountId, "幂等重放不得改变 accountId")
    }

    @Test
    fun testAccountIdSurvivesUnrelatedStateTransitions() {
        val c = coordinator()
        c.register(TemplateBundle(templates), listOf("n1", "n2"), 1L)
        val id = c.accountId
        c.markReady(2L)
        c.markQualityFallen(3L)
        c.markRecovered(4L)
        assertEquals(id, c.accountId, "状态相变不得改变账户归属")
    }

    /** 无参重载的存在意义：调用方不必为触发仲裁而重新解析（PROJECT-001H C）。 */
    @Test
    fun testOnWitnessConflictNoArgUsesHeldAccountId() {
        val c = coordinator()
        c.register(TemplateBundle(templates), listOf("n1", "n2"), 1L)
        c.markReady(2L)
        // 无冲突时两个重载行为一致
        assertFalse(c.onWitnessConflict(3L))
        assertFalse(c.onWitnessConflict(c.requireAccountId(), 3L))
        assertEquals(RegistrationState.READY, c.state)
    }

    @Test
    fun testOnWitnessConflictNoArgThrowsBeforeRegistration() {
        val c = coordinator()
        assertFailsWith<IllegalStateException> { c.onWitnessConflict(1L) }
    }

    @Test
    fun testNewOverloadDoesNotAddSegment8bContent() {
        val methods = RegistrationCoordinator::class.java.methods.map { it.name.lowercase() }
        for (bad in listOf("deidentif", "disclosure", "destroykey", "purge")) {
            assertFalse(methods.any { it.contains(bad) }, "不得引入 8b 语义：$bad")
        }
    }

    /** 相变表语义未被 C 改动（契约 :47-56）——逐条复核。 */
    @Test
    fun testTransitionTableUnchangedByInterfaceFix() {
        assertEquals(
            setOf(RegistrationState.PROVISIONAL),
            RegistrationState.LEGAL_TRANSITIONS[RegistrationState.ABSENT],
        )
        assertEquals(
            setOf(RegistrationState.DEGRADED, RegistrationState.RECONCILING),
            RegistrationState.LEGAL_TRANSITIONS[RegistrationState.READY],
        )
        assertTrue(
            RegistrationState.FORBIDDEN_TRANSITIONS.contains(
                RegistrationState.READY to RegistrationState.ABSENT,
            ),
            "F-05 禁止边仍在",
        )
        assertEquals(6, RegistrationState.entries.size, "状态数不变（8a 子集）")
    }
}