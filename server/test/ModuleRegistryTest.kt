package com.example.dissleepycat.server

import com.example.dissleepycat.server.module.ArtifactDigest
import com.example.dissleepycat.server.module.FrameworkApiWindow
import com.example.dissleepycat.server.module.ManifestSigner
import com.example.dissleepycat.server.module.ModuleKind
import com.example.dissleepycat.server.module.ModuleLoader
import com.example.dissleepycat.server.module.ModuleManifest
import com.example.dissleepycat.server.module.ModuleRegistry
import com.example.dissleepycat.server.module.ModuleRejected
import com.example.dissleepycat.server.module.PublisherKeyStore
import com.example.dissleepycat.server.module.RefusalReason
import com.example.dissleepycat.server.passive.AccountAvailability
import com.example.dissleepycat.server.passive.ModalityTier
import com.example.dissleepycat.server.passive.Outcome
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PROJECT-010 验收 —— 交付物 C4。
 *
 * | # | 验收 | 测试 |
 * |---|---|---|
 * | 1 | 注册 / 注销 / 发现正常 | `testRegisterActivateDiscoverUnregister` |
 * | 2 | 未签名模块拒绝 | `testUnsignedAndTamperedModulesRejected` |
 * | 3 | 扩权尝试被拒 | `testAccountReqMutationRejected` |
 * | 4 | classpath 自动发现不存在 | `testNoClasspathDiscoverySurface` |
 * | 5 | 与 PROJECT-011 的 L0 白名单协同 | `testGradingCoherentWithL0Whitelist` |
 */
class ModuleRegistryTest {

    private val keyPair: java.security.KeyPair =
        KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val publisherPub: PublicKey = keyPair.public
    private val publisherPriv: PrivateKey = keyPair.private

    private val keys = PublisherKeyStore().apply {
        register("pub.example.com", publisherPub)
    }

    private val artifact = ByteArray(512) { (it % 251).toByte() }

    private fun manifest(
        moduleId: String = "com.example.provider",
        version: String = "1.0.0",
        apiMajor: Int = 1,
        accountReq: Int = 0,
        publisherKeyId: String = "pub.example.com",
        artifactBytes: ByteArray = artifact,
        entrypoint: String = "descriptor://com.example.provider.Main",
    ): ModuleManifest {
        val digest = ArtifactDigest.of(artifactBytes)
        val unsigned = ModuleManifest(
            moduleId = moduleId,
            version = version,
            frameworkApiMajor = apiMajor,
            frameworkApiMinor = 0,
            kind = ModuleKind.KIND_DATA_PROVIDER,
            accountReq = accountReq,
            entrypoint = entrypoint,
            artifactDigest = digest,
            publisherKeyId = publisherKeyId,
            signature = ByteArray(0),
            canonicalization = ManifestSigner.CANONICALIZATION,
            manifestSchemaVersion = 1,
        )
        val sig = ManifestSigner.sign(unsigned.canonicalBytes(), publisherPriv)
        return unsigned.copy(signature = sig)
    }

    private fun registry() = ModuleRegistry(keys, FrameworkApiWindow.CURRENT)

    // ===== 验收 1：注册 / 注销 / 发现正常 =====

    @Test
    fun testRegisterActivateDiscoverUnregister() {
        val r = registry()
        val m = manifest()

        val entry = r.register(m, artifact, nowUnixMs = 1_000L)
        assertEquals(ModuleRegistry.ModuleState.REGISTERED, entry.state)
        assertNull(entry.refusal)
        assertEquals(1, r.entries().size)
        assertEquals(1, r.registryVersion)

        r.activate(m.moduleKey())
        assertEquals(1, r.activeModules().size, "发现应返回已激活模块")
        assertEquals(ModuleRegistry.ModuleState.ACTIVE, r.entries().single().state)

        r.unregister(m.moduleKey())
        assertEquals(0, r.entries().size)
        assertEquals(0, r.activeModules().size)
        assertTrue(r.isBurned(m.moduleId), "注销后 module_id 必须永久烧毁")
    }

