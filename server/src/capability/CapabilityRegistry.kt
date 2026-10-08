package com.example.dissleepycat.server.capability

import com.example.dissleepycat.server.identity.DeviceIdentity

/**
 * 节点能力声明与注册 —— PROJECT-014 / ADR-003 + ADR-004。
 *
 * 契约：`proto/node_capability/v1/node_capability.proto`（`NodeCapability`）。
 *
 * ## 六条不可让步的约束
 *
 * | # | 约束 | 契约字段 | 依据 |
 * |---|---|---|---|
 * | 1 | `owner_node_id` **服务端填充，客户端不得指定** | `owner_node_id`（P3） | 防冒名 |
 * | 2 | 未探测的广告**不得被路由依赖** | `verified`（P4） | 防幽灵能力 |
 * | 3 | 租约到期后 claim 失效 | `lease_expires_at_unix_ms`（P5） | 防幽灵 owner |
 * | 4 | `NodeRole` 是**描述性**的，由能力集合推导，**不携带权限** | `derived_role`（P1） | 破坏节点对等 |
 * | 5 | `registry_seq` 供反熵比对 | `registry_seq`（P6） | 分布式同步 |
 * | 6 | 隐含降级标记（无 StrongBox 的软件密钥节点） | `degraded`（P1） | 不许能力冒充 |
 *
 * ## 为什么"租约"是关键而非装饰
 *
 * 分布式节点环境下，节点会掉线。若能力声明**永久有效**，
 * 则路由会持续把流量发给一个已不存在的节点 —— 这就是"幽灵 owner"。
 *
 * 租约把"声明"变成"有时限的承诺"：到期即失效，
 * 且**不需要**协调（不需要中心节点去撤销）。
 */
data class CapabilityClaim(
    /** 稳定标识，如 `inference/face/v3`。 */
    val capabilityId: String,
    val kind: CapabilityKind,
    /** 提供的能力前缀（契约 `provides`）。与 ADR-015 白名单的 `prefix` 对齐。 */
    val provides: Set<String>,
    val requires: Set<String>,
    val features: Set<String>,
    /** 服务端设���的优先级。 */
    val priority: Int,
    /** 客户端申报时间；服务端记录并可校验偏差。 */
    val advertisedAtUnixMs: Long,
    /** 租约到期时刻。**必须**由服务端签发，客户端不可自定。 */
    val leaseExpiresAtUnixMs: Long,
    /** 服务端探测结果（P4）：未探测 = false。 */
    val verified: Boolean,
    /** 服务端推导（不做信任客户端的输入）。 */
    val ownerNodeId: String,
    /** 由能力集合推导的描述性角色。 */
    val derivedRole: NodeRole,
    /** 该能力是否隐含降级标记。 */
    val degraded: Boolean,
    /** 注册表账本序号（P6）。 */
    val registrySeq: Long,
) {
    /**
     * 是否可用于**路由依赖**。
     *
     * 契约 P4：`verified == false` 的广告**不得**被路由依赖。
     * 注意与"已注册"区分：一个能力可以已注册且未验证——
     * 它可被**展示**，但不得成为路由目标。
     */
    val routable: Boolean get() = verified

    /** 是否持有有效租约。 */
    fun leaseValidAt(nowUnixMs: Long): Boolean = nowUnixMs < leaseExpiresAtUnixMs
}

/** 能力种类 —— 契约 `CapabilityKind`。 */
enum class CapabilityKind(val id: Int, val wireName: String) {
    UNKNOWN(0, "CAPABILITY_UNKNOWN"),
    INFERENCE(1, "CAPABILITY_INFERENCE"),
    CAPTURE(2, "CAPABILITY_CAPTURE"),
    STORAGE(3, "CAPABILITY_STORAGE"),
    MODULE_HOST(4, "CAPABILITY_MODULE_HOST"),
    TRANSPORT(5, "CAPABILITY_TRANSPORT"),
}

