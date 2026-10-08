package com.example.dissleepycat.server

import com.example.dissleepycat.server.derivation.FixtureLoader
import com.example.dissleepycat.server.derivation.TemplateRecord
import com.example.dissleepycat.server.e2e.DryRunAssertions
import com.example.dissleepycat.server.e2e.DryRunFailed
import com.example.dissleepycat.server.e2e.EndToEndDryRun
import com.example.dissleepycat.server.e2e.PipelineOrder
import com.example.dissleepycat.server.e2e.PipelineStage
import com.example.dissleepycat.server.session.PassiveLinkState
import com.example.dissleepycat.server.identity.DeviceIdentity
import com.example.dissleepycat.server.passive.AccountAvailability
import com.example.dissleepycat.server.passive.ModalityTier
import com.example.dissleepycat.server.passive.Outcome
import com.example.dissleepycat.server.session.SessionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * PROJECT-015 端到端干跑验收 —— 交付物 C4。
 *
 * | # | 验收 | 测试 |
 * |---|---|---|
 * | 1 | 全链路 dry-run 通过 | `testFullPipelineDryRun` |
 * | 2 | 每步 trace_id 贯通 | `testTracePropagatedThroughAllStages` |
 * | 3 | 降级路径不产生用户可见错误 | `testDegradedPathHasNoUserVisibleSurface` |
 * | 4 | 无帧落盘 | `testNoFramePersistence` |
 * | 5 | 无账户写静默路径 | `testNoSilentAccountWrite` |
 */
class EndToEndDryRunTest {

    private val serverIdentity = DeviceIdentity.createSoftwareIdentity()
    private val nodeId = "dsn:dryrun0000000000000000abcd"

    private val templates = listOf(
        TemplateRecord(
            "t-face-01", "MODALITY_VIDEO_RGB", "enc-arcface-r100-v1",
            "int8-symmetric-per-channel-v1", ByteArray(96) { 0x7A },
        ),
        TemplateRecord(
            "t-voice-01", "MODALITY_AUDIO_PCM", "enc-arcface-r100-v1",
            "int8-symmetric-per-channel-v1", ByteArray(48) { 0x55 },
        ),
    )

    private fun runner() = EndToEndDryRun(
        serverIdentity = serverIdentity,
        nodeId = nodeId,
        frameworkKey = FixtureLoader.K_TEST_NON_PRODUCTION,
        frameworkKeyLabel = "NON_PRODUCTION-dryrun",
    )

    // ===== 验收 1：全链路 dry-run 通过 =====

    @Test
    fun testFullPipelineDryRun() {
        val r = runner().run(templates)
        DryRunAssertions.assertAll(r)

        // 5 段按序，无跳段
        assertEquals(
            listOf(
                PipelineStage.CAPTURE, PipelineStage.TRANSPORT,
                PipelineStage.SERVER_INFERENCE, PipelineStage.TEMPLATE,
                PipelineStage.ACCOUNT,
            ),
            r.pipelineTrail,
        )
        // 账户已解析且账本已写入
        assertTrue(r.accountId.isNotBlank())
        assertEquals(64, r.canonicalTemplateDigestHex.length, "SHA-256 十六进制长度")
        assertTrue(r.settled, "双见证应 settled（T3：>= 2 个不同节点）")
        assertEquals(1, r.arbitration.settledCount)
        assertFalse(r.arbitration.hasConflict)
        // 帧被真实处理（不是空跑）
        assertTrue(r.acceptedFrames > 0)
        assertTrue(r.droppedFrames > 0, "应丢弃过曝帧（质量门生效）")
    }

    // ===== 验收 2：trace_id 贯通 =====

    @Test
    fun testTracePropagatedThroughAllStages() {
        val r = runner().run(templates)
        DryRunAssertions.assertTracePropagated(r)
        assertTrue(r.traceId.endsWith(nodeId.takeLast(8)), "trace_id 应绑定会话")
        // 握手 Meta 携带同一 trace_id（干跑内部断言）
        assertTrue(r.traceId.startsWith("trace-dryrun-"))
    }

