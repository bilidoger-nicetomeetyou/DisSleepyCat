package com.example.dissleepycat.server

import com.example.dissleepycat.core.framework.ApiVer
import com.example.dissleepycat.core.framework.Err
import com.example.dissleepycat.core.framework.FrontendCapability
import com.example.dissleepycat.core.framework.FrontendTransport
import com.example.dissleepycat.core.framework.HandshakeEngine
import com.example.dissleepycat.core.framework.HandshakeRejected
import com.example.dissleepycat.core.framework.HandshakeRequest
import com.example.dissleepycat.core.framework.HandshakeResponse
import com.example.dissleepycat.core.framework.Meta
import com.example.dissleepycat.core.framework.SurfaceDeclaration
import com.example.dissleepycat.core.framework.VirtualIpDeriver
import com.example.dissleepycat.core.framework.WireCodec
import com.example.dissleepycat.core.identity.ChannelBinding
import com.example.dissleepycat.core.identity.DeviceIdentity
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PROJECT-002C：`WireCodec` 与通道绑定的测试。
 *
 * ## 为什么编解码也要测
 *
 * 编解码若在两端各写一份，就是**第二个 oracle**：字段顺序或字节编码
 * 稍有分叉，表现就是「握手莫名失败」，极难定位。
 * 本类把它与 [HandshakeEngine] 一起钉住，让两端**只有一种可能的行为**。
 */
class WireCodecAndBindingTest {

    private fun identity(seed: Byte): DeviceIdentity {
        val kp = java.security.KeyPairGenerator.getInstance("EC").apply {
            initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        }.genKeyPair()
        return DeviceIdentity(
            nodeId = DeviceIdentity.deriveNodeId(kp.public),
            publicKey = kp.public,
            privateKey = kp.private as java.security.interfaces.ECPrivateKey,
            hasTee = seed.toInt() != 0,
            algorithm = "secp256r1",
        )
    }

    private fun request(id: DeviceIdentity, nonce: ByteArray = ByteArray(32) { (it + 1).toByte() }) =
        HandshakeRequest(
            meta = Meta(
                traceId = "t-1", originNodeId = id.nodeId,
                tsUnixMs = 1_700_000_000_000, counter = 7, nonce = ByteArray(16) { 0x11 },
            ),
            clientApi = ApiVer(1, 0),
            clientBuild = "PROJECT-001Q",
            clientNonce = nonce,
            surface = SurfaceDeclaration(
                capabilities = setOf(FrontendCapability.entries.first()),
                transport = setOf(FrontendTransport.entries.first()),
                noLocalInference = true,
                noPlaintextFramePersistence = true,
            ),
            attestationChain = ByteArray(0),
            cryptoProof = ByteArray(70) { 0x22 },
        )

    // --- 往返 ---------------------------------------------------------------

    @Test
    fun requestRoundTripIsExact() {
        val id = identity(1)
        val original = request(id)
        val decoded = WireCodec.decodeRequest(WireCodec.encodeRequest(original))
        assertEquals(original, decoded, "请求编解码往返必须逐字段相等")
        assertContentEquals(original.clientNonce, decoded.clientNonce)
        assertContentEquals(original.attestationChain, decoded.attestationChain)
    }

    @Test
    fun responseRoundTripIsExact() {
        val original = HandshakeResponse(
            acceptedApi = ApiVer(1, 0), minSupportedApi = ApiVer(1, 0),
            serverNonce = ByteArray(32) { 0x33 },
            channelBinding = ByteArray(32) { 0x44 },
            assignedNodeId = "dsn:abc", assignedVirtualIpv4 = "10.144.144.9",
            requiresReattest = true,
            enforcedRules = listOf("a", "b", "c"),
        )
        assertEquals(original, WireCodec.decodeResponse(WireCodec.encodeResponse(original)))
    }

    @Test
    fun emptyByteArraySurvivesRoundTrip() {
        // attestationChain 常态为空（001Q 不实现 attestation）。
        // 若空数组与「缺字段」分不清，线上会表现为间歇性的解析失败。
        val id = identity(1)
        val text = WireCodec.encodeRequest(request(id))
        assertTrue(text.contains("attestation="), "空数组必须编成一个显式空值")
        assertEquals(0, WireCodec.decodeRequest(text).attestationChain.size)
    }

    // --- fail-closed ---------------------------------------------------------

    @Test
    fun unknownFieldIsRejected() {
        val id = identity(1)
        val text = WireCodec.encodeRequest(request(id)) + "surprise=v=1\n"
        val e = assertFailsWith<IllegalArgumentException> { WireCodec.decodeRequest(text) }
        assertTrue(e.message!!.contains("多余"), "应指出多余字段，实为：${e.message}")
    }

    @Test
    fun missingFieldIsRejected() {
        val id = identity(1)
        val text = WireCodec.encodeRequest(request(id))
            .lines().filterNot { it.startsWith("clientNonce=") }.joinToString("\n")
        assertFailsWith<IllegalArgumentException> { WireCodec.decodeRequest(text) }
    }

    @Test
    fun duplicateFieldIsRejected() {
        val id = identity(1)
        val text = WireCodec.encodeRequest(request(id)) + "v=1\n"
        assertFailsWith<IllegalArgumentException> { WireCodec.decodeRequest(text) }
    }

