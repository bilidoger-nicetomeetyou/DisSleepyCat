package com.example.dissleepycat.server.derivation

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.util.Base64

/**
 * `deterministic-v1` 编码器 —— FROZEN（ADR-006 §6.1）。
 *
 * 规范：`tools/contract/fixtures/derivation-spec.md`（§1.1 / §1.2）。
 *
 * ## 为什么是长度前缀 TLV 而不是 protobuf 序列化
 *
 * protobuf 序列化引入三类实现差异风险：
 * 1. 默认值省略（proto3 默认值不写出）
 * 2. map 遍历顺序无保证
 * 3. 字段声明顺序影响输出
 *
 * 而 `account_id` 是**永久不可撤销、不可重注册**体系下的身份根，
 * 任何编码差异 = 身份分叉 = 永久不可修复。TLV 是显式、可逐字节审计的。
 *
 * ## FIX-002 G-1：排序键必须是内容，不能是 template_id
 *
 * `templateId` 是**非内容字段**。若用它排序，两节点为同一逻辑记录分配了不同的
 * `template_id`（例：`t-face-01` vs `zzz-99`）就会得到不同的规范字节 →
 * digest 不同 → **身份分叉**。它在单节点测试中永远正确，只有跨节点才暴露。
 *
 * 因此本实现按**编码后记录字节升序**排序，`templateId` 不参与派生。
 */
object DeterministicV1 {

    // 域分离标签
    private const val TAG_CANONICALIZATION = 0x01
    private const val TAG_SCHEMA_VERSION = 0x02
    private const val TAG_RECORD_COUNT = 0x03
    private const val TAG_MODALITY = 0x11
    private const val TAG_ALGORITHM = 0x12
    private const val TAG_QUANTISATION = 0x13
    private const val TAG_TEMPLATE_REF = 0x14
    private const val TAG_MODALITY_SET = 0x20

    fun u32be(n: Int): ByteArray {
        require(n >= 0) { "u32be requires non-negative, got $n" }
        return byteArrayOf(
            (n ushr 24).toByte(),
            (n ushr 16).toByte(),
            (n ushr 8).toByte(),
            n.toByte(),
        )
    }

    fun tlv(tag: Int, payload: ByteArray): ByteArray {
        require(tag in 0..0xFF) { "tag out of range: $tag" }
        val out = ByteArray(1 + 4 + payload.size)
        out[0] = tag.toByte()
        System.arraycopy(u32be(payload.size), 0, out, 1, 4)
        System.arraycopy(payload, 0, out, 5, payload.size)
        return out
    }

    /**
     * 单条记录的规范编码（§1.2）。
     *
     * **不含** `record_version`（FIX-001：augment 会递增它，
     * 若参与派生则每次增强都 fork 身份），**不含** `template_id`（FIX-002 G-1）。
     */
    fun encodeRecord(rec: TemplateRecord): ByteArray {
        if (rec.modalityName !in ALLOWED_MODALITY_NAMES) {
            throw SpecViolation.unknownModality(rec.modalityName)
        }
        if (rec.algorithmId !in ALLOWED_ALGORITHM_IDS) {
            throw SpecViolation.unknownAlgorithm(rec.algorithmId)
        }
        if (rec.quantisationId !in ALLOWED_QUANTISATION_IDS) {
            throw SpecViolation.unknownQuantisation(rec.quantisationId)
        }
        // G-6: 空 template_ref 不是有效模板记录
        if (rec.templateRef.isEmpty()) {
            throw SpecViolation.emptyTemplateRef()
        }
        // G-5: 单记录规模上限
        if (rec.templateRef.size > MAX_RECORD_BYTES) {
            throw SpecViolation.templateRefTooLarge(rec.templateRef.size, MAX_RECORD_BYTES)
        }

        val modality = rec.modalityName.toByteArray(Charsets.UTF_8)
        val algorithm = rec.algorithmId.toByteArray(Charsets.UTF_8)
        val quantisation = rec.quantisationId.toByteArray(Charsets.UTF_8)

        val parts = arrayOf(
            tlv(TAG_MODALITY, modality),
            tlv(TAG_ALGORITHM, algorithm),
            tlv(TAG_QUANTISATION, quantisation),
            tlv(TAG_TEMPLATE_REF, rec.templateRef),
        )
        return concat(parts)
    }

