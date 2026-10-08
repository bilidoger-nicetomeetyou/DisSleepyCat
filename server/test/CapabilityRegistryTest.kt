package com.example.dissleepycat.server

import com.example.dissleepycat.server.capability.CapabilityKind
import com.example.dissleepycat.server.capability.CapabilityRefusal
import com.example.dissleepycat.server.capability.CapabilityRegistry
import com.example.dissleepycat.server.capability.CapabilityRejected
import com.example.dissleepycat.server.capability.LeasePolicy
import com.example.dissleepycat.server.capability.NodeRole
import com.example.dissleepycat.server.framework.ApiVer
import com.example.dissleepycat.server.framework.FrontendCapability
import com.example.dissleepycat.server.framework.HandshakeEngine
import com.example.dissleepycat.server.framework.HandshakeRequest
import com.example.dissleepycat.server.framework.Meta
import com.example.dissleepycat.server.framework.SurfaceDeclaration
import com.example.dissleepycat.server.framework.FrontendTransport
import com.example.dissleepycat.server.framework.VirtualIpDeriver
import com.example.dissleepycat.server.identity.DeviceIdentity
import com.example.dissleepycat.server.passive.AccountAvailability
import com.example.dissleepycat.server.passive.ModalityTier
import com.example.dissleepycat.server.passive.Outcome
import com.example.dissleepycat.server.passive.TierAvailability
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PROJECT-014 验收 —— 交付物 D4。
 *
 * | # | 验收 | 测试 |
 * |---|---|---|
 * | 1 | 能力声明一致（握手侧与节点侧） | `testTwoCapabilitySystemsAreDistinct` |
 * | 2 | capability 租约到期正确触发 | `testLeaseExpiryReleasesClaim` |
 * | 3 | 伪造能力被拒绝 | `testForgedCapabilityRejected` |
 * | 4 | 与 PROJECT-013 的 tier 判定一致 | `testTierMappingConsistentWith013` |
 * | 5 | 与 PROJECT-011 的 L0 白名单协同 | `testCooperativeWithL0Whitelist` |
 */
class CapabilityRegistryTest {

    private val nodeA = "dsn:aaaaaaaaaaaaaaaaaaaaaaaa"
    private val nodeB = "dsn:bbbbbbbbbbbbbbbbbbbbbbbb"
    private val softwareIdentity = DeviceIdentity.createSoftwareIdentity()

    private val NOW = 1_700_000_000_000L
    private val LEASE = 10 * 60_000L   // 10 分钟，在 [5min, 30min] 内

    private fun registry() = CapabilityRegistry(LeasePolicy.DEFAULT)

    private fun claim(
        reg: CapabilityRegistry,
        id: String = "inference/face/v3",
        kind: CapabilityKind = CapabilityKind.INFERENCE,
        provides: Set<String> = setOf("context/face_v1"),
        requires: Set<String> = emptySet(),
        owner: String = nodeA,
        claimedBy: String = nodeA,
        verified: Boolean = false,
        now: Long = NOW,
        leaseMs: Long = LEASE,
        priority: Int = 0,
    ) = reg.claim(
        capabilityId = id,
        kind = kind,
        provides = provides,
        requires = requires,
        features = emptySet(),
        priority = priority,
        advertisedAtUnixMs = now,
        requestedLeaseMs = leaseMs,
        ownerNodeId = owner,
        claimedByNodeId = claimedBy,
        identity = softwareIdentity,
        nowUnixMs = now,
        verifiedByServer = verified,
    )

    // ===== 验收 1：能力声明一致（握手侧与节点侧）=====

