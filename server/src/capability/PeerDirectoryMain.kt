package com.example.dissleepycat.server.capability

import com.example.dissleepycat.core.identity.DeviceIdentity
import kotlin.system.exitProcess

/**
 * `peer-resolve` —— PROJECT-004 最小化的**可执行验证口**。
 *
 * ## 它是什么
 *
 * 把一份**静态对端名册**（编排层产出，本阶段即 `topology.env`）
 * 喂进 [CapabilityRegistry]，再用 [PeerDirectory] 把每个 `node_id`
 * 解析成可寻址端点，逐行打印。
 *
 * ## 它不是什么
 *
 * - **不是**发现服务。名册从哪来是编排层的事；本程序只消费。
 * - **不是**连通性探针。`routable` 表示「有资格被路由」，不表示「ping 得通」。
 *   真实连通性由 2 节点宿主测试在 EasyTier 拓扑上另行验证。
 *
 * ## 为什么需要这个入口
 *
 * `PeerDirectory` 的价值全在「`node_id` → 可寻址端点」这一步。
 * 若只在单元测试里出现，它与真机 `SessionCoordinator` 里
 * 那个空着的 `peerNodeId` 之间就**没有可对照的中间产物**。
 * 本入口让那一步成为可粘贴、可比对的文本输出。
 */
object PeerDirectoryMain {

    fun run(args: Array<String>) {
        var roster: String? = null
        var leaseMs = 10 * 60_000L
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "--roster" -> { roster = args.getOrNull(i + 1); i += 2 }
                "--lease-ms" -> { leaseMs = args.getOrNull(i + 1)?.toLongOrNull()
                    ?: die("--lease-ms 需要一个整数"); i += 2 }
                else -> die("未知参数: ${args[i]}")
            }
        }
        val file = roster ?: die("缺少 --roster <file>")

        // 名册格式（每行一条，`#` 开头为注释）：
        //     <node_id> [kind]
        // kind 缺省 INFERENCE。**不含任何秘密**，只含身份与能力名。
        val entries = parseRoster(readFileOrDie(file))
        if (entries.isEmpty()) die("名册为空: $file")

        val registry = CapabilityRegistry(LeasePolicy.DEFAULT)
        val identity = DeviceIdentity.createSoftwareIdentity()
        val now = System.currentTimeMillis()

        for ((nodeId, kind) in entries) {
            registry.claim(
                capabilityId = "${kind.wireName.lowercase()}/peer/$nodeId",
                kind = kind,
                provides = setOf("session/peer_v1"),
                requires = emptySet(),
                features = emptySet(),
                priority = 0,
                advertisedAtUnixMs = now,
                requestedLeaseMs = leaseMs,
                ownerNodeId = nodeId,
                // 声称者即拥有者：静态名册没有第三方代报语义。
                claimedByNodeId = nodeId,
                identity = identity,
                nowUnixMs = now,
                // 编排层已经把对端放进 EasyTier 拓扑，能 ping 通即视为已探测。
                // 这里传 true 是**编排事实**的转述，不是本程序自行判定 ——
                // 真机接入时这一步由服务端探测结果填充。
                verifiedByServer = true,
            )
        }

        val directory = PeerDirectory(registry)
        println("# peer-resolve  roster=$file  nodes=${entries.size}  leaseMs=$leaseMs")
        for ((nodeId, kind) in entries) {
            // 逐节点解析用 register：**discover(kind) 的语义是「找任意一个
            // 提供该能力的对端」**，多节点同能力时返回首个 —— 那是路由决策，
            // 不是名册展开。此处两者混用会被自己的 check 抓到。
            val ep = directory.register(nodeId, now)
            check(ep.nodeId == nodeId) { "register 返回了错误的对端：${ep.nodeId} != $nodeId" }
            val viaDiscovery = directory.discover(kind, now)
            println("${ep.nodeId}\t${ep.virtualIpv4}\t${ep.routable}\t${kind.wireName}" +
                "\tdiscover->${viaDiscovery?.nodeId ?: "-"}")
        }
        val unroutable = directory.routablePeers(now).size
        println("# routable=$unroutable/${entries.size}")
    }

    private fun parseRoster(text: String): List<Pair<String, CapabilityKind>> =
        text.lineSequence()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .map { line ->
                val parts = line.split(Regex("\\s+"))
                val nodeId = parts[0]
                val kind = parts.getOrNull(1)?.let { name ->
                    CapabilityKind.entries.firstOrNull { it.wireName == name || it.name == name }
                        ?: die("未知能力种类: $name")
                } ?: CapabilityKind.INFERENCE
                nodeId to kind
            }
            .toList()

    private fun readFileOrDie(path: String): String =
        runCatching { java.io.File(path).readText() }
            .getOrElse { die("读不到名册文件 $path: ${it.message}") }

    private fun die(msg: String): Nothing {
        System.err.println("peer-resolve: $msg")
        exitProcess(2)
    }
}

/**
 * 独立入口（不经 ktor）。
 *
 * 与 [com.example.dissleepycat.server.mtls.MtlsResponderMain] 同构：
 * 运行期镜像只带 core / core-session / server / kotlin-stdlib 四个 jar，
 * 没有 ktor，因此**不能**从 [com.example.dissleepycat.server.ApplicationKt] 进来。
 */
fun main(args: Array<String>) = PeerDirectoryMain.run(args)