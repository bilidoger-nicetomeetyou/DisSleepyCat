package com.example.dissleepycat.android

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.example.dissleepycat.core.framework.VirtualIpDeriver
import com.example.dissleepycat.core.identity.DeviceIdentity
import com.example.dissleepycat.frontend.IdentityAssurance
import com.example.dissleepycat.frontend.IdentityPolicy
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec

/**
 * 本节点身份 —— PROJECT-003B。
 *
 * @property nodeId 冻结契约 `dsn:` + 16 字节 SHA-256 摘要（ADR-004 F-01/F-07）。
 *   **非空**是硬要求：空 `node_id` 会让节点无法被寻址。
 * @property virtualIpv4 由 [nodeId] 确定性推导（ADR-004 F-10，冻结网段
 *   `10.144.144.0/24`）。
 * @property decision 降级判定结果，语义见 `IdentityPolicy`。
 * @property source 身份来源，仅用于审计，不参与任何判定。
 * @property degradedReason 降级/回退原因；`null` 表示未发生回退。
 *   内容已脱敏（不含密钥材料、不含系统路径）。
 */
data class NodeIdentity(
    val nodeId: String,
    val virtualIpv4: String,
    val decision: com.example.dissleepycat.frontend.IdentityDecision,
    val source: String,
    val degradedReason: String?,
) {
    init {
        // fail-closed：宁可启动失败，也不能带着空 node_id 往下走。
        // 001N 实测：拿占位 IP 去撞 `open()` 会把「我们还没有身份」
        // 伪装成「网段配置错了」，方向完全错误。
        require(nodeId.isNotEmpty()) { "node_id 不得为空（ADR-004 F-01）" }
        require(nodeId.startsWith(NODE_ID_PREFIX)) {
            "node_id 必须以 '$NODE_ID_PREFIX' 前缀呈现"
        }
        require(virtualIpv4.startsWith(VIRTUAL_NETWORK_PREFIX)) {
            "虚拟 IP $virtualIpv4 不在冻结网段 $VIRTUAL_NETWORK_PREFIX.0/24（ADR-004 F-10）"
        }
    }

    companion object {
        const val NODE_ID_PREFIX = "dsn:"
        const val VIRTUAL_NETWORK_PREFIX = "10.144.144"
    }
}

/**
 * Android 侧设备身份 —— PROJECT-003B。
 *
 * ## 三级来源，按证据强度递降
 *
 * ```
 * ① StrongBox        -> IdentityAssurance.STRONGBOX
 * ② Android Keystore -> IdentityAssurance.KEYSTORE_UNVERIFIED
 * ③ 进程内软件密钥   -> IdentityAssurance.SOFTWARE_FALLBACK
 * ```
 *
 * ## 为什么 ② 不是 ①
 *
 * **能证明**私钥在 TEE/StrongBox 里，需要读
 * `KeyInfo.getSecurityLevel()` —— 那是 **API 31+**。
 * 本阶段的目标设备 OnePlus 5T 是 API 29，拿不到。
 *
 * 因此在 API 29 上，唯一诚实的结论是「**不知道**」，
 * 记为 [IdentityAssurance.KEYSTORE_UNVERIFIED]（降级、不可账户级签署）。
 * 把「没核验」写成「已核验」会让 ADR-005 §5.1.4 的账户级签名禁令
 * 被一个我们**从未验证过**的前提解除。
 *
 * API ≥34 + StrongBox 设备到位后，`assuranceOf()` 里的核验分支会
 * 自动生效 —— 那时不需要改任何判定逻辑，只改这一处。
 *
 * ## 私钥材料纪律（约束 26）
 *
 * - Keystore 路径：私钥**永不**被取出、**永不**被写入本应用的任何存储。
 *   本类只读 `Certificate.publicKey`（公钥是公开的）。
 * - 软件回退路径：密钥对**只存在于进程堆内**，每次进程启动重新生成，
 *   因此 `node_id` 会随之变化。这是**必须被观测到的降级**，
 *   不是缺陷掩饰 —— 所以它被写进 [NodeIdentity.degradedReason] 并打日志。
 * - 本类**不写** `SharedPreferences` / 文件 / 数据库，任何一处都不写。
 *
 * ## 为什么别名是固定的
 *
 * 固定别名**不是**调试后门，而是 ADR-003「每次安装 = 一个对等服务端节点」
 * 的必要条件：每次启动换一把密钥，节点每次都变成新节点，无法被寻址。
 * 私钥仍然留在 Keystore 内，固定的是**索引**，不是材料。
 */
