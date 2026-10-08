package com.example.dissleepycat.server

import com.example.dissleepycat.server.identity.ChannelBinding
import com.example.dissleepycat.server.identity.DeviceIdentity
import com.example.dissleepycat.server.identity.ReplayGuard
import com.example.dissleepycat.server.identity.SealedBlobCodec
import com.example.dissleepycat.server.identity.WriteAuthorizationIssuer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PROJECT-003 §7 验收：防重放、身份、密封、写入授权。
 *
 * ## 关于 TEE 依赖项的诚实说明
 *
 * 本仓库 `server` 是 **JVM** 模块，无 TEE/StrongBox API。因此
 * ADR-005 §决策 1 的"TEE 内不可导出密钥"路径在本模块**无法实现**，
 * 已按 ADR-005 §5.1.4 走降级：软件密钥 + `maySignAccountLevel == false`。
 * 实机 TEE 路径归 Android 侧（`app/androidApp`），本报告标为 **SKIPPED（需 Android 硬件）**。
 */
class SecurityCoreTest {

    // ---- 防重放三层（ADR-005 §5.4）----

    @Test
    fun testReplayGuardRejectsTimestampOutsideWindow() {
        val g = ReplayGuard()
        val node = "node-a"
        val now = 1_000_000L
        // 窗口内通过
        assertNull(g.verify(node, now - 30_000, g.newNonce(), 1, now))
        // 超窗拒绝
        val late = g.verify(node, now - 120_000, g.newNonce(), 2, now)
        assertNotNull(late)
        assertEquals(ReplayGuard.ErrorCode.TIMESTAMP_OUT_OF_WINDOW, late.code)
    }

    @Test
    fun testReplayGuardRejectsNonceReuse() {
        val g = ReplayGuard()
        val now = 2_000_000L
        val nonce = g.newNonce()
        assertNull(g.verify("node-a", now, nonce, 1, now))
        val reused = g.verify("node-a", now + 1, nonce, 2, now + 1)
        assertNotNull(reused)
        assertEquals(ReplayGuard.ErrorCode.NONCE_REUSED, reused.code)
    }

    @Test
    fun testReplayGuardRejectsCounterRegression() {
        val g = ReplayGuard()
        val now = 3_000_000L
        assertNull(g.verify("node-a", now, g.newNonce(), 10, now))
        val back = g.verify("node-a", now + 1, g.newNonce(), 10, now + 1)
        assertNotNull(back)
        assertEquals(ReplayGuard.ErrorCode.COUNTER_REGRESSION, back.code)
        val lower = g.verify("node-a", now + 2, g.newNonce(), 5, now + 2)
        assertNotNull(lower)
        assertEquals(ReplayGuard.ErrorCode.COUNTER_REGRESSION, lower.code)
    }

    @Test
    fun testReplayGuardRejectsShortNonce() {
        val g = ReplayGuard()
        val r = g.verify("node-a", 0L, ByteArray(8), 1, 0L)
        assertNotNull(r)
        assertEquals(ReplayGuard.ErrorCode.NONCE_TOO_SHORT, r.code)
    }

    @Test
    fun testReplayGuardEnforcesFrozenWindowAndNonceMinimum() {
        assertEquals(60_000L, ReplayGuard.TIMESTAMP_WINDOW_MS, "重放窗口必须恰为 ±60000ms（冻结）")
        assertEquals(16, ReplayGuard.MIN_NONCE_BYTES, "nonce 下限必须恰为 16 字节（冻结）")
        val generated = ReplayGuard().newNonce()
        assertTrue(generated.size >= ReplayGuard.MIN_NONCE_BYTES)
    }

    @Test
    fun testReplayGuardStateIsPerNode() {
        val g = ReplayGuard()
        val now = 4_000_000L
        // node-a 的 counter 已到 5，不应影响 node-b
        assertNull(g.verify("node-a", now, g.newNonce(), 5, now))
        assertNull(g.verify("node-b", now, g.newNonce(), 1, now))
        val (hw, _) = g.stateOf("node-a").snapshot()
        assertEquals(5, hw)
    }

    // ---- 身份（ADR-005 §5.1）----

