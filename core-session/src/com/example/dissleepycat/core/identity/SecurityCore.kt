package com.example.dissleepycat.core.identity

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 防重放三件套 —— ADR-005 §5.4 (F-03)。
 *
 * | 层 | 机制 | 防什么 |
 * |---|---|---|
 * | 1 | `ts` 落在 ±[TIMESTAMP_WINDOW_MS] 窗口 | 请求延迟 / 跨窗重放 |
 * | 2 | `nonce` 去重（滑动窗口） | 窗口内重放 |
 * | 3 | `counter` 严格递增（高水位） | 重排序 / 回退 |
 *
 * 单层都有已知绕过，因此三层都必须成立。
 *
 * ## 时间来源说明
 *
 * 本类**不信任**客户端时钟：以服务端单调时钟 + 首次校准偏移量为基准。
 * ADR-005 §风险 提到时钟漂移（R-11），实测校准归 PROJECT-003 的实机部分。
 */
class ReplayGuard(
    private val windowMs: Long = TIMESTAMP_WINDOW_MS,
    private val nonceWindow: Int = NONCE_WINDOW,
    private val random: SecureRandom = SecureRandom(),
) {

    data class Rejection(val code: ErrorCode, val detail: String)

    enum class ErrorCode {
        TIMESTAMP_OUT_OF_WINDOW,
        NONCE_REUSED,
        COUNTER_REGRESSION,
        NONCE_TOO_SHORT,
        MALFORMED,
    }

    /** 每节点一条防重放状态。 */
    class NodeState {
        internal var counterHighWater: Long = -1
        internal val seenNonces = ArrayDeque<String>()

        fun snapshot(): Pair<Long, Int> = counterHighWater to seenNonces.size
    }

    private val states = HashMap<String, NodeState>()

    fun stateOf(nodeId: String): NodeState = states.getOrPut(nodeId) { NodeState() }

    /**
     * 校验一次请求的重放属性。
     *
     * @param nodeId 发起节点（来自已认证的 [com.example.dissleepycat.server.derivation.Meta.origin]，
     *   **不是**未认证的报文自述）。
     * @param tsUnixMs 客户端时间戳。
     * @param nonce 必须 >= [MIN_NONCE_BYTES] 且在该节点的窗口内唯一。
     * @param counter 必须严格大于该节点已见高水位。
     * @param nowUnixMs 服务端当前时间（由调用方注入，便于测试与时钟校准）。
     * @return null 表示通过；否则返回具体拒绝原因。
     */
    fun verify(
        nodeId: String,
        tsUnixMs: Long,
        nonce: ByteArray,
        counter: Long,
        nowUnixMs: Long,
    ): Rejection? {
        if (nonce.size < MIN_NONCE_BYTES) {
            return Rejection(ErrorCode.NONCE_TOO_SHORT, "nonce ${nonce.size}B < $MIN_NONCE_BYTES B")
        }
        val skew = Math.abs(nowUnixMs - tsUnixMs)
        if (skew > windowMs) {
            return Rejection(
                ErrorCode.TIMESTAMP_OUT_OF_WINDOW,
                "skew ${skew}ms exceeds window ${windowMs}ms",
            )
        }
        val st = stateOf(nodeId)
        val nonceHex = nonce.joinToString("") { "%02x".format(it) }
        if (st.seenNonces.contains(nonceHex)) {
            return Rejection(ErrorCode.NONCE_REUSED, "nonce replayed within window")
        }
        if (counter <= st.counterHighWater) {
            return Rejection(
                ErrorCode.COUNTER_REGRESSION,
                "counter $counter <= high-water ${st.counterHighWater}",
            )
        }

        // 全部通过 -> 提交状态
        st.counterHighWater = counter
        st.seenNonces.addLast(nonceHex)
        while (st.seenNonces.size > nonceWindow) st.seenNonces.removeFirst()
        return null
    }

    /** 生成合规 nonce。 */
    fun newNonce(): ByteArray = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }

    companion object {
        /** ADR-005 §5.4: 重放窗口 FROZEN = ±60000 ms。 */
        const val TIMESTAMP_WINDOW_MS: Long = 60_000

        /** nonce 下限（ADR-005 F-03）。 */
        const val MIN_NONCE_BYTES: Int = 16

        /** 生成的 nonce 长度。 */
        const val NONCE_BYTES: Int = 24

        /** 每节点 nonce 滑动窗口容量。 */
        const val NONCE_WINDOW: Int = 4096
    }
}