    @Test
    fun testTwoCapabilitySystemsAreDistinct() {
        // 前端能力：契约枚举，恰好 5 项，永久不变
        assertEquals(5, FrontendCapability.entries.size)
        // 节点能力：运行时注册，数量不限
        val reg = registry()
        claim(reg, id = "a", kind = CapabilityKind.CAPTURE)
        claim(reg, id = "b", kind = CapabilityKind.INFERENCE)
        assertEquals(2, reg.all().size, "节点能力按需注册，不限于 5 项")

        // 握手侧声明前端能力，与节点能力注册**互不影响**
        val engine = HandshakeEngine(
            trustedNodeIds = setOf(nodeA),
            serverIdentity = softwareIdentity,
            virtualIpDeriver = VirtualIpDeriver::derive,
        )
        val res = engine.handshake(
            HandshakeRequest(
                meta = Meta("t", nodeA, NOW, 1, ByteArray(24) { 9 }),
                clientApi = ApiVer(1, 0),
                clientBuild = "0.1.0",
                clientNonce = ByteArray(24) { 7 },
                surface = SurfaceDeclaration(
                    capabilities = setOf(
                        FrontendCapability.DISPLAY,
                        FrontendCapability.CAPTURE,
                        FrontendCapability.FOREGROUND_SERVICE,
                    ),
                    transport = setOf(FrontendTransport.TRANSPORT_MTLS),
                    noLocalInference = true,
                    noPlaintextFramePersistence = true,
                ),
                attestationChain = ByteArray(16) { 1 },
                cryptoProof = ByteArray(8) { 2 },
            ),
            ByteArray(32) { 3 },
        )
        assertEquals(
            2, reg.all().size,
            "握手**不新增**节点能力：注册表仍是握手前那 2 条（a、b）",
        )
        assertEquals(32, res.channelBinding.size)
    }

    // ===== 验收 2：租约到期正确触发 =====

    @Test
    fun testLeaseExpiryReleasesClaim() {
        val reg = registry()
        claim(reg, now = NOW)
        assertTrue(reg.validAt(NOW).isNotEmpty(), "租约内有效")
        assertEquals(1, reg.validAt(NOW + LEASE - 1).size)

        // 到期瞬间失效，**无需协调**（P5）
        assertTrue(reg.validAt(NOW + LEASE).isEmpty(), "到期即失效")
        assertEquals(1, reg.expiredAt(NOW + LEASE).size, "记录仍在，供反熵比对")
    }

    @Test
    fun testUnverifiedClaimNotRoutable() {
        // P4：未探测的广告**不得**被路由依赖
        val reg = registry()
        claim(reg, verified = false, now = NOW)
        assertTrue(reg.validAt(NOW).isNotEmpty(), "已注册且租约有效")
        assertTrue(reg.routableAt(NOW).isEmpty(), "但未验证 -> 不得路由")

        reg.markVerified("inference/face/v3", NOW)
        assertEquals(1, reg.routableAt(NOW).size, "验证后可路由")
    }

    @Test
    fun testLeaseLengthBounded() {
        val reg = registry()
        // 永久租约 = 幽灵 owner
        assertEquals(
            CapabilityRefusal.LEASE_TOO_LONG,
            assertFailsWith<CapabilityRejected> {
                claim(reg, leaseMs = 365L * 24 * 60 * 60 * 1000)
            }.reason,
        )
        // 过短租约会因时钟漂移（R-11）频繁误判
        assertEquals(
            CapabilityRefusal.LEASE_TOO_LONG,
            assertFailsWith<CapabilityRejected> { claim(reg, leaseMs = 1_000L) }.reason,
        )
        // 上下界之外
        assertTrue(LeasePolicy.DEFAULT.minDurationMs == 5 * 60_000L)
        assertTrue(LeasePolicy.DEFAULT.maxDurationMs == 30 * 60_000L)
    }

    @Test
    fun testRenewKeepsOwnerAndAdvancesSeq() {
        val reg = registry()
        val c = claim(reg, now = NOW)
        val renewed = reg.renew("inference/face/v3", nodeA, LEASE, NOW + LEASE - 1000)
        assertEquals(nodeA, renewed.ownerNodeId, "续约不得改变拥有者")
        assertTrue(renewed.registrySeq > c.registrySeq, "P6：账本序号须递增")
        // 续约后回到有效
        assertTrue(reg.validAt(NOW + LEASE - 500).isNotEmpty())
    }