    @Test
    fun testNodeIdDerivedFromPublicKeyAndForbiddenSources() {
        val a = DeviceIdentity.createSoftwareIdentity()
        val b = DeviceIdentity.createSoftwareIdentity()
        // node_id 由公钥派生 -> 不同密钥不同 node_id
        assertTrue(a.nodeId.startsWith("dsn:"), "node_id 必须带 dsn: 前缀")
        assertEquals(4 + 32, a.nodeId.length, "node_id = \"dsn:\" (4) + 16 字节 hex (32)")
        assertTrue(a.nodeId != b.nodeId)
        // 可复现
        assertEquals(a.nodeId, DeviceIdentity.deriveNodeId(a.publicKey))
        // 禁止的标识来源
        for (forbidden in listOf("android_id", "serial", "mac", "imei")) {
            assertFalse(a.nodeId.contains(forbidden), "node_id 不得含 '$forbidden'")
        }
    }

    @Test
    fun testSoftwareIdentityMayNotSignAccountLevel() {
        val id = DeviceIdentity.createSoftwareIdentity()
        // ADR-005 §5.1.4: 无 TEE 的节点不得担任账户级签名者（风险 R-01）
        assertFalse(id.hasTee, "软件密钥身份必须标记 hasTee=false")
        assertFalse(id.maySignAccountLevel, "无 TEE 节点不得任账户级签名者")
    }

    @Test
    fun testIdentitySignatureRoundTrip() {
        val id = DeviceIdentity.createSoftwareIdentity()
        val data = "attestation-chain-bytes".toByteArray()
        val sig = id.sign(data)
        val verifier = java.security.Signature.getInstance(
            DeviceIdentity.signatureAlgorithm(id.algorithm),
        )
        verifier.initVerify(id.publicKey)
        verifier.update(data)
        assertTrue(verifier.verify(sig), "签名必须可验证")
        // 篡改后必须失败
        val verifier2 = java.security.Signature.getInstance(
            DeviceIdentity.signatureAlgorithm(id.algorithm),
        )
        verifier2.initVerify(id.publicKey)
        verifier2.update("tampered".toByteArray())
        assertFalse(verifier2.verify(sig), "被篡改的数据不得通过验签")
    }

    // ---- 通道绑定（ADR-005 §5.2.4）----

    @Test
    fun testChannelBindingIsPerChannelAndRequiresAllInputs() {
        val c1 = ChannelBinding.compute(byteArrayOf(1, 2, 3), byteArrayOf(4, 5), byteArrayOf(9, 9))
        val c2 = ChannelBinding.compute(byteArrayOf(1, 2, 3), byteArrayOf(4, 5), byteArrayOf(9, 9))
        val c3 = ChannelBinding.compute(byteArrayOf(1, 2, 3), byteArrayOf(4, 6), byteArrayOf(9, 9))
        assertContentEquals(c1, c2, "相同输入必须产生相同绑定")
        assertTrue(!c1.contentEquals(c3), "server nonce 不同 -> 绑定必须不同")
        assertEquals(32, c1.size)
    }

    // ---- 密封（ADR-005 §5.3 T2）----

    @Test
    fun testSealedBlobRoundTrip() {
        val codec = SealedBlobCodec()
        val kek = ByteArray(32) { (it + 1).toByte() }
        val plaintext = "biometric-template-bytes".toByteArray()
        val sealed = codec.seal(plaintext, kek, "STORE_TEMPLATE", "acct-1", 7)
        assertEquals("AES-256-GCM", sealed.sealAlg)
        assertEquals(12, sealed.blobNonce.size)
        assertEquals(12, sealed.dekNonce.size)
        assertContentEquals(plaintext, codec.unseal(sealed, kek))
        // 密文不得等于明文
        assertFalse(sealed.ciphertext.contentEquals(plaintext), "密文不得等于明文")
    }

    @Test
    fun testSealedBlobRejectsWrongAad() {
        val codec = SealedBlobCodec()
        val kek = ByteArray(32) { (it + 1).toByte() }
        val sealed = codec.seal("payload".toByteArray(), kek, "STORE_TEMPLATE", "acct-1", 1)
        // 重新贴标签（AAD 不匹配）必须失败
        val relabeled = SealedBlobCodec.Sealed(
            sealed.sealAlg, sealed.wrappedDek, sealed.dekNonce,
            sealed.blobNonce, sealed.ciphertext,
            "STORE_TEMPLATE|acct-9|1".toByteArray(), // 篡改 owner
        )
        var failed = false
        try { codec.unseal(relabeled, kek) } catch (e: Exception) { failed = true }
        assertTrue(failed, "AAD 不匹配必须解密失败（防密块重新贴标签）")
    }

