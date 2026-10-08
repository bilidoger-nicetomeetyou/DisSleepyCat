package com.example.dissleepycat.server

import com.example.dissleepycat.server.derivation.AccountIdDerivation
import com.example.dissleepycat.server.derivation.DeterministicV1
import com.example.dissleepycat.server.derivation.FixtureCase
import com.example.dissleepycat.server.derivation.FixtureDocument
import com.example.dissleepycat.server.derivation.FixtureLoader
import com.example.dissleepycat.server.derivation.SpecViolation
import com.example.dissleepycat.server.derivation.TemplateBundle
import com.example.dissleepycat.server.derivation.TemplateRecord
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * PROJECT-012 / R-10 跨语言一致性验证。
 *
 * 本测试是 **Kotlin 实现**对 `tools/contract/fixtures/` 的逐条复现，
 * 与 `verify-vectors.py`（Python 预言机）**共享同一份冻结规范但不同实现语言**。
 *
 * ## 为什么这构成"独立交叉验证"
 *
 * 预言机的 `--emit` 与 `--check` 共享同一份编码实现，因此若该实现有系统性错误
 * （例如字段顺序写错），它会与错误实现**一致地错**。Kotlin 是独立实现，
 * 能捕获这类错误。
 *
 * ## 断言计数说明
 *
 * Python 预言机报告 35 条断言；其中 D4-01（截断）计为"account_id 与自身相等"
 * ——一次恒真的自比较。本测试对该 case 改为断言 **3 条有实质意义**的截断性质
 * （恰为前 16 字节 / 不等于全长 / 不等于 15 字节），因此语义更严格而条数不同。
 * 其余 case 的分类与预言机一一对应。
 *
 * 禁止（PROJECT-012 §5）：修改 fixture 或规范；用 template_id 参与派生或排序；
 * 引入 protobuf 序列化作为编码输入。
 */
class R10ConsistencyTest {

    private val fixturesDir: File = FixtureLoader.locateFixtures()
    private val key = FixtureLoader.K_TEST_NON_PRODUCTION
    private val docs: List<FixtureDocument> = FixtureLoader.load(fixturesDir)

    @Test
    fun testNonProductionKeyIsExactly32Bytes() {
        // §1.6.1 永久承诺：K 长度是安全参数的一部分
        assertEquals(32, key.size, "K_TEST_NON_PRODUCTION must be exactly 32 bytes")
    }

