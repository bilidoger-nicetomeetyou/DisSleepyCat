package com.example.dissleepycat.server

import com.example.dissleepycat.server.passive.AccountAvailability
import com.example.dissleepycat.server.passive.Budget
import com.example.dissleepycat.server.passive.ModalityTier
import com.example.dissleepycat.server.passive.Outcome
import com.example.dissleepycat.server.session.PassiveLinkState
import com.example.dissleepycat.server.passive.PassivePresence
import com.example.dissleepycat.server.passive.PassiveScheduler
import com.example.dissleepycat.server.passive.PresenceState
import com.example.dissleepycat.server.passive.SamplingGrant
import com.example.dissleepycat.server.passive.TierAvailability
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PROJECT-013 验收 —— 交付物 D3。
 *
 * | # | 验收 | 测试 |
 * |---|---|---|
 * | 1 | 账户不可用时 L0/L1 可用（F-17） | `testL0AlwaysAllowed` / `testL1DegradesNotPending` |
 * | 2 | 无账户时 L0 完全可用、L1 降级、L2 禁用 | `testFullGradingTable` |
 * | 3 | 后台预算不违反 R-18 | `testBudgetHardCeiling` / `testLinkDegradedNarrowsBudget` |
 * | 4 | 无模态弹窗 | `testOutcomeHasNoBlockingValue` |
 */
class PassiveBudgetTest {

    // ===== 验收 2：分级可用性决策表 =====

    @Test
    fun testFullGradingTable() {
        // 与 PROJECT-000 02-module-grading.md §1 决策表逐格比对
        val expected = mapOf(
            // tier -> (ABSENT, PROVISIONAL, READY, DEGRADED)
            ModalityTier.L0 to listOf(
                Outcome.ALLOWED, Outcome.ALLOWED, Outcome.ALLOWED, Outcome.ALLOWED,
            ),
            ModalityTier.L1 to listOf(
                Outcome.DEGRADED, Outcome.DEGRADED, Outcome.ALLOWED, Outcome.ALLOWED,
            ),
            ModalityTier.L2 to listOf(
                Outcome.PENDING_ACCOUNT, Outcome.PENDING_ACCOUNT,
                Outcome.ALLOWED, Outcome.PENDING_ACCOUNT,
            ),
            ModalityTier.L2PLUS to List(4) { Outcome.PENDING_VERIFICATION },
        )
        val availabilities = listOf(
            AccountAvailability.ABSENT,
            AccountAvailability.PROVISIONAL,
            AccountAvailability.READY,
            AccountAvailability.DEGRADED,
        )
        for ((tier, row) in expected) {
            availabilities.forEachIndexed { i, av ->
                assertEquals(
                    row[i], TierAvailability.evaluate(tier, av),
                    "${tier.wireName} @ ${av.name} 与分级刻度不符",
                )
            }
        }
    }

    // ===== 验收 1：账户非门槛（F-17）=====

    @Test
    fun testL0AlwaysAllowed() {
        for (av in AccountAvailability.entries) {
            assertEquals(
                Outcome.ALLOWED, TierAvailability.evaluate(ModalityTier.L0, av),
                "L0 在 $av 下必须 ALLOWED —— 账户不是使用前提（F-17）",
            )
            assertTrue(TierAvailability.isFullyAvailable(ModalityTier.L0, av))
        }
    }

    @Test
    fun testL1DegradesNotPending() {
        // ADR-015 R15-C1：L1 缺账户是"降级到全局默认"，不是 pending
        for (av in listOf(AccountAvailability.ABSENT, AccountAvailability.PROVISIONAL)) {
            assertEquals(
                Outcome.DEGRADED, TierAvailability.evaluate(ModalityTier.L1, av),
                "L1 在 $av 下必须 DEGRADED，不得 PENDING_ACCOUNT（R15-C1）",
            )
            // 且降级可声明（module-grading §4.2）
            assertNotNull(
                TierAvailability.degradedBehaviorId(ModalityTier.L1, av),
                "L1 降级必须可声明 degraded_behavior_id",
            )
        }
        // READY / DEGRADED 下 L1 完整可用，无降级声明
        for (av in listOf(AccountAvailability.READY, AccountAvailability.DEGRADED)) {
            assertEquals(Outcome.ALLOWED, TierAvailability.evaluate(ModalityTier.L1, av))
            assertNull(
                TierAvailability.degradedBehaviorId(ModalityTier.L1, av),
                "非降级态不得给出降级声明（否则会误报个性化已失效）",
            )
        }
    }

    @Test
    fun testL2PlusRequiresLiveVerificationEvenWhenAccountReady() {
        // 分级刻度：L2+ 依据必须来自**本次**实时验证，"已注册"不构成依据
        assertEquals(
            Outcome.PENDING_VERIFICATION,
            TierAvailability.evaluate(ModalityTier.L2PLUS, AccountAvailability.READY),
        )
    }

    @Test
    fun testL0NeverEmitsDegradedDeclaration() {
        for (av in AccountAvailability.entries) {
            assertNull(
                TierAvailability.degradedBehaviorId(ModalityTier.L0, av),
                "L0 永不降级，不得声明降级行为",
            )
        }
    }

    // ===== 验收 4：无模态 / 无阻断 =====

