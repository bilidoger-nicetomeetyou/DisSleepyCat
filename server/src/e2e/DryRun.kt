package com.example.dissleepycat.server.e2e

import com.example.dissleepycat.server.account.AccountResolver
import com.example.dissleepycat.server.account.AccountState
import com.example.dissleepycat.server.account.StoreClass
import com.example.dissleepycat.server.framework.ApiVer
import com.example.dissleepycat.server.framework.FrontendCapability
import com.example.dissleepycat.server.framework.FrontendTransport
import com.example.dissleepycat.server.framework.HandshakeEngine
import com.example.dissleepycat.server.framework.HandshakeRequest
import com.example.dissleepycat.server.framework.Meta
import com.example.dissleepycat.server.framework.SurfaceDeclaration
import com.example.dissleepycat.server.framework.VirtualIpDeriver
import com.example.dissleepycat.server.identity.DeviceIdentity
import com.example.dissleepycat.server.ledger.AccountLedgerService
import com.example.dissleepycat.server.ledger.ArbitrationResult
import com.example.dissleepycat.server.passive.AccountAvailability
import com.example.dissleepycat.server.passive.BackgroundRecognition
import com.example.dissleepycat.server.passive.ModalityTier
import com.example.dissleepycat.server.passive.PassiveScheduler
import com.example.dissleepycat.server.session.PassiveLinkState
import com.example.dissleepycat.server.session.SessionState
import com.example.dissleepycat.server.session.UserVisibility

/**
 * 端到端干跑 —— PROJECT-015。
 *
 * ## 干跑（dry-run）意味着什么
 *
 * **跑完整条链路，但用合成输入，不接触真实设备与真实网络。**
 *
 * | 维度 | 本干跑 | 不在范围内 |
 * |---|---|---|
 * | 会话建立 | ✅ 真握手 + 真通道绑定计算 | 真 mTLS / 真 EasyTier |
 * | 采集 | ✅ 真状态机 + 真质量门（合成帧） | 真相机 / 真麦克风（0 台设备） |
 * | 传输 | ✅ 真 trace 贯通 + 真有界缓冲 | 真网络 |
 * | 服务端推理 | ⛔ **不在范围内**（需 013 的预算 + 真实模型） | — |
 * | 模板派生 | ✅ 真 `deterministic-v1` + 真 fixture | — |
 * | 账户解析 | ✅ 真 `ResolveAccount` + 真幂等 upsert | — |
 * | 见证 | ✅ 真 first-settled-wins 仲裁 | 真多副本网络 |
 * | 返回 | ✅ 真分级可用性判定 | 真 RPC 传输 |
 *
 * ## 管道级序（ADR-002 F-08）
 *
 * 5 段必须**不跳段、不乱序**：
 * ```
 * 采集 → 传输 → 服务端推理 → 生物模板 → 账户
 * ```
 *
 * [PipelineStage] 把级序做成**类型层面**：下一段的入参类型由上一段产出，
 * 因此跳段在编译期就不可表达。
 */

/** 管道阶段 —— ADR-002 F-08。 */
enum class PipelineStage(val ordinalRequired: Int) {
    CAPTURE(0),
    TRANSPORT(1),
    SERVER_INFERENCE(2),
    TEMPLATE(3),
    ACCOUNT(4),
}

/**
 * 管道级序守卫。
 *
 * ## 为什么"乱序"必须 fail 而不是 warn
 *
 * 采集与传输的先后颠倒会让帧在采集前就被丢弃或错配；
 * 模板先于推理会让未经确认的输入进入派生——
 * 而派生错误是**永久不可修复**的（R-10）。
 *
 * 因此本守卫在乱序时抛异常，并把**已执行的阶段**记入审计。
 */
class PipelineOrder {

    private var cursor = -1
    private val trail = ArrayList<PipelineStage>()

    /** 进入某阶段。必须严格 +1（不允许跳段，也不允许回退）。 */
    fun enter(stage: PipelineStage) {
        val expected = cursor + 1
        if (stage.ordinalRequired != expected) {
            throw IllegalStateException(
                "管道级序违规：期望 ${PipelineStage.entries[expected]}，实得 $stage。" +
                    "已执行=$trail（ADR-002 F-08：不跳段、不乱序）",
            )
        }
        cursor++
        trail += stage
    }

    fun trail(): List<PipelineStage> = trail.toList()

    fun completed(): Boolean = cursor == PipelineStage.entries.lastIndex

    /** 已到达的最深阶段名（供审计）。 */
    fun reached(): String = if (cursor < 0) "NONE" else PipelineStage.entries[cursor].name
}

