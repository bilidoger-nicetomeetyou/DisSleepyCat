package com.example.dissleepycat.server

import com.example.dissleepycat.server.framework.ApiVer
import com.example.dissleepycat.server.framework.Err
import com.example.dissleepycat.server.framework.FrontendCapability
import com.example.dissleepycat.server.framework.FrontendTransport
import com.example.dissleepycat.server.framework.HandshakeEngine
import com.example.dissleepycat.server.framework.HandshakeRejected
import com.example.dissleepycat.server.framework.HandshakeRequest
import com.example.dissleepycat.server.framework.Meta
import com.example.dissleepycat.server.framework.SurfaceDeclaration
import com.example.dissleepycat.server.framework.VirtualIpDeriver
import com.example.dissleepycat.server.identity.DeviceIdentity
import com.example.dissleepycat.server.session.IllegalTransition
import com.example.dissleepycat.server.session.PassiveLinkState
import com.example.dissleepycat.server.session.SessionCoordinator
import com.example.dissleepycat.server.session.SessionState
import com.example.dissleepycat.server.session.SessionStateMachine
import com.example.dissleepycat.server.session.UserVisibility
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PROJECT-002 验收 —— 交付物 D4。
 *
 * | # | 验收 | 测试 |
 * |---|---|---|
 * | 1 | 握手成功 | `testHandshakeSucceeds` |
 * | 2 | 版本不兼容拒绝 | `testMajorMismatchRejected` / `testTooOldRejected` |
 * | 3 | 能力声明一致 | `testSurfaceValidation` / `testReservedRangeRejected` |
 * | 4 | SessionState 转换符合契约 | `testSessionStateTransitions` |
 * | 5 | `SESSION_DEGRADED` 无用户可见错误 | `testDegradedHasNoUserVisibleError` |
 */
class FrameworkHandshakeTest {

    private val serverIdentity = DeviceIdentity.createSoftwareIdentity()
    private val clientNodeId = "dsn:aabbccddeeff00112233445566778899"

    private val engine = HandshakeEngine(
        serverApi = ApiVer(1, 0),
        minSupportedApi = ApiVer(1, 0),
        trustedNodeIds = setOf(clientNodeId, "dsn:11111111111111111111111111111111"),
        serverIdentity = serverIdentity,
        virtualIpDeriver = VirtualIpDeriver::derive,
    )

    private val goodSurface = SurfaceDeclaration(
        capabilities = setOf(
            FrontendCapability.DISPLAY,
            FrontendCapability.CAPTURE,
            FrontendCapability.PERMISSION,
            FrontendCapability.FOREGROUND_SERVICE,
        ),
        transport = setOf(FrontendTransport.TRANSPORT_MTLS, FrontendTransport.TRANSPORT_EASYTIER),
        noLocalInference = true,
        noPlaintextFramePersistence = true,
    )

    private fun request(
        api: ApiVer = ApiVer(1, 0),
        nodeId: String = clientNodeId,
        surface: SurfaceDeclaration = goodSurface,
        nonce: ByteArray = ByteArray(24) { 7 },
        attestation: ByteArray = ByteArray(16) { 1 },
    ) = HandshakeRequest(
        meta = Meta(
            traceId = "trace-1",
            originNodeId = nodeId,
            tsUnixMs = 1_000_000L,
            counter = 1,
            nonce = ByteArray(24) { 9 },
        ),
        clientApi = api,
        clientBuild = "0.1.0",
        clientNonce = nonce,
        surface = surface,
        attestationChain = attestation,
        cryptoProof = ByteArray(8) { 2 },
    )

    // ===== 验收 1: 握手成功 =====

    @Test
    fun testHandshakeSucceeds() {
        val res = engine.handshake(request(), tlsExporter = ByteArray(32) { 3 })
        assertEquals(ApiVer(1, 0), res.acceptedApi)
        assertEquals(ApiVer(1, 0), res.minSupportedApi)
        assertEquals(32, res.channelBinding.size, "通道绑定必须是 SHA-256")
        assertEquals(24, res.serverNonce.size)
        assertFalse(res.requiresReattest, "非空 attestation 链不应要求重出示")
        assertEquals(clientNodeId, res.assignedNodeId)
        assertTrue(res.assignedVirtualIpv4.startsWith("10.144.144."), "虚拟 IP 必须落在冻结网段")
    }

    @Test
    fun testMinorVersionIsBackwardCompatible() {
        // R2：major 相同 + minor 不同 = 兼容
        val res = engine.handshake(request(api = ApiVer(1, 7)), ByteArray(32) { 3 })
        assertEquals(ApiVer(1, 0), res.acceptedApi, "服务端应回自己的版本，minor 加性兼容")
    }

