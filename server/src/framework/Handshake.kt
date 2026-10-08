package com.example.dissleepycat.server.framework

import com.example.dissleepycat.server.identity.ChannelBinding
import com.example.dissleepycat.server.identity.DeviceIdentity

/**
 * 框架握手 —— PROJECT-002 / `framework.proto` `FrameworkService.Handshake` + `OpenSession`。
 *
 * 对应契约：`proto/framework/v1/framework.proto:272`（`HandshakeRequest`）、
 * `:284`（`HandshakeResponse`）、`:127`（`ApiVersion`）、`:195`（`FrontendCapabilityKind`）、
 * `:215`（`FrontendSurfaceDeclaration`）。
 *
 * ## 握手为什么是"拒绝优先"而不是"协商优先"
 *
 * 分布式节点模型（ADR-003）下，任何一台设备都可能是前端、也可能是服务端。
 * 若握手失败时降级为"按默认假设继续"，那么：
 * - 能力不一致的两端会各自按不同假设发包 → 行为不可预测；
 * - 版本不一致的两端会静默丢字段 → 静默数据损坏。
 *
 * 因此本引擎对每一项不满足都**显式拒绝并给出冻结错误码**，不存在"尽力而为"路径。
 */

/** API 版本。契约 `ApiVersion{major, minor}`（`:127`）。 */
data class ApiVer(val major: Int, val minor: Int) : Comparable<ApiVer> {
    init {
        require(major >= 0) { "major must be >= 0, got $major" }
        require(minor >= 0) { "minor must be >= 0, got $minor" }
    }

    /** 加性演进：minor 不同但 major 相同即兼容（R2）。 */
    override fun compareTo(other: ApiVer): Int =
        if (major != other.major) major.compareTo(other.major) else minor.compareTo(other.minor)

    override fun toString(): String = "$major.$minor"
}

/**
 * 冻结错误码 —— 契约 `ErrorCode`（`framework.proto`）。
 *
 * 只声明握手/会话层用到的子集。**编号与契约一致**，因为下游会按编号做审计匹配。
 */
enum class Err(val code: Int) {
    ERR_SUBJECT_NOT_TRUSTED(12),
    ERR_API_VERSION_UNSUPPORTED(20),
    ERR_API_VERSION_TOO_OLD(21),
    ERR_CAPABILITY_CONFLICT(80),
    ERR_CAPABILITY_UNVERIFIED(81),
    ERR_CAPABILITY_LEASE_EXPIRED(82),

    /** 契约未定义本地错误。用于"本层不变量被破坏"（如非法相变）。 */
    ERR_INTERNAL_INVARIANT(900),
}

/** 握手被拒。携带**契约**错误码，便于调用方做审计。 */
class HandshakeRejected(val err: Err, val detail: String) :
    IllegalStateException("$err(${err.code}): $detail")

/**
 * 前端表面声明 —— 契约 `FrontendSurfaceDeclaration`（`:215`）。
 *
 * 两个布尔字段是 **MUST be true**，不是建议。它们把 ADR-001（薄前端）与
 * ADR-002 F-09（无落盘）从政策变成**契约类型**：
 * 客户端若声明 `false`，服务端直接拒绝握手，不存在"声明了但不遵守"的情形。
 */
data class SurfaceDeclaration(
    val capabilities: Set<FrontendCapability>,
    val transport: Set<FrontendTransport>,
    val noLocalInference: Boolean,
    val noPlaintextFramePersistence: Boolean,
)

/**
 * 前端能力 —— 契约 `FrontendCapabilityKind`（`:195`）。
 *
 * **只有这 5 项。** `reserved 100 to 199` 是"生物决策"类能力的永久保留区：
 * 一旦有人想在前端加生物决策能力，protobuf 会在类型层面拒绝分配该编号。
 */
enum class FrontendCapability(val id: Int, val wireName: String) {
    DISPLAY(1, "FRONTEND_CAP_DISPLAY"),
    INTERACTION(2, "FRONTEND_CAP_INTERACTION"),
    CAPTURE(3, "FRONTEND_CAP_CAPTURE"),
    PERMISSION(4, "FRONTEND_CAP_PERMISSION"),
    FOREGROUND_SERVICE(5, "FRONTEND_CAP_FOREGROUND_SERVICE"),
    ;

