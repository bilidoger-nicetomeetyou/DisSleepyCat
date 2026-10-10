package com.example.dissleepycat.server

import com.example.dissleepycat.server.capability.CapabilityKind
import com.example.dissleepycat.server.capability.CapabilityRegistry
import com.example.dissleepycat.server.capability.LeasePolicy
import com.example.dissleepycat.server.capability.PeerDirectory
import com.example.dissleepycat.core.framework.VirtualIpDeriver
import com.example.dissleepycat.core.identity.DeviceIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PROJECT-004 最小化验收 —— host 侧对端能力注册。
 *
 * | # | 验收 | 测试 |
 * |---|---|---|
 * | 1 | 虚拟 IP 由 node_id 确定性派生，落冻结网段 | `testVirtualIpMatchesFrozenDerivation` |
 * | 2 | 未声明的节点不可路由 | `testUndeclaredNodeIsNotRoutable` |
 * | 3 | 已声明但未 verified 不可路由（P4） | `testUnverifiedClaimIsNotRoutable` |
 * | 4 | verified + 租约有效 → 可路由 | `testVerifiedAndLeasedIsRoutable` |
 * | 5 | 租约到期即失效（P5，无需协调） | `testExpiredLeaseBecomesUnroutable` |
 * | 6 | discover 找不到时返回 null（fail-closed） | `testDiscoverReturnsNullWhenAbsent` |
 * | 7 | discover 按 kind 精确匹配，不串类 | `testDiscoverMatchesKindExactly` |
 *
 * ## 覆盖边界（重要）
 *
 * 本文件**不**测试网络可达性。`PeerEndpoint.routable` 的含义是
 * 「依据 PROJECT-014 的租约与验证状态，**有资格**被路由」，
 * **不是**「现在 ping 得通」。真实连通性需 2 节点宿主环境，
 * 见 `PeerDirectoryHostTopologyTest`。
 */