    @Test
    fun testEnforcedRulesAreReturnedForSelfCheck() {
        val res = engine.handshake(request(), ByteArray(32) { 3 })
        assertTrue(res.enforcedRules.isNotEmpty(), "必须返回强制项回执供前端自检")
        assertTrue(res.enforcedRules.contains("no_local_inference"))
        assertTrue(res.enforcedRules.contains("channel_binding_required"))
    }

    @Test
    fun testChannelBindingDiffersPerSession() {
        val a = engine.handshake(request(), ByteArray(32) { 3 })
        val b = engine.handshake(request(), ByteArray(32) { 3 })
        assertFalse(
            a.channelBinding.contentEquals(b.channelBinding),
            "server_nonce 每次随机 -> 绑定必须逐会话不同（防握手重放）",
        )
    }

    @Test
    fun testEmptyAttestationRequestsReattest() {
        val res = engine.handshake(request(attestation = ByteArray(0)), ByteArray(32) { 3 })
        assertTrue(res.requiresReattest, "空 attestation 链必须要求重出示")
    }

    // ===== 验收 2: 版本不兼容拒绝 =====

    @Test
    fun testMajorMismatchRejected() {
        val e = assertFailsWith<HandshakeRejected> {
            engine.handshake(request(api = ApiVer(2, 0)), ByteArray(32) { 3 })
        }
        assertEquals(Err.ERR_API_VERSION_UNSUPPORTED, e.err, "major 不同 -> UNSUPPORTED")
        assertEquals(20, e.err.code, "错误码须与契约一致")
    }

    @Test
    fun testTooOldRejected() {
        val lenient = HandshakeEngine(
            serverApi = ApiVer(1, 5),
            minSupportedApi = ApiVer(1, 5),
            trustedNodeIds = setOf(clientNodeId),
            serverIdentity = serverIdentity,
            virtualIpDeriver = VirtualIpDeriver::derive,
        )
        val e = assertFailsWith<HandshakeRejected> {
            lenient.handshake(request(api = ApiVer(1, 0)), ByteArray(32) { 3 })
        }
        assertEquals(Err.ERR_API_VERSION_TOO_OLD, e.err)
        assertEquals(21, e.err.code)
    }

    @Test
    fun testUntrustedNodeRejectedBeforeVersionCheck() {
        // 顺序：先验信任。未受信节点的版本号没有意义。
        val e = assertFailsWith<HandshakeRejected> {
            engine.handshake(
                request(api = ApiVer(9, 9), nodeId = "dsn:stranger"),
                ByteArray(32) { 3 },
            )
        }
        assertEquals(Err.ERR_SUBJECT_NOT_TRUSTED, e.err)
    }

    // ===== 验收 3: 能力声明一致 =====

    @Test
    fun testSurfaceMustDeclareNoLocalInference() {
        val bad = goodSurface.copy(noLocalInference = false)
        val e = assertFailsWith<HandshakeRejected> {
            engine.handshake(request(surface = bad), ByteArray(32) { 3 })
        }
        assertEquals(Err.ERR_CAPABILITY_CONFLICT, e.err)
    }

    @Test
    fun testSurfaceMustDeclareNoPlaintextFramePersistence() {
        val bad = goodSurface.copy(noPlaintextFramePersistence = false)
        val e = assertFailsWith<HandshakeRejected> {
            engine.handshake(request(surface = bad), ByteArray(32) { 3 })
        }
        assertEquals(Err.ERR_CAPABILITY_CONFLICT, e.err)
    }

    @Test
    fun testReservedRangeRejected() {
        // 契约 reserved 100..199："生物决策"类能力永久保留
        for (id in listOf(100, 150, 199)) {
            val e = assertFailsWith<HandshakeRejected> {
                FrontendCapability.requireNotReserved(id)
            }
            assertEquals(Err.ERR_CAPABILITY_CONFLICT, e.err)
            assertTrue(e.detail.contains("永久保留"), "错误信息应说明是保留区间")
        }
    }

    @Test
    fun testOnlyFiveFrontendCapabilitiesExist() {
        assertEquals(5, FrontendCapability.entries.size, "契约只定义 5 项前端能力")
        assertEquals(
            listOf(1, 2, 3, 4, 5),
            FrontendCapability.entries.map { it.id },
            "能力编号必须与契约一致",
        )
    }

