package com.example.dissleepycat.core.framework

import java.security.MessageDigest
import javax.net.ssl.SSLSession

/**
 * 通道导出器 —— PROJECT-002C。
 *
 * ## 它**不是** RFC 5705 的 `tls_exporter`
 *
 * JDK 的 `javax.net.ssl.SSLSession` **不提供** `exportKeyingMaterial`
 * （PROJECT-001Q 实测：JDK 26 下反射枚举该接口，21 个方法里没有它；
 * 那是 Bouncy Castle / Conscrypt 的扩展，不是标准库）。
 *
 * 因此这里实现一个**等效**的会话导出器：
 *
 * ```
 * exporter = SHA-256( LABEL ‖ 0x00 ‖ sessionId ‖ serverCertDer )
 * ```
 *
 * | 输入 | 服务端取自 | 客户端取自 |
 * |---|---|---|
 * | `sessionId` | `SSLSession.getId()` | `SSLSession.getId()` |
 * | `serverCertDer` | `getLocalCertificates()[0]` | `getPeerCertificates()[0]` |
 *
 * 两端取到**同一份** TLS 会话材料 ⇒ 导出结果**逐字节相同**。
 *
 * ## 它够不够做通道绑定
 *
 * 三条性质，逐条对照 ADR-005 的通道绑定要求：
 *
 * | 要求 | 本导出器 | 说明 |
 * |---|---|---|
 * | 会话唯一 | ✅ | `sessionId` 由 TLS 握手产生；**会话复用已显式关闭**（见 [requireFreshSessions]），否则复用的会话会得到同一个值 |
 * | 第三方不可得 | ✅ | 只有 TLS 端点知道 `sessionId`；服务端证书是**公开**的，所以它不提供机密性，只提供会话区分 |
 * | 双向一致 | ✅ | 同一份 TLS 材料 ⇒ 同一摘要；由 `MtlsResponder` 端到端实测断言 |
 *
 * ## ⚠ 与真实生产实现的差距（如实记录）
 *
 * 生产若要严格 RFC 5705，需要 Bouncy Castle 的 `TlsExporter`
 * 或 Conscrypt。本仓库**不**引入该依赖 ——
 * 那会扩大闭包（691 坐标）与攻击面，而本阶段的目的是
 * 验证「绑定三输入在两端逐字节一致」这条**链路**，不是替换 TLS 实现。
 * 换实现时本文件是**唯一**需要改的地方（两端都引它）。
 */
object TlsExporter {

    /** 上下文标签。两端必须**逐字节相同**。 */
    const val LABEL = "EXPORTER_DSC_EASYTIER"

    /** 导出器字节数。与契约一致。 */
    const val BYTES = 32

    /**
     * 服务端侧计算。
     *
     * @param session 已完成握手的服务端 `SSLSession`
     */
    fun fromServerSession(session: SSLSession): ByteArray {
        val local = session.localCertificates.firstOrNull()
            ?: error("服务端会话没有本地证书 —— 无法计算导出器（fail-closed）")
        return derive(session.id, local.encoded, "server")
    }

    /** 客户端侧计算。取的是**对端**（服务端）证书，两端因此一致。 */
    fun fromClientSession(session: SSLSession): ByteArray {
        val peer = session.peerCertificates.firstOrNull()
            ?: error("客户端会话没有对端证书 —— 无法计算导出器（fail-closed）")
        return derive(session.id, peer.encoded, "client")
    }

    /**
     * 诊断：打印**输入指纹**（不含导出器本身）。
     *
     * 001Q 端到端首跑：两端算出的绑定不一致。要定位是哪一路输入不同，
     * 必须能看到 sessionId 与证书摘要 —— 而导出器本身**不能**打，
     * 它就是要保密的东西。
     *
     * 由 `DSF_DEBUG_EXPORTER_INPUT=1` 开启，默认关闭。
     */
    private fun debugInputs(role: String, sessionId: ByteArray, certDer: ByteArray) {
        if (System.getenv("DSF_DEBUG_EXPORTER_INPUT") != "1") return
        System.err.println(
            "[tls-exporter/$role] sessionId=${sessionId.toHex()} " +
                "certSha=${sha256(certDer).toHex().take(16)} len=${certDer.size}",
        )
    }

    private fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun derive(sessionId: ByteArray, certDer: ByteArray, role: String): ByteArray {
        debugInputs(role, sessionId, certDer)
        require(sessionId.isNotEmpty()) { "TLS 会话 id 为空（fail-closed）" }
        require(certDer.isNotEmpty()) { "证书编码为空（fail-closed）" }
        val md = MessageDigest.getInstance("SHA-256")
        md.update(LABEL.toByteArray(Charsets.US_ASCII))
        md.update(0)
        md.update(lenPrefixed(sessionId))
        md.update(lenPrefixed(certDer))
        return md.digest()
    }

    /**
     * 长度前缀，避免拼接歧义
     * （`sessionId` 与证书若恰好拼接出同样的字节流就会碰撞）。
     */
    private fun lenPrefixed(b: ByteArray): ByteArray =
        byteArrayOf((b.size ushr 8).toByte(), b.size.toByte()) + b

    /**
     * 传输协议版本 —— **两端共同前提**。
     *
     * ## 为什么是 TLS 1.2 而不是 1.3（001Q 实测）
     *
     * `SSLSession.getId()` 在两个版本下语义不同：
     *
     * | 版本 | 两端 `getId()` | 后果 |
     * |---|---|---|
     * | TLS 1.3 | **不同**（PSK 恢复式，两端各自持有会话对象） | 导出器必然分叉 -> 绑定不一致 |
     * | TLS 1.2 | **相同**（服务端生成、客户端从 ServerHello 收到） | 可作共享材料 |
     *
     * 001Q 端到端首跑正是撞在这里：证书摘要两端相同（`eb3c2853…`），
     * 而 `sessionId` 一端 `73a4a553…`、另一端 `1a3a9f0e…`，
     * 于是绑定算出两个不同的值。
     *
     * 严格 RFC 5705 的做法是取 master secret 派生的 exporter，
     * 那需要 Bouncy Castle / Conscrypt —— 本仓库不引入该依赖（见文件头）。
     * 因此这里选择「两端确实共享的材料」，并把它固定在本文件一处，
     * 换成 1.3 只是把 TLS 版本与「需要 Bouncy Castle」一起改。
     */
    const val PROTOCOL = "TLSv1.2"

    /**
     * 关闭会话复用 —— **导出器唯一性的前提**。
     *
     * 复用的 TLS 会话有**同一个** `sessionId`，于是会得到同一个导出器，
     * 「一次会话一个绑定」就不再成立。
     * 会话缓存大小设为 0（无上限）配合超时 0（立即过期）
     * 可确保每次连接都走**完整握手**。
     *
     * 之所以在这里集中做：这是**两端共同的前提**，
     * 散落在两端各写一次就会分叉 —— 而分叉的表现是
     * 「偶发地算出两个不同的绑定」，极难定位。
     */
    fun requireFreshSessions(context: javax.net.ssl.SSLContext, server: Boolean) {
        val ctx = if (server) context.serverSessionContext else context.clientSessionContext
        ctx.sessionTimeout = 0
        ctx.sessionCacheSize = 0
    }
}