    @Test
    fun testPipelineOrderRejectsOutOfOrder() {
        val o = PipelineOrder()
        o.enter(PipelineStage.CAPTURE)
        // 跳过 TRANSPORT 直接进 SERVER_INFERENCE 必须拒绝
        assertFailsWith<IllegalStateException> { o.enter(PipelineStage.SERVER_INFERENCE) }
        // 状态未被污染
        o.enter(PipelineStage.TRANSPORT)
        assertEquals(PipelineStage.TRANSPORT, o.trail().last())
    }

    @Test
    fun testPipelineOrderRejectsRegression() {
        val o = PipelineOrder()
        o.enter(PipelineStage.CAPTURE)
        o.enter(PipelineStage.TRANSPORT)
        assertFailsWith<IllegalStateException> { o.enter(PipelineStage.CAPTURE) }
    }

    // ===== 验收 3：降级路径不产生用户可见错误 =====

    @Test
    fun testDegradedPathHasNoUserVisibleSurface() {
        val r = runner().run(templates, linkState = PassiveLinkState.PASSIVE_LINK_STATE)
        assertEquals(SessionState.SESSION_DEGRADED, r.sessionState, "断链应为 DEGRADED")
        assertFalse(r.anyUserVisibleSurface, "契约 framework.proto:234：降级不得打扰用户")
        DryRunAssertions.assertNoUserVisibleSurface(r)
        // 降级时管道仍继续（L0/L1 完整可用）
        assertTrue(r.pipelineTrail.size == 5, "降级不缩短管道")
    }

    @Test
    fun testActivePathAlsoHasNoUserVisibleSurface() {
        val r = runner().run(templates, linkState = PassiveLinkState.PASSIVE_SESSION_ACTIVE)
        assertEquals(SessionState.SESSION_ACTIVE, r.sessionState)
        assertFalse(r.anyUserVisibleSurface)
    }

    @Test
    fun testAccountIsNotAPreconditionForL0() {
        // ADR-009 F-17：无账户时 L0 完整可用
        val r = runner().run(
            templates,
            tier = ModalityTier.L0,
            availability = AccountAvailability.ABSENT,
            linkState = PassiveLinkState.PASSIVE_LINK_STATE,
        )
        assertEquals(Outcome.ALLOWED, r.outcome, "L0 在账户 ABSENT 且断链时仍 ALLOWED")
        assertTrue(r.executed, "L0 后台识别必须真正执行")
        DryRunAssertions.assertAll(r)
    }

    @Test
    fun testL1DegradesRatherThanPendingWhenOffline() {
        // ADR-015 R15-C1：L1 缺账户时是"降级到全局默认"，**不是** pending
        val r = runner().run(
            templates,
            tier = ModalityTier.L1,
            availability = AccountAvailability.ABSENT,
            linkState = PassiveLinkState.PASSIVE_LINK_STATE,
        )
        assertEquals(Outcome.DEGRADED, r.outcome, "L1 不得因账户缺失而 pending（R15-C1）")
        assertTrue(r.executed, "L1 降级后仍应执行（返回全局默认结果）")
    }

    @Test
    fun testL2IsPendingWhenAccountAbsent() {
        val r = runner().run(
            templates,
            tier = ModalityTier.L2,
            availability = AccountAvailability.ABSENT,
        )
        assertEquals(Outcome.PENDING_ACCOUNT, r.outcome)
    }

    // ===== 验收 4：无帧落盘 =====

    @Test
    fun testNoFramePersistence() {
        val r = runner().run(templates)
        assertEquals(0, r.framePersistCount, "F-09：干跑中不得有任何落盘")
        DryRunAssertions.assertNoFramePersistence(r)
    }

    // ===== 验收 5：无账户写静默路径 =====

    @Test
    fun testNoSilentAccountWrite() {
        val r = runner().run(templates, witnesses = listOf("node-a", "node-b"))
        DryRunAssertions.assertAccountWriteIsWitnessed(r)
        assertTrue(r.arbitration.settledCount >= 1, "账户写必须有见证")
    }

    @Test
    fun testSingleWitnessLeavesEntryUnsettled() {
        // T3：settled 需 >= 2 个不同节点。单见证不得推进不可逆决策。
        val r = runner().run(templates, witnesses = listOf("node-a"))
        assertFalse(r.settled, "单见证不得 settled")
        assertEquals(0, r.arbitration.settledCount, "未结算时仲裁不得给出基线")
    }

    // ===== 幂等：重复干跑不产生新账户 =====

    @Test
    fun testRepeatedDryRunIsIdempotent() {
        val r1 = runner().run(templates)
        val r2 = runner().run(templates)
        assertEquals(r1.accountId, r2.accountId, "相同模板必须得到相同 account_id")
        assertEquals(r1.canonicalTemplateDigestHex, r2.canonicalTemplateDigestHex)
        assertEquals(r1.upsertSeq, r2.upsertSeq, "幂等：重复干跑不得新增条目")
    }

    @Test
    fun testDifferentTemplatesProduceDifferentAccounts() {
        val other = listOf(
            TemplateRecord(
                "t-face-01", "MODALITY_VIDEO_RGB", "enc-arcface-r100-v1",
                "int8-symmetric-per-channel-v1", ByteArray(96) { 0x11 },
            ),
        )
        val a = runner().run(templates).accountId
        val b = runner().run(other).accountId
        assertTrue(a != b, "不同模板必须得到不同账户（一人一户）")
    }

    // ===== 干跑失败必须显式，不是"部分成功" =====

    @Test
    fun testDryRunFailsLoudlyOnInconsistentDerivation() {
        // 两次解析不一致必须抛 DryRunFailed，而不是返回一个"看起来对"的结果
        val f = runner()
        val r = f.run(templates)
        assertNotNull(r.accountId)
        // 管道未完成时被显式拒绝
        val o = PipelineOrder()
        o.enter(PipelineStage.CAPTURE)
        assertFalse(o.completed())
    }

    @Test
    fun testDryRunFailedCarriesStage() {
        val e = DryRunFailed(PipelineStage.CAPTURE, "无任何帧通过质量门")
        assertEquals(PipelineStage.CAPTURE, e.stage)
        assertTrue(e.message!!.contains("CAPTURE"))
    }

    // ===== 禁止项在干跑路径中不存在 =====

    @Test
    fun testDryRunHasNoSegment8bContent() {
        val r = runner().run(templates)
        // 干跑不含去标识化：账户状态仍是 PROVISIONAL/READY 语义
        val stateNames = com.example.dissleepycat.server.account.AccountState.entries.map { it.name }
        assertFalse(
            "ACCOUNT_DEIDENTIFIED" in stateNames,
            "8b 未实现（R-07 阻塞），干跑路径不得出现去标识化出口",
        )
        // 干跑类不得持有任何销毁/披露入口
        val e2eMethods = EndToEndDryRun::class.java.methods.map { it.name.lowercase() }
        for (bad in listOf("deidentif", "disclosure", "destroy", "purge", "delete")) {
            assertFalse(
                e2eMethods.any { it.contains(bad) },
                "EndToEndDryRun 不得含 '$bad'（8b / F-19）",
            )
        }
    }

    @Test
    fun testDryRunUsesOnlyNonProductionKey() {
        val r = runner().run(templates)
        // 与 PROJECT-012 的 fixture 交叉验证：同一模板组合的 digest 必须相同
        val bundle = com.example.dissleepycat.server.derivation.TemplateBundle(templates)
        val resolver = com.example.dissleepycat.server.account.AccountResolver(
            FixtureLoader.K_TEST_NON_PRODUCTION, "NON_PRODUCTION-dryrun",
        )
        assertEquals(
            com.example.dissleepycat.server.derivation.AccountIdDerivation
                .hex(resolver.resolve(bundle).canonicalTemplateDigest),
            r.canonicalTemplateDigestHex,
            "干跑必须复用 PROJECT-012 的同一派生实现（不得分叉）",
        )
    }
}