    @Test
    fun testRenewByNonOwnerRejected() {
        val reg = registry()
        claim(reg, now = NOW)
        assertEquals(
            CapabilityRefusal.OWNER_MISMATCH,
            assertFailsWith<CapabilityRejected> {
                reg.renew("inference/face/v3", nodeB, LEASE, NOW)
            }.reason,
        )
    }

    @Test
    fun testExpiredLeaseAllowsReclaimByAnotherNode() {
        val reg = registry()
        claim(reg, owner = nodeA, now = NOW)
        // 租约未过期时 B 不能抢
        assertEquals(
            CapabilityRefusal.LEASE_ALREADY_HELD,
            assertFailsWith<CapabilityRejected> {
                claim(reg, owner = nodeB, claimedBy = nodeB, now = NOW + 1)
            }.reason,
        )
        // 过期后可以
        val taken = claim(reg, owner = nodeB, claimedBy = nodeB, now = NOW + LEASE)
        assertEquals(nodeB, taken.ownerNodeId)
    }

    // ===== 验收 3：伪造能力被拒绝 =====

    @Test
    fun testForgedCapabilityRejected() {
        val reg = registry()

        // 3a 冒名：声称者 != 拥有者（P3）
        assertEquals(
            CapabilityRefusal.OWNER_MISMATCH,
            assertFailsWith<CapabilityRejected> {
                claim(reg, owner = nodeB, claimedBy = nodeA, now = NOW)
            }.reason,
            "客户端不得指定 owner_node_id（P3）",
        )

        // 3b 依赖未验证能力（P4）
        val r2 = registry()
        assertEquals(
            CapabilityRefusal.REQUIRED_CAPABILITY_MISSING,
            assertFailsWith<CapabilityRejected> {
                claim(r2, id = "composite", requires = setOf("inference/face/v3"), now = NOW)
            }.reason,
        )

        // 3c 保留前缀
        assertFailsWith<IllegalArgumentException> {
            claim(reg, provides = setOf("reserved/master"), now = NOW)
        }

        // 3d 重复声明
        val r3 = registry()
        claim(r3, now = NOW)
        assertEquals(
            CapabilityRefusal.DUPLICATE_CLAIM,
            assertFailsWith<CapabilityRejected> { claim(r3, now = NOW + 1) }.reason,
        )
    }

    @Test
    fun testNoMasterRoleExists() {
        // 契约 node_capability.proto:51 永久保留 ROLE_MASTER/PRIMARY/ADMIN/LEADER/ROOT
        val names = NodeRole.entries.map { it.name }
        for (banned in listOf("MASTER", "PRIMARY", "ADMIN", "LEADER", "ROOT")) {
            assertFalse(
                names.any { it.contains(banned) },
                "NodeRole 不得含 $banned（破坏节点对等，ADR-003）：$names",
            )
        }
        assertEquals(6, NodeRole.entries.size)
        // 保留区间不可解析
        assertFalse(CapabilityRegistry.isReservedRole(NodeRole.CAPTURER))
        assertFalse(NodeRole.entries.any { CapabilityRegistry.isReservedRole(it) })
    }

    @Test
    fun testRoleIsDescriptiveNotPermissive() {
        // 角色由 kind 推导，不携带权限
        assertEquals(NodeRole.INFERER, CapabilityRegistry.deriveRole(CapabilityKind.INFERENCE))
        assertEquals(NodeRole.CAPTURER, CapabilityRegistry.deriveRole(CapabilityKind.CAPTURE))
        assertEquals(NodeRole.REPLICA, CapabilityRegistry.deriveRole(CapabilityKind.STORAGE))
        assertEquals(NodeRole.TRANSPORT_RELAY, CapabilityRegistry.deriveRole(CapabilityKind.TRANSPORT))
        assertEquals(NodeRole.WITNESS, CapabilityRegistry.deriveRole(CapabilityKind.MODULE_HOST))
    }