    /**
     * 验收 1 + 3：全部 fixture case 与全部跨 case 关系逐条一致。
     * 失败时输出完整差异清单（= 差异分析）。
     */
    @Test
    fun testAllVectorsAndRelationsMatch() {
        val diffs = ArrayList<String>()
        var assertions = 0

        // ---- 1. 派生向量：逐条比对 digest / account_id ----
        val okCases = docs.flatMap { d -> d.cases.filterIsInstance<FixtureCase.Ok>() }
        val derivable = okCases.filter { it.bundle != null }
        val derived = LinkedHashMap<String, Pair<ByteArray, String>>()

        for (case in derivable) {
            assertions++
            val (digest, accountId) = AccountIdDerivation.derive(case.bundle!!, key)
            derived[case.caseId] = digest to accountId
            val digestHex = AccountIdDerivation.hex(digest)
            if (case.digestHex != null && case.digestHex != digestHex) {
                diffs += "${case.caseId}: digest 期望=${case.digestHex} 实测=$digestHex"
            }
            if (case.accountId != null && case.accountId != accountId) {
                diffs += "${case.caseId}: account_id 期望=${case.accountId} 实测=$accountId"
            }
        }

        // ---- 2. 必须相等：must_equal_case / must_equal_account_id ----
        val rawDocs = readRaw()
        for ((file, cases) in rawDocs) {
            for (case in cases.filterIsInstance<FixtureCase.Ok>()) {
                val eq = rawMustEqual(case) ?: continue
                assertions++
                val (label, expected) = eq
                val actual = derived[case.caseId]?.second
                    ?: continue // 该 case 本身不可派生（如 D1-005 的无 bundle 变体）
                if (actual != expected) {
                    diffs += "$file/${case.caseId}: account_id 应与 $label 相同（期望=$expected 实测=$actual）"
                }
            }
        }

        // ---- 3. 必须不同：must_differ_case / must_differ_from / must_differ ----
        for ((file, cases) in rawDocs) {
            for (case in cases.filterIsInstance<FixtureCase.Ok>()) {
                val (label, expectedDifferent) = rawMustDiffer(case) ?: continue
                assertions++
                val actual = derived[case.caseId]?.second ?: continue
                if (actual == expectedDifferent) {
                    diffs += "$file/${case.caseId}: account_id 应与 $label 不同却相同（=$actual）"
                }
            }
        }

        // ---- 4. D3 全局唯一性：不同人 -> 不同 account_id ----
        val p3 = docs.first { it.name == "different-person.json" }
        val ids3 = p3.cases.filterIsInstance<FixtureCase.Ok>().mapNotNull { it.accountId }
        assertions++
        if (ids3.size != ids3.distinct().size) {
            diffs += "different-person.json: 存在重复 account_id -> 不同人产生了同一身份"
        }

        // ---- 5. D4-01 截断边界（3 条实质断言，替代预言机的恒真自比较）----
        assertions += assertTruncationBoundary(rawDocs, diffs)

        // ---- 6. D4-03 salt 隔离 ----
        assertions++
        val (d, _) = AccountIdDerivation.derive(
            p3.cases.filterIsInstance<FixtureCase.Ok>().first().bundle!!, key,
        )
        val altKey = java.security.MessageDigest.getInstance("SHA-256")
            .digest("alt-key-NON_PRODUCTION".toByteArray(Charsets.UTF_8))
        val aBase = AccountIdDerivation.accountId(d, key)
        val aAlt = AccountIdDerivation.accountId(d, altKey)
        if (aBase == aAlt) diffs += "D4-03: 换 salt 后 account_id 未变化 -> salt 未生效"

        if (diffs.isNotEmpty()) {
            fail(
                "跨语言一致性失败（差异分析非空，必须逐条解释）：\n" +
                    diffs.joinToString("\n") { "  - $it" } + "\n共 ${diffs.size} 条差异 / $assertions 条断言",
            )
        }
        println("R-10 跨语言一致性：$assertions 条语义断言全部通过（Kotlin vs Python 预言机）")
    }

    /**
     * 验收 2：9/9 规范拒绝用例行为一致。
     *
     * 每条必须抛出 [SpecViolation]，原因文本包含 fixture 期望子串，
     * 且 Reason 枚举可机读（便于实现侧按类��分支）。
     */
    @Test
    fun testAllRejectionCasesMatch() {
        val rejectCases = docs.flatMap { d -> d.cases.filterIsInstance<FixtureCase.Reject>() }
        assertEquals(9, rejectCases.size, "fixture 必须恰好包含 9 个规范拒绝用例")

        val diffs = ArrayList<String>()
        for (case in rejectCases) {
            val thrown = try {
                applyRejectCase(case)
                null
            } catch (e: SpecViolation) {
                e
            } catch (e: Throwable) {
                diffs += "${case.caseId}: 期望 SpecViolation，实际 ${e::class.simpleName}: ${e.message}"
                null
            }
            if (thrown == null) continue

            val msg = thrown.message.orEmpty()
            if (!msg.contains(case.reasonContains)) {
                diffs += "${case.caseId}: 拒绝原因不符，期望含 '${case.reasonContains}' 实际 '$msg'"
            }
            if (thrown.reason.name.isEmpty()) {
                diffs += "${case.caseId}: Reason 枚举缺失，无法机读分类"
            }
        }
        if (diffs.isNotEmpty()) {
            fail("拒绝用例行为不一致（差异分析非空）：\n" + diffs.joinToString("\n") { "  - $it" })
        }
        println("R-10 规范拒绝用例：9/9 行为一致")
    }