/**
 * 描述性角色 —— 契约 `NodeRole`（`:43`）。
 *
 * ## 关键：角色**不携带任何权限**
 *
 * 契约 `:8`：「NodeRole 是"描述性角色"，由能力集合推导，不携带任何权限。」
 * 契约 `:51` 永久保留 `ROLE_MASTER / ROLE_PRIMARY / ROLE_ADMIN / ROLE_LEADER / ROLE_ROOT`。
 *
 * 因此本枚举**不含**任何主控/管理员角色。
 * 一个节点"是 master"在能力驱动模型里**没有意义**——
 * 路由由能力与租约决定，不由角色决定。
 */
enum class NodeRole(val id: Int, val wireName: String) {
    UNSPECIFIED(0, "ROLE_UNSPECIFIED"),
    CAPTURER(1, "ROLE_CAPTURER"),
    INFERER(2, "ROLE_INFERER"),
    WITNESS(3, "ROLE_WITNESS"),
    REPLICA(4, "ROLE_REPLICA"),
    TRANSPORT_RELAY(5, "ROLE_TRANSPORT_RELAY"),
    ;

    companion object {
        /** 契约 `reserved 100 to 199`（主控类角色永久保留）。 */
        const val RESERVED_RANGE_START = 100
        const val RESERVED_RANGE_END = 199
    }
}

/** 拒绝原因 —— 契约 `node_capability.proto` 的 `refusal_reasons`。 */
enum class CapabilityRefusal {
    OWNER_MISMATCH,
    LEASE_ALREADY_HELD,
    LEASE_TOO_LONG,
    REQUIRED_CAPABILITY_MISSING,
    RESERVED_PREFIX,
    UNVERIFIED_ROUTED,
    DUPLICATE_CLAIM,
}

/** 能力声明被拒。 */
class CapabilityRejected(val reason: CapabilityRefusal, val detail: String) :
    IllegalStateException("能力声明被拒 [$reason]: $detail")

/**
 * 租约策略 —— P5。
 *
 * ## 租约长度为何有上限
 *
 * 无上限的租约等价于"永久 claim"，那会让节点掉线后其能力**永久悬挂**，
 * 路由持续指向幽灵 owner。上限强制周期性续约。
 *
 * 同时**必须有下界**：过短的租约会让时钟偏移（R-11）导致的误判频繁发生。
 */
data class LeasePolicy(
    val maxDurationMs: Long,
    val minDurationMs: Long,
    /** 时钟偏移容忍：续约时允许 now 落在 [previous ± skew] 之外。 */
    val clockSkewToleranceMs: Long = 5_000L,
) {
    init {
        require(minDurationMs > 0) { "租约下界必须为正" }
        require(maxDurationMs >= minDurationMs) { "租约上界不得小于下界" }
    }

    fun validate(durationMs: Long) {
        if (durationMs !in minDurationMs..maxDurationMs) {
            throw CapabilityRejected(
                CapabilityRefusal.LEASE_TOO_LONG,
                "租约时长 ${durationMs}ms 不在 [$minDurationMs, $maxDurationMs]" +
                    "（无上限租约 = 永久 claim = 幽灵 owner）",
            )
        }
    }

    companion object {
        /**
         * 默认策略。
         *
         * 下界 5 分钟：容忍 R-11 的时钟漂移。
         * 上界 30 分钟：掉线后最迟 30 分钟释放其能力。
         */
        val DEFAULT = LeasePolicy(minDurationMs = 5 * 60_000L, maxDurationMs = 30 * 60_000L)
    }
}

/**
 * 能力注册表 —— PROJECT-014 主体。
 *
 * ## 与 PROJECT-002 握手的一致性
 *
 * 握手时客户端声明的 `FrontendCapability` 与这里的 `NodeCapability`
 * 是**两套不同的东西**：
 *
 * | | `FrontendCapability`（002） | `NodeCapability`（014） |
 * |---|---|---|
 * | 数量 | **恰好 5 项**，永久 | 按需注册，数量不限 |
 * | 含义 | 前端**实现**了哪类交互能力 | 本节点**提供**哪项服务 |
 * | 绑定 | 契约枚举，编译期固定 | 运行时注册，带租约 |
 *
 * 二者不得混淆：把 NodeCapability 当成前端能力集合，
 * 会让"服务提供方"变成"能力白名单"——进而让路由依赖某台设备的实现细节。
 */