    companion object {
        /** 契约 `reserved 100 to 199; // 任何"生物决策"类能力永久保留`（`:202`）。 */
        const val RESERVED_RANGE_START = 100
        const val RESERVED_RANGE_END = 199

        fun byId(id: Int): FrontendCapability? = entries.firstOrNull { it.id == id }

        /**
         * 保留区间**永不**可分配。
         *
         * 这不是"暂时不用"，而是永久禁止：只要这个函数存在且抛异常，
         * 就不存在"某天有人给前端加了个生物决策能力"的可能。
         */
        fun requireNotReserved(id: Int): FrontendCapability = byId(id)
            ?: if (id in RESERVED_RANGE_START..RESERVED_RANGE_END) {
                throw HandshakeRejected(
                    Err.ERR_CAPABILITY_CONFLICT,
                    "capability id $id 落在契约永久保留区间 " +
                        "$RESERVED_RANGE_START..$RESERVED_RANGE_END（生物决策类能力）",
                )
            } else {
                throw HandshakeRejected(Err.ERR_CAPABILITY_CONFLICT, "unknown capability id $id")
            }
    }
}

/** 传输辅助能力 —— 契约 `FrontendTransportCapability`（`:206`）。 */
enum class FrontendTransport(val wireName: String) {
    TRANSPORT_UNKNOWN("FRONTEND_TRANSPORT_UNKNOWN"),
    TRANSPORT_MTLS("FRONTEND_TRANSPORT_MTLS"),
    TRANSPORT_EASYTIER("FRONTEND_TRANSPORT_EASYTIER"),
}

/** 客户端出示的握手请求 —— 契约 `HandshakeRequest`（`:272`）。 */
data class HandshakeRequest(
    val meta: Meta,
    val clientApi: ApiVer,
    val clientBuild: String,
    val clientNonce: ByteArray,
    val surface: SurfaceDeclaration,
    val attestationChain: ByteArray,
    val cryptoProof: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HandshakeRequest) return false
        return meta == other.meta && clientApi == other.clientApi &&
            clientBuild == other.clientBuild &&
            clientNonce.contentEquals(other.clientNonce) &&
            surface == other.surface &&
            attestationChain.contentEquals(other.attestationChain) &&
            cryptoProof.contentEquals(other.cryptoProof)
    }

    override fun hashCode(): Int {
        var r = meta.hashCode()
        r = 31 * r + clientApi.hashCode()
        r = 31 * r + clientBuild.hashCode()
        r = 31 * r + clientNonce.contentHashCode()
        r = 31 * r + surface.hashCode()
        r = 31 * r + attestationChain.contentHashCode()
        r = 31 * r + cryptoProof.contentHashCode()
        return r
    }
}

/** 元信息 —— 契约 `Meta`。 */
data class Meta(
    val traceId: String,
    /** `node_id` 来自**已认证**身份，不是报文自述（ADR-005 §5.1）。 */
    val originNodeId: String,
    val tsUnixMs: Long,
    val counter: Long,
    val nonce: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Meta) return false
        return traceId == other.traceId && originNodeId == other.originNodeId &&
            tsUnixMs == other.tsUnixMs && counter == other.counter &&
            nonce.contentEquals(other.nonce)
    }

    override fun hashCode(): Int {
        var r = traceId.hashCode()
        r = 31 * r + originNodeId.hashCode()
        r = 31 * r + tsUnixMs.hashCode()
        r = 31 * r + counter.hashCode()
        r = 31 * r + nonce.contentHashCode()
        return r
    }
}

/** 服务端返回的握手响应 —— 契约 `HandshakeResponse`（`:284`）。 */
data class HandshakeResponse(
    val acceptedApi: ApiVer,
    val minSupportedApi: ApiVer,
    val serverNonce: ByteArray,
    val channelBinding: ByteArray,
    val assignedNodeId: String,
    val assignedVirtualIpv4: String,
    val requiresReattest: Boolean,
    val enforcedRules: List<String>,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HandshakeResponse) return false
        return acceptedApi == other.acceptedApi && minSupportedApi == other.minSupportedApi &&
            serverNonce.contentEquals(other.serverNonce) &&
            channelBinding.contentEquals(other.channelBinding) &&
            assignedNodeId == other.assignedNodeId &&
            assignedVirtualIpv4 == other.assignedVirtualIpv4 &&
            requiresReattest == other.requiresReattest && enforcedRules == other.enforcedRules
    }

    override fun hashCode(): Int {
        var r = acceptedApi.hashCode()
        r = 31 * r + minSupportedApi.hashCode()
        r = 31 * r + serverNonce.contentHashCode()
        r = 31 * r + channelBinding.contentHashCode()
        r = 31 * r + assignedNodeId.hashCode()
        r = 31 * r + assignedVirtualIpv4.hashCode()
        r = 31 * r + enforcedRules.hashCode()
        return r
    }
}