object AndroidIdentityProvider {

    private const val TAG = "DscIdentity"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"

    /** 固定别名，见类注释「为什么别名是固定的」。 */
    private const val ALIAS = "dsc_node_identity_ec_p256_v1"

    private const val CURVE = "secp256r1"   // P-256，与服务端 DeviceIdentity 一致
    // ⚠ Keystore 侧的摘要名与 JCA 侧**不同**：
    //   `KeyProperties.DIGEST_SHA256` 的值是 `"SHA-256"`，不是 `"SHA256"`。
    //   写成 "SHA256" 时 `initialize(spec)` 抛
    //   `InvalidAlgorithmParameterException: Unsupported digest algorithm`，
    //   **两条路径（StrongBox 与普通 Keystore）都失败** ->
    //   静默退回软件密钥，node_id 每次重启都变。
    //   该缺陷由 PROJECT-001P 真机首跑抓到（见 framework/docs/PROJECT-001P/01）。
    private const val DIGEST = KeyProperties.DIGEST_SHA256
    private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"

    /** Keystore 上的 EC 私钥能否用于签名。仅签名，不用于解密。 */
    private const val PURPOSE_SIGN = android.security.keystore.KeyProperties.PURPOSE_SIGN

    /**
     * 取得本节点身份。**永不抛出** —— 任何失败都降级为软件密钥。
     *
     * 理由：身份不可用不能让 app 崩溃（001M 实测过一次 FATAL）。
     * 但降级必须是**可观测的**，所以每次降级都打日志并写进
     * [NodeIdentity.degradedReason]。
     */
    fun obtain(): NodeIdentity {
        val keystoreAttempt = runCatching { keystoreIdentity() }
        if (keystoreAttempt.isSuccess) {
            val (publicKey, strongBox) = keystoreAttempt.getOrThrow()
            val assurance = assuranceOf(strongBox)
            // 私钥**不进** DeviceIdentity：它仍在 Keystore 内，
            // 任何需要签名的下游都必须走 Keystore 的 Signature 对象。
            // 这里传 null 是**事实陈述**，不是占位 ——
            // 误用它去 sign() 会抛 IllegalStateException 而不是静默降级。
            // ⚠ `requireP256` 会抛。它**必须**在这一层被捕获 ——
            //   PROJECT-001P 真机负向验证实测：让它直接抛出去，
            //   `Application.onCreate` 立刻 FATAL，进程起不来。
            //   那正是本方法承诺「永不抛出」要防的事。
            val built = runCatching { buildKeystoreIdentity(publicKey, assurance) }
            if (built.isSuccess) {
                return built.getOrThrow().also { logIdentity(it) }
            }
            return softwareIdentity(
                "Keystore 公钥形状不合要求（${built.exceptionOrNull()?.message}）",
            )
        }

        // 异常**消息**必须进日志：类型名只说「哪一类」，消息才说「为什么」。
        // 001P 首跑时只打了类型名，而根因恰好被我们自己抛的
        // IllegalStateException 顶掉，等于什么都没说。
        //
        // 脱敏：这里只打异常的类型与消息。Keystore 的失败消息是
        // 「StrongBoxUnavailableException / keystore operation failed」这类，
        // **不含**任何密钥材料或证书内容。
        val err = keystoreAttempt.exceptionOrNull()
        return softwareIdentity(
            "Android Keystore 不可用（${err?.javaClass?.simpleName}: ${err?.message}）",
        )
    }

    /**
     * 由 Keystore 公钥构造身份。**可能抛** —— 调用方必须捕获并降级。
     */
    private fun buildKeystoreIdentity(
        publicKey: java.security.PublicKey,
        assurance: IdentityAssurance,
    ): NodeIdentity {
        // 约束 26：node_id 必须与服务端 `deriveNodeId` **逐字节一致**。
        // 两端是**同一份代码**（androidApp 依赖 core-session），一致性由构造保证；
        // 这里额外断言曲线形状，因为「同一段代码」不自动保证「同一把密钥」——
        // 若 Keystore 返回非 P-256 公钥，填充宽度会变、摘要会与服务端分叉，
        // 且**不会**报错。
        requireP256(publicKey)

        // 由 core-session 的工厂构造，而不是在这里逐字段拼 ——
        // 「Keystore 支撑身份没有可取出的私钥引用」这个事实住在
        // core-session，不该由每个调用方重复表述（且重复了就会写错）。
        val identity = DeviceIdentity.keystoreBacked(
            publicKey = publicKey,
            hasTee = assurance == IdentityAssurance.STRONGBOX,
            algorithm = CURVE,
        )
        return build(identity, assurance, SOURCE_KEYSTORE, null)
    }