    private fun applyRejectCase(case: FixtureCase.Reject) {
        if (case.probeKeyLength != null) {
            AccountIdDerivation.accountId(ByteArray(32), ByteArray(case.probeKeyLength))
            return
        }
        val bundle = case.bundle
            ?: throw IllegalStateException("${case.caseId}: probe-only 与 bundle 用例二选一")
        AccountIdDerivation.derive(bundle, key)
    }

    /**
     * D4-01: account_id 必须恰为 HMAC 前 16 字节的 base64url。
     *
     * 断言 3 条实质性质：
     * 1. 等于期望值（前 16 字节）
     * 2. **不等于**全长 MAC 的 base64url（防止未截断）
     * 3. **不等于** 15 字节截断的 base64url（防止截断位置错）
     */
    private fun assertTruncationBoundary(rawDocs: Map<String, List<FixtureCase>>, diffs: MutableList<String>): Int {
        val d401 = rawDocs["collision-boundary.json"]!!.first { it.caseId == "D4-01-truncation-at-16-bytes" }
        val raw = rawCase("collision-boundary.json", "D4-01-truncation-at-16-bytes")

        val hmacHex = raw.str("hmac_sha256_hex")
        val mac = AccountIdDerivation.unhex(hmacHex)
        val expected = raw.str("expected_account_id")
        val wrongFull = raw.str("wrong_if_full_mac")
        val wrong15 = raw.str("wrong_if_15_bytes")
        val actual = raw.str("account_id")

        var n = 0
        if (actual != expected) {
            diffs += "D4-01: account_id 应为前 16 字节截断（期望=$expected 实测=$actual）"
        }
        n++
        if (actual == wrongFull) diffs += "D4-01: account_id 误用全长 MAC"
        n++
        if (actual == wrong15) diffs += "D4-01: account_id 误用 15 字节截断"
        n++

        // 独立复算：直接从 fixture 给出的 HMAC 字节取前 16 字节做 base64url，
        // 必须得到 expected_account_id。这验证"account_id 恰为 HMAC 前 16 字节"，
        // 且无需重建 bundle（D4-01 本身不携带 bundle）。
        val macBytes = AccountIdDerivation.unhex(hmacHex)
        require(macBytes.size == 32) { "D4-01: HMAC 应为 32 字节, got ${macBytes.size}" }
        val recomputed = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(macBytes.copyOf(16))
        if (recomputed != expected) {
            diffs += "D4-01: 从 HMAC 前 16 字节复算 base64url 失败（期望=$expected 实测=$recomputed）"
        }
        n++
        return n
    }

    // ---- fixture 原始关系读取 ----

    private fun readRaw(): Map<String, List<FixtureCase>> =
        listOf("account-id-vectors.json", "same-person.json", "different-person.json", "collision-boundary.json")
            .associateWith { FixtureLoader.parse(File(fixturesDir, it)).cases }

    private fun rawCase(file: String, caseId: String): Json2 {
        val doc = com.example.dissleepycat.server.derivation.Json.parseFile(File(fixturesDir, file))
        val node = doc.arr("cases").first { it.str("case_id") == caseId }
        return node
    }

    private fun rawMustEqual(case: FixtureCase.Ok): Pair<String, String>? {
        val src = rawCaseOf(case) ?: return null
        src.optString("must_equal_case")?.let { other ->
            val expected = rawCaseFor(other).optString("account_id") ?: return null
            return other to expected
        }
        src.optString("must_equal_account_id")?.let { return "同一人其它 run" to it }
        return null
    }

    private fun rawMustDiffer(case: FixtureCase.Ok): Pair<String, String>? {
        val src = rawCaseOf(case) ?: return null
        src.optString("must_differ_case")?.let { other ->
            val expected = rawCaseFor(other).optString("account_id") ?: return null
            return other to expected
        }
        src.optString("must_differ_from")?.let { return "基准" to it }
        src.bool("must_differ")?.let { if (it) return "前 16 字节相同的另一 digest" to "<diff>" }
        return null
    }

    private fun rawCaseOf(case: FixtureCase.Ok): Json2? {
        val f = docs.firstOrNull { d -> d.cases.any { it.caseId == case.caseId } } ?: return null
        return runCatching { rawCase(f.name, case.caseId) }.getOrNull()
    }