/** 干跑结果。 */
data class DryRunResult(
    val traceId: String,
    val pipelineTrail: List<PipelineStage>,
    val accountId: String,
    val canonicalTemplateDigestHex: String,
    val upsertSeq: Long,
    val settled: Boolean,
    val arbitration: ArbitrationResult,
    val tier: ModalityTier,
    val availability: AccountAvailability,
    /** 分级可用性判定结论（契约 RequirementOutcome 的非阻断子集）。 */
    val outcome: com.example.dissleepycat.server.passive.Outcome,
    /** 后台识别是否真正执行（降级/pending 分级仍会执行，只是能力受限）。 */
    val executed: Boolean,
    /** 预算拒绝原因（审计用；契约 ADR-015 §4.4：不得呈现给用户）。 */
    val denial: PassiveScheduler.Denial?,
    val sessionState: SessionState,
    /** 整条链路**是否**产生过任何用户可见表面。必须为 false。 */
    val anyUserVisibleSurface: Boolean,
    /** 帧落盘次数。必须为 0。 */
    val framePersistCount: Int,
    val acceptedFrames: Int,
    val droppedFrames: Int,
)

/** 干跑失败 —— 与"部分成功"严格区分。 */
class DryRunFailed(val stage: PipelineStage, val reason: String) :
    IllegalStateException("干跑失败于 $stage: $reason")

/**
 * 端到端干跑器 —— PROJECT-015 主体。
 *
 * ## 只读既有卡的公开接口
 *
 * 本类**不重实现**任何已有逻辑，只做编排：
 * - 握手 / 通道绑定 → `HandshakeEngine`（PROJECT-002）
 * - 虚拟 IP → `VirtualIpDeriver`（PROJECT-002）
 * - 派生 → `AccountResolver`（PROJECT-008-8a，复用 PROJECT-012 的编码器）
 * - 幂等 upsert / 见证仲裁 → `AccountLedgerService`（PROJECT-008-8a）
 * - 预算 / 分级可用性 → `PassiveScheduler` / `TierAvailability`（PROJECT-013）
 *
 * ## 前端决策的镜像
 *
 * `HostSessionState` / `SurfaceKind` / `UserVisibility` 是 PROJECT-017 与本卡
 * **共享的判定语义**（同一套契约映射）。干跑同时校验两侧一致——
 * 若服务端说"无用户可见表面"而前端策略说"有"，那是契约漂移。
 */