    /**
     * 软件密钥回退。`DeviceIdentity.createSoftwareIdentity()` 生成的是
     * **纯进程内**密钥对 —— 不写任何存储，因此 `node_id` 每次进程启动都变。
     * 这是必须被观测到的降级，写进日志与 [NodeIdentity.degradedReason]。
     */
    private fun softwareIdentity(reason: String): NodeIdentity {
        Log.w(TAG, "$reason -> 退回进程内软件密钥；node_id 将随进程重启变化")
        val software = DeviceIdentity.createSoftwareIdentity()
        return build(software, IdentityAssurance.SOFTWARE_FALLBACK, SOURCE_SOFTWARE, reason)
            .also { logIdentity(it) }
    }

    // -----------------------------------------------------------------------

    /**
     * 从 Android Keystore 取出（或生成）EC P-256 公钥。
     *
     * @return 公钥与「是否由 StrongBox 生成」
     * @throws Exception Keystore 不可用、StrongBox 不可用等 —— 由调用方降级
     */
    private fun keystoreIdentity(): Pair<java.security.PublicKey, Boolean> {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }

        val existing = keyStore.getCertificate(ALIAS)?.publicKey
        if (existing != null) {
            // 已存在：直接复用，保证 node_id 在安装周期内**稳定**。
            return existing to false
        }

        val strongBox = tryGenerate(strongBoxBacked = true)
        if (strongBox.publicKey != null) return strongBox.publicKey to true

        val plain = tryGenerate(strongBoxBacked = false)
        if (plain.publicKey != null) return plain.publicKey to false

