package com.example.dissleepycat.server.capability

import com.example.dissleepycat.core.framework.VirtualIpDeriver

/**
 * 对端发现 —— PROJECT-004 最小化。
 *
 * ## 它解决的是哪一步
 *
 * PROJECT-001Q 之后，`SessionCoordinator` 的第一道检查仍是
 * `peerNodeId.isEmpty()` 恒 true。真机上它读到的**对端 `node_id` 从哪来**，
 * 就是本类回答的问题。
 *
 * ## 为什么不重写任何东西
 *
 * | 需要的能力 | 已有的实现 | 本类怎么用 |
 * |---|---|---|
 * | 能力声明与语义 | [CapabilityRegistry]（冻结 `node_capability.proto` 的可执行镜像） | **只调用**，不新增 kind、不改 refusal |
 * | 租约语义 | [LeasePolicy] / [CapabilityClaim.leaseValidAt]（PROJECT-014） | **只查询**，不自行判定有效期 |
 * | 虚拟 IP 派生 | `VirtualIpDeriver.derive(node_id)`（冻结 `10.144.144.0/24`） | **直接调用** |
 *
 * 本类**只有编排**，没有第二份判定 —— 否则就是第二个 oracle。
 *
 * ## 发现方式：静态配置（最小）
 *
 * ADR-003 的能力驱动要求节点「声明自己具备什么」，但**怎么找到对端**
 * 本身是个更大的问题（gossip / DHT / 引导服务）。
 *
 * 本阶段刻意**只做静态配置**：由编排层给出「有哪些对等方」，
 * 本类负责把「已知对端」变成「可寻址端点」。
 * 更动态的发现属 PROJECT-004 后续，**不在本阶段**。
 */
class PeerDirectory(
    private val registry: CapabilityRegistry,
    private val virtualIpDeriver: (String) -> String = { VirtualIpDeriver.derive(it) },
) {

    /**
     * 一个可寻址的对等端。
     *
     * @property nodeId 对端身份。**不是自述**，必须已出现在 [CapabilityRegistry]
     *   的声明里 —— 也就是说它得先通过信任与租约检查。
     * @property virtualIpv4 由 `node_id` 确定性派生，落在冻结网段。
     * @property routable 是否**当前**可路由（租约有效）。
     */
    data class PeerEndpoint(
        val nodeId: String,
        val virtualIpv4: String,
        val routable: Boolean,
        val capabilities: Set<CapabilityKind>,
    )

    /**
     * 登记一个**已知**的对等方。
     *
     * 这里不做任何网络动作 —— 「知道它存在」与「能连上它」是两件事，
     * 本类只负责后者（把 node_id 变成可寻址端点）。
     *
     * @param nodeId 对端 `node_id`。**必须**已在 [CapabilityRegistry] 里声明过，
     *   否则 [discover] 会判定它不可路由 —— 因为没有租约就没有路由依据。
     */
    fun register(nodeId: String, nowUnixMs: Long): PeerEndpoint {
        // 只用 registry 的 routableAt（P4 verified && P5 租约有效）。
        // 刻意**不**自己写 `leaseValidAt` 过滤 —— 那会是第二个 oracle：
        // 「可路由」的定义一旦分叉，编排层和路由层就会对同一节点给出相反结论。
        val routable = registry.routableAt(nowUnixMs).filter { it.ownerNodeId == nodeId }
        return PeerEndpoint(
            nodeId = nodeId,
            virtualIpv4 = virtualIpDeriver(nodeId),
            routable = routable.isNotEmpty(),
            capabilities = routable.map { it.kind }.toSet(),
        )
    }

    /** 批量登记（编排层从静态配置读入）。 */
    fun registerAll(nodeIds: Collection<String>, nowUnixMs: Long): List<PeerEndpoint> =
        nodeIds.map { register(it, nowUnixMs) }

    /**
     * 按能力查找一个可路由的对等端。
     *
     * @param kind 需要的 [CapabilityKind]
     * @return 第一个当前可路由的持有者；没有则 `null`
     *
     * ⚠ 返回 `null` 是**正常结果**，不是错误：调用方据此保持
     * `hostSessionState = UNKNOWN`（fail-closed）。
     */
    fun discover(kind: CapabilityKind, nowUnixMs: Long): PeerEndpoint? {
        // 复用 registry 的有效判定（routableAt），不自己算租约。
        val owners = registry.routableAt(nowUnixMs)
            .filter { it.kind == kind }
            .map { it.ownerNodeId }
            .distinct()
        return owners.firstOrNull()?.let { register(it, nowUnixMs) }
    }

    /** 当前可路由的全部对等端（供观测/编排）。 */
    fun routablePeers(nowUnixMs: Long): List<PeerEndpoint> =
        registry.routableAt(nowUnixMs)
            .map { it.ownerNodeId }
            .distinct()
            .map { register(it, nowUnixMs) }
}