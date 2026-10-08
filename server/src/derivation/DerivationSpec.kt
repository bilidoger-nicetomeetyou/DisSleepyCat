package com.example.dissleepycat.server.derivation

/**
 * 派生输入不属于规范定义域时抛出。
 *
 * 对应 `tools/contract/fixtures/verify-vectors.py` 中的 `SpecViolation`。
 *
 * **关键语义**：接受一个规范未定义的输入，等同于"定义了它自己的行为"。
 * 因此每一条未定义路径都必须抛出本异常，而不是给出一个"看起来能跑"的结果。
 * 规范见 `tools/contract/fixtures/derivation-spec.md`（FROZEN）。
 */
class SpecViolation(val reason: Reason, message: String) : IllegalArgumentException(message) {

    enum class Reason {
        EMPTY_BUNDLE,
        TOO_MANY_RECORDS,
        DUPLICATE_RECORD,
        UNKNOWN_MODALITY,
        UNKNOWN_ALGORITHM,
        UNKNOWN_QUANTISATION,
        EMPTY_TEMPLATE_REF,
        TEMPLATE_REF_TOO_LARGE,
        BUNDLE_TOO_LARGE,
        KEY_LENGTH,
    }

    companion object {
        /**
         * 构造异常。
         *
         * `message` 必须包含 fixture 中 `reject_reason_contains` 期望的子串，
         * 否则 9 个拒绝用例的跨语言一致性校验会失败。
         */
        fun of(reason: Reason, message: String) = SpecViolation(reason, message)

        fun emptyBundle() = of(Reason.EMPTY_BUNDLE, "empty bundle: a template must contain >= 1 record")

        fun tooManyRecords(n: Int, max: Int) =
            of(Reason.TOO_MANY_RECORDS, "too many records: $n > $max")

        fun duplicateRecord() =
            of(Reason.DUPLICATE_RECORD, "duplicate record: two records with identical canonical bytes")

        fun unknownModality(v: String) = of(Reason.UNKNOWN_MODALITY, "unknown modality_name: $v")

        fun unknownAlgorithm(v: String) = of(Reason.UNKNOWN_ALGORITHM, "unknown algorithm_id: $v")

        fun unknownQuantisation(v: String) = of(Reason.UNKNOWN_QUANTISATION, "unknown quantisation_id: $v")

        fun emptyTemplateRef() = of(Reason.EMPTY_TEMPLATE_REF, "empty template_ref")

        fun templateRefTooLarge(n: Int, max: Int) =
            of(Reason.TEMPLATE_REF_TOO_LARGE, "template_ref too large: $n > $max")

        fun bundleTooLarge(n: Int, max: Int) =
            of(Reason.BUNDLE_TOO_LARGE, "bundle too large: $n > $max")

        fun keyLength(n: Int) =
            of(Reason.KEY_LENGTH, "K length must be exactly $KEY_LENGTH, got $n")
    }
}

/** `K_framework` 的冻结长度。§1.6.1 永久承诺之一。 */
const val KEY_LENGTH: Int = 32

/** 规范 ID。§1.6.1 永久承诺：不得演进出 v2（否则同一模板得到不同 digest = 全量身份分叉）。 */
const val CANONICALIZATION_ID: String = "deterministic-v1"

/** bundle schema version。§1.6.1 永久承诺。 */
const val BUNDLE_SCHEMA_VERSION: Int = 1

/** G-5 冻结上限。超限**拒绝**，绝不截断（截断会静默改变身份）。 */
const val MAX_RECORDS: Int = 256
const val MAX_RECORD_BYTES: Int = 65_536
const val MAX_BUNDLE_BYTES: Int = 1 shl 20

/**
 * G-4 冻结白名单。引入新取值属冻结面变更：
 * 需 FROZEN-CHANGE + ARCH/SEC 双签 + 重跑全部 fixture。
 *
 * 理由：换模型或换量化方案会**静默改变身份**，而"换模型"是迟早会发生的事。
 */
val ALLOWED_MODALITY_NAMES: Set<String> = setOf(
    "MODALITY_VIDEO_RGB",
    "MODALITY_VIDEO_IR",
    "MODALITY_AUDIO_PCM",
    "MODALITY_IMU",
    "MODALITY_DEPTH",
)

val ALLOWED_ALGORITHM_IDS: Set<String> = setOf("enc-arcface-r100-v1")

val ALLOWED_QUANTISATION_IDS: Set<String> = setOf("int8-symmetric-per-channel-v1")

/** 单条模板记录。字段顺序与 `derivation-spec.md` §1.2 一致。 */
data class TemplateRecord(
    val templateId: String,
    val modalityName: String,
    val algorithmId: String,
    val quantisationId: String,
    val templateRef: ByteArray,
) {
    // data class + ByteArray: 需要显式 equals/hashCode 才能做"内容相同"判重。
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TemplateRecord) return false
        return templateId == other.templateId &&
            modalityName == other.modalityName &&
            algorithmId == other.algorithmId &&
            quantisationId == other.quantisationId &&
            templateRef.contentEquals(other.templateRef)
    }

    override fun hashCode(): Int {
        var result = templateId.hashCode()
        result = 31 * result + modalityName.hashCode()
        result = 31 * result + algorithmId.hashCode()
        result = 31 * result + quantisationId.hashCode()
        result = 31 * result + templateRef.contentHashCode()
        return result
    }
}

/** 模板集合。 */
data class TemplateBundle(val records: List<TemplateRecord>)