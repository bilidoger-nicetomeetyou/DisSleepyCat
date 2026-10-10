package com.example.dissleepycat.server.mtls

import com.example.dissleepycat.core.framework.HandshakeEngine
import com.example.dissleepycat.core.framework.TlsExporter
import com.example.dissleepycat.core.framework.HandshakeRejected
import com.example.dissleepycat.core.framework.VirtualIpDeriver
import com.example.dissleepycat.core.framework.WireCodec
import com.example.dissleepycat.core.identity.DeviceIdentity
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/**
 * 对端应答器 —— PROJECT-002C。
 *
 * ## 它**只**做协议，不做业务
 *
 * 收到握手 → 调 [HandshakeEngine] → 回响应。
 * 本类**不**实现任何握手判定：信任/版本/能力/证明/绑定五步全在
 * `core-session` 的 [HandshakeEngine] 里，本类只是**传输**与**编解码**。
 * 另写一份判定就是第二个 oracle（约束 27/28）。
 *
 * ## TLS 与 tls_exporter
 *
 * 用 JSSE 的双向 TLS（`client_auth: true` 由冻结参数要求）。
 * 会话导出器取自 `SSLSession.exportKeyingMaterial`（RFC 5705），
 * 长度 32 字节，与 [com.example.dissleepycat.core.identity.ChannelBinding]
 * 期望的 `tlsExporter` 一致。
 *
 * ## 密钥材料的存放
 *
 * **仓库外**、0600。理由：冻结参数 `security.secret.distribution`
 * 要求带外分发；把 .p12 提交进仓库等于提交密钥材料。
 */
object MtlsResponder {

    private const val MAX_FRAME_BYTES = 64 * 1024

    // -----------------------------------------------------------------------
    // 身份
    // -----------------------------------------------------------------------

    /**
     * 从 PKCS#12 载入（或首次生成）节点身份。
     *
     * 生成用 `keytool` 在**部署脚本**里完成，不在这里生成 ——
     * 纯 JVM 无法便捷地自签证书，而身份与 TLS 证书是两件事。
     *
     * @param path 仓库外的 .p12 路径
     */
    fun loadIdentity(path: String, password: CharArray): DeviceIdentity {
        val ks = KeyStore.getInstance("PKCS12")
        java.nio.file.Files.newInputStream(java.nio.file.Path.of(path)).use { ks.load(it, password) }
        val alias = ks.aliases().toList().first { ks.isKeyEntry(it) }
        val privateKey = ks.getKey(alias, password) as java.security.interfaces.ECPrivateKey
        val publicKey = ks.getCertificate(alias).publicKey
        // hasTee = false：这是宿主上的软件密钥，没有安全域。
        // 宿主对端**不**承担账户级签名，能力声明里 degraded=true。
        return DeviceIdentity(
            nodeId = DeviceIdentity.deriveNodeId(publicKey),
            publicKey = publicKey,
            privateKey = privateKey,
            hasTee = false,
            algorithm = "secp256r1",
        )
    }

    // -----------------------------------------------------------------------
    // 服务
    // -----------------------------------------------------------------------

    /**
     * 在**虚拟 IP** 上应答握手。
     *
     * @param bindIp 必须落在 `10.144.144.0/24`（冻结网段）。
     *   bind 到 0.0.0.0 会让契约服务暴露到虚拟网之外 ——
     *   冻结参数 `application_layer.bind_cidr` 对此是 `forbidden`。
     */
    fun serve(
        bindIp: String,
        port: Int,
        identity: DeviceIdentity,
        serverTlsPath: String,
        serverTlsPassword: CharArray,
        trustedNodeIds: Set<String>,
        trustPath: String? = null,
    ) {
        require(bindIp.startsWith("10.144.144.")) {
            "契约服务只允许绑定虚拟网段 10.144.144.0/24（冻结参数 application_layer.bind_cidr），实为 $bindIp"
        }
        val engine = HandshakeEngine(
            trustedNodeIds = trustedNodeIds,
            serverIdentity = identity,
            virtualIpDeriver = { VirtualIpDeriver.derive(it) },
        )
        val ctx = serverTlsContext(serverTlsPath, serverTlsPassword, trustPath)
        // 会话复用会让两次连接拿到同一个导出器 —— 关闭它（两端共同前提）。
        TlsExporter.requireFreshSessions(ctx, server = true)
        val server = (ctx.serverSocketFactory as javax.net.ssl.SSLServerSocketFactory)
            .createServerSocket(port, 16, java.net.InetAddress.getByName(bindIp)) as SSLServerSocket
        server.needClientAuth = true   // 冻结参数 security.mtls.client_auth: true
        Runtime.getRuntime().addShutdownHook(Thread { runCatching { server.close() } })
        log("responder 监听 ${bindIp}:$port  node_id=${identity.nodeId}  信任集合=${trustedNodeIds.size}")

        while (true) {
            val socket = runCatching { server.accept() as SSLSocket }.getOrNull() ?: continue
            Thread({ runCatching { handle(socket, engine) } }, "responder-conn").start()
        }
    }