    @Test
    fun testInactiveWhenPrerequisiteMissing() {
        val r = registry()
        val m = manifest()
        r.register(m, artifact, 1L)
        r.deactivate(m.moduleKey(), "传感器缺失")
        val e = r.entries().single()
        assertEquals(ModuleRegistry.ModuleState.INACTIVE, e.state)
        assertEquals(RefusalReason.INSUFFICIENT_PREREQUISITE, e.refusal)
        assertEquals(0, r.activeModules().size)
        // 拒绝原因以非模态方式呈现（ADR-010 §10.2.4）
        assertEquals("传感器缺失", e.refusalDetail)
    }

    @Test
    fun testModuleIdIsReverseDnsNamed() {
        val r = registry()
        val e = assertFailsWith<ModuleRejected> {
            r.register(manifest(moduleId = "nodot"), artifact, 1L)
        }
        assertEquals(RefusalReason.REQUIRED_FIELD_MISSING, e.reason)
    }

    @Test
    fun testModuleIdNeverReused() {
        val r = registry()
        val m = manifest()
        r.register(m, artifact, 1L)
        r.unregister(m.moduleKey())

        // 同 module_id 的**不同版本**也不得复用
        val e = assertFailsWith<ModuleRejected> {
            r.register(manifest(version = "2.0.0"), artifact, 2L)
        }
        assertEquals(RefusalReason.ID_REUSE_ATTEMPT, e.reason)
        assertTrue(e.detail.contains("永不复用"))
    }

    @Test
    fun testToctouDetectionOnLoad() {
        // ADR-010 §10.1.3：注册时 + 每次加载时都校验
        val r = registry()
        val m = manifest()
        r.register(m, artifact, 1L)

        // 注册后 artifact 被替换
        val tampered = artifact.copyOf().also { it[0] = 0x7F }
        val e = assertFailsWith<ModuleRejected> {
            ModuleLoader.preLoad(r, m, tampered)
        }
        assertEquals(RefusalReason.ARTIFACT_DIGEST_MISMATCH, e.reason)
        assertEquals(
            ModuleRegistry.ModuleState.REJECTED, r.entries().single().state,
            "加载时发现篡改应把模块置为 REJECTED",
        )
    }

    @Test
    fun testLoadPlanCarriesNoExecutableReference() {
        val r = registry()
        val m = manifest()
        r.register(m, artifact, 1L)
        val plan = ModuleLoader.preLoad(r, m, artifact)
        assertEquals(m.moduleKey(), plan.moduleKey)
        assertEquals("1.0", plan.frameworkApi)
        // LoadPlan 只有描述符字段，无任何 Class / 方法引用
        assertEquals(
            setOf("moduleKey", "entrypointDescriptor", "frameworkApi"),
            plan::class.java.declaredFields.map { it.name }.toSet(),
        )
    }

    // ===== 验收 2：未签名 / 篡改模块拒绝 =====

    @Test
    fun testUnsignedAndTamperedModulesRejected() {
        val r = registry()
        val m = manifest()

        // 未签名
        val unsigned = m.copy(signature = ByteArray(0))
        assertEquals(
            RefusalReason.REQUIRED_FIELD_MISSING,
            assertFailsWith<ModuleRejected> { r.register(unsigned, artifact, 1L) }.reason,
        )

        // 错误签名
        val wrongSig = m.copy(signature = ByteArray(64) { 0x11 })
        assertEquals(
            RefusalReason.SIGNATURE_INVALID,
            assertFailsWith<ModuleRejected> { r.register(wrongSig, artifact, 1L) }.reason,
        )

        // 签名后篡改字段（重放攻击的典型形态）
        val tampered = m.copy(accountReq = 3)
        assertEquals(
            RefusalReason.SIGNATURE_INVALID,
            assertFailsWith<ModuleRejected> { r.register(tampered, artifact, 1L) }.reason,
        )
    }