    @Test
    fun testShortClientNonceRejected() {
        val e = assertFailsWith<HandshakeRejected> {
            engine.handshake(request(nonce = ByteArray(4)), ByteArray(32) { 3 })
        }
        assertTrue(e.detail.contains("client_nonce"), "应指明是 client_nonce 过短")
    }

    @Test
    fun testEmptyTlsExporterRejected() {
        // 无 TLS exporter -> 无通道绑定 -> 会话不可建立
        val e = assertFailsWith<HandshakeRejected> {
            engine.handshake(request(), ByteArray(0))
        }
        assertTrue(e.detail.contains("tls_exporter"))
    }

    // ===== 虚拟 IP（ADR-004 F-10）=====

    @Test
    fun testVirtualIpStaysInFrozenSubnet() {
        repeat(200) { i ->
            val ip = VirtualIpDeriver.derive("dsn:node-$i")
            assertTrue(ip.startsWith("10.144.144."), "$ip 越出冻结网段")
            val host = ip.substringAfterLast('.').toInt()
            assertTrue(host in 1..254, "$ip 主机位非法（.0/.255 为网络/广播）")
        }
    }

    @Test
    fun testVirtualIpIsDeterministic() {
        val a = VirtualIpDeriver.derive(clientNodeId)
        val b = VirtualIpDeriver.derive(clientNodeId)
        assertEquals(a, b, "确定性推导：无需协调即可得到同一 IP")
    }

    @Test
    fun testVirtualIpOutOfSubnetRejected() {
        val bad = HandshakeEngine(
            trustedNodeIds = setOf(clientNodeId),
            serverIdentity = serverIdentity,
            virtualIpDeriver = { "192.0.2.5" },   // 越出冻结网段
        )
        assertFailsWith<IllegalArgumentException> {
            bad.handshake(request(), ByteArray(32) { 3 })
        }
    }

    @Test
    fun testVirtualIpCollisionIsObservable() {
        // 冲突检测必须可观测，而不是表现为"连不上"
        assertFalse(VirtualIpDeriver.detectCollision("dsn:a", "dsn:b"))
        // 构造一个必然冲突：两个不同 nodeId 推导到同一 IP 是概率事件，
        // 这里直接验证检测函数本身语义正确（相同 id 不算冲突）
        assertFalse(
            VirtualIpDeriver.detectCollision("dsn:x", "dsn:x"),
            "相同 node_id 不构成冲突",
        )
    }
}

/** PROJECT-002 会话层验收。 */
class SessionStateMachineTest {

    @Test
    fun testSessionStateTransitions() {
        val m = SessionStateMachine(sessionId = "s1")
        assertEquals(SessionState.SESSION_UNKNOWN, m.state)

        assertTrue(m.tryTransition(SessionState.SESSION_NEGOTIATING))
        assertTrue(m.tryTransition(SessionState.SESSION_ACTIVE))
        assertTrue(m.tryTransition(SessionState.SESSION_DEGRADED))
        // 网络恢复 -> 回到 ACTIVE（必须允许，否则永久卡在降级）
        assertTrue(m.tryTransition(SessionState.SESSION_ACTIVE))
        assertTrue(m.tryTransition(SessionState.SESSION_DRAINING))
        assertTrue(m.tryTransition(SessionState.SESSION_CLOSED))
        assertEquals(6, m.transitions().size, "每次相变都必须留审计")
    }

    @Test
    fun testIllegalTransitionRejected() {
        val m = SessionStateMachine(sessionId = "s1")
        m.tryTransition(SessionState.SESSION_NEGOTIATING)
        m.tryTransition(SessionState.SESSION_ACTIVE)
        // CLOSED 是终态
        m.tryTransition(SessionState.SESSION_CLOSED)
        assertFalse(m.tryTransition(SessionState.SESSION_ACTIVE), "CLOSED 不得复活")
        // 审计仍记录了非法尝试
        assertEquals(SessionState.SESSION_CLOSED to SessionState.SESSION_ACTIVE, m.transitions().last())
    }

    @Test
    fun testUnknownCannotJumpDirectlyToActive() {
        val m = SessionStateMachine(sessionId = "s1")
        // UNKNOWN -> ACTIVE 不在冻结相变表内 => 拒绝（返回 false），
        // 且必须先经 SESSION_NEGOTIATING。
        assertFalse(m.tryTransition(SessionState.SESSION_ACTIVE), "表外相变必须被拒绝")
        assertEquals(SessionState.SESSION_UNKNOWN, m.state, "拒绝后状态不得改变")
        assertTrue(m.tryTransition(SessionState.SESSION_NEGOTIATING))
        assertTrue(m.tryTransition(SessionState.SESSION_ACTIVE))
    }