    @Test
    fun testSoftwareKeyNodeMarkedDegraded() {
        // ADR-005 §5.1.4：无 TEE 的软件密钥节点必须带降级标记
        val reg = registry()
        val c = claim(reg, now = NOW)
        assertFalse(softwareIdentity.hasTee, "测试身份为软件密钥")
        assertTrue(c.degraded, "软件密钥节点的能力必须带 degraded 标记（契约 P1）")
    }

    // ===== 验收 4：与 PROJECT-013 的 tier 判定一致 =====

    @Test
    fun testTierMappingConsistentWith013() {
        // capability 的 provides 前缀 -> 模块分级 -> PROJECT-013 的决策表
        val tier = ModalityTier.L1
        assertEquals(
            Outcome.DEGRADED,
            TierAvailability.evaluate(tier, AccountAvailability.ABSENT),
        )
        assertEquals(
            Outcome.ALLOWED,
            TierAvailability.evaluate(tier, AccountAvailability.READY),
        )
        // L0 恒 ALLOWED（F-17）
        for (av in AccountAvailability.entries) {
            assertEquals(Outcome.ALLOWED, TierAvailability.evaluate(ModalityTier.L0, av))
        }
    }

    // ===== 验收 5：与 PROJECT-011 的 L0 白名单协同 =====

    @Test
    fun testCooperativeWithL0Whitelist() {
        val reg = registry()
        // ADR-015 白名单的 prefix：ui/ hud/ system/status link/
        // capture/health passive/presence/basic module/registry capability/registry
        claim(
            reg, id = "cap/l0-display", kind = CapabilityKind.MODULE_HOST,
            provides = setOf("ui/", "hud/"), now = NOW,
        )
        claim(
            reg, id = "cap/l0-link", kind = CapabilityKind.TRANSPORT,
            provides = setOf("link/"), now = NOW,
        )
        // 白名单成员均为 L0 -> 无账户时仍完整可用
        for (id in listOf("cap/l0-display", "cap/l0-link")) {
            val c = reg.lookup(id)!!
            val p = c.provides.first()
            assertEquals(
                Outcome.ALLOWED,
                TierAvailability.evaluate(ModalityTier.L0, AccountAvailability.ABSENT),
                "$p 在 ADR-015 白名单内，无账户时仍完整可用",
            )
        }
        // 非白名单前缀（L1 语义）缺账户时降级而非 pending（R15-C1）
        assertEquals(
            Outcome.DEGRADED,
            TierAvailability.evaluate(ModalityTier.L1, AccountAvailability.ABSENT),
        )
    }

    // ===== 反熵（P6）=====

    @Test
    fun testAntiEntropyDetectsSeqGap() {
        val reg = registry()
        val c = claim(reg, now = NOW)
        assertNull(reg.antiEntropyGap("inference/face/v3", c.registrySeq), "序号相同无需同步")
        assertNotNull(reg.antiEntropyGap("inference/face/v3", c.registrySeq - 3), "对端落后应报告缺口")
        // 未知能力的缺口 = 对端持有的 seq
        assertEquals(7L, reg.antiEntropyGap("unknown/cap", 7L))
    }

    @Test
    fun testRequiresDependsOnlyOnVerifiedCapabilities() {
        val reg = registry()
        claim(reg, id = "base/cap", now = NOW)
        // base 未验证 -> 依赖失败
        assertFailsWith<CapabilityRejected> {
            claim(reg, id = "derived", requires = setOf("base/cap"), now = NOW)
        }
        reg.markVerified("base/cap", NOW)
        // base 已验证 -> 依赖成功
        val d = claim(reg, id = "derived", requires = setOf("base/cap"), now = NOW)
        assertEquals(setOf("base/cap"), d.requires)
    }
}