    private fun handle(socket: SSLSocket, engine: HandshakeEngine) {
        socket.use { s ->
            s.soTimeout = 10_000   // 冻结参数 application_layer.handshake_timeout_seconds: 10
            s.startHandshake()

            val session = s.session
            val exporter = TlsExporter.fromServerSession(session)
            val peerCert = (session.peerCertificates.first() as X509Certificate)

            val out = DataOutputStream(s.getOutputStream())
            val input = DataInputStream(s.getInputStream())

            val len = input.readInt()
            require(len in 1..MAX_FRAME_BYTES) { "帧长非法：$len" }
            val buf = ByteArray(len)
            input.readFully(buf)
            val requestText = String(buf, Charsets.UTF_8)

            try {
                val req = WireCodec.decodeRequest(requestText)
                val resp = engine.handshake(req, exporter)
                // 握手成功：应答，并把对端的受信身份与本端身份都记下来。
                log(
                    "握手成功 origin=${req.meta.originNodeId} trace=${req.meta.traceId} " +
                        "assigned=${resp.assignedVirtualIpv4} " +
                        "requiresReattest=${resp.requiresReattest} " +
                        "binding=${resp.channelBinding.take(8).toHex()}… " +
                        "peerCert=${peerCert.subjectX500Principal.name.take(48)}",
                )
                writeFrame(out, WireCodec.encodeResponse(resp))
            } catch (e: HandshakeRejected) {
                // 拒绝必须带**契约码**，不能只回自由文本 ——
                // 「哪个拒绝码」是排障时最先要看的东西。
                log("握手被拒 code=${e.err.code}(${e.err}) detail=${e.detail}")
                writeFrame(out, WireCodec.encodeRejection(e.err, e.detail))
            }
        }
    }

    private fun writeFrame(out: DataOutputStream, text: String) {
        val b = text.toByteArray(Charsets.UTF_8)
        out.writeInt(b.size)
        out.write(b)
        out.flush()
    }

    /**
     * TLS 上下文：**自己的**身份库 + **共享**信任库。
     *
     * 为什么必须分开：双向 TLS（冻结参数 `mtls.client_auth: true`）下，
     * 服务端要**信任对端证书**。若拿自己的 p12 当信任库就只信自己，
     * 对端证书必然校验失败，而报错形态是笼统的 handshake failure，
     * 与「密钥不匹配」很难区分。
     * 2 节点最小拓扑没有第三方 CA，因此信任库 = 两节点证书的并集。
     */
    private fun serverTlsContext(p12: String, password: CharArray, trustPath: String?): SSLContext {
        val ks = KeyStore.getInstance("PKCS12")
        java.nio.file.Files.newInputStream(java.nio.file.Path.of(p12)).use { ks.load(it, password) }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, password)
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(if (trustPath.isNullOrEmpty()) ks else loadTrust(trustPath, password))
        return SSLContext.getInstance(TlsExporter.PROTOCOL).apply {
            init(kmf.keyManagers, tmf.trustManagers, SecureRandom())
        }
    }

    /** 共享信任库：只含证书、不含私钥（fail-closed 断言）。 */
    fun loadTrust(path: String, password: CharArray): KeyStore {
        val ks = KeyStore.getInstance("PKCS12")
        java.nio.file.Files.newInputStream(java.nio.file.Path.of(path)).use { ks.load(it, password) }
        require(ks.aliases().toList().none { ks.isKeyEntry(it) }) {
            "信任库里出现私钥条目 —— 信任库只应含证书（fail-closed）"
        }
        return ks
    }

    /** 解析对端证书（客户端侧用）。 */
    fun loadCertificate(p12: String, password: CharArray): X509Certificate {
        val ks = KeyStore.getInstance("PKCS12")
        java.nio.file.Files.newInputStream(java.nio.file.Path.of(p12)).use { ks.load(it, password) }
        val alias = ks.aliases().toList().first { ks.isCertificateEntry(it) || ks.isKeyEntry(it) }
        val cert = ks.getCertificate(alias)
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(cert.encoded.inputStream()) as X509Certificate
    }

    fun log(msg: String) = println("[mtls-responder] $msg")

    private fun ByteArray.take(n: Int): ByteArray = copyOf(n)
    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