class PeerDirectoryTest {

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
        owner: String = nodeA,
        verified: Boolean = false,
        now: Long = NOW,
        leaseMs: Long = LEASE,
    ) = reg.claim(
        capabilityId = id,
        kind = kind,
        provides = setOf("context/face_v1"),
        requires = emptySet(),
        features = emptySet(),
        priority = 0,
        advertisedAtUnixMs = now,
        requestedLeaseMs = leaseMs,
        ownerNodeId = owner,
        claimedByNodeId = owner,
        identity = softwareIdentity,
        nowUnixMs = now,
        verifiedByServer = verified,
    )

    // ===== 验收 1：虚拟 IP 派生 =====

    @Test
    fun testVirtualIpMatchesFrozenDerivation() {
        val dir = PeerDirectory(registry())
        val ep = dir.register(nodeA, NOW)
        assertEquals(VirtualIpDeriver.derive(nodeA), ep.virtualIpv4)
        // 落在冻结网段 10.144.144.0/24
        assertTrue(ep.virtualIpv4.startsWith("10.144.144."), "越出冻结网段: ${ep.virtualIpv4}")
        // 同一 node_id 重复派生稳定
        assertEquals(ep.virtualIpv4, dir.register(nodeA, NOW).virtualIpv4)
    }

    @Test
    fun testVirtualIpMatchesLiveTwoNodeTopology() {
        // 001Q 实跑拓扑的 node_id → IP，防止派生规则与部署漂移。
        val dir = PeerDirectory(registry())
        assertEquals("10.144.144.147", dir.register("dsn:014ee275c7e6b0e7bf5c76516ac98ba7", NOW).virtualIpv4)
        assertEquals("10.144.144.74", dir.register("dsn:5082ea3150090e6f853b69927278ba97", NOW).virtualIpv4)
    }

    // ===== 验收 2/3/4：路由资格的四个状态 =====

    @Test
    fun testUndeclaredNodeIsNotRoutable() {
        val dir = PeerDirectory(registry())
        val ep = dir.register(nodeB, NOW)
        assertFalse(ep.routable, "没有任何声明的节点不得被路由")
        assertTrue(ep.capabilities.isEmpty())
    }

    @Test
    fun testUnverifiedClaimIsNotRoutable() {
        // P4：未探测 = false 的广告**不得**被路由依赖，但**可以**已注册。
        val reg = registry()
        claim(reg, owner = nodeB, verified = false)
        assertEquals(1, reg.byOwner(nodeB).size, "已注册")

        val ep = PeerDirectory(reg).register(nodeB, NOW)
        assertFalse(ep.routable, "未 verified 不得被路由")
    }

    @Test
    fun testVerifiedAndLeasedIsRoutable() {
        val reg = registry()
        claim(reg, owner = nodeB, verified = true)
        val ep = PeerDirectory(reg).register(nodeB, NOW)
        assertTrue(ep.routable)
        assertEquals(setOf(CapabilityKind.INFERENCE), ep.capabilities)
    }

    @Test
    fun testExpiredLeaseBecomesUnroutable() {
        val reg = registry()
        claim(reg, owner = nodeB, verified = true)
        val dir = PeerDirectory(reg)
        assertTrue(dir.register(nodeB, NOW).routable)

        val afterExpiry = NOW + LEASE + 1
        assertFalse(dir.register(nodeB, afterExpiry).routable, "到期即失效，无需协调（P5）")
        // 边界：恰好到期时刻本身即失效（nowUnixMs < expires 为严格不等）
        assertFalse(dir.register(nodeB, NOW + LEASE).routable)
    }

    // ===== 验收 6/7：discover =====

    @Test
    fun testDiscoverReturnsNullWhenAbsent() {
        val reg = registry()
        claim(reg, owner = nodeB, kind = CapabilityKind.STORAGE, verified = true)
        val dir = PeerDirectory(reg)
        // 该节点不提供 CAPTURE → null。这是**正常结果**，调用方据此 fail-closed。
        assertNull(dir.discover(CapabilityKind.CAPTURE, NOW))
    }

    @Test
    fun testDiscoverMatchesKindExactly() {
        val reg = registry()
        claim(reg, id = "storage/x", kind = CapabilityKind.STORAGE, owner = nodeA, verified = true)
        claim(reg, id = "capture/y", kind = CapabilityKind.CAPTURE, owner = nodeB, verified = true)
        val dir = PeerDirectory(reg)

        assertEquals(nodeA, dir.discover(CapabilityKind.STORAGE, NOW)?.nodeId)
        assertEquals(nodeB, dir.discover(CapabilityKind.CAPTURE, NOW)?.nodeId)
        assertEquals(2, dir.routablePeers(NOW).size)
    }

    @Test
    fun testDiscoverSkipsUnverifiedOwners() {
        val reg = registry()
        claim(reg, id = "a", kind = CapabilityKind.CAPTURE, owner = nodeA, verified = false)
        claim(reg, id = "b", kind = CapabilityKind.CAPTURE, owner = nodeB, verified = true)
        val dir = PeerDirectory(reg)
        assertEquals(nodeB, dir.discover(CapabilityKind.CAPTURE, NOW)?.nodeId)
    }

    @Test
    fun testRegisterAllKeepsUnknownNodeVisible() {
        // 编排层可能登记了一个尚未声明的对端 —— 必须**可见但不可路由**，
        // 而不是从表里消失（否则无法区分「没配」与「配了但没连上」）。
        val dir = PeerDirectory(registry())
        val eps = dir.registerAll(listOf(nodeA, nodeB), NOW)
        assertEquals(2, eps.size)
        assertEquals(2, eps.map { it.nodeId }.toSet().size)
        assertTrue(eps.none { it.routable })
    }

    @Test
    fun testCollisionBetweenDistinctNodesIsObservable() {
        // 派生冲突必须可观测（VirtualIpDeriver 的既有契约），不得静默二选一。
        val dir = PeerDirectory(registry())
        val a = dir.register(nodeA, NOW)
        val b = dir.register(nodeB, NOW)
        if (a.virtualIpv4 == b.virtualIpv4) {
            assertTrue(
                VirtualIpDeriver.detectCollision(nodeA, nodeB),
                "同 IP 必须能被 detectCollision 检出",
            )
        } else {
            assertFalse(VirtualIpDeriver.detectCollision(nodeA, nodeB))
        }
        assertNotNull(a.nodeId)
    }
}