    /**
     * 模板集合的规范编码（§1.1）。
     *
     * 拒绝一切规范未定义的输入（G-2 / G-3 / G-5）。
     */
    fun encodeBundle(bundle: TemplateBundle): ByteArray {
        val records = bundle.records

        // G-2: 空集合不是有效模板
        if (records.isEmpty()) throw SpecViolation.emptyBundle()
        // G-5: 记录数上限
        if (records.size > MAX_RECORDS) throw SpecViolation.tooManyRecords(records.size, MAX_RECORDS)

        // G-1: 按编码后字节升序排序 —— 与输入顺序、与 templateId 均无关
        val encoded = records.map { encodeRecord(it) }.sortedWith(LEXICOGRAPHIC)

        // G-3: 编码后完全相同的记录即为重复
        for (i in 0 until encoded.size - 1) {
            if (encoded[i].contentEquals(encoded[i + 1])) {
                throw SpecViolation.duplicateRecord()
            }
        }

        val modalities = records.map { it.modalityName }.distinct().sorted()
        val modalitySet = modalities.joinToString("\u0000").toByteArray(Charsets.UTF_8)

        val parts = ArrayList<ByteArray>(encoded.size + 4)
        parts += tlv(TAG_CANONICALIZATION, CANONICALIZATION_ID.toByteArray(Charsets.UTF_8))
        parts += tlv(TAG_SCHEMA_VERSION, u32be(BUNDLE_SCHEMA_VERSION))
        parts += tlv(TAG_RECORD_COUNT, u32be(encoded.size))
        parts += encoded
        parts += tlv(TAG_MODALITY_SET, modalitySet)

        val out = concat(parts.toTypedArray())
        // G-5: 整体规模上限
        if (out.size > MAX_BUNDLE_BYTES) throw SpecViolation.bundleTooLarge(out.size, MAX_BUNDLE_BYTES)
        return out
    }

    /** 无符号字节字典序（Kotlin 的 ByteArray 无内置比较；Byte 会被当有符号数）。 */
    private val LEXICOGRAPHIC: Comparator<ByteArray> = Comparator { a, b ->
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a[i].toInt() and 0xFF
            val y = b[i].toInt() and 0xFF
            if (x != y) return@Comparator x - y
        }
        a.size - b.size
    }

    private fun concat(parts: Array<ByteArray>): ByteArray {
        var total = 0
        for (p in parts) total += p.size
        val out = ByteArray(total)
        var off = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, off, p.size)
            off += p.size
        }
        return out
    }
}

/**
 * `canonical_template_digest` 与 `account_id` 派生（§2 / §3）。
 */
object AccountIdDerivation {

    /** §2: `canonical_template_digest = SHA-256(canonical_template_bundle)`，32 字节。 */
    fun canonicalTemplateDigest(bundle: TemplateBundle): ByteArray {
        val canonical = DeterministicV1.encodeBundle(bundle)
        return MessageDigest.getInstance("SHA-256").digest(canonical)
    }

    /**
     * §3: `account_id = base64url_nopad( HMAC-SHA256(K, digest)[0:16] )`，恰 128 bit。
     *
     * HMAC 而非裸 SHA：裸 SHA 会泄漏"模板内容相同"这一事实（可跨部署关联分析）。
     */
    fun accountId(digest: ByteArray, key: ByteArray): String {
        if (key.size != KEY_LENGTH) throw SpecViolation.keyLength(key.size)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val full = mac.doFinal(digest)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(full.copyOf(16))
    }

    /** 便捷方法：bundle -> (digest, account_id)。 */
    fun derive(bundle: TemplateBundle, key: ByteArray): Pair<ByteArray, String> {
        val digest = canonicalTemplateDigest(bundle)
        return digest to accountId(digest, key)
    }

    fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    fun unhex(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "hex length must be even, got ${hex.length}" }
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            out[i] = ((hex[i * 2].digitToInt(16) shl 4) or hex[i * 2 + 1].digitToInt(16)).toByte()
        }
        return out
    }
}