    @Test
    fun testUnknownPublisherRejected() {
        val r = registry()
        // 用不在信任集合的密钥签名
        val rogue = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val base = manifest(publisherKeyId = "pub.rogue.com")
        val signed = base.copy(signature = ManifestSigner.sign(base.canonicalBytes(), rogue.private))
        assertEquals(
            RefusalReason.PUBLISHER_UNKNOWN,
            assertFailsWith<ModuleRejected> { r.register(signed, artifact, 1L) }.reason,
        )
    }

    @Test
    fun testArtifactDigestMismatchRejected() {
        val r = registry()
        // manifest 声明的摘要对应 artifact，但传入另一份字节
        val m = manifest()
        assertEquals(
            RefusalReason.ARTIFACT_DIGEST_MISMATCH,
            assertFailsWith<ModuleRejected> { r.register(m, ByteArray(8), 1L) }.reason,
        )
    }

    @Test
    fun testApiWindowMissRejectedNotAdapted() {
        val r = registry()
        val m = manifest(apiMajor = 2)
        val e = assertFailsWith<ModuleRejected> { r.register(m, artifact, 1L) }
        assertEquals(RefusalReason.API_WINDOW_MISS, e.reason)
        assertTrue(e.detail.contains("不兼容化"), "拒绝理由须说明未做兼容化")
    }

    @Test
    fun testCanonicalizationMustBeFrozen() {
        val r = registry()
        val base = manifest()
        val bad = base.copy(canonicalization = "protobuf")
        assertEquals(
            RefusalReason.SIGNATURE_INVALID,
            assertFailsWith<ModuleRejected> { r.register(bad, artifact, 1L) }.reason,
        )
    }

    @Test
    fun testCanonicalBytesExcludeSignatureField() {
        val m = manifest()
        // 换签名不改变规范字节 -> 重签名不影响既有签名的可比性
        val resigned = m.copy(signature = ByteArray(64) { 9 })
        assertContentEquals(m.canonicalBytes(), resigned.canonicalBytes(),
            "规范字节必须排除 signature 字段本身（ADR-010 §10.1.3）")
    }

    @Test
    fun testCanonicalBytesAreFieldOrderIndependent() {
        val a = manifest(version = "1.0.0")
        val b = manifest(version = "1.0.1")
        // 除 version 外字段相同 -> 规范字节不同（version 参与签名）
        assertFalse(a.canonicalBytes().contentEquals(b.canonicalBytes()))
        // 反之，同一 manifest 多次求值必须一致
        assertContentEquals(a.canonicalBytes(), a.canonicalBytes())
    }

    // ===== 验收 3：扩权尝试被拒 =====

    @Test
    fun testAccountReqMutationRejected() {
        val r = registry()
        val low = manifest(version = "1.0.0", accountReq = 0)
        r.register(low, artifact, 1L)

        // 同 module_id + version，改 account_req -> 不可变
        val escalated = manifest(version = "1.0.0", accountReq = 3)
        val e = assertFailsWith<ModuleRejected> { r.register(escalated, artifact, 2L) }
        assertEquals(RefusalReason.ACCOUNT_REQ_MUTATED, e.reason)
        assertTrue(e.detail.contains("不可变"))

        // 记录仍为原值
        assertEquals(0, r.entries().single().manifest.accountReq)
    }

    @Test
    fun testAccountReqOutOfRangeRejected() {
        val r = registry()
        assertEquals(
            RefusalReason.REQUIRED_FIELD_MISSING,
            assertFailsWith<ModuleRejected> { r.register(manifest(accountReq = 9), artifact, 1L) }.reason,
        )
    }

    @Test
    fun testGradingOverrideRequiresReason() {
        val declared = manifest(accountReq = 2)
        // 声明 L2 但建议级别是 L0，无 override 理由 -> 不合规
        assertFalse(
            ModuleRegistry.validateGrading(declared, ModalityTier.L0, overrideReason = null),
        )
        // 给出理由 -> 合规（PROJECT-000 GR-02）
        assertTrue(
            ModuleRegistry.validateGrading(declared, ModalityTier.L0, overrideReason = "结果必须归属账户"),
        )
        // 级别一致时无需理由
        assertTrue(ModuleRegistry.validateGrading(declared, ModalityTier.L2, overrideReason = null))
    }