    @Test
    fun testSealedBlobRejectsWrongKek() {
        val codec = SealedBlobCodec()
        val kek = ByteArray(32) { (it + 1).toByte() }
        val sealed = codec.seal("payload".toByteArray(), kek, "STORE_TEMPLATE", "acct-1", 1)
        var failed = false
        try { codec.unseal(sealed, ByteArray(32) { (it + 9).toByte() }) } catch (e: Exception) { failed = true }
        assertTrue(failed, "错误 KEK 必须解密失败")
    }

    @Test
    fun testSealedBlobIsNonDeterministic() {
        val codec = SealedBlobCodec()
        val kek = ByteArray(32) { (it + 1).toByte() }
        val a = codec.seal("same".toByteArray(), kek, "STORE_TEMPLATE", "acct", 1)
        val b = codec.seal("same".toByteArray(), kek, "STORE_TEMPLATE", "acct", 1)
        assertFalse(a.ciphertext.contentEquals(b.ciphertext), "随机 DEK + nonce -> 两次密封密文应不同")
        assertContentEquals(codec.unseal(a, kek), codec.unseal(b, kek))
    }

    // ---- 写入授权（ADR-006 T5 / 无静默写账户）----

    @Test
    fun testWriteAuthorizationRoundTrip() {
        val issuer = DeviceIdentity.createSoftwareIdentity()
        val auth = WriteAuthorizationIssuer.issue(
            traceId = "trace-abc",
            scopes = listOf(WriteAuthorizationIssuer.SCOPE_APPEND),
            issuer = issuer,
            nowUnixMs = 1_000L,
        )
        assertNull(WriteAuthorizationIssuer.verify(auth, issuer, 1_500L), "有效期内必须通过")
        // 有效期外拒绝
        assertNotNull(WriteAuthorizationIssuer.verify(auth, issuer, 99_999L))
    }

    @Test
    fun testWriteAuthorizationRejectsTamperedToken() {
        val issuer = DeviceIdentity.createSoftwareIdentity()
        val auth = WriteAuthorizationIssuer.issue(
            "trace-abc", listOf(WriteAuthorizationIssuer.SCOPE_APPEND), issuer, 1_000L,
        )
        val tampered = WriteAuthorizationIssuer.Authorization(
            auth.traceId,
            ByteArray(32),               // token 被替换
            auth.signature,
            auth.issuedAtUnixMs,
            auth.expiresAtUnixMs,
            auth.scopes,
        )
        assertNotNull(WriteAuthorizationIssuer.verify(tampered, issuer, 1_100L), "被篡改的授权必须拒绝")
    }

    @Test
    fun testWriteAuthorizationRejectsScopeEscalation() {
        val issuer = DeviceIdentity.createSoftwareIdentity()
        val auth = WriteAuthorizationIssuer.issue(
            "trace-abc", listOf(WriteAuthorizationIssuer.SCOPE_APPEND), issuer, 1_000L,
        )
        // 提权：签名覆盖 scopes，扩权后签名不再匹配
        val escalated = WriteAuthorizationIssuer.Authorization(
            auth.traceId, auth.token, auth.signature, auth.issuedAtUnixMs,
            auth.expiresAtUnixMs,
            listOf(WriteAuthorizationIssuer.SCOPE_APPEND, WriteAuthorizationIssuer.SCOPE_ACCOUNT_LEDGER),
        )
        assertNotNull(
            WriteAuthorizationIssuer.verify(escalated, issuer, 1_100L),
            "扩权后的授权必须验签失败（模块不得自行扩权，ADR-010 M6）",
        )
    }

    @Test
    fun testWriteAuthorizationRequiresTraceId() {
        val issuer = DeviceIdentity.createSoftwareIdentity()
        var failed = false
        try {
            WriteAuthorizationIssuer.issue("", listOf("ledger.append"), issuer, 0L)
        } catch (e: IllegalArgumentException) { failed = true }
        assertTrue(failed, "trace_id 为空必须拒绝（ADR-002 F-08）")
    }

    @Test
    fun testWriteAuthorizationRejectsEmptyScopes() {
        val issuer = DeviceIdentity.createSoftwareIdentity()
        var failed = false
        try {
            WriteAuthorizationIssuer.issue("trace", emptyList(), issuer, 0L)
        } catch (e: IllegalArgumentException) { failed = true }
        assertTrue(failed, "空 scope 集合必须拒绝")
    }
}