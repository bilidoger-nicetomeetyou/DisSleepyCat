package com.example.dissleepycat.core.framework

/**
 * 握手报文编解码 —— PROJECT-002C。
 *
 * ## 为什么放在 core-session（而不是各端各写一份）
 *
 * 编解码若在 server 与 androidApp 各实现一次，就是**第二个 oracle**：
 * 两端对「字段顺序」「字节数组怎么编码」的理解可能分叉，
 * 而分叉的表现是**握手莫名失败**，极难定位。
 * 因此它与 [HandshakeEngine] 同居一处：两端引同一份代码。
 *
 * ## 为什么不�� protobuf
 *
 * 约束「不引入 protobuf 序列化作为编码输入」。这里的传输编码与
 * proto 契约定义是两件事，但**不必**引入任何新的序列化依赖。
 *
 * ## 线格式
 *
 * `key=value` 每行一条，`\n` 结尾。字节数组一律**十六进制**（小写、偶数长度）。
 *
 * 选择十六进制而不是 base64：base64 有 `+/=` 三个在行格式里需要转义的字符，
 * 而十六进制只需要 `[0-9a-f]`，解析与断言都更简单，代价是 2 倍体积 ——
 * 握手只在会话建立时发生一次，体积不是约束。
 *
 * **未知字段一律拒绝**（fail-closed）：宁可对端版本不匹配时报错，
 * 也不要静默忽略 —— 静默忽略会让「新增字段」变成「旧端看不见」。
 */
object WireCodec {

    private const val SEP = "\n"
    private const val KV = "="
    private val HEX = Regex("[0-9a-f]*")

    /** 编码握手请求。字段顺序固定，便于逐字节断言。 */
    fun encodeRequest(r: HandshakeRequest): String = buildString {
        appendField("v", "1")
        appendField("traceId", r.meta.traceId)
        appendField("originNodeId", r.meta.originNodeId)
        appendField("tsUnixMs", r.meta.tsUnixMs.toString())
        appendField("counter", r.meta.counter.toString())
        appendField("metaNonce", r.meta.nonce.hex())
        appendField("clientNonce", r.clientNonce.hex())
        appendField("clientApiMajor", r.clientApi.major.toString())
        appendField("clientApiMinor", r.clientApi.minor.toString())
        appendField("clientBuild", r.clientBuild)
        appendField("caps", r.surface.capabilities.joinToString(",") { it.wireName })
        appendField("transports", r.surface.transport.joinToString(",") { it.wireName })
        appendField("noLocalInference", r.surface.noLocalInference.toString())
        appendField("noFramePersistence", r.surface.noPlaintextFramePersistence.toString())
        appendField("attestation", r.attestationChain.hex())
        appendField("cryptoProof", r.cryptoProof.hex())
    }

    /** 解码握手请求。 */
    fun decodeRequest(text: String): HandshakeRequest {
        val f = parse(text)
        f.requireExact(
            "v", "traceId", "originNodeId", "tsUnixMs", "counter", "metaNonce",
            "clientNonce", "clientApiMajor", "clientApiMinor", "clientBuild",
            "caps", "transports", "noLocalInference", "noFramePersistence",
            "attestation", "cryptoProof",
        )
        return HandshakeRequest(
            meta = Meta(
                traceId = f.str("traceId"),
                originNodeId = f.str("originNodeId"),
                tsUnixMs = f.str("tsUnixMs").toLong(),
                counter = f.str("counter").toLong(),
                nonce = f.hex("metaNonce"),
            ),
            clientApi = ApiVer(f.str("clientApiMajor").toInt(), f.str("clientApiMinor").toInt()),
            clientBuild = f.str("clientBuild"),
            clientNonce = f.hex("clientNonce"),
            surface = SurfaceDeclaration(
                capabilities = splitSet(f.str("caps")).map { name ->
                    FrontendCapability.entries.firstOrNull { it.wireName == name }
                        ?: throw IllegalArgumentException("未知前端能力 wireName: $name")
                }.toSet(),
                transport = splitSet(f.str("transports")).map { name ->
                    FrontendTransport.entries.firstOrNull { it.wireName == name }
                        ?: throw IllegalArgumentException("未知传输 wireName: $name")
                }.toSet(),
                noLocalInference = f.bool("noLocalInference"),
                noPlaintextFramePersistence = f.bool("noFramePersistence"),
            ),
            attestationChain = f.hex("attestation"),
            cryptoProof = f.hex("cryptoProof"),
        )
    }

    /** 编码握手响应。 */
    fun encodeResponse(r: HandshakeResponse): String = buildString {
        appendField("v", "1")
        appendField("acceptedMajor", r.acceptedApi.major.toString())
        appendField("acceptedMinor", r.acceptedApi.minor.toString())
        appendField("minMajor", r.minSupportedApi.major.toString())
        appendField("minMinor", r.minSupportedApi.minor.toString())
        appendField("serverNonce", r.serverNonce.hex())
        appendField("channelBinding", r.channelBinding.hex())
        appendField("assignedNodeId", r.assignedNodeId)
        appendField("assignedVirtualIpv4", r.assignedVirtualIpv4)
        appendField("requiresReattest", r.requiresReattest.toString())
        appendField("enforcedRules", r.enforcedRules.joinToString(","))
    }