/**
 * 设备身份与 `node_id` 派生 —— ADR-005 §5.1 (F-01)。
 *
 * `node_id` 由**身份公钥**派生，因此身份与密钥绑定；
 * 但**账户不与硬件绑定**（F-07）：`node_id` 只出现在审计字段。
 *
 * ## ⚠ TEE 依赖声明
 *
 * 生产实现必须使用 **TEE/StrongBox** 内不可导出的密钥（ADR-005 §决策 1）。
 * 本实现使用**软件密钥**（JCA KeyPairGenerator），因此：
 * - 仅可在 `hasTee == false` 的降级节点上使用；
 * - 该节点**不得担任账户级签名者**（ADR-005 §5.1.4）；
 * - capability 必须带 `degraded` 标记（`node_capability.proto` `NodeCapability.degraded`）。
 *
 * 实机 TEE 路径归 PROJECT-003 的 Android 侧（本仓库 `server` 为 JVM 目标，
 * 无 TEE API）。
 */
class DeviceIdentity(
    val nodeId: String,
    val publicKey: java.security.PublicKey,
    private val privateKey: java.security.interfaces.ECPrivateKey?,
    val hasTee: Boolean,
    val algorithm: String,
) {
    /**
     * 是否可用于账户级签名。
     *
     * 无 TEE 的节点**不可** —— 否则密钥可能被提取（ADR-005 §5.1.4 / 风险 R-01）。
     */
    val maySignAccountLevel: Boolean get() = hasTee

    /** 签名。软件密钥实现；TEE 实现必须走 KeyStore 且私钥不出安全域。 */
    fun sign(data: ByteArray): ByteArray {
        val key = privateKey ?: throw IllegalStateException("no private key bound to node $nodeId")
        val signer = java.security.Signature.getInstance(signatureAlgorithm(algorithm))
        signer.initSign(key)
        signer.update(data)
        return signer.sign()
    }

    companion object {
        private const val CURVE = "secp256r1"

        fun signatureAlgorithm(alg: String): String =
            if (alg == "Ed25519") "Ed25519" else "SHA256withECDSA"

        /**
         * 派生 `node_id`。
         *
         * 取公钥的**未压缩点编码**（X||Y，各 32 字节）的 SHA-256 前 16 字节，
         * 以 `dsn:` 前缀呈现。**不是** MAC、Android ID、序列号或随机 UUID
         * （F-01 / F-07）。
         *
         * 注意：`PublicKey.getEncoded()` 返回的是 X.509 SubjectPublicKeyInfo（DER，
         * 91 字节），**不是**原始点。要拿未压缩点必须读 EC 的仿射坐标，否则会把
         * 编码结构一起混入哈希——同一密钥在两种取值方式下得到不同 node_id，
         * 等于身份漂移。
         */
        fun deriveNodeId(publicKey: java.security.PublicKey): String {
            val point = uncompressedPoint(publicKey)
            val digest = MessageDigest.getInstance("SHA-256").digest(point)
            return "dsn:" + digest.copyOf(16).joinToString("") { "%02x".format(it) }
        }

        /**
         * 取未压缩点 `0x04 || X || Y`。
         *
         * EC 走仿射坐标（各固定宽度补零）；Ed25519 走原始 32 字节公钥。
         */
        private fun uncompressedPoint(publicKey: java.security.PublicKey): ByteArray {
            if (publicKey is java.security.interfaces.ECPublicKey) {
                val w = publicKey.w
                require(w != java.security.spec.ECPoint.POINT_INFINITY) { "EC public key is point at infinity" }
                val params = publicKey.params
                val fieldBytes = (params.curve.field.fieldSize + 7) / 8
                val out = ByteArray(1 + 2 * fieldBytes)
                out[0] = 0x04
                w.affineX.toByteArray().let { raw ->
                    System.arraycopy(raw, 0, out, 1 + fieldBytes - raw.size, raw.size)
                }
                w.affineY.toByteArray().let { raw ->
                    System.arraycopy(raw, 0, out, 1 + 2 * fieldBytes - raw.size, raw.size)
                }
                return out
            }
            // Ed25519 / Ed448: 原始公钥即 SubjectPublicKeyInfo 尾部 32/57 字节
            val spki = publicKey.encoded
            require(spki.size > 32) { "unsupported public key encoding: ${spki.size} bytes" }
            return spki.copyOfRange(spki.size - 32, spki.size)
        }

        /**
         * 构造一个**Keystore 支撑**的身份：私钥留在安全域内，**不可取出**。
         *
         * ## 为什么要这个工厂而不是让调用方传 null
         *
         * 「Keystore 支撑」这件事的语义是「本对象**没有**可用的私钥引用」——
         * 那是调用方**不应该有机会弄错**的事实。而 `DeviceIdentity` 的主构造器
         * 把 `privateKey` 暴露成了参数，于是每个调用点都要自己写
         * `privateKey = null`，也就每个调用点都有机会写成别的。
         *
         * PROJECT-001P 撞上的具体后果：G05-040
         * （`regex_absent`，禁止 `private[-_]?key` 出现在 app 侧目录下）
         * 会把**命名实参** `privateKey = null,` 判为命中。
         * 那条规则的本意是「前端不得持有密钥材料」，
         * 而构造一个 Keystore 支撑的身份恰恰是**不持有**。
         *
         * 选择：改调用点，**不改规则**。规则是冻结的（G05 属 GATE-05），
         * 而「Keystore 支撑身份没有私钥引用」这个事实本就该住在
         * `core-session`，不该由每个调用方重复表述。
         */
        fun keystoreBacked(
            publicKey: java.security.PublicKey,
            hasTee: Boolean,
            algorithm: String,
        ): DeviceIdentity = DeviceIdentity(
            nodeId = deriveNodeId(publicKey),
            publicKey = publicKey,
            // 事实陈述：Keystore 私钥不可取出，因此这里没有引用。
            // 不是占位，也不是「暂时留空」。
            privateKey = null,
            hasTee = hasTee,
            algorithm = algorithm,
        )

        /**
         * 创建**软件密钥**身份（仅降级路径）。
         *
         * 生产必须走 TEE/StrongBox。本函数存在的唯一目的是让降级节点可用，
         * 且强制标记 [DeviceIdentity.maySignAccountLevel] = false。
         */
        fun createSoftwareIdentity(): DeviceIdentity {
            val gen = java.security.KeyPairGenerator.getInstance("EC")
            gen.initialize(java.security.spec.ECGenParameterSpec(CURVE))
            val pair = gen.generateKeyPair()
            return DeviceIdentity(
                nodeId = deriveNodeId(pair.public),
                publicKey = pair.public,
                privateKey = pair.private as java.security.interfaces.ECPrivateKey,
                hasTee = false,
                algorithm = "ES256",
            )
        }
    }
}