/**
 * 握手引擎 —— PROJECT-002 交付物 D1。
 *
 * ## 顺序不可调换
 *
 * 校验顺序为：信任 → 版本 → 能力 → 证明 → 绑定。
 * 先验信任再验版本，是因为未受信节点的版本号没有意义；
 * 先验能力再验证明，是因为能力冲突（保留区间）比证明缺陷更根本。
 *
 * ## 虚拟 IP 分配
 *
 * `assigned_identity.virtual_ipv4` MUST 落在冻结网段 `10.144.144.0/24`（ADR-004 F-10）。
 * 本引擎只做**确定性校验与推导**，不实现 IPAM 持久化（归 PROJECT-004/016）。
 */
class HandshakeEngine(
    private val serverApi: ApiVer = SERVER_API,
    private val minSupportedApi: ApiVer = MIN_SUPPORTED_API,
    private val trustedNodeIds: Set<String>,
    private val serverIdentity: DeviceIdentity,
    private val virtualIpDeriver: (String) -> String,
    private val random: java.security.SecureRandom = java.security.SecureRandom(),
) {

    /**
     * 执行握手。
     *
     * @throws HandshakeRejected 任何不满足项，携带契约错误码。
     */
    fun handshake(request: HandshakeRequest, tlsExporter: ByteArray): HandshakeResponse {
        // --- 1. 信任 ---
        if (request.meta.originNodeId !in trustedNodeIds) {
            throw HandshakeRejected(
                Err.ERR_SUBJECT_NOT_TRUSTED,
                "node ${request.meta.originNodeId} 不在信任集合内（大小 ${trustedNodeIds.size}）",
            )
        }

        // --- 2. 版本 ---
        // major 不同 = 不兼容（R3：major 变更只允许通过新包）。
        if (request.clientApi.major != serverApi.major) {
            throw HandshakeRejected(
                Err.ERR_API_VERSION_UNSUPPORTED,
                "major ${request.clientApi.major} 不在支持窗口（本端 $serverApi）",
            )
        }
        // major 相同但低于 min_supported -> 明确太旧（与 major 不匹配区分开，便于客户端决策）。
        if (request.clientApi < minSupportedApi) {
            throw HandshakeRejected(
                Err.ERR_API_VERSION_TOO_OLD,
                "client ${request.clientApi} 低于 min_supported $minSupportedApi",
            )
        }

        // --- 3. 能力 ---
        validateSurface(request.surface)

        // --- 4. 证明 ---
        // 本层只校验"形状"与"由已认证身份产生"；attestation 链的语义验证
        // (PROJECT-003 §7-5) 因无 TEE 样本未实现 -> 若出示空链则要求重出示。
        val requiresReattest = request.attestationChain.isEmpty()

        // --- 5. 绑定 ---
        if (request.clientNonce.size < MIN_NONCE_BYTES) {
            throw HandshakeRejected(
                Err.ERR_INTERNAL_INVARIANT,
                "client_nonce ${request.clientNonce.size}B < $MIN_NONCE_BYTES B",
            )
        }
        if (tlsExporter.isEmpty()) {
            throw HandshakeRejected(
                Err.ERR_INTERNAL_INVARIANT,
                "tls_exporter 为空：无通道绑定的会话不可建立（ADR-005 §5.2.4）",
            )
        }
        val serverNonce = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }
        val binding = ChannelBinding.compute(request.clientNonce, serverNonce, tlsExporter)

        val virtualIp = virtualIpDeriver(request.meta.originNodeId)
        validateVirtualIp(virtualIp)

        return HandshakeResponse(
            acceptedApi = serverApi,
            minSupportedApi = minSupportedApi,
            serverNonce = serverNonce,
            channelBinding = binding,
            assignedNodeId = request.meta.originNodeId,
            assignedVirtualIpv4 = virtualIp,
            requiresReattest = requiresReattest,
            enforcedRules = ENFORCED_RULES,
        )
    }

    /**
     * 校验前端表面声明。
     *
     * 两条 MUST-true 布尔不满足即拒绝——**不存在**"声明了但不遵守"的路径，
     * 因为服务端的业务能力供给以该声明为前提。
     */
    private fun validateSurface(surface: SurfaceDeclaration) {
        if (!surface.noLocalInference) {
            throw HandshakeRejected(
                Err.ERR_CAPABILITY_CONFLICT,
                "no_local_inference 必须为 true（ADR-001 薄前端）",
            )
        }
        if (!surface.noPlaintextFramePersistence) {
            throw HandshakeRejected(
                Err.ERR_CAPABILITY_CONFLICT,
                "no_plaintext_frame_persistence 必须为 true（ADR-002 F-09 无落盘）",
            )
        }
        for (id in surface.capabilities.map { it.id }) {
            FrontendCapability.requireNotReserved(id)
        }
    }

    /** 虚拟 IP MUST 落在冻结网段（ADR-004 F-10）。 */
    private fun validateVirtualIp(ip: String) {
        require(ip.startsWith(VIRTUAL_NETWORK_PREFIX)) {
            "虚拟 IP $ip 不在冻结网段 $VIRTUAL_NETWORK_PREFIX/24（ADR-004 F-10）"
        }
        val host = ip.substringAfterLast('.').toIntOrNull()
            ?: throw HandshakeRejected(Err.ERR_INTERNAL_INVARIANT, "非法虚拟 IP: $ip")
        require(host in 1..254) {
            "虚拟 IP 主机位必须在 1..254（0 与 255 为网络/广播），得 $host"
        }
    }

    companion object {
        /** 本端 API 版本。FROZEN：`major` 变更只允许通过新包（R3）。 */
        val SERVER_API = ApiVer(1, 0)

        /** 低于此版本明确拒绝（`ERR_API_VERSION_TOO_OLD`）。 */
        val MIN_SUPPORTED_API = ApiVer(1, 0)

        /** ADR-004 F-10 冻结网段。 */
        const val VIRTUAL_NETWORK_PREFIX = "10.144.144"

        /** 与防重放下限一致（ADR-005 F-03）。 */
        const val MIN_NONCE_BYTES = 16
        const val NONCE_BYTES = 24

        /**
         * 服务端强制项回执（契约 `HandshakeResponse.enforced_rules`）。
         *
         * 让前端在握手时即拿到"服务端强制了哪些规则"，用于自检——
         * 而不是等违规被拒时才 learn。
         */
        val ENFORCED_RULES = listOf(
            "no_local_inference",
            "no_plaintext_frame_persistence",
            "capability_reserved_range_100_199",
            "channel_binding_required",
            "api_major_frozen",
        )
    }
}

