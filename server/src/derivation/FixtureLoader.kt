package com.example.dissleepycat.server.derivation

import java.io.File

/**
 * 极简 JSON 读取器 —— **仅供 fixture 校验使用**，不是产品代码路径。
 *
 * 为什么自己写而不用库：本仓库的 `server` 模块当前无 JSON 依赖，
 * 而引入依赖会改动 `libs.versions.toml` / `module.yaml`（超出 PROJECT-012 范围）。
 * fixture schema 很小且固定，一个严格的最小解析器足够且更易审计。
 *
 * 支持：object / array / string / number / boolean / null。
 * 不支持：转义代理对、尾随逗号、注释 —— fixture 不使用，遇到即报错（fail-closed）。
 */
sealed class Json {
    data class Obj(val fields: Map<String, Json>) : Json()
    data class Arr(val items: List<Json>) : Json()
    data class Str(val value: String) : Json()
    data class Num(val value: Double) : Json()
    data class Bool(val value: Boolean) : Json()
    object Null : Json()

    operator fun get(key: String): Json = (this as? Obj)?.fields?.get(key)
        ?: throw IllegalArgumentException("missing field '$key'")

    fun optString(key: String): String? = (fields(key) as? Str)?.value

    fun fields(key: String): Json? = (this as? Obj)?.fields?.get(key)

    fun str(key: String): String = optString(key)
        ?: throw IllegalArgumentException("field '$key' is missing or not a string")

    fun bool(key: String): Boolean? = (fields(key) as? Bool)?.value

    fun int(key: String): Int = (fields(key) as? Num)?.value?.toInt()
        ?: throw IllegalArgumentException("field '$key' is missing or not a number")

    fun arr(key: String): List<Json> = (fields(key) as? Arr)?.items
        ?: throw IllegalArgumentException("field '$key' is missing or not an array")

    companion object {
        fun parse(src: String): Json = Parser(src).parse()

        fun parseFile(f: File): Json = parse(f.readText())
    }
}

private class Parser(private val src: String) {
    private var i = 0

    fun parse(): Json {
        val v = value()
        skipWs()
        require(i == src.length) { "trailing content at offset $i" }
        return v
    }

    private fun skipWs() {
        while (i < src.length && src[i].isWhitespace()) i++
    }

    private fun value(): Json {
        skipWs()
        require(i < src.length) { "unexpected end of input" }
        return when (val c = src[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> Json.Str(string())
            't' -> literal("true", Json.Bool(true))
            'f' -> literal("false", Json.Bool(false))
            'n' -> literal("null", Json.Null)
            else -> {
                require(c == '-' || c.isDigit()) { "unexpected char '$c' at offset $i" }
                number()
            }
        }
    }

    private fun literal(text: String, v: Json): Json {
        require(src.startsWith(text, i)) { "expected '$text' at offset $i" }
        i += text.length
        return v
    }

    private fun obj(): Json {
        i++ // '{'
        val out = LinkedHashMap<String, Json>()
        skipWs()
        if (i < src.length && src[i] == '}') { i++; return Json.Obj(out) }
        while (true) {
            skipWs()
            require(i < src.length && src[i] == '"') { "expected key string at offset $i" }
            val k = string()
            skipWs()
            require(i < src.length && src[i] == ':') { "expected ':' at offset $i" }
            i++
            out[k] = value()
            skipWs()
            require(i < src.length) { "unterminated object" }
            when (src[i]) {
                ',' -> i++
                '}' -> { i++; return Json.Obj(out) }
                else -> throw IllegalArgumentException("expected ',' or '}' at offset $i")
            }
        }
    }

    private fun arr(): Json {
        i++ // '['
        val out = ArrayList<Json>()
        skipWs()
        if (i < src.length && src[i] == ']') { i++; return Json.Arr(out) }
        while (true) {
            out += value()
            skipWs()
            require(i < src.length) { "unterminated array" }
            when (src[i]) {
                ',' -> i++
                ']' -> { i++; return Json.Arr(out) }
                else -> throw IllegalArgumentException("expected ',' or ']' at offset $i")
            }
        }
    }

    private fun string(): String {
        i++ // opening quote
        val sb = StringBuilder()
        while (true) {
            require(i < src.length) { "unterminated string" }
            when (val c = src[i]) {
                '"' -> { i++; return sb.toString() }
                '\\' -> {
                    i++
                    require(i < src.length) { "unterminated escape" }
                    when (val e = src[i]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            require(i + 4 < src.length) { "bad \\u escape at offset $i" }
                            sb.append(src.substring(i + 1, i + 5).toInt(16).toChar())
                            i += 4
                        }
                        else -> throw IllegalArgumentException("unsupported escape '\\$e' at offset $i")
                    }
                    i++
                }
                else -> { sb.append(c); i++ }
            }
        }
    }

    private fun number(): Json {
        val start = i
        if (i < src.length && src[i] == '-') i++
        while (i < src.length && (src[i].isDigit() || src[i] in ".eE+-")) i++
        return Json.Num(src.substring(start, i).toDouble())
    }
}

/**
 * fixture 文件模型。
 *
 * 对应 `tools/contract/fixtures/` 下的四个 `.json`。fixture 是 R-10 的**被测基准**，
 * 任何实现都不得修改它（GATE-12 G12-020 逐文件哈希锁定）。
 */
data class FixtureDocument(
    val name: String,
    val description: String,
    val cases: List<FixtureCase>,
)

sealed class FixtureCase {
    abstract val caseId: String
    abstract val intent: String

    /** 期望成功派生的用例。 */
    data class Ok(
        override val caseId: String,
        override val intent: String,
        val bundle: TemplateBundle?,
        val digestHex: String?,
        val accountId: String?,
        val keyRef: String?,
    ) : FixtureCase()

    /** 期望被拒绝的用例。 */
    data class Reject(
        override val caseId: String,
        override val intent: String,
        val bundle: TemplateBundle?,
        val probeKeyLength: Int?,
        val reasonContains: String,
    ) : FixtureCase()
}

object FixtureLoader {

    /**
     * 非生产测试密钥。与 `verify-vectors.py` 中的 `K_TEST_NON_PRODUCTION` 逐字节相同。
     *
     * 门禁 GATE-04 G04-004 要求此常量带 `NON_PRODUCTION` 标注。
     * **绝不可用于任何部署。**
     */
    val K_TEST_NON_PRODUCTION: ByteArray =
        "test-key-NON_PRODUCTION!!!!!!!!!".toByteArray(Charsets.UTF_8)

    fun load(dir: File): List<FixtureDocument> =
        listOf("account-id-vectors.json", "same-person.json", "different-person.json", "collision-boundary.json")
            .map { File(dir, it) }
            .map { file ->
                if (!file.isFile) throw IllegalStateException("fixture missing: ${file.absolutePath}")
                parse(file)
            }

    fun parse(file: File): FixtureDocument {
        val doc = Json.parseFile(file)
        val cases = doc.arr("cases").map { parseCase(it) }
        return FixtureDocument(
            name = file.name,
            description = doc.str("description"),
            cases = cases,
        )
    }

    private fun parseCase(node: Json): FixtureCase {
        val caseId = node.str("case_id")
        val intent = node.str("intent")
        val expect = node.optString("expect")
        val bundleNode = node.fields("bundle")
        val bundle = bundleNode?.let { parseBundle(it) }

        if (expect == "reject") {
            val probeLen = node.fields("probe")?.let { (it as Json.Obj).fields["key_len"] as? Json.Num }
            return FixtureCase.Reject(
                caseId = caseId,
                intent = intent,
                bundle = bundle,
                probeKeyLength = probeLen?.value?.toInt(),
                reasonContains = node.str("reject_reason_contains"),
            )
        }

        return FixtureCase.Ok(
            caseId = caseId,
            intent = intent,
            bundle = bundle,
            digestHex = node.optString("canonical_template_digest_hex")
                ?: (node.fields("annotations") as? Json.Obj)
                    ?.let { (it.fields["canonical_template_digest_hex"] as? Json.Str)?.value },
            accountId = node.optString("account_id"),
            keyRef = node.optString("key_ref"),
        )
    }

    private fun parseBundle(node: Json): TemplateBundle {
        val records = node.arr("records").map { r ->
            TemplateRecord(
                templateId = r.str("template_id"),
                modalityName = r.str("modality_name"),
                algorithmId = r.str("algorithm_id"),
                quantisationId = r.str("quantisation_id"),
                templateRef = AccountIdDerivation.unhex(r.str("template_ref_hex")),
            )
        }
        return TemplateBundle(records)
    }

    /**
     * 定位 `tools/contract/fixtures/`。
     *
     * 测试的工作目录不保证是仓库根，因此向上查找直到找到该目录。
     */
    fun locateFixtures(start: File = File(".").absoluteFile): File {
        var dir: File? = start
        while (dir != null) {
            val candidate = File(dir, "tools/contract/fixtures")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        throw IllegalStateException("cannot locate tools/contract/fixtures from ${start.absolutePath}")
    }
}