class CapabilityRegistry(
    private val leasePolicy: LeasePolicy = LeasePolicy.DEFAULT,
) {
    private val claims = LinkedHashMap<String, CapabilityClaim>()
    private var nextSeq = 1L

    fun all(): List<CapabilityClaim> = claims.values.toList()

    fun byOwner(nodeId: String): List<CapabilityClaim> =
        claims.values.filter { it.ownerNodeId == nodeId }

    fun lookup(capabilityId: String): CapabilityClaim? = claims[capabilityId]

    /**
     * 提交能力声明。
     *
     * @param claimedByNodeId 声称拥有者。**必须**等于 [ownerNodeId]，否则 `OWNER_MISMATCH`。
     * @param nowUnixMs 服务端当前时间（注入，便于测试）
     */
    fun claim(
        capabilityId: String,
        kind: CapabilityKind,
        provides: Set<String>,
        requires: Set<String>,
        features: Set<String> = emptySet(),
        priority: Int = 0,
        advertisedAtUnixMs: Long,
        requestedLeaseMs: Long,
        ownerNodeId: String,
        claimedByNodeId: String,
        identity: DeviceIdentity,
        nowUnixMs: Long,
        verifiedByServer: Boolean = false,
    ): CapabilityClaim {
        // 1. 声称者必须等于拥有者（P3：owner_node_id 服务端填充，客户端不得指定）
        if (claimedByNodeId != ownerNodeId) {
            throw CapabilityRejected(
                CapabilityRefusal.OWNER_MISMATCH,
                "声称者 $claimedByNodeId != 拥有者 $ownerNodeId（P3）",
            )
        }

        // 2. 保留前缀禁止（P1 对应：预留区间不分配）
        for (p in provides) {
            require(!p.startsWith("reserved/")) {
                "provides 前缀 '$p' 落在保留区间"
            }
        }

        // 3. 租约长度有界（P5）
        leasePolicy.validate(requestedLeaseMs)

        // 4. 同一能力不得被两个节点同时持有有效租约
        val existing = claims[capabilityId]
        if (existing != null && existing.ownerNodeId != ownerNodeId && existing.leaseValidAt(nowUnixMs)) {
            throw CapabilityRejected(
                CapabilityRefusal.LEASE_ALREADY_HELD,
                "capability '$capabilityId' 的租约由 ${existing.ownerNodeId} 持有至 " +
                    "${existing.leaseExpiresAtUnixMs}",
            )
        }

        // 5. requires 必须在**已验证**的已注册能力中（P4：未探测不得被依赖）
        for (req in requires) {
            val r = claims[req]
            if (r == null || !r.verified) {
                throw CapabilityRejected(
                    CapabilityRefusal.REQUIRED_CAPABILITY_MISSING,
                    "requires '$req' 未注册或未验证（P4：未探测的广告不得被依赖）",
                )
            }
        }

        // 6. 重复声明
        if (existing != null && existing.ownerNodeId == ownerNodeId && existing.leaseValidAt(nowUnixMs)) {
            throw CapabilityRejected(
                CapabilityRefusal.DUPLICATE_CLAIM,
                "节点 $ownerNodeId 已有 $capabilityId 的有效租约，应使用 renew 而非 claim",
            )
        }

        // 7. 隐含降级标记：软件密钥节点（ADR-005 §5.1.4）
        val degraded = !identity.hasTee

        val c = CapabilityClaim(
            capabilityId = capabilityId,
            kind = kind,
            provides = provides,
            requires = requires,
            features = features,
            priority = priority,
            advertisedAtUnixMs = advertisedAtUnixMs,
            leaseExpiresAtUnixMs = nowUnixMs + requestedLeaseMs,
            verified = verifiedByServer,
            ownerNodeId = ownerNodeId,
            derivedRole = deriveRole(kind),
            degraded = degraded,
            registrySeq = nextSeq++,
        )
        claims[capabilityId] = c
        return c
    }

    /** 续约（不得改变拥有者）。 */
    fun renew(
        capabilityId: String,
        ownerNodeId: String,
        requestedLeaseMs: Long,
        nowUnixMs: Long,
    ): CapabilityClaim {
        val c = claims[capabilityId] ?: throw CapabilityRejected(
            CapabilityRefusal.DUPLICATE_CLAIM, "未注册的 capability '$capabilityId'",
        )
        if (c.ownerNodeId != ownerNodeId) {
            throw CapabilityRejected(
                CapabilityRefusal.OWNER_MISMATCH,
                "续约者 $ownerNodeId != 拥有者 ${c.ownerNodeId}",
            )
        }
        leasePolicy.validate(requestedLeaseMs)
        val renewed = c.copy(
            leaseExpiresAtUnixMs = nowUnixMs + requestedLeaseMs,
            registrySeq = nextSeq++,
        )
        claims[capabilityId] = renewed
        return renewed
    }

    /**
     * 有效声明：租约未到期者。
     *
     * 到期即失效，**无需**协调（P5）。
     */
    fun validAt(nowUnixMs: Long): List<CapabilityClaim> =
        claims.values.filter { it.leaseValidAt(nowUnixMs) }

    /** 可用于路由的声明：`verified && 租约有效`（P4 + P5 双重条件）。 */
    fun routableAt(nowUnixMs: Long): List<CapabilityClaim> =
        validAt(nowUnixMs).filter { it.routable }

    /** 租约已到期但记录仍在（供反熵比对，P6）。 */
    fun expiredAt(nowUnixMs: Long): List<CapabilityClaim> =
        claims.values.filterNot { it.leaseValidAt(nowUnixMs) }

    /** 释放（显式释放，不等于到期）。`module_id` 类似的烧毁不适用 —— 能力可重新 claim。 */
    fun release(capabilityId: String, ownerNodeId: String) {
        val c = claims[capabilityId] ?: return
        if (c.ownerNodeId != ownerNodeId) {
            throw CapabilityRejected(
                CapabilityRefusal.OWNER_MISMATCH, "释放者 $ownerNodeId != 拥有者 ${c.ownerNodeId}",
            )
        }
        claims.remove(capabilityId)
    }

    /** 服务端完成探测（P4）。 */
    fun markVerified(capabilityId: String, nowUnixMs: Long): CapabilityClaim {
        val c = claims[capabilityId] ?: throw CapabilityRejected(
            CapabilityRefusal.DUPLICATE_CLAIM, "未注册的 capability '$capabilityId'",
        )
        val v = c.copy(verified = true, registrySeq = nextSeq++)
        claims[capabilityId] = v
        return v
    }

    /**
     * 反熵比对（P6）。
     *
     * @param remoteSeq 对端持有的该能力 `registry_seq`
     * @return 若对端落后或超前，报告缺口。相同则无需同步。
     */
    fun antiEntropyGap(capabilityId: String, remoteSeq: Long): Long? {
        val local = claims[capabilityId] ?: return remoteSeq
        return if (local.registrySeq == remoteSeq) null else local.registrySeq - remoteSeq
    }

    companion object {
        /**
         * 由能力种类推导**描述性**角色（P1）。
         *
         * 刻意只从 `kind` 推导——若从 `priority` 或节点自述推导，
         * 就变成了"角色即权限"的滑坡。
         */
        fun deriveRole(kind: CapabilityKind): NodeRole = when (kind) {
            CapabilityKind.CAPTURE -> NodeRole.CAPTURER
            CapabilityKind.INFERENCE -> NodeRole.INFERER
            CapabilityKind.STORAGE -> NodeRole.REPLICA
            CapabilityKind.TRANSPORT -> NodeRole.TRANSPORT_RELAY
            CapabilityKind.MODULE_HOST -> NodeRole.WITNESS
            CapabilityKind.UNKNOWN -> NodeRole.UNSPECIFIED
        }

        /** 契约 `reserved 100 to 199`：主控类角色永久保留。 */
        fun isReservedRole(role: NodeRole): Boolean =
            role.id in NodeRole.RESERVED_RANGE_START..NodeRole.RESERVED_RANGE_END
    }
}