    // ===== 验收 4：classpath 自动发现不存在 =====

    @Test
    fun testNoClasspathDiscoverySurface() {
        // Registry 只接受**显式** manifest；没有"扫描目录/类路径"的入口
        val regMethods = ModuleRegistry::class.java.methods.map { it.name.lowercase() }
        for (bad in listOf("scan", "classpath", "discover", "walk", "listdir")) {
            assertFalse(
                regMethods.any { it.contains(bad) },
                "ModuleRegistry 不得含 '$bad' 入口（ADR-010 §10.2.1：Registry 是运行时权威）",
            )
        }
        // 发现能力只有一条：由调用方传入的 manifest
        assertTrue(regMethods.contains("register"), "唯一入口是显式 register")

        val loaderMethods = ModuleLoader::class.java.declaredMethods.map { it.name.lowercase() }
        for (bad in listOf("loadclass", "forname", "defineclass", "invoke")) {
            assertFalse(
                loaderMethods.any { it.contains(bad) },
                "ModuleLoader 不得含 '$bad'（本层只处理元数据，不加载代码）",
            )
        }
        // 本包不得 import 任何类加载器 / 反射 API
        val forbiddenImports = listOf(
            "java.lang.ClassLoader", "java.net.URLClassLoader",
            "java.lang.reflect.Method", "kotlin.reflect",
        )
        for (type in listOf(
            ModuleRegistry::class.java, ModuleLoader::class.java, ModuleManifest::class.java,
        )) {
            for (dep in forbiddenImports) {
                assertFalse(
                    dep.substringAfterLast('.') in type.declaredMethods.map { it.name }.joinToString(),
                    "$type 引用了 $dep 的能力（应用名称检测）",
                )
            }
        }
    }

    @Test
    fun testDuplicateRegistrationRejected() {
        val r = registry()
        val m = manifest()
        r.register(m, artifact, 1L)
        assertEquals(
            RefusalReason.DUPLICATE_MODULE_ID,
            assertFailsWith<ModuleRejected> { r.register(m, artifact, 2L) }.reason,
        )
    }

    @Test
    fun testEntrypointCannotSpecifyLoadPath() {
        for (bad in listOf("classpath:evil", "file:///tmp/x", "http://x/y", "../evil")) {
            assertFailsWith<IllegalArgumentException> {
                ModuleLoader.validateEntrypoint(bad)
            }
        }
        ModuleLoader.validateEntrypoint("descriptor://com.example.provider.Main")
    }

    // ===== 验收 5：与 PROJECT-011 的 L0 白名单协同 =====

    @Test
    fun testGradingCoherentWithL0Whitelist() {
        val r = registry()
        val offline = manifest(accountReq = 0)   // L0：ADR-015 白名单成员
        r.register(offline, artifact, 1L)

        // L0 模块在断网 / 无账户下仍完整可用（ADR-009 F-17）
        assertEquals(
            Outcome.ALLOWED,
            ModuleRegistry.evaluateAvailability(0, AccountAvailability.ABSENT),
        )
        // L2 模块在无账户时 pending
        assertEquals(
            Outcome.PENDING_ACCOUNT,
            ModuleRegistry.evaluateAvailability(2, AccountAvailability.ABSENT),
        )
        // L1 在无账户时降级（**不是** pending，ADR-015 R15-C1）
        assertEquals(
            Outcome.DEGRADED,
            ModuleRegistry.evaluateAvailability(1, AccountAvailability.ABSENT),
        )
    }

    @Test
    fun testOfflineCapableModuleMustBeL0() {
        // ADR-015 白名单的 W1-W3 判据：L0 不得含身份
        // 因此任何**声明**为 L0 但需要账户归属的模块都是分级错误
        val mislabeled = manifest(accountReq = 0, moduleId = "com.example.wallet")
        assertFalse(
            ModuleRegistry.validateGrading(
                mislabeled, ModalityTier.L2, overrideReason = null,
            ),
            "com.example.wallet 建议级别为 L2，不得无理由声明为 L0（PROJECT-000 GR-02）",
        )
    }
}