    @Test
    fun testOutcomeHasNoBlockingValue() {
        // 契约 account_state.proto:90-92 保留 100..199 给阻断类
        assertEquals(5, Outcome.entries.size, "8a/8b 之外只有 5 个非阻断结论")
        for (o in Outcome.entries) {
            assertTrue(
                o.id !in Outcome.RESERVED_RANGE_START..Outcome.RESERVED_RANGE_END,
                "${o.wireName} 落在阻断类保留区间",
            )
            assertFalse(
                TierAvailability.isBlocking(o),
                "${o.wireName} 不得是阻断（ADR-009 F-17 / 契约 S4）",
            )
        }
        // isBlocking 恒 false —— 不存在能返回 true 的 Outcome
        assertFalse(TierAvailability.isBlocking(Outcome.PENDING_ACCOUNT))
    }

    @Test
    fun testAccountAvailabilityHasNoDeidentifiedValue() {
        // 8b 未实现（R-07 阻塞）
        val names = AccountAvailability.entries.map { it.name }
        assertFalse(
            names.any { it.contains("DEIDENTIF", ignoreCase = true) },
            "8a 不得含去标识化状态：$names",
        )
        assertEquals(4, AccountAvailability.entries.size)
    }

    // ===== 验收 3：预算与 R-18 =====

    @Test
    fun testBudgetHardCeiling() {
        // 契约 passive.proto 默认 3；ADR-015 §4.5 禁止无限期缓冲
        assertEquals(3, Budget.HARD_CEILING_SAMPLES_PER_MINUTE)
        assertFailsWith<IllegalArgumentException> { Budget(20_000, 4, 1) }
        assertFailsWith<IllegalArgumentException> { Budget(20_000, 1000, 1) }
        assertFailsWith<IllegalArgumentException> { Budget(0, 3, 1) }
        assertFailsWith<IllegalArgumentException> { Budget(20_000, 3, 0) }
    }

    @Test
    fun testBudgetCanOnlyNarrowNotWiden() {
        val server = Budget(20_000, 3, 1)
        val client = Budget(40_000, 1, 2)
        val merged = client.narrowerThan(server)
        assertTrue(merged.isStricterOrEqual(server), "客户端只能更保守")
        assertTrue(merged.isStricterOrEqual(client))
        // 不存在放宽方向的方法：客户端无法把 1 改成 3
        assertEquals(1, merged.maxSamplesPerMinute)
        assertEquals(40_000L, merged.minSampleIntervalMs)
        assertEquals(2, merged.coarseningQuantum)
    }

    @Test
    fun testSchedulerEnforcesPerMinuteCap() {
        val s = PassiveScheduler()
        repeat(3) { assertNull(s.tryAcquire(nowMinute = 0L), "第 $it 次应在预算内") }
        assertEquals(
            PassiveScheduler.Denial.BUDGET_EXHAUSTED, s.tryAcquire(0L),
            "第 4 次必须被拒 —— 缓冲有界（R-18）",
        )
        // 下一分钟重置
        assertNull(s.tryAcquire(nowMinute = 1L))
    }

    @Test
    fun testLinkDegradedNarrowsBudget() {
        val s = PassiveScheduler()
        s.assertWithinServerCeiling()
        s.onLinkDegraded()
        assertTrue(s.effective.isStricterOrEqual(Budget.SERVER_DEFAULT), "降级只收窄")
        assertEquals(1, s.effective.maxSamplesPerMinute)
        assertEquals(40_000L, s.effective.minSampleIntervalMs)
        s.assertWithinServerCeiling()
        // 恢复后回到服务端下发值，不超过它
        s.onLinkRecovered()
        assertEquals(Budget.SERVER_DEFAULT, s.effective)
    }

    @Test
    fun testSamplingGrantIsBounded() {
        val g = SamplingGrant(maxSamples = 2)
        assertTrue(g.tryAcquire())
        assertTrue(g.tryAcquire())
        assertFalse(g.tryAcquire(), "达到上限必须返回 false 而非无限累积")
        assertFalse(g.exhausted.not())
        assertEquals(0, g.remaining)
        // 恢复后丢弃优先（ADR-002）
        g.discardAll()
        assertTrue(g.tryAcquire(), "丢弃后应可重新采样")
    }

    // ===== 被动感知：粗化且无自由文本 =====

    @Test
    fun testPassivePresenceRejectsFreeText() {
        val p = PassivePresence(coarseningQuantum = 1)
        assertFailsWith<IllegalArgumentException> { p.ingest("用户说了一句很长的话") }
        assertFailsWith<IllegalArgumentException> { p.ingest("has spaces") }
        assertFailsWith<IllegalArgumentException> { p.ingest("") }
        assertFailsWith<IllegalArgumentException> { p.ingest("a".repeat(25)) }
        // 枚举化 token 合法
        p.ingest("motion_coarse")
        p.ingest("audio_coarse")
        assertEquals(2, p.tokenCount)
    }

    @Test
    fun testPresenceUncertainIsDefaultNotAbsent() {
        // 隐私关键系统的正确默认是"不确定"而非"无人"
        val p = PassivePresence(1)
        assertEquals(PresenceState.UNKNOWN, p.estimate().state)
        p.ingest("motion_coarse")
        assertEquals(PresenceState.UNCERTAIN, p.estimate().state, "证据不足时不得判 ABSENT")
    }

    @Test
    fun testPresentationAttackRequiresLivenessNotIdentityChange() {
        val p = PassivePresence(1)
        repeat(3) { p.ingest("motion_$it") }
        val est = p.estimate()
        assertEquals(PresenceState.PRESENT, est.state)
        assertFalse(est.possiblePresentationAttack)
        assertFalse(est.requiresLivenessFactor())
    }
}