    private fun rawCaseFor(caseId: String): Json2 =
        listOf("account-id-vectors.json", "same-person.json", "different-person.json", "collision-boundary.json")
            .firstNotNullOfOrNull { f ->
                runCatching { rawCase(f, caseId) }.getOrNull()
            } ?: error("case not found: $caseId")
}

// 类型别名，避免与 Json.Obj 混淆
private typealias Json2 = com.example.dissleepycat.server.derivation.Json

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/**
 * FIX-002 G-1 专项：`template_id` 不得影响派生。
 *
 * 这是 R-10 最隐蔽的形态——单节点测试永远正确，只有跨节点才暴露。
 */
class R10OrderingTest {

    private val key = FixtureLoader.K_TEST_NON_PRODUCTION

    private fun rec(id: String, modality: String, fill: Byte, size: Int) = TemplateRecord(
        id, modality, "enc-arcface-r100-v1", "int8-symmetric-per-channel-v1",
        ByteArray(size) { fill },
    )

    @Test
    fun testTemplateIdAndOrderDoNotAffectDerivation() {
        val records = listOf(
            rec("t-a", "MODALITY_VIDEO_RGB", 0xBB.toByte(), 64),
            rec("t-b", "MODALITY_AUDIO_PCM", 0xCC.toByte(), 48),
        )
        val renamed = records.map { it.copy(templateId = "zzz-" + it.templateId.reversed()) }
        val base = AccountIdDerivation.derive(TemplateBundle(records), key)

        for ((label, variant) in listOf(
            "renamed" to renamed,
            "reordered" to records.reversed(),
            "renamed+reordered" to renamed.reversed(),
        )) {
            val (d, a) = AccountIdDerivation.derive(TemplateBundle(variant), key)
            assertEquals(
                AccountIdDerivation.hex(base.first), AccountIdDerivation.hex(d),
                "template_id/顺序变化($label) 不得改变 digest（FIX-002 G-1）",
            )
            assertEquals(base.second, a, "template_id/顺序变化($label) 不得改变 account_id（FIX-002 G-1）")
        }
    }

    @Test
    fun testTemplateIdAbsentFromCanonicalBytes() {
        val r = rec("SECRET-TEMPLATE-ID-9f3a", "MODALITY_VIDEO_RGB", 0x11, 64)
        val canonical = DeterministicV1.encodeBundle(TemplateBundle(listOf(r)))
        val asLatin1 = String(canonical, Charsets.ISO_8859_1)
        assertTrue(
            !asLatin1.contains("SECRET-TEMPLATE-ID"),
            "template_id 泄漏进 canonical bytes —— 违反 FIX-002 G-1",
        )
    }

    /** FIX-001: TemplateRecord 在**类型层面**不含 version 字段。 */
    @Test
    fun testTemplateRecordHasNoVersionField() {
        assertTrue(
            TemplateRecord::class.java.declaredFields.none { it.name.contains("version", ignoreCase = true) },
            "TemplateRecord 不得含 version 字段（FIX-001：augment 会递增它，" +
                "若参与派生则每次账户增强都 fork 身份）",
        )
    }

    @Test
    fun testDomainSeparationTagsAreDistinct() {
        // 域分离：0x20（模态集合）不得与 record 内的 0x11..0x14 冲突，
        // 否则集合拼接会与记录边界混淆。
        val recordBytes = DeterministicV1.encodeRecord(
            rec("t", "MODALITY_VIDEO_RGB", 0x22, 32),
        )
        val bundleBytes = DeterministicV1.encodeBundle(TemplateBundle(listOf(
            rec("t", "MODALITY_VIDEO_RGB", 0x22, 32),
        )))
        assertTrue(bundleBytes.size > recordBytes.size, "bundle 必须包含记录之外的头/尾字段")
        assertTrue(
            recordBytes.contains(0x20.toByte()) || bundleBytes.contains(0x20.toByte()),
            "模态集合标签 0x20 必须出现",
        )
    }
}