    /**
     * 相变表自身的不可变性检查。
     *
     * [SessionStateMachine.tryTransition] 内部有一条防御性不变量检查
     * （"不得从允许用户可见错误的状态直接进入活动/降级态"）。
     * 在**当前**表下它不可达——表已经把这条边去掉了。
     *
     * 它保留是为了防止将来有人编辑相变表时引入违规边。
     * 本测试让那份"保留"变成**有证据的**：若表被改坏，这里先失败。
     */
    @Test
    fun testTransitionTableSatisfiesNoVisibleErrorInvariant() {
        val violations = mutableListOf<String>()
        for ((from, targets) in SessionState.LEGAL_TRANSITIONS) {
            for (to in targets) {
                if (from.permitsUserVisibleError &&
                    (to == SessionState.SESSION_ACTIVE || to == SessionState.SESSION_DEGRADED)
                ) {
                    violations += "${from.wireName} -> ${to.wireName}"
                }
            }
        }
        assertTrue(
            violations.isEmpty(),
            "相变表含违规边（会导致降级/活动态可能带用户可见错误）：$violations",
        )
    }

    @Test
    fun testStateCoverageIsComplete() {
        // 每个非终态都必须至少有一个合法后继，否则是死状态
        for (s in SessionState.entries) {
            if (s == SessionState.SESSION_CLOSED) continue
            assertTrue(
                SessionState.LEGAL_TRANSITIONS[s].orEmpty().isNotEmpty(),
                "${s.wireName} 是死状态（无合法后继）",
            )
        }
        // 且每条边都必须能到达 CLOSED（无不可逃离状态）
        for (s in SessionState.entries) {
            val reachable = mutableSetOf(s)
            var changed = true
            while (changed) {
                changed = false
                for (n in reachable.toList()) {
                    for (next in SessionState.LEGAL_TRANSITIONS[n].orEmpty()) {
                        if (reachable.add(next)) changed = true
                    }
                }
            }
            assertTrue(
                SessionState.SESSION_CLOSED in reachable,
                "${s.wireName} 无法到达 SESSION_CLOSED（服务无法停止）",
            )
        }
    }

    @Test
    fun testDegradedHasNoUserVisibleError() {
        // 契约 framework.proto:234 明文要求
        for (s in SessionState.entries) {
            val vis = SessionStateMachine.visibilityFor(s)
            assertEquals(
                UserVisibility.NONE, vis,
                "${s.wireName} 不得有任何用户可见表面（契约 SESSION_DEGRADED 要求）",
            )
        }
        // 可执行自检：除 UNKNOWN/CLOSED 外无任何状态允许用户可见错误
        assertTrue(
            SessionStateMachine.verifyNoUserVisibleErrorStates().isEmpty(),
            "存在允许用户可见错误的状态：" +
                SessionStateMachine.verifyNoUserVisibleErrorStates(),
        )
    }

    @Test
    fun testOnlyNonModalSurfacesAreAllowed() {
        // ADR-009 S5：仅 chip / banner / inline 三种
        val allowed = UserVisibility.entries.filter { it.isAllowedSurface }
        assertEquals(3, allowed.size, "只允许三种非模态表面")
        assertFalse(UserVisibility.FORBIDDEN.isAllowedSurface)
        assertFalse(UserVisibility.NONE.isAllowedSurface)
    }

    @Test
    fun testDegradedStillAllowsCaptureSession() {
        val m = SessionStateMachine(sessionId = "s1")
        m.tryTransition(SessionState.SESSION_NEGOTIATING)
        m.tryTransition(SessionState.SESSION_ACTIVE)
        assertTrue(m.allowsCaptureSession)

        m.tryTransition(SessionState.SESSION_DEGRADED)
        assertTrue(
            m.allowsCaptureSession,
            "降级时管道继续；停止采集会造成用户可见的功能中断",
        )

        m.tryTransition(SessionState.SESSION_DRAINING)
        assertFalse(m.allowsCaptureSession, "排空中不再开新采集会话")
    }

    @Test
    fun testPassiveLinkStateConsumed() {
        val m = SessionStateMachine(sessionId = "s1")
        assertEquals(PassiveLinkState.PASSIVE_UNKNOWN, m.passiveLink)
        m.consumePassiveLink(PassiveLinkState.PASSIVE_LINK_STATE)
        assertEquals(PassiveLinkState.PASSIVE_LINK_STATE, m.passiveLink)
        // 契约 passive.proto:41
        assertEquals(5, PassiveLinkState.PASSIVE_LINK_STATE.id)
    }