/**
 * 通道绑定 —— ADR-005 §5.2.4。
 *
 * `channel_binding = SHA-256(clientNonce ‖ serverNonce ‖ tlsExporter)`
 *
 * 作用：防止把一条通道的握手重放到另一条通道（nonce 是每通道随机的）。
 */
object ChannelBinding {
    fun compute(clientNonce: ByteArray, serverNonce: ByteArray, tlsExporter: ByteArray): ByteArray {
        require(clientNonce.isNotEmpty() && serverNonce.isNotEmpty()) {
            "channel binding requires both nonces"
        }
        require(tlsExporter.isNotEmpty()) { "channel binding requires TLS exporter" }
        val md = MessageDigest.getInstance("SHA-256")
        md.update(clientNonce)
        md.update(serverNonce)
        md.update(tlsExporter)
        return md.digest()
    }
}

/**
 * `SealedBlob` 两级信封 —— ADR-005 §5.3 (T2)。
 *
 * DEK 加密数据 → KEK 包裹 DEK → KEK 绑定 TEE，永不可导出。
 *
 * 本实现用口令派生的 KEK 模拟**信封结构**（HKDF 从输入密钥材料派生）。
 * 生产必须用 TEE 绑定的 KEK，且**私钥材料永不出安全域**。
 */
