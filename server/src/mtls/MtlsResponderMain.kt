package com.example.dissleepycat.server.mtls

import com.example.dissleepycat.core.framework.VirtualIpDeriver

/**
 * responder 的命令行入口 —— PROJECT-002C。
 *
 * ## 为什么参数**不**从命令行读
 *
 * 冻结参数 `security.secret.distribution: out-of-band-manual`
 * 明文写着「**禁止命令行传参**（shell history）」。
 * 因此口令与密钥库路径一律走**环境变量**，由部署脚本从 0600 文件注入。
 *
 * ## 两个子命令
 *
 * | 子命令 | 作用 |
 * |---|---|
 * | `--print-identity` | 载入身份，打印 `node_id` 与派生虚拟 IP 后退出。**编排需要它** —— EasyTier 要先拿到 IP 才能起 |
 * | `--serve` | 在给定虚拟 IP 上应答握手 |
 */
object MtlsResponderMain {

    fun run(args: Array<String>) {
        require(args.isNotEmpty()) { usage() }
        val identity = MtlsResponder.loadIdentity(
            env("DSC_MTLS_IDENTITY_P12"), env("DSC_MTLS_IDENTITY_PW").toCharArray(),
        )
        when (args[0]) {
            "--print-identity" -> {
                // 编排脚本据此确定 EasyTier 的 --ipv4。
                println(identity.nodeId)
                println(VirtualIpDeriver.derive(identity.nodeId))
            }
            "--serve" -> {
                val ip = args.getOrNull(1) ?: error("用法: --serve <虚拟IP> [端口]")
                val port = args.getOrNull(2)?.toIntOrNull() ?: 8443
                val trusted = env("DSC_MTLS_TRUSTED_NODE_IDS")
                    .split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                require(trusted.isNotEmpty()) {
                    "DSC_MTLS_TRUSTED_NODE_IDS 不能为空 —— 空信任集合会让**任何**节点被拒，" +
                        "那等于服务永远不可用；这是配置错误，不是一个可用的默认值"
                }
                MtlsResponder.serve(
                    bindIp = ip,
                    port = port,
                    identity = identity,
                    serverTlsPath = env("DSC_MTLS_TLS_P12"),
                    serverTlsPassword = env("DSC_MTLS_TLS_PW").toCharArray(),
                    trustedNodeIds = trusted,
                    trustPath = env("DSC_MTLS_TRUST_P12"),
                )
            }
            "--probe" -> {
                // 客户端侧：连到对端虚拟 IP，跑一次真实握手。
                val host = args.getOrNull(1) ?: error("用法: --probe <对端虚拟IP> [端口]")
                val port = args.getOrNull(2)?.toIntOrNull() ?: 8443
                val trust = System.getenv("DSC_MTLS_TRUST_P12")
                val text = ResponderClient.exchange(
                    host = host, port = port,
                    clientIdentity = identity,
                    tlsPath = env("DSC_MTLS_CLIENT_TLS_P12"),
                    tlsPassword = env("DSC_MTLS_TLS_PW").toCharArray(),
                    trustPath = trust,
                    // 用 DeviceIdentity.sign() 而不是自己拿私钥：
                    // 私钥在 DeviceIdentity 内部是 private 的，正确做法是走它
                    // 提供的签名入口，而不是绕过封装去取 Key 对象。
                    signer = { data -> identity.sign(data) },
                )
                println(text)
            }
            else -> error(usage())
        }
    }

    private fun env(k: String): String = System.getenv(k)
        ?: error("缺少环境变量 $k（口令与路径一律走环境变量，不走命令行——冻结参数明令禁止）")

    private fun usage() =
        "用法: mtls-responder --print-identity | --serve <虚拟IP> [端口]；" +
            "口令/路径经 DSC_MTLS_IDENTITY_P12 / DSC_MTLS_IDENTITY_PW / " +
            "DSC_MTLS_TLS_P12 / DSC_MTLS_TLS_PW / DSC_MTLS_TRUSTED_NODE_IDS 传入"
}
/**
 * JVM 入口 —— 让 responder 能**脱离** ktor 应用单独起。
 *
 * 之所以要独立入口：契约服务要绑在 EasyTier 虚拟 IP 上，
 * 而那个网段只存在于 easytier 容器的 netns 里；
 * 把它塞进 server 的 ktor 主进程会让整条编排依赖宿主网络。
 * 这个 `main` 生成 `MtlsResponderMainKt`，可直接 `java -cp ... MtlsResponderMainKt`。
 */
fun main(args: Array<String>) = MtlsResponderMain.run(args)