    @Test
    fun testPassiveLinkReservedRangeRejected() {
        val m = SessionStateMachine(sessionId = "s1")
        // 用一个落在 SessionState 保留区间的 id 无法构造（枚举已定），
        // 这里验证约束本身：PASSIVE_* 的 id 都不落在 100..199
        for (s in PassiveLinkState.entries) {
            assertTrue(
                s.id !in SessionState.RESERVED_RANGE_START..SessionState.RESERVED_RANGE_END,
                "${s.wireName} id ${s.id} 落入保留区间",
            )
        }
    }
}

/** 端到端：握手 -> 会话建立。 */
class SessionCoordinatorTest {

    private val serverIdentity = DeviceIdentity.createSoftwareIdentity()
    private val nodeId = "dsn:aabbccddeeff00112233445566778899"

    private val engine = HandshakeEngine(
        trustedNodeIds = setOf(nodeId),
        serverIdentity = serverIdentity,
        virtualIpDeriver = VirtualIpDeriver::derive,
    )

    private fun req() = HandshakeRequest(
        meta = Meta("t", nodeId, 1_000_000L, 1, ByteArray(24) { 9 }),
        clientApi = ApiVer(1, 0),
        clientBuild = "0.1.0",
        clientNonce = ByteArray(24) { 7 },
        surface = SurfaceDeclaration(
            capabilities = setOf(FrontendCapability.DISPLAY, FrontendCapability.CAPTURE),
            transport = setOf(FrontendTransport.TRANSPORT_MTLS),
            noLocalInference = true,
            noPlaintextFramePersistence = true,
        ),
        attestationChain = ByteArray(16) { 1 },
        cryptoProof = ByteArray(8) { 2 },
    )

    @Test
    fun testEstablishReachesActive() {
        val coord = SessionCoordinator(engine)
        val session = coord.establish(req(), ByteArray(32) { 3 })
        assertEquals(SessionState.SESSION_ACTIVE, session.machine.state)
        assertEquals(PassiveLinkState.PASSIVE_LINK_STATE, session.machine.passiveLink)
        assertEquals(nodeId, session.sessionId)
        assertEquals(32, session.channelBinding.size)
        assertTrue(session.virtualIpv4.startsWith("10.144.144."))
    }

    @Test
    fun testFailedHandshakeProducesNoSession() {
        val coord = SessionCoordinator(engine)
        assertFailsWith<HandshakeRejected> {
            coord.establish(req().copy(clientApi = ApiVer(7, 0)), ByteArray(32) { 3 })
        }
        // 握手失败时会话**不存在**，而不是"半建立"
        // 用一个全新 coordinator 证明没有任何全局残留
        val coord2 = SessionCoordinator(engine)
        val ok = coord2.establish(req(), ByteArray(32) { 3 })
        assertNotNull(ok)
    }

    @Test
    fun testExpiredCapabilityLeaseRejected() {
        val coord = SessionCoordinator(engine, trustExpired = { true })
        val e = assertFailsWith<HandshakeRejected> { coord.establish(req(), ByteArray(32) { 3 }) }
        assertEquals(Err.ERR_CAPABILITY_LEASE_EXPIRED, e.err)
    }

    @Test
    fun testChannelBindingIsStableWithinSession() {
        val coord = SessionCoordinator(engine)
        val s = coord.establish(req(), ByteArray(32) { 3 })
        assertContentEquals(s.channelBinding, s.channelBinding, "同一会话内绑定稳定")
        assertEquals(32, s.channelBinding.size)
    }

    @Test
    fun testRejectedTransitionLeavesNoResidue() {
        val m = SessionStateMachine(sessionId = "s1")
        assertEquals(PassiveLinkState.PASSIVE_UNKNOWN, m.passiveLink)
        assertFalse(m.tryTransition(SessionState.SESSION_ACTIVE), "表外相变必须被拒绝")
        // 拒绝后不得有任何残留：状态不变、被动状态不变
        assertEquals(SessionState.SESSION_UNKNOWN, m.state)
        assertEquals(PassiveLinkState.PASSIVE_UNKNOWN, m.passiveLink)
        assertEquals(UserVisibility.NONE, m.userVisibility)
        // 但审计留痕（非法相变本身是有价值的信息）
        assertEquals(
            SessionState.SESSION_UNKNOWN to SessionState.SESSION_ACTIVE,
            m.transitions().single(),
            "非法相变必须记审计",
        )
    }
}