        // 两条路径都失败 -> 抛给调用方降级。
        // 这里**不**返回 null 后继续，因为那会让「没有身份」与
        // 「身份降级」两种情况在下游无法区分。
        //
        // ⚠ 必须带上**非 StrongBox 那条**的真实异常，否则
        // 「StrongBox 不支持」与「Keystore 整体坏了」会被混成同一句话。
        //   PROJECT-003P 真机首跑就踩到过：`runCatching{}.getOrNull()`
        //   把根因吃掉，日志只剩 "Keystore 不可用（IllegalStateException）"，
        //   而 IllegalStateException 恰恰是**我们自己**在两条路都失败时
        //   抛的那一个 —— 根因被自己抛的异常顶掉了。
        throw KeystoreUnavailable(
            "EC P-256 密钥生成失败：StrongBox=${strongBox.failure}；" +
                "Keystore=${plain.failure}",
            plain.failure ?: strongBox.failure,
        )
    }

    /**
     * 生成密钥对并取回**公钥**。
     *
     * 注意：这里**只**调 `getCertificate(...).publicKey`。
     * Keystore 侧的密钥条目里的私钥引用**从不**被取出，
     * 也**从不**被序列化 —— 本类拿不到它，也不需要它。
     */
    private fun tryGenerate(strongBoxBacked: Boolean): GenerateAttempt = runCatching {
        val generator = KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_EC, KEYSTORE_PROVIDER,
        )
        val spec = KeyGenParameterSpec.Builder(ALIAS, PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec(CURVE))
            .setDigests(DIGEST)
            // 不设 setSignaturePaddings：ECDSA 的 padding 由
            // `Signature.getInstance("SHA256withECDSA")` 自行确定，
            // 且 Keystore 侧没有单独的 ECDSA padding 常量。
            .apply {
                if (strongBoxBacked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    setIsStrongBoxBacked(true)
                }
            }
            .build()
        generator.initialize(spec)
        val pair = generator.generateKeyPair()
        // 公钥可安全取出；私钥留在安全域内。
        checkNotNull(pair.public) { "Keystore 未返回公钥" }
    }.fold(
        onSuccess = { GenerateAttempt(publicKey = it) },
        // 保留异常本身而不是压成字符串：调用方要能区分
        // 「StrongBoxUnavailableException（预期）」与「其它（意外）」。
        onFailure = { GenerateAttempt(publicKey = null, failure = it) },
    )

    /** 一次生成尝试的结果：成功带公钥，失败带**原始异常**。 */
    private class GenerateAttempt(
        val publicKey: java.security.PublicKey?,
        val failure: Throwable? = null,
    ) {
        fun describe(): String = failure?.let { e ->
            "${e.javaClass.simpleName}: ${e.message ?: e.cause?.javaClass?.simpleName ?: "无消息"}"
        } ?: "成功"
    }

    /**
     * Keystore 不可用。独立类型而非 `IllegalStateException` ——
     * 这样日志里的类型名本身就能说明「是 Keystore 的问题」，
     * 而 001P 首跑时 `IllegalStateException` 恰恰是我们自己抛的，
     * 把根因顶掉了。
     */
    class KeystoreUnavailable(
        message: String,
        val rootCause: Throwable?,
    ) : Exception(message)

    /**
     * 断言公钥是 P-256 的 EC 公钥，且场宽为 256 位。
     *
     * 失败时**抛出**（由 `obtain()` 降级），而不是静默接受 ——
     * 一把形状不对的密钥会产出与服务端分叉的 `node_id`，
     * 那属于「身份漂移」（ADR-004 F-01 明令禁止），比降级严重得多。
     */
    private fun requireP256(publicKey: java.security.PublicKey) {
        require(publicKey is java.security.interfaces.ECPublicKey) {
            "公钥类型不是 EC：${publicKey.javaClass.name}（P-256 身份必须是 EC）"
        }
        val fieldBits = publicKey.params.curve.field.fieldSize
        require(fieldBits == 256) {
            "EC 曲线场宽为 $fieldBits 位，期望 256（P-256 / secp256r1）"
        }
    }

    /**
     * 依据「是否 StrongBox 生成」与**能否核验**决定保证等级。
     *
     * 核验路径需要 API 31+ 的 `KeyInfo.getSecurityLevel()`。
     * 在此之下，即使 StrongBox 生成成功也**只**记 `KEYSTORE_UNVERIFIED` ——
     * 因为「生成成功」不等于「安全级别可核验」。
     */
    private fun assuranceOf(strongBoxBacked: Boolean): IdentityAssurance =
        if (strongBoxBacked && canVerifySecurityLevel()) {
            IdentityAssurance.STRONGBOX
        } else {
            IdentityAssurance.KEYSTORE_UNVERIFIED
        }

    /**
     * 当前系统是否**能够**核验 Keystore 密钥的安全级别。
     *
     * `KeyInfo.getSecurityLevel()` 是 API 31。本方法只回答「能不能」，
     * 不回答「是不是」—— 后者需要 alias 与 API 细节，留给后续卡。
     */
    private fun canVerifySecurityLevel(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    // -----------------------------------------------------------------------

    private fun build(
        identity: DeviceIdentity,
        assurance: IdentityAssurance,
        source: String,
        reason: String?,
    ): NodeIdentity {
        val decision = IdentityPolicy.decide(assurance)
        return NodeIdentity(
            // ⚠ 与服务端 `DeviceIdentity.deriveNodeId` **同一份代码**
            // （androidApp 依赖 core-session），不存在第二实现。
            // 若哪天这里改成自己算摘要，身份就会在两端漂移。
            nodeId = identity.nodeId,
            virtualIpv4 = VirtualIpDeriver.derive(identity.nodeId),
            decision = decision,
            source = source,
            degradedReason = if (decision.degraded) reason ?: decision.rationale else reason,
        )
    }

    /**
     * 记录身份与降级状态。
     *
     * **脱敏要求**（约束 30）：只打 `node_id` 与 `virtualIpv4`；
     * 不打任何密钥材料、不打证书、不打系统路径。
     */
    private fun logIdentity(identity: NodeIdentity) {
        Log.i(
            TAG,
            "nodeId=${identity.nodeId} virtualIpv4=${identity.virtualIpv4} " +
                "source=${identity.source} assurance=${identity.decision.assurance} " +
                "degraded=${identity.decision.degraded} " +
                "maySignAccountLevel=${identity.decision.maySignAccountLevel}",
        )
        if (identity.degradedReason != null) {
            Log.i(TAG, "降级说明：${identity.degradedReason}")
        }
    }

    private const val SOURCE_KEYSTORE = "android-keystore"
    private const val SOURCE_SOFTWARE = "software-fallback"
}