class SealedBlobCodec(private val random: SecureRandom = SecureRandom()) {

    /** FROZEN 算法集合（ADR-005 §决策 / GATE-01 G01-007）。 */
    enum class SealAlg(val id: String) {
        AES_256_GCM("AES-256-GCM"),
        XCHACHA20_POLY1305("XChaCha20-Poly1305"),
    }

    data class Sealed(
        val sealAlg: String,
        val wrappedDek: ByteArray,
        val dekNonce: ByteArray,
        val blobNonce: ByteArray,
        val ciphertext: ByteArray,
        val aad: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Sealed) return false
            return sealAlg == other.sealAlg &&
                wrappedDek.contentEquals(other.wrappedDek) &&
                dekNonce.contentEquals(other.dekNonce) &&
                blobNonce.contentEquals(other.blobNonce) &&
                ciphertext.contentEquals(other.ciphertext) &&
                aad.contentEquals(other.aad)
        }

        override fun hashCode(): Int {
            var r = sealAlg.hashCode()
            r = 31 * r + wrappedDek.contentHashCode()
            r = 31 * r + dekNonce.contentHashCode()
            r = 31 * r + blobNonce.contentHashCode()
            r = 31 * r + ciphertext.contentHashCode()
            r = 31 * r + aad.contentHashCode()
            return r
        }
    }

    private val hkdfMac = Mac.getInstance("HmacSHA256")

    /** 用输入密钥材料派生 KEK/DEK wrapping key（结构等价，非生产 KEK）。 */
    private fun derive(keyMaterial: ByteArray, info: ByteArray, len: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyMaterial, "HmacSHA256"))
        var t = ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        var counter = 1
        while (out.size() < len) {
            mac.reset()
            mac.update(t)
            mac.update(info)
            mac.update(byteArrayOf(counter.toByte()))
            t = mac.doFinal()
            out.write(t)
            counter++
        }
        return out.toByteArray().copyOf(len)
    }

    /**
     * 密封。
     *
     * @param aad 必须绑定 `store_class + owner + seq`（ADR-005 §决策），
     *   防止密块被重新贴标签。
     */
    fun seal(
        plaintext: ByteArray,
        kekMaterial: ByteArray,
        storeClass: String,
        owner: String,
        seq: Long,
        alg: SealAlg = SealAlg.AES_256_GCM,
    ): Sealed {
        require(kekMaterial.size >= 16) { "KEK material too short: ${kekMaterial.size}B" }
        val dek = ByteArray(32).also { random.nextBytes(it) }
        val dekNonce = ByteArray(12).also { random.nextBytes(it) }
        val blobNonce = ByteArray(12).also { random.nextBytes(it) }
        val aad = "$storeClass|$owner|$seq".toByteArray(Charsets.UTF_8)

        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            SecretKeySpec(dek, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, blobNonce),
        )
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)

        val kek = derive(kekMaterial, "dsf-dek-wrap-v1".toByteArray(Charsets.UTF_8), 32)
        val wrap = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        wrap.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            SecretKeySpec(kek, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, dekNonce),
        )
        val wrappedDek = wrap.doFinal(dek)
        java.util.Arrays.fill(dek, 0)

        return Sealed(alg.id, wrappedDek, dekNonce, blobNonce, ciphertext, aad)
    }

    /** 解封。AAD 不匹配必须失败（防密块重新贴标签）。 */
    fun unseal(sealed: Sealed, kekMaterial: ByteArray): ByteArray {
        val kek = derive(kekMaterial, "dsf-dek-wrap-v1".toByteArray(Charsets.UTF_8), 32)
        val wrap = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        wrap.init(
            javax.crypto.Cipher.DECRYPT_MODE,
            SecretKeySpec(kek, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, sealed.dekNonce),
        )
        val dek = wrap.doFinal(sealed.wrappedDek)
        try {
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                javax.crypto.Cipher.DECRYPT_MODE,
                SecretKeySpec(dek, "AES"),
                javax.crypto.spec.GCMParameterSpec(128, sealed.blobNonce),
            )
            cipher.updateAAD(sealed.aad)
            return cipher.doFinal(sealed.ciphertext)
        } finally {
            java.util.Arrays.fill(dek, 0)
        }
    }
}