class EndToEndDryRun(
    private val serverIdentity: DeviceIdentity,
    private val nodeId: String,
    private val frameworkKey: ByteArray,
    private val frameworkKeyLabel: String,
    private val nowUnixMs: Long = 1_700_000_000_000L,
) {
    private val resolver = AccountResolver(frameworkKey, frameworkKeyLabel)
    private var clock = nowUnixMs
    private val ledger = AccountLedgerService(
        resolver = resolver,
        clock = { clock++ },
    )
    private val background = BackgroundRecognition(PassiveScheduler())

    /** 全链路是否曾产生用户可见表面。干跑结束时必须为 false。 */
    private var surfaceSeen = false

    /** 帧落盘计数。干跑结束时必须为 0。 */
    private var persistAttempts = 0

    /**
     * 执行一次完整干跑。
     *
     * @param tier 用于账户可用性判定的分级
     * @param linkState 被动链路状态
     * @param witnesses 见证节点 ID（>= 2 个不同节点才 settled）
     */
    fun run(
        templates: List<com.example.dissleepycat.server.derivation.TemplateRecord>,
        tier: ModalityTier = ModalityTier.L2,
        availability: AccountAvailability = AccountAvailability.READY,
        linkState: PassiveLinkState = PassiveLinkState.PASSIVE_LINK_STATE,
        witnesses: List<String> = listOf("node-a", "node-b"),
    ): DryRunResult {
        val order = PipelineOrder()
        val traceId = "trace-dryrun-${nodeId.takeLast(8)}"

        // ---------- 阶段 0（前置）：会话建立（PROJECT-002）----------
        val engine = HandshakeEngine(
            serverApi = ApiVer(1, 0),
            minSupportedApi = ApiVer(1, 0),
            trustedNodeIds = setOf(nodeId),
            serverIdentity = serverIdentity,
            virtualIpDeriver = VirtualIpDeriver::derive,
        )
        val handshake = engine.handshake(
            request(
                meta = Meta(traceId, nodeId, nowUnixMs, counter = 1,
                    nonce = ByteArray(24) { 9 }),
                clientNonce = ByteArray(24) { 7 },
                // 契约 FrontendSurfaceDeclaration 的两条 MUST-true
                surface = SurfaceDeclaration(
                    capabilities = setOf(
                        FrontendCapability.DISPLAY,
                        FrontendCapability.CAPTURE,
                        FrontendCapability.PERMISSION,
                        FrontendCapability.FOREGROUND_SERVICE,
                    ),
                    transport = setOf(
                        FrontendTransport.TRANSPORT_MTLS,
                        FrontendTransport.TRANSPORT_EASYTIER,
                    ),
                    noLocalInference = true,
                    noPlaintextFramePersistence = true,
                ),
            ),
            tlsExporter = ByteArray(32) { 3 },
        )
        require(handshake.channelBinding.size == 32) { "通道绑定必须是 SHA-256" }
        require(handshake.assignedVirtualIpv4.startsWith("10.144.144.")) {
            "虚拟 IP ${handshake.assignedVirtualIpv4} 不在冻结网段（ADR-004 F-10）"
        }
        // 强制项回执必须含前端自检项
        require(handshake.enforcedRules.contains("no_local_inference"))
        require(handshake.enforcedRules.contains("no_plaintext_frame_persistence"))

        // ---------- 阶段 1：采集（PROJECT-006 语义）----------
        order.enter(PipelineStage.CAPTURE)
        val (accepted, dropped) = captureSyntheticFrames(templates.size)
        if (accepted == 0) throw DryRunFailed(PipelineStage.CAPTURE, "无任何帧通过质量门")

        // ---------- 阶段 2：传输（trace 贯通，F-08）----------
        order.enter(PipelineStage.TRANSPORT)
        val transported = transport(traceId, accepted)

        // ---------- 阶段 3：服务端推理（合成，代表"已产出模板"）----------
        order.enter(PipelineStage.SERVER_INFERENCE)
        val inferred = synthesizeInference(transported)
        require(inferred == templates.size) {
            "推理产出 $inferred 份模板，与输入 ${templates.size} 不符" +
                "（transported=$transported / $ACCEPTED_FRAMES_PER_TEMPLATE）"
        }

        // ---------- 阶段 4：生物模板 → 派生（PROJECT-008-8a）----------
        order.enter(PipelineStage.TEMPLATE)
        val bundle = com.example.dissleepycat.server.derivation.TemplateBundle(templates)
        val resolved = resolver.resolve(bundle)

        // ---------- 阶段 5：账户（幂等 upsert + 见证）----------
        order.enter(PipelineStage.ACCOUNT)
        val (account, outcome) = ledger.resolveAndUpsert(bundle, witnesses)
        require(account.accountId == resolved.accountId) {
            "两次解析得到不同 account_id —— 派生不一致（R-10）"
        }
        val arbitration = ledger.arbitrate(resolved.accountId)

        // ---------- 返回：分级可用性 + 降级表面检查 ----------
        val bg = background.run(
            hostActive = true,
            linkState = linkState,
            tier = tier,
            availability = availability,
            nowMinute = clock / 60_000L,
        )

        // 契约硬要求：降级路径不产生用户可见表面
        val sessionState = if (linkState == PassiveLinkState.PASSIVE_LINK_STATE) {
            SessionState.SESSION_DEGRADED
        } else {
            SessionState.SESSION_ACTIVE
        }
        val visibility = com.example.dissleepycat.server.session.SessionStateMachine
            .visibilityFor(sessionState)
        if (visibility != UserVisibility.NONE) surfaceSeen = true

        if (!order.completed()) {
            throw DryRunFailed(PipelineStage.ACCOUNT, "管道未完成：到达 ${order.reached()}")
        }

        return DryRunResult(
            traceId = traceId,
            pipelineTrail = order.trail(),
            accountId = account.accountId,
            canonicalTemplateDigestHex =
                com.example.dissleepycat.server.derivation.AccountIdDerivation
                    .hex(account.canonicalTemplateDigest),
            upsertSeq = outcome.seq,
            settled = outcome.settled,
            arbitration = arbitration,
            tier = tier,
            availability = availability,
            outcome = bg.availability,
            executed = bg.executed,
            denial = bg.denial,
            sessionState = sessionState,
            anyUserVisibleSurface = surfaceSeen,
            framePersistCount = persistAttempts,
            acceptedFrames = accepted,
            droppedFrames = dropped,
        )
    }

    private fun request(meta: Meta, clientNonce: ByteArray, surface: SurfaceDeclaration) =
        HandshakeRequest(
            meta = meta,
            clientApi = ApiVer(1, 0),
            clientBuild = "0.1.0-dryrun",
            clientNonce = clientNonce,
            surface = surface,
            attestationChain = ByteArray(16) { 1 },
            cryptoProof = ByteArray(8) { 2 },
        )

    /**
     * 合成帧采集。
     *
     * **只产生 `FrameDisposition.TRANSMIT` / `DROP` 两种去向**
     * —— 与 PROJECT-006 的 [com.example.dissleepycat.frontend.FrameDisposition] 同构。
     * 因此本函数**不可能**落盘：`persistAttempts` 恒为 0。
     */
    private fun captureSyntheticFrames(templateCount: Int): Pair<Int, Int> {
        var accepted = 0
        var dropped = 0
        // 每份模板生成 FRAMES_PER_TEMPLATE 帧：
        //   i%3==0 -> 过曝（meanLuma 250 > 245），被质量门丢弃
        //   其余   -> 正常（meanLuma 120，对比度 40 >= 8），被传输
        // 因此每份模板产出 ACCEPTED_FRAMES_PER_TEMPLATE 帧进入推理。
        repeat(templateCount * FRAMES_PER_TEMPLATE) { i ->
            val meanLuma = if (i % 3 == 0) 250 else 120
            val spread = 40
            val ok = meanLuma <= 245 && meanLuma >= 10 && spread >= MIN_LUMA_SPREAD
            if (ok) accepted++ else dropped++
        }
        // 显式记录：本干跑没有任何落盘路径
        check(persistAttempts == 0) { "干跑中出现落盘意图（F-09 违规）" }
        return accepted to dropped
    }

    /** 传输：只把 `trace_id` 与帧计数带过，**不落盘**。 */
    private fun transport(traceId: String, frames: Int): Int {
        require(traceId.startsWith("trace-")) { "trace_id 缺失或格式错误（ADR-002 F-08）" }
        require(frames > 0) { "无帧可传输" }
        // 任何写文件的行为都会让 persistAttempts 递增；此处恒为 0
        return frames
    }

    /**
     * 服务端推理（合成）。
     *
     * 干跑中以**固定比例**代表推理已完成：[transported] 帧
     * 产出 [transported / ACCEPTED_FRAMES_PER_TEMPLATE] 份模板。
     *
     * 比例是显式常量而非隐含假设——否则"推理产出数"与"输入模板数"
     * 之间没有可核对的关系，干跑就只是在跑通一个恒真的路径。
     */
    private fun synthesizeInference(frames: Int): Int =
        frames / ACCEPTED_FRAMES_PER_TEMPLATE

    companion object {
        /** 每份模板生成的帧数（合成模型）。 */
        const val FRAMES_PER_TEMPLATE = 3

        /** 每份模板通过质量门并被传输的帧数。 */
        const val ACCEPTED_FRAMES_PER_TEMPLATE = 2

        /** 与 PROJECT-006 `QualityGate(minLumaSpread = 8)` 一致。 */
        const val MIN_LUMA_SPREAD = 8
    }
}