    @Test
    fun unknownCapabilityWireNameIsRejected() {
        val id = identity(1)
        val text = WireCodec.encodeRequest(request(id)).replace(
            "caps=${FrontendCapability.entries.first().wireName}", "caps=NOT_A_CAPABILITY",
        )
        assertFailsWith<IllegalArgumentException> { WireCodec.decodeRequest(text) }
    }

    // --- 拒绝码 --------------------------------------------------------------

    @Test
    fun everyRejectionCodeSurvivesRoundTrip() {
        for (e in Err.entries) {
            val decoded = assertNotNull(WireCodec.decodeRejection(WireCodec.encodeRejection(e, "细节")))
            assertEquals(e.code, decoded.first, "${e.name} 的拒绝码编号必须逐字节保持")
            assertEquals(e.name, decoded.second)
        }
    }

    @Test
    fun successResponseIsNotMistakenForRejection() {
        // 001Q 端到端首跑踩到：原实现无条件读 `rejected` 字段，
        // 于是收到**成功**响应时抛「缺字段」，把成功报成解析失败。
        val ok = WireCodec.encodeResponse(
            HandshakeResponse(
                ApiVer(1, 0), ApiVer(1, 0), ByteArray(32), ByteArray(32),
                "dsn:x", "10.144.144.5", true, emptyList(),
            ),
        )
        assertNull(WireCodec.decodeRejection(ok), "成功响应不得被当成拒绝")
    }

    // --- 通道绑定（三输入逐字节）--------------------------------------------

    @Test
    fun bindingIsExactlyThreeInputsInOrder() {
        // 契约：SHA-256(clientNonce ‖ serverNonce ‖ tlsExporter)，顺序固定。
        val cn = ByteArray(32) { 0x01 }
        val sn = ByteArray(32) { 0x02 }
        val ex = ByteArray(32) { 0x03 }
        val expected = java.security.MessageDigest.getInstance("SHA-256").apply {
            update(cn); update(sn); update(ex)
        }.digest()
        assertContentEquals(expected, ChannelBinding.compute(cn, sn, ex))
        // 顺序变了必须得到不同结果 —— 否则「顺序」这条约束其实没被守住。
        assertTrue(!ChannelBinding.compute(cn, sn, ex).contentEquals(ChannelBinding.compute(sn, cn, ex)))
    }

    @Test
    fun bindingRejectsEmptyInputs() {
        // 空 exporter 必须拒（001M 的 ERR_INTERNAL_INVARIANT 场景）。
        assertFailsWith<IllegalArgumentException> {
            ChannelBinding.compute(ByteArray(32), ByteArray(32), ByteArray(0))
        }
    }

    @Test
    fun serverBindingMatchesClientRecomputation() {
        // 001Q 端到端实测过的断言：客户端用**自己算的** exporter 重算，
        // 必须与服务端返回的绑定逐字节相同。TLS 1.3 下 sessionId 两端不同
        // 会让这条失败 —— 那正是 001Q 切到 TLS 1.2 的原因。
        val id = identity(1)
        val engine = HandshakeEngine(
            trustedNodeIds = setOf(id.nodeId),
            serverIdentity = identity(2),
            virtualIpDeriver = { VirtualIpDeriver.derive(it) },
        )
        val req = request(id)
        val exporter = ByteArray(32) { (it + 7).toByte() }
        val resp = engine.handshake(req, exporter)
        assertContentEquals(
            ChannelBinding.compute(req.clientNonce, resp.serverNonce, exporter),
            resp.channelBinding,
            "服务端返回的绑定必须等于三输入重算值",
        )
    }

    @Test
    fun assignedVirtualIpv4IsDerivedFromOriginNodeId() {
        val id = identity(1)
        val engine = HandshakeEngine(
            trustedNodeIds = setOf(id.nodeId),
            serverIdentity = identity(2),
            virtualIpDeriver = { VirtualIpDeriver.derive(it) },
        )
        val resp = engine.handshake(request(id), ByteArray(32) { 9 })
        assertEquals(VirtualIpDeriver.derive(id.nodeId), resp.assignedVirtualIpv4)
        assertTrue(
            resp.assignedVirtualIpv4.startsWith("10.144.144."),
            "虚拟 IP 必须落在冻结网段，实为 ${resp.assignedVirtualIpv4}",
        )
    }

    @Test
    fun emptyAttestationYieldsRequiresReattestNotRejection() {
        // 001Q 不实现 attestation 链验证，但**如实**要求重出示，
        // 而不是放行 —— 那是契约第 4 步的既定行为。
        val id = identity(1)
        val engine = HandshakeEngine(
            trustedNodeIds = setOf(id.nodeId),
            serverIdentity = identity(2),
            virtualIpDeriver = { VirtualIpDeriver.derive(it) },
        )
        assertTrue(engine.handshake(request(id), ByteArray(32) { 5 }).requiresReattest)
    }

    @Test
    fun untrustedOriginIsRejectedWithFrozenCode() {
        val engine = HandshakeEngine(
            trustedNodeIds = setOf("dsn:someone-else"),
            serverIdentity = identity(2),
            virtualIpDeriver = { VirtualIpDeriver.derive(it) },
        )
        val e = assertFailsWith<HandshakeRejected> {
            engine.handshake(request(identity(1)), ByteArray(32) { 5 })
        }
        assertEquals(Err.ERR_SUBJECT_NOT_TRUSTED, e.err, "拒绝码必须是冻结编号，不得新造")
    }
}