/** 客户端侧的应答读取（供 androidApp / 测试复用）。 */
object ResponderClient {
    /** 建连、握手、发一条请求、读一条响应。 */
    fun exchange(
        host: String,
        port: Int,
        clientIdentity: DeviceIdentity,
        tlsPath: String,
        tlsPassword: CharArray,
        trustPath: String?,
        /** 由本端身份私钥签名的回调 —— 握手第 4 步的「证明」。 */
        signer: (ByteArray) -> ByteArray,
    ): String {
        val ks = KeyStore.getInstance("PKCS12")
        java.io.File(tlsPath).inputStream().use { ks.load(it, tlsPassword) }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, tlsPassword)
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(if (trustPath.isNullOrEmpty()) ks else MtlsResponder.loadTrust(trustPath, tlsPassword))
        val ctx = SSLContext.getInstance(TlsExporter.PROTOCOL).apply {
            init(kmf.keyManagers, tmf.trustManagers, SecureRandom())
        }
        TlsExporter.requireFreshSessions(ctx, server = false)
        val socket = ctx.socketFactory.createSocket() as SSLSocket  // 无参重载才返回 SSLSocket
        socket.connect(java.net.InetSocketAddress(host, port), 10_000)
        socket.use { s ->
            s.soTimeout = 10_000
            s.startHandshake()
            val exporter = TlsExporter.fromClientSession(s.session)
            // 报文由**本端身份**构造：originNodeId 必须是已认证身份，
            // 不是报文自述（ADR-005 §5.1）。所以这里用 identity.nodeId。
            val nonce = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            val payload = "dsc-handshake".toByteArray(Charsets.UTF_8)
            val req = com.example.dissleepycat.core.framework.HandshakeRequest(
                meta = com.example.dissleepycat.core.framework.Meta(
                    traceId = "001q-probe",
                    originNodeId = clientIdentity.nodeId,
                    tsUnixMs = System.currentTimeMillis(),
                    counter = 1,
                    nonce = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) },
                ),
                clientApi = com.example.dissleepycat.core.framework.HandshakeEngine.SERVER_API,
                clientBuild = "PROJECT-001Q",
                clientNonce = nonce,
                surface = com.example.dissleepycat.core.framework.SurfaceDeclaration(
                    capabilities = setOf(
                        com.example.dissleepycat.core.framework.FrontendCapability.entries.first(),
                    ),
                    transport = setOf(
                        com.example.dissleepycat.core.framework.FrontendTransport.entries.first(),
                    ),
                    noLocalInference = true,
                    noPlaintextFramePersistence = true,
                ),
                // 空链 -> 服务端会回 requiresReattest=true。
                // 如实留空：本阶段**不**实现 attestation（需真实 TEE 样本）。
                attestationChain = ByteArray(0),
                cryptoProof = signer(payload),
            )
            val out = DataOutputStream(s.getOutputStream())
            val b = WireCodec.encodeRequest(req).toByteArray(Charsets.UTF_8)
            out.writeInt(b.size); out.write(b); out.flush()
            val input = DataInputStream(s.getInputStream())
            val len = input.readInt()
            require(len in 1..(64 * 1024)) { "帧长非法：$len" }
            val buf = ByteArray(len); input.readFully(buf)
            val text = String(buf, Charsets.UTF_8)
            WireCodec.decodeRejection(text)?.let { (code, name) ->
                throw HandshakeRejected(
                    com.example.dissleepycat.core.framework.Err.entries.first { it.code == code },
                    "对端拒绝 $code/$name",
                )
            }
            // 通道绑定三输入逐字节核对：客户端用**自己算的** exporter 重算，
            // 若与服务端返回的不一致，说明 TLS 会话或编码有问题。
            val resp = WireCodec.decodeResponse(text)
            val local = com.example.dissleepycat.core.identity.ChannelBinding.compute(
                req.clientNonce, resp.serverNonce, exporter,
            )
            require(local.contentEquals(resp.channelBinding)) {
                "通道绑定不一致：本地重算=${local.toHex16()} 服务端返回=${resp.channelBinding.toHex16()}"
            }
            return text
        }
    }

    private fun ByteArray.toHex16(): String = joinToString("") { "%02x".format(it) }.take(16)
}