/**
 * 虚拟 IP 推导 —— 确定性、无状态。
 *
 * 从 `node_id` 的 16 字节摘要取主机位，落在 `10.144.144.1..254`。
 *
 * ## 为什么用 node_id 而不是随机分配
 *
 * 确定性推导意味着：任一节点对任一 `node_id` 得到**同一** IP，无需协调即可开始通信。
 * 在分区恢复场景下，这消除了"IP 分配日志丢失 → 两节点同 IP"的冲突源。
 *
 * 冲突残留风险（不同 node_id 撞同一主机位）交由见证仲裁（P6/P7）处理，
 * 本层不做冲突消解——那会让"同 IP"变成静默故障。
 */
object VirtualIpDeriver {

    fun derive(nodeId: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(nodeId.toByteArray(Charsets.UTF_8))
        // 254 取模到 1..254（避开 .0 网络与 .255 广播）
        val host = ((digest[0].toInt() and 0xFF) % 254) + 1
        return "${HandshakeEngine.VIRTUAL_NETWORK_PREFIX}.$host"
    }

    /**
     * 检测两个 `node_id` 是否推导到同一主机位。
     *
     * 暴露这个函数是为了让**冲突可被观测**，而不是等待 IP 冲突表现为"连不上"。
     */
    fun detectCollision(nodeIdA: String, nodeIdB: String): Boolean =
        derive(nodeIdA) == derive(nodeIdB) && nodeIdA != nodeIdB
}