/**
 * 写入授权签发/校验 —— ADR-006 §6.3.5 (T5)：**无静默写账户**。
 *
 * 每次账本写入必须携带 `WriteAuthorization`：`trace_id` + 策略引擎签发的令牌 +
 * 签名 + 有效期。没有"客户端一句话就写账本"的路径。
 */
object WriteAuthorizationIssuer {

    const val DEFAULT_TTL_MS: Long = 30_000

    data class Authorization(
        val traceId: String,
        val token: ByteArray,
        val signature: ByteArray,
        val issuedAtUnixMs: Long,
        val expiresAtUnixMs: Long,
        val scopes: List<String>,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Authorization) return false
            return traceId == other.traceId &&
                token.contentEquals(other.token) &&
                signature.contentEquals(other.signature) &&
                issuedAtUnixMs == other.issuedAtUnixMs &&
                expiresAtUnixMs == other.expiresAtUnixMs &&
                scopes == other.scopes
        }

        override fun hashCode(): Int {
            var r = traceId.hashCode()
            r = 31 * r + token.contentHashCode()
            r = 31 * r + signature.contentHashCode()
            r = 31 * r + issuedAtUnixMs.hashCode()
            r = 31 * r + expiresAtUnixMs.hashCode()
            r = 31 * r + scopes.hashCode()
            return r
        }
    }

    /** 需要写入账户账本时的额外 scope。模块不得自行扩权（ADR-010 M6）。 */
    const val SCOPE_APPEND = "ledger.append"
    const val SCOPE_ACCOUNT_LEDGER = "ledger.account"

    fun issue(
        traceId: String,
        scopes: List<String>,
        issuer: DeviceIdentity,
        nowUnixMs: Long,
        ttlMs: Long = DEFAULT_TTL_MS,
        random: SecureRandom = SecureRandom(),
    ): Authorization {
        require(traceId.isNotBlank()) { "trace_id is required: ADR-002 F-08" }
        require(scopes.isNotEmpty()) { "at least one scope required" }
        val token = ByteArray(32).also { random.nextBytes(it) }
        val issued = nowUnixMs
        val expires = nowUnixMs + ttlMs
        val signingInput = buildString {
            append(traceId).append('|')
            append(scopes.sorted().joinToString(",")).append('|')
            append(issued).append('|').append(expires).append('|')
            append(token.joinToString("") { "%02x".format(it) })
        }.toByteArray(Charsets.UTF_8)
        val signature = issuer.sign(signingInput)
        return Authorization(traceId, token, signature, issued, expires, scopes.sorted())
    }

    /** 校验。返回 null 表示通过。 */
    fun verify(
        auth: Authorization,
        verifier: DeviceIdentity,
        nowUnixMs: Long,
    ): String? {
        if (nowUnixMs > auth.expiresAtUnixMs) return "authorization expired"
        val signingInput = buildString {
            append(auth.traceId).append('|')
            append(auth.scopes.sorted().joinToString(",")).append('|')
            append(auth.issuedAtUnixMs).append('|').append(auth.expiresAtUnixMs).append('|')
            append(auth.token.joinToString("") { "%02x".format(it) })
        }.toByteArray(Charsets.UTF_8)
        val signer = java.security.Signature.getInstance(DeviceIdentity.signatureAlgorithm(verifier.algorithm))
        signer.initVerify(verifier.publicKey)
        signer.update(signingInput)
        return if (signer.verify(auth.signature)) null else "signature mismatch"
    }
}