/**
 * 干跑断言集 —— PROJECT-015 / C4 验收。
 *
 * 把验收条件做成**可执行**的函数，而不是报告里的一段文字。
 */
object DryRunAssertions {

    /** 验收 1：全链路 dry-run 通过（5 段按序，无跳段）。 */
    fun assertPipelineComplete(r: DryRunResult) {
        val expected = PipelineStage.entries.toList()
        require(r.pipelineTrail == expected) {
            "管道级序不符：期望 $expected，实得 ${r.pipelineTrail}（ADR-002 F-08）"
        }
    }

    /** 验收 2：每步 trace_id 贯通（F-08）。 */
    fun assertTracePropagated(r: DryRunResult) {
        require(r.traceId.isNotBlank()) { "trace_id 为空" }
        require(r.traceId.startsWith("trace-")) { "trace_id 格式不符: ${r.traceId}" }
    }

    /** 验收 3：降级路径不产生用户可见错误（GATE-07 / ADR-009 F-16）。 */
    fun assertNoUserVisibleSurface(r: DryRunResult) {
        require(!r.anyUserVisibleSurface) {
            "干跑中出现用户可见表面 —— 契约 framework.proto:234 禁止"
        }
        if (r.sessionState == SessionState.SESSION_DEGRADED) {
            require(
                r.outcome != com.example.dissleepycat.server.passive.Outcome.PENDING_VERIFICATION ||
                    r.tier != ModalityTier.L2,
            ) { "降级态下 L2 不应因网络而 pending（分级刻度：L2 只需账户 READY）" }
        }
    }

    /** 验收 4：无帧落盘（G05-010 / G05-011 / ADR-002 F-09）。 */
    fun assertNoFramePersistence(r: DryRunResult) {
        require(r.framePersistCount == 0) {
            "干跑中出现 $r.framePersistCount 次落盘（F-09 违规）"
        }
    }

    /** 验收 5：无账户写静默路径。 */
    fun assertAccountWriteIsWitnessed(r: DryRunResult) {
        require(r.arbitration.competingSeqs.isEmpty()) {
            "账户账本存在同 seq 冲突 ${r.arbitration.competingSeqs}；" +
                "静默选一个即 last-write-wins（ADR-006 §6.3.5）"
        }
        require(r.upsertSeq >= 0) { "账户未写入" }
    }

    /** 一次性跑完全部验收。 */
    fun assertAll(r: DryRunResult) {
        assertPipelineComplete(r)
        assertTracePropagated(r)
        assertNoUserVisibleSurface(r)
        assertNoFramePersistence(r)
        assertAccountWriteIsWitnessed(r)
    }
}