    /** 解码握手响应。 */
    fun decodeResponse(text: String): HandshakeResponse {
        val f = parse(text)
        f.requireExact(
            "v", "acceptedMajor", "acceptedMinor", "minMajor", "minMinor",
            "serverNonce", "channelBinding", "assignedNodeId",
            "assignedVirtualIpv4", "requiresReattest", "enforcedRules",
        )
        return HandshakeResponse(
            acceptedApi = ApiVer(f.str("acceptedMajor").toInt(), f.str("acceptedMinor").toInt()),
            minSupportedApi = ApiVer(f.str("minMajor").toInt(), f.str("minMinor").toInt()),
            serverNonce = f.hex("serverNonce"),
            channelBinding = f.hex("channelBinding"),
            assignedNodeId = f.str("assignedNodeId"),
            assignedVirtualIpv4 = f.str("assignedVirtualIpv4"),
            requiresReattest = f.bool("requiresReattest"),
            enforcedRules = splitList(f.str("enforcedRules")),
        )
    }

    /**
     * 拒绝握手时回给对端的报文。
     *
     * 携带**契约拒绝码编号**（[Err.code]），不是自由文本 ——
     * 「哪个拒绝码」是排障时最先要看的东西。
     */
    fun encodeRejection(err: Err, detail: String): String = buildString {
        appendField("v", "1")
        appendField("rejected", "true")
        appendField("errCode", err.code.toString())
        appendField("errName", err.name)
        appendField("detail", sanitize(detail))
    }

    /**
     * 识别是否为拒绝报文；是则返回 `(拒绝码, 契约名)`。
     *
     * **不是**拒绝报文时返回 `null` —— 包括「字段 `rejected` 根本不存在」
     * （那是**成功**响应的形态）。001Q 端到端首跑在此踩到：
     * 原实现无条件 `str("rejected")`，于是收到**成功**响应时抛
     * "缺字段 'rejected'"，把一次成功的握手报成解析失败。
     */
    fun decodeRejection(text: String): Pair<Int, String>? {
        val f = parse(text)
        val rejected = f.opt("rejected") ?: return null   // 成功响应没有该字段
        if (rejected != "true") return null
        return f.str("errCode").toInt() to f.str("errName")
    }

    // -----------------------------------------------------------------------

    private fun StringBuilder.appendField(k: String, v: String) {
        append(k).append(KV).append(sanitize(v)).append(SEP)
    }

    /** 拒绝 `KV`/`SEP` 出现在值里 —— 那会让字段边界失真。 */
    private fun sanitize(v: String): String = v.replace("\n", "\\n").replace("=", "\\e")

    private fun unsanitize(v: String): String = v.replace("\\e", "=").replace("\\n", "\n")

    private fun splitSet(v: String): Set<String> =
        if (v.isEmpty()) emptySet() else v.split(",").filter { it.isNotEmpty() }.toSet()

    /** 逗号分隔成 List ——  契约上是**有序**列表（集合无序会丢语义）。 */
    private fun splitList(v: String): List<String> =
        if (v.isEmpty()) emptyList() else v.split(",").filter { it.isNotEmpty() }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    private fun String.hexBytes(): ByteArray {
        require(length % 2 == 0) { "十六进制长度必须为偶数：'$this'" }
        require(HEX.matches(this)) { "非法十六进制内容" }
        val out = ByteArray(length / 2)
        for (i in out.indices) {
            out[i] = ((this[i * 2].digitToInt(16) shl 4) or this[i * 2 + 1].digitToInt(16)).toByte()
        }
        return out
    }

    private class Fields(private val m: Map<String, String>) {
        fun str(k: String): String = m[k] ?: throw IllegalArgumentException("缺字段 '$k'")

        /** 取可选字段；不存在返回 `null`（**不**抛）。 */
        fun opt(k: String): String? = m[k]
        fun hex(k: String): ByteArray = unsanitize(str(k)).hexBytes()
        fun bool(k: String): Boolean {
            val v = str(k)
            require(v == "true" || v == "false") { "字段 '$k' 必须为 true/false，实为 '$v'" }
            return v == "true"
        }

        /** 字段集合必须**恰好**匹配 —— 多一个少一个都判失败（fail-closed）。 */
        fun requireExact(vararg keys: String) {
            val want = keys.toSortedSet()
            val got = m.keys.toSortedSet()
            require(want == got) {
                val missing = want - got
                val extra = got - want
                "报文字段不匹配：缺失=$missing 多余=$extra"
            }
        }
    }

    private fun parse(text: String): Fields {
        val m = LinkedHashMap<String, String>()
        for (line in text.split(SEP)) {
            if (line.isEmpty()) continue
            val i = line.indexOf(KV)
            require(i > 0) { "报文体行缺少分隔符：'$line'" }
            val k = line.substring(0, i)
            require(k !in m) { "重复字段 '$k' —— fail-closed，不接受后者" }
            m[k] = line.substring(i + 1)
        }
        require(m.isNotEmpty()) { "报文为